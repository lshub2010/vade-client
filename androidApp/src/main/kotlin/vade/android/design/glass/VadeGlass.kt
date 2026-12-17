package vade.android.design.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.DpOffset
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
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
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.runtimeShaderEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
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
        CompositionLocalProvider(
            LocalVadeBackdrop provides backdrop,
            LocalBackdropWindow provides LocalView.current.rootView,
        ) {
            content()
        }
    }
}

/**
 * **非官方组件的玻璃底座。** 官方目录组件在 kyant/ 保留各自原有的绘制管线。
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
    tintAlpha: Float = VadeDesign.glass.tintAlpha,
    navigationBlur: Boolean = false,
): Modifier {
    val glass = VadeDesign.glass
    val skin = LocalAppearance.current?.skin ?: Skin.Glass
    if (skin != Skin.Glass && !navigationBlur) {
        val outline = skin == Skin.Miuix || borderWidth > VadeDesign.metrics.strokeHairline
        return clip(shape).background(tintColor)
            .then(if (outline) Modifier.border(borderWidth, borderColor, shape) else Modifier)
    }
    val tier = if (backdrop == null) VadeGlassTier.Flat else vadeGlassTier(LocalView.current.isHardwareAccelerated)

    if (tier == VadeGlassTier.Flat || backdrop == null) {
        return vadeGlassFallback(
            shape = shape,
            tint = tintColor.copy(alpha = maxOf(glass.fallbackTintAlpha, tintAlpha)),
            borderColor = borderColor,
            borderWidth = borderWidth,
            highlightColor = if (highlight) VadeDesign.colors.glassHighlight else Color.Transparent,
            highlightStop = glass.highlightStop,
        )
    }

    // S/S_V2 have RenderEffect, not AGSL. The same blur-only path serves non-glass
    // skins opting into the frosted dock: no implicit lens/highlight or shader effects.
    if (tier == VadeGlassTier.Blur || skin != Skin.Glass) {
        return clip(shape).drawPlainBackdrop(
            backdrop = backdrop, shape = { shape },
            effects = { blur(glass.blurRadius.toPx()) },
            onDrawSurface = { drawRect(tintColor.copy(alpha = tintAlpha)) },
        ).border(borderWidth, borderColor, shape)
    }

    // lens() 只支持带 SDF 的形状；其它形状只画模糊，避免 draw 阶段抛异常。
    val lensSafe = tier == VadeGlassTier.Refraction &&
        (shape is CornerBasedShape || shape is RoundedRectangularShape)

    val stroke = VadeDesign.metrics.strokeHairline
    val zero = VadeDesign.metrics.zero
    val outline = if (borderWidth > stroke) border(borderWidth, borderColor, shape) else this
    return outline.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(glass.blurRadius.toPx())
            if (lensSafe) {
                lens(glass.lensHeight.toPx(), glass.lensAmount.toPx(), chromaticAberration = true)
            }
        },
        highlight = { if (highlight) Highlight.Default.copy(width = stroke) else null },
        shadow = { Shadow(radius = glass.ambientShadow) },
        innerShadow = { InnerShadow(radius = glass.innerRim, offset = DpOffset(zero, stroke), alpha = .55f) },
        onDrawSurface = {
            drawRect(tintColor.copy(alpha = tintAlpha))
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

// Kyant AndroidLiquidGlass 2.0.2 ProgressiveBlurContent.kt, Apache-2.0. The
// upstream AlphaMask shader is unchanged; Vade provides its own theme and header slot.
private const val HeaderMask = """
    uniform shader content;

    uniform float2 size;
    layout(color) uniform half4 tint;
    uniform float tintIntensity;

    half4 main(float2 coord) {
        float blurAlpha = smoothstep(size.y, size.y * 0.5, coord.y);
        float tintAlpha = smoothstep(size.y, size.y * 0.5, coord.y);
        return mix(content.eval(coord) * blurAlpha, tint * tintAlpha, tintIntensity);
    }"""

/** Use with a sibling of the captured layer, never inside it (no recursive drawing). */
@Composable
fun Modifier.vadeHeaderGlass(backdrop: Backdrop): Modifier {
    val t = VadeDesign.tokens
    val tier = vadeGlassTier()
    val tint = t.colors.background
    if (tier == VadeGlassTier.Flat) return vadeHeaderFallback(tint, t.glass.fallbackTintAlpha)
    val layer = if (tier == VadeGlassTier.Blur) {
        // S and S_V2 have RenderEffect, but no AGSL. Mask the isolated layer instead.
        graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            drawRect(
                Brush.verticalGradient(.5f to Color.Black, 1f to Color.Transparent),
                blendMode = BlendMode.DstIn,
            )
        }
    } else this
    return layer.drawPlainBackdrop(
        backdrop = backdrop, shape = { RectangleShape },
        effects = {
            blur(t.metrics.topBlur.toPx())
            if (tier == VadeGlassTier.Refraction) {
                val width = size.width
                val height = size.height
                runtimeShaderEffect("AlphaMask", HeaderMask, "content") {
                    setFloatUniform("size", width, height)
                    setColorUniform("tint", tint)
                    setFloatUniform("tintIntensity", t.glass.headerTintAlpha)
                }
            }
        },
        onDrawSurface = {
            if (tier == VadeGlassTier.Blur) drawRect(Brush.verticalGradient(
                0f to tint.copy(alpha = t.glass.headerEdgeAlpha),
                .76f to tint.copy(alpha = t.glass.headerTintAlpha),
                1f to tint.copy(alpha = 0f),
            ))
        },
    )
}
