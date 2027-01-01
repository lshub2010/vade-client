package vade.ui.ds.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.isRenderEffectSupported
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.LocalReduceTransparency
import vade.ui.ds.platform.backdropSupportOverride
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.shapes.RoundedRectangularShape
import vade.ui.ds.platform.isBackdropSupported
import vade.ui.ds.tokens.VadeDesign
import vade.ui.ds.tokens.over
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin

/**
 * 当前页面提供的背景捕获源。为 `null` 时 [GlassSurface] 自动降级为纯色玻璃。
 *
 * 正常情况下不需要手动读它：用 [GlassBackdropHost] 包住页面即可，它会把 backdrop
 * 下发给整棵子树。
 */
val LocalVadeBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Liquid Glass 容器：背景模糊 + 边缘折射 + 边缘高光。
 *
 * 这是设计系统里所有玻璃组件的唯一底座（按钮、卡片、底栏、顶栏、抽屉、对话框都走它）。
 * 组件不允许自己写第二套模糊管线，否则三端降级会漂移。
 *
 * 能力探测由 [isBackdropSupported] 负责：
 *  - **支持**：`com.kyant.backdrop` 的 `drawBackdrop` 画 `vibrancy + blur + lens`，
 *    外加 `Highlight` 边缘高光；
 *  - **不支持**（Android < 12、Wasm 未验证、页面没接背景）：降级成
 *    `半透明纯色 + 1dp 描边 + 顶部高光渐变`。层不会消失、不会崩，只是没有模糊/折射。
 *
 * 关于 [shape]：`backdrop` 的 `lens` 只接受 `RoundedCornerShape` / `Capsule`
 * （它要拿 SDF 做折射）。传其它形状时本组件会**自动关掉 lens**，只保留模糊，
 * 不会像直接调库那样抛 `UnsupportedOperationException`。
 *
 * @param modifier 外部尺寸/位置。背景绘制由本组件追加在它之后。
 * @param shape 形状，默认 [VadeDesign] 的 `lg` 圆角（16dp）。
 * @param tint 玻璃底色。默认 `surface @ 45%`；传 [Color.Unspecified] 可得到纯模糊。
 * @param blurRadius 背景模糊半径，默认 20dp。
 * @param lensHeight 折射带高度，默认 12dp。
 * @param lensAmount 折射位移上限，默认 24dp。
 * @param backdrop 背景源；默认读 [LocalVadeBackdrop]。
 * @param highlight 边缘高光；默认 [Highlight.Ambient]（比 `Default` 更柔）。
 * @param borderColor 降级/描边颜色；默认 `divider @ 55%`。
 * @param borderWidth 描边宽度，默认 1dp。
 * @param contentPadding 内容内边距。
 * @param content 内容。
 *
 * 预览：本模块没有 `uiToolingPreview` 依赖。要视觉验收请直接跑
 * `DesignSystemGallery()`（`ds/demo/DesignSystemGallery.kt`），它包含亮/暗切换。
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    tint: Color = VadeDesign.colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
    blurRadius: Dp = VadeDesign.glass.blurRadius,
    lensHeight: Dp = VadeDesign.glass.lensHeight,
    lensAmount: Dp = VadeDesign.glass.lensAmount,
    backdrop: Backdrop? = LocalVadeBackdrop.current,
    highlight: Highlight? = Highlight.Ambient,
    borderColor: Color = VadeDesign.colors.divider.copy(alpha = VadeDesign.glass.borderAlpha),
    borderWidth: Dp = 1.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    frosted: Boolean = (LocalAppearance.current?.skin ?: Skin.Glass) == Skin.Glass,
    content: @Composable BoxScope.() -> Unit,
) {
    // A frosted dock is independent of the page skin. Keep the same Box and content slot
    // through a skin switch so fields, focus, popups and chat collectors are not re-created.
    val workspace = LocalWorkspaceMode.current != null
    val solid = if (tint == Color.Unspecified) VadeDesign.colors.surface else tint.over(VadeDesign.colors.surface)
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.Surface(modifier = modifier, shape = shape, color = solid) {
            Box(Modifier.padding(contentPadding), content = content)
        }
        return
    }
    val material = if (!frosted) {
        val outlined = LocalAppearance.current?.skin != Skin.Material
        Modifier.clip(shape).background(solid)
            .then(if (outlined) Modifier.border(borderWidth, borderColor, shape) else Modifier)
    } else if (workspace) {
        // Desktop/Web use only Gaussian blur. No lens, vibrancy or highlight shaders here,
        // including after a theme change or when a sheet replaces its backdrop.
        val reduce = LocalReduceTransparency.current
        val supported = !reduce && backdrop != null && (backdropSupportOverride
            ?: runCatching { isRenderEffectSupported() }.getOrDefault(false))
        val color = if (tint == Color.Unspecified) VadeDesign.colors.surface else tint
        if (supported && backdrop != null) {
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = { blur(blurRadius.toPx()) },
                highlight = null,
                shadow = null,
                onDrawSurface = { drawRect(color) },
            ).border(borderWidth, borderColor, shape)
        } else {
            Modifier.clip(shape).background(solid).border(borderWidth, borderColor, shape)
        }
    } else nativeGlass(shape, tint, blurRadius, lensHeight, lensAmount, backdrop, highlight, borderColor, borderWidth)

    Box(modifier.then(material).padding(contentPadding), content = content)
}

@Composable
private fun nativeGlass(
    shape: Shape, tint: Color, blurRadius: Dp, lensHeight: Dp, lensAmount: Dp, backdrop: Backdrop?,
    highlight: Highlight?, borderColor: Color, borderWidth: Dp,
): Modifier {
    val glassEnabled = backdrop != null && isBackdropSupported()
    // lens() 只支持带 SDF 的形状；其它形状只画模糊，避免 draw 阶段抛异常。
    val lensSafe = shape is CornerBasedShape || shape is RoundedRectangularShape

    return if (glassEnabled && backdrop != null) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(blurRadius.toPx())
                if (lensSafe) {
                    lens(lensHeight.toPx(), lensAmount.toPx(), chromaticAberration = true)
                }
            },
            highlight = { highlight },
            shadow = null,
            onDrawSurface = {
                if (tint != Color.Unspecified) drawRect(tint)
            },
        )
    } else {
        Modifier.fallbackGlass(shape, tint, borderColor, borderWidth)
    }
}

/**
 * 无 backdrop 时的玻璃形状：半透明底色 + 顶部高光渐变 + 描边。
 *
 * 顶部高光只占上沿 35%，和 `skin/glass/GlassTokens.highlight` 的语义一致：整层均匀
 * 加白会变成「磨砂白板」，只在边缘留光才像玻璃。
 */
private fun Modifier.fallbackGlass(
    shape: Shape,
    tint: Color,
    borderColor: Color,
    borderWidth: Dp,
): Modifier = this
    .clip(shape)
    .then(if (tint != Color.Unspecified) Modifier.background(tint) else Modifier)
    .drawWithContent {
        drawRect(
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.16f),
                0.35f to Color.Transparent,
            ),
        )
        drawContent()
    }
    .border(borderWidth, borderColor, shape)

/**
 * 把页面背景录进 [backdrop]，并把 `Backdrop` 下发给子树。
 *
 * 玻璃要"透"出东西，必须有一个**完整的、在玻璃之下绘制的**背景节点被录进 layer。
 * 用法：
 * ```
 * val backdrop = rememberLayerBackdrop()
 * GlassBackdropHost(
 *     backdrop = backdrop,
 *     background = { GradientCanvas() },
 * ) {
 *     // 这里放所有 GlassSurface / GlassCard / GlassButton …
 * }
 * ```
 *
 * @param backdrop 由 `rememberLayerBackdrop()` 创建。
 * @param background 背景内容，铺满整个 Host；它会被录进 backdrop。
 * @param content 前景（玻璃组件）。
 */
@Composable
fun GlassBackdropHost(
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
