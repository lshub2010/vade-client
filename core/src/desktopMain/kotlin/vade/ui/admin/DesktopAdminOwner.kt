package vade.ui.admin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import vade.ui.platform.DesktopSecretFile

/**
 * Native desktop only. Software Ed25519 is labelled as such and has no extra
 * privileges. The encrypted local identity can sign in again after a restart;
 * there is no persistent refresh credential until an OS keychain is available.
 */
class DesktopAdminOwner(
    private val openFile: (String) -> DesktopSecretFile = { endpoint ->
        DesktopSecretFile.forPurpose("admin-" + adminSha256(endpoint.encodeToByteArray()).take(24))
    },
) {
    private val live = MutableStateFlow<WorkspaceAdminAccess?>(null)
    val state: StateFlow<WorkspaceAdminAccess?> = live.asStateFlow()
    private val changes = Mutex()
    private val closed = AtomicBoolean()
    private val owner = AtomicReference<Lease?>()

    private class Lease(val grant: NativeAdminGrant) {
        val accountLease = Any()
        lateinit var client: AdminClient
        fun retire() { grant.retire(); client.close() }
    }

    suspend fun inspectCertificate(invite: BindUri): AdminCertificateReview {
        check(!closed.get() && owner.get() == null)
        return PinnedAdminChannel.inspectCertificate(invite)
    }

    suspend fun inspectIdentity(review: AdminCertificateReview): AdminIdentityReview {
        check(!closed.get() && owner.get() == null)
        return AdminIdentityReview(PinnedAdminChannel.inspectIdentity(review))
    }

    suspend fun enroll(review: AdminIdentityReview, password: String, localPassword: CharArray): String =
        action {
            check(review.problem(password) == null && review.consumed.compareAndSet(false, true))
            val hello = review.hello
            val peer = hello.peer
            val file = openFile(peer.address)
            val identity = if (file.exists) {
                DesktopAdminKey.read(file, localPassword).also {
                    // No rotation or silent trust replacement. A new hello has a fresh epoch.
                    check(it.peer.copy(epoch = peer.epoch) == peer)
                }
            } else {
                DesktopAdminKey.create(file, peer, localPassword)
            }
            val grant = grant(peer, identity.pair)
            val outcome = try {
                grant.enroll(hello.ticket, hello) { _, _ -> password }
            } catch (reject: BindRejected) {
                grant.retire()
                return@action when (reject.code) {
                    "BIND_CLOCK_SKEW" -> "请校准本机时间，再重新核验邀请。"
                    "BIND_DEVICE_LIMIT" -> "管理设备名额已满，请先核对已登记的设备。"
                    "BIND_UNAUTHORIZED" -> "邀请或管理员密码无效，请核对后重新验证。"
                    "INVALID_ARGUMENT" -> "管理员密码未满足服务端要求，请重新核验邀请。"
                    else -> "服务器拒绝本次登记。"
                }
            }
            if (outcome != GrantOutcome.Ready) {
                grant.retire()
                return@action "登记结果未确认。请先用已保留的本机密钥登录，不要重复登记。"
            }
            publish(peer, grant)
            "已验证管理服务并登记本机软件密钥。"
        }

    suspend fun signIn(address: String, password: String, localPassword: CharArray): String =
        action {
            val endpoint = requireNotNull(parseAdminEndpoint(address))
            require(endpoint.isSecure && endpoint.baseUrl == address && passwordProblem(password, false) == null)
            val key = DesktopAdminKey.read(openFile(address), localPassword)
            check(key.peer.address == address)
            val grant = grant(key.peer, key.pair)
            val result = grant.signIn { password }
            if (result != GrantOutcome.Ready) {
                grant.retire()
                return@action if (result == GrantOutcome.ClockCheckRequired) "请检查系统时间后再登录。"
                    else "未能登录。请核对管理员密码、证书和本机设备登记。"
            }
            publish(key.peer, grant)
            "已用原设备密钥登录。"
        }

    private suspend fun action(block: suspend () -> String): String = withContext(Dispatchers.IO) {
        changes.withLock {
            check(!closed.get() && owner.get() == null)
            try { block() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { "未能核验本机密钥或管理服务，未替换已有身份。请检查本机口令和可信地址。" }
        }
    }

    private fun grant(peer: AdminPeer, pair: KeyPair): NativeAdminGrant {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val journal = object : SealedJournal {
            private var value: ByteArray? = null
            override fun read() = value?.copyOf()
            override fun replace(sealed: ByteArray) { value?.fill(0); value = sealed.copyOf() }
        }
        return NativeAdminGrant(peer, pair, key, journal, PinnedAdminChannel(peer), hardware = false)
    }

    private suspend fun publish(peer: AdminPeer, grant: NativeAdminGrant) {
        currentCoroutineContext().ensureActive()
        val lease = Lease(grant)
        fun active() = !closed.get() && owner.get() === lease
        fun token() = if (active()) grant.bearerFor(peer) else null
        lease.client = AdminClient(
            peer.address, ::token, PinnedAdminChannel.business(peer, ::active),
            streamHttp = PinnedAdminChannel.nodeStream(peer, ::active),
            resolveForRequest = {
                if (!active()) null else token() ?: withContext(Dispatchers.IO) {
                    if (active() && grant.resume() == GrantOutcome.Ready) token()
                    else { invalidate(lease); null }
                }
            },
            rejectedToken = { if (active() && grant.reject(it)) invalidate(lease) },
        )
        lease.client.skillInstall?.bindArchive(peer, grant) { active() && live.value != null }
        if (closed.get() || !owner.compareAndSet(null, lease)) {
            lease.retire()
            error("inactive management owner")
        }
        live.value = WorkspaceAdminAccess(peer.address, grant.device, HttpAdminApi(lease.client))
        if (closed.get()) invalidate(lease)
    }

    private fun invalidate(lease: Lease) {
        if (owner.compareAndSet(lease, null)) {
            live.value = null
            lease.retire()
        }
    }

    fun reviewAccount(expected: WorkspaceAdminAccess, action: AdminAccountAction): AdminAccountReview? {
        val bound = owner.get() ?: return null
        if (closed.get() || live.value !== expected) return null
        return bound.grant.review(bound.accountLease, action)
    }

    suspend fun confirmAccount(expected: WorkspaceAdminAccess, request: AdminAccountRequest): String =
        withContext(Dispatchers.IO) {
            changes.withLock {
                val bound = owner.get() ?: return@withLock AccountResult.Stale.message
                fun current() = !closed.get() && owner.get() === bound && live.value === expected
                if (!current()) return@withLock AccountResult.Stale.message
                bound.grant.account(bound.accountLease, request, ::current) {
                    if (current()) invalidate(bound)
                }.message
            }
        }

    /** Retain the desktop logout operation, now on the same typed one-shot path as Android.
     * Never follow a stale UI action to another owner, even after signing back in with the same key. */
    suspend fun logout(expected: WorkspaceAdminAccess? = live.value): Boolean =
        withContext(Dispatchers.IO) {
            changes.withLock {
                val lease = owner.get() ?: return@withLock expected == null
                fun current() = !closed.get() && owner.get() === lease && live.value === expected
                if (expected == null || !current()) return@withLock false
                // Stop native ZIP prompts/one-shot writes before logout starts, even if its reply is lost.
                lease.client.skillInstall?.stopArchive()
                try {
                    // As for a normal desktop read, renew expired access before constructing
                    // the one-shot request. A subsequent rotation invalidates this review.
                    if (lease.grant.resume() != GrantOutcome.Ready || !current()) return@withLock false
                    val review = lease.grant.review(lease.accountLease, AdminAccountAction.LogoutCurrent)
                        ?: return@withLock false
                    val request = AdminAccountRequest(review, "{}".encodeToByteArray())
                    try {
                        lease.grant.account(lease.accountLease, request, ::current) {} == AccountResult.LoggedOutCurrent
                    } finally { request.clear() }
                } finally { invalidate(lease) }
            }
        }

    fun close() {
        closed.set(true)
        owner.get()?.let(::invalidate)
        live.value = null
    }
}

/** The user-protected record is kept even if enrollment outcome is uncertain. */
internal class DesktopAdminKey private constructor(val peer: AdminPeer, val pair: KeyPair) {
    companion object {
        fun create(file: DesktopSecretFile, peer: AdminPeer, password: CharArray): DesktopAdminKey {
            val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val secret = pair.private.encoded
            val data = ByteArrayOutputStream()
            try {
                DataOutputStream(data).use {
                    it.writeUTF(peer.address); it.writeUTF(peer.identity); it.writeUTF(peer.trustRecord); it.writeUTF(peer.epoch)
                    it.writeInt(pair.public.encoded.size); it.write(pair.public.encoded)
                    it.writeInt(secret.size); it.write(secret)
                }
                val bytes = data.toByteArray()
                try { file.create(password, bytes) } finally { bytes.fill(0) }
            } finally { secret.fill(0) }
            return DesktopAdminKey(peer, pair)
        }

        fun read(file: DesktopSecretFile, password: CharArray): DesktopAdminKey {
            val bytes = file.read(password)
            try {
                DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                    val peer = AdminPeer.fromRecord(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF())
                    val factory = KeyFactory.getInstance("Ed25519")
                    val pub = factory.generatePublic(X509EncodedKeySpec(ByteArray(input.readInt().also { check(it == 44) }).also(input::readFully)))
                    val raw = ByteArray(input.readInt().also { check(it in 32..256) }).also(input::readFully)
                    val priv = try { factory.generatePrivate(PKCS8EncodedKeySpec(raw)) } finally { raw.fill(0) }
                    check(input.read() == -1)
                    val proof = Signature.getInstance("Ed25519")
                    proof.initSign(priv); proof.update(pub.encoded)
                    val signature = proof.sign()
                    proof.initVerify(pub); proof.update(pub.encoded); check(proof.verify(signature))
                    return DesktopAdminKey(peer, KeyPair(pub, priv))
                }
            } finally { bytes.fill(0) }
        }
    }
}
