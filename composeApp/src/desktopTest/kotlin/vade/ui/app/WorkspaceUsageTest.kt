package vade.ui.app

import kotlin.test.*
import vade.ui.protocol.*

class WorkspaceUsageTest {
    private val usage = VadeUsage(8, 3, 11, "builtin/local", "builtin", "session", 1, 0, 0)
    private fun completed(session: String, seq: Long) =
        TurnCompleted(seq, false, TurnCompletedPayload("turn-$seq", "completed", usage, "stop"), session)
    private fun warning(
        session: String? = "a", target: String? = session, scope: String = "session",
        state: String = "warn", degraded: Boolean = false, limit: Long = 10L,
    ) = UsageBudget(7L, false, UsageBudgetPayload(scope, state, 9, limit, 0.9, degraded, target), session)

    @Test fun turnHintsAreScopedBoundedAndNeverReplaceNewerFinalEvents() {
        val box = WorkspaceNotices()
        assertNull(box.record(completed("a", 1)))
        assertSame(usage, box.usage.turn("a")?.usage)
        assertNull(box.usage.turn("b"))
        val failed = TurnFailed(3, false, TurnFailedPayload("t2", "failed", "UNAVAILABLE", "private", null, null), "a")
        assertNotNull(box.record(failed)) // existing OS notification policy remains intact
        box.record(completed("a", 2))
        assertEquals("失败", box.usage.turn("a")?.state)
        assertNull(box.usage.turn("a")?.usage)
        box.record(TurnInterrupted(4, false, TurnInterruptedPayload("t3", "interrupted", "user", usage, null, null), "a"))
        assertEquals("已中断", box.usage.turn("a")?.state)
        repeat(50) { box.record(completed("other-$it", 1)) }
        assertNull(box.usage.turn("a"))
        assertNotNull(box.usage.turn("other-49"))
        box.dispose()
        assertNull(box.usage.turn("other-49"))
        box.record(completed("a", 5))
        assertNull(box.usage.turn("a"))
    }

    @Test fun onlyMatchingBudgetWarningsSurfaceAndAStaleDismissCannotClearANewerAlert() {
        val box = WorkspaceNotices()
        assertNull(box.record(warning(target = "b")))
        box.record(warning(null))
        box.record(warning(state = "off"))
        box.record(warning(limit = 0))
        assertNull(box.usage.alert("a"))
        assertNull(box.usage.alert("b"))
        assertNull(box.record(warning(target = null)))
        val first = assertNotNull(box.usage.alert("a"))
        assertNull(box.usage.alert("b"))
        assertNull(box.record(warning(state = "exceeded", degraded = true)))
        box.usage.dismiss(first)
        val second = assertNotNull(box.usage.alert("a"))
        assertTrue("计量不完整" in second.label)
        box.usage.dismiss(second)
        box.record(warning(state = "exceeded", degraded = true))
        assertNull(box.usage.alert("a"))
        assertEquals(0, box.count)
    }

    @Test fun aggregateExhaustionTakesPriorityOverAnOlderWarningButExpiresAtMidnight() {
        var now = 86_399_999L
        val feed = WorkspaceUsage { now }
        feed.record(warning())
        val scoped = assertNotNull(feed.alert("a"))
        feed.record(warning(scope = "day", state = "exceeded"))
        assertEquals(0L, feed.alert("a")?.day)
        assertEquals(1L, feed.untilMidnight())
        feed.expireDay()
        assertEquals(0L, feed.alert("a")?.day)
        now++
        feed.expireDay()
        assertSame(scoped, feed.alert("a"))
        // Even a backward movement of the local clock must not resurrect the expired notification.
        now--
        assertNull(feed.alert("b"))
        feed.clear()
        assertNull(feed.alert("a"))
    }

    @Test fun dailyCountersAreAggregateOnlyOncePerUtcDay() {
        var now = 86_399_999L
        val feed = WorkspaceUsage { now }
        val daily = warning(scope = "day", session = "a")
        feed.record(daily)
        val first = assertNotNull(feed.alert("b"))
        assertNull(first.session)
        assertNull(first.payload.sessionId)
        feed.dismiss(first)
        feed.record(daily)
        assertNull(feed.alert("a"))
        now += 1
        feed.record(daily)
        assertNotNull(feed.alert("a"))
        now += 86_400_000
        assertNull(feed.alert("a"))
    }
}
