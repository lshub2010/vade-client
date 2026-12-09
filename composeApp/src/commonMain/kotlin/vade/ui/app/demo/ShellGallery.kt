package vade.ui.app.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.app.AppNavState
import vade.ui.app.AppShell
import vade.ui.app.ShellLayout
import vade.ui.app.ShellTier
import vade.ui.app.TopBarHost
import vade.ui.app.VadeAppTabs
import vade.ui.app.shellLayoutFor
import vade.ui.ds.components.GlassBackdropHost
import vade.ui.ds.components.GlassCard
import vade.ui.ds.theme.VadeTheme
import vade.ui.ds.tokens.VadeDesign

/**
 * 外壳展厅：把四档断点**同屏**摆出来，一页看到 `AppShell` 的四种形态。
 *
 * 做法是给每个格子一个**固定宽度**（360 / 760 / 1040 / 1280 dp），再用
 * `shellLayoutFor(宽度)` 反推布局 —— 与真实窗口走的是同一个纯函数，不是另写一套
 * 「展厅专用」的假布局。格子横向滚动；每格内部的导航、顶栏、滚动收起都是真的。
 *
 * 展厅阅读顺序（与断点表一致）：
 *  1. 360 dp —— 底部栏 + 单栏；
 *  2. 760 dp —— 侧栏 80 dp + 双栏（720 dp 起列表与详情并排）；
 *  3. 1040 dp —— 侧栏 72 dp + 列表 300 dp + 详情；
 *  4. 1280 dp —— 双栏 + 可折叠右面板（点顶栏最右侧的箭头）。
 *
 * 所有数据都是占位；点会话行看单栏 / 双栏的详情切换，重复点当前 tab 可观察三种
 * 「重复点」语义（双栏 no-op / 手机退回列表 / 侧栏单栏清选中）。
 *
 * 没有 `@Preview`：本模块没有 `uiToolingPreview` 依赖，接线方式就是
 * `VadeTheme { ShellGallery() }`（本函数自己已包 `VadeTheme`）。
 */
@Composable
fun ShellGallery(modifier: Modifier = Modifier) {
    VadeTheme(darkTheme = isSystemInDarkTheme(), dynamicColor = false) {
        val backdrop = rememberLayerBackdrop()
        GlassBackdropHost(
            backdrop = backdrop,
            modifier = modifier.fillMaxSize(),
            background = { GalleryBackground() },
        ) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(
                        text = "外壳展厅",
                        color = VadeDesign.colors.onBackground,
                        style = VadeDesign.typography.title,
                    )
                    Text(
                        text = "四种断点同屏 · 横向拖动查看（占位数据）",
                        color = VadeDesign.colors.textSecondary,
                        style = VadeDesign.typography.caption,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    FrameWidths.forEach { width ->
                        GalleryFrame(width = width)
                    }
                }
            }
        }
    }
}

/** 四档的**代表宽度**：每档取区间内一个能完整展示形态的宽度。 */
private val FrameWidths: List<Dp> = listOf(360.dp, 760.dp, 1040.dp, 1280.dp)

/**
 * 一个固定宽度的外壳格子。
 *
 * `AppShell` 收到的是 `shellLayoutFor(this width)` 的结果，不是外部窗口的断点 ——
 * 这样 360 dp 的格子在 4K 桌面窗口里也真的按「底部栏 + 单栏」渲染。
 */
@Composable
private fun GalleryFrame(width: Dp) {
    val layout = shellLayoutFor(width)
    val state = remember { AppNavState() }
    // 列表与详情各一条滚动位置：顶栏收起形态跟随当前在屏的那一页（与 VadeApp 同构）。
    val listScroll = rememberScrollState()
    val detailScroll = rememberScrollState()
    val colors = VadeDesign.colors

    Column(Modifier.width(width).fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(bottom = VadeDesign.spacing.space8)) {
            Text(
                text = "${layout.tier.label} · ${width.value.toInt()}dp",
                color = colors.textSecondary,
                style = VadeDesign.typography.caption,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = tierTag(layout.tier),
                color = colors.primary,
                style = VadeDesign.typography.micro,
            )
        }
        Box(Modifier.weight(1f)) {
            AppShell(
                layout = layout,
                selectedTab = state.selectedTab,
                onSelectTab = { state.selectTab(it, layout) },
                topBar = {
                    TopBarHost(
                        title = if (state.detailOpen) {
                            "会话详情"
                        } else {
                            VadeAppTabs[state.selectedTab].title
                        },
                        subtitle = layout.contentLabel,
                        scrollOffsetPx = (
                            if (state.detailOpen && !layout.twoPane) detailScroll else listScroll
                            ).value.toFloat(),
                    )
                },
                content = { insets ->
                    DemoContent(
                        layout = layout,
                        state = state,
                        insets = insets,
                        listScroll = listScroll,
                        detailScroll = detailScroll,
                    )
                },
            )
        }
    }
}

private fun tierTag(tier: ShellTier): String = when (tier) {
    ShellTier.Compact -> "底栏单栏"
    ShellTier.Medium -> "侧栏单栏/双栏"
    ShellTier.Expanded -> "侧栏双栏"
    ShellTier.Large -> "双栏 + 面板"
}

@Composable
private fun DemoContent(
    layout: ShellLayout,
    state: AppNavState,
    insets: PaddingValues,
    listScroll: androidx.compose.foundation.ScrollState,
    detailScroll: androidx.compose.foundation.ScrollState,
) {
    val colors = VadeDesign.colors
    when {
        layout.twoPane -> Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(layout.listWidth).fillMaxHeight()) {
                DemoList(state = state, insets = insets, scroll = listScroll)
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.divider))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (state.detailOpen) DemoDetail(state, detailScroll) else DemoEmptyDetail()
            }
        }

        state.detailOpen -> DemoDetail(state, detailScroll)

        else -> DemoList(state = state, insets = insets, scroll = listScroll)
    }
}

@Composable
private fun DemoList(
    state: AppNavState,
    insets: PaddingValues,
    scroll: androidx.compose.foundation.ScrollState,
) {
    val colors = VadeDesign.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(insets)
            .padding(horizontal = VadeDesign.spacing.space12),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        Text(
            text = VadeAppTabs[state.selectedTab].title,
            color = colors.onBackground,
            style = VadeDesign.typography.display,
        )
        Text(
            text = "占位行 · 点一行看详情切换",
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        repeat(8) { index ->
            val id = "gallery-$index"
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { state.openDetail(id) },
                contentPadding = PaddingValues(
                    horizontal = VadeDesign.spacing.space16,
                    vertical = VadeDesign.spacing.space12,
                ),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "占位会话 ${index + 1}",
                        color = colors.onSurface,
                        style = VadeDesign.typography.subtitle,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.selectedItemId == id) {
                        Text(
                            text = "当前选中",
                            color = colors.primary,
                            style = VadeDesign.typography.micro,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(VadeDesign.spacing.space24))
    }
}

@Composable
private fun DemoDetail(state: AppNavState, scroll: androidx.compose.foundation.ScrollState) {
    val colors = VadeDesign.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(VadeDesign.spacing.space16),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        Text(
            text = "会话详情",
            color = colors.onBackground,
            style = VadeDesign.typography.title,
        )
        Text(
            text = "选中条目：${state.selectedItemId ?: "未选择"}",
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        repeat(5) { index ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "占位消息 ${index + 1}",
                    color = colors.onSurface,
                    style = VadeDesign.typography.subtitle,
                )
            }
        }
    }
}

@Composable
private fun DemoEmptyDetail() {
    val colors = VadeDesign.colors
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "选择一个会话",
                color = colors.onBackground,
                style = VadeDesign.typography.title,
            )
            Spacer(Modifier.height(VadeDesign.spacing.space4))
            Text(
                text = "双栏断点下列表常驻左侧",
                color = colors.textSecondary,
                style = VadeDesign.typography.caption,
            )
        }
    }
}

@Composable
private fun GalleryBackground() {
    val colors = VadeDesign.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        colors.primary.copy(alpha = 0.26f),
                        colors.background,
                        colors.secondary.copy(alpha = 0.22f),
                        colors.background,
                    ),
                ),
            ),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width * 0.7f, size.height * 0.2f)
            val radius = size.minDimension * 0.6f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(colors.secondary.copy(alpha = 0.30f), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
    }
}
