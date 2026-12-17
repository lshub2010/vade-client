package vade.ui.app

import kotlin.test.*
import vade.ui.pages.profile.NotificationKind
import vade.ui.protocol.*

class WorkspaceNoticesTest {
    private fun finished(id: String, state: String = "completed", code: String? = null,
                         forced: Boolean = false, seq: Long = 1) = TaskFinished(
        seq, false,
        TaskFinishedPayload(
            taskId = id, kind = "job", parentId = null, depth = 0, state = state, durationMs = 125L,
            summary = "private output", code = code, message = "private exception", forced = forced,
            by = "user", usage = null,
        ), "private-session",
    )

    @Test fun terminalIdDedupesAcrossRedeliveryAndOnlyAFixedNotificationLeavesTheApp() {
        val box = WorkspaceNotices()
        val notice = assertNotNull(box.record(finished("private-task")))
        assertEquals(NotificationKind.TaskDone, notice.kind)
        assertFalse(notice.body.contains("private"))
        assertFalse(notice.toString().contains("private"))
        assertNull(box.record(finished("private-task", seq = 99)))
        assertEquals(1, box.count)
        assertFalse(box.request("not-from-this-owner"))
        assertTrue(box.request())
        val request = assertNotNull(box.jump)
        assertEquals("private-task", request.id)
        box.resolved(request)
        assertNull(box.jump)
        assertNull(box.record(finished("private-task")))
        assertEquals(0, box.count)
        box.dispose()
        assertFalse(box.request("private-task"))
        assertNull(box.record(finished("new-task")))
    }

    @Test fun jumpsAreOneShotAndTheNewestPendingSelectionWins() {
        val box = WorkspaceNotices()
        repeat(280) { box.record(finished("t$it")) }
        assertNull(box.hint("t79"))
        assertEquals(50, box.count)
        assertTrue(box.request())
        val old = assertNotNull(box.jump)
        assertEquals("t279", old.id)
        assertTrue(box.request("t278"))
        box.resolved(old)
        val current = assertNotNull(box.jump)
        assertEquals("t278", current.id)
        box.resolved(current)
        assertEquals(49, box.count)
        box.read("t279")
        assertEquals(48, box.count)
    }

    @Test fun invalidStatesDoNotCreateAnAlertAndUntrustedErrorTextIsNeverAStatusCode() {
        val box = WorkspaceNotices()
        assertNull(box.record(finished("")))
        assertNull(box.record(finished("a", "running")))
        assertNull(box.record(finished("a", "future_state")))
        box.record(finished("a", "failed", code = "private stack trace"))
        assertNull(box.hint("a")?.code)
        box.record(finished("b", "failed", code = "MODEL_ERROR"))
        assertEquals("MODEL_ERROR", box.hint("b")?.code)
        box.record(finished("c", "cancelled", forced = true))
        assertTrue(assertNotNull(box.hint("c")).forced)
    }

    @Test fun skillProposalsAreDedupedByRevisionAndNeverCountedAsTasks() {
        val box = WorkspaceNotices()
        fun event(revision: Int) = SkillProposed(
            10, false, SkillProposedPayload("private skill", "proposal", revision, 1, "pending"),
        )
        assertEquals(NotificationKind.SkillProposal, box.record(event(2))?.kind)
        assertNull(box.record(event(2)))
        assertFalse(assertNotNull(box.record(event(3))).body.contains("private"))
        assertEquals(0, box.count)
    }
}
