package vade.ui.ds.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.TweenSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 动效令牌：三条曲线 + 四个时长，对照 emil 的动效标准逐条钉住。
 *
 * 为什么值本身值得测：这些数字被 8 个组件共用，改错一个不会让任何页面报错，只会让
 * 整个 App 的「手感」悄悄变差 —— 而手感没有编译期检查。曲线用 `transform(t)` 与
 * 字面量 `CubicBezierEasing` 求值比对，比拿私有控制点做字段比较更稳。
 */
class VadeMotionTest {

    @Test
    fun durationsMatchTheDocumentedLadder() {
        assertEquals(120, VadeMotion.FastMs)
        assertEquals(200, VadeMotion.StandardMs)
        assertEquals(300, VadeMotion.SlowMs)
        assertEquals(400, VadeMotion.DrawerMs)
    }

    @Test
    fun durationsAreStrictlyIncreasing() {
        assertTrue(VadeMotion.FastMs < VadeMotion.StandardMs)
        assertTrue(VadeMotion.StandardMs < VadeMotion.SlowMs)
        assertTrue(VadeMotion.SlowMs < VadeMotion.DrawerMs)
    }

    @Test
    fun uiMotionStaysUnderThe300msBudgetAndDrawersUnder500() {
        assertTrue(VadeMotion.FastMs <= 300, "UI 动效 < 300ms")
        assertTrue(VadeMotion.StandardMs <= 300, "UI 动效 < 300ms")
        assertTrue(VadeMotion.SlowMs <= 300, "UI 动效 < 300ms")
        assertTrue(VadeMotion.DrawerMs <= 500, "抽屉允许到 500ms")
    }

    @Test
    fun enterCurveIsTheStrongEaseOut() {
        assertSameCurve(CubicBezierEasing(0.23f, 1f, 0.32f, 1f), VadeMotion.Enter)
    }

    @Test
    fun moveCurveIsTheOnScreenDisplacementCurve() {
        assertSameCurve(CubicBezierEasing(0.77f, 0f, 0.175f, 1f), VadeMotion.Move)
    }

    @Test
    fun drawerCurveIsTheSheetCurve() {
        assertSameCurve(CubicBezierEasing(0.32f, 0.72f, 0f, 1f), VadeMotion.Drawer)
    }

    @Test
    fun theThreeCurvesAreActuallyDifferent() {
        // 三条曲线若被复制粘贴成同一条，上面的逐条断言仍可能全绿（如果预期值也一起改坏）。
        // 这里断言它们彼此不同：进入曲线在 t=0.5 处明显快于位移曲线。
        assertFalse(approx(VadeMotion.Enter.transform(0.5f), VadeMotion.Move.transform(0.5f)))
        assertFalse(approx(VadeMotion.Enter.transform(0.5f), VadeMotion.Drawer.transform(0.5f)))
        assertTrue(
            VadeMotion.Enter.transform(0.5f) > VadeMotion.Move.transform(0.5f),
            "强 ease-out 的起步必须比屏幕内位移曲线更快",
        )
    }

    @Test
    fun curvesStartAtZeroAndEndAtOne() {
        for (easing in listOf(VadeMotion.Enter, VadeMotion.Move, VadeMotion.Drawer)) {
            assertEquals(0f, easing.transform(0f), 1e-4f)
            assertEquals(1f, easing.transform(1f), 1e-4f)
        }
    }

    @Test
    fun enterAndDrawerAreEaseOutNotEaseIn() {
        // 进入/退出只允许 ease-out：t=0.25 处进度必须领先线性。
        for (easing in listOf(VadeMotion.Enter, VadeMotion.Drawer)) {
            assertTrue(
                easing.transform(0.25f) > 0.25f,
                "进出场曲线起步不许慢于线性（那就是 ease-in）",
            )
        }
    }

    @Test
    fun moveCurveIsTheSymmetricOnScreenDisplacementCurve() {
        // 屏幕内换位不是进出场：先慢后快再收，0.25 处低于线性、0.75 处高于线性。
        assertTrue(VadeMotion.Move.transform(0.25f) < 0.25f)
        assertTrue(VadeMotion.Move.transform(0.75f) > 0.75f)
    }

    @Test
    fun tweenDefaultsToStandardDurationAndEnterCurve() {
        val spec: TweenSpec<Float> = VadeMotion.tween()
        assertEquals(VadeMotion.StandardMs, spec.durationMillis)
        assertSameCurve(VadeMotion.Enter, spec.easing)
    }

    @Test
    fun tweenAcceptsExplicitDurationAndCurve() {
        val spec: TweenSpec<Float> = VadeMotion.tween(durationMs = VadeMotion.DrawerMs, easing = VadeMotion.Drawer)
        assertEquals(400, spec.durationMillis)
        assertSameCurve(VadeMotion.Drawer, spec.easing)
    }

    // --- helpers -------------------------------------------------------------

    private fun assertSameCurve(expected: Easing, actual: Easing) {
        val target = expected as? CubicBezierEasing ?: error("$expected 不是 CubicBezierEasing")
        val curve = actual as? CubicBezierEasing ?: error("$actual 不是 CubicBezierEasing")
        for (t in listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f)) {
            assertEquals(
                target.transform(t),
                curve.transform(t),
                1e-5f,
                "曲线在 t=$t 处的进度不同 —— 控制点漂了",
            )
        }
    }

    private fun approx(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
}
