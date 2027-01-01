package vade.android.features.secondary

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*
import vade.ui.protocol.*
import vade.ui.pages.profile.NotificationKind
import vade.ui.pages.profile.InMemoryPreferenceBackend

class SystemNoticesTest {
    private fun item(id: String = "private-task"): EventNotice {
        val task = TaskFinishedPayload.fromJson(buildJsonObject {
            put("task_id", id); put("kind", "job"); put("state", "failed")
            put("message", "private-message"); put("summary", "private-summary")
        })
        return requireNotNull(eventNotice(TaskFinished(1L, false, task, "private-session"), 0))
    }

    @Test fun notificationDoesNotExposeTaskOrSessionAndUsesOneShotTicket() {
        val center = NoticeTickets()
        val notice = item()
        val ticket = requireNotNull(center.issue(notice))
        assertFalse(ticket.contains("private"))
        assertFalse(notice.title.contains("private"))
        assertEquals(NotificationKind.Failure, notice.kind)
        assertEquals("private-task", notice.task?.taskId)
        assertEquals("private-session", notice.task?.sessionId)
        assertNull(center.issue(notice))
        assertNull(center.use("private-task", 0))
        assertNull(NoticeTickets().use(ticket, 0))
        assertEquals(notice, center.use(ticket, 0))
        assertNull(center.use(ticket, 0))
        assertNull(center.issue(notice))
    }

    @Test fun approvalExpiryAndRevocationInvalidatePendingTap() {
        val request = TurnApprovalRequiredPayload("t", "req", "read",
            buildJsonObject { put("secret","never show") }, "high", 5_000, null, null, null, null)
        val event = TurnApprovalRequired(1, false, request)
        assertNull(eventNotice(event, 5_000))
        val notice = requireNotNull(eventNotice(event, 1))
        assertFalse(notice.title.contains("never"))
        val center = NoticeTickets()
        val ticket = requireNotNull(center.issue(notice))
        assertNull(center.use(ticket, 5_000))
        val other = requireNotNull(center.issue(item()))
        assertEquals(listOf(other), center.removeWhere { true })
        assertNull(center.use(other, 6_000))
    }

    @Test fun failureNoticeAndInboxStayIndependentOfSystemPermission() {
        val inbox = SecondaryInbox(InMemoryPreferenceBackend())
        inbox.setNotification(NotificationKind.Failure, true)
        val event = TurnFailed(1, false, TurnFailedPayload("t", "failed", "TIMEOUT", "private", null, null), "s")
        inbox.receive(event)
        inbox.receive(event)
        assertEquals(1, inbox.activityCount)
        val notice = requireNotNull(eventNotice(event, 0))
        assertEquals("s", notice.session)
        assertFalse(notice.title.contains("private"))
        inbox.setNotification(NotificationKind.Failure, false)
        assertEquals(0, inbox.activityCount)
        assertEquals("失败", inbox.lastUsage["s"]?.state)
    }
}
