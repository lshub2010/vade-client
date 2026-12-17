package vade.ui.pages.modules

import androidx.compose.runtime.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import vade.ui.module.*
import vade.ui.protocol.*

/** Per-render request snapshots, never persisted or handed to a different client. */
internal sealed interface WorkspacePrompt {
    class Message(val params: SubmitParams) : WorkspacePrompt
    class Tool(val params: ToolCallParams, val lease: Any, val hint: String?) : WorkspacePrompt
    class Decision(val review: PageReview) : WorkspacePrompt
}

/**
 * Host-owned C-19 actions. Only a button gesture can prepare a prompt; only a
 * subsequent confirmation can cross the wire. Scope this to the verified page,
 * module instance, selected conversation, connection and current attach grant.
 */
internal class WorkspacePageActions(
    private val client: VadeClient,
    private val route: ModuleRoute,
    private val session: String,
    private val current: () -> Boolean,
) {
    private val lease = client.currentApprovalLease(session)
    private var disposed = false
    private var readOnly by mutableStateOf(false)
    var prompt by mutableStateOf<WorkspacePrompt?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var feedback by mutableStateOf<String?>(null)
        private set
    var completed by mutableIntStateOf(0)
        private set

    private val live get() = !disposed && !readOnly && current() && route.module.online &&
        session.isNotBlank() && client.attachedSession == session && session !in client.closedSessions.value &&
        client.state.value == VadeConnectionState.Connected && lease === client.currentApprovalLease(session)
    val canTool get() = live && lease != null
    val canSend get() = live && route.needsSession
    val idle get() = !disposed && !busy && prompt == null

    fun dispose() {
        disposed = true
        prompt = null
    }

    fun valid(expected: WorkspacePrompt): Boolean = prompt === expected && when (expected) {
        is WorkspacePrompt.Message -> canSend
        is WorkspacePrompt.Tool -> canTool && expected.lease === lease
        is WorkspacePrompt.Decision -> canTool && expected.review.current()
    }

    fun dismiss(expected: WorkspacePrompt, expired: Boolean = false) {
        if (expected !== prompt) return
        prompt = null
        feedback = if (expired) "请求已失效，请重新确认。" else "已取消，未继续提交。"
    }

    fun prepare(action: PageAction, env: PageEnv) {
        if (!idle || !live || !env.hasSession || !env.moduleOnline) return
        val report = PageResolveReport()
        val id = Uuid.random().toString()
        val key = route.key
        feedback = null
        prompt = when (action) {
            is PageAction.Navigate -> return
            is PageAction.UiSubmit -> {
                if (!canSend) return
                val texts = ModulePageResolver.resolveSubmitTexts(action.parts, env, report)
                if (texts.size !in 1..20 || texts.any { it.isBlank() } || report.notices.isNotEmpty() ||
                    texts.sumOf { it.length } > 32_768) null
                else WorkspacePrompt.Message(SubmitParams(session, id, texts.map { ContentPart.TextPart(it) }))
            }
            is PageAction.ToolCall -> {
                val captured = lease ?: return
                val args = ModulePageResolver.resolveArgs(action.args, env, report)
                if (args == null || report.notices.isNotEmpty() || action.tool.isBlank() || '/' in action.tool) null
                else WorkspacePrompt.Tool(ToolCallParams(key.moduleId, key.instanceId, key.pageId,
                    action.tool, args, id, session), captured, action.confirmText)
            }
        }
        if (prompt == null) feedback = "请检查输入内容、数字格式和可用字段。"
    }

    /** Consume before suspending. An uncertain response is never retried automatically. */
    suspend fun confirm(expected: WorkspacePrompt, allow: Boolean) {
        if (expected !== prompt || busy || disposed) return
        if (!valid(expected)) {
            dismiss(expected, expired = true)
            return
        }
        prompt = null
        busy = true
        try {
            when (expected) {
                is WorkspacePrompt.Message -> {
                    check(allow && canSend && expected.params.sessionId == session)
                    val result = client.uiSubmit(expected.params)
                    check(live && result.turnId.isNotBlank() && result.queuePos >= 0)
                    feedback = "已发送到当前会话。"
                }
                is WorkspacePrompt.Tool -> {
                    check(allow && canTool)
                    val body = expected.params
                    val result = client.uiToolCallAuthorized(body, expected.lease)
                    check(canTool)
                    if (result.statusEnum == ToolCallStatus.APPROVAL_REQUIRED) {
                        // Core supplies risk, expiry, fully-qualified name and canonical digest.
                        // Use the same immutable, single-use review object as the native app.
                        prompt = WorkspacePrompt.Decision(PageReview.from(client, expected.lease, body, result))
                    } else finish(verifiedPageResult(result, body.clientCallId))
                }
                is WorkspacePrompt.Decision -> {
                    check(canTool)
                    val decision = if (allow) ApprovalDecision.APPROVE else ApprovalDecision.DENY
                    val terminal = expected.review.decide(decision)
                    check(canTool)
                    if (terminal == null) {
                        check(!allow)
                        feedback = "已拒绝本次调用。"
                    } else finish(terminal)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is VadeException && failure.code == VadeErrorCodes.READ_ONLY_SESSION) {
                readOnly = true
                feedback = "当前会话为只读，不能提交或调用工具。"
            } else {
                feedback = "未能确认结果，请检查会话、授权和模块状态。不会自动重试。"
            }
        } finally {
            busy = false
        }
    }

    private fun finish(result: ToolCallResult) {
        feedback = when (result.statusEnum) {
            ToolCallStatus.OK -> {
                completed++
                "工具已执行。"
            }
            ToolCallStatus.DENIED -> "内核拒绝了本次调用。"
            ToolCallStatus.FAILED -> "工具执行失败，请检查模块状态。"
            else -> error("Unknown terminal status")
        }
    }
}
