package vade.ui.pages

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassCard
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon

/**
 * 尚未接入的页面（第 4A 棒）。
 *
 * 第 2 棒的三个非会话 tab 只画了「第 2 棒占位」卡片；这里把它收敛成**一个**组件：
 * 大标题 + 一句说明 + 一张「还没有内容」的玻璃卡。三个 tab 说三句各自的话，而不是同一句
 * 模板文案 —— 占位页最容易变成「看起来像加载失败了」的页面，区别就在这行字。
 *
 * 图标经 [VadeIcon] 画矢量（`tab.icon`），不写字符 / 汉字图标。
 *
 * 滚动由调用方注入（[scroll]）：外壳的顶栏收起形态跟随「当前在屏那一页」的滚动量，
 * 页面自己持有滚动会让那条读数断掉（与列表页同一口径）。
 *
 * @param title 一级标题（与 tab 同名）。
 * @param description 这个页面将来放什么。
 * @param icon tab 的矢量图标。
 * @param scroll 宿主持有的滚动状态。
 * @param contentPadding 内容留白（顶栏 / 底栏浮层让出来的部分）。
 */
@Composable
fun PlaceholderPage(
    title: String,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val colors = VadeDesign.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(scroll)
            .padding(contentPadding)
            .padding(horizontal = VadeDesign.spacing.space20),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        Text(
            text = title,
            color = colors.onBackground,
            style = VadeDesign.typography.display,
        )
        Text(
            text = description,
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space8))

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(VadeDesign.spacing.space24),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        VadeIcon(
                            vector = icon,
                            contentDescription = null,
                            size = 28.dp,
                            tint = colors.textSecondary,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space12))
                        Text(
                            text = "这个页面还没有内容",
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                        )
                        Spacer(Modifier.height(VadeDesign.spacing.space8))
                        Text(
                            text = "页面骨架已就位；真实内容会在后续棒次接入，这里不显示任何假条目。",
                            color = colors.textSecondary,
                            style = VadeDesign.typography.caption,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(VadeDesign.spacing.space24))
    }
}
