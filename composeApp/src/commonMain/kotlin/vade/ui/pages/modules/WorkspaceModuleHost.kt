package vade.ui.pages.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.app.*
import vade.ui.data.ModuleStatusChangedEvent
import vade.ui.data.RealSessionSource
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassSheet
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcons
import vade.ui.module.*
import vade.ui.pages.PageListCard
import vade.ui.pages.PageRow
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageText
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.UiModulesResult

internal val LocalModuleHost = compositionLocalOf<ModuleHost?> { null }

/** Route identifiers only, scoped to a single paired source. Body and bindings are never persisted. */
internal class ModuleNav {
    var stack by mutableStateOf(emptyList<ModulePageKey>())
    var revision by mutableIntStateOf(0)
    var note by mutableStateOf<String?>(null)
    var settings by mutableStateOf<String?>(null)
    var linked by mutableStateOf(false)
    fun clear() { stack = emptyList(); note = null }
}

internal class ModuleHost(
    val nav: ModuleNav, val reader: ModuleReader?, val routes: List<ModuleRoute>,
    val error: String?, val revision: Long?, val wide: Boolean, val selected: String?,
    val start: (ModuleRoute) -> Unit, val navigate: (NavigateTarget) -> Unit, val back: () -> Unit,
) {
    val active get() = nav.stack.isNotEmpty()
    val route get() = routes.singleOrNull { it.key == nav.stack.lastOrNull() }
}

@Composable
internal fun rememberModuleHost(
    session: RealSessionSource?, connected: Boolean, state: AppNavState, layout: ShellLayout,
    sessions: SessionsState, selected: String?, link: String?, dockCatalogVisible: Boolean = false,
    dockMode: Boolean = false,
    onOpenDockModule: (() -> Unit)? = null,
    onDockSession: ((String) -> Unit)? = null,
    onDockSettings: (() -> Unit)? = null,
    focus: () -> Unit,
): ModuleHost? {
    if (session == null) return null
    val nav = remember(session) { ModuleNav() }
    val client = if (connected) session.client else null
    val reader = remember(client) { client?.let { LiveModuleReader(it) } }
    // ModuleCatalog's summary projection omits entry and refresh_s; request the typed
    // C-05 declaration on the existing connection, never a separate endpoint or socket.
    var catalog by remember(reader, nav.revision) { mutableStateOf<UiModulesResult?>(null) }
    var error by remember(reader, nav.revision) { mutableStateOf<String?>(null) }
    LaunchedEffect(session, reader) {
        if (reader != null) session.observeListEvents().collect { event ->
            if (event is ModuleStatusChangedEvent) {
                session.moduleCatalog?.onEvent(event)
                nav.revision++
            }
        }
    }
    val wide = layout.hasRightPanel
    val visible = (if (dockMode) dockCatalogVisible else state.rightPanelOpen || state.selectedTab == 2) ||
        nav.stack.isNotEmpty() || (link != null && !nav.linked)
    LaunchedEffect(reader, nav.revision, visible) {
        if (!visible) {
            catalog = null
            error = null
        } else if (reader != null) {
            try {
                catalog = withTimeoutOrNull(5000) { reader.catalog() }
                if (catalog == null) error = PAGE_TIMEOUT
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "无法读取模块页面，请检查连接和访问权限。"
            }
        }
    }
    val routes = remember(catalog) { catalog?.workspaceRoutes().orEmpty() }
    // Core sends module.status only to attached sessions. Do not create a dummy chat to
    // receive it. While this window shows real module routes, re-read the small catalog
    // on a bounded cadence until attachment, then rely on the authoritative events.
    val focused = LocalWindowInfo.current.isWindowFocused
    val monitor = focused && visible && routes.isNotEmpty() && error == null
    LaunchedEffect(reader, nav.revision, monitor, selected) {
        if (!monitor || reader == null || client == null) return@LaunchedEffect
        while (client.attachedSession == null && session.client === client) {
            delay(5_000)
            if (client.attachedSession != null || session.client !== client) break
            try {
                val result = withTimeoutOrNull(5_000) { reader.catalog() }
                if (session.client !== client || client.attachedSession != null) break
                catalog = result
                if (result == null) {
                    error = PAGE_TIMEOUT
                    break
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (session.client === client && client.attachedSession == null) {
                    catalog = null
                    error = "无法读取模块页面，请检查连接和访问权限。"
                }
                break
            }
        }
    }
    fun open(route: ModuleRoute) {
        if (route !in routes || !route.canEnter(wide)) return
        focus()
        if (wide && !dockMode && !state.rightPanelOpen) state.togglePanel()
        nav.stack = listOf(route.key)
        nav.note = null
        onOpenDockModule?.invoke()
    }
    LaunchedEffect(link, catalog, wide) {
        if (catalog == null) return@LaunchedEffect
        if (link != null && !nav.linked) {
            nav.linked = true
            val target = resolveModuleLink(link, routes, wide)
            if (target == null || !wide) state.selectTab(2, layout)
            if (target != null) open(target) else nav.note = "找不到唯一可用的模块页面，请从列表中选择。"
        } else if (nav.stack.isNotEmpty()) {
            val valid = nav.stack.takeWhile { key -> routes.any { it.key == key && it.canEnter(wide) } }
            if (valid != nav.stack) {
                nav.stack = valid
                nav.note = "原页面已撤回或不适用于当前窗口。"
                focus()
            }
        }
    }
    val navigate: (NavigateTarget) -> Unit = { target ->
        nav.note = null
        val active = routes.singleOrNull { it.key == nav.stack.lastOrNull() }
        if (active?.module?.online == true && session.client === client && connected) {
            when (target) {
                is NavigateTarget.ModulePage -> {
                    val next = advanceModuleRoute(nav.stack, target.pageId, routes, wide)
                    if (next == null) nav.note = "目标页面不适用于此版本或窗口。"
                    else { focus(); nav.stack = next }
                }
                is NavigateTarget.Session -> {
                    val id = target.sessionId ?: selected
                    val loaded = (sessions as? SessionsState.Loaded)?.groups.orEmpty()
                    if (id == null || loaded.none { g -> g.sessions.any { it.id == id } })
                        nav.note = "此会话不在已授权列表中。"
                    else {
                        focus(); nav.clear(); state.closePanel()
                        if (onDockSession == null) state.openSession(id) else onDockSession(id)
                    }
                }
                is NavigateTarget.Settings -> {
                    if (target.tab == "appearance" || target.tab == "about") {
                        focus(); nav.clear(); state.closePanel()
                        nav.settings = target.tab
                        if (onDockSettings == null) state.selectTab(3, layout) else onDockSettings()
                    } else nav.note = "当前工作区尚未提供这个设置页。"
                }
            }
        }
    }
    return ModuleHost(nav, reader, routes, error, catalog?.revision, wide, selected, ::open, navigate) {
        focus(); nav.stack = nav.stack.dropLast(1); nav.note = null
    }
}

@Composable
internal fun ModuleEntries(host: ModuleHost, panel: Boolean) {
    val entries = host.routes.filter { it.canEnter(panel) && (panel || !host.wide || it.page.entry == "capabilities") }
    val notice = host.error ?: host.nav.note
    if (notice != null) {
        ModuleHint(notice)
        ModuleLink(if (host.error != null) "重新读取" else "知道了") {
            host.nav.note = null
            if (host.error != null) host.nav.revision++
        }
    }
    if (entries.isEmpty()) return
    PageSectionLabel("模块页面")
    PageListCard {
        entries.forEach { route ->
            val online = route.module.online
            val multiple = entries.any { it.module.moduleId == route.module.moduleId &&
                it.module.instanceId != route.module.instanceId }
            val label = route.title + (if (multiple) " · " + route.module.instanceId else "")
            PageRow(title = route.page.title, icon = VadeIcons.Grid,
                subtitle = label + if (!online) " · 离线" else "", onClick = { host.start(route) })
        }
    }
}

@Composable
internal fun CompactModule(host: ModuleHost) {
    if (!host.active || host.wide) return
    GlassSheet(visible = true, onDismissRequest = host.back, title = "模块页面") {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) { ModuleDetail(host) }
    }
}

@Composable
internal fun ModuleDetail(host: ModuleHost) {
    val route = host.route
    val nav = host.nav
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        ModuleLink(if (nav.stack.size > 1) "上一页" else "返回列表", action = host.back)
        ModuleLink("刷新", host.reader != null) { nav.note = null; nav.revision++ }
    }
    val reader = host.reader
    when {
        reader == null -> ModuleHint("与 Core 的连接已断开，重连后重新读取。")
        host.error != null -> ModuleHint(host.error)
        route == null -> ModuleHint("正在读取模块清单…")
        else -> key(reader, route, host.revision, nav.revision) {
            val path = nav.stack.mapNotNull { id -> host.routes.singleOrNull { it.key == id }?.page?.title }
            ModuleHint((listOf(route.title) + path.dropLast(1)).joinToString(" / "))
            PageText(route.page.title, style = VadeDesign.typography.subtitle)
            if (route.needsSession && host.selected == null) ModuleHint("需要先打开会话。")
            ModuleHint("只读页面 · 只能浏览和跳转，不会提交消息或运行工具。")
            nav.note?.let { ModuleHint(it) }
            var attempt by remember { mutableIntStateOf(0) }
            var view by remember(host.selected, attempt) { mutableStateOf<ModuleDisplay>(ModuleDisplay.Loading) }
            LaunchedEffect(attempt, host.selected) {
                while (true) {
                    val result = readModule(reader, route, host.selected != null)
                    view = result
                    if (result !is ModuleDisplay.Available || !result.dynamic || route.page.refreshS <= 0) break
                    delay(route.page.refreshS.coerceAtLeast(5) * 1000L)
                }
            }
            when (val page = view) {
                ModuleDisplay.Loading -> ModuleHint("正在加载…")
                is ModuleDisplay.Problem -> {
                    ModuleHint(page.label)
                    ModuleLink("重试") {
                        if (route.module.online) attempt++ else nav.revision++
                    }
                }
                is ModuleDisplay.Available -> {
                    if (page.warning) ModuleHint("部分字段不可用，已按空值显示。")
                    if (page.content == null) ModuleHint("当前没有可显示的内容。")
                    else ModuleNode(page.content, host)
                }
            }
        }
    }
}

@Composable
private fun ModuleHint(text: String) {
    PageText(text, style = VadeDesign.typography.caption, color = VadeDesign.colors.textSecondary)
}

@Composable
private fun ModuleLink(title: String, enabled: Boolean = true, action: () -> Unit) {
    val colors = VadeDesign.colors
    Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
        .background(colors.primary.copy(alpha = if (enabled) .08f else .02f))
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart) {
        PageText(title, style = VadeDesign.typography.caption, color = if (enabled) colors.primary else colors.textDisabled)
    }
}

@Composable
private fun ModuleNode(node: ResolvedNode, host: ModuleHost) {
    when (node) {
        is ResolvedNode.Column -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(node.gap.dpSize.dp)) {
            node.children.forEach { ModuleNode(it, host) }
        }
        is ResolvedNode.Row -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = node.gap.dpSize.dp
            if (node.wrap && maxWidth < (104 * node.children.size).dp) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    node.children.forEach { ModuleNode(it, host) }
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = when (node.align) {
                    RowAlign.Start -> Alignment.Top
                    RowAlign.Center -> Alignment.CenterVertically
                    RowAlign.End -> Alignment.Bottom
                }) {
                node.children.forEach { child -> Column(Modifier.weight(1f)) { ModuleNode(child, host) } }
            }
        }
        is ResolvedNode.Tabs -> {
            var index by remember(node.tabs.map { it.title }, node.selectedIndex) { mutableIntStateOf(node.selectedIndex) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                node.tabs.forEachIndexed { i, tab ->
                    val colors = VadeDesign.colors
                    Box(Modifier.clip(RoundedCornerShape(12.dp))
                        .background(if (i == index) colors.primary.copy(alpha = .18f) else colors.surface)
                        .semantics { selected = i == index }) {
                        ModuleLink(tab.title) { index = i }
                    }
                }
            }
            node.tabs.getOrNull(index)?.let { key(index) { ModuleNode(it.child, host) } }
        }
        is ResolvedNode.ListBlock -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (node.rows.isEmpty()) ModuleHint(node.emptyText)
            node.rows.forEach { ModuleNode(it, host) }
            if (node.shown < node.total) ModuleHint("已显示 " + node.shown + " / " + node.total)
        }
        is ResolvedNode.TextLeaf -> PageText(
            node.text, maxLines = node.maxLines.takeIf { it > 0 } ?: Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis, style = when (node.style) {
                PageTextStyle.Title, PageTextStyle.Subtitle -> VadeDesign.typography.subtitle
                PageTextStyle.Caption -> VadeDesign.typography.caption
                else -> VadeDesign.typography.body
            },
        )
        is ResolvedNode.Component -> ModuleComponent(node.payload, host)
    }
}

@Composable
private fun ModuleComponent(part: ResolvedComponent, host: ModuleHost) {
    @Composable fun link(action: PageAction?, title: String = "查看", enabled: Boolean = true) {
        val nav = action as? PageAction.Navigate
        ModuleLink(title, enabled && nav != null) { nav?.let { host.navigate(it.target) } }
        when (action) {
            is PageAction.ToolCall -> ModuleHint("只读模式下无法调用工具。")
            is PageAction.UiSubmit -> ModuleHint("只读模式下无法提交消息。")
            else -> Unit
        }
    }
    when (part) {
        is ResolvedComponent.Button -> link(part.action, part.text, part.enabled)
        is ResolvedComponent.TextField -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            PageText(part.label ?: part.placeholder.orEmpty())
            ModuleHint("只读模式下不可输入")
        }
        is ResolvedComponent.Card -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            part.title?.let { PageText(it, style = VadeDesign.typography.subtitle) }
            part.subtitle?.let { ModuleHint(it) }
            part.children.forEach { ModuleNode(it, host) }
            if (part.action != null) link(part.action)
        }
        is ResolvedComponent.ListItem -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            PageText(part.title)
            part.subtitle?.let { ModuleHint(it) }
            part.trailingText?.let { ModuleHint(it) }
            if (part.action != null) link(part.action)
        }
        is ResolvedComponent.Switch -> {
            PageText(part.label.orEmpty() + if (part.checked) " · 已开启" else " · 已关闭")
            ModuleHint("只读开关，不能更改模块状态。")
        }
        is ResolvedComponent.ToolCallCard -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            PageText(part.tool)
            ModuleHint(when (part.state) {
                ToolNodeState.Running -> "运行中"
                ToolNodeState.Ok -> "已完成"
                ToolNodeState.Failed -> "失败"
                ToolNodeState.WaitingApproval -> "等待审批 · 此处不能批准"
            })
            if (part.argsPreview.isNotBlank()) ModuleHint(part.argsPreview)
            part.resultSummary?.let { PageText(it) }
            if (part.action != null) link(part.action)
        }
        is ResolvedComponent.AttachmentChip -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            PageText(part.name)
            ModuleHint(part.mime + " · 仅查看信息")
            if (part.action != null) link(part.action)
        }
    }
}
