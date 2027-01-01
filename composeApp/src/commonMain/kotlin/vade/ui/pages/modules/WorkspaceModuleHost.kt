package vade.ui.pages.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.app.*
import vade.ui.data.ModuleStatusChangedEvent
import vade.ui.data.RealSessionSource
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassSheet
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcons
import vade.ui.module.*
import vade.ui.navigation.GuardInboundRoute
import vade.ui.pages.PageListCard
import vade.ui.pages.PageRow
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageText
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.ContentPart
import vade.ui.protocol.UiModulesResult
import vade.ui.protocol.VadeClient

internal val LocalModuleHost = compositionLocalOf<ModuleHost?> { null }

/** Route identifiers only, scoped to a single paired source. Body and bindings are never persisted. */
internal class ModuleNav {
    var stack by mutableStateOf(emptyList<ModulePageKey>())
    var revision by mutableIntStateOf(0)
    var note by mutableStateOf<String?>(null)
    var settings by mutableStateOf<String?>(null)
    var linked by mutableStateOf<CheckedNavigation.Module?>(null)
    fun clear() { stack = emptyList(); note = null; settings = null; linked = null }
}

internal class ModuleHost(
    val nav: ModuleNav, val reader: ModuleReader?, val routes: List<ModuleRoute>,
    val error: String?, val revision: Long?, val wide: Boolean, val selected: String?,
    val client: VadeClient?, val current: () -> Boolean,
    val start: (ModuleRoute) -> Unit, val navigate: (NavigateTarget) -> Unit, val back: () -> Unit,
) {
    val active get() = nav.stack.isNotEmpty()
    val route get() = routes.singleOrNull { it.key == nav.stack.lastOrNull() }
}

@Composable
internal fun rememberModuleHost(
    session: RealSessionSource?, connected: Boolean, state: AppNavState, layout: ShellLayout,
    sessions: SessionsState, selected: String?, dockCatalogVisible: Boolean = false,
    dockMode: Boolean = false,
    onOpenDockModule: (() -> Unit)? = null,
    onModuleSession: (String) -> Unit,
    onModuleSettings: (String) -> Unit,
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
        nav.stack.isNotEmpty()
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
        nav.linked = null
        nav.stack = listOf(route.key)
        nav.note = null
        onOpenDockModule?.invoke()
    }
    LaunchedEffect(client, catalog, wide, nav.linked) {
        val linked = nav.linked
        if (linked != null && (linked.client !== client || !linked.current() || catalog?.let {
                val key = linked.key
                it.linkRoute(LinkTarget.Module(key.moduleId, key.pageId), wide)?.key != key
            } == true)) {
            nav.clear()
            nav.note = "原页面已离线、撤回或不再唯一。"
            focus()
            return@LaunchedEffect
        }
        if (catalog == null) return@LaunchedEffect
        if (nav.stack.isNotEmpty()) {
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
                    if (id == null || sessions.visibleLinkSession(id) == null)
                        nav.note = "此会话不在已授权列表中。"
                    else {
                        onModuleSession(id)
                    }
                }
                is NavigateTarget.Settings -> {
                    onModuleSettings(target.tab)
                }
            }
        }
    }
    // Block even the first composition of a withdrawn link: effects run *after* composition.
    val linked = nav.linked
    val usable = linked == null || (linked.client === client && linked.current() && catalog?.linkRoute(
        LinkTarget.Module(linked.key.moduleId, linked.key.pageId), wide)?.key == linked.key)
    return ModuleHost(nav, reader, if (usable) routes else emptyList(), error, catalog?.revision, wide, selected,
        client, { connected && session.client === client }, ::open, navigate) {
        focus(); nav.stack = nav.stack.dropLast(1); nav.note = null
        if (nav.stack.isEmpty()) nav.linked = null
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
        else -> key(reader, route, host.revision, nav.revision, host.selected) {
            val path = nav.stack.mapNotNull { id -> host.routes.singleOrNull { it.key == id }?.page?.title }
            ModuleHint((listOf(route.title) + path.dropLast(1)).joinToString(" / "))
            PageText(route.page.title, style = VadeDesign.typography.subtitle)
            if (route.needsSession && host.selected == null) ModuleHint("需要先打开会话。")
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
                    else key(page.digest, attempt) {
                        ActionSurface(page, route, host) { attempt++ }
                    }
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
    val ui = LocalPageUi.current
    val actions = ui.actions
    @Composable fun link(action: PageAction?, title: String = "查看", enabled: Boolean = true) {
        val available = when (action) {
            is PageAction.Navigate -> true
            is PageAction.ToolCall -> actions.canTool
            is PageAction.UiSubmit -> actions.canSend
            null -> false
        }
        ModuleLink(title, enabled && available && actions.idle) {
            when (action) {
                is PageAction.Navigate -> host.navigate(action.target)
                null -> Unit
                else -> actions.prepare(action, ui.env.copy(inputs = ui.inputs.toMap()))
            }
        }
        if (!available) when (action) {
            is PageAction.ToolCall -> ModuleHint("调用工具需打开已授权的原生会话。")
            is PageAction.UiSubmit -> ModuleHint("仅声明会话权限的页面可向当前已连接的会话发送消息。")
            else -> Unit
        }
    }
    when (part) {
        is ResolvedComponent.Button -> link(part.action, part.text, part.enabled)
        is ResolvedComponent.TextField -> GlassCard(modifier = Modifier.fillMaxWidth()) {
            val id = part.inputId
            val value = ui.inputs[id] ?: part.value
            val canEdit = part.enabled && id != null && actions.idle && (actions.canTool || actions.canSend)
            part.label?.let { PageText(it, style = VadeDesign.typography.caption) }
            BasicTextField(
                value = value,
                onValueChange = { text ->
                    if (id != null && canEdit) ui.inputs[id] = boundedModuleInput(text, part.maxLength)
                },
                enabled = canEdit,
                singleLine = !part.multiline,
                maxLines = if (part.multiline) 6 else 1,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 10.dp),
                textStyle = VadeDesign.typography.body.copy(color = VadeDesign.colors.onSurface),
                cursorBrush = SolidColor(VadeDesign.colors.primary),
                decorationBox = { field ->
                    Box {
                        if (value.isEmpty()) part.placeholder?.let { ModuleHint(it) }
                        field()
                    }
                },
            )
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
            // Wait for the next module state instead of flipping the switch optimistically.
            if (part.action != null) link(part.action, if (part.checked) "关闭" else "开启", part.enabled)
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

/** Local input values are not navigation state, drafts, history or module state. */
private class PageUi(val actions: WorkspacePageActions, val env: PageEnv, val inputs: MutableMap<String, String>)
private val LocalPageUi = compositionLocalOf<PageUi> { error("Missing module page scope") }

@Composable
private fun ActionSurface(page: ModuleDisplay.Available, route: ModuleRoute, host: ModuleHost, refresh: () -> Unit) {
    val client = host.client ?: return
    val session = host.selected.orEmpty()
    val closed by client.closedSessions.collectAsState()
    val activeHost by rememberUpdatedState(host)
    // attach is not itself a Compose State. Observe the existing client, never make a polling RPC.
    var lease by remember(client) { mutableStateOf(client.currentApprovalLease(session), referentialEqualityPolicy()) }
    var attached by remember(client) { mutableStateOf(client.attachedSession == session) }
    LaunchedEffect(client) {
        while (true) {
            lease = client.currentApprovalLease(session)
            attached = client.attachedSession == session
            delay(300)
        }
    }
    val inputs = remember(client, lease, attached, session in closed) { mutableStateMapOf<String, String>() }
    // A changed state snapshot invalidates a staged action without wiping local edits.
    key(page, client, lease, attached, session in closed) {
        val actions = remember {
            val revision = host.nav.revision
            WorkspacePageActions(client, route, session) {
                val now = activeHost
                now.current() && now.client === client && now.route == route && now.selected == host.selected &&
                    now.nav.revision == revision && now.revision == host.revision && now.error == null
            }
        }
        DisposableEffect(actions) { onDispose { actions.dispose() } }
        GuardInboundRoute { !actions.idle || inputs.isNotEmpty() }
        if (actions.busy) ModuleHint("正在等待内核回执…")
        actions.feedback?.let { ModuleHint(it) }
        val ui = remember { PageUi(actions, page.env, inputs) }
        CompositionLocalProvider(LocalPageUi provides ui) { ModuleNode(checkNotNull(page.content), host) }
        val scope = rememberCoroutineScope()
        actions.prompt?.let { prompt ->
            LaunchedEffect(prompt) {
                while (actions.valid(prompt)) delay(250)
                actions.dismiss(prompt, expired = true)
            }
            if (actions.valid(prompt)) {
                PageConfirmation(prompt, route, session, { actions.dismiss(prompt) }) { allow ->
                    scope.launch {
                        val before = actions.completed
                        actions.confirm(prompt, allow)
                        if (actions.completed != before) {
                            host.nav.note = actions.feedback
                            refresh()
                        }
                    }
                }
            }
        }
    }
}

/** The module cannot render this dialog, choose its buttons, or provide approval details. */
@Composable
private fun PageConfirmation(
    prompt: WorkspacePrompt, route: ModuleRoute, session: String, cancel: () -> Unit, respond: (Boolean) -> Unit,
) {
    val review = prompt as? WorkspacePrompt.Decision
    val details = review?.review?.details()
    if (review != null && details == null) return
    val (title, positive) = when (prompt) {
        is WorkspacePrompt.Message -> "发送到当前会话？" to "确认发送"
        is WorkspacePrompt.Tool -> "向内核请求调用工具？" to "确认调用"
        is WorkspacePrompt.Decision -> "批准本次工具调用？" to "仅批准这一次"
    }
    Dialog(onDismissRequest = cancel) {
        Column(Modifier.widthIn(max = 510.dp).fillMaxWidth().heightIn(max = 520.dp)
            .clip(RoundedCornerShape(20.dp)).background(VadeDesign.colors.surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PageText(title, style = VadeDesign.typography.subtitle)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PageText("模块：" + route.key.moduleId + "\n实例：" + route.key.instanceId +
                    "\n页面：" + route.key.pageId)
                if (review == null) PageText("会话：" + session)
                when (prompt) {
                    is WorkspacePrompt.Message -> prompt.params.content.forEachIndexed { i, part ->
                        ModuleHint("第 ${i + 1} 段")
                        PageText((part as ContentPart.TextPart).text)
                    }
                    is WorkspacePrompt.Tool -> {
                        PageText("工具：" + prompt.params.moduleId + "/" + prompt.params.tool +
                            "\n完整参数：" + prompt.params.args)
                        prompt.hint?.let { ModuleHint("模块说明：" + it) }
                    }
                    is WorkspacePrompt.Decision -> PageText(checkNotNull(details))
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModuleLink("取消", action = cancel)
                if (review != null) ModuleLink("拒绝") { respond(false) }
                ModuleLink(positive) { respond(true) }
            }
        }
    }
}
