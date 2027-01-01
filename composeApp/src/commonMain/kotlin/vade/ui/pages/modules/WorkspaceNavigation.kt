package vade.ui.pages.modules

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.app.*
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassCard
import vade.ui.navigation.RouteAttempt
import vade.ui.navigation.externallyRoutableSetting
import vade.ui.pages.PageText
import vade.ui.pages.real.RealSources

/** Own the delivery above the docking/layout branches, not above the authentication boundary. */
@Composable
internal fun BoxScope.WorkspaceNavigation(
    request: NavigationRequest?, sources: RealSources?, host: ModuleHost?,
    state: AppNavState, layout: ShellLayout, dock: DesktopDockState?,
    allowSession: (String) -> Boolean = { true },
    blocked: () -> Boolean, pending: (String) -> Boolean, focus: () -> Unit,
) {
    var warning by remember(request, sources) { mutableStateOf<String?>(null) }
    val currentHost by rememberUpdatedState(host)
    val currentLayout by rememberUpdatedState(layout)
    val allowed by rememberUpdatedState(allowSession)
    val busy by rememberUpdatedState(blocked)
    val queued by rememberUpdatedState(pending)
    val restoreFocus by rememberUpdatedState(focus)
    LaunchedEffect(request, sources) {
        if (request == null || !request.pending) return@LaunchedEffect
        val attempt = RouteAttempt(
            origin = { listOf(state.selectedItemId, state.selectedTab, state.detailOpen,
                dock?.selected, dock?.maximized, dock?.layout, currentHost?.nav, currentHost?.nav?.stack) },
            blocked = { busy() || state.selectedItemId?.let { queued(it) } == true },
            pending = { queued(it) },
        )
        if (!attempt.check()) {
            request.discard()
            warning = "请先处理当前输入、待发消息或操作，再重新打开链接。"
            return@LaunchedEffect
        }
        val destination = request.resolve(sources, host?.wide == true)
        val owner = destination?.client
        val active = if (owner == null) null else withTimeoutOrNull(1_000) {
            snapshotFlow { currentHost }.first { it?.client === owner }
        }
        if (destination == null || active == null) {
            warning = "无法在当前连接打开此链接，请从现有列表进入。"
            return@LaunchedEffect
        }
        if (destination is CheckedNavigation.Settings &&
            !externallyRoutableSetting(destination.tab, android = false)) {
            warning = "当前工作区不支持通过链接进入这个设置页。"
            return@LaunchedEffect
        }
        val sessionId = (destination as? CheckedNavigation.Session)?.row?.id
        if (sessionId != null && !allowed(sessionId)) {
            warning = "当前工作区未载入该会话。请切换到共享会话后重新打开链接。"
            return@LaunchedEffect
        }
        val pane = when (destination) {
            is CheckedNavigation.Session -> DockPane.Chat
            is CheckedNavigation.Settings -> DockPane.Settings
            is CheckedNavigation.Module -> DockPane.Context
        }
        fun dockReady() = dock == null || pane in dock.layout.visible
        if (!dockReady()) {
            warning = "此面板未启用。请从工作台手动开启后，再打开链接。"
            return@LaunchedEffect
        }
        var opened = false
        attempt.apply(sessionId, live = {
            dockReady() && destination.current() && active.current() && currentHost?.client === owner &&
                (sessionId == null || sources?.sessions?.sessions?.value?.visibleLinkSession(sessionId) != null)
        }) {
            if (dock != null && !dock.focusConfigured(pane)) return@apply
            opened = true
            val nav = active.nav
            restoreFocus()
            nav.clear()
            when (destination) {
                is CheckedNavigation.Session -> {
                    state.closePanel()
                    state.openLinkedSession(destination.row.id)
                }
                is CheckedNavigation.Settings -> {
                    state.closePanel()
                    nav.settings = destination.tab
                    if (dock == null) state.selectTab(3, currentLayout)
                }
                is CheckedNavigation.Module -> {
                    nav.linked = destination
                    nav.revision++ // re-resolve the full instance key in a freshly read catalog
                    nav.stack = listOf(destination.key)
                    when {
                        dock != null -> Unit // configured pane was focused above; do not alter dock layout
                        !active.wide -> state.selectTab(2, currentLayout)
                        !state.rightPanelOpen -> state.togglePanel()
                    }
                }
            }
        }
        if (!opened) warning = "当前内容或连接已变化，未跳转。请处理后重新打开链接。"
    }
    warning?.let { message ->
        // Inline/nonmodal so a declined link does not steal focus from an IME or form.
        Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            GlassCard(Modifier.widthIn(max = 400.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PageText(message)
                    GlassButton(onClick = { warning = null }) { PageText("知道了") }
                }
            }
        }
    }
}
