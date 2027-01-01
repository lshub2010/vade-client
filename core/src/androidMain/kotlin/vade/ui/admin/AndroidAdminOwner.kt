package vade.ui.admin

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Only public metadata, never refresh/JTI or the signer's private handle. */
class AndroidAdminState internal constructor(
    val message: String,
    val client: AdminClient? = null,
    val address: String? = null,
    val deviceId: String? = null,
    val canLogin: Boolean = false,
    val pending: Boolean = false,
    val busy: Boolean = false,
    val canRetry: Boolean = false,
    val indexUnreadable: Boolean = false,
) {
    val canPrepareInvite: Boolean get() = !busy && !pending && !indexUnreadable

    internal companion object {
        fun unreadable() = AndroidAdminState(
            "无法核验本机的管理身份记录。为保留原登记，已暂停绑定和登录。",
            canRetry = true, indexUnreadable = true,
        )
    }
}

/** Single-owner Android façade. No data-plane source, pairing store, draft vault or JS dependency. */
class AndroidAdminOwner(context: Context) {
    private companion object {
        // Also serialize changes across overlapping Activity lifetimes.
        val changes = Mutex()
        val foreground = AtomicReference<AndroidAdminOwner?>(null)
    }
    private val app = context.applicationContext
    private val directory by lazy { AndroidAdminIndex(app) }
    private val index = AdminIndexGate { directory.read() }
    private val live = MutableStateFlow(AndroidAdminState("正在核对管理面身份", busy = true))
    val state: StateFlow<AndroidAdminState> = live.asStateFlow()
    @Volatile private var closed = false
    @Volatile private var lease: Lease? = null

    private class Lease(val slot: AdminSlot, val grant: NativeAdminGrant) {
        val enabled = AtomicBoolean(true)
        val accountLease = Any()
    }

    /** Called from the new Activity before a background restore can start. */
    fun activate() {
        check(!closed)
        foreground.getAndSet(this)?.takeIf { it !== this }?.close()
    }

    private fun detach() {
        lease?.enabled?.set(false)
        lease = null
        live.value.client?.close()
    }

    private fun show(
        message: String, slot: AdminSlot? = null, pending: Boolean = false,
        canLogin: Boolean = false, canRetry: Boolean = false,
    ) {
        detach()
        if (!closed) live.value = AndroidAdminState(message, address = slot?.peer?.address,
            deviceId = slot?.device, canLogin = canLogin, pending = pending, canRetry = canRetry)
    }

    private fun blockIndex(): String {
        detach()
        val blocked = AndroidAdminState.unreadable()
        if (!closed) live.value = blocked
        return blocked.message
    }

    private fun own(slot: AdminSlot): NativeAdminGrant {
        val handle = checkNotNull(AndroidAdminVault.restore(app, slot.peer))
        check(handle.device == slot.device)
        return handle
    }

    private fun isActive(owner: Lease) =
        !closed && foreground.get() === this && owner.enabled.get() && lease === owner

    private fun publish(slot: AdminSlot, handle: NativeAdminGrant) {
        check(handle.device == slot.device && handle.metadata() != null)
        detach()
        if (closed) return
        val owner = Lease(slot, handle)
        val target = slot.peer
        fun token() = if (isActive(owner)) handle.bearerFor(target) else null
        val api = AdminClient(
            baseUrl = target.address,
            tokenProvider = ::token,
            http = PinnedAdminChannel.business(target) { isActive(owner) },
            streamHttp = PinnedAdminChannel.nodeStream(target) { isActive(owner) },
            resolveForRequest = {
                if (!isActive(owner)) null else token() ?: withContext(Dispatchers.IO) {
                    changes.withLock {
                        if (!isActive(owner)) return@withLock null
                        val attempt = handle.resume()
                        if (attempt != GrantOutcome.Ready) {
                            if (isActive(owner)) blocked(slot, false, attempt)
                            null
                        } else token()
                    }
                }
            },
            rejectedToken = { rejected ->
                // No replay; a late 401 may not invalidate a newer token/owner.
                if (isActive(owner) && handle.reject(rejected)) {
                    val current = live.value
                    if (isActive(owner) && current.client != null && owner.enabled.compareAndSet(true, false) &&
                        live.compareAndSet(current, AndroidAdminState("管理登录已失效，请重新验证。",
                            address = target.address, deviceId = slot.device, canLogin = true)))
                        current.client.close()
                }
            },
        )
        api.skillInstall?.bindArchive(target, handle) { isActive(owner) && live.value.client === api }
        if (closed) { api.close(); return }
        lease = owner
        live.value = AndroidAdminState("硬件密钥已绑定", api, target.address, slot.device, canLogin = true)
    }

    private suspend fun recover(slots: AdminSlots, withPassword: String? = null): String {
        val slot = slots.pending ?: slots.active
        if (slot == null) {
            // Never inspect legacy preferences, not even to guess the endpoint.
            val message = "请使用管理员邀请绑定。旧版管理凭据不能安全续期，需重新绑定；原记录不会自动删除，聊天配对不受影响。"
            show(message)
            return message
        }
        val handle = try { own(slot) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val error = "无法核验原证书或硬件密钥。请检查证书有效期、主机名与设备状态，未替换已有登记。"
            show(error, slot, slots.pending != null, canLogin = true)
            return error
        }
        val outcome = if (withPassword == null) handle.resume() else handle.signIn { withPassword }
        if (outcome == GrantOutcome.Ready) {
            if (slots.pending != null) directory.save(AdminSlots(active = slot))
            publish(slot, handle)
            return "管理登录已恢复，未重复登记设备。"
        }
        return blocked(slot, slots.pending != null, outcome)
    }

    private fun blocked(slot: AdminSlot, pending: Boolean, outcome: GrantOutcome): String {
        val message = when {
            outcome == GrantOutcome.NotSent -> "尚未发送续期请求。请检查网络、HTTPS 证书有效期与原证书指纹，再重试。"
            outcome == GrantOutcome.ClockCheckRequired -> "登录挑战有效期无法确认，未提交密码。请检查系统时间后再试。"
            pending -> "上次登记结果待核对。请先用同一设备密钥登录，避免重复占用设备名额。"
            outcome == GrantOutcome.InvalidRecord -> "本机凭据无法核验，请使用原设备密钥重新登录。"
            outcome == GrantOutcome.SignInRequired -> "需要验证管理员密码，不需要新的邀请。"
            else -> "无法确认管理登录，请核对证书和网络，再用原设备密钥登录。"
        }
        show(message, slot, pending, canLogin = true, canRetry = outcome == GrantOutcome.NotSent)
        return message
    }

    suspend fun restore(): String = action(recheck = true) { recover(index.read(recheck = true)) }

    /** Same owner only; a rejected session requires explicit sign-in, never a background replay. */
    suspend fun resumeFor(expected: AdminClient) {
        action {
            val owner = lease
            if (owner == null || !isActive(owner) || live.value.client !== expected || expected.hasToken)
                return@action live.value.message
            val slots = index.read()
            if (slots.pending != null || slots.active != owner.slot) {
                val current = slots.pending ?: slots.active
                show("管理身份已变更，请重新核对。", current, slots.pending != null,
                    canLogin = current != null, canRetry = true)
                return@action live.value.message
            }
            recover(slots)
        }
    }

    fun reviewAccount(expected: AdminClient, action: AdminAccountAction): AdminAccountReview? {
        val bound = lease ?: return null
        if (!isActive(bound) || live.value.client !== expected) return null
        return bound.grant.review(bound.accountLease, action)
    }

    suspend fun confirmAccount(expected: AdminClient, request: AdminAccountRequest): String = action {
        val bound = lease ?: return@action AccountResult.Stale.message
        fun current() = isActive(bound) && live.value.client === expected
        if (!current()) return@action AccountResult.Stale.message
        val saved = index.read()
        if (saved.pending != null || saved.active != bound.slot) return@action AccountResult.Stale.message
        bound.grant.account(bound.accountLease, request, ::current) { message ->
            // Drop this management client (including SSE), not the hardware key, slot or chat pairing.
            if (current()) show(message, bound.slot, canLogin = true)
        }.message
    }

    /** Must follow a native confirmation displaying the exact saved address and device. */
    suspend fun login(address: String, device: String, password: String): String = action {
        val saved = index.read()
        val slot = saved.pending ?: saved.active
        check(slot != null && slot.peer.address == address && slot.device == device)
        recover(saved, password)
    }

    /** Recheck the authenticated index before either preflight. The UI is not the trust boundary. */
    private suspend fun <T> prepare(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        changes.withLock {
            check(!closed && foreground.get() === this@AndroidAdminOwner)
            try { index.forInvite(live.value) } catch (failure: AdminIndexUnavailable) {
                blockIndex()
                throw failure
            }
            check(!closed && foreground.get() === this@AndroidAdminOwner)
            block()
        }
    }

    suspend fun inspectCertificate(invite: BindUri): AdminCertificateReview =
        prepare { PinnedAdminChannel.inspectCertificate(invite) }

    /** Only after the native certificate review. No password is needed to verify the hello. */
    suspend fun inspectIdentity(cert: AdminCertificateReview): AdminIdentityReview =
        prepare { AdminIdentityReview(PinnedAdminChannel.inspectIdentity(cert)) }

    /** Only after a second native confirmation for this exact verified hello. */
    suspend fun enroll(review: AdminIdentityReview, password: String): String = action {
        check(review.consumed.compareAndSet(false, true))
        val hello = review.hello
        passwordProblem(password, hello.firstSetup)?.let { return@action it }
        val existing = index.forInvite(live.value)
        if (existing.active?.peer?.address == hello.peer.address)
            return@action "该地址已有登记。请先用原密钥登录，只有原设备已撤销时才重新绑定。"
        if (hello.started.elapsedNow() >= 60.seconds || epochNowSeconds() >= hello.deadline)
            return@action "身份核验已超时，尚未提交绑定。请检查系统时间后再试。"
        val handle = AndroidAdminVault.createAfterNativeConfirmation(app, hello.peer)
        val slot = AdminSlot(hello.peer, handle.device)
        // Save a recoverable pointer before any request that can consume the invitation.
        directory.save(existing.copy(pending = slot), newEnrollment = true)
        val result = try {
            handle.enroll(hello.ticket, hello) { _, _ -> password }
        } catch (rejected: BindRejected) {
            directory.save(existing)
            AndroidAdminVault.retire(slot.peer)
            return@action when (rejected.code) {
                "BIND_DEVICE_LIMIT" -> "设备名额已满，请先在管理面核对并撤销不用的设备。"
                "BIND_CLOCK_SKEW" -> "请校准本机时间后重新核验。"
                "INVALID_ARGUMENT" -> "服务器拒绝了新密码，未登记设备。请重新核验邀请并改用更安全的密码。"
                "BIND_UNAUTHORIZED" -> "邀请或管理员密码未通过，请核对后重试。"
                else -> "服务器拒绝了本次绑定，请核对管理面状态。"
            }
        }
        if (result != GrantOutcome.Ready) {
            show("本次登记结果待核对，请先用相同设备密钥登录。", slot, pending = true, canLogin = true)
            return@action live.value.message
        }
        directory.save(AdminSlots(active = slot))
        publish(slot, handle)
        existing.active?.let { AndroidAdminVault.retire(it.peer) }
        if (hello.firstSetup) "已设置管理员密码并登记此设备。" else "已验证管理员密码并登记此设备。"
    }

    /** Only after a server-confirmed self-revocation or explicit native user confirmation
     * that this particular registration is lost. No old secure/legacy record is erased. */
    suspend fun retireConfirmed(address: String, device: String): String = action {
        val slots = index.read()
        val slot = slots.pending ?: slots.active
        check(slot != null && slot.device == device && slot.peer.address == address)
        show("原管理身份已停用。")
        AndroidAdminVault.retire(slot.peer)
        val next = if (slots.pending == null) AdminSlots() else slots.copy(pending = null)
        directory.save(next)
        if (next.active != null) recover(next) else "原记录不会自动恢复，请使用新邀请重新绑定。"
    }

    private suspend fun action(
        recheck: Boolean = false, block: suspend () -> String,
    ): String = withContext(Dispatchers.IO) {
        changes.withLock {
            if (closed || foreground.get() !== this@AndroidAdminOwner) return@withLock "已离开本次管理操作。"
            if (live.value.indexUnreadable && !recheck) return@withLock live.value.message
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AdminIndexUnavailable) { blockIndex() }
            catch (_: Exception) {
                val message = "无法核验管理身份。请检查硬件密钥、证书与连接，未自动替换原密钥。"
                val slots = try { index.read() } catch (_: AdminIndexUnavailable) {
                    return@withLock blockIndex()
                }
                val slot = slots.pending ?: slots.active
                show(message, slot, slots.pending != null, canLogin = slot != null, canRetry = true)
                message
            }
        }
    }

    fun close() {
        closed = true
        foreground.compareAndSet(this, null)
        detach()
        live.value = AndroidAdminState("当前管理身份已停用。")
    }
}
