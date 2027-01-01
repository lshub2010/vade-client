package vade.android.features.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import vade.ui.chat.*
import vade.ui.protocol.TurnDelta
import vade.ui.protocol.TurnDeltaPayload
import vade.ui.protocol.TurnInterrupted
import vade.ui.protocol.TurnInterruptedPayload
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.AttachmentState.*

class ComposerInputTest {
    private val enter = ComposerEnter()
    private fun event(
        down: Boolean, time: Long = 10L, device: Int = 1, repeated: Boolean = false,
        chord: Boolean = true, composing: Boolean = false, cancelled: Boolean = false,
    ) = enter.key(time, device, down, repeated, chord, composing, cancelled)

    @Test fun imeCanFinishOnDownWithoutTurningTheKeyUpIntoASubmit() {
        repeat(5) {
            val time = 20L + it
            assertEquals(EnterAction.Pass, event(true, time, composing = true))
            enter.invalidate() // selection or candidate committed by the IME
            assertEquals(EnterAction.Pass, event(true, time, repeated = true))
            assertEquals(EnterAction.Pass, event(false, time, composing = false))
        }
    }

    @Test fun oneUnchangedGestureSubmitsOnceEvenUnderKeyRepeat() {
        assertEquals(EnterAction.Consume, event(true))
        repeat(4) { assertEquals(EnterAction.Consume, event(true, repeated = true)) }
        assertEquals(EnterAction.Submit, event(false))
        assertEquals(EnterAction.Pass, event(false))
        assertEquals(EnterAction.Pass, event(true, time = 15, repeated = true))
        assertEquals(EnterAction.Pass, event(false, time = 15))
    }

    @Test fun regularEnterAndShiftEnterContinueToTheEditor() {
        assertEquals(EnterAction.Pass, event(true, chord = false))
        assertEquals(EnterAction.Pass, event(false, chord = false))
        assertEquals(EnterAction.Pass, event(true, chord = false))
        assertEquals(EnterAction.Pass, event(false, chord = true))
    }

    @Test fun unmatchedKeysAndUpdatedDraftNeverSubmit() {
        assertEquals(EnterAction.Pass, event(false))
        assertEquals(EnterAction.Consume, event(true))
        assertEquals(EnterAction.Pass, event(false, device = 2))
        assertEquals(EnterAction.Pass, event(false, time = 40))
        enter.invalidate() // text / selection / composition / focus moved
        assertEquals(EnterAction.Consume, event(false))
        assertEquals(EnterAction.Consume, event(true, time = 42))
        assertEquals(EnterAction.Consume, event(false, time = 42, composing = true))
        assertEquals(EnterAction.Consume, event(true, time = 46))
        assertEquals(EnterAction.Consume, event(false, time = 46, cancelled = true))
    }

    @Test fun progressShowsFinishedFilesAndBlocksPartialSends() {
        val progress = composerUploads(listOf(Uploaded, Uploading), 0, false)
        assertEquals(ComposerUploads(true, "1/2"), progress)
        assertFalse(canSendDraft(true, false, true, 4, progress.blocked))
        assertEquals(ComposerUploads(true, "2/3"), composerUploads(listOf(Uploaded, Uploaded, Validating), 0, false))
        assertEquals(ComposerUploads(true, "1/3"), composerUploads(listOf(Uploaded), 2, false))
        assertEquals(ComposerUploads(true, null), composerUploads(listOf(Failed, Uploaded), 0, false))
        assertEquals(ComposerUploads(false, null), composerUploads(listOf(Failed, Uploaded), 0, true))
    }

    @Test fun uploadedAttachmentAloneAllowsSendButEmptyDraftAloneDoesNot() {
        val done = composerUploads(listOf(Uploaded), 0, false)
        assertEquals(ComposerUploads(false, null), done)
        assertTrue(canSendDraft(true, false, true, 0, done.blocked))
        assertFalse(canSendDraft(true, false, false, 0, done.blocked))
        assertFalse(canSendDraft(false, false, true, 0, done.blocked))
        assertFalse(canSendDraft(true, true, true, 0, done.blocked))
    }

    private class Probe : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic = false
        val stops = mutableListOf<Pair<String, String>>()
        val cancellations = mutableListOf<Pair<String, String>>()
        val cancellation = CompletableDeferred<Unit>()

        override suspend fun interrupt(sessionId: String, turnId: String) {
            stops += sessionId to turnId
        }
        override suspend fun submit(sessionId: String, parts: List<ContentPart>, clientMsgId: String) =
            SubmitReceipt("server-turn", 2)
        override suspend fun cancelQueued(sessionId: String, turnId: String) {
            cancellations += sessionId to turnId
            cancellation.await()
        }
    }

    private suspend fun loaded(probe: Probe) = ChatState(
        "session", turns = probe, drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
        transcript = ChatTranscriptSource.ofSnapshot({ ChatHistory(emptyList()) }, { emptyFlow() }),
    ).also { assertTrue(it.loadHistory()) }

    @Test fun stopWaitsForAuthoritativeEventAndKeepsFinalDelta() = runBlocking {
        val probe = Probe()
        val chat = loaded(probe)
        try {
            chat.applyLiveEvent(TurnDelta(1L, false, TurnDeltaPayload("t", "甲", 0, "text"), "session"))
            assertTrue(chat.streamingTickerKey)
            assertTrue(chat.stop())
            assertFalse(chat.stop())
            assertEquals(listOf("session" to "t"), probe.stops)
            assertTrue(chat.streamingTickerKey)
            chat.applyLiveEvent(TurnDelta(2L, false, TurnDeltaPayload("t", "乙🧭", 0, "text"), "session"))
            chat.applyLiveEvent(TurnInterrupted(3L, false,
                TurnInterruptedPayload("t", "interrupted", "user", null, null, 3), "session"))
            val row = chat.messages.last().toView()
            assertEquals("甲乙🧭", row.text)
            assertTrue("已停止 · 已生成 3 字" in row.badges)
            assertFalse(row.isError)
            assertFalse(chat.streamingTickerKey)
        } finally { chat.dispose() }
    }

    @Test fun noOptimisticCancellationAndOnlyServerHandleIsUsed() = runBlocking {
        val probe = Probe()
        val chat = loaded(probe)
        try {
            chat.updateDraft("排队")
            val local = requireNotNull(chat.submit())
            assertTrue(chat.cancelQueued(local))
            assertFalse(chat.cancelQueued(local))
            assertEquals(listOf("session" to "server-turn"), probe.cancellations)
            assertEquals("server-turn", chat.queue.single().turnId)
            probe.cancellation.completeExceptionally(IllegalStateException("not accepted"))
            assertEquals(1, chat.queue.size)
            assertTrue(chat.lastNotice.orEmpty().contains("取消排队失败"))
        } finally { chat.dispose() }
    }
}
