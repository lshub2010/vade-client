package vade.ui.chat

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.emptyFlow
import vade.ui.protocol.*

/**
 * Owned by exactly one mounted session, live socket generation, and negotiated attachment.
 * A single user action sends at most one write. Neither an ACK nor an old catalog is
 * displayed as the confirmed setting: the independent reads must agree.
 */
class WorkspaceInference(
    private val client: VadeClient,
    private val owner: VadeClient.CatalogOwner,
    private val binding: TextAttachment,
    private val visible: () -> Boolean,
) {
    private fun current() = visible() && client.ownsInferenceAttachment(owner, binding)
    private val models = SessionModels(binding.sessionId, emptyFlow()) { client.takeIf { current() } }
    var snapshot by mutableStateOf<SessionModelSnapshot?>(null)
        private set
    var reasoning by mutableStateOf<SessionReasoning?>(null)
        private set
    var modelNotice by mutableStateOf<String?>(null)
        private set
    var effortNotice by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    private var needsReview by mutableStateOf(false)
    val writable get() = current() && binding.writable == true && !owner.readOnly.value && !busy && !needsReview

    private suspend fun read() {
        val row = models.refresh()
        if (!current()) return
        snapshot = row?.takeIf { it.choice.sourceEnum != ModelSource.UNKNOWN }
        reasoning = null
        modelNotice = if (snapshot == null) models.failure ?: "无法确认会话模型。" else null
        effortNotice = null
        if (snapshot == null) return
        try {
            val result = client.reasoningGet(owner, binding)
            if (!current()) return
            // An unavailable explicit override is a requested ID, not an effective model.
            val effective = row?.id?.takeIf { row.choice.resolved == true }
            if (result.modelId != effective) {
                effortNotice = "模型已更换，请刷新。"
                return
            }
            reasoning = result
            if (result.options.isEmpty()) effortNotice = "当前模型未提供可选强度。"
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (current()) effortNotice = "读取思考强度超时，请刷新。"
        } catch (e: Exception) {
            if (!current()) return
            effortNotice = if (e is VadeException && e.isMethodMissing()) "当前 Core 不支持思考强度选择。"
                else "无法读取当前模型的思考强度。"
        }
    }

    var discoverySupported by mutableStateOf(true)
        private set

    /** Discovery refreshes Core's upstream cache. Never clear a working picker on an upstream error. */
    suspend fun discover() {
        if (busy || !current() || !discoverySupported || needsReview) return
        busy = true
        try {
            val result = client.modelDiscover()
            if (!current()) return
            read()
            if (current() && snapshot != null) {
                modelNotice = if (result.cached) "正在使用最近发现的模型。" else "已发现 ${result.models.size} 个上游模型。"
            }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (current()) {
                discoverySupported = failure !is VadeException || !failure.isMethodMissing()
                modelNotice = if (discoverySupported) "上游发现失败，请检查 Core 配置或稍后再试。"
                    else "当前 Core 不支持发现模型。"
            }
        } finally {
            busy = false
        }
    }

    suspend fun refresh() {
        if (busy || !current()) return
        busy = true
        try {
            needsReview = false
            read()
        } finally { busy = false }
    }

    private suspend fun change(model: Boolean, writeAndCheck: suspend () -> Boolean): Boolean {
        if (!writable) return false
        busy = true
        try {
            if (writeAndCheck() && current()) return true
        } catch (cancel: CancellationException) {
            // The transport may throw cancellation on timeout even if this UI is still mounted.
            // A genuine scope cancellation propagates; an uncertain write requires a fresh read.
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // Unknown delivery: do not reissue a write. Recovery is a user-initiated GET.
        } finally { busy = false }
        if (current()) {
            needsReview = true
            snapshot = null
            reasoning = null
            val reason = "更改未确认，请刷新核对。"
            if (model) modelNotice = reason else effortNotice = reason
        }
        return false
    }

    suspend fun selectModel(id: String?): Boolean {
        if (snapshot?.canSelect(id) != true) return false
        return change(model = true) {
            val ack = client.modelSetAttached(owner, binding, id, ::current)
            if (!current()) return@change false
            read()
            val row = snapshot ?: return@change false
            ack.effectiveAt == "next_turn" && ack.confirmsOverride(id) && row.overrideId == id
        }
    }

    suspend fun selectEffort(level: String?): Boolean {
        val before = reasoning ?: return false
        val model = before.modelId ?: return false
        if (snapshot?.id != model || before.options.isEmpty() || level == before.effort ||
            (level != null && level !in before.options)) return false
        return change(model = false) {
            val ack = client.reasoningSet(owner, binding, model, level, ::current)
            if (!current()) return@change false
            read()
            val checked = reasoning ?: return@change false
            ack.modelId == model && ack.effort == level && checked.modelId == model && checked.effort == level
        }
    }
}
