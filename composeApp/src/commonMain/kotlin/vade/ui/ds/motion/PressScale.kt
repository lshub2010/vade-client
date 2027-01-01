package vade.ui.ds.motion

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import vade.ui.ds.tokens.VadeDesign
import androidx.compose.ui.graphics.graphicsLayer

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
 * @param interactionSource 必须与 clickable 用的是**同一个**实例。
 * @param enabled 为 false 时保持 1f。
 * @param pressedScale 按下的目标缩放。0.97 是 emil 的建议值；不要传 0（元素会"消失"）。
 * @param durationMs 100–160ms 区间；默认 120。
 * @param reducedMotion 开启时**不做缩放**（位移/缩放都去掉），返回原尺寸。
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    durationMs: Int = VadeDesign.motion.fastMs,
    reducedMotion: Boolean = rememberReducedMotion(),
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) pressedScale else 1f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else durationMs, easing = VadeDesign.motion.enter),
        label = "pressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
