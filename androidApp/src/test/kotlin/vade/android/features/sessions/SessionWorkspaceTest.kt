package vade.android.features.sessions

import androidx.compose.ui.graphics.Color
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*
import vade.ui.pages.sessions.SessionGroup
import vade.ui.pages.sessions.SessionItem

class SessionWorkspaceTest {
    private val zone = TimeZone.getTimeZone("America/New_York")
    private fun at(day: Int, hour: Int) = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.MARCH, day, hour, 30)
    }.timeInMillis

    @Test fun regroupByLocalCalendarNot24HourIntervals() {
        fun row(id: String, day: Int, hour: Int, pin: Boolean = false) =
            SessionItem(id, id, updatedAt = at(day, hour), pinned = pin)
        val groups = listOf(
            SessionGroup("custom", "工作", sessions = listOf(
                row("p1", 2, 10, true), row("old", 2, 22), row("yesterday", 8, 0), row("a", 9, 4))),
            SessionGroup("default", "其他", sessions = listOf(
                row("p2", 8, 19, true), row("b", 9, 10), row("week", 3, 0))),
        )
        val recent = chronologicalGroups(groups, at(9, 12), zone)
        assertEquals(listOf("置顶", "今天", "昨天", "7 天内", "更早"), recent.map { it.title })
        assertEquals(listOf("p2","p1","b","a","yesterday","week","old"),
            recent.flatMap { it.sessions }.map { it.id })
        assertTrue(recent.all { it.isDefault })
    }

    @Test fun debounceAndHighlightsRespectCodePoints() {
        assertTrue(SEARCH_DEBOUNCE_MS in 1L..200L)
        assertFalse(automaticSearch(" 😀测 "))
        assertTrue(automaticSearch("😀测试"))
        val result = highlightMatches("Abc与ABC", "abc", Color.Blue)
        assertEquals("Abc与ABC", result.text)
        assertEquals(listOf(0,4), result.spanStyles.map { it.start })
        assertTrue(highlightMatches("abc", "", Color.Black).spanStyles.isEmpty())
    }

    private val groups = listOf(SessionGroup("g", "root", sessions = listOf(
        SessionItem("a", "First"), SessionItem("b", "Second", updatedAt = 4),
        SessionItem("dup", "First", isDraft = true), SessionItem("a", "First"),
    )))
    private fun row(id: String, value: String, state: MessageState = MessageState.Completed) =
        ChatItem.Message(ChatMessage(id, ChatRole.User, listOf(ContentPart.Text(value)), state))

    @Test fun cacheMatchesOnlyAcceptedMessagesInCurrentList() {
        val cache = SessionIndex()
        cache.index("a", listOf(row("1", "first"), row("2", "第二条😀消息"), row("3", "not saved", MessageState.Failed)))
        cache.index("gone", listOf(row("4", "第二条😀消息")))
        assertEquals("title", cache.find("first", groups).hits.single().matchedIn)
        assertEquals(0, cache.find("not saved", groups).total)
        val hit = cache.find("😀消", groups).hits.single()
        assertEquals("2", hit.messageId)
        assertEquals("第二条😀消息", hit.snippet)
        cache.forget("a")
        assertEquals(0, cache.find("😀消", groups).total)
    }

    @Test fun cacheBoundedAndNeverCrossesPairings() {
        val cache = SessionIndex(limit = 1, unitsPerSession = 6)
        cache.index("a", listOf(row("1", "old")))
        cache.index("b", listOf(row("2", "too long 😀45678")))
        assertEquals(0, cache.find("old", groups).total)
        assertEquals(0, cache.find("long", groups).total)
        assertEquals("45678", cache.find("456", groups).hits.single().snippet)
        assertEquals(0, SessionIndex().find("456", groups).total)
    }
}
