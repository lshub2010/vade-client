package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon

/**
 * 聊天页的文字原语。
 *
 * 新页面不许 import `androidx.compose.material3`，也不许直接碰 `vade.ui.skin` 的皮肤组件；
 * 与第 3A 棒一样，正文走 foundation 的 [BasicText]，样式取 [VadeDesign] 的排版令牌。
 * 每档字号都必须显式带行高（令牌已带），不继承平台默认。
 */
@Composable
internal fun DsText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = VadeDesign.typography.body,
    color: Color = VadeDesign.colors.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.Text(text, modifier = modifier, style = style, color = color,
            maxLines = maxLines, overflow = overflow)
        return
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = color),
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** 微标签（「已停止 · 已生成 N 字」「排队中 #1」…）—— 语义色 10% 底 + 同色字。 */
@Composable
internal fun ChatPill(
    text: String,
    color: Color = VadeDesign.colors.textSecondary,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(color.copy(alpha = 0.10f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        DsText(text = text, style = VadeDesign.typography.micro.copy(fontSize = 11.sp), color = color)
    }
}

/**
 * 聊天页的图标动作：≥44dp 触摸区、无 ripple、按压 0.97 / 120ms ease-out（reduced-motion
 * 由 [pressScale] 自己处理）。图标只能取 [vade.ui.icon.VadeIcons]，不许字符字形。
 */
@Composable
internal fun ChatIconAction(
    vector: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = VadeDesign.colors.textSecondary,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val effectiveTint = if (enabled) tint else VadeDesign.colors.textDisabled
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        top.yukonga.miuix.kmp.basic.IconButton(
            onClick = onClick, enabled = enabled, modifier = modifier.size(size), minWidth = size, minHeight = size,
            cornerRadius = size / 2, backgroundColor = Color.Transparent,
        ) { VadeIcon(vector, contentDescription, size = iconSize, tint = effectiveTint) }
        return
    }
    Row(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .pressScale(interaction, enabled = enabled),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        VadeIcon(
            vector = vector,
            contentDescription = contentDescription,
            size = iconSize,
            tint = effectiveTint,
        )
    }
}

/** 对话行之间统一的垂直间距（32dp 太散、8dp 太挤；这里取 20dp 与旧页面一致）。 */
internal val ChatRowGap: Dp = 20.dp

/** 会话正文最大宽度：与旧页面一致，超宽屏不做「一行 3000 字」。 */
internal val ChatColumnMaxWidth: Dp = 760.dp
