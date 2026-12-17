package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

private const val LEGACY_DIFF_CEILING = 20_000
private val requiredHeadings = listOf("When to Use", "Procedure", "Pitfalls", "Verification")

/** The current API may clip unified diffs at exactly 20,000 code points without a marker. */
val SkillDetail.hasCompleteDiff: Boolean
    get() = pending_revision?.let { it >= 0 } == true && pending_diff?.let {
        it.length < LEGACY_DIFF_CEILING && it.startsWith("--- ") &&
            "\n+++ " in it && "\n@@ " in it && it.isDocumentText()
    } == true

fun SkillDetail.missingHeadings(): List<String> {
    val headings = body.lineSequence().map(String::trim).filter { it.startsWith("## ") }
        .map { it.removePrefix("## ").trim().lowercase() }.toSet()
    return requiredHeadings.filterNot { it.lowercase() in headings }
}

/** Diff lines are plain text. Treat headers as metadata even when colored additions follow. */
enum class SkillLineKind { Added, Removed, Heading, Context }
fun skillLineKind(line: String): SkillLineKind = when {
    line.startsWith("--- ") || line.startsWith("+++ ") || line.startsWith("@@ ") -> SkillLineKind.Heading
    line.startsWith('+') -> SkillLineKind.Added
    line.startsWith('-') -> SkillLineKind.Removed
    else -> SkillLineKind.Context
}

/** A single detail screen. Every actionable version is read from the signed admin API. */
class SkillReviewForm(
    private val access: SkillInstallAccess,
    val name: String,
    private val selectedPending: Int?,
    private val current: () -> Boolean,
) {
    class Decision internal constructor(
        internal val row: SkillDetail,
        internal val accept: Boolean,
        internal val reason: String,
        val label: String,
    )

    private val api = HttpAdminApi(access.client)
    private var disposed = false
    private fun live() = !disposed && current()
    val target: String get() = access.target
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var detail by mutableStateOf<SkillDetail?>(null)
        private set
    var decision by mutableStateOf<Decision?>(null)
        private set
    var success by mutableStateOf(false)
        private set
    val canApprove get() = detail?.hasCompleteDiff == true && !busy && decision == null
    val canReject get() = detail?.pending_revision?.let { it >= 0 } == true && !busy && decision == null
    fun dispose() {
        disposed = true
        detail = null
        decision = null
        notice = null
    }

    suspend fun load() {
        if (!live() || busy || success) return
        decision = null
        detail = null
        notice = null
        if (!validReviewName(name)) { notice = "技能标识无效，请重新打开列表。"; return }
        busy = true
        try {
            val result = api.getSkill(name)
            if (!live()) return
            if (result !is AdminResult.Ok) { fail(result, false); return }
            val row = result.value
            if (row.name != name || row.revision < 0 || (row.pending_revision ?: 0) < 0 ||
                (row.status == "pending" && row.pending_revision != row.revision)) {
                notice = "收到的技能版本与请求不符，请刷新列表。"
                return
            }
            if (selectedPending != null && row.pending_revision != selectedPending) {
                notice = "待审版本已变化或被处理，请从列表重新选择。"
                return
            }
            detail = row
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = "无法读取技能详情。" }
        finally { busy = false; if (!live()) dispose() }
    }

    fun propose(approve: Boolean, reason: String = "") {
        if (!live() || busy || decision != null || success) return
        val row = detail ?: return
        val revision = row.pending_revision ?: return
        val note = if (approve) "" else reason.trim()
        if (approve && !canApprove || !approve &&
            (!canReject || note.isBlank() || note.length > 300 || !note.isDocumentText())) return
        decision = Decision(row, approve, note,
            if (approve) "批准「$name」待审 r$revision？内容可能影响后续会话。"
            else "驳回「$name」待审 r$revision？将移出待审队列。\n原因：$note")
    }

    fun cancel() { decision = null }

    suspend fun confirm() {
        val action = decision ?: return
        val revision = action.row.pending_revision ?: return
        if (!live() || action.row !== detail || busy || success) return
        decision = null
        // Clear the actionable snapshot before the POST. A stale or unknown result
        // requires a fresh detail read, and no failure silently retries the operation.
        detail = null
        busy = true
        try {
            val response = if (action.accept) api.approveSkill(name, revision)
                else api.rejectSkill(name, revision, action.reason)
            if (!live()) return
            if (response !is AdminResult.Ok) { fail(response, true); return }
            val receipt = response.value
            notice = when {
                action.accept && receipt is SkillSummary && receipt.name == name &&
                    receipt.status == "active" && receipt.revision >= maxOf(1, revision) -> {
                    success = true
                    "已批准「$name」，当前 r${receipt.revision}。"
                }
                !action.accept && receipt is AdminAck && receipt.ok -> {
                    success = true
                    "已驳回「$name」待审 r$revision。"
                }
                else -> UNKNOWN
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = UNKNOWN }
        finally { busy = false; if (!live()) dispose() }
    }

    private fun fail(result: AdminResult<*>, write: Boolean) {
        notice = when (result) {
            AdminResult.Unauthorized, AdminResult.Forbidden -> "当前设备未获授权，请重新核对管理绑定。"
            AdminResult.NotImplemented -> "此管理面不支持这项操作。"
            is AdminResult.Failure -> when (result.code) {
                "TOOL_CONFLICT", "NOT_FOUND" -> "待审版本已变化或被处理，请从列表重新选择。"
                else -> if (write) UNKNOWN else "读取技能失败，请重试。"
            }
            else -> UNKNOWN
        }
    }

    private companion object { const val UNKNOWN = "操作结果未确认。请刷新列表，不要重复提交。" }
}
