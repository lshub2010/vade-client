package vade.android.features.chat

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.chat.ClientMsgIds
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.isMethodMissing

/** UI-thread, pairing-scoped state. A server URL alone is NOT a user/device identity. */
internal class ConversationMemory {
    private val outboxes = mutableMapOf<String, TextOutbox>()
    private val unread = mutableStateMapOf<String, Boolean>()
    private val ids = ClientMsgIds()

    fun outbox(sessionId: String) = outboxes.getOrPut(sessionId) { TextOutbox({ "offline-" + ids.next() }) }
    fun hasPending(id: String) = outboxes[id]?.entries?.isNotEmpty() == true
    fun marked(id: String) = unread[id] == true
    fun mark(id: String, value: Boolean) {
        if (value) unread[id] = true else unread.remove(id)
    }

    fun forget(id: String) {
        mark(id, false)
        outboxes.remove(id)?.clear()
    }

    fun clear() {
        unread.clear()
        outboxes.values.forEach { it.clear() }
        outboxes.clear()
    }
}

internal enum class Delivery(val label: String, val retryable: Boolean = false) {
    Waiting("等待重连"),
    Sending("正在补发"),
    Timeout("网络超时，送达状态未确认", true),
    Uncertain("未确认是否送达", true),
    Denied("服务端拒绝了本次发送"),
    Budget("已达到预算上限，请查看用量或调整预算后再试", true),
    Unsupported("服务端不支持发送消息"),
}

internal data class PendingText(val clientId: String, val text: String, val state: Delivery = Delivery.Waiting)

/**
 * Only explicitly queued text is eligible for automatic transmission, once, in FIFO order.
 * If delivery is ambiguous, stop and let the user decide. A retry reuses the exact key and
 * payload (Core SessionLog.submit performs per-session idempotency before validation).
 */
internal class TextOutbox(private val nextId: () -> String, private val timeoutMs: Long = 10_000L) {
    private val queue = mutableStateListOf<PendingText>()
    val entries: List<PendingText> get() = queue.toList()
    val hasSpace get() = queue.size < 20
    val canDrain get() = queue.firstOrNull()?.state == Delivery.Waiting
    var draining by mutableStateOf(false)
        private set

    fun queueText(draft: String): Boolean {
        val text = draft.trim()
        if (text.isEmpty() || text.codePointCount(0, text.length) > MAX_TEXT || !hasSpace) return false
        queue.add(PendingText(nextId(), text))
        return true
    }

    fun discard(id: String) = queue.removeAll { it.clientId == id && it.state != Delivery.Sending }
    fun clear() = queue.clear()
    fun reconcile(confirmed: (String) -> Boolean) {
        // A fresh snapshot may prove that an ambiguous RPC actually reached this session.
        // Never drop an item by text, timing or absence: the server may truncate its history.
        if (!draining) queue.removeAll { confirmed(it.clientId) }
    }

    fun retry(id: String) {
        val head = queue.firstOrNull() ?: return
        if (head.clientId == id && head.state.retryable && !draining) {
            queue[0] = head.copy(state = Delivery.Waiting)
        }
    }

    suspend fun drain(
        stillCurrent: () -> Boolean,
        confirmed: (String) -> Boolean = { false },
        submit: suspend (PendingText) -> Unit,
    ): Int {
        if (draining) return 0
        var accepted = 0
        draining = true
        try {
            while (canDrain && stillCurrent()) {
                val item = queue.first().copy(state = Delivery.Sending)
                queue[0] = item
                val failure = try {
                    if (withTimeoutOrNull(timeoutMs) { submit(item); true } == true) null else Delivery.Timeout
                } catch (cancelled: CancellationException) {
                    if (queue.firstOrNull() == item) {
                        if (confirmed(item.clientId)) queue.removeAt(0)
                        else queue[0] = item.copy(state = Delivery.Uncertain)
                    }
                    throw cancelled
                } catch (error: VadeException) {
                    when {
                        error.isMethodMissing() || error.code == VadeErrorCodes.UNSUPPORTED -> Delivery.Unsupported
                        error.code == VadeErrorCodes.BUDGET_EXCEEDED -> Delivery.Budget
                        error.code == VadeErrorCodes.TIMEOUT -> Delivery.Timeout
                        error.code == VadeErrorCodes.UNAVAILABLE -> Delivery.Uncertain
                        else -> Delivery.Denied
                    }
                } catch (_: Exception) {
                    Delivery.Uncertain
                }
                if (queue.firstOrNull() != item) break // identity changed during RPC
                if (failure != null && !confirmed(item.clientId)) {
                    queue[0] = item.copy(state = failure)
                    break
                }
                queue.removeAt(0)
                accepted++
            }
        } finally {
            draining = false
        }
        return accepted
    }
}
