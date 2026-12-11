package vade.ui.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `topBarCollapseProgress`：滚动位置 → 大标题/小标题的进度（0..1）。
 *
 * 两条边界最容易出事：滚动为负（回弹 overscroll）不能被当成进度；阈值非正不能除零。
 * 收起判据是「进度 ≥ 0.5」，所以 24px 与 47px 都在大标题一侧，48px 才收起。
 */
class TopBarCollapseTest {

    @Test
    fun thresholdIs48px() {
        assertEquals(48f, TopBarCollapseThresholdPx)
    }

    @Test
    fun topOfTheListIsFullyExpanded() {
        assertEquals(0f, topBarCollapseProgress(0f))
    }

    @Test
    fun negativeOverscrollClampsToZero() {
        assertEquals(0f, topBarCollapseProgress(-120f))
    }

    @Test
    fun halfwayScrollIsHalfwayProgress() {
        assertEquals(0.5f, topBarCollapseProgress(24f), 1e-6f)
    }

    @Test
    fun collapsedIsClampedAtOne() {
        assertEquals(1f, topBarCollapseProgress(48f))
        assertEquals(1f, topBarCollapseProgress(480f))
    }

    @Test
    fun collapseSwitchesExactlyAtHalfProgress() {
        assertFalse(topBarCollapseProgress(23f) >= 0.5f, "47% 还是大标题")
        assertTrue(topBarCollapseProgress(24f) >= 0.5f, "过半即收起（48px 阈值）")
    }

    @Test
    fun customThresholdScalesTheProgress() {
        assertEquals(0.5f, topBarCollapseProgress(50f, thresholdPx = 100f), 1e-6f)
        assertEquals(1f, topBarCollapseProgress(250f, thresholdPx = 100f))
    }

    @Test
    fun nonPositiveThresholdFallsBackToOneInsteadOfDividingByZero() {
        assertEquals(0f, topBarCollapseProgress(0f, thresholdPx = 0f))
        assertEquals(1f, topBarCollapseProgress(10f, thresholdPx = 0f))
        assertEquals(1f, topBarCollapseProgress(10f, thresholdPx = -48f))
    }

    @Test
    fun nanScrollIsTreatedAsTop() {
        assertEquals(0f, topBarCollapseProgress(Float.NaN))
    }

    @Test
    fun progressIsAlwaysInsideTheUnitRange() {
        for (offset in listOf(-1_000f, -0.1f, 0f, 1f, 24f, 47.9f, 48f, 1_000f)) {
            val progress = topBarCollapseProgress(offset)
            assertTrue(progress in 0f..1f, "offset=$offset → $progress 越界")
        }
    }
}
