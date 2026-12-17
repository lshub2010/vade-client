package vade.ui.pages.chat

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.app.LocalWorkspaceSession
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.chat.SubmitReceipt
import vade.ui.protocol.TextAttachment
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeConnectionState
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

internal val LocalWorkspaceOutboxes = staticCompositionLocalOf<WorkspaceOutboxes?> { null }
internal val LocalChatOutbox = staticCompositionLocalOf<WorkspaceTextOutbox?> { null }

/** A paired workspace owns only the non-empty queues. No body, key or credential is persisted. */
internal class WorkspaceOutboxes(private val matches: (VadeClient) -> Boolean) {
    private val pending = mutableStateMapOf<String, WorkspaceTextOutbox>()
    private var cleared = false
    val count get() = pending.values.sumOf { it.rows.size }
    fun hasPending(sessionId: String) = pending[sessionId]?.rows?.isNotEmpty() == true

    fun open(owner: VadeClient, session: String): WorkspaceTextOutbox =
        pending[session] ?: WorkspaceTextOutbox(owner, session, this)

    fun current(client: VadeClient) = !cleared && matches(client)

    fun register(box: WorkspaceTextOutbox): Boolean {
        if (cleared || count >= 20 || pending[box.session]?.let { it !== box } == true) return false
        pending[box.session] = box
        return true
    }

    fun forget(box: WorkspaceTextOutbox) {
        if (pending[box.session] === box) pending.remove(box.session)
    }

    fun clear() {
        cleared = true
        pending.values.forEach { it.rows.clear() }
        pending.clear()
    }
}

internal enum class TextStatus(val label: String) {
    Submitting("等待按序发送"), Sending("正在发送"), Timeout("网络超时，送达未确认"),
    Uncertain("连接中断，送达未确认"), Rejected("发送未确认，已暂停"), Paused("已暂停，请核对会话后继续"),
}

// Not a data class: neither toString nor Compose keys include user text.
internal class PendingWorkspaceText(val id: String, val text: String) {
    var status by mutableStateOf(TextStatus.Submitting)
}

/** UI-thread FIFO. The owner rechecks the attachment inside its actual send critical section. */
internal class WorkspaceTextOutbox(
    val owner: VadeClient,
    val session: String,
    private val store: WorkspaceOutboxes,
) {
    val rows = mutableStateListOf<PendingWorkspaceText>()
    private var lastWritable by mutableStateOf<TextAttachment?>(null)
    private var view by mutableStateOf<Any?>(null)
    private var sending = false
    var observed by mutableStateOf<TextAttachment?>(null)
        private set
    val full get() = store.count >= 20
    val active get() = owner.textAttachment.value?.takeIf { it.sessionId == session }
    private val online get() = owner.state.value == VadeConnectionState.Connected
    private fun current() = view != null && store.current(owner)
    private fun ready(chat: ChatState) = current() && session == chat.sessionId &&
        chat.isRealSource && chat.phase == ChatPhase.Ready && chat.allowsChanges
    private fun plain(chat: ChatState) = chat.staged.isEmpty() && chat.draftQuote == null &&
        chat.editingId == null && chat.draft.isNotBlank()

    fun enter(): Any = Any().also { view = it }

    fun leave(token: Any) {
        if (view !== token) return
        view = null
        lastWritable = null
        pause()
    }

    private fun pause() {
        rows.forEach { it.status = TextStatus.Paused }
    }

    fun observe(binding: TextAttachment?) {
        if (!current() || binding !== owner.textAttachment.value) return
        observed = binding?.takeIf { it.sessionId == session }
        if (binding == null) return
        if (binding.sessionId != session || binding.writable != true ||
            lastWritable?.let { it.route !== binding.route } == true) pause()
        lastWritable = binding.takeIf { it.sessionId == session && it.writable == true }
    }

    fun offline(chat: ChatState) = ready(chat) && lastWritable != null &&
        owner.state.value is VadeConnectionState.Reconnecting && owner.textAttachment.value == null

    fun maySubmit(chat: ChatState): Boolean {
        if (!ready(chat) || chat.currentInput != null) return false
        if (offline(chat)) return plain(chat) && !full
        val binding = active ?: return false
        if (!online || binding !== observed || binding.writable == false) return false
        return if (plain(chat) && binding.writable == true) !full else rows.isEmpty()
    }

    /** Only a user's Send action enters here. Never enqueue a saved draft on mount/reconnect. */
    fun submit(chat: ChatState): Boolean {
        if (!maySubmit(chat) || !chat.canSend) return false
        val binding = active
        if (!plain(chat) || (binding != null && binding.writable == null)) {
            return binding != null && rows.isEmpty() && online && chat.submit() != null
        }
        if (binding != null) observe(binding)
        if (lastWritable == null || !store.register(this)) return false
        val row = PendingWorkspaceText(chat.reserveTextId(), chat.draft.trim())
        rows.add(row)
        chat.updateDraft("")
        return true
    }

    private fun eligible(chat: ChatState): TextAttachment? {
        if (!ready(chat) || !online || !chat.canDeliverPendingText) return null
        return active?.takeIf { it === observed && it.writable == true && it.route === lastWritable?.route &&
            (!it.snapshotRecovery || chat.recoveredTextAttachment === it) }
    }

    fun canRetry(chat: ChatState, row: PendingWorkspaceText) = row === rows.firstOrNull() &&
        row.status != TextStatus.Submitting && row.status != TextStatus.Sending && eligible(chat) != null

    fun retry(chat: ChatState, row: PendingWorkspaceText) {
        if (canRetry(chat, row)) row.status = TextStatus.Submitting
    }

    fun remove(row: PendingWorkspaceText) {
        if (row.status == TextStatus.Sending || sending && rows.firstOrNull() === row) return
        retire(row)
    }

    private fun retire(row: PendingWorkspaceText) {
        rows.remove(row)
        if (rows.isEmpty()) store.forget(this)
    }

    suspend fun drain(chat: ChatState) {
        val token = view ?: return
        if (sending || chat.sessionId != session) return
        sending = true
        try {
            while (token === view && current()) {
                val row = rows.firstOrNull() ?: break
                if (chat.hasAcceptedText(row.id)) {
                    retire(row)
                    continue
                }
                val binding = eligible(chat) ?: break
                // Only a never-attempted send or a deliberate retry can enter
                // the lane. Reattachment cannot authorize another ambiguous write.
                if (row.status != TextStatus.Submitting) break
                row.status = TextStatus.Sending
                val outcome = try {
                    withTimeoutOrNull(10_000L) {
                        chat.submitPendingText(row.id, row.text) {
                            val receipt = owner.submitAttachedText(binding, row.id, row.text) {
                                token === view && current() && chat.allowsChanges && rows.firstOrNull() === row &&
                                    row.status == TextStatus.Sending
                            }
                            SubmitReceipt(receipt.turnId, receipt.queuePos)
                        }
                        TextStatus.Uncertain
                    } ?: TextStatus.Timeout
                } catch (cancel: CancellationException) {
                    row.status = TextStatus.Paused
                    throw cancel
                } catch (e: Exception) {
                    when ((e as? VadeException)?.code) {
                        VadeErrorCodes.TIMEOUT -> TextStatus.Timeout
                        VadeErrorCodes.UNAVAILABLE -> TextStatus.Uncertain
                        else -> TextStatus.Rejected
                    }
                }
                if (chat.hasAcceptedText(row.id)) retire(row)
                else {
                    if (row.status == TextStatus.Sending) row.status = outcome
                    break
                }
            }
        } finally {
            sending = false
        }
    }
}

@Composable
internal fun rememberWorkspaceOutbox(chat: ChatState): WorkspaceTextOutbox? {
    val store = LocalWorkspaceOutboxes.current ?: return null
    val session = LocalWorkspaceSession.current ?: return null
    if (!chat.isRealSource) return null
    // The source may have been created before it had a client.
    val link by session.connectionState.collectAsState()
    val client = remember(session, link) { session.client } ?: return null
    val box = remember(store, client, chat) { store.open(client, chat.sessionId) }
    val attached = client.textAttachment.collectAsState()
    val connection = client.state.collectAsState()
    DisposableEffect(box, chat) {
        val token = box.enter()
        onDispose { box.leave(token) }
    }
    LaunchedEffect(box, chat, client) {
        // Do not key this coroutine on queue size, status or connection. Doing so would
        // cancel its own in-flight frame and lose the distinction between timeout and ACK.
        snapshotFlow {
            val row = box.rows.firstOrNull()
            listOf(attached.value, connection.value, row, row?.status, row?.let { chat.hasAcceptedText(it.id) },
                chat.canDeliverPendingText, chat.recoveredTextAttachment)
        }.collect {
            box.observe(attached.value)
            box.drain(chat)
        }
    }
    return box
}
