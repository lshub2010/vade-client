package vade.android.features.chat

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*
import vade.ui.protocol.TurnDelta
import vade.ui.protocol.TurnDeltaPayload
import vade.ui.protocol.TurnStarted
import vade.ui.protocol.TurnStartedPayload
import vade.ui.protocol.TurnInterrupted
import vade.ui.protocol.TurnInterruptedPayload
import vade.ui.protocol.VadeEvent

class TranscriptFramesTest {
    private class Run {
        val clock = BroadcastFrameClock()
        lateinit var history: HistoryPresentation
        lateinit var chat: ChatState
        val raw get() = chat.items.toList()
        val shown get() = history.frames.visible(raw)
        fun text(items: List<ChatItem> = shown) = (items.last() as ChatItem.Message).message.bodyText
        fun delta(seq: Long, text: String, turn: String = "T", session: String = "S") =
            TurnDelta(seq, false, TurnDeltaPayload(turn, text, 0, "text"), session)

        fun test(events: suspend FlowCollector<VadeEvent>.() -> Unit, finish: suspend Run.() -> Unit = {}) =
            runBlocking(clock) {
                history = HistoryPresentation(ChatTranscriptSource.ofSnapshot({ ChatHistory(emptyList()) }, { flow(events) }))
                val gateway = object : ChatTurnGateway by InMemoryTurnGateway() { override val synthetic = false }
                chat = ChatState("S", turns = gateway, transcript = history, drafts = DraftStore(),
                    wireDispatcher = Dispatchers.Unconfined)
                try {
                    assertTrue(chat.loadHistory())
                    history.frames.collect(chat)
                    assertSame(raw, shown)
                    assertFalse(clock.hasAwaiters)
                    finish()
                } finally { chat.dispose() }
            }
    }

    @Test fun continuousBurstProjectsEveryDeltaButRebuildsRowsOncePerFrame() = with(Run()) {
        test({
            emit(delta(1, "首"))
            var builds = 0
            val rows = history.frames.render({ raw }) { builds++; transcriptRows(it) }
            val first = rows.value
            repeat(100) {
                emit(delta(2L + it, "🧭"))
                assertSame(first, rows.value)
            }
            assertEquals(1, builds)
            assertEquals("首" + "🧭".repeat(100), text(raw))
            assertEquals("首", text())
            assertTrue(clock.hasAwaiters)
            clock.sendFrame(1_000_000_000L)
            yield()
            assertNotSame(first, rows.value)
            assertEquals(2, builds)
            assertSame(raw, shown)
            assertFalse(clock.hasAwaiters)
            emit(delta(102, "甲"))
            clock.sendFrame(1_008_000_000L)
            yield()
            assertFalse(text().endsWith("甲"))
            emit(delta(103, "乙"))
            clock.sendFrame(1_016_000_000L)
            yield()
            assertTrue(text().endsWith("甲乙"))
            assertSame(raw, shown)
            assertFalse(clock.hasAwaiters)
        })
    }

    @Test fun controlAndInterruptPublishTailInOrderWithNoStaleFrameOverwrite() = with(Run()) {
        test({
            emit(delta(1, "甲"))
            emit(delta(2, "乙"))
            assertEquals("甲", text())
            emit(TurnStarted(3L, false, TurnStartedPayload("T", "running", null, null), "S"))
            assertEquals("甲乙", text())
            emit(delta(4, "🧭"))
            assertEquals("甲乙", text())
            emit(TurnInterrupted(5L, false, TurnInterruptedPayload("T", "interrupted", "user", null, null, 3), "S"))
            val row = (shown.last() as ChatItem.Message).message.toView()
            assertEquals("甲乙🧭", row.text)
            assertTrue("已停止 · 已生成 3 字" in row.badges)
            assertFalse(row.isError)
            clock.sendFrame(1_000_000_000L)
            yield()
            assertSame(raw, shown)
            assertEquals("甲乙🧭", text())
        })
    }

    @Test fun gapReplayAndForeignSessionRemainTheRealProjectorsDecision() = with(Run()) {
        test({
            emit(delta(1, "A"))
            emit(delta(30, "wrong", session = "other"))
            emit(delta(3, "C"))
            assertEquals("A", text(raw))
            emit(delta(2, "B"))
            emit(delta(2, "duplicate"))
            assertEquals("ABC", text(raw))
            assertEquals(1, chat.liveDuplicates)
            assertEquals("A", text())
            clock.sendFrame(1_000_000_000L)
            yield()
            assertEquals("ABC", text())
        })
    }

    @Test fun localEchoAndNewTurnAreNeverHiddenBehindATail() = with(Run()) {
        test({
            emit(delta(1, "a"))
            emit(delta(2, "b"))
            chat.items += ChatItem.Message(ChatMessage("local", ChatRole.User, listOf(ContentPart.Text("本机"))))
            assertSame(raw, shown)
            assertEquals("本机", text())
            emit(delta(3, "c", turn = "T2"))
            assertSame(raw, shown)
            assertEquals("c", text())
        })
    }

    @Test fun closedStreamKeepsFinalTextWithoutAFrameOrPollingLoop() = with(Run()) {
        test({
            emit(delta(1, "a"))
            emit(delta(2, "b"))
            assertEquals("a", text())
        }) { assertEquals("ab", text()) }
    }

    @Test fun failureDoesNotDropLastDeltaOrLeaveAFrameRunning() = with(Run()) {
        test({
            emit(delta(1, "一"))
            emit(delta(2, "二"))
            throw java.io.IOException("synthetic")
        }) {
            assertEquals("一二", text())
            assertTrue(chat.lastNotice.orEmpty().contains("实时事件流中断"))
        }
    }

    @Test fun gapClosingOnADeltaReleasesTheBufferedTerminalWithoutAFrame() = with(Run()) {
        test({
            emit(delta(1, "A"))
            emit(delta(2, "B"))
            emit(TurnInterrupted(4L, false, TurnInterruptedPayload("T", "interrupted", "user", null, null, 3), "S"))
            emit(delta(3, "C"))
            val result = (shown.last() as ChatItem.Message).message
            assertEquals("ABC", result.bodyText)
            assertEquals(MessageState.Interrupted, result.state)
            assertFalse(result.toView().isError)
            assertSame(raw, shown)
        })
    }

    @Test fun cancellingScreenFlushesTheAcceptedTailAndRemovesTheClockRequest() = runBlocking {
        val run = Run()
        val ready = CompletableDeferred<Unit>()
        with(run) {
            history = HistoryPresentation(ChatTranscriptSource.ofSnapshot({ ChatHistory(emptyList()) }, {
                flow {
                    emit(delta(1, "X"))
                    emit(delta(2, "Y"))
                    ready.complete(Unit)
                    awaitCancellation()
                }
            }))
            val gateway = object : ChatTurnGateway by InMemoryTurnGateway() { override val synthetic = false }
            chat = ChatState("S", turns = gateway, transcript = history, drafts = DraftStore(),
                wireDispatcher = Dispatchers.Unconfined)
            try {
                assertTrue(chat.loadHistory())
                val collector = launch(clock) { history.frames.collect(chat) }
                withTimeout(3_000L) { ready.await() }
                assertEquals("X", text())
                assertTrue(clock.hasAwaiters)
                collector.cancelAndJoin()
                assertEquals("XY", text())
                assertFalse(clock.hasAwaiters)
            } finally { chat.dispose() }
        }
    }
}
