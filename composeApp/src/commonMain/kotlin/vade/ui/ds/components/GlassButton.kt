package vade.ui.ds.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import androidx.compose.foundation.shape.RoundedCornerShape
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.app.LocalMiuixWorkspace
import vade.ui.app.LocalWorkspaceMode
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign

/**
 * 胶囊形玻璃主按钮。
 *
 * 底座是 [GlassSurface]（`Capsule` 形状 → backdrop 的折射可用），按下缩放 0.97，
 * 松手回弹 120ms ease-out。
 *
 * @param onClick 点击回调。
 * @param modifier 外部尺寸/位置。
 * @param enabled 禁用时点击与缩放关闭，底色自动换成 `textDisabled`。
 * @param dangerous 危险操作：底色用 `danger`，文字用 `onDanger`。
 * @param content 按钮内容（横向排列，默认居中）。文字请用 [VadeDesign].typography
 *   的 `subtitle`/`body`，颜色不传时会继承 [LocalContentColor]。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dangerous: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val workspace = LocalWorkspaceMode.current != null
    val fill = when {
        workspace && !enabled -> colors.surfaceElevated
        !enabled -> colors.textDisabled.copy(alpha = 0.35f)
        dangerous -> colors.danger
        else -> colors.primary
    }
    val contentColor = when {
        !enabled -> colors.textDisabled
        dangerous -> colors.onDanger
        else -> colors.onPrimary
    }

    if (LocalMiuixWorkspace.current) {
        val palette = MiuixTheme.colorScheme
        Button(
            onClick = onClick, modifier = modifier, enabled = enabled, minHeight = 44.dp,
            insideMargin = vade.ui.app.WorkspaceButtonPadding, cornerRadius = 14.dp,
            colors = if (dangerous) ButtonDefaults.buttonColors(
                color = palette.errorContainer, contentColor = palette.onErrorContainer,
            ) else ButtonDefaults.buttonColors(),
            content = content,
        )
        return
    }

    GlassSurface(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .pressScale(interaction, enabled = enabled),
        shape = when (LocalAppearance.current?.skin) {
            Skin.Miuix, Skin.Material -> RoundedCornerShape(VadeDesign.radii.md)
            else -> Capsule()
        },
        tint = fill.copy(alpha = 0.92f),
        borderColor = fill.copy(alpha = 0.5f),
        contentPadding = PaddingValues(horizontal = VadeDesign.spacing.space20, vertical = VadeDesign.spacing.space12),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                modifier = if (workspace) Modifier.align(Alignment.Center) else Modifier,
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}
