package vade.ui.ds.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import androidx.compose.foundation.shape.RoundedCornerShape
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.basic.IconButton
import vade.ui.app.LocalMiuixWorkspace
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign

/**
 * 圆形玻璃图标按钮。
 *
 * 形状用 `Capsule` 而不是 `CircleShape`：在正方形尺寸下 `Capsule` 就是一个圆，
 * 同时它实现了 `RoundedRectangularShape`，backdrop 的折射才能拿到 SDF。
 *
 * @param onClick 点击回调。
 * @param modifier 外部尺寸/位置。
 * @param enabled 禁用态。
 * @param size 直径，默认 44dp（触摸目标 ≥ 44dp）。
 * @param tint 底色，默认 `surface @ 45%`。
 * @param contentColor 图标/内容色，默认 `onSurface`。
 * @param content 图标内容（通常是一个 20–24dp 的 Icon）。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 44.dp,
    tint: Color = VadeDesign.colors.surface.copy(alpha = VadeDesign.glass.tintAlpha),
    contentColor: Color = VadeDesign.colors.onSurface,
    content: @Composable () -> Unit,
) {
    if (LocalMiuixWorkspace.current) {
        IconButton(onClick = onClick, modifier = modifier.size(size), enabled = enabled, minWidth = size, minHeight = size) {
            CompositionLocalProvider(LocalContentColor provides if (enabled) contentColor else VadeDesign.colors.textDisabled, content = content)
        }
        return
    }
    val interaction = remember { MutableInteractionSource() }
    GlassSurface(
        modifier = modifier
            .size(size)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .pressScale(interaction, enabled = enabled),
        shape = when (LocalAppearance.current?.skin) {
            Skin.Miuix, Skin.Material -> RoundedCornerShape(VadeDesign.radii.md)
            else -> Capsule()
        },
        tint = tint,
        contentPadding = PaddingValues(0.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) contentColor else VadeDesign.colors.textDisabled) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                content()
            }
        }
    }
}
