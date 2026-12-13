package vade.android.design.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.shapes.RoundedRectangularShape
import vade.android.design.tokens.VadeDesign

/**
 * 当前页面提供的背景捕获源。为 `null` 时 [vadeGlass] 自动走降级路径。
 *
 * 正常情况下不需要手动读它：用 [VadeBackdropHost] 包住页面即可，它会把 backdrop
 * 下发给整棵子树。
 */
val LocalVadeBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * 创建一个背景捕获层（`LayerBackdrop`）。
 *
 * 必须配合 [VadeBackdropHost] 使用：玻璃要「透」出东西，就需要一个**在玻璃之下完整绘制**
 * 的节点被录进 layer。
 */
@Composable
fun rememberVadeBackdrop(): LayerBackdrop = rememberLayerBackdrop()

/**
 * 把页面背景录进 [backdrop]，并把 `Backdrop` 通过 [LocalVadeBackdrop] 下发给子树。
 *
 * ```
 * val backdrop = rememberVadeBackdrop()
 * VadeBackdropHost(
 *     backdrop = backdrop,
 *     background = { PageCanvas() },
 * ) {
 *     // 这里放所有控制层玻璃（顶栏 / 底栏 / 弹层 / 菜单 / HUD）
 * }
 * ```
 *
 * @param backdrop 由 [rememberVadeBackdrop] 创建。
 * @param background 背景内容，铺满整个 Host；它会被录进 backdrop。
 * @param content 前景（玻璃控制层）。
 */
@Composable
fun VadeBackdropHost(
    backdrop: LayerBackdrop,
    modifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    Box(modifier) {
        Box(
            Modifier
                .matchParentSize()
                .layerBackdrop(backdrop),
            content = background,
        )
        CompositionLocalProvider(LocalVadeBackdrop provides backdrop) {
            content()
        }
    }
}

/**
 * **液态玻璃的唯一底座。** 全 `androidApp` 里只有本文件调用 backdrop 的绘制入口；
 * 其它文件只调这个封装。
 *
 * 管线（按 [vadeGlassTier] 的档位）：
 *  - `Refraction` —— `vibrancy()` + `blur(2dp)` + `lens(12dp, 24dp)`（真折射透镜）
 *    + 边缘高光 + 半透明底色；
 *  - `Blur` —— 同上但**关掉 lens**（无 RuntimeShader 的系统上 lens 会在 draw 阶段抛）；
 *  - `Flat` —— 交给 [vadeGlassFallback]：半透明纯色 + 1dp 描边 + 顶部高光。
 *    层不会消失、不会崩，只是没有模糊与折射。
 *
 * 玻璃**只用于控制层**（导航栏 / 底栏 / 弹层 / 菜单 / HUD），
 * 内容层（列表卡片 / 消息气泡）不要用它。
 *
 * @param backdrop 背景源；默认读 [LocalVadeBackdrop]。为 `null` 时走降级。
 * @param shape 层形状。`lens` 只接受带 SDF 的形状（`CornerBasedShape` /
 *   `RoundedRectangularShape`），传其它形状时**自动关掉 lens**，不会像直接调库那样抛异常。
 * @param tintColor 玻璃底色（不带 alpha；alpha 由令牌给）。
 * @param borderColor 描边色。
 * @param borderWidth 描边宽度。
 * @param highlight 是否画边缘高光。
 */
@Composable
fun Modifier.vadeGlass(
    backdrop: Backdrop? = LocalVadeBackdrop.current,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    tintColor: Color = VadeDesign.colors.surface,
    borderColor: Color = VadeDesign.colors.border,
    borderWidth: Dp = VadeDesign.metrics.strokeHairline,
    highlight: Boolean = true,
): Modifier {
    val glass = VadeDesign.glass
    val tier = if (backdrop == null) VadeGlassTier.Flat else vadeGlassTier()

    if (tier == VadeGlassTier.Flat || backdrop == null) {
        return vadeGlassFallback(
            shape = shape,
            tint = tintColor.copy(alpha = glass.fallbackTintAlpha),
            borderColor = borderColor,
            borderWidth = borderWidth,
            highlightColor = VadeDesign.colors.glassHighlight,
            highlightStop = glass.highlightStop,
        )
    }

    // lens() 只支持带 SDF 的形状；其它形状只画模糊，避免 draw 阶段抛异常。
    val lensSafe = tier == VadeGlassTier.Refraction &&
        (shape is CornerBasedShape || shape is RoundedRectangularShape)

    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(glass.blurRadius.toPx())
            if (lensSafe) {
                lens(glass.lensHeight.toPx(), glass.lensAmount.toPx(), chromaticAberration = true)
            }
        },
        highlight = { if (highlight) Highlight.Ambient else null },
        shadow = null,
        onDrawSurface = {
            drawRect(tintColor.copy(alpha = glass.tintAlpha))
        },
    )
}

/**
 * [vadeGlass] 的盒子版本：形状 + 内边距 + 内容。
 *
 * @param contentPadding 内容内边距。
 * @param content 内容。
 */
@Composable
fun VadeGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    backdrop: Backdrop? = LocalVadeBackdrop.current,
    tintColor: Color = VadeDesign.colors.surface,
    borderColor: Color = VadeDesign.colors.border,
    borderWidth: Dp = VadeDesign.metrics.strokeHairline,
    highlight: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(VadeDesign.spacing.space16),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .vadeGlass(
                backdrop = backdrop,
                shape = shape,
                tintColor = tintColor,
                borderColor = borderColor,
                borderWidth = borderWidth,
                highlight = highlight,
            )
            .padding(contentPadding),
        content = content,
    )
}
