package vade.ui.ds.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import vade.ui.navigation.GuardInboundRoute
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign

/**
 * 居中玻璃对话框。
 *
 * 进场用 `scale 0.95 → 1` **加上**淡入，200ms ease-out；**绝不从 scale(0) 开始**
 * （emil 规则：从 0 缩放会像"凭空炸开"，0.95 才是"就近展开"）。减少动效时
 * 保持 scale 1，只留透明度。
 *
 * 与 [GlassSheet] 一样，这是页面级覆盖层，放在页面根 `Box` 最上层。
 *
 * @param visible 是否可见。
 * @param onDismissRequest 点遮罩/取消时请求关闭。
 * @param modifier 外部尺寸/位置。
 * @param title 标题（可空）。
 * @param confirmText 确认按钮文字；为 null 则不画确认按钮。
 * @param dismissText 取消按钮文字；为 null 则不画取消按钮。
 * @param onConfirm 确认回调；null 时确认按钮只负责关闭由调用方处理。
 * @param content 对话框正文。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    confirmText: String? = null,
    dismissText: String? = null,
    onConfirm: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GuardInboundRoute { visible }
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduced) 0 else VadeMotion.StandardMs,
            easing = VadeMotion.Enter,
        ),
        label = "dialogProgress",
    )
    if (!visible && progress <= 0.001f) return

    val scale = if (reduced) 1f else 0.95f + 0.05f * progress

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.4f * progress))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )

        GlassSurface(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = VadeDesign.spacing.space24)
                .widthIn(max = 420.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = progress
                },
            shape = RoundedCornerShape(VadeDesign.radii.xl),
            contentPadding = PaddingValues(VadeDesign.spacing.space20),
        ) {
            Column(Modifier.fillMaxWidth()) {
                if (title != null) {
                    Text(
                        text = title,
                        color = colors.onSurface,
                        style = VadeDesign.typography.title,
                    )
                    Spacer(Modifier.height(VadeDesign.spacing.space12))
                }
                content()
                if (confirmText != null || dismissText != null) {
                    Spacer(Modifier.height(VadeDesign.spacing.space20))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(
                            VadeDesign.spacing.space12,
                            Alignment.End,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (dismissText != null) {
                            Text(
                                text = dismissText,
                                color = colors.textSecondary,
                                style = VadeDesign.typography.subtitle,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onDismissRequest,
                                ),
                            )
                        }
                        if (confirmText != null) {
                            GlassButton(
                                onClick = {
                                    if (onConfirm != null) onConfirm() else onDismissRequest()
                                },
                            ) {
                                Text(
                                    text = confirmText,
                                    color = colors.onPrimary,
                                    style = VadeDesign.typography.subtitle,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
