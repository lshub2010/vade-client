package vade.ui.pages.activity

import kotlin.test.*
import vade.ui.pages.real.toStatus
import vade.ui.protocol.LogLine
import vade.ui.protocol.TaskLogTailResult
import vade.ui.protocol.TaskState

class ActivityTailTest {
    private val granted = ActivityEntry("e-7", "只读测试", status = ActivityStatus.Running, logAvailable = true)
    private fun page(vararg lines: String, lost: Boolean = false, truncated: String? = null, eof: Boolean = false) =
        TaskLogTailResult(lines.map { LogLine(0, "stdout", it) }, "opaque", eof, truncated, lost)

    @Test fun explicitTaskListGrantAndBoundedReads() {
        val first = granted.tailRequest(null)
        assertEquals("e-7", first.taskId)
        assertEquals(200, first.lines)
        assertEquals(65_536, first.maxBytes)
        assertEquals(false, first.follow)
        assertEquals(0, first.waitMs)
        val follow = granted.tailRequest("opaque:7")
        assertEquals("opaque:7", follow.cursor)
        assertEquals(true, follow.follow)
        assertEquals(3_000, follow.waitMs)
        assertFailsWith<IllegalArgumentException> { granted.copy(logAvailable = false).tailRequest(null) }
        assertFailsWith<IllegalArgumentException> { granted.copy(id = " ").tailRequest(null) }
        assertFailsWith<IllegalArgumentException> { granted.tailRequest(" ") }
    }

    @Test fun fiveThousandLinesRetainOnlyTwoHundred() {
        var window = LogWindow()
        repeat(25) { n ->
            val lines = Array(200) { i -> (n * 200 + i).toString() }
            window = window.append(page(*lines), paused = false)
            assertTrue(window.rows.size <= 200)
        }
        assertEquals(200, window.rows.size)
        assertEquals("[stdout] 4800", window.rows.first())
        assertEquals("[stdout] 4999", window.rows.last())
        assertTrue(window.clipped)
    }

    @Test fun utf8BudgetAndPlainTextOnly() {
        val full = LogWindow().append(page("测试".repeat(30_000)), false)
        assertTrue(full.clipped)
        assertTrue(full.rows.sumOf { it.encodeToByteArray().size } in 65_530..65_536)
        assertFalse(full.rows.single().contains('\uFFFD'))
        val clean = full.append(page("普通\u001b[1m\n文本\u202E"), false)
        assertTrue(clean.rows.sumOf { it.encodeToByteArray().size } <= 65_536)
        assertEquals("[stdout] 普通 [1m 文本 ", clean.rows.single())
    }

    @Test fun pauseKeepsRowsAndCursorUnchangedUntilExplicitJump() {
        val current = LogWindow().append(page("first"), false)
        val paused = current.append(page("unseen").copy(cursor = "next"), true)
        assertTrue(paused.unseen)
        assertSame(current.rows, paused.rows)
        assertEquals(current.cursor, paused.cursor)
        assertSame(paused, paused.append(page("do not keep"), true))
    }

    @Test fun lostRowsTruncationAndEndAreExplicit() {
        val old = LogWindow().append(page("old"), false)
        val tail = old.append(page("new", lost = true, truncated = "head", eof = true), false)
        assertTrue(tail.lost && tail.eof && tail.clipped)
        assertEquals(listOf("[stdout] new"), tail.rows)
        assertTrue(old.append(page(truncated = "line"), false).clipped)
    }

    @Test fun onlyConfirmedCancellationIsCancelled() {
        assertEquals(ActivityStatus.Cancelled, TaskState.CANCELLED.toStatus())
        assertEquals("已取消", ActivityStatus.Cancelled.label())
        assertEquals(ActivityStatus.Running, TaskState.CANCELLING.toStatus())
        assertEquals(ActivityStatus.Failed, TaskState.UNKNOWN.toStatus())
        assertEquals(ActivityStatus.Failed, TaskState.FAILED.toStatus())
        assertEquals(ActivityStatus.Completed, TaskState.COMPLETED.toStatus())
    }
}
