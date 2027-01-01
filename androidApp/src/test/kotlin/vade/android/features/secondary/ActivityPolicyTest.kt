package vade.android.features.secondary

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.protocol.*

class ActivityPolicyTest {
    private fun inbox() = SecondaryInbox(InMemoryPreferenceBackend())
    private val quota = UsageBudgetPayload("session", "warn", 80L, 100L, .8, false, "s")
    private val usage = VadeUsage(2, 3, 5, "test/model", "test", "native", 1, null, null)

    @Test fun failedInterruptedAndUnmeteredTurnsReplaceEarlierUsage() {
        val state = inbox()
        state.receive(TurnCompleted(1, false, TurnCompletedPayload("one", "completed", usage, null), "s"))
        state.receive(TurnFailed(2, false, TurnFailedPayload("two", "failed", "TIMEOUT", "redacted", usage, null), "s"))
        assertEquals(ObservedTurn("two", "失败", usage), state.lastUsage["s"])
        state.receive(TurnInterrupted(3, false, TurnInterruptedPayload("three", "interrupted", "user", null, null, null), "s"))
        assertEquals(ObservedTurn("three", "已中断", null), state.lastUsage["s"])
        state.receive(TurnCompleted(4, false, TurnCompletedPayload("four", "completed", usage, null), "other"))
        assertNull(state.lastUsage["s"]?.usage)
        assertEquals(usage, state.lastUsage["other"]?.usage)
    }

    @Test fun budgetDedupeRespectsScopeAndUtcPeriodAndNeverClaimsARefusal() {
        val start = budgetAlert(quota, "s", 0)!!
        assertEquals(start.key, budgetAlert(quota, "s", 86_400_000)!!.key)
        assertNull(budgetAlert(quota, "other", 0))
        assertNull(budgetAlert(quota.copy(scope = "unknown"), "s", 0))
        assertNull(budgetAlert(quota.copy(state = "off"), "s", 0))
        val day = quota.copy(scope = "day")
        assertEquals(budgetAlert(day, "s", 0)!!.key, budgetAlert(day, "other", 86_399_999)!!.key)
        assertNotEquals(budgetAlert(day, "s", 0)!!.key, budgetAlert(day, "s", 86_400_000)!!.key)
        val state = inbox()
        state.receive(UsageBudget(1, false, quota, "s"))
        val exceeded = quota.copy(state = "exceeded", degraded = true)
        state.receive(UsageBudget(2, false, exceeded, "s"))
        state.receive(UsageBudget(3, false, quota, "s"))
        assertTrue(state.budgetNotice!!.label.contains("计量不完整"))
        assertFalse(state.budgetNotice!!.label.contains("拒绝"))
    }

    @Test fun hidingHistoryCannotHideLiveWorkOrAffectAnotherConnection() {
        fun task(id: String, status: String) = TaskView.fromJson(buildJsonObject {
            put("task_id", id); put("state", status)
        })
        val state = inbox()
        state.hideHistory(listOf(task("a", "completed"), task("b", "running"), task("c", "future"), task("d", "failed")))
        assertEquals(setOf("a", "d"), state.hiddenTasks.keys.toSet())
        assertTrue(inbox().hiddenTasks.isEmpty())
    }

    @Test fun sideActivityIsOnlyOfferedOnAnOpenConnectedSession() {
        assertEquals("session", activityPaneSession(0, false, "session", true))
        assertNull(activityPaneSession(0, true, "session", true))
        assertNull(activityPaneSession(0, false, "session", false))
        assertNull(activityPaneSession(0, false, null, true))
        assertNull(activityPaneSession(0, false, " ", true))
        for (route in 1..3) assertNull(activityPaneSession(route, false, "session", true))
    }

    @Test fun sideActivityOnlyProjectsUniqueLiveRowsForExactSessionUpToFifty() {
        fun row(id: String, session: String?, state: String) = TaskView.fromJson(buildJsonObject {
            put("task_id", id)
            session?.let { put("session_id", it) }
            put("state", state)
        })
        val live = (1..51).map { row("live-$it", "session", "running") }
        val filtered = sessionActivityRows("session", listOf(
            row("live-1", "other", "running"),
            row("private", null, "waiting_approval"),
            row("past", "session", "completed"),
            row("", "session", "running"),
            live.first(),
        ) + live)
        assertEquals(live.take(50).map { it.taskId }, filtered.map { it.taskId })
        assertTrue(sessionActivityRows("other-2", live).isEmpty())
    }

    @Test fun duplicateCompletionDoesNotResurrectReadNotifications() {
        val state = inbox()
        val terminal = TaskFinishedPayload.fromJson(buildJsonObject {
            put("task_id", "a"); put("kind", "job"); put("state", "failed")
            put("code", "TIMEOUT"); put("message", "private error details")
        })
        state.receive(TaskFinished(1, false, terminal))
        assertEquals(1, state.activityCount)
        assertEquals("任务超时 · TIMEOUT", state.failures["a"])
        assertEquals("任务执行失败", taskFailure("private error details"))
        state.readActivity()
        state.receive(TaskFinished(2, false, terminal))
        assertEquals(0, state.activityCount)
    }

    @Test fun logWindowBoundsRowsAndUtf8BytesAcrossIncrementalReplies() {
        fun page(rows: List<LogLine>, end: Boolean = false) = TaskLogTailResult(rows, "cursor", end, null, false)
        fun line(n: Int, text: String) = LogLine(n.toLong(), "core", text)
        val initial = LogWindow().append(page((1..200).map { line(it, "$it") }))
        assertFalse(initial.truncated)
        val rolled = initial.append(page(listOf(line(201, "201"))))
        assertEquals(200, rolled.lines.size)
        assertTrue(rolled.truncated)
        assertEquals(2L, rolled.lines.first().ts)
        val text = "测".repeat(3000)
        val large = rolled.append(page((202..210).map { line(it, text) }, true))
        assertTrue(large.eof)
        assertEquals(210L, large.lines.last().ts)
        assertTrue(large.lines.sumOf { it.text.encodeToByteArray().size } <= LOG_BYTES)
        assertEquals("cursor", large.cursor)
        val lost = LogWindow().append(page(emptyList()).copy(lost = true))
        assertTrue(lost.truncated)
    }
}
