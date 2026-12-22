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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.data.RealSessionState
import vade.ui.chat.ChatState
import vade.ui.ds.components.GlassBackdropHost
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.theme.VadeTheme
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.modules.*
import vade.ui.navigation.LocalRouteQueuePending
import vade.ui.navigation.LocalRouteSafety
import vade.ui.navigation.RouteSafety
import vade.ui.pages.activity.ActivityPage
import vade.ui.pages.activity.ActivitySource
import vade.ui.pages.activity.FakeActivitySource
import vade.ui.pages.capabilities.CapabilitiesPage
import vade.ui.pages.capabilities.CapabilitiesSource
import vade.ui.pages.capabilities.FakeCapabilitiesSource
import vade.ui.pages.chat.emptyConversation
import vade.ui.pages.memory.FakeMemorySource
import vade.ui.pages.memory.MemorySource
import vade.ui.pages.profile.NotificationPrefs
import vade.ui.pages.profile.ProfilePage
import vade.ui.pages.profile.ProfileAccount
import vade.ui.pages.real.RealSessionsSource
import vade.ui.pages.profile.VadeThemeMode
import vade.ui.pages.real.RealChatTurnGateway
import vade.ui.pages.real.RealSources
import vade.ui.pages.sessions.FakeSessionsSource
import vade.ui.pages.sessions.SearchEntrySheet
import vade.ui.search.RemoteSearchReal
import vade.ui.pages.sessions.SessionDetailPage
import vade.ui.pages.sessions.SessionDetailState
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.LocalSessionControls
import vade.ui.pages.sessions.LocalPendingSession
import vade.ui.pages.sessions.SessionControls
import vade.ui.pages.sessions.SessionActionPopup
import vade.ui.pages.sessions.SessionMore
import vade.ui.pages.sessions.SessionsPage
import vade.ui.pages.sessions.SessionsSource
import vade.ui.pages.sessions.SessionsState
import vade.ui.pages.skills.FakeSkillsSource
import vade.ui.pages.skills.SkillsSource

/**
 * 应用外壳的组合根（第 2 棒建壳，第 4A 棒接线）。
 *
 * 职责：主题、背景捕获源、导航状态、返回栈、断点选择，**以及把页面接到数据缝上**。
 * 本棒接入的是 `ui/pages/` 下的新页面：
 * ```
 * 会话 tab  → SessionsPage          （列表；3A）
 * 详情区    → SessionDetailPage      （状态骨架；3A）
 *              └ ChatPage           （消息流 + 输入框；3B，3A 详情页在 Ready 时转交给它）
 * 其它 tab  → 活动、能力和个人设置
 * ```
 * Desktop/Web production startup enters through ConnectionGate; only explicit demos
 * and isolated component tests intentionally use fixture sources.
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
 * **顶栏归属**：本棒统一由壳的 `TopBarHost` 提供（标题 / 返回 / 搜索 / 新建 / 面板开关），
 * 页面用 `showHeader = false` 不再叠第二条标题栏。页面自己的玻璃顶栏仍保留给独立展厅
 * （`SessionsPageDemo` / 截图）——默认参数不变，只是组合根选择了另一档。
 *
 * 为什么背景是**兄弟**而不是祖先：ds 的 `GlassBackdropHost` 把背景录进 layer，
 * 玻璃层必须画在它之上、而不是它内部；这里的 `GlassBackdropHost` 同时负责把
 * `LocalVadeBackdrop` 下发下去，所以壳里任何 `GlassSurface` 都自动拿到同一个源。
 *
 * @param initialDest 启动时的 tab 下标（对应 [VadeAppTabs]）。
 * @param initialPanelOpen 启动时右面板是否展开（只有 ≥1200 dp 可见）。
 * @param initialThemeMode 启动时的主题模式（第 4B 棒起由本页持有，外观卡可改；默认跟随系统）。
 * @param dynamicColor 启动时是否启用 Monet 动态取色；默认关。
 * @param navState 外部注入的导航状态（测试 / 截图用）；`null` = 内部 remember 一份。
 * @param sessionsSource 会话列表的数据缝。`null` = 组合内 `remember` 一个
 *   [FakeSessionsSource]（假数据 + 「假数据」横幅）。**必须**由 remember 持有：每次重组
 *   新建一个实例会让 `SessionsPage` 的 `LaunchedEffect(source)` 反复首读。
 * @param realSources 真 core 的五个页面源（第 8 棒）。`null` = 保持第 7 棒的样子：五个 tab
 *   全部用假源（展厅 / 截图 / 单测走这条）。非 `null` 时**五个** tab 一起换真源 —— 只换
 *   一半会得到「会话是真的、技能是假的」，那比全假更难分辨。三端入口用
 *   [vade.ui.pages.real.rememberRealSources] 传它：那个函数只在组合期建一次，并在销毁时
 *   关连接。
 *
 * 注入的 [sessionsSource] 优先于 [realSources]（测试 / 展厅要能固定住一份源）；两者都没有
 * 才是夹具。
 */
@Composable
fun VadeApp(
    initialDest: Int = 0,
    initialPanelOpen: Boolean = false,
    initialThemeMode: VadeThemeMode = VadeThemeMode.FollowSystem,
    dynamicColor: Boolean = false,
    navState: AppNavState? = null,
    sessionsSource: SessionsSource? = null,
    realSources: RealSources? = null,
    navigation: NavigationRequest? = null,
) {
    val miuix = LocalMiuixWorkspace.current
    val previewAppearance = LocalMiuixAppearance.current
    // CLI overrides are per launch, not persistent writes. Keep the tree and its stores mounted.
    val appearance = LocalAppearance.current ?: remember { AppearanceState(SkinPreferenceBackend) }
    var launchTheme by remember { mutableStateOf(initialThemeMode.takeUnless { it == VadeThemeMode.FollowSystem }) }
    val themeMode = previewAppearance?.mode ?: launchTheme ?: appearance.theme
    val changeTheme: (VadeThemeMode) -> Unit = {
        if (previewAppearance != null) previewAppearance.choose(it)
        else {
            launchTheme = null
            appearance.chooseTheme(it)
        }
    }
    var dynamicColorOn by remember { mutableStateOf(dynamicColor) }
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        VadeThemeMode.FollowSystem -> systemDark
        VadeThemeMode.Light -> false
        VadeThemeMode.Dark -> true
    }

    VadeTheme(darkTheme = darkTheme, dynamicColor = dynamicColorOn, appearance = appearance) {
        // 内部状态永远 remember 一次（哪怕外部注入了 navState）：条件调用 remember 会让
        // 组合规则随参数漂移，这里用「先建后选」避免。
        val internalState = remember {
            AppNavState(
                initialTab = if (miuix && !miuixDestinationAllowed(initialDest)) 0 else initialDest,
                panelOpen = initialPanelOpen && !miuix,
            )
        }
        val state = navState ?: internalState
        val backStack = remember { AppBackStack() }
        val routeSafety = remember(realSources) { RouteSafety() }
        val pendingRouteQueue = LocalRouteQueuePending.current
        val backdrop = rememberLayerBackdrop()

        // --- 数据缝（第 4A 棒；第 8 棒加真源）------------------------------------------
        // 这一行被 `EntrySourceRememberPinTest` 逐字钉住：源必须 remember 一次，否则每次
        // 重组都会新建一个、把 `SessionsPage` 的 LaunchedEffect 反复触发。
        val fixtureSource = sessionsSource ?: remember { FakeSessionsSource() }
        // 真源优先于夹具，但显式注入的 sessionsSource 优先于真源（测试 / 展厅要固定住一份源）。
        val source: SessionsSource = sessionsSource ?: realSources?.sessions ?: fixtureSource
        val sessionsState by source.sessions.collectAsState()
        val scope = rememberCoroutineScope()
        // The scoped rail waits for the authenticated directory before composing any
        // list. Do not rely on a list's first read to start the paired transport.
        if (miuix && realSources != null) LaunchedEffect(realSources.session) {
            realSources.session.connect()
        }

        // 第 12 棒 · 会话连接可用性：真源订阅 `RealSessionState`，夹具路径恒为 true。
        //
        // 为什么只认 `Connected`：`Connecting` 时发出去会挂在队列里、`Failed` 时直接
        // UNAVAILABLE —— 两种都是「现在按发送不会有结果」，那就别让用户按。
        // 假源没有连接概念，恒 true，行为逐字节不变。
        val connected: Boolean = if (realSources == null) {
            true
        } else {
            val link = realSources.session
            val state by link.connectionState.collectAsState()
            state is RealSessionState.Connected
        }

        // --- 另外三个 tab 的数据缝（第 4B 棒；第 8 棒可换真源）-------------------------
        // 全部 remember 在组合根：切 tab 会换掉页面的组合，但数据源不跟着重建 ——
        // 否则每次点回来都会重读一遍、把刚启停的技能 / 刚删掉的记忆洗回夹具。
        // 第 8 棒：`realSources` 非空时换成真实现，页面一行不用改；为 `null`（默认 / 展厅 /
        // 单测）时逐字节保持第 7 棒的假源。key 用 `realSources`：它一变就整体换一套源，
        // 不变则实例身份恒定（页面的 `remember(source)` / `LaunchedEffect(source)` 才不会重复首读）。
        val client = realSources?.session?.client?.takeIf { connected }
        val realList = (source as? RealSessionsSource)?.takeIf { source === realSources?.sessions }
        val catalog by (realList?.catalog ?: source.sessions).collectAsState()
        val owner = client?.catalogOwner?.collectAsState()?.value
        val workspaceDemo = realSources == null && source.isFake
        val directory = if (miuix) rememberWorkspaceDirectory(client, owner, source.takeIf { workspaceDemo }) else null
        val directoryState = directory?.state?.collectAsState()?.value
        val directoryReady = directoryState as? DirectoryView.Ready
        val activeWorkspace = directoryReady?.index?.activeId
        val explicitlyShared = directory?.showShared?.collectAsState()?.value == true
        val memberPage = directory?.members?.collectAsState()?.value
        val sharedCatalog = !miuix || directoryState == DirectoryView.Unsupported ||
            directoryReady != null && (explicitlyShared || activeWorkspace == null)
        val scopedWorkspace = activeWorkspace.takeUnless { sharedCatalog }
        val scopedMembers = memberPage?.takeIf { it.scope == scopedWorkspace }?.rows.orEmpty()
        val scopedCatalog = if (scopedMembers.isEmpty()) SessionsState.Empty else SessionsState.Loaded(listOf(
            vade.ui.pages.sessions.SessionGroup("workspace", "工作区会话", sessions = scopedMembers.map { SessionItem(it.id, it.title) }),
        ))
        LaunchedEffect(directory, scopedWorkspace) {
            if (directory != null && scopedWorkspace != null) directory.loadMembers(scopedWorkspace)
        }
        var previousScope by remember { mutableStateOf<Pair<String?, Boolean>?>(null) }
        LaunchedEffect(miuix, directory, activeWorkspace, sharedCatalog) {
            if (miuix) {
                val now = activeWorkspace to sharedCatalog
                val before = previousScope
                if (before != null && before != now) state.clearSelection()
                previousScope = now
            }
        }
        val denied = owner?.readOnly?.collectAsState()
        val controls = remember(realList, owner, state, state.selectedItemId, state.selectedTab, state.detailOpen) {
            val focus = state.selectedItemId
            val tab = state.selectedTab
            val detail = state.detailOpen
            realList?.let { list ->
                SessionControls(list, owner, denied) {
                    state.selectedItemId == focus && state.selectedTab == tab && state.detailOpen == detail &&
                        owner != null && list.loadedOwner === owner && client?.ownsCatalog(owner) == true
                }
            }
        }
        LaunchedEffect(realList, owner) {
            if (realList != null) {
                realList.connectionChanged(owner)
                if (owner != null && realList.loadedOwner == null) realList.refreshLive(ifMissing = true)
            }
        }
        val terminal = client?.closedSessions
        LaunchedEffect(source, terminal) {
            if (source is RealSessionsSource) terminal?.collect { ids -> source.observeClosed(ids) }
        }
        val activitySource = remember(realSources) { realSources?.activity ?: FakeActivitySource() }
        val runReading = remember(realSources, state) { vade.ui.chat.RunReading(state) }
        val capabilitiesSource = remember(realSources) { realSources?.capabilities ?: FakeCapabilitiesSource() }
        val management = LocalWorkspaceAdmin.current
        val access = management?.state?.collectAsState()?.value
        // Only the management pages change owners. The chat socket, stream and draft live on.
        val skillsSource = remember(realSources, management, access) {
            if (management != null && realSources != null) vade.ui.pages.real.RealSkillsSource(access?.api)
            else realSources?.skills ?: FakeSkillsSource()
        }
        val memorySource = remember(realSources, management, access) {
            if (management != null && realSources != null) vade.ui.pages.real.RealMemorySource(access?.api)
            else realSources?.memory ?: FakeMemorySource()
        }

        // 被选中的会话行：导航状态只记 id，行本身在列表状态里查。查不到（刷新把它读走了 /
        // 还没加载）按「没选中」画，不编一行出来。
        val selectedSession = state.selectedItemId?.let { id ->
            ((if (sharedCatalog) catalog else scopedCatalog) as? SessionsState.Loaded)
                ?.groups
                ?.firstNotNullOfOrNull { group -> group.sessions.firstOrNull { it.id == id } }
                ?.let { row ->
                    if (workspaceDemo && !sharedCatalog) (catalog as? SessionsState.Loaded)?.groups.orEmpty()
                        .firstNotNullOfOrNull { group -> group.sessions.firstOrNull { it.id == id } } ?: row
                    else row
                }
        }
        // 每个被选中的会话一只 ChatState：id 变才重建，离开（id → null）就 dispose
        // （dispose 会把草稿落盘，见 ChatState.dispose）。草稿在「退回列表再点回来」时由
        // DraftStore 按会话 id 找回，所以这个状态不必跨页存活。
        // 第 9 棒：真源时把聊天通道换成真 gateway（同一条连接，见 RealChatTurnGateway）。
        val mode = LocalWorkspaceMode.current
        val desktopDock = remember(mode, miuix) {
            if (mode == WorkspaceMode.Desktop && !miuix) DesktopDockState(SkinPreferenceBackend) else null
        }
        val closeDesktopConsole = LocalCloseDesktopConsole.current
        var tool by remember(state.selectedItemId, state.detailOpen, state.selectedTab, scopedWorkspace) {
            mutableStateOf<ChatTool?>(null)
        }
        var autoInspector by remember { mutableStateOf(true) }
        LaunchedEffect(desktopDock, DockPane.Terminal in desktopDock?.layout?.visible.orEmpty()) {
            if (desktopDock != null && DockPane.Terminal !in desktopDock.layout.visible) closeDesktopConsole?.invoke()
        }
        if (desktopDock != null) LaunchedEffect(source) { source.refresh() }
        LaunchedEffect(desktopDock, initialPanelOpen) {
            if (initialPanelOpen) desktopDock?.reveal(DockPane.Context)
        }
        LaunchedEffect(desktopDock, state.selectedTab) {
            if (desktopDock != null) when (state.selectedTab) {
                1 -> desktopDock.reveal(DockPane.Activity)
                2 -> desktopDock.reveal(DockPane.Capabilities)
                3 -> desktopDock.reveal(DockPane.Settings)
            }
        }
        LaunchedEffect(desktopDock, state.selectedItemId, state.detailOpen, state.linkedSession) {
            // A linked session focuses its configured pane synchronously at navigation apply.
            // A later composition must not re-add a pane the user removed in the meantime.
            if (!state.linkedSession && state.detailOpen && state.selectedItemId != null)
                desktopDock?.reveal(DockPane.Chat)
        }
        val picker = LocalWorkspacePicker.current
        val browserUploads = LocalBrowserUploads.current
        val attachments = remember(realSources, mode, picker, browserUploads, miuix) {
            if (realSources != null && mode != null) WorkspaceAttachments(picker, mode, realSources, browserUploads)
            else null
        }
        val workspaceOrigin = miuix && sharedCatalog && directoryReady != null && realSources != null
        val detailChat = rememberSessionChat(selectedSession, realSources, attachments, miuix,
            scopedWorkspace, workspaceOrigin)
        if ((miuix || desktopDock != null) && detailChat != null && state.detailOpen) {
            vade.ui.pages.chat.ChatRuntime(detailChat)
        }

        // 搜索与详情复用当前会话连接；显式注入的源（例如测试夹具）不触发远端查询。
        var searchOpen by remember(source) { mutableStateOf(false) }
        val searchClient = if (sharedCatalog && sessionsSource == null && connected) realSources?.session?.client else null
        val searchRemote = remember(searchClient) { searchClient?.let { RemoteSearchReal(it) } }

        // FR-8.74 · 侧栏开合（`⌘/Ctrl + \`）与「顶栏徽标 → 技能子页」的请求号。
        val workspace = LocalWorkspaceMode.current != null
        var listHidden by remember { mutableStateOf(false) }
        LaunchedEffect(searchOpen, realList, owner) {
            if (searchOpen && sharedCatalog && realList != null && owner != null) realList.loadArchive()
        }
        LaunchedEffect(searchOpen, source) {
            if (desktopDock == null && searchOpen && state.selectedTab != 0 &&
                sessionsState is SessionsState.Loading) source.refresh()
        }
        var navRailVisible by remember { mutableStateOf(true) }
        val panelPrefs = remember(workspace) { if (workspace) WorkspacePanelPrefs(SkinPreferenceBackend) else null }
        var openSkillsRequest by remember { mutableIntStateOf(0) }
        // FR-8.70 · 通知四开关的读写器：一只 App 一只（切 tab 不重建，设置不会互相覆盖）。
        val notificationPrefs = rememberNotificationPrefs()
        val notices = remember(realSources, mode, miuix) {
            if (realSources != null && mode != null) WorkspaceNotices() else null
        }

        // 新建：先落到数据缝，再把「最新的一条本地草稿」打开。**不伪造**：源在未配对时
        // 什么都不做，这里也就找不到草稿，界面停在原样（与 SessionsPage 的同一口径）。
        var creating by remember(source) { mutableStateOf(false) }
        var focusDraftId by remember(source) { mutableStateOf<String?>(null) }
        val consumeDraftFocus = remember(source) {
            { id: String ->
                val requested = focusDraftId == id
                if (requested) focusDraftId = null
                requested
            }
        }
        // The preview checks the current catalog socket/proof; Core remains authoritative.
        fun canCreateSession() = (sharedCatalog || workspaceDemo && scopedWorkspace != null) && !creating && connected && sessionsState !is SessionsState.Unpaired &&
            if (miuix && realSources != null) {
                owner != null && client?.ownsCatalog(owner) == true && realList?.loadedOwner === owner && denied?.value == false
            } else controls?.readOnly != true
        val newSession: () -> Unit = {
            if (canCreateSession()) {
                creating = true
                val initialTab = state.selectedTab
                val initialId = state.selectedItemId
                scope.launch {
                    try {
                        val createdId = if (workspaceOrigin && realList != null)
                            realList.createAndResolve(workspaceOrigin = true) else createSessionForNavigation(source)
                        if (createdId != null && initialTab == state.selectedTab && initialId == state.selectedItemId) {
                            if (workspaceDemo && scopedWorkspace != null) directory?.noteDemoSession(scopedWorkspace, createdId)
                            if (workspace) focusDraftId = createdId
                            state.openSession(createdId)
                        }
                    } finally {
                        creating = false
                    }
                }
            }
        }

        GlassBackdropHost(
            backdrop = backdrop,
            modifier = Modifier.fillMaxSize(),
            background = {
                when {
                    miuix -> Box(Modifier.fillMaxSize().background(VadeDesign.colors.background))
                    workspace -> WorkspaceBackdrop()
                    else -> VadeBackground()
                }
            },
        ) {
            // 根预览键：Esc = 返回（桌面 / Web 的系统返回形态）。焦点放在根节点上，
            // 预览阶段先于子节点收到按键，所以即使某个子节点后来拿了焦点，Esc 仍然
            // 先落到返回栈（旧壳 `handleShellKeys` 的同一条规则）。
            val rootFocus = remember { FocusRequester() }
            val miuixKeyboard = if (miuix) remember { mutableStateOf(true) } else null

            BoxWithConstraints(Modifier.fillMaxSize()) {
                // A passive wide-screen inspector never blocks links or takes a Back layer.
                val passive = miuix && autoInspector && tool == null && state.detailOpen && state.selectedTab == 0 &&
                    maxWidth >= 1240.dp && maxHeight >= 660.dp
                val displayedTool = tool ?: ChatTool.Files.takeIf { passive }
                val chooseTool: (ChatTool?) -> Unit = { autoInspector = false; tool = it }
                val toggleTools: () -> Unit = { chooseTool(if (displayedTool == null) ChatTool.Overview else null) }
                val dockColumns = desktopDockSupportsColumns(maxWidth, maxHeight)
                fun isDockPaneVisible(dock: DesktopDockState, pane: DockPane) =
                    pane in dock.layout.visible && (dock.maximized == null || dock.maximized == pane) &&
                        (dockColumns || dock.selected == pane)
                val normalLayout = when {
                    miuix -> workspaceLayoutFor(maxWidth, maxHeight, desktop = false).let {
                        it.copy(twoPane = it.showsRail, hasRightPanel = false, panelWidth = 0.dp)
                    }
                    workspace -> workspaceLayoutFor(
                        maxWidth, maxHeight, mode == WorkspaceMode.Desktop, panelPrefs?.width ?: PanelWidth.Normal,
                    ).navigationFor(appearance.skin, appearance.bar)
                    else -> shellLayoutFor(maxWidth)
                }
                val canHideList = workspace && normalLayout.twoPane && (miuix || state.detailOpen && state.selectedTab == 0)
                val layout = if (listHidden && canHideList) normalLayout.copy(twoPane = false, listWidth = 0.dp)
                    else normalLayout
                val expandedCommands = workspace && !miuix && maxWidth >= 860.dp
                val panelOpen = desktopDock == null && state.rightPanelOpen && layout.hasRightPanel
                var moduleSession by remember(realSources, navigation) { mutableStateOf<NavigationRequest?>(null) }
                val modules = rememberModuleHost(
                    if (workspace && sessionsSource == null) realSources?.session else null,
                    connected, state, if (desktopDock != null) layout.copy(hasRightPanel = true) else layout,
                    sessionsState, selectedSession?.id,
                    dockCatalogVisible = desktopDock?.let { dock ->
                        isDockPaneVisible(dock, DockPane.Capabilities) || isDockPaneVisible(dock, DockPane.Context)
                    } == true,
                    dockMode = desktopDock != null,
                    onOpenDockModule = if (desktopDock == null) null else { { desktopDock.reveal(DockPane.Context) } },
                    onModuleSession = { id -> moduleSession = NavigationRequest.session(id) },
                    onModuleSettings = { tab -> moduleSession = NavigationRequest.settings(tab) },
                ) { rootFocus.requestFocus() }
                val contextDocked = DockPane.Context in desktopDock?.layout?.visible.orEmpty()
                LaunchedEffect(desktopDock, contextDocked, modules?.nav) {
                    if (desktopDock != null && !contextDocked) modules?.nav?.clear()
                }
                // Clearing a focused subtree leaves the window with no shortcut receiver.
                // Return focus before disposal, not when the next user starts typing.
                val dismissPanel: () -> Unit = {
                    if (workspace) rootFocus.requestFocus()
                    modules?.nav?.clear()
                    state.closePanel()
                }
                val togglePanel: () -> Unit = {
                    if (panelOpen) dismissPanel() else state.togglePanel()
                }
                val toggleList: () -> Unit = {
                    rootFocus.requestFocus()
                    listHidden = !listHidden
                }
                val closeDetail: () -> Unit = {
                    if (workspace) rootFocus.requestFocus()
                    state.back(layout)
                }
                // A side tool can coexist with the composer. A full-width tool replaces it.
                var composerMounted by remember { mutableStateOf(false) }
                val intake = rememberWorkspaceIntake(
                    detailChat, attachments,
                    active = connected && (tool == null || composerMounted) && (if (desktopDock != null) {
                        state.detailOpen && isDockPaneVisible(desktopDock, DockPane.Chat)
                    } else state.selectedTab == 0 && (state.detailOpen || layout.twoPane)) &&
                        !searchOpen && backStack.layerDepth <= (if (panelOpen || tool != null) 1 else 0) &&
                        detailChat?.phase == vade.ui.chat.ChatPhase.Ready &&
                        detailChat.currentInput == null && detailChat.preview == null,
                    // The desktop picker hooks the whole native window; don't let it listen
                    // when an unrelated dock pane occupies part of the hit surface.
                    listenToWindowDrop = if (miuix) listHidden && canHideList && displayedTool == null else
                        desktopDock == null || desktopDock.maximized == DockPane.Chat ||
                        desktopDock.layout.visible == listOf(DockPane.Chat) ||
                        (!dockColumns && desktopDock.selected == DockPane.Chat),
                )

                val editableDock = listOf(DockPane.Skills, DockPane.Memory, DockPane.Settings, DockPane.Terminal)
                WorkspaceNavigation(moduleSession ?: navigation, realSources, modules, state, layout, desktopDock,
                    allowSession = { id -> sharedCatalog || scopedMembers.any { it.id == id } },
                    blocked = {
                        tool != null || creating || searchOpen || routeSafety.blocked || controls?.blocksInboundRoute == true ||
                            state.selectedItemId?.let(pendingRouteQueue) == true ||
                            detailChat?.blocksIncomingRoute == true || intake?.preparing != null ||
                            intake?.hovering == true || state.selectedTab == 3 ||
                            desktopDock?.let { dock -> editableDock.any { isDockPaneVisible(dock, it) } } == true ||
                            backStack.layerDepth > (if (panelOpen) 1 else 0) +
                                (if (modules?.active == true && !modules.wide) 1 else 0)
                    },
                    pending = pendingRouteQueue,
                    focus = { rootFocus.requestFocus() })
                val account = remember(realSources, connected, source, management, access, miuix) {
                    val config = realSources?.session?.config
                    when {
                        config != null -> ProfileAccount(
                            subtitle = if (connected) "已连接，可读取当前 Core 的会话。" else "连接暂不可用，请检查服务状态。",
                            connected = connected,
                            coreLabel = "${if (config.tls) "https" else "http"}://${config.host}:${config.port}",
                            admin = when {
                                miuix && management == null -> vade.ui.pages.profile.AdminBinding.Unbound
                                management == null -> activeAdminBinding()
                                access == null -> vade.ui.pages.profile.AdminBinding.Unbound
                                else -> vade.ui.pages.profile.AdminBinding.Bound(access.address, access.deviceId)
                            },
                        )
                        source.isFake -> ProfileAccount(name = "演示工作区", subtitle = "仅使用本地示例，不会写入 Core。")
                        else -> ProfileAccount()
                    }
                }
                if (notices != null && realSources != null) {
                    ObserveWorkspaceNotices(realSources.session, notificationPrefs, notices) { alert ->
                        // Never discard a staged file or answer an approval from a notification.
                        if (detailChat?.staged?.isNotEmpty() == true) return@ObserveWorkspaceNotices
                        when {
                            alert.task != null && notices.request(alert.task) -> state.selectTab(1, layout)
                            alert.kind == vade.ui.pages.profile.NotificationKind.SkillProposal -> {
                                state.selectTab(3, layout)
                                openSkillsRequest += 1
                            }
                            alert.session != null && (sharedCatalog || scopedMembers.any { it.id == alert.session }) &&
                                (source.sessions.value as? SessionsState.Loaded)?.groups?.any {
                                group -> group.sessions.any { it.id == alert.session && !it.archived }
                            } == true -> state.openSession(alert.session)
                        }
                    }
                }
                val imageDownloader = LocalWorkspaceImageDownloader.current
                val imageSource = remember(imageDownloader, realSources, connected) {
                    if (imageDownloader != null && realSources != null && connected)
                        WorkspaceImageSource(imageDownloader, realSources.session)
                    else null
                }
                CompositionLocalProvider(
                    LocalWorkspaceImageSource provides imageSource,
                    LocalMiuixKeyboardFocus provides miuixKeyboard,
                    LocalSessionControls provides controls.takeIf { sharedCatalog },
                    LocalWorkspaceNotices provides notices,
                    LocalRouteSafety provides routeSafety,
                    LocalAppBackStack provides backStack,
                    LocalProfileAccount provides account,
                    LocalModuleHost provides modules,
                    LocalWorkspaceIntake provides intake,
                    LocalWorkspaceImages provides detailChat?.let { attachments?.bytes?.images(it) },
                    LocalRequestComposerFocus provides consumeDraftFocus,
                    LocalNewSession provides newSession,
                    vade.ui.chat.LocalRunReading provides runReading,
                    vade.ui.pages.activity.LocalActivitySession provides openActivity@{ origin, grant, id ->
                        val parent = (origin as? vade.ui.pages.real.RealActivitySource)?.runParent
                        fun current(): Boolean = origin.isCurrent(grant) && if (parent == null) {
                            origin === activitySource
                        } else {
                            state.selectedItemId == parent && state.detailOpen && detailChat?.sessionId == parent &&
                                detailChat.staged.isEmpty()
                        }
                        fun available(): Boolean = (source.sessions.value as? SessionsState.Loaded)
                            ?.groups?.any { group -> group.sessions.any { it.id == id } } == true
                        if (!sharedCatalog && scopedMembers.none { it.id == id }) return@openActivity false
                        if (!available() && current()) source.refresh()
                        when {
                            !current() || !available() -> false
                            parent != null -> state.openRunChild(parent, id, runReading.topOf(parent))
                            else -> { state.openActivitySession(id); true }
                        }
                    },
                    LocalWorkspaceSearch provides { searchOpen = true },
                    LocalCanCreate provides canCreateSession(),
                ) {
                    // 返回栈注册顺序不重要（层永远先于页面），但都必须在组合根这一层：
                    // 层 = 右面板；页面 = 详情。栈空之后 BackHost 才会把返回交还系统。
                    // 页面内部还有自己的层（聊天页的预览 / 问答），它们在页面里登记。
                    BackLayer(enabled = panelOpen, onBack = dismissPanel)
                    BackLayer(
                        enabled = modules?.active == true && !searchOpen &&
                            (desktopDock == null || (desktopDock.selected == DockPane.Context &&
                                isDockPaneVisible(desktopDock, DockPane.Context))),
                        onBack = { modules?.back?.invoke() }, priority = 1,
                    )
                    BackPage(enabled = state.detailOpen && (desktopDock == null ||
                        (desktopDock.selected == DockPane.Chat && isDockPaneVisible(desktopDock, DockPane.Chat))),
                        onBack = closeDetail)
                    BackHost(backStack)

                    MiuixWorkspaceOverlayLayout(
                        enabled = miuix,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (miuixKeyboard == null) Modifier else Modifier.observeMiuixFocusInput(miuixKeyboard))
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) {
                                    return@onPreviewKeyEvent false
                                }
                                when {
                                    // Esc = 返回（桌面 / Web 的系统返回形态）。焦点放在根节点上，
                                    // 预览阶段先于子节点收到按键，所以即使某个子节点后来拿了焦点，
                                    // Esc 仍然先落到返回栈（旧壳 `handleShellKeys` 的同一条规则）。
                                    event.key == Key.Escape -> {
                                        if (desktopDock?.selected == DockPane.Terminal && InputFocus.isTextInputFocused &&
                                            !searchOpen) false else backStack.dispatch()
                                    }
                                    // FR-8.74 · 输入框聚焦时全局快捷键一律让路（⌘/Ctrl+Enter 由
                                    // composer 自己处理，不走这里）。焦点在文字里时，这些组合键
                                    // 属于输入法与文本编辑。
                                    searchOpen || InputFocus.isTextInputFocused -> false
                                    desktopDock == null && modules?.active == true && !layout.hasRightPanel -> false
                                    else -> handleAppShortcut(
                                        event = event,
                                        state = state,
                                        layout = layout,
                                        onNewSession = newSession,
                                        onToggleRail = {
                                            if (desktopDock != null) {
                                                rootFocus.requestFocus()
                                                desktopDock.toggleContext(dockColumns)
                                            } else if (miuix && state.detailOpen) toggleTools()
                                            else if (workspace && layout.hasRightPanel) togglePanel()
                                            else if (!workspace && layout.showsRail) navRailVisible = !navRailVisible
                                        },
                                        onToggleList = {
                                            if (desktopDock != null) {
                                                rootFocus.requestFocus()
                                                desktopDock.toggleList(dockColumns)
                                            } else if (canHideList) toggleList()
                                            else if (!workspace) state.togglePanel()
                                        },
                                        onSearch = { searchOpen = true },
                                        selectTab = when {
                                            miuix -> { tab -> if (miuixDestinationAllowed(tab)) state.selectTab(tab, layout) }
                                            desktopDock != null -> { tab -> desktopDock.reveal(desktopPaneForTab(tab)) }
                                            else -> null
                                        },
                                    )
                                }
                            }
                            .focusRequester(rootFocus)
                            .focusable(),
                    ) {
                        // BoxWithConstraints 在测量时才组合这棵子树。等焦点目标挂载，
                        // 再申请初始焦点，保证首屏无需先点一下就能使用 Ctrl / ⌘ K。
                        // The sheet animates away *after* visibility changes. Return focus
                        // while its text field is still attached, otherwise removal leaves
                        // no focused descendant and the next command never reaches us.
                        LaunchedEffect(rootFocus, searchOpen) {
                            if (!searchOpen) rootFocus.requestFocus()
                        }
                        // 列表与详情各有一条滚动位置：顶栏的收起形态跟随「当前在屏的那一页」。
                        // 只在外层换 tab 时把列表回顶；进出详情**不**重置列表 —— 从详情退回
                        // 列表时，读者刚才滚到的位置还在（真正的页面栈语义）。
                        val listScroll = rememberScrollState()
                        val detailScroll = rememberScrollState()
                        LaunchedEffect(state.selectedTab) { listScroll.scrollTo(0) }
                        // 新页面（SessionsPage / ChatPage）内部各有自己的 LazyListState，
                        // 上面两个 ScrollState 对它们恒为 0 —— 直接接上去就是「顶栏永远不收起」
                        // 的假联动。所以改由页面把真实偏移上报到这两个 state，顶栏读上报值。
                        var reportedListOffset by remember { mutableFloatStateOf(0f) }
                        var reportedDetailOffset by remember { mutableFloatStateOf(0f) }
                        val topBarScroll =
                            if (state.detailOpen && !layout.twoPane) reportedDetailOffset else reportedListOffset

                        if (desktopDock != null) DesktopWorkbench(
                            dock = desktopDock,
                            status = when {
                                source.isFake -> "演示工作区"
                                connected -> "Core 已连接"
                                else -> "Core 未连接"
                            },
                            connected = connected && !source.isFake,
                            newEnabled = LocalCanCreate.current,
                            onNew = newSession,
                            onSearch = { searchOpen = true },
                            tools = { SkillProposalBadge(source = skillsSource, onClick = { desktopDock.reveal(DockPane.Skills) }) },
                        ) { pane ->
                            val noInsets = PaddingValues(0.dp)
                            when (pane) {
                                DockPane.Sessions -> SessionsPage(
                                    source = source, modifier = Modifier.fillMaxSize(), selectedId = state.selectedItemId,
                                    twoPane = dockColumns, showHeader = false, contentPadding = noInsets, autoRefresh = false,
                                    onOpen = { session ->
                                        state.openSession(session.id)
                                        desktopDock.reveal(DockPane.Chat)
                                    },
                                    onNewSession = newSession,
                                )
                                DockPane.Chat -> DetailPane(
                                    layout.copy(twoPane = true), noInsets, detailChat.takeIf { state.detailOpen },
                                    selectedSession.takeIf { state.detailOpen }, connected, externalChatRuntime = true,
                                )
                                DockPane.Artifacts -> DesktopArtifactPane(detailChat) { desktopDock.reveal(DockPane.Chat) }
                                DockPane.Tasks -> DesktopTaskPane(detailChat, terminal = false)
                                DockPane.Terminal -> DesktopTerminalPane(detailChat)
                                DockPane.Skills -> vade.ui.pages.skills.SkillsPage(
                                    source = skillsSource, onBindAdmin = { desktopDock.reveal(DockPane.Settings) },
                                )
                                DockPane.Memory -> vade.ui.pages.memory.MemoryPage(
                                    source = memorySource, onBindAdmin = { desktopDock.reveal(DockPane.Settings) },
                                )
                                DockPane.Activity -> ActivityPage(source = activitySource, modifier = Modifier.fillMaxSize())
                                DockPane.Capabilities -> CapabilitiesPage(
                                    source = capabilitiesSource, modifier = Modifier.fillMaxSize(),
                                )
                                DockPane.Settings -> ProfilePage(
                                    account = LocalProfileAccount.current,
                                    modifier = Modifier.fillMaxSize(),
                                    themeMode = themeMode,
                                    onThemeModeChange = changeTheme,
                                    dynamicColor = dynamicColorOn,
                                    onDynamicColorChange = { dynamicColorOn = it },
                                    systemDark = systemDark,
                                    skillsSource = skillsSource,
                                    memorySource = memorySource,
                                    notificationPrefs = notificationPrefs,
                                )
                                DockPane.Context -> SessionContextPanel(
                                    selectedSession, sessionsState, source.isFake, connected,
                                    prefs = panelPrefs, onSearch = { searchOpen = true },
                                    onClose = { modules?.nav?.clear(); desktopDock.close(DockPane.Context) },
                                    showPanelWidthControl = false,
                                )
                            }
                        } else if (miuix) MiuixCapsuleWorkspace(
                            selectedTab = state.selectedTab, detailOpen = state.detailOpen,
                            sessionTitle = selectedSession?.title,
                            status = when {
                                realSources == null && source.isFake -> "演示工作区"
                                connected -> "Core 已连接"
                                else -> "Core 未连接"
                            },
                            showWideRail = !listHidden || !canHideList,
                            onToggleWideRail = toggleList.takeIf { canHideList },
                            onSelectTab = { tab ->
                                if (tab == 1) notices?.request()
                                state.selectTab(tab, layout)
                            },
                            onBack = closeDetail,
                            onNew = newSession.takeIf { LocalCanCreate.current },
                            onSearch = { searchOpen = true }, onManage = LocalConnectionManager.current,
                            headerActions = {
                                if (state.selectedTab == 0 && state.detailOpen) {
                                    selectedSession?.let { SessionMore(it, detail = true) }
                                    CapsuleAction(VadeIcons.PageTool, if (displayedTool == null) "会话工具" else "收起工具", toggleTools)
                                } else if (state.selectedTab == 1) TaskCompletionBadge { }
                                else if (state.selectedTab == 3) SkillProposalBadge(
                                    source = skillsSource, onClick = { openSkillsRequest += 1 },
                                )
                            },
                            chatActions = {
                                if (state.selectedTab == 0 && detailChat != null && directory != null && state.detailOpen) {
                                    MiuixWorkspaceChatActions(detailChat, directory, client, activeWorkspace, sharedCatalog) {
                                        state.detailOpen && state.selectedItemId == detailChat.sessionId &&
                                            client != null && owner != null && client.ownsCatalog(owner)
                                    }
                                }
                            },
                            chooser = directory?.let { value -> ({ MiuixWorkspaceChooser(value) }) },
                            artifacts = directory?.let { value -> ({ MiuixWorkspaceArtifacts(value) }) },
                            sessions = { afterOpen ->
                                if (directory != null && scopedWorkspace != null) {
                                    MiuixWorkspaceSessions(directory, scopedWorkspace, state.selectedItemId) { id ->
                                        state.openSession(id)
                                        afterOpen()
                                    }
                                } else if (sharedCatalog) Column(Modifier.fillMaxSize()) {
                                    if (!workspaceDemo && directoryReady != null) {
                                        top.yukonga.miuix.kmp.basic.Text("共享会话", modifier = Modifier.padding(8.dp))
                                    }
                                    Box(Modifier.weight(1f)) {
                                        MiuixSharedSessions(source, state.selectedItemId, newSession) { item ->
                                            state.openSession(item.id)
                                            afterOpen()
                                        }
                                    }
                                } else if (directory != null && directoryState != null) {
                                    Column(Modifier.padding(16.dp)) {
                                        DirectoryNotice(directoryState) { scope.launch { directory.refresh() } }
                                    }
                                }
                            },
                        ) {
                            if (state.selectedTab == 0) {
                                if (!state.detailOpen) MiuixWorkspaceHome(
                                    title = directoryReady?.index?.choices?.firstOrNull { it.id == scopedWorkspace }?.title,
                                    onNew = newSession.takeIf { canCreateSession() },
                                    onShared = if (scopedWorkspace != null && directory != null && !workspaceDemo)
                                        ({ directory.setShared(true) }) else null,
                                    onSearch = { searchOpen = true },
                                    onNavigate = { if (it == 1) notices?.request(); state.selectTab(it, layout) },
                                    sessions = if (sharedCatalog) catalog else scopedCatalog,
                                    open = { state.openSession(it) },
                                ) else MiuixChatDesk(
                                    tool = displayedTool, automatic = passive, select = chooseTool, chat = detailChat.takeIf { state.detailOpen },
                                    width = panelPrefs?.width ?: PanelWidth.Normal,
                                    context = {
                                        SessionContextPanel(
                                            selectedSession, if (sharedCatalog) catalog else scopedCatalog,
                                            source.isFake, connected, panelPrefs,
                                            onSearch = { searchOpen = true }, onClose = { chooseTool(null) },
                                        )
                                    },
                                ) {
                                    DisposableEffect(Unit) {
                                        composerMounted = true
                                        onDispose { composerMounted = false }
                                    }
                                    DetailPane(
                                        layout = layout.copy(twoPane = true), insets = PaddingValues(0.dp),
                                        chat = detailChat.takeIf { state.detailOpen },
                                        session = selectedSession.takeIf { state.detailOpen }, connected = connected,
                                        externalChatRuntime = true,
                                    )
                                }
                            } else ListPane(
                                layout = layout, state = state, insets = PaddingValues(0.dp),
                                listScroll = listScroll, source = source, activitySource = activitySource,
                                capabilitiesSource = capabilitiesSource, skillsSource = skillsSource,
                                memorySource = memorySource, notificationPrefs = notificationPrefs,
                                openSkillsRequest = openSkillsRequest, themeMode = themeMode,
                                onThemeModeChange = changeTheme, dynamicColor = dynamicColorOn,
                                onDynamicColorChange = { dynamicColorOn = it }, systemDark = systemDark,
                            )
                        } else AppShell(
                            layout = layout,
                            selectedTab = state.selectedTab,
                            onSelectTab = {
                                if (it == 1) notices?.request()
                                state.selectTab(it, layout)
                            },
                            topBar = {
                                TopBarHost(
                                    // 标题跟着在屏的内容走：详情打开时是会话标题（查不到就退
                                    // 回通用标题），否则是一级 tab 名。
                                    title = when {
                                        state.detailOpen && selectedSession != null -> selectedSession.title
                                        state.detailOpen -> DetailTitle
                                        else -> VadeAppTabs[state.selectedTab].title
                                    },
                                    subtitle = when {
                                        !workspace -> layout.contentLabel
                                        source.isFake -> "演示工作区"
                                        !connected -> "Core 未连接"
                                        else -> "已连接 · " + (realSources?.session?.config?.host ?: "Core")
                                    },
                                    scrollOffsetPx = topBarScroll,
                                    navigationIcon = if (state.detailOpen) {
                                        {
                                            GlassIconButton(
                                                onClick = closeDetail,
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
                                    } else if (miuix && !layout.showsRail) {
                                        { MiuixDestinationDisclosure(state.selectedTab) { state.selectTab(it, layout) } }
                                    } else {
                                        null
                                    },
                                    actions = {
                                        // 会话 tab 的页面动作（页面自己的顶栏已关闭，
                                        // 动作必须在这里有等价入口，否则「新建 / 搜索」
                                        // 在新布局里消失）。
                                        if (!miuix && state.detailOpen && selectedSession != null) {
                                            SessionMore(selectedSession, detail = true)
                                        }
                                        if (canHideList) {
                                            GlassIconButton(onClick = toggleList, size = 44.dp) {
                                                VadeIcon(
                                                    VadeIcons.PageList,
                                                    if (listHidden) "展开会话列表" else "收起会话列表",
                                                    size = 20.dp, tint = VadeDesign.colors.onSurface,
                                                )
                                            }
                                        }
                                        if (miuix && state.selectedTab == 3) {
                                            LocalConnectionManager.current?.let { manage ->
                                                top.yukonga.miuix.kmp.basic.TextButton(text = "连接管理", onClick = manage)
                                            }
                                        }
                                        if ((workspace && (!miuix || state.selectedTab == 0)) ||
                                            (state.selectedTab == 0 && !state.detailOpen)
                                        ) {
                                            if (expandedCommands) CommandPill { searchOpen = true }
                                            else GlassIconButton(
                                                onClick = { searchOpen = true },
                                                size = 44.dp,
                                            ) {
                                                VadeIcon(
                                                    vector = VadeIcons.Search,
                                                    contentDescription = "搜索会话",
                                                    size = 20.dp,
                                                    tint = VadeDesign.colors.onSurface,
                                                )
                                            }
                                            val newEnabled = LocalCanCreate.current
                                            GlassIconButton(
                                                onClick = newSession,
                                                enabled = newEnabled,
                                                size = 44.dp,
                                            ) {
                                                VadeIcon(
                                                    vector = VadeIcons.Compose,
                                                    contentDescription = "新建会话",
                                                    size = 20.dp,
                                                    tint = if (newEnabled) {
                                                        VadeDesign.colors.onSurface
                                                    } else {
                                                        VadeDesign.colors.textDisabled
                                                    },
                                                )
                                            }
                                        }
                                        // FR-8.74 · 技能提案徽标：数量为 0 时组件自己返回，不留空位。
                                        // 点击 = 切到「我的」并打开技能子页（不是装饰性数字）。
                                        if (!miuix) {
                                            TaskCompletionBadge { state.selectTab(1, layout) }
                                            SkillProposalBadge(
                                                source = skillsSource,
                                                onClick = {
                                                    state.selectTab(3, layout)
                                                    openSkillsRequest += 1
                                                },
                                            )
                                            PanelToggle(
                                                layout = layout,
                                                open = panelOpen,
                                                onToggle = togglePanel,
                                            )
                                        }
                                    },
                                )
                            },
                            content = { insets ->
                                AppContent(
                                    layout = layout,
                                    connected = connected,
                                    state = state,
                                    insets = insets,
                                    listScroll = listScroll,
                                    detailScroll = detailScroll,
                                    source = source,
                                    activitySource = activitySource,
                                    capabilitiesSource = capabilitiesSource,
                                    skillsSource = skillsSource,
                                    memorySource = memorySource,
                                    notificationPrefs = notificationPrefs,
                                    openSkillsRequest = openSkillsRequest,
                                    themeMode = themeMode,
                                    onThemeModeChange = changeTheme,
                                    dynamicColor = dynamicColorOn,
                                    onDynamicColorChange = { dynamicColorOn = it },
                                    systemDark = systemDark,
                                    selectedSession = selectedSession,
                                    detailChat = detailChat,
                                    onListScroll = { reportedListOffset = it },
                                    onDetailScroll = { reportedDetailOffset = it },
                                )
                            },
                            rightPanelOpen = panelOpen,
                            rightPanel = {
                                SessionContextPanel(
                                    selectedSession, sessionsState, source.isFake, connected,
                                    prefs = panelPrefs,
                                    onSearch = { searchOpen = true }, onClose = dismissPanel,
                                )
                            },
                            navRailVisible = navRailVisible,
                            hideBottomBar = state.detailOpen && !layout.twoPane,
                        )

                        if (intake?.hovering == true) {
                            Box(
                                Modifier.fillMaxSize().background(VadeDesign.colors.background.copy(alpha = .8f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassSurface(contentPadding = PaddingValues(24.dp)) {
                                    Text("松开以添加到当前会话 · 最多 10 个附件",
                                        style = VadeDesign.typography.subtitle, color = VadeDesign.colors.primary)
                                }
                            }
                        }
                        if (modules != null) CompactModule(modules)
                        if (sharedCatalog && realSources != null && connected && !searchOpen && detailChat?.staged?.isNotEmpty() != true) {
                            val chatVisible = if (desktopDock != null) {
                                state.detailOpen && isDockPaneVisible(desktopDock, DockPane.Chat)
                            } else state.selectedTab == 0 && (state.detailOpen || layout.twoPane)
                            WorkspaceApprovalReminder(
                                realSources.session,
                                state.selectedItemId.takeIf { chatVisible },
                                Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                            ) { id ->
                                if (detailChat?.staged?.isNotEmpty() != true &&
                                    (source.sessions.value as? SessionsState.Loaded)?.groups?.any { group ->
                                        group.sessions.any { it.id == id && !it.archived }
                                    } == true) {
                                    state.openSession(id)
                                    desktopDock?.reveal(DockPane.Chat)
                                }
                            }
                        }
                        if (sharedCatalog && controls != null) {
                            val pending = LocalPendingSession.current
                            SessionActionPopup(controls, hasPending = { id ->
                                pending(id) || (detailChat?.sessionId == id && (
                                    detailChat.draft.isNotBlank() || detailChat.staged.isNotEmpty() ||
                                        detailChat.draftQuote != null || (!detailChat.sessionClosed && !detailChat.canCloseSession)
                                    ))
                            }, onDeleted = { id ->
                                state.forgetDeleted(id)
                                if (focusDraftId == id) focusDraftId = null
                                realSources?.drafts?.forgetDeletedSession(id)
                                scope.launch {
                                    if (owner != null && client?.ownsCatalog(owner) == true) {
                                        if (controls.source.view == RealSessionsSource.View.Archive)
                                            controls.source.loadArchive()
                                        else controls.source.refresh()
                                    }
                                }
                            })
                        }
                        BackLayer(enabled = searchOpen, onBack = { searchOpen = false })
                        if (miuix && !sharedCatalog) {
                            if (searchOpen) MiuixSessionSearch(state = if (sharedCatalog) catalog else scopedCatalog, onOpen = { item ->
                                state.openSession(item.id)
                                searchOpen = false
                            }, onDismiss = { searchOpen = false })
                        } else androidx.compose.runtime.key(source) {
                            SearchEntrySheet(
                                visible = searchOpen,
                                state = catalog,
                                isDemo = source.isFake,
                                remote = searchRemote,
                                disconnected = realSources != null && !connected,
                                onOpen = { item -> state.openSession(item.id); desktopDock?.reveal(DockPane.Chat) },
                                onNewSession = if (LocalCanCreate.current) newSession else null,
                                onDestination = { if (desktopDock == null) state.selectTab(it, layout)
                                    else desktopDock.reveal(desktopPaneForTab(it)) },
                                onDismiss = { searchOpen = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 详情页顶栏标题（选中的会话行查不到时用，多字，不做单字占位）。 */
private const val DetailTitle: String = "会话详情"

internal fun desktopPaneForTab(tab: Int): DockPane = when (tab) {
    0 -> DockPane.Sessions
    1 -> DockPane.Activity
    2 -> DockPane.Capabilities
    else -> DockPane.Settings
}

/**
 * FR-8.74 · 桌面快捷键（`⌘` 与 `Ctrl` 等价，一条代码路径）。
 *
 * | 组合 | 动作 |
 * |------|------|
 * | `⌘/Ctrl + K` | 搜索会话 |
 * | `⌘/Ctrl + N` | 新建会话（与顶栏「新建」同一入口） |
 * | `⌘/Ctrl + 1..4` | 切到第 1..4 个一级 tab |
 * | `⌘/Ctrl + B` | 桌面双栏阅读时折叠会话列表；旧版开合右面板 |
 * | `⌘/Ctrl + ,` | 打开设置 = 切到「我的」tab |
 * | `⌘/Ctrl + \` | 展开/收起右面板（D89，工作区 ≥1200dp） |
 *
 * 三条纪律：
 *  - **预览阶段消费**（返回 `true`）：否则页面里的控件会再吃一次同一个键；
 *  - **只认 KeyDown**：KeyUp 也消费会让「按一次触发两次」的错觉；
 *  - **带 Shift/Alt 的组合不认**：那是另一族快捷键，本棒没有它们的语义。
 *
 * 输入框聚焦时的让路不在这里做（调用点先看 [InputFocus]），因为「焦点在文字里」是
 * 组合根的判断，不是快捷键表的判断。`⌘/Ctrl + Enter` 也不在这张表里 —— 它属于
 * composer 的发送契约（`handleComposerKey`）。
 *
 * @return 是否消费了这个按键。
 */
private fun handleAppShortcut(
    event: KeyEvent,
    state: AppNavState,
    layout: ShellLayout,
    onNewSession: () -> Unit,
    onToggleRail: () -> Unit,
    onToggleList: () -> Unit,
    onSearch: () -> Unit,
    selectTab: ((Int) -> Unit)? = null,
): Boolean {
    fun navigate(tab: Int) {
        if (selectTab == null) state.selectTab(tab, layout) else selectTab(tab)
    }
    val primary = event.isMetaPressed || event.isCtrlPressed
    if (!primary || event.isAltPressed || event.isShiftPressed) return false
    return when (event.key) {
        Key.K -> {
            onSearch()
            true
        }

        Key.N -> {
            onNewSession()
            true
        }

        Key.One -> {
            navigate(0)
            true
        }

        Key.Two -> {
            navigate(1)
            true
        }

        Key.Three -> {
            navigate(2)
            true
        }

        Key.Four -> {
            navigate(3)
            true
        }

        Key.B -> {
            onToggleList()
            true
        }

        // `⌘,` 是 macOS 的「设置」；这里设置就是「我的」这一页（设置是它的子页集合）。
        Key.Comma -> {
            navigate(3)
            true
        }

        Key.Backslash -> {
            onToggleRail()
            true
        }

        else -> false
    }
}

/**
 * 某个会话行对应的聊天状态。
 *
 * - `null`（没选中）→ 没有状态；
 * - 真源（[realSources] 非空）→ `ChatState(id, turns = RealChatTurnGateway(realSources.session, workspaceId = workspaceId, workspaceOrigin = workspaceOrigin),
 *   uploader = realSources.uploader)`：
 *   读走 `RealSessionSource.chatSnapshot`（`ui/attach`），写走同一条连接上的真 RPC。**新会话
 *   也走这里** —— 真源下新建是 core 的真会话（`ui/attach(session_id = null)` 铸的 id），
 *   拿假写通道会把消息发进内存黑洞；
 * - 假源 + 本地新建（`isDraft`）→ [emptyConversation]：空历史、不播种夹具；
 * - 假源 + 已存在的会话 → `ChatState(id)`：夹具对话（第 3B 棒的展示口径）。
 *
 * 只在 [id] / 真源实例变化时重建；离开组合即 `dispose()`（取消在途回包 + 草稿落盘）。
 */
@Composable
private fun rememberSessionChat(
    session: SessionItem?, realSources: RealSources?, attachments: WorkspaceAttachments?, miuix: Boolean,
    workspaceId: String? = null, workspaceOrigin: Boolean = false,
): ChatState? {
    val id = session?.id
    val draft = session?.isDraft == true
    var prepared by remember(id, realSources) { mutableStateOf(realSources?.needsDraftRead != true) }
    LaunchedEffect(id, realSources) {
        if (id != null && realSources != null && !prepared) prepared = realSources.prepareDrafts(id)
    }
    val chat = remember(id, draft && realSources == null, realSources, attachments, prepared, miuix, workspaceId, workspaceOrigin) {
        when {
            id == null || !prepared -> null
            realSources != null -> ChatState(
                sessionId = id,
                turns = RealChatTurnGateway(
                    realSources.session, workspaceId = workspaceId, workspaceOrigin = workspaceOrigin,
                ),
                drafts = realSources.drafts,
                // 第 11 棒 · 附件走真 blob 通道（`/ui/blob*`，凭据 = `ui/blob.token`）；
                // 字节来源仍是 shell 的缝（本棒无文件选择器，见 RealSources.uploader）。
                uploader = attachments?.uploader ?: realSources.uploader,
            )
            draft -> emptyConversation(id)
            else -> ChatState(id)
        }
    }
    LaunchedEffect(chat, session?.closed) {
        if (session?.closed == true) chat?.observeClosedSession(session.id)
    }
    LaunchedEffect(chat, attachments) {
        if (chat != null && attachments != null) {
            snapshotFlow { chat.staged.toList() }.collect { attachments.bytes.prune(chat) }
        }
    }
    DisposableEffect(chat, attachments) {
        onDispose {
            if (chat != null) attachments?.bytes?.release(chat)
            chat?.dispose()
        }
    }
    return chat
}

private val LocalCanCreate = androidx.compose.runtime.staticCompositionLocalOf { false }
private val LocalWorkspaceSearch = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }
private val LocalNewSession = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

internal suspend fun createSessionForNavigation(source: SessionsSource): String? {
    if (source is RealSessionsSource) return source.createAndResolve()
    val previous = newestDraft(source.sessions.value)?.id
    source.newSession()
    return newestDraft(source.sessions.value)?.id?.takeIf { it != previous }
}

/** Local demo sources identify new rows as drafts; real sources use the attach receipt. */
private fun newestDraft(state: SessionsState): SessionItem? =
    (state as? SessionsState.Loaded)
        ?.groups
        ?.flatMap { it.sessions }
        ?.filter { it.isDraft }
        ?.maxByOrNull { it.updatedAt }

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
    /** 第 12 棒 · 会话连接可用性（真源订阅 RealSessionState；夹具路径恒 true）。 */
    connected: Boolean,
    state: AppNavState,
    insets: PaddingValues,
    listScroll: ScrollState,
    detailScroll: ScrollState,
    source: SessionsSource,
    activitySource: ActivitySource,
    capabilitiesSource: CapabilitiesSource,
    skillsSource: SkillsSource,
    memorySource: MemorySource,
    notificationPrefs: NotificationPrefs? = null,
    openSkillsRequest: Int = 0,
    themeMode: VadeThemeMode,
    onThemeModeChange: (VadeThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    systemDark: Boolean,
    selectedSession: SessionItem?,
    detailChat: ChatState?,
    onListScroll: (Float) -> Unit = {},
    onDetailScroll: (Float) -> Unit = {},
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
                    source = source,
                    activitySource = activitySource,
                    capabilitiesSource = capabilitiesSource,
                    skillsSource = skillsSource,
                    memorySource = memorySource,
                    notificationPrefs = notificationPrefs,
                    openSkillsRequest = openSkillsRequest,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    dynamicColor = dynamicColor,
                    onDynamicColorChange = onDynamicColorChange,
                    systemDark = systemDark,
                    onScrollOffsetChange = onListScroll,
                )
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.divider))
            Box(Modifier.weight(1f).fillMaxHeight()) {
                // 右栏永远交给详情页：选没选会话由它的 NoSelection 状态表达
                // （「在左侧选择一个会话」），不再另画一块外壳占位。
                DetailPane(
                    layout = layout,
                    insets = insets,
                    chat = detailChat,
                    session = selectedSession,
                    connected = connected,
                )
            }
        }

        // 单栏：列表 ⇄ 详情是一段**纯淡入淡出**（200ms 强 ease-out；减少动态效果时 0ms）。
        // 不做滑动定位移：列表与详情的高度/滚动量不同，位移只会让两页在过渡中互相挤压
        // （emil：UI 过渡不要动画布局）。抽屉式的横向滑入属于真正的导航动画，留给后续棒。
        else -> {
            Crossfade(
                targetState = state.detailOpen,
                animationSpec = tween(
                    durationMillis = if (reduced) 0 else VadeDesign.motion.standardMs,
                    easing = VadeDesign.motion.enter,
                ),
                label = "VadePane",
            ) { open ->
                if (open) {
                    DetailPane(
                        layout = layout,
                        insets = insets,
                        chat = detailChat,
                        session = selectedSession,
                        connected = connected,
                    )
                } else {
                    ListPane(
                        layout = layout,
                        state = state,
                        insets = insets,
                        listScroll = listScroll,
                        source = source,
                        activitySource = activitySource,
                        capabilitiesSource = capabilitiesSource,
                        skillsSource = skillsSource,
                        memorySource = memorySource,
                        notificationPrefs = notificationPrefs,
                        openSkillsRequest = openSkillsRequest,
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                        dynamicColor = dynamicColor,
                        onDynamicColorChange = onDynamicColorChange,
                        systemDark = systemDark,
                        onScrollOffsetChange = onListScroll,
                    )
                }
            }
        }
    }
}

/**
 * 列表 / 整页区（第 4A 棒接线，第 4B 棒补齐另外三个 tab）。
 *
 * ```
 * tab 0 → SessionsPage      （会话；3A）
 * tab 1 → ActivityPage      （活动时间线；4B）
 * tab 2 → CapabilitiesPage  （能力 / 模块清单；4B）
 * tab 3 → ProfilePage       （我的；4B，技能 / 记忆 / 关于 / 绑定都是它的子页）
 * else  → PlaceholderPage   （兜底：VadeAppTabs 之外的下标，正常到不了）
 * ```
 *
 * 所有页面都关掉自己的顶栏（壳顶栏统一提供标题 / 返回 / 搜索 / 新建 / 面板开关），
 * 并把 `insets` 作为**内容留白**消费 —— 顶栏与底栏是浮层，行能滚到它们下面。
 *
 * `onScrollOffsetChange` 由页面把**自己**滚动容器的真实偏移上报出来：外面传进来的
 * `ScrollState` 对 `LazyColumn` 恒为 0，接上去就是「顶栏永远不收起」的假联动。
 */
@Composable
private fun ListPane(
    layout: ShellLayout,
    state: AppNavState,
    insets: PaddingValues,
    listScroll: ScrollState,
    source: SessionsSource,
    activitySource: ActivitySource,
    capabilitiesSource: CapabilitiesSource,
    skillsSource: SkillsSource,
    memorySource: MemorySource,
    notificationPrefs: NotificationPrefs? = null,
    openSkillsRequest: Int = 0,
    themeMode: VadeThemeMode,
    onThemeModeChange: (VadeThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    systemDark: Boolean,
    onScrollOffsetChange: ((Float) -> Unit)? = null,
) {
    val workspace = LocalWorkspaceMode.current != null
    val reduced = rememberReducedMotion()
    val motion = VadeDesign.motion
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(state.selectedTab, reduced) {
        if (workspace && !reduced) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(motion.standardMs, easing = motion.enter))
        } else reveal.snapTo(1f)
    }
    val contentModifier = if (workspace) {
        Modifier.widthIn(max = 960.dp).fillMaxSize().graphicsLayer {
            alpha = .65f + .35f * reveal.value
            translationY = (1f - reveal.value) * 6.dp.toPx()
        }
    } else Modifier.fillMaxSize()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(contentModifier) {
            when (state.selectedTab) {
                0 -> SessionsPage(
                    source = source,
                    modifier = Modifier.fillMaxSize(),
                    selectedId = state.selectedItemId,
                    twoPane = layout.twoPane,
                    showHeader = false,
                    contentPadding = insets,
                    onScrollOffsetChange = onScrollOffsetChange,
                    onOpen = { session -> state.openDetail(session.id) },
                    onNewSession = LocalNewSession.current,
                )

                1 -> ActivityPage(
                    source = activitySource,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = insets,
                    onScrollOffsetChange = onScrollOffsetChange,
                )

                2 -> CapabilitiesPage(
                    source = capabilitiesSource,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = insets,
                    onScrollOffsetChange = onScrollOffsetChange,
                )

                3 -> ProfilePage(
                    account = LocalProfileAccount.current,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = insets,
                    onScrollOffsetChange = onScrollOffsetChange,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    dynamicColor = dynamicColor,
                    onDynamicColorChange = onDynamicColorChange,
                    systemDark = systemDark,
                    skillsSource = skillsSource,
                    memorySource = memorySource,
                    notificationPrefs = notificationPrefs,
                    openSkillsRequest = openSkillsRequest,
                )

            }
        }
    }
}

/**
 * 详情区（第 4A 棒接线）。
 *
 * 状态由「选中了哪一行」派生：没选中 = [SessionDetailState.NoSelection]；选中 =
 * [SessionDetailState.Ready]，并把 [chat] 一并交给详情页 —— 详情页在 Ready 态把内容区
 * 与输入框整体转交 `ChatPage`，新会话（空历史）则由 `ChatPage` 自己画空态。
 *
 * **不读 `chat.items`**：那是流式每 45ms 都会写的快照列表，在这里读会让整页随每条 delta
 * 重组。消息条数只在页面自己的顶栏出现，而本棒顶栏归壳（不显示条数），所以这里不需要它。
 */
@Composable
private fun DetailPane(
    layout: ShellLayout,
    insets: PaddingValues,
    chat: ChatState?,
    session: SessionItem?,
    connected: Boolean = true,
    externalChatRuntime: Boolean = false,
) {
    if (session == null && layout.twoPane && LocalWorkspaceMode.current != null) {
        val create = LocalNewSession.current
        WorkspaceEmpty(
            onNew = if (LocalCanCreate.current) create else null,
            onSearch = LocalWorkspaceSearch.current,
            modifier = Modifier.fillMaxSize().padding(insets),
        )
        return
    }
    if (LocalMiuixWorkspace.current) {
        if (chat != null) vade.ui.pages.chat.MiuixWorkspaceChat(chat, connected, Modifier.padding(insets), externalChatRuntime)
        else Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
            Text(if (session == null) "没有选中的会话" else "正在准备会话")
        }
        return
    }
    val detailState: SessionDetailState =
        if (session == null) SessionDetailState.NoSelection
        else SessionDetailState.Ready(session = session, messageCount = 0)

    SessionDetailPage(
        state = detailState,
        showDesktopActions = externalChatRuntime && LocalSessionControls.current != null,
        modifier = Modifier.fillMaxSize(),
        contentPadding = insets,
        compact = !layout.twoPane,
        chat = chat,
        connected = connected,
        showHeader = false,
        externalChatRuntime = externalChatRuntime,
    )
}

/* ---------------------------------------------------------------------------- */
/* 右面板                                                                      */
/* ---------------------------------------------------------------------------- */

/**
 * 右侧可折叠面板（只有 ≥1200 dp 出现）。它是返回栈的**一层**：Esc / 系统返回先关它，
 * 再退页面 —— 与「层先关」的语义一致。
 */
@Composable
private fun SessionContextPanel(
    session: SessionItem?,
    sessions: SessionsState,
    demo: Boolean,
    connected: Boolean,
    prefs: WorkspacePanelPrefs?,
    onSearch: () -> Unit,
    onClose: () -> Unit,
    showPanelWidthControl: Boolean = true,
) {
    val colors = VadeDesign.colors
    val modules = LocalModuleHost.current
    GlassSurface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(VadeDesign.radii.xl),
        contentPadding = PaddingValues(VadeDesign.spacing.space16),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (modules?.active == true) "模块页面" else "会话概览",
                        color = colors.onSurface,
                        style = VadeDesign.typography.subtitle,
                    )
                    Text(
                        text = when {
                            demo -> "演示数据"
                            !connected -> "未连接到内核"
                            else -> "已连接到内核"
                        },
                        color = colors.textSecondary,
                        style = VadeDesign.typography.caption,
                    )
                }
                if (!LocalMiuixWorkspace.current) GlassIconButton(onClick = onClose, size = 44.dp) {
                    VadeIcon(
                        vector = VadeIcons.Close,
                        contentDescription = if (showPanelWidthControl) "关闭右面板" else "关闭会话详情",
                        size = 20.dp,
                        tint = colors.onSurface,
                    )
                }
            }
            Spacer(Modifier.height(VadeDesign.spacing.space12))
            if (modules?.active == true) {
                androidx.compose.runtime.key(modules.nav.stack.lastOrNull()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) { ModuleDetail(modules) }
                }
            } else Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12),
            ) {
                if (modules != null && !LocalMiuixWorkspace.current) ModuleEntries(modules, panel = true)
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    val groups = (sessions as? SessionsState.Loaded)?.groups.orEmpty()
                    val title = when (sessions) {
                        SessionsState.Loading -> "正在读取会话"
                        SessionsState.Empty -> "暂无会话"
                        is SessionsState.Unpaired -> "请先配对"
                        is SessionsState.Failed -> "会话列表不可用"
                        is SessionsState.Loaded -> session?.title?.ifBlank { "未命名会话" } ?: "选择会话查看详情"
                    }
                    Text(text = title, color = colors.onSurface, style = VadeDesign.typography.subtitle)
                    if (session != null) {
                        val group = groups.firstOrNull { g -> g.sessions.any { it.id == session.id } }
                        val info = listOfNotNull(
                            group?.title, session.updatedLabel.takeIf { it.isNotBlank() },
                            "已置顶".takeIf { session.pinned }, "已归档".takeIf { session.archived },
                            "未读 ${session.unreadCount}".takeIf { session.unreadCount > 0 },
                        )
                        Text(text = info.joinToString(" · "), color = colors.textSecondary, style = VadeDesign.typography.caption)
                        if (prefs?.showPreview != false && session.preview.isNotBlank()) {
                            Spacer(Modifier.height(VadeDesign.spacing.space8))
                            Text(text = session.preview, color = colors.onSurface, style = VadeDesign.typography.body, maxLines = 6)
                        }
                    }
                }
                if (prefs != null) WorkspacePanelControls(prefs, exposeWidth = showPanelWidthControl)
                if (sessions is SessionsState.Loaded) {
                    GlassCard(modifier = Modifier.fillMaxWidth(), onClick = onSearch) {
                        Text("搜索会话", color = colors.primary, style = VadeDesign.typography.subtitle)
                        Text("已载入 ${sessions.groups.sumOf { it.sessions.size }} 个会话 · Ctrl/${commandKeyLabel()} K",
                            color = colors.textSecondary, style = VadeDesign.typography.caption)
                    }
                }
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
