package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** HTTPS only. Normal system trust or the exact reviewed C-17 leaf; no credentials on
 * preflight, hostname bypass, guessed alias, redirects, cookies, automatic retry or bridge. */
internal class PinnedAdminChannel(override val peer: AdminPeer) : NativeAdminChannel {
    private val client = builder(peer.address, peer.leaf, peer.anchor).build()

    companion object {
        private class Attempt { val sent = AtomicBoolean() }
        private class Rotation(val prepare: () -> Unit)
        private class Account(val action: AdminAccountAction, val prepare: () -> Unit)

        /** Typed negative responses only; a proxy error or an unexpected success stays unknown. */
        internal fun accountRejection(action: AdminAccountAction, status: Int, json: JsonObject): AccountResult? {
            if (json.keys != setOf("code", "message") || (json["message"] as? JsonPrimitive)?.isString != true)
                return null
            val code = (json["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val password = action == AdminAccountAction.Password
            return when {
                status == 401 && code == "AUTH_FAILED" -> if (password) AccountResult.AuthFailed else AccountResult.SignIn
                status == 403 && code == "READ_ONLY_SESSION" -> AccountResult.ReadOnly
                password && status == 400 && code == "INVALID_ARGUMENT" -> AccountResult.Weak
                status == 429 && (code == "ADMIN_LOCKED" || code == "OVERLOADED") -> AccountResult.Throttled
                else -> null
            }
        }

        /** Only typed, contract-matching server errors are evidence of a rejected bind.
         * Unknown JSON, generic 400s and uncertain transport outcomes stay pending. */
        internal fun bindRejection(status: Int, json: JsonObject): String? {
            fun string(name: String) = (json[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val code = string("code") ?: return null
            val message = string("message") ?: return null
            val expected = when (code) {
                "INVALID_ARGUMENT" -> if (message in setOf(
                    "password must be at least 12 characters", "password is too long",
                    "password is in the common-password list", "password has too few distinct characters",
                )) 400 else null
                "BIND_UNAUTHORIZED" -> 401
                "BIND_CLOCK_SKEW", "BIND_KEY_UNSUPPORTED" -> 400
                "BIND_DEVICE_LIMIT" -> 409
                "BIND_SETUP_LOCKED" -> 423
                "ADMIN_LOCKED", "OVERLOADED" -> 429
                else -> null
            }
            return code.takeIf { expected == status && json.keys == setOf("code", "message") }
        }

        private fun builder(
            address: String, leafPin: String?, anchor: InvitationAnchor?, stream: Boolean = false,
            preflight: Boolean = false,
        ): OkHttpClient.Builder {
            check((preflight && !stream) || leafPin != null)
            check(anchor == null || (leafPin != null && sameDigest(anchor.spki, leafPin)))
            val approved = address.toHttpUrl()
            check(approved.isHttps && approved.encodedPath == "/" && approved.username.isEmpty() &&
                approved.password.isEmpty() && approved.query == null && approved.fragment == null)
            return OkHttpClient.Builder()
                // The admin listener can close idle sockets well before a grant expires.
                // Establish a fresh verified connection for the next one-shot operation
                // rather than sending a refresh or PATCH through a stale pooled socket.
                .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                .apply { anchor?.install(this) }
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(if (stream) 0 else 20, TimeUnit.SECONDS)
                .apply { if (stream) readTimeout(25, TimeUnit.SECONDS) }
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().tag(Attempt::class.java, Attempt()).build())
                }
                .addNetworkInterceptor { chain ->
                    if (chain.request().tag(Attempt::class.java)?.sent?.compareAndSet(false, true) != true)
                        throw IOException("refusing to replay admin operation")
                    // OkHttp has completed PKIX/hostname verification; no request bytes yet.
                    val request = chain.request()
                    val url = request.url
                    // Chain cleaners may substitute an old same-key trust anchor.
                    // Compare the actual wire certificate before *any* HTTP bytes.
                    val socket = chain.connection()?.socket() as? SSLSocket
                    val leaf = socket?.session?.peerCertificates?.firstOrNull() as? X509Certificate
                    if (!url.isHttps || url.host != approved.host || url.port != approved.port ||
                        url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
                        request.header("Cookie") != null || leaf == null ||
                        (anchor != null && !anchor.matches(leaf)) ||
                        (leafPin != null && !sameDigest(adminSha256(leaf.publicKey.encoded), leafPin)) ||
                        (preflight && (request.method != "GET" || url.encodedPath != "/admin/api/health" ||
                            request.body != null || url.query != null ||
                            request.header("Authorization") != null || request.header("X-Bind-Ticket") != null)) ||
                        (request.header("Authorization") != null && !url.encodedPath.startsWith("/admin/api/"))
                    ) throw IOException("admin destination not verified")
                    // Do not relax the normal JSON gate. The SSE exception exists only
                    // on a separate credentialed reader for this single exact path.
                    if ((url.encodedPath == "/admin/api/stream") != stream ||
                        (stream && (request.method != "GET" || url.query != null || request.body != null ||
                            request.header("Accept") != "text/event-stream" || request.header("X-Bind-Ticket") != null)))
                        throw IOException("unexpected management stream request")
                    val zip = request.tag(ZipDispatch::class.java)
                    // A generic AdminClient or a caller with a Bearer cannot ask the pinned
                    // channel to relay a review password, send a ZIP, or spend a ZIP lease.
                    val skillPath = "/" + url.pathSegments.joinToString("/")
                    if (zip != null || (request.method == "POST" && skillPath.startsWith("/admin/api/skills/") &&
                            skillPath.endsWith("/review")) ||
                        request.headers("If-Match").any { it.contains("skill-zip-v1-") } ||
                        request.header("Content-Type")?.substringBefore(';')?.trim()?.equals("application/zip", true) == true) {
                        if (zip == null || leafPin == null || url.query != null || url.encodedPath != zip.call.path ||
                            request.method != "POST" || request.body?.isOneShot() != true ||
                            request.headers("Authorization").singleOrNull()?.startsWith("Bearer acc_") != true ||
                            request.headers("Content-Type") != listOf(zip.call.type) ||
                            request.headers("If-Match") != listOfNotNull(zip.call.tag) ||
                            request.headers.names().any { name -> name.lowercase() in
                                setOf("origin", "referer", "content-encoding", "x-bind-ticket") ||
                                name.startsWith("Sec-Fetch-", true) } || !zip.current())
                            throw IOException("inactive native ZIP operation")
                    }
                    val rotation = request.tag(Rotation::class.java)
                    if (url.encodedPath == "/admin/api/token/refresh" || rotation != null) {
                        if (rotation == null || url.encodedPath != "/admin/api/token/refresh" ||
                            url.query != null || request.method != "POST" || leafPin == null)
                            throw IOException("rotation is not authorized")
                        try { rotation.prepare() } catch (_: Exception) {
                            throw IOException("rotation cannot be journalled")
                        }
                    }
                    val account = request.tag(Account::class.java)
                    if (account != null || AdminAccountAction.entries.any {
                            "/" + url.pathSegments.joinToString("/") == it.path
                        }) {
                        // A general AdminClient.send call cannot bypass native review or rotation.
                        if (account == null || account.action.path != url.encodedPath || url.query != null ||
                            request.method != "POST" || leafPin == null || request.body?.isOneShot() != true ||
                            request.headers("Authorization").singleOrNull()?.startsWith("Bearer acc_") != true)
                            throw IOException("account operation is not authorized")
                        try { account.prepare() } catch (_: Exception) {
                            throw IOException("account operation cannot be journalled")
                        }
                    }
                    val reply = chain.proceed(request)
                    val mime = reply.body.contentType()
                    val expected = if (stream && reply.code == 200)
                        mime?.type == "text" && mime.subtype == "event-stream" && reply.cacheControl.noStore
                    else mime?.type == "application" && mime.subtype == "json" && (!stream || !reply.isSuccessful)
                    if (reply.header("X-Content-Type-Options")?.equals("nosniff", true) != true || !expected) {
                        reply.close()
                        throw IOException("unexpected admin response type")
                    }
                    reply
                }
        }

        suspend fun inspectCertificate(invite: BindUri): AdminCertificateReview = withContext(Dispatchers.IO) {
            check(normalizeTicket(invite.ticket) == invite.ticket && invite.version == 1)
            check(Regex("[0-9a-f]{16}").matches(invite.fp8))
            val address = "https://${invite.host}"
            check(parseAdminEndpoint(address)?.baseUrl == address)
            val request = Request.Builder().url("$address/admin/api/health").get().build()
            val observed = invite.tlsPin?.let { probeInvitation(request, it) }
            builder(address, observed?.first, observed?.second, preflight = true)
                .build().newCall(request).execute().use { response ->
                check(response.code == 200)
                val spki = checkNotNull(response.handshake?.peerCertificates?.firstOrNull()).publicKey.encoded
                val leaf = adminSha256(spki)
                check(observed == null || sameDigest(leaf, observed.first))
                AdminCertificateReview(invite, spki, observed?.second)
            }
        }

        suspend fun inspectIdentity(review: AdminCertificateReview): NativeHello = withContext(Dispatchers.IO) {
            val invite = review.invite
            val address = review.address
            val started = TimeSource.Monotonic.markNow()
            val channel = builder(address, review.leaf, review.anchor).build()
            val info = getInfo(channel, address, invite.ticket)
            val core = Base64.Default.decode(info.getValue("core_pub").jsonPrimitive.content)
            val peer = AdminPeer.fromConfirmedInvite(invite, core, review.spki, review.anchor)
                .copy(epoch = ByteArray(16).apply { SecureRandom().nextBytes(this) }.toHexString())
            NativeHello.verify(peer, invite.ticket, started, info, epochNowSeconds())
        }

        /** Same network guard for every Bearer operation, not just bootstrap and rotation. */
        fun business(peer: AdminPeer, active: () -> Boolean): HttpClient = signed(peer, false, active)

        fun nodeStream(peer: AdminPeer, active: () -> Boolean): HttpClient = signed(peer, true, active)

        private fun signed(peer: AdminPeer, stream: Boolean, active: () -> Boolean): HttpClient {
            val pinned = builder(peer.address, peer.leaf, peer.anchor, stream)
                .addNetworkInterceptor { chain ->
                    if (!active() || chain.request().header("Authorization")?.startsWith("Bearer acc_") != true)
                        throw IOException("inactive management owner")
                    chain.proceed(chain.request())
                }.build()
            return HttpClient(OkHttp) {
                engine { preconfigured = pinned }
                followRedirects = false
            }
        }

        private class ZipDispatch(val call: SkillZipRequest, val current: () -> Boolean)

        /** One bounded, typed operation after native consent. Never rotate or retry on failure. */
        internal suspend fun zip(
            peer: AdminPeer, call: SkillZipRequest, token: String, active: () -> Boolean,
        ): SkillZipReply = withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            fun current() = try { context.ensureActive(); active() } catch (_: Exception) { false }
            check(current())
            val request = Request.Builder().url(peer.address + call.path)
                .tag(ZipDispatch::class.java, ZipDispatch(call, ::current))
                .header("Accept", "application/json")
                .header("Cache-Control", "no-store")
                .header("Authorization", "Bearer $token")
                .apply { call.tag?.let { header("If-Match", it) } }
                .post(object : RequestBody() {
                    override fun contentLength() = call.bytes.size.toLong()
                    override fun contentType() = call.type.toMediaType()
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) {
                        if (!current()) throw IOException("expired native ZIP operation")
                        sink.write(call.bytes)
                    }
                }).build()
            builder(peer.address, peer.leaf, peer.anchor).build().newCall(request).execute().use { reply ->
                check(current() && reply.cacheControl.noStore)
                if (reply.code != 200) return@withContext SkillZipReply(reply.code, null)
                val source = reply.body.source()
                val limit = if (call.largeReply) 5L * 1024 * 1024 else 64L * 1024
                check(!source.request(limit + 1))
                val buffer = source.readByteArray()
                val parsed = try { parseSkillZipReply(buffer) } finally { buffer.fill(0) }
                check(current())
                SkillZipReply(reply.code, parsed)
            }
        }

        private suspend fun getInfo(client: OkHttpClient, address: String, ticket: String): JsonObject =
            exchange(client, "$address/admin/bind/info") {
                get()
                header("X-Bind-Ticket", ticket)
            }

        private suspend fun post(
            client: OkHttpClient, url: String, body: JsonObject, rotation: Rotation? = null,
        ): JsonObject = exchange(client, url) {
            post(object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = "application/json".toMediaType()
                override fun writeTo(sink: BufferedSink) { sink.writeUtf8(body.toString()) }
            })
            if (rotation != null) tag(Rotation::class.java, rotation)
        }

        private suspend fun exchange(
            client: OkHttpClient, url: String, configure: Request.Builder.() -> Unit,
        ): JsonObject = withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-store")
                .apply(configure).build()
            currentCoroutineContext().ensureActive()
            client.newCall(request).execute().use { reply ->
                val source = reply.body.source()
                check(!source.request(65537L))
                val parsed = AdminJson.parseToJsonElement(source.readUtf8()).jsonObject
                if (reply.code != 200) {
                    request.tag(Account::class.java)?.let { account ->
                        accountRejection(account.action, reply.code, parsed)?.let { throw AccountRejected(it) }
                    }
                    if (url.endsWith("/admin/bind"))
                        bindRejection(reply.code, parsed)?.let { throw BindRejected(it) }
                    throw IOException("admin authentication not accepted")
                }
                parsed
            }
        }
    }

    override suspend fun account(request: AdminAccountRequest, access: String, beforeSend: () -> Unit): JsonObject {
        val action = request.review.action
        check(request.review.scope == peer.scope)
        return exchange(client, peer.address + action.path) {
            header("Authorization", "Bearer $access")
            tag(Account::class.java, Account(action, beforeSend))
            post(object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = request.body.size.toLong()
                override fun writeTo(sink: BufferedSink) {
                    try { sink.write(request.body) } finally { request.body.fill(0) }
                }
            })
        }
    }

    override suspend fun bindInfo(ticket: String) =
        getInfo(client, peer.address, ticket)
    override suspend fun bind(envelope: JsonObject) = post(client, peer.address + "/admin/bind", envelope)
    override suspend fun challenge() = post(client, peer.address + "/admin/api/login/challenge", JsonObject(emptyMap()))
    override suspend fun login(request: JsonObject) = post(client, peer.address + "/admin/api/login", request)
    override suspend fun rotate(request: JsonObject, beforeSend: () -> Unit) =
        post(client, peer.address + "/admin/api/token/refresh", request, rotation = Rotation(beforeSend))
}
