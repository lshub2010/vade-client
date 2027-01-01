package vade.android.features.secondary

import androidx.compose.runtime.Composable
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.tokens.VadeDesign
import vade.ui.protocol.*

internal data class ObservedTurn(val id: String, val state: String, val usage: VadeUsage?)
internal data class BudgetNotice(val key: String, val label: String)

/** Events advise; only session/usage.get or the submit response can report enforcement. */
internal fun budgetAlert(payload: UsageBudgetPayload, eventSession: String?, nowMs: Long): BudgetNotice? {
    val (name, period) = when (payload.scope) {
        "day" -> "今日内核" to (nowMs / 86_400_000L).toString()
        "session" -> {
            if (eventSession != null && payload.sessionId != null && payload.sessionId != eventSession) return null
            "会话" to ((payload.sessionId ?: eventSession)?.takeIf(String::isNotBlank) ?: return null)
        }
        else -> return null
    }
    val status = when (payload.stateEnum) {
        BudgetState.WARN -> "用量接近预算上限"
        BudgetState.EXCEEDED -> "已达到预算上限"
        else -> return null
    }
    return BudgetNotice("${payload.scope}:${payload.state}:$period",
        "$name$status" + if (payload.degraded) "，本轮计量不完整" else "，详见活动中的用量与预算")
}

@Composable internal fun BudgetLabel(state: BudgetState, enforced: Boolean?) {
    val color = when (state) {
        BudgetState.EXCEEDED -> VadeDesign.colors.danger
        BudgetState.WARN -> VadeDesign.colors.warning
        else -> VadeDesign.colors.textSecondary
    }
    Text(when (state) {
        BudgetState.OFF -> "未设置上限"
        BudgetState.OK -> "预算正常"
        BudgetState.WARN -> "用量接近预算上限"
        BudgetState.EXCEEDED -> when (enforced) {
            true -> "已达到上限，内核可能拒绝新的请求。"
            false -> "已达到上限，此项仅提醒。"
            null -> "已达到上限，是否限制请求以内核为准。"
        }
        BudgetState.UNKNOWN -> "内核未说明预算状态"
    }, color = color, style = VadeDesign.typography.caption)
}

internal fun taskFailure(code: String?): String {
    // Only a protocol identifier belongs next to the localized explanation, not an arbitrary log.
    val safe = code?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,63}")) }
    val detail = when (safe) {
        "BUDGET_EXCEEDED" -> "已达到预算上限"
        "TIMEOUT", "DEADLINE_EXCEEDED" -> "任务超时"
        "UNAVAILABLE" -> "依赖服务不可用"
        "PERMISSION_DENIED" -> "当前身份没有所需权限"
        "INVALID_ARGUMENT" -> "任务参数不符合要求"
        else -> "任务执行失败"
    }
    return if (safe == null) detail else "$detail · $safe"
}

internal const val LOG_LINES = 200
internal const val LOG_BYTES = 65_536

/** A tiny viewing window, not a transcript. The wire also enforces both limits, but
 * an incremental client must re-apply the byte bound when concatenating replies. */
internal data class LogWindow(
    val lines: List<LogLine> = emptyList(),
    val cursor: String? = null,
    val eof: Boolean = false,
    val truncated: Boolean = false,
) {
    fun append(page: TaskLogTailResult): LogWindow {
        val combined = lines + page.lines.takeLast(LOG_LINES)
        val kept = ArrayDeque<LogLine>()
        var bytes = 0
        var cut = truncated || page.lost || page.truncated != null || page.lines.size > LOG_LINES
        for (line in combined.asReversed()) {
            val size = line.text.encodeToByteArray().size + line.stream.encodeToByteArray().size + 4
            if (kept.size >= LOG_LINES || bytes + size > LOG_BYTES) {
                if (kept.isEmpty()) {
                    // A maximal single line plus its label exceeds the display budget.
                    kept.addFirst(line.copy(stream = line.stream.take(32), text = line.text.takeLast((LOG_BYTES - 256) / 4)))
                }
                cut = true
                break
            }
            bytes += size
            kept.addFirst(line)
        }
        return LogWindow(kept.toList(), page.cursor, page.eof, cut)
    }
}
