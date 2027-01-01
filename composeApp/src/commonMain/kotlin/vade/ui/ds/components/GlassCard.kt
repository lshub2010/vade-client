package vade.ui.ds.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import top.yukonga.miuix.kmp.basic.Card
import vade.ui.app.LocalMiuixWorkspace
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign

/**
 * 可点的玻璃卡片。
 *
 * 视觉底座是 [GlassSurface]（模糊 + 折射 + 边缘高光，不支持时自动降级为纯色+描边）；
 * 交互上按压缩放 0.97 / 120ms ease-out —— 这是卡片唯一的点击反馈，不叠 ripple。
 *
 * @param modifier 外部尺寸/位置。
 * @param onClick 点击回调；为 `null` 时卡片**不可点**（也不会加按压反馈）。
 * @param enabled 为 false 时点击与按压缩放都关闭，内容仍完整显示。
 * @param shape 形状，默认 `lg`（16dp）。必须是 `RoundedCornerShape` / `Capsule` 才能拿到折射。
 * @param contentPadding 内容内边距，默认 16dp。
 * @param content 卡片内容（纵向排列）。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(VadeDesign.radii.lg),
    contentPadding: PaddingValues = PaddingValues(VadeDesign.spacing.space16),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalMiuixWorkspace.current) {
        Card(
            modifier = modifier, insideMargin = contentPadding, onClick = onClick.takeIf { enabled },
            showIndication = true, content = content,
        )
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val clickable = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
    } else {
        Modifier
    }

    GlassSurface(
        modifier = modifier
            .then(clickable)
            .pressScale(interaction, enabled = enabled && onClick != null),
        shape = shape,
        contentPadding = contentPadding,
    ) {
        Column(content = content)
    }
}
