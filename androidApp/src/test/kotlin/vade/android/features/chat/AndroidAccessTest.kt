package vade.android.features.chat

import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*

class AndroidAccessTest {
    @Test fun voiceCancellationDropsEvenAnEarlyFinalAndLateResponses() {
        val state = Dictation()
        state.begin()
        state.partial("中间文本")
        assertNull(state.result("已经识别"))
        assertTrue(state.held)
        state.end()
        assertNull(state.release())
        assertNull(state.result("延迟结果"))
        assertFalse(state.busy)
        assertTrue(state.preview.isEmpty())
    }

    @Test fun voiceOnlyCommitsOnceAfterBothReleaseAndFinal() {
        val state = Dictation()
        state.begin()
        assertNull(state.result("先识别"))
        assertEquals("先识别", state.release())
        assertNull(state.release())
        state.begin()
        assertNull(state.release())
        assertTrue(state.busy)
        assertEquals("后识别", state.result("后识别"))
        assertNull(state.result("重复"))
        assertFalse(state.busy)
    }

    @Test fun talkbackSkipsHistoryThrottlesAndAnnouncesFinalCountOnce() {
        val stream = StreamTicker()
        fun message(text: String, state: MessageState) =
            ChatMessage("row", ChatRole.Assistant, listOf(ContentPart.Text(text)), state)
        assertNull(stream.observe(message("old", MessageState.Completed), 0))
        val announcements = (0 until 500).mapNotNull {
            stream.observe(message("字".repeat(it), MessageState.Running), it * 20L)
        }
        assertEquals(4, announcements.size)
        val done = message("两😀", MessageState.Completed)
        assertEquals("生成完成，已生成 2 字", stream.observe(done, 10_000))
        assertNull(stream.observe(done, 11_000))
    }
}
