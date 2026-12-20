package vade.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.runtime.CompositionLocalProvider
import vade.ui.ds.components.LocalVadeBackdrop
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.theme.LocalContentColor
import vade.ui.ds.components.GlassBottomBar
import vade.ui.ds.components.bottomRowHeight
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.components.VadeTab
import vade.ui.ds.motion.pressScale
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon

/** FR-8.20 / 76: the medium Miuix floating bar is not promoted to a rail. */
fun ShellLayout.navigationFor(skin: Skin, style: NavigationStyle): ShellLayout =
    if (tier == ShellTier.Medium && skin == Skin.Miuix && style == NavigationStyle.Floating)
        copy(nav = NavMode.BottomBar, railWidth = 0.dp)
    else this

/** 大标题 + 副标题形态下顶栏自身的高度（内容留白的第一项；状态栏另加）。 */
val TopBarBaseHeight: Dp = 94.dp

/** 顶栏浮卡与窗口顶之间的缝隙（与 `TopBarHost` 的落位一致）。 */
val TopBarGap: Dp = 8.dp

/** 底栏玻璃条自身高度（`GlassBottomBar` 56dp 行 + 上下 6dp 内边距）。 */
val BottomBarHeight: Dp = 68.dp

/** 底栏胶囊与窗口底之间的停靠留白。 */
val BottomBarDock: Dp = 12.dp

/**
 * 应用外壳骨架：导航（底部栏 / 侧栏）二选一 + 顶栏浮层 + 内容槽。
 *
 * 三条布局规则，都是从旧壳搬来的口径：
 *
 *  1. **内容留白，不是容器留白**。壳不给自己加 `padding`：导航条浮在内容之上，
 *     把「要让开多少」经 [content] 的 `PaddingValues` 交给内容，由内容的滚动容器作为
 *     `contentPadding` 消费。这样最后一行能真滚到栏后面（玻璃才有东西可糊），而
 *     详情页里的抽屉 / 对话框 / 面板（都是 `fillMaxSize` 的兄弟）不会被容器一起抬离屏底。
 *  2. **顶栏只盖内容列，不盖导航栏**。顶栏起点让出 [ShellLayout.railWidth]，右端让出
 *     展开的右面板宽度 —— 侧栏与右面板都是独立的全高列。
 *  3. **分栏不归壳管**。双栏（[ShellLayout.twoPane]）的左右切分由内容自己按
 *     [ShellLayout.listWidth] 做：壳只交出几何，不替调用方决定「列表里放什么」。
 *
 * 顶栏/底栏都是玻璃层，必须与 backdrop 的捕获源是**兄弟**（不是后代）—— 所以它们
 * 对齐在 `Box` 的顶层，而不是放进内容 `Row` 里。这条规则由 ds 的 `GlassBackdropHost`
 * 结构保证，调用方（`VadeApp`）负责把整棵壳放进 host。
 *
 * @param layout 当前断点几何（`shellLayoutFor(maxWidth)`）。
 * @param selectedTab 选中的一级 tab 下标。
 * @param onSelectTab 选中回调（**重复点当前 tab 也会回调**，语义由 `AppNavState` 决定）。
 * @param topBar 顶栏槽；通常传 `TopBarHost(...)`。
 * @param content 内容槽；收到的是**内容留白**（顶栏区 + 底栏区），不是容器内边距。
 * @param rightPanelOpen 右面板是否展开（只有 `layout.hasRightPanel` 时才有效）。
 * @param rightPanel 右面板槽；`null` = 本页不提供面板。
 * @param navRailVisible FR-8.74 · 侧栏是否显示（`⌘/Ctrl + \` 切换）。只对 `showsRail` 的档位
 *   有意义：底栏档位没有侧栏可切，调用方传什么都不会改变几何。
 */
@Composable
fun AppShell(
    layout: ShellLayout,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    topBar: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
    rightPanelOpen: Boolean = false,
    rightPanel: (@Composable () -> Unit)? = null,
    navRailVisible: Boolean = true,
    hideBottomBar: Boolean = false,
) {
    if (LocalMiuixWorkspace.current) {
        Column(Modifier.fillMaxSize()) {
            topBar()
            Box(Modifier.weight(1f).fillMaxWidth()) { content(PaddingValues(0.dp)) }
            if (!hideBottomBar && (!layout.twoPane || selectedTab != 0)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MiuixWorkspaceDestinations(selectedTab, onSelectTab, Modifier.widthIn(max = 420.dp))
                }
            }
        }
        return
    }
    val colors = VadeDesign.colors
    val workspace = LocalWorkspaceMode.current != null
    val appearance = LocalAppearance.current
    val style = appearance?.bar ?: NavigationStyle.FloatingBlur
    val showBar = layout.showsBottomBar && !hideBottomBar
    val gap = if (style == NavigationStyle.Fixed) 0.dp else BottomBarDock
    val needsBlur = (appearance?.skin ?: Skin.Glass) == Skin.Glass || (showBar && style == NavigationStyle.FloatingBlur)
    val chromeBackdrop = if (workspace && needsBlur && !LocalReduceTransparency.current) rememberLayerBackdrop() else null
    val panelWidth = if (layout.hasRightPanel && rightPanelOpen && rightPanel != null) {
        layout.panelWidth
    } else {
        0.dp
    }
    // 侧栏收起时它占的宽度必须真的归零：内容与顶栏都按这个值让位，否则「收起」只收走了
    // 图形，左边还留着一条 88dp 的空洞。
    val railVisible = layout.showsRail && navRailVisible
    val railWidth = if (railVisible) layout.railWidth else 0.dp

    // 系统 inset 直接读 WindowInsets：三端一致（desktop/wasm 为 0），不需要额外参数。
    // 注意这里读的是**未被消费**的窗口级 inset；玻璃栏自己再 `navigationBarsPadding()`
    // 是在它的子树里消费，不会影响这里。
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentInsets = PaddingValues(
        top = statusTop + TopBarGap + (if (workspace) 72.dp else TopBarBaseHeight),
        bottom = if (showBar) bottomRowHeight() + 12.dp + navBottom + gap else 0.dp,
    )

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().then(if (chromeBackdrop != null) Modifier.layerBackdrop(chromeBackdrop) else Modifier)) {
            if (railVisible) {
                VadeNavRail(
                    width = layout.railWidth,
                    selectedTab = selectedTab,
                    onSelectTab = onSelectTab,
                )
            }

            Box(Modifier.weight(1f).fillMaxHeight()) {
                content(contentInsets)
            }

            if (panelWidth > 0.dp && rightPanel != null) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.divider))
                Box(Modifier.width(panelWidth).fillMaxHeight()) {
                    rightPanel()
                }
            }
        }

        // 顶栏浮层：只盖内容列（让出侧栏与右面板），顶到窗口顶，下方留 TopBarGap。
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(
                    start = railWidth + VadeDesign.spacing.space12,
                    end = panelWidth + VadeDesign.spacing.space12,
                    top = TopBarGap,
                ),
        ) {
            CompositionLocalProvider(LocalVadeBackdrop provides (chromeBackdrop ?: LocalVadeBackdrop.current)) { topBar() }
        }

        if (showBar) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = gap,
                        end = gap,
                        bottom = gap,
                    ),
            ) {
                CompositionLocalProvider(LocalVadeBackdrop provides (chromeBackdrop ?: LocalVadeBackdrop.current)) {
                    GlassBottomBar(
                        tabs = appBarTabs(),
                        selectedIndex = selectedTab,
                        onSelect = onSelectTab,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * 底栏的 tab 列表：图标经 [VadeIcon] 画，颜色走 `LocalContentColor`（`GlassBottomBar`
 * 会按选中态下发 primary / textSecondary）。`contentDescription = null`，因为旁边的
 * 文字标签已经承担了可读名称，重复描述会让读屏读两遍。
 */
@Composable
internal fun appBarTabs(): List<VadeTab> = VadeAppTabs.map { tab ->
    val label = taskTabLabel(tab)
    val compact = LocalDensity.current.fontScale > 1.15f
    val notice = label.takeIf { compact && it != tab.title }
    VadeTab(
        title = if (compact) tab.title else label,
        icon = {
            Box {
                VadeIcon(tab.icon, notice, size = 20.dp, tint = LocalContentColor.current)
                if (notice != null) Box(
                    Modifier.align(Alignment.TopEnd).size(7.dp).background(VadeDesign.colors.danger, CircleShape),
                )
            }
        },
    )
}

/**
 * 侧栏：全高玻璃列，图标在上、标签在下。
 *
 * 形状是右侧圆角（`RoundedCornerShape(topEnd, bottomEnd)`）—— 左侧贴窗口边不留圆角，
 * 玻璃的直接来源是它右侧的内容；圆角让侧栏与内容区之间有一道真正的玻璃边，而不是
 * 一块通栏方块。
 *
 * 选中项用 `selectable`（`Role.Tab`）而不是纯 `clickable`：选中态必须对读屏可见，
 * 且 `AppShell` 的重复点语义与底栏同源。按压反馈走 `pressScale` 0.97 / 120ms。
 */
@Composable
private fun VadeNavRail(
    width: Dp,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
) {
    val colors = VadeDesign.colors
    val workspace = LocalWorkspaceMode.current != null
    val style = LocalAppearance.current?.bar ?: NavigationStyle.FloatingBlur
    val gap = if (style == NavigationStyle.Fixed) 0.dp else 6.dp
    GlassSurface(
        modifier = Modifier.width(width).fillMaxHeight().padding(vertical = gap),
        shape = if (style == NavigationStyle.Fixed) RectangleShape else RoundedCornerShape(VadeDesign.radii.lg),
        frosted = style == NavigationStyle.FloatingBlur,
        contentPadding = PaddingValues(
            horizontal = VadeDesign.spacing.space8,
            vertical = VadeDesign.spacing.space16,
        ),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            val railHeight = maxHeight
            Column(
                modifier = if (workspace) Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = railHeight) else Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(
                    VadeDesign.spacing.space8,
                    if (workspace) Alignment.Top else Alignment.CenterVertically,
                ),
            ) {
                if (workspace) {
                    WorkspaceMark(36.dp)
                    Spacer(Modifier.height(20.dp))
                }
                VadeAppTabs.forEachIndexed { index, tab ->
                    if (workspace && index == VadeAppTabs.lastIndex) Spacer(Modifier.weight(1f))
                    val selected = index == selectedTab
                    val interaction = remember { MutableInteractionSource() }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(VadeDesign.radii.md))
                            .selectable(
                                selected = selected,
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelectTab(index) },
                            )
                            .pressScale(interaction)
                            .background(
                                if (selected) colors.primary.copy(alpha = 0.14f) else Color.Transparent,
                            )
                            .padding(vertical = VadeDesign.spacing.space8),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val label = taskTabLabel(tab)
                        val compact = LocalDensity.current.fontScale > 1.15f
                        val notice = label.takeIf { compact && it != tab.title }
                        Box {
                            VadeIcon(
                                vector = tab.icon,
                                contentDescription = notice,
                                size = 22.dp,
                                tint = if (selected) colors.primary else colors.textSecondary,
                            )
                            if (notice != null) Box(
                                Modifier.align(Alignment.TopEnd).size(7.dp).background(colors.danger, CircleShape),
                            )
                        }
                        Spacer(Modifier.height(VadeDesign.spacing.space4))
                        Text(
                            text = if (compact) tab.title else label,
                            color = if (selected) colors.primary else colors.textSecondary,
                            style = VadeDesign.typography.micro,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** One navigation group in the session column when wide, bottom destinations otherwise. */
@Composable
internal fun MiuixWorkspaceDestinations(selectedTab: Int, onSelectTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    NavigationBar(modifier = modifier.fillMaxWidth()) {
        for (index in VadeAppTabs.indices) {
            val tab = VadeAppTabs[index]
            NavigationBarItem(
                selected = selectedTab == index, onClick = { onSelectTab(index) },
                icon = tab.icon, label = tab.title,
            )
        }
    }
}
