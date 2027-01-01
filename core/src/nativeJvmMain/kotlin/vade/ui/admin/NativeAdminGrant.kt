package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EdDSA
import java.math.BigInteger
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.TimeMark
import java.security.interfaces.ECPublicKey
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

private val digest64 = Regex("[0-9a-f]{64}")
private val refreshFormat = Regex("ref_[a-zA-Z0-9_-]{43}")
private val accessFormat = Regex("acc_[a-zA-Z0-9_-]{43}")
private val jtiFormat = Regex("[a-zA-Z0-9_-]{16}")
private const val MAX_REFRESH_AGE = 30L * 24 * 3600

internal fun adminSha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

/**
 * Build ONLY after native approval of the exact endpoint, full identity digest and TLS leaf
 * digest independently. Never use the UI/data-plane pairing or a host entered by a webpage.
 */
internal data class AdminPeer(
    val address: String, val identity: String, val leaf: String,
    val epoch: String = "initial",
    val anchor: InvitationAnchor? = null,
) {
    init {
        val parsed = parseAdminEndpoint(address)
        require(parsed != null && parsed.isSecure && parsed.baseUrl == address)
        require(digest64.matches(identity) && digest64.matches(leaf))
        require(anchor == null || sameDigest(anchor.spki, leaf))
        require(epoch == "initial" || Regex("[a-f0-9]{32}").matches(epoch))
    }
    companion object {
        /**
         * The native trust screen supplies both independently observed values, never JS.
         * No requests carrying a ticket or password until the imported fingerprints match.
         * This only checks fingerprints; it does not replace PKIX and hostname validation.
         */
        fun fromConfirmedInvite(
            invite: BindUri, coreIdentityRaw: ByteArray, leafSpkiDer: ByteArray, anchor: InvitationAnchor? = null,
        ): AdminPeer {
            require(anchor == null || invite.tlsPin != null)
            require(coreIdentityRaw.size == 32 && leafSpkiDer.size in 32..8192)
            val identity = adminSha256(coreIdentityRaw)
            val leaf = adminSha256(leafSpkiDer)
            require(identity.take(16) == invite.fp8)
            require(invite.tlsPin == null || sameDigest(leaf.take(16), invite.tlsPin))
            return AdminPeer("https://${invite.host}", identity, leaf, anchor = anchor)
        }

        /** Legacy 64-hex records remain system-only. Never ignore a mode or truncated DER. */
        fun fromRecord(address: String, identity: String, trust: String, epoch: String): AdminPeer {
            if (digest64.matches(trust)) return AdminPeer(address, identity, trust, epoch)
            val fields = trust.split(':', limit = 3)
            require(fields.size == 3 && fields[0] == "self-v1")
            return AdminPeer(address, identity, fields[1], epoch, InvitationAnchor.restore(fields[2]))
        }
    }
    val trustRecord: String = if (anchor == null) leaf else "self-v1:$leaf:${anchor.encoded}"
    val scope: String = adminSha256("vade-admin-v1\n$address\n$identity\n$trustRecord\n$epoch".encodeToByteArray())
}

internal interface SealedJournal {
    fun read(): ByteArray?
    /** Must replace atomically and durably, or throw. Never accept plaintext. */
    fun replace(sealed: ByteArray)
}

/** Native-only typed calls. No arbitrary URL/path/method, bearer relay or JS callback. */
internal interface NativeAdminChannel {
    val peer: AdminPeer
    suspend fun bindInfo(ticket: String): JsonObject
    suspend fun bind(envelope: JsonObject): JsonObject
    suspend fun challenge(): JsonObject
    suspend fun login(request: JsonObject): JsonObject
    /** Invoked on the verified connection, before any rotation bytes can be sent. */
    suspend fun rotate(request: JsonObject, beforeSend: () -> Unit): JsonObject
    suspend fun account(request: AdminAccountRequest, access: String, beforeSend: () -> Unit): JsonObject
}

internal class BindRejected(val code: String) : Exception()

// Mirror the deterministic checks in Core auth.validate_password. The server remains
// authoritative for its current common-password list; never log a password or its length.
private val weak = setOf(
    "password", "password1", "password123", "passw0rd", "passw0rd123",
    "123456789012", "1234567890123", "qwertyuiop12", "qwerty123456",
    "letmein12345", "iloveyou1234", "adminadmin12", "administrator",
    "welcome123456", "changeme1234", "abc123456789", "monkey123456",
    "dragon123456", "football1234", "baseball1234", "sunshine1234",
    "princess1234", "trustno12345", "starwars1234", "whatever1234",
    "111111111111", "000000000000", "aaaaaaaaaaaa", "qazwsxedcrfv",
)

internal fun passwordProblem(password: String, first: Boolean): String? {
    val size = password.codePointCount(0, password.length)
    if (first && size !in 12..256) return "新密码需要 12–256 个字符。"
    if (size !in 1..256) return "请输入有效的管理员密码。"
    val distinct = mutableSetOf<Int>()
    var i = 0
    while (i < password.length) {
        val cp = password.codePointAt(i)
        if (cp in 0xD800..0xDFFF) return "请检查密码中的字符。"
        if (first) distinct += cp
        i += Character.charCount(cp)
    }
    if (!first) return null
    if (distinct.size < 4) return "新密码至少要有 4 个不同的字符。"
    if (password.lowercase() in weak) return "请勿使用常见弱密码。"
    return null
}

internal enum class GrantOutcome {
    Ready, Cancelled, SignInRequired, InvalidRecord, Unconfirmed, NotSent, PeerMismatch, AlreadyEnrolled, ClockCheckRequired,
}

private fun JsonObject.requiredText(field: String): String =
    (get(field) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
        ?: error("invalid response field")
private fun JsonObject.requiredInt(field: String): Long =
    (get(field) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: error("invalid integer")
private fun JsonObject.bytes(field: String, length: Int): ByteArray {
    val value = requiredText(field)
    check(value.length == ((length + 2) / 3) * 4)
    val decoded = Base64.Default.decode(value)
    check(decoded.size == length && Base64.Default.encode(decoded) == value)
    return decoded
}

private fun coordinate(value: BigInteger): ByteArray {
    require(value.signum() >= 0 && value.bitLength() <= 256)
    val src = value.toByteArray()
    return ByteArray(32).also { src.copyInto(it, (32 - src.size).coerceAtLeast(0), (src.size - 32).coerceAtLeast(0)) }
}

/** Only parses DER produced by the native ECDSA provider. Core expects low-S raw r||s. */
private fun lowS(der: ByteArray, order: BigInteger): ByteArray {
    require(der.size in 8..72 && der[0].toInt() == 48 && der[1].toInt() == der.size - 2)
    var offset = 2
    fun integer(): ByteArray {
        check(offset + 2 <= der.size && der[offset++].toInt() == 2)
        val len = der[offset++].toInt()
        check(len in 1..33 && offset + len <= der.size)
        val value = BigInteger(der.copyOfRange(offset, offset + len))
        check(value.signum() > 0 && value < order)
        offset += len
        return coordinate(value)
    }
    val raw = integer() + integer()
    check(offset == der.size)
    return AdminBindCrypto.lowSNormalize(raw)
}

/**
 * Single process-wide owner. Android factory supplies non-exportable hardware key handles;
 * Desktop uses Ed25519 software keys only, never claiming hardware-backed status.
 * Do not expose this object to JS.
 * No enrollment on refresh failure: recover by password + the existing device key instead.
 */
internal class NativeAdminGrant(
    private val peer: AdminPeer,
    private val pair: KeyPair,
    private val wrappingKey: SecretKey,
    private val journal: SealedJournal,
    private val channel: NativeAdminChannel,
    private val hardware: Boolean,
    private val now: () -> Long = ::epochNowSeconds,
) {
    private companion object {
        val exclusive = Mutex()
    }
    private val pub = pair.public
    private val rawPublic = if (pub is ECPublicKey) {
        require(pub.params.order.toString(16) == "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551")
        byteArrayOf(4) + coordinate(pub.w.affineX) + coordinate(pub.w.affineY)
    } else {
        // RFC 8410 SubjectPublicKeyInfo: id-Ed25519, no parameters, 32 raw bytes.
        require(!hardware && pub.algorithm in setOf("EdDSA", "Ed25519"))
        val spki = pub.encoded
        require(spki.size == 44 && spki.copyOf(12).toHexString() == "302a300506032b6570032100")
        spki.copyOfRange(12, 44)
    }
    val device = adminSha256(rawPublic).take(16)
    private val aad = "vade-admin-refresh-v1\n${peer.scope}\n$device\n${adminSha256(rawPublic)}".encodeToByteArray()
    private class Refresh(val token: String, val jti: String, val issued: Long)
    private class Access(
        val token: String, val issued: Long, val ttl: Long, val mark: TimeMark,
        val seal: String, val generation: Any = Any(),
    )
    private val memory = AtomicReference<Access?>(null)
    @Volatile private var retired = false
    internal data class Metadata(val deviceId: String, val expiresAt: Long)
    private fun valid(value: Access) = now() in value.issued until (value.issued + value.ttl) &&
        value.mark.elapsedNow() < value.ttl.seconds

    private fun access(): Access? {
        if (retired) return null
        val value = memory.get() ?: return null
        if (!valid(value)) {
            memory.compareAndSet(value, null)
            return null
        }
        return value.takeIf { !retired && memory.get() === value }
    }
    /** Identity, not an expiry comparison. Neither this check nor the form retains a bearer. */
    fun zipGenerationCheck(owner: AdminPeer): () -> Boolean {
        val bound = java.lang.ref.WeakReference(access())
        return { owner == peer && bound.get()?.let { access() === it } == true }
    }
    fun metadata(): Metadata? = access()?.let { Metadata(device, it.issued + it.ttl) }
    fun bearerFor(owner: AdminPeer): String? = if (owner == peer) access()?.token else null
    fun reject(token: String): Boolean {
        val old = memory.get() ?: return false
        return old.token == token && memory.compareAndSet(old, null)
    }
    fun retire() { retired = true; memory.set(null) }
    fun dropAccess() { memory.set(null) }

    private fun persist(next: Refresh?): String {
        // A protected tombstone before issuing a rotation prevents replay of a grant with
        // unknown server outcome. An interrupted operation requires same-key login.
        val plain = if (next == null) "pending".encodeToByteArray()
            else "${next.issued}\n${next.jti}\n${next.token}".encodeToByteArray()
        try {
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.ENCRYPT_MODE, wrappingKey)
            check(aes.iv.size == 12)
            aes.updateAAD(aad)
            val sealed = byteArrayOf(1) + aes.iv + aes.doFinal(plain)
            journal.replace(sealed)
            check(journal.read()?.contentEquals(sealed) == true)
            return adminSha256(sealed)
        } finally { plain.fill(0) }
    }

    private fun restore(blob: ByteArray? = journal.read()): Refresh? {
        blob ?: return null
        check(blob.size in 30..256 && blob[0].toInt() == 1)
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, blob, 1, 12))
        aes.updateAAD(aad)
        val bytes = aes.doFinal(blob, 13, blob.size - 13)
        try {
            val body = bytes.decodeToString(throwOnInvalidSequence = true)
            if (body == "pending") return null
            val fields = body.split('\n')
            check(fields.size == 3 && jtiFormat.matches(fields[1]) && refreshFormat.matches(fields[2]))
            val issued = fields[0].toLongOrNull() ?: error("invalid grant")
            val current = now()
            if (issued < 0 || current < issued || current - issued >= MAX_REFRESH_AGE) return null
            return Refresh(fields[2], fields[1], issued)
        } finally { bytes.fill(0) }
    }

    // Impossible to ask the key to sign an arbitrary text/document. Device + origin are
    // taken only from the pinned owner. Enrollment follows the authenticated hello check.
    private sealed interface Purpose {
        class Enrollment(val challenge: ByteArray) : Purpose
        class Login(val challenge: ByteArray) : Purpose
        class Rotation(val grant: Refresh) : Purpose
    }

    private suspend fun proof(purpose: Purpose): String {
        currentCoroutineContext().ensureActive()
        check(!retired)
        val message = when (purpose) {
            is Purpose.Enrollment -> purpose.challenge.also { check(it.size == 32) }
            is Purpose.Login -> {
                check(purpose.challenge.size == 32)
                val canonical = Base64.Default.encode(purpose.challenge)
                "vade-admin-v2\n$canonical\n${peer.address}".encodeToByteArray()
            }
            is Purpose.Rotation -> {
                check(jtiFormat.matches(purpose.grant.jti))
                "vade-admin-v2\nrefresh\n${purpose.grant.jti}\n$device".encodeToByteArray()
            }
        }
        val algorithm = if (pub is ECPublicKey) "SHA256withECDSA" else "Ed25519"
        val signing = Signature.getInstance(algorithm)
        signing.initSign(pair.private)
        signing.update(message)
        val der = signing.sign()
        val checkSig = Signature.getInstance(algorithm)
        checkSig.initVerify(pub)
        checkSig.update(message)
        check(checkSig.verify(der))
        return Base64.Default.encode(if (pub is ECPublicKey) lowS(der, pub.params.order)
            else der.also { check(it.size == 64) })
    }

    private fun publish(
        reply: JsonObject, previous: Refresh? = null, current: () -> Boolean = { true },
    ): GrantOutcome {
        check(reply.requiredText("mode") == "device")
        if ("device_id" in reply) check(reply.requiredText("device_id") == device)
        val refresh = reply.requiredText("refresh_token")
        val jti = reply.requiredText("refresh_jti")
        val access = reply.requiredText("access_token")
        val ttl = reply.requiredInt("expires_in")
        check(refreshFormat.matches(refresh) && jtiFormat.matches(jti) && accessFormat.matches(access))
        check(ttl > 0 && refresh != previous?.token && jti != previous?.jti)
        val issued = now()
        check(issued in 0..Long.MAX_VALUE - MAX_REFRESH_AGE)
        check(!retired && current())
        val seal = persist(Refresh(refresh, jti, issued))
        check(!retired && current())
        memory.set(Access(access, issued, ttl.coerceAtMost(900L), TimeSource.Monotonic.markNow(), seal))
        return GrantOutcome.Ready
    }

    /** A review is scoped to the exact access generation, even across renewal on the same key. */
    fun review(lease: Any, action: AdminAccountAction): AdminAccountReview? =
        access()?.takeIf { peer == channel.peer }?.let {
            AdminAccountReview(action, lease, it.generation, peer.scope, peer.address, device, peer.identity, peer.leaf)
        }

    /**
     * Serialize against login and refresh. Only after TLS verification, reserve this grant
     * (late business 401s cannot claim it) and durably tombstone the matching refresh record.
     * A lost response, cancellation after sending or uncertain write must require same-key login.
     */
    suspend fun account(
        lease: Any, request: AdminAccountRequest, current: () -> Boolean, endLogin: (String) -> Unit,
    ): AccountResult = exclusive.withLock {
        val review = request.review
        val prior = access()
        fun active() = !retired && peer == channel.peer && current()
        if (prior == null || review.lease !== lease || review.generation !== prior.generation ||
            review.scope != peer.scope || !active() || !review.consumed.compareAndSet(false, true))
            return@withLock AccountResult.Stale

        val context = currentCoroutineContext()
        var reserved = false
        var sent = false
        var marker: String? = null
        var writing = false
        var result = AccountResult.Unknown
        try {
            val sealed = journal.read()
            val previous = if (sealed != null && adminSha256(sealed) == prior.seal) restore(sealed) else null
            if (previous == null || sealed == null) {
                result = AccountResult.SignIn
                memory.compareAndSet(prior, null)
                return@withLock result
            }
            fun verified() {
                context.ensureActive()
                check(sent && active() && valid(prior) && memory.get() == null &&
                    marker != null && marker == journal.read()?.let(::adminSha256))
            }
            val reply = try {
                channel.account(request, prior.token) {
                    context.ensureActive()
                    check(!reserved && active() && access() === prior && journal.read()?.contentEquals(sealed) == true)
                    check(memory.compareAndSet(prior, null))
                    reserved = true
                    marker = persist(null)
                    context.ensureActive()
                    check(active())
                    sent = true
                }
            } catch (denied: AccountRejected) {
                verified()
                if (!denied.result.endLogin) {
                    // AUTH_FAILED is intentionally ambiguous: a wrong old password need not
                    // destroy a still-valid login. Only an exact, typed denial can restore it.
                    writing = true
                    journal.replace(sealed)
                    check(active() && valid(prior) && journal.read()?.contentEquals(sealed) == true)
                    check(memory.compareAndSet(null, prior))
                    writing = false
                }
                result = denied.result
                return@withLock result
            }
            verified()
            check(reply["ok"] == JsonPrimitive(true))
            result = when (review.action) {
                AdminAccountAction.Password -> {
                    check(reply.keys - "device_id" == setOf("ok", "access_token", "refresh_token", "refresh_jti",
                        "csrf_token", "mode", "expires_in"))
                    check(reply.requiredText("access_token") != prior.token)
                    check(reply.requiredText("csrf_token").matches(Regex("[A-Za-z0-9_-]{32}")))
                    check(reply.requiredInt("expires_in") in 1L..900L)
                    writing = true
                    publish(reply, previous, ::active)
                    check(active())
                    writing = false
                    AccountResult.Changed
                }
                AdminAccountAction.LogoutCurrent -> {
                    check(reply.keys == setOf("ok"))
                    AccountResult.LoggedOutCurrent
                }
                AdminAccountAction.LogoutAll -> {
                    check(reply.keys == setOf("ok", "revoked") && reply.requiredInt("revoked") >= 0)
                    AccountResult.LoggedOut
                }
            }
            result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            result = when {
                sent -> AccountResult.Unknown
                reserved -> AccountResult.SignIn
                else -> AccountResult.Unsent
            }
            result
        } finally {
            if (reserved && result.endLogin) {
                memory.set(null)
                // The pre-send tombstone is already durable unless a replacement began.
                if (writing) runCatching { persist(null) }
            }
            if (result.endLogin && (reserved || result == AccountResult.SignIn) && current())
                endLogin(result.message)
        }
    }

    private suspend fun guarded(op: suspend () -> GrantOutcome): GrantOutcome = exclusive.withLock {
        if (retired || peer != channel.peer) return@withLock GrantOutcome.PeerMismatch
        try { op() }
        catch (e: CancellationException) { throw e }
        catch (e: BindRejected) { throw e }
        catch (_: Exception) { GrantOutcome.Unconfirmed }
    }

    suspend fun resume(): GrantOutcome = guarded {
        if (access() != null) return@guarded GrantOutcome.Ready
        val old = try { restore() } catch (_: Exception) { return@guarded GrantOutcome.InvalidRecord }
            ?: return@guarded GrantOutcome.SignInRequired
        val signature = proof(Purpose.Rotation(old))
        // DNS, connect, PKIX, hostname and leaf failures are definitely unsent. The
        // synchronized interceptor commits the tombstone before releasing request bytes.
        var committed = false
        val response = try {
            channel.rotate(buildJsonObject {
                put("refresh_token", old.token)
                put("signature", signature)
            }) {
                check(!retired && !committed)
                committed = true
                persist(null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@guarded if (committed) GrantOutcome.Unconfirmed else GrantOutcome.NotSent
        }
        check(committed)
        publish(response, old)
    }

    /** Native password prompt only. Null is cancellation. No JSON can indicate approval. */
    suspend fun signIn(prompt: suspend (AdminPeer) -> String?): GrantOutcome = guarded {
        val started = TimeSource.Monotonic.markNow()
        val response = channel.challenge()
        val id = response.requiredText("challenge_id")
        check(Regex("[a-zA-Z0-9_-]{24}").matches(id))
        val challenge = response.bytes("challenge", 32)
        val received = now()
        val expires = response.requiredInt("expires_at")
        if (received < 0 || expires <= received || expires - received > 60)
            return@guarded GrantOutcome.ClockCheckRequired
        val password = prompt(peer) ?: return@guarded GrantOutcome.Cancelled
        check(password.codePointCount(0, password.length) in 1..256 && now() in received until expires &&
            started.elapsedNow() < (expires - received).seconds)
        val sig = proof(Purpose.Login(challenge))
        memory.set(null)
        persist(null)
        val reply = channel.login(buildJsonObject {
            put("password", password); put("challenge_id", id); put("device_id", device); put("signature", sig)
        })
        publish(reply)
    }

    /**
     * Never invoked by resume. A fresh, explicitly approved enrollment only. A journal,
     * including a pending one, prevents silent re-binding or burning another invitation.
     */
    suspend fun enroll(
        ticket: String, prepared: NativeHello? = null, prompt: suspend (AdminPeer, Boolean) -> String?,
    ): GrantOutcome = guarded {
        if (journal.read() != null) return@guarded GrantOutcome.AlreadyEnrolled
        check(normalizeTicket(ticket) == ticket)
        val started = prepared?.started ?: TimeSource.Monotonic.markNow()
        val hello = prepared ?: NativeHello.verify(peer, ticket, started, channel.bindInfo(ticket), now())
        check(hello.peer == peer && hello.ticket == ticket)
        val challenge = hello.challenge()
        val kex = hello.kex()
        val deadline = hello.deadline
        val firstSetup = hello.firstSetup
        check(now() < deadline && started.elapsedNow() < 60.seconds)
        val password = prompt(peer, firstSetup) ?: return@guarded GrantOutcome.Cancelled
        check(passwordProblem(password, firstSetup) == null && now() < deadline && started.elapsedNow() < 60.seconds)
        val sig = proof(Purpose.Enrollment(challenge))
        val plain = buildJsonObject {
            put("password", password); put("device_pub", Base64.Default.encode(rawPublic))
            put("alg", if (pub is ECPublicKey) "p256" else "ed25519"); put("sig", sig); put("ts", now())
            put("label", if (pub is ECPublicKey) "Vade Android" else "Vade Desktop")
            put("hardware_backed", hardware)
        }.toString().encodeToByteArray()
        val envelope = try {
            AdminBindCrypto.sealEnvelope(peer.identity.take(16), ticket, challenge, kex, plain)
        } finally { plain.fill(0) }
        check(now() < deadline && started.elapsedNow() < 60.seconds)
        persist(null)
        val reply = channel.bind(buildJsonObject {
            put("ticket", ticket); put("eph_pub", Base64.Default.encode(envelope.ephPub))
            put("nonce", Base64.Default.encode(envelope.nonce)); put("ct", Base64.Default.encode(envelope.ciphertext))
        })
        check(reply.requiredText("device_id") == device)
        publish(reply)
    }
}


/** One exact authenticated hello, never rebuilt from data supplied by a WebView or an Intent. */
internal class NativeHello private constructor(
    val peer: AdminPeer, val ticket: String, val started: TimeMark,
    private val kex: ByteArray, private val challenge: ByteArray, val deadline: Long, val firstSetup: Boolean,
) {
    fun kex() = kex.copyOf()
    fun challenge() = challenge.copyOf()
    companion object {
        suspend fun verify(
            peer: AdminPeer, ticket: String, started: TimeMark, info: JsonObject, now: Long,
        ): NativeHello {
            check(normalizeTicket(ticket) == ticket)
            val publicKey = info.bytes("core_pub", 32)
            check(adminSha256(publicKey) == peer.identity && info.requiredText("fp8") == peer.identity.take(16))
            val kex = info.bytes("kex_pub", 32)
            val challenge = info.bytes("challenge", 32)
            val fields = listOf("vade-bind-hello-v1", info.requiredText("kex_pub"), info.requiredText("challenge"),
                adminSha256(ticket.encodeToByteArray()), peer.address.substringAfter("://"))
            val verifier = CryptographyProvider.Default.get(EdDSA).publicKeyDecoder(EdDSA.Curve.Ed25519)
                .decodeFromByteArray(EdDSA.PublicKey.Format.RAW, publicKey).signatureVerifier()
            check(verifier.tryVerifySignature(fields.joinToString("\n").encodeToByteArray(), info.bytes("hello_sig", 64)))
            val deadline = info.requiredInt("expires_at")
            val firstSetup = (info["setup_required"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                ?: error("invalid setup flag")
            check(now < deadline && started.elapsedNow() < 60.seconds)
            return NativeHello(peer, ticket, started, kex, challenge, deadline, firstSetup)
        }
    }
}
