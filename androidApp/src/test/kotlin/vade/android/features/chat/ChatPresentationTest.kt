package vade.android.features.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*
import vade.ui.pages.sessions.FailureKind
import vade.ui.protocol.VadeException

class ChatPresentationTest {
    @Test fun neverSendPartialOrConcurrentDrafts() {
        assertFalse(canSendDraft(true, false, true, 2, true))
        assertFalse(canSendDraft(true, true, true, 2, false))
        assertFalse(canSendDraft(false, false, true, 2, false))
        assertFalse(canSendDraft(true, false, false, 0, false))
        assertTrue(canSendDraft(true, false, true, 0, false)) // uploaded attachment only
    }

    @Test fun inputCeilingCountsCodePoints() {
        val text = String(Character.toChars(0x20000)).repeat(MAX_TEXT)
        assertTrue(canSendDraft(true, false, true, text.codePointCount(0, text.length), false))
        assertFalse(canSendDraft(true, false, true, MAX_TEXT + 1, false))
    }

    @Test fun snapshotKeepsFailureCategoryAndUsesOneReadPerAttempt() = runBlocking {
        var count = 0
        val source = HistoryPresentation(ChatTranscriptSource.ofSnapshot({
            count++
            when (count) {
                1 -> throw VadeException("-32601", "missing")
                2 -> throw CancellationException()
                else -> ChatHistory(emptyList())
            }
        }, { emptyFlow() }))
        assertTrue(runCatching { source.snapshot("s") }.exceptionOrNull() is VadeException)
        assertEquals(FailureKind.Unsupported, source.failure?.kind)
        assertTrue(runCatching { source.snapshot("s") }.exceptionOrNull() is CancellationException)
        assertNull(source.failure)
        assertEquals(ChatHistory(emptyList()), source.snapshot("s"))
        assertEquals(3, count)
    }
}
