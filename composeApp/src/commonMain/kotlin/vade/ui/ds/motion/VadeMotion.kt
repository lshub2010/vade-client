package vade.ui.ds.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween

/**
 * Vade 动效常量：三条曲线 + 四个时长。
 *
 * 规则来自 emil（Vercel / Linear 设计工程师）的动效标准，逐条对齐：
 *  - UI 动画 < 300ms；抽屉可以到 500ms（这里取 400）；
 *  - 进入/退出只允许 ease-out，**永远不用 ease-in**；
 *  - 强 ease-out：`0.23, 1, 0.32, 1`；
 *  - 屏幕内位移：`0.77, 0, 0.175, 1`；
 *  - 抽屉：`0.32, 0.72, 0, 1`；
 *  - 高频操作不加动画（由调用点决定，例如快捷键路径直接改状态）。
 *
 * 时长数字与 `VadeMotionTokens` 一致；这里用 `const` 是为了能在 `tween` 的
 * 默认参数里直接使用。
 */
object VadeMotion {

    /** 微交互：按压、hover、图标切换。 */
    const val FastMs: Int = 120

    /** 标准进出场：淡入淡出、选中指示器滑动。 */
    const val StandardMs: Int = 200

    /** 较慢的层级切换（对话框、较远位移）。 */
    const val SlowMs: Int = 300

    /** 抽屉 / 底部弹层（emil 允许到 500ms）。 */
    const val DrawerMs: Int = 400

    /**
     * 强 ease-out。进入与退出都用它：退出也走 ease-out 才不会"越走越快"。
     * `CubicBezierEasing` 与 CSS `cubic-bezier(0.23, 1, 0.32, 1)` 等价。
     */
    val Enter: Easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

    /** 屏幕内移动（指示器、元素换位）。 */
    val Move: Easing = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

    /** 抽屉上滑/下滑。 */
    val Drawer: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /** 带默认曲线的 `tween` 快捷方式。 */
    fun <T> tween(
        durationMs: Int = StandardMs,
        easing: Easing = Enter,
    ): TweenSpec<T> = tween(durationMillis = durationMs, easing = easing)
}
