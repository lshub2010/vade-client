package vade.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.ui.protocol.ApprovalNotice

class ApprovalBannerTest {
    @Test fun onlyOtherSessionsNeedASeparateBanner() {
        val current = ApprovalNotice("current", "turn", "request", 2000)
        assertNull(visibleApproval(listOf(current), "current", 1000))
        assertSame(current, visibleApproval(listOf(current), null, 1000))
        assertNull(visibleApproval(emptyList(), null, 1000))
    }

    @Test fun preferLiveRequestsButKeepExpiredNoticeUntilCoreRemovesIt() {
        val expired = ApprovalNotice("a", "turn", "first", 1000)
        val live = ApprovalNotice("b", "turn", "second", 2000)
        val list = listOf(expired, live)
        assertSame(live, visibleApproval(list, null, 1000))
        assertSame(expired, visibleApproval(list, null, 2000))
        assertFalse(expired.canOpen(list, 500)) // clock rollback cannot reopen an expired row
        assertFalse(live.canOpen(list, 2000))
    }

    @Test fun tapsRequireThisExactNoticeOnTheLiveConnection() {
        val row = ApprovalNotice("session", "turn", "id", 2000)
        val replacement = ApprovalNotice("session", "turn", "id", 2000)
        assertTrue(row.canOpen(listOf(row), 1999))
        assertFalse(row.canOpen(emptyList(), 1999)) // disconnected or resolved
        assertFalse(row.canOpen(listOf(replacement), 1999))
        assertFalse(row.canOpen(listOf(row), 2000))
    }
}
