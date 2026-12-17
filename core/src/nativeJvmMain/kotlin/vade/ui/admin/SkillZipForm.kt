package vade.ui.admin

import androidx.compose.runtime.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun interface ZipPost {
    suspend fun send(call: SkillZipRequest, active: () -> Boolean): SkillZipReply
}

/** Keep only digests of observed nonces for this owner. Every new panel invalidates older ones. */
internal class SkillZipOwner(
    val target: String, val identity: String, val device: String,
    private val active: () -> Boolean, private val generation: () -> (() -> Boolean), val post: ZipPost,
) : NativeSkillBinding {
    private val latest = AtomicReference<Any?>()
    private val proofs = mutableSetOf<String>()
    @Volatile private var retired = false
    fun stop() { retired = true; latest.set(null) }
    fun open(): () -> Boolean {
        val id = Any()
        val valid = generation()
        latest.set(id)
        return { !retired && latest.get() === id && active() && valid() }
    }
    @Synchronized fun fresh(tag: String): Boolean =
        proofs.size < 4096 && proofs.add(adminSha256(tag.encodeToByteArray()))
}

internal fun SkillInstallAccess.bindArchive(peer: AdminPeer, grant: NativeAdminGrant, active: () -> Boolean) {
    check(target == peer.address && archive == null)
    archive = SkillZipOwner(target, peer.identity, grant.device, active, { grant.zipGenerationCheck(peer) }) { call, live ->
        val token = checkNotNull(grant.bearerFor(peer))
        check(live())
        PinnedAdminChannel.zip(peer, call, token) { live() && token == grant.bearerFor(peer) }
    }
}

internal fun SkillInstallAccess.stopArchive() { (archive as? SkillZipOwner)?.stop() }
val SkillInstallAccess.nativeZipEnabled get() = archive is SkillZipOwner

fun SkillInstallAccess.openZip(
    name: String? = null, revision: Int? = null, current: () -> Boolean,
): SkillZipForm? {
    val owner = archive as? SkillZipOwner ?: return null
    if (name == null && revision != null || name != null &&
        !possibleZipReview(name, revision ?: return null, true, "install", "")) return null
    return SkillZipForm(owner, name, revision, current = current)
}

enum class ZipChoice { Install, Approve, Reject }
class ZipDecision internal constructor(val choice: ZipChoice, val label: String, internal val reason: String)

/** Native screen-owned state. One preview OR password attempt, one explicitly confirmed verdict. */
class SkillZipForm internal constructor(
    private val owner: SkillZipOwner, val name: String?, val revision: Int?,
    private val clock: TimeSource = TimeSource.Monotonic, private val current: () -> Boolean,
) {
    val target get() = owner.target
    val device get() = owner.device
    val identity get() = owner.identity
    private val generation = owner.open()
    @Volatile private var disposed = false
    private var stamp: TimeMark? = null
    private var snapshot: ZipSnapshot? = null
    var view by mutableStateOf<ZipView?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var seconds by mutableStateOf(0L)
        private set
    var decision by mutableStateOf<ZipDecision?>(null)
        private set
    private var visited by mutableStateOf(emptySet<ZipText>())
    var checked by mutableStateOf(false)
        private set
    var selection by mutableStateOf<SkillZipSelection?>(null)
        private set
    var success by mutableStateOf(false)
        private set
    var picking by mutableStateOf(false)
        private set

    @Volatile private var revoked = false
    private fun live(): Boolean {
        if (disposed || revoked) return false
        if (!generation() || !current()) revoked = true
        return !disposed && !revoked
    }
    private fun ready() = live() && !finished && !busy && !picking
    private fun forget() {
        selection?.clear()
        selection = null
        view = null
        stamp = null
        snapshot = null
        decision = null
        seconds = 0
        checked = false
        visited = emptySet()
        picking = false
    }
    private fun finish(message: String) {
        forget()
        finished = true
        notice = message
    }
    fun dispose() {
        disposed = true
        forget()
        finished = true
        notice = null
    }
    fun tick() {
        if (!live()) { if (!disposed) finish("管理登录已变化。请返回刷新列表再核对。"); return }
        val start = stamp ?: return
        seconds = (60L - start.elapsedNow().inWholeSeconds).coerceIn(0L, 60L)
        if (seconds == 0L) finish("本次核对已过期，请重新打开并核对原文。")
    }
    fun startPicking(): Boolean {
        if (!ready() || revision != null || view != null) return false
        forget()
        notice = null
        picking = true
        return true
    }
    fun selected(result: SkillZipSelection?, failed: Boolean = false) {
        if (!live() || !picking || finished || busy) { result?.clear(); tick(); return }
        picking = false
        selection = result
        if (failed) notice = "请选择可读的本地 .zip 文件，大小不超过 1 MiB。"
    }

    fun validPassword(value: String) = SkillZipRequest.validPassword(value)

    suspend fun preview(chosen: SkillZipSelection) {
        if (!ready() || chosen !== selection || revision != null || view != null) return
        selection = null
        inspect(SkillZipRequest.preview(chosen), chosen.sha256)
    }

    suspend fun review(password: String) {
        if (!ready() || name == null || revision == null || view != null || !validPassword(password)) return
        inspect(SkillZipRequest.review(name, revision, password), null)
    }

    private suspend fun inspect(request: SkillZipRequest, sha: String?) {
        busy = true
        val start = clock.markNow()
        notice = null
        try {
            val response = owner.post.send(request) { live() && start.elapsedNow().inWholeSeconds < 60 }
            currentCoroutineContext().ensureActive()
            if (!live()) return
            if (response.code != 200) {
                finish(when (response.code) {
                    400, 404, 405, 415, 501 -> "Core 不支持此 ZIP 流程或材料不符合规范。未降级上传。"
                    401, 403 -> "当前密码或签名设备未获核验。请返回核对管理登录。"
                    409 -> "不是可审核的本地 ZIP，或待审内容已变化。请返回刷新列表。"
                    413 -> "材料或审核响应超出大小限制。"
                    429 -> "核验过于频繁。请稍后重新打开。"
                    else -> "未收到可信的 ZIP 核对结果。请返回刷新列表。"
                })
                return
            }
            val item = withContext(Dispatchers.Default) {
                projectZip(checkNotNull(response.body), sha, name, revision)
            }
            if (!live()) return
            check(owner.fresh(item.tag))
            if (!item.view.conflict) snapshot = item
            view = item.view
            stamp = start
            tick()
        } catch (e: CancellationException) { dispose(); throw e }
        catch (_: Exception) { if (live()) finish("无法核实 ZIP 全文、凭据或管理面版本。请返回刷新列表。") }
        finally { request.bytes.fill(0); busy = false; tick() }
    }

    /** Mark only an actually composed page of this exact snapshot, never the selected index. */
    fun fileShown(item: ZipView, file: ZipText) {
        tick()
        if (ready() && view === item && file in item.files && file !in visited) visited += file
    }

    fun viewedAll(item: ZipView) = view === item && item.files.all { it in visited }

    fun acknowledge(item: ZipView, value: Boolean) {
        tick()
        if (ready() && viewedAll(item) && snapshot != null && decision == null) checked = value
    }

    fun propose(item: ZipView, choice: ZipChoice, note: String = "") {
        tick()
        if (!ready() || !checked || !viewedAll(item) || snapshot == null || decision != null) return
        if ((revision == null) != (choice == ZipChoice.Install)) return
        val reason = if (choice == ZipChoice.Reject) note.trim() else ""
        val action = when (choice) {
            ZipChoice.Install -> "确认提交待审？不会自动启用。"
            ZipChoice.Approve -> "确认批准 r$revision？该技能可能影响后续会话。"
            ZipChoice.Reject -> {
                if (reason.isBlank() || reason.length > 300 || !reason.isDocumentText()) return
                "确认驳回 r$revision 并移出待审区？\n驳回原因：$reason"
            }
        }
        decision = ZipDecision(choice, "$target\n${item.name} · SHA-256\n${item.sha256}\n$action", reason)
    }

    fun cancel() { if (!busy) finish("已取消。请重新打开并核对。") }

    suspend fun confirm(action: ZipDecision) {
        tick()
        val item = snapshot ?: return
        val start = stamp ?: return
        if (!ready() || !checked || action !== decision || !viewedAll(item.view)) return
        // Consume *before* suspension. A lost reply or a second click cannot resend this operation.
        forget()
        busy = true
        val call = SkillZipRequest.commit(item, action.choice, action.reason)
        try {
            val response = owner.post.send(call) { live() && start.elapsedNow().inWholeSeconds < 60 }
            currentCoroutineContext().ensureActive()
            if (!live()) return
            if (response.code != 200 || !verifyZipReceipt(checkNotNull(response.body), item.view, action.choice)) {
                finish(UNKNOWN)
                return
            }
            success = true
            finish(when (action.choice) {
                ZipChoice.Install -> "已提交「${item.view.name}」待审，尚未生效。返回列表，选择本地 ZIP 复核。"
                ZipChoice.Approve -> "已批准「$name」。请返回刷新列表，核对依赖和实际可用状态。"
                ZipChoice.Reject -> "已驳回「$name」待审 r$revision。"
            })
        } catch (e: CancellationException) { dispose(); throw e }
        catch (_: Exception) { if (live()) finish(UNKNOWN) }
        finally { call.bytes.fill(0); busy = false; tick() }
    }

    private companion object { const val UNKNOWN = "操作结果未确认。请先返回刷新列表，切勿重复提交。" }
}
