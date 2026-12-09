package vade.ui.ds.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.tokens.VadeDesign

/**
 * 玻璃顶栏，支持大标题 / 小标题两种排版。
 *
 * - `largeTitle = true`：`display` 档大标题 + 可选的副标题，适合首页/空态；
 * - `largeTitle = false`：`title` 档标题 + 副标题，适合二级页。
 *
 * 顶栏自己处理顶部状态栏 inset（`WindowInsets.statusBars`），桌面 / Web 上为 0。
 *
 * @param title 标题。
 * @param modifier 外部尺寸/位置。
 * @param subtitle 副标题（可空）。
 * @param largeTitle 是否使用大标题排版。
 * @param navigationIcon 左侧导航槽（返回键等）。
 * @param actions 右侧动作区。
 * @param shape 形状，默认 `xl`（24dp）四角；贴边使用时传 `RoundedCornerShape(bottomStart…, bottomEnd…)`。
 *
 * 预览：跑 `DesignSystemGallery()`。
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    largeTitle: Boolean = false,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    shape: Shape = RoundedCornerShape(VadeDesign.radii.xl),
) {
    val colors = VadeDesign.colors
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        contentPadding = PaddingValues(
            horizontal = VadeDesign.spacing.space16,
            vertical = if (largeTitle) VadeDesign.spacing.space16 else VadeDesign.spacing.space12,
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12),
            ) {
                navigationIcon?.invoke()
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.onSurface,
                        style = if (largeTitle) VadeDesign.typography.display else VadeDesign.typography.title,
                        maxLines = if (largeTitle) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle != null) {
                        Spacer(Modifier.size(VadeDesign.spacing.space4))
                        Text(
                            text = subtitle,
                            color = colors.textSecondary,
                            style = VadeDesign.typography.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                    content = actions,
                )
            }
        }
    }
}
