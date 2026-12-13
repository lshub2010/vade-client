package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.security.SecureRandom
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
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** No credential on the system-trusted certificate preflight. No cleartext, redirects,
 * TLS overrides, guessed host alias, cookies, credential-bearing automatic retry or bridge. */
internal class PinnedAdminChannel(override val peer: AdminPeer) : NativeAdminChannel {
    private val client = builder(peer.address, peer.leaf).build()

    companion object {
        private class Attempt { val sent = AtomicBoolean() }
        private class Rotation(val prepare: () -> Unit)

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

        private fun builder(address: String, leafPin: String?): OkHttpClient.Builder {
            val approved = address.toHttpUrl()
            check(approved.isHttps && approved.encodedPath == "/" && approved.username.isEmpty() &&
                approved.password.isEmpty() && approved.query == null && approved.fragment == null)
            return OkHttpClient.Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().tag(Attempt::class.java, Attempt()).build())
                }
                .addNetworkInterceptor { chain ->
                    if (chain.request().tag(Attempt::class.java)?.sent?.compareAndSet(false, true) != true)
                        throw IOException("refusing to replay admin operation")
                    // OkHttp has completed PKIX/hostname verification; no request bytes yet.
                    val request = chain.request()
                    val url = request.url
                    val leaf = chain.connection()?.handshake()?.peerCertificates?.firstOrNull()
                    if (!url.isHttps || url.host != approved.host || url.port != approved.port ||
                        url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
                        request.header("Cookie") != null || leaf == null ||
                        (leafPin != null && adminSha256(leaf.publicKey.encoded) != leafPin) ||
                        (leafPin == null && (request.method != "GET" || url.encodedPath != "/admin/api/health" ||
                            request.header("Authorization") != null || request.header("X-Bind-Ticket") != null)) ||
                        (request.header("Authorization") != null && !url.encodedPath.startsWith("/admin/api/"))
                    ) throw IOException("admin destination not verified")
                    val rotation = request.tag(Rotation::class.java)
                    if (url.encodedPath == "/admin/api/token/refresh" || rotation != null) {
                        if (rotation == null || url.encodedPath != "/admin/api/token/refresh" ||
                            url.query != null || request.method != "POST" || leafPin == null)
                            throw IOException("rotation is not authorized")
                        try { rotation.prepare() } catch (_: Exception) {
                            throw IOException("rotation cannot be journalled")
                        }
                    }
                    val reply = chain.proceed(request)
                    if (reply.header("X-Content-Type-Options")?.equals("nosniff", true) != true ||
                        reply.body.contentType()?.let { it.type == "application" && it.subtype == "json" } != true) {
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
            builder(address, null).build().newCall(request).execute().use { response ->
                check(response.code == 200)
                val spki = checkNotNull(response.handshake?.peerCertificates?.firstOrNull()).publicKey.encoded
                val leaf = adminSha256(spki)
                check(invite.tlsPin == null || leaf.take(16) == invite.tlsPin)
                AdminCertificateReview(invite, spki)
            }
        }

        suspend fun inspectIdentity(review: AdminCertificateReview): NativeHello = withContext(Dispatchers.IO) {
            val invite = review.invite
            val address = review.address
            val started = TimeSource.Monotonic.markNow()
            val channel = builder(address, review.leaf).build()
            val info = post(channel, "$address/admin/bind/info", JsonObject(emptyMap()), invite.ticket)
            val core = Base64.Default.decode(info.getValue("core_pub").jsonPrimitive.content)
            val peer = AdminPeer.fromConfirmedInvite(invite, core, review.spki)
                .copy(epoch = ByteArray(16).apply { SecureRandom().nextBytes(this) }.toHexString())
            NativeHello.verify(peer, invite.ticket, started, info, epochNowSeconds())
        }

        /** Same network guard for every Bearer operation, not just bootstrap and rotation. */
        fun business(peer: AdminPeer, active: () -> Boolean): HttpClient {
            val pinned = builder(peer.address, peer.leaf)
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

        private suspend fun post(
            client: OkHttpClient, url: String, body: JsonObject, ticket: String? = null, rotation: Rotation? = null,
        ): JsonObject = withContext(Dispatchers.IO) {
                val builder = Request.Builder().url(url)
                    .header("Accept", "application/json")
                    .header("Cache-Control", "no-store")
                    .post(object : RequestBody() {
                        override fun isOneShot() = true
                        override fun contentType() = "application/json".toMediaType()
                        override fun writeTo(sink: BufferedSink) { sink.writeUtf8(body.toString()) }
                    })
                if (ticket != null) builder.header("X-Bind-Ticket", ticket)
                if (rotation != null) builder.tag(Rotation::class.java, rotation)
                currentCoroutineContext().ensureActive()
                client.newCall(builder.build()).execute().use { reply ->
                    val source = reply.body.source()
                    check(!source.request(65537L))
                    val parsed = AdminJson.parseToJsonElement(source.readUtf8()).jsonObject
                    if (reply.code != 200) {
                        if (url.endsWith("/admin/bind"))
                            bindRejection(reply.code, parsed)?.let { throw BindRejected(it) }
                        throw IOException("admin authentication not accepted")
                    }
                    parsed
                }
            }
    }

    override suspend fun bindInfo(ticket: String) =
        post(client, peer.address + "/admin/bind/info", JsonObject(emptyMap()), ticket)
    override suspend fun bind(envelope: JsonObject) = post(client, peer.address + "/admin/bind", envelope)
    override suspend fun challenge() = post(client, peer.address + "/admin/api/login/challenge", JsonObject(emptyMap()))
    override suspend fun login(request: JsonObject) = post(client, peer.address + "/admin/api/login", request)
    override suspend fun rotate(request: JsonObject, beforeSend: () -> Unit) =
        post(client, peer.address + "/admin/api/token/refresh", request, rotation = Rotation(beforeSend))
}
