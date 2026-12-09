package vade.ui.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassBackdropHost
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.theme.VadeTheme
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/**
 * 应用外壳的新组合根（第 2 棒）。
 *
 * 职责**只有**壳：主题、背景捕获源、导航状态、返回栈、断点选择。数据源接入是第 3/4 棒，
 * 本棒所有页面都是占位页 —— 能编译、能跑壳、四种断点都能看，就是完成标准。
 *
 * 结构（自上而下）：
 * ```
 * VadeTheme                       ← ds 主题（三端同一套令牌）
 *  └ GlassBackdropHost            ← 背景捕获源，玻璃层的唯一 backdrop
 *     └ BoxWithConstraints        ← 量宽度 → shellLayoutFor(maxWidth)
 *        └ Box(焦点 + Esc)         ← 根预览键：Esc → AppBackStack.dispatch()
 *           └ AppShell            ← 导航 + 顶栏 + 内容留白
 * ```
 *
 * 为什么背景是**兄弟**而不是祖先：ds 的 `GlassBackdropHost` 把背景录进 layer，
 * 玻璃层必须画在它之上、而不是它内部；这里的 `GlassBackdropHost` 同时负责把
 * `LocalVadeBackdrop` 下发下去，所以壳里任何 `GlassSurface` 都自动拿到同一个源。
 *
 * 与旧 `App()` 的注入点对齐：`initialDest` / `initialPanelOpen` 是壳的状态起点，
 * `darkTheme` / `dynamicColor` 透传给 `VadeTheme`。真实源（`SessionSource`）、配对桥、
 * 皮肤切换这些**故意不接**——它们会随 `shell/` 的退役一起搬，不在本棒。
 *
 * @param initialDest 启动时的 tab 下标（对应 [VadeAppTabs]）。
 * @param initialPanelOpen 启动时右面板是否展开（只有 ≥1200 dp 可见）。
 * @param darkTheme 是否暗色；默认跟随系统。
 * @param dynamicColor 是否启用 Monet 动态取色；默认关。
 * @param navState 外部注入的导航状态（测试 / 截图用）；`null` = 内部 remember 一份。
 */
@Composable
fun VadeApp(
    initialDest: Int = 0,
    initialPanelOpen: Boolean = false,
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    navState: AppNavState? = null,
) {
    VadeTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
        // 内部状态永远 remember 一次（哪怕外部注入了 navState）：条件调用 remember 会让
        // 组合规则随参数漂移，这里用「先建后选」避免。
        val internalState = remember {
            AppNavState(initialTab = initialDest, panelOpen = initialPanelOpen)
        }
        val state = navState ?: internalState
        val backStack = remember { AppBackStack() }
        val backdrop = rememberLayerBackdrop()

        GlassBackdropHost(
            backdrop = backdrop,
            modifier = Modifier.fillMaxSize(),
            background = { VadeBackground() },
        ) {
            // 根预览键：Esc = 返回（桌面 / Web 的系统返回形态）。焦点放在根节点上，
            // 预览阶段先于子节点收到按键，所以即使某个子节点后来拿了焦点，Esc 仍然
            // 先落到返回栈（旧壳 `handleShellKeys` 的同一条规则）。
            val rootFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val layout = shellLayoutFor(maxWidth)
                val panelOpen = state.rightPanelOpen && layout.hasRightPanel

                CompositionLocalProvider(LocalAppBackStack provides backStack) {
                    // 返回栈注册顺序不重要（层永远先于页面），但都必须在组合根这一层：
                    // 层 = 右面板；页面 = 详情。栈空之后 BackHost 才会把返回交还系统。
                    BackLayer(enabled = panelOpen, onBack = state::closePanel)
                    BackPage(enabled = state.detailOpen, onBack = { state.back(layout) })
                    BackHost(backStack)

                    Box(
                        Modifier
                            .fillMaxSize()
                            .onPreviewKeyEvent { event ->
                                event.type == KeyEventType.KeyDown &&
                                    event.key == Key.Escape &&
                                    backStack.dispatch()
                            }
                            .focusRequester(rootFocus)
                            .focusable(),
                    ) {
                        // 列表与详情各有一条滚动位置：顶栏的收起形态跟随「当前在屏的那一页」。
                        // 只在外层换 tab 时把列表回顶；进出详情**不**重置列表 —— 从详情退回
                        // 列表时，读者刚才滚到的位置还在（真正的页面栈语义）。
                        val listScroll = rememberScrollState()
                        val detailScroll = rememberScrollState()
                        LaunchedEffect(state.selectedTab) { listScroll.scrollTo(0) }
                        val topBarScroll =
                            if (state.detailOpen && !layout.twoPane) detailScroll else listScroll

                        AppShell(
                            layout = layout,
                            selectedTab = state.selectedTab,
                            onSelectTab = { state.selectTab(it, layout) },
                            topBar = {
                                TopBarHost(
                                    title = if (state.detailOpen) {
                                        DetailTitle
                                    } else {
                                        VadeAppTabs[state.selectedTab].title
                                    },
                                    subtitle = layout.contentLabel,
                                    scrollOffsetPx = topBarScroll.value.toFloat(),
                                    navigationIcon = if (state.detailOpen) {
                                        {
                                            GlassIconButton(
                                                onClick = { state.back(layout) },
                                                size = 44.dp,
                                            ) {
                                                VadeIcon(
                                                    vector = VadeIcons.Back,
                                                    contentDescription = "返回",
                                                    size = 20.dp,
                                                    tint = VadeDesign.colors.onSurface,
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    actions = {
                                        PanelToggle(
                                            layout = layout,
                                            open = panelOpen,
                                            onToggle = state::togglePanel,
                                        )
                                    },
                                )
                            },
                            content = { insets ->
                                AppContent(
                                    layout = layout,
                                    state = state,
                                    insets = insets,
                                    listScroll = listScroll,
                                    detailScroll = detailScroll,
                                )
                            },
                            rightPanelOpen = panelOpen,
                            rightPanel = { RightPanelPlaceholder(onClose = state::closePanel) },
                        )
                    }
                }
            }
        }
    }
}

/** 详情页顶栏标题（多字，不做单字占位）。 */
private const val DetailTitle: String = "会话详情"

/* ---------------------------------------------------------------------------- */
/* 背景：玻璃要「透」出东西，纯色画布上的玻璃与一块半透明色块没有区别。          */
/* ---------------------------------------------------------------------------- */

@Composable
private fun VadeBackground() {
    val colors = VadeDesign.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        colors.primary.copy(alpha = 0.30f),
                        colors.background,
                        colors.secondary.copy(alpha = 0.24f),
                        colors.background,
                    ),
                ),
            ),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val a = Offset(size.width * 0.18f, size.height * 0.12f)
            val b = Offset(size.width * 0.85f, size.height * 0.78f)
            val r = size.minDimension * 0.55f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(colors.secondary.copy(alpha = 0.32f), Color.Transparent),
                    center = a,
                    radius = r,
                ),
                radius = r,
                center = a,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(colors.primary.copy(alpha = 0.28f), Color.Transparent),
                    center = b,
                    radius = r * 0.9f,
                ),
                radius = r * 0.9f,
                center = b,
            )
        }
    }
}

/* ---------------------------------------------------------------------------- */
/* 内容：单栏 / 双栏的分派。壳只给几何，分栏在这里做（见 AppShell 的 KDoc）。     */
/* ---------------------------------------------------------------------------- */

@Composable
private fun AppContent(
    layout: ShellLayout,
    state: AppNavState,
    insets: PaddingValues,
    listScroll: ScrollState,
    detailScroll: ScrollState,
) {
    val colors = VadeDesign.colors
    // 减少动态效果在**外层**读一次：单栏淡入的时长只取决于系统设置，不取决于当前分栏。
    val reduced = rememberReducedMotion()
    when {
        // 两个列表只有会话 tab 才并排；其它 tab 是整页（双栏断点下也铺满内容列）。
        layout.twoPane && state.selectedTab == 0 -> Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(layout.listWidth).fillMaxHeight()) {
                ListPane(
                    layout = layout,
                    state = state,
                    insets = insets,
                    listScroll = listScroll,
                )
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.divider))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (state.detailOpen) {
                    DetailPane(state = state, insets = insets, scroll = detailScroll)
                } else {
                    EmptyDetailPane(insets = insets)
                }
            }
        }

        // 单栏：列表 ⇄ 详情是一段**纯淡入淡出**（200ms 强 ease-out；减少动态效果时 0ms）。
        // 不做滑动定位移：列表与详情的高度/滚动量不同，位移只会让两页在过渡中互相挤压
        // （emil：UI 过渡不要动画布局）。抽屉式的横向滑入属于真正的导航动画，留给后续棒。
        else -> {
            Crossfade(
                targetState = state.detailOpen,
                animationSpec = tween(
                    durationMillis = if (reduced) 0 else VadeMotion.StandardMs,
                    easing = VadeMotion.Enter,
                ),
                label = "VadePane",
            ) { open ->
                if (open) {
                    DetailPane(state = state, insets = insets, scroll = detailScroll)
                } else {
                    ListPane(layout = layout, state = state, insets = insets, listScroll = listScroll)
                }
            }
        }
    }
}

/**
 * 列表占位页。
 *
 * 会话 tab 的每一行都可点（`openDetail(id)` 会进返回栈），其它三个 tab 是静态占位卡。
 * `insets` 作为**内容留白**加在滚动内容上 —— 顶栏与底栏都是浮层，行能滚到它们下面。
 */
@Composable
private fun ListPane(
    layout: ShellLayout,
    state: AppNavState,
    insets: PaddingValues,
    listScroll: ScrollState,
) {
    val colors = VadeDesign.colors
    val tab = VadeAppTabs[state.selectedTab]
    val horizontal = if (layout.twoPane) VadeDesign.spacing.space12 else VadeDesign.spacing.space20
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(listScroll)
            .padding(insets)
            .padding(horizontal = horizontal),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        Text(
            text = tab.title,
            color = colors.onBackground,
            style = VadeDesign.typography.display,
        )
        Text(
            text = "第 2 棒 · 应用外壳占位页（未接数据源）",
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space8))

        repeat(10) { index ->
            val id = "demo-$index"
            val selected = tab.id == "sessions" && state.selectedItemId == id
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = if (tab.id == "sessions") {
                    { state.openDetail(id) }
                } else {
                    null
                },
                contentPadding = PaddingValues(
                    horizontal = VadeDesign.spacing.space16,
                    vertical = VadeDesign.spacing.space12,
                ),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (tab.id == "sessions") {
                                "占位会话 ${index + 1}"
                            } else {
                                "${tab.title}占位条目 ${index + 1}"
                            },
                            color = colors.onSurface,
                            style = VadeDesign.typography.subtitle,
                            maxLines = 1,
                        )
                        Text(
                            text = "这是外壳骨架的占位内容，真实数据在第 3、4 棒接入",
                            color = colors.textSecondary,
                            style = VadeDesign.typography.caption,
                            maxLines = 1,
                        )
                    }
                    if (selected) {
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

/**
 * 详情占位页：标题 + 几块「消息」+ 一个贴底的输入框占位。
 *
 * 详情有**自己的**滚动状态：顶栏的收起位置属于列表的滚动，换页不该被上一页的滚动带走。
 * `insets` 同样只作用在这条内容链上（不是容器），底栏在手机单栏下仍然可见、可点。
 */
@Composable
private fun DetailPane(
    state: AppNavState,
    insets: PaddingValues,
    scroll: ScrollState,
) {
    val colors = VadeDesign.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(insets)
            .padding(horizontal = VadeDesign.spacing.space20),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        Spacer(Modifier.height(VadeDesign.spacing.space8))
        Text(
            text = DetailTitle,
            color = colors.onBackground,
            style = VadeDesign.typography.title,
        )
        Text(
            text = "选中条目：${state.selectedItemId ?: "未选择"}",
            color = colors.textSecondary,
            style = VadeDesign.typography.caption,
        )
        Spacer(Modifier.height(VadeDesign.spacing.space8))

        repeat(6) { index ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "占位消息 ${index + 1}",
                    color = colors.onSurface,
                    style = VadeDesign.typography.subtitle,
                )
                Spacer(Modifier.height(VadeDesign.spacing.space4))
                Text(
                    text = "外壳已经把导航、返回栈与断点跑通；这一段消息是占位，不代表任何真实会话。",
                    color = colors.textSecondary,
                    style = VadeDesign.typography.body,
                )
            }
        }

        Spacer(Modifier.height(VadeDesign.spacing.space8))
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(VadeDesign.radii.xl),
            contentPadding = PaddingValues(
                horizontal = VadeDesign.spacing.space16,
                vertical = VadeDesign.spacing.space12,
            ),
        ) {
            Text(
                text = "输入框占位 · 第 3 棒接真实对话",
                color = colors.textSecondary,
                style = VadeDesign.typography.body,
            )
        }
        Spacer(Modifier.height(VadeDesign.spacing.space24))
    }
}

/** 双栏右栏的空态：没有任何「点了没反应」的按钮，只有一句话说明列表在左边。 */
@Composable
private fun EmptyDetailPane(insets: PaddingValues) {
    val colors = VadeDesign.colors
    Box(
        modifier = Modifier.fillMaxSize().padding(insets),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "选择一个会话",
                color = colors.onBackground,
                style = VadeDesign.typography.title,
            )
            Spacer(Modifier.height(VadeDesign.spacing.space8))
            Text(
                text = "列表在左侧；本页只是外壳占位",
                color = colors.textSecondary,
                style = VadeDesign.typography.caption,
            )
        }
    }
}

/* ---------------------------------------------------------------------------- */
/* 右面板                                                                      */
/* ---------------------------------------------------------------------------- */

/**
 * 右侧可折叠面板（只有 ≥1200 dp 出现）。它是返回栈的**一层**：Esc / 系统返回先关它，
 * 再退页面 —— 与「层先关」的语义一致。
 */
@Composable
private fun RightPanelPlaceholder(onClose: () -> Unit) {
    val colors = VadeDesign.colors
    GlassSurface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(VadeDesign.radii.xl),
        contentPadding = PaddingValues(VadeDesign.spacing.space16),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "右面板",
                        color = colors.onSurface,
                        style = VadeDesign.typography.subtitle,
                    )
                    Text(
                        text = "模块页面宿主占位 · 第 4 棒接入",
                        color = colors.textSecondary,
                        style = VadeDesign.typography.caption,
                    )
                }
                GlassIconButton(onClick = onClose, size = 44.dp) {
                    VadeIcon(
                        vector = VadeIcons.Close,
                        contentDescription = "关闭右面板",
                        size = 20.dp,
                        tint = colors.onSurface,
                    )
                }
            }
            Spacer(Modifier.height(VadeDesign.spacing.space12))
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "面板内容占位",
                    color = colors.onSurface,
                    style = VadeDesign.typography.subtitle,
                )
                Spacer(Modifier.height(VadeDesign.spacing.space4))
                Text(
                    text = "真实模块页面会在这里逐条列出；没有页面时不显示入口。",
                    color = colors.textSecondary,
                    style = VadeDesign.typography.body,
                )
            }
        }
    }
}

/** 顶栏右侧的面板开合按钮；非 [ShellTier.Large] 档不画。 */
@Composable
private fun PanelToggle(layout: ShellLayout, open: Boolean, onToggle: () -> Unit) {
    if (!layout.hasRightPanel) return
    GlassIconButton(onClick = onToggle, size = 44.dp) {
        // 收起 = 指向右侧的 chevron（把面板推回去）；展开 = `VadeIcons.Back`（同一条
        // chevron-left 矢量）。`VadeIcons` 没有单独的 `ChevronLeft` 名字 —— 那条矢量就是
        // `Back`，语义由 contentDescription 承担，不为了一个方向再开一个图标名。
        VadeIcon(
            vector = if (open) VadeIcons.ChevronRight else VadeIcons.Back,
            contentDescription = if (open) "收起右面板" else "展开右面板",
            size = 20.dp,
            tint = VadeDesign.colors.onSurface,
        )
    }
}
