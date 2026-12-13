package vade.android.features.sessions

import org.junit.Assert.*
import org.junit.Test
import vade.ui.pages.sessions.*
import vade.ui.protocol.*

class SessionPresentationTest {
    @Test fun activeListHidesArchivedDuplicatesButKeepsEmptyCustomGroups() {
        val active = SessionItem("a", "未读", unreadCount = 2)
        val archived = SessionItem("b", "归档", archived = true)
        val groups = activeGroups(listOf(
            SessionGroup("work", "工作", sessions = listOf(active, archived)),
            SessionGroup("empty", "资料", sessions = listOf(archived)),
            SessionGroup(DEFAULT_GROUP_ID, "未分组", isDefault = true, sessions = listOf(active, archived)),
        ))
        assertEquals(listOf("work", "empty"), groups.map { it.id })
        assertEquals(listOf(active), groups.flatMap { it.sessions })
        assertTrue(activeGroups(listOf(SessionGroup("d", "默认", isDefault = true, sessions = listOf(archived)))).isEmpty())
    }

    @Test fun groupWritesPreserveAbsentClearAndSet() {
        assertEquals(Optional.Absent, groupFieldChange("file", "file"))
        assertEquals(Optional.Absent, groupFieldChange(null, null))
        assertEquals(Optional.Null, groupFieldChange("file", null))
        assertEquals(Optional.of("folder"), groupFieldChange("file", "folder"))
    }

    private fun hit(id: String) = SessionSearchHit(id, id, 0, "title", null, null, null, false)

    @Test fun mergeUsesWireOffsetAndGuardsAgainstDuplicatePages() {
        val first = SearchPage().append(SessionSearchResult(listOf(hit("a"), hit("a")), 3))
        assertEquals(2, first.offset)
        assertEquals(1, first.hits.size)
        assertTrue(first.more)
        val second = first.append(SessionSearchResult(listOf(hit("b"), hit("c")), 3))
        assertEquals(4, second.offset)
        assertEquals(3, second.hits.size)
        assertFalse(second.more)
        assertFalse(first.append(SessionSearchResult(listOf(hit("a")), 3)).more)
        assertFalse(first.append(SessionSearchResult(emptyList(), 3)).more)
    }

    @Test fun methodMissingIsNotAnEmptyListOrRetry() {
        listOf(VadeException("-32601", "missing"), VadeException("NOT_FOUND", "unknown method 'session/search'")).forEach {
            val failure = sessionFailure(it, "查询失败")
            assertEquals(FailureKind.Unsupported, failure.kind)
            assertFalse(failure.retryable)
        }
        assertEquals(FailureKind.Read, sessionFailure(VadeException("NOT_FOUND", "missing row"), "失败").kind)
        assertTrue(sessionFailure(VadeException("TIMEOUT", "timeout"), "失败").retryable)
    }
}
