package vade.ui.pages.chat

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import vade.ui.chat.ChatState
import vade.ui.chat.ChatTranscriptSource
import vade.ui.chat.ChatTurnGateway
import vade.ui.chat.ContentPart
import vade.ui.chat.DraftStore
import vade.ui.chat.InMemoryTurnGateway
import vade.ui.chat.SubmitReceipt
import vade.ui.protocol.TurnStarted
import vade.ui.protocol.TurnStartedPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class WorkspaceQueueTest {
    private class Probe : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic: Boolean get() = false
        val calls = mutableListOf<String>()
        val keys = mutableSetOf<String>()
        var pending: CompletableDeferred<Unit>? = null

        override suspend fun submit(sessionId: String, parts: List<ContentPart>, clientMsgId: String): SubmitReceipt {
            check(sessionId == "s" && keys.add(clientMsgId))
            calls += (parts.single() as ContentPart.Text).text
            pending?.await()
            return SubmitReceipt("queued-" + keys.size, keys.size + 1) // #1 belongs to a peer
        }

        override suspend fun cancelQueued(sessionId: String, turnId: String) { calls += "cancel:" + turnId }
        override suspend fun interrupt(sessionId: String, turnId: String) { calls += "stop:" + turnId }
    }

    private fun session(probe: Probe, ready: Boolean = true) = ChatState(
        "s", turns = probe, drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
        transcript = ChatTranscriptSource.of({ emptyList() }, { emptyFlow() }),
    ).apply {
        if (ready) runBlocking { check(loadHistory()) }
        applyLiveEvent(TurnStarted(1L, false, TurnStartedPayload("running", "running", null, null), "s"))
        check(isStreaming)
    }

    private val enter = KeyEvent(Key.Enter, KeyEventType.KeyDown)

    @Test
    fun busyEnterEnqueuesOnceAndKeepsStopAndCancelDistinct() {
        val probe = Probe()
        val state = session(probe)
        try {
            for (n in 1..3) {
                state.updateDraft("next$n")
                repeat(2) { assertTrue(handleComposerKey(enter, state, true, enterSends = true, allowQueue = true)) }
                assertEquals("", state.draft)
            }
            assertEquals(listOf("next1", "next2", "next3"), probe.calls)
            assertEquals(listOf(2, 3, 4), state.queue.map { state.queuePosition(it.messageId) })
            assertTrue(state.isStreaming)
            assertTrue(state.cancelQueued(state.queue.last().clientMsgId))
            assertEquals("cancel:queued-3", probe.calls.last())
            assertTrue(state.stop())
            assertEquals("stop:running", probe.calls.last())
            assertEquals(5, probe.calls.size)
        } finally { state.dispose() }
    }

    @Test
    fun imeUploadAndDisabledOrUnreadySessionsNeverEnqueue() {
        val probe = Probe()
        for (ready in listOf(true, false)) {
            val state = session(probe, ready)
            try {
                state.updateDraft("草稿")
                repeat(5) {
                    assertFalse(handleComposerKey(enter, state, true, true, composing = true, allowQueue = true))
                }
                assertFalse(handleComposerKey(enter, state, false, true, allowQueue = true))
                assertFalse(handleComposerKey(enter, state, true, enterSends = false, allowQueue = true))
                assertFalse(handleComposerKey(
                    KeyEvent(Key.Enter, KeyEventType.KeyDown, isShiftPressed = true), state, true, true, allowQueue = true,
                ))
                assertTrue(handleComposerKey(enter, state, true, true, blocked = true, allowQueue = true))
                assertTrue(handleComposerKey(enter, state, true, true, allowQueue = !ready))
                assertEquals("草稿", state.draft)
                assertTrue(probe.calls.isEmpty())
            } finally { state.dispose() }
        }
    }

    @Test
    fun ackInFlightDeduplicatesAndOnlyTheNextExplicitSubmitUsesANewerDraft() {
        val probe = Probe()
        val pending = CompletableDeferred<Unit>()
        probe.pending = pending
        val state = session(probe)
        val key = KeyEvent(Key.NumPadEnter, KeyEventType.KeyDown, isCtrlPressed = true)
        try {
            state.updateDraft("one")
            repeat(3) { assertTrue(handleComposerKey(key, state, true, allowQueue = true)) }
            state.updateDraft("two")
            assertTrue(handleComposerKey(key, state, true, allowQueue = true))
            pending.complete(Unit)
            assertEquals("two", state.draft)
            assertEquals(listOf("one"), probe.calls)
            assertTrue(handleComposerKey(key, state, true, allowQueue = true))
            assertEquals(listOf("one", "two"), probe.calls)
        } finally { state.dispose() }
    }
}
