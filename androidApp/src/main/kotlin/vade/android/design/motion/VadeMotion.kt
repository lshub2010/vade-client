package vade.android.design.motion

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext

/**
 * Vade 动效常量：三条曲线 + 四个时长 + 按压缩放。
 *
 * 规则：
 *  - UI 动画 < 300ms；抽屉单独 400ms；
 *  - 进入 / 退出只允许 ease-out，**永远不用 ease-in**；
 *  - 强 ease-out `0.23, 1, 0.32, 1`；屏幕内位移 `0.77, 0, 0.175, 1`；抽屉 `0.32, 0.72, 0, 1`；
 *  - **禁 `scale(0)`**：进入从 [EnterFromScale]（0.95）+ opacity 起；
 *  - 键盘发起 / 每天 100+ 次的操作（发送消息、切会话、快捷键）**不做动画** ——
 *    由调用点决定，这条常量层不替它们兜底。
 *
 * 用 `const` 是为了能在 `tween` 的默认参数里直接使用。
 */
object VadeMotion {

    /** 微交互：按压、图标切换。 */
    const val FastMs: Int = 120
    const val ReleaseMs: Int = 100
    const val DrawerExitMs: Int = 240

    /** 标准进出场：淡入淡出、选中指示器滑动。 */
    const val StandardMs: Int = 200

    /** 较慢的层级切换（对话框、较远位移）。 */
    const val SlowMs: Int = 300

    /** 抽屉 / 底部弹层。 */
    const val DrawerMs: Int = 400

    /** 按压目标缩放。不要传 0（元素会「消失」）。 */
    const val PressScale: Float = 0.97f
    const val DragScale: Float = 1.04f
    const val DockSnapThreshold: Float = .004f

    /** 进入时的起始缩放 —— 替代 `scale(0)`。 */
    const val EnterFromScale: Float = 0.95f

    /** 强 ease-out。进入与退出都用它：退出也走 ease-out 才不会「越走越快」。 */
    val Enter: Easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

    /** 屏幕内移动（指示器、元素换位）。 */
    val Move: Easing = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

    /** 抽屉上滑 / 下滑。 */
    val Drawer: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /** 带默认曲线的 `tween` 快捷方式。 */
    fun <T> tween(
        durationMs: Int = StandardMs,
        easing: Easing = Enter,
    ): TweenSpec<T> = tween(durationMillis = durationMs, easing = easing)
}

/**
 * 当前设备是否开启了「减少动态效果」（无障碍 / 开发者选项）。
 *
 * Android 读 `Settings.Global.ANIMATOR_DURATION_SCALE`，为 0 即视为开启。
 * 读不到（权限 / 异常）就返回 `false`（按正常动效处理），**绝不让探测异常冒进组合**。
 *
 * 减少动效 ≠ 减少信息：保留透明度变化，去掉位移与缩放。
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val resolver = context.contentResolver
    fun readScale() = runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    val reduced = remember(resolver) { mutableStateOf(readScale()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced.value = readScale() }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer
            )
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    return reduced.value
}

/**
 * 按压缩放反馈：默认 `0.97` / `120ms` / ease-out。
 *
 * 用法（`clickable` 与它共用同一个 [interactionSource]，否则拿不到按压态）：
 * ```
 * val interaction = remember { MutableInteractionSource() }
 * Box(
 *   Modifier
 *     .clickable(interactionSource = interaction, indication = null, onClick = onClick)
 *     .pressScale(interaction)
 * )
 * ```
 *
 * @param interactionSource 必须与 `clickable` 用的是**同一个**实例。
 * @param enabled 为 false 时保持 1f。
 * @param reducedMotion 开启时**不做缩放**（位移 / 缩放都去掉）。
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    reducedMotion: Boolean = rememberReducedMotion(),
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) VadeMotion.PressScale else 1f,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else if (pressed) VadeMotion.FastMs else VadeMotion.ReleaseMs,
            easing = VadeMotion.Enter,
        ),
        label = "pressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
