package vade.android

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.content.Intent
import vade.ui.pages.modules.CheckedNavigation
import vade.ui.pages.modules.NavigationRequest
import vade.ui.navigation.LocalRouteSafety
import vade.ui.navigation.RouteSafety
import vade.ui.pages.profile.NotificationKind
import vade.android.features.secondary.SystemNotices
import vade.android.features.secondary.noticeActionOf
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.theme.VadeTheme
import vade.android.design.tokens.VadeDesign
import vade.android.device.NativePairingPanel
import vade.android.features.chat.AndroidChat
import vade.android.features.secondary.SecondaryRoutes
import vade.android.features.secondary.SecondaryScreen
import vade.android.features.secondary.SessionActivityPane
import vade.android.features.secondary.activityPaneSession
import vade.android.features.secondary.rememberSecondaryInbox
import vade.android.features.sessions.AndroidSessionSearch
import vade.android.features.sessions.AndroidSessions
import vade.android.features.sessions.SessionStatePanel
import vade.android.features.sessions.visibleSessionId
import vade.android.integration.VadeConnection
import vade.android.integration.rememberVadeConnection
import vade.android.shell.LocalCloseSessionDrawer
import vade.android.shell.VadeShell
import vade.ui.app.SkinPreferenceBackend
import vade.android.design.theme.PhoneAppearance
import vade.android.design.theme.LocalPhoneAppearance
import vade.ui.data.AndroidSourceEnv
import vade.ui.data.PairingStoreContext
import vade.ui.data.RealSessionState
import vade.ui.pages.sessions.SessionsState
import vade.ui.platform.Preferences
import vade.ui.platform.VadePreferenceContext
import vade.ui.protocol.ApprovalNotice

/** Launcher for the independent Android UI. The previous launcher remains intact as a fallback. */
class AndroidRewriteActivity : ComponentActivity() {
    private var noticeAction by mutableStateOf<String?>(null)
    private var request by mutableStateOf<NavigationRequest?>(null)
    override fun onNewIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            super.onNewIntent(Intent(Intent.ACTION_VIEW))
            request = intent.navigationRequest(cold = false)
        } else {
            super.onNewIntent(intent)
            noticeActionOf(intent.action)?.let { request = null; noticeAction = it }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        VadePreferenceContext.install(applicationContext)
        PairingStoreContext.install(applicationContext)
        noticeAction = noticeActionOf(intent?.action)
        AndroidSourceEnv.intentExtras = null
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.let { delivered ->
            if (savedInstanceState == null) request = delivered.navigationRequest(cold = true)
            setIntent(Intent(Intent.ACTION_MAIN))
        }
        super.onCreate(savedInstanceState)
        systemBars(
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        )
        setContent {
            val pending = noticeAction
            VadeAndroidApp(onDarkChanged = ::systemBars, action = pending, request = request,
                moduleSession = { request = NavigationRequest.session(it) },
                moduleSettings = { request = NavigationRequest.settings(it) }, consume = {
                    if (noticeAction != pending) false else {
                        noticeAction = null
                        if (intent?.action == pending) intent?.action = null
                        true
                    }
                })
        }
    }

    private fun systemBars(dark: Boolean) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
        else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}

@Composable
private fun VadeAndroidApp(
    onDarkChanged: (Boolean) -> Unit, action: String?, request: NavigationRequest?,
    moduleSession: (String) -> Unit, moduleSettings: (String) -> Unit, consume: () -> Boolean,
) {
    val connection = rememberVadeConnection()
    val phone = remember { PhoneAppearance(SkinPreferenceBackend) }
    val appearance = phone.state
    val dark = appearance.dark(isSystemInDarkTheme())
    LaunchedEffect(dark) { onDarkChanged(dark) }

    var route by rememberSaveable { mutableIntStateOf(0) }
    val secondaryRoutes = remember(route) { SecondaryRoutes(route) }
    val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTitle by rememberSaveable { mutableStateOf("") }
    var recentSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedEndpoint by rememberSaveable { mutableStateOf<String?>(null) }
    val workspace = connection.workspace
    var searching by remember(workspace) { mutableStateOf(false) }
    var openPairing by rememberSaveable { mutableStateOf(false) }
    var openReview by rememberSaveable { mutableStateOf(false) }
    var openAgents by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }
    val activeClient = connection.client
    val inbox = rememberSecondaryInbox(activeClient)
    val routeSafety = remember { RouteSafety() }

    var sessionOwner by remember { mutableStateOf(workspace) }
    val currentId = visibleSessionId(selectedId, selectedEndpoint, connection.endpoint)
        ?.takeIf { sessionOwner === workspace }
    val contextualId = visibleSessionId(recentSessionId, selectedEndpoint, connection.endpoint)
        ?.takeIf { sessionOwner === workspace }
    // Follow server renames (including generated titles), not a stale label captured at tap time.
    val sessionRows = connection.sources?.sessions?.sessions?.collectAsState()?.value
    val liveTitle = (sessionRows as? SessionsState.Loaded)?.groups?.asSequence()
        ?.flatMap { it.sessions.asSequence() }?.firstOrNull { it.id == contextualId }?.title
        ?.takeIf(String::isNotBlank) ?: selectedTitle
    val budgetNotice = inbox.budgetNotice
    LaunchedEffect(inbox, budgetNotice) {
        budgetNotice?.let { notices.showSnackbar(it.label) }
    }
    LaunchedEffect(connection.endpoint, workspace) {
        if (sessionOwner !== workspace || connection.endpoint != null && selectedEndpoint != connection.endpoint) {
            sessionOwner = workspace
            selectedId = null
            recentSessionId = null
            selectedTitle = ""
        }
    }
    fun openSession(id: String, title: String = "会话") {
        workspace.returnToSearch = false
        workspace.match = null
        sessionOwner = connection.workspace
        selectedEndpoint = connection.endpoint
        selectedId = id
        recentSessionId = id
        selectedTitle = title
        route = 0
        searching = false
    }

    fun pair() {
        selectedId = null
        searching = false
        route = 3
        openPairing = true
    }

    fun newSession() {
        val sources = connection.sources
        if (sources == null || !connection.connected) { pair(); return }
        if (creating) return
        creating = true
        scope.launch {
            try {
                val id = sources.session.createSession()
                if (id.isNotBlank() && connection.sources === sources) {
                    openSession(id, "新会话")
                    sources.sessions.refresh()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notices.showSnackbar("无法创建会话。请检查与 Vade 的连接后重试。")
            } finally {
                creating = false
            }
        }
    }

    var secondaryLink by remember(workspace) { mutableStateOf<CheckedNavigation?>(null) }
    AndroidNavigation(request, connection,
        origin = { listOf(route, currentId, secondaryLink) },
        blocked = {
            action != null || searching || openPairing || openReview || openAgents || creating ||
                route == 3 || routeSafety.blocked ||
                currentId?.let { connection.conversations.hasPending(it) } == true
        },
        reject = { label -> scope.launch { notices.showSnackbar(label) } },
        open = { target ->
            secondaryLink = null
            if (target is CheckedNavigation.Session) {
                openSession(target.row.id, target.row.title)
            } else {
                selectedId = null
                secondaryLink = target
                route = if (target is CheckedNavigation.Module) 2 else 3
            }
        },
    )
    SystemNotices(connection, inbox, action, consume, unavailable = { label ->
        scope.launch { notices.showSnackbar(label) }
    }) { event ->
        searching = false
        openReview = false
        openAgents = false
        openPairing = false
        selectedId = null
        workspace.beginSearch()
        when {
            event.task != null -> { inbox.requestedTask = event.task; route = 1 }
            event.kind == NotificationKind.Approval -> { route = 1; openReview = true }
            event.kind == NotificationKind.SkillProposal -> { route = 2; openReview = true }
            event.session != null -> openSession(event.session)
        }
    }
    CompositionLocalProvider(LocalRouteSafety provides routeSafety, LocalPhoneAppearance provides phone) {
    VadeTheme(darkTheme = dark, appearance = appearance) {
        Box(Modifier.fillMaxSize()) {
            val showBadges = Preferences.read("android.UnreadBadges") != "off"
            val paneSession = activityPaneSession(route, searching, currentId, activeClient != null)
            val activityPane: (@Composable () -> Unit)? =
                if (paneSession == null || activeClient == null) null
                else ({ SessionActivityPane(activeClient, paneSession, inbox) })
            VadeShell(
                selected = route,
                onSelect = { destination ->
                    if (route == 0 && destination != 0) {
                        selectedId = null
                        workspace.beginSearch()
                        searching = false
                    }
                    route = destination
                    if (destination == 1) inbox.readActivity()
                },
                title = if (route == 0) {
                    if (currentId == null) "会话" else liveTitle.ifBlank { "未命名会话" }
                } else secondaryRoutes.page.label,
                // Use the platform dispatcher on nested pages: open forms and modals have
                // first right of refusal, exactly as with the physical Back button.
                onNestedBack = if (route != 0 && secondaryRoutes.canBack && backDispatcher != null)
                    ({ backDispatcher.onBackPressed() }) else null,
                onBack = if (route == 0 && currentId != null) ({
                    selectedId = null
                    searching = workspace.returnToSearch
                    workspace.returnToSearch = false
                    workspace.match = null
                }) else null,
                onSearch = if (route == 0 && connection.connected) ({ workspace.beginSearch(); searching = true }) else null,
                onNew = if (route == 0 && !creating) ({ newSession() }) else null,
                activityCount = if (showBadges) inbox.activityCount else 0,
                proposalCount = if (showBadges) inbox.proposalCount else 0,
                approvalCount = inbox.approvalNoticeCount,
                approvalBanner = {
                    // A muted badge must not silence a live request in another session.
                    if (connection.connected && !searching && inbox.approvals.isNotEmpty()) {
                        ApprovalBanner(inbox.approvals, currentId.takeIf { route == 0 }, connection) {
                            openSession(it)
                        }
                    }
                },
                onApprovals = {
                    route = 1
                    selectedId = null
                    openAgents = false
                    openReview = true
                },
                onProposals = {
                    route = 2
                    selectedId = null
                    openReview = true
                },
                connected = connection.connected,
                connectionLabel = when (val state = connection.connectionState) {
                    RealSessionState.Connected -> if (connection.connected) "已连接" else "连接已变更"
                    RealSessionState.Connecting -> "正在连接"
                    is RealSessionState.Reconnecting -> "正在重连 · 第 ${state.attempt} 次"
                    RealSessionState.Disconnected -> if (connection.busy) "正在准备连接" else "未连接"
                },
                sidePane = activityPane,
                sidePaneOwner = inbox,
                listPane = {
                    val closeDrawer = LocalCloseSessionDrawer.current
                    AndroidSessions(
                        connection, currentId, { id, title ->
                            closeDrawer()
                            openSession(id, title)
                        }, ::newSession, ::pair,
                        onDeleted = { deleted ->
                            if (selectedId == deleted) selectedId = null
                            if (recentSessionId == deleted) recentSessionId = null
                        },
                    )
                },
                detailOpen = route == 0 && currentId != null,
                detailKey = currentId,
                barStyle = phone.navigationBar,
            ) {
                if (route == 0) {
                    if (currentId != null && connection.sources != null) {
                        AndroidChat(sessionId = currentId, connection = connection, modifier = Modifier.fillMaxSize(),
                            sessionIsCurrent = {
                                route == 0 && !searching && sessionOwner === connection.workspace &&
                                    visibleSessionId(selectedId, selectedEndpoint, connection.endpoint) == currentId
                            },
                            onOpenAgents = {
                                recentSessionId = currentId
                                selectedId = null
                                openAgents = true
                                route = 1
                            })
                    } else {
                        SessionStatePanel(
                            if (connection.connected) "打开一段会话" else "连接你的 Vade",
                            if (connection.connected) "从列表继续，或新建会话。" else "配对后即可访问后端。",
                            if (connection.connected) "新建会话" else "配对",
                            if (connection.connected) ::newSession else ::pair,
                        )
                    }
                } else {
                    SecondaryScreen(
                        tab = route,
                        routes = secondaryRoutes,
                        sessionId = contextualId,
                        recentTitle = liveTitle.takeIf { route in 1..2 && contextualId != null },
                        connection = connection,
                        modifier = Modifier.fillMaxSize(),
                        onOpenSession = { openSession(it) },
                        openAgents = openAgents,
                        onAgentsConsumed = { openAgents = false },
                        link = secondaryLink,
                        onLinkConsumed = { secondaryLink = null },
                        onModuleSession = moduleSession,
                        onModuleSettings = moduleSettings,
                        openApprovals = openReview,
                        onApprovalsConsumed = { openReview = false },
                        openPairing = openPairing,
                        onPairingConsumed = { openPairing = false },
                        inbox = inbox,
                        nativePairingContent = if (connection.devicePairingAvailable) {
                            {
                                NativePairingPanel(
                                    publicKey = connection.devicePublicKey,
                                    fingerprint = connection.deviceFingerprint,
                                    busy = connection.busy,
                                    connectedWithDeviceKey = connection.usingDeviceKey,
                                    notice = connection.notice,
                                    prepareKey = connection::prepareDeviceKey,
                                    connect = connection::pairDevice,
                                )
                            }
                        } else null,
                    )
                }
            }
            SnackbarHost(state = notices, modifier = Modifier.align(Alignment.TopCenter))
        }
        if (searching) {
            AndroidSessionSearch(
                connection.client, workspace, (sessionRows as? SessionsState.Loaded)?.groups.orEmpty(),
                dismiss = { searching = false; workspace.beginSearch() },
                open = { hit ->
                    openSession(hit.sessionId, hit.title?.takeIf(String::isNotBlank) ?: "未命名会话")
                    workspace.visit(hit)
                },
            )
        }
    }
    }
}

/** Navigation only. Approve/deny and the parameters stay in the live transcript. */
@Composable
private fun ApprovalBanner(
    reviews: List<ApprovalNotice>, activeSession: String?, connection: VadeConnection, openSession: (String) -> Unit,
) {
    var now by remember(reviews) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(reviews) {
        while (reviews.any { !it.expired(now) }) {
            kotlinx.coroutines.delay(500)
            now = System.currentTimeMillis()
        }
    }
    val row = visibleApproval(reviews, activeSession, now) ?: return
    val seconds = row.seconds(now)
    val spacing = VadeDesign.spacing
    VadeLiquidTextButton(
        text = if (seconds > 0) "待审批 · ${seconds} 秒 · 查看会话" else "已过期 · 等待内核确认",
        enabled = seconds > 0,
        onClick = {
            if (row.canOpen(connection.client?.approvalNotices?.value.orEmpty(), System.currentTimeMillis())) {
                openSession(row.sessionId)
            }
        },
        modifier = Modifier.padding(horizontal = spacing.space16, vertical = spacing.space4),
    )
}

internal fun visibleApproval(reviews: List<ApprovalNotice>, activeSession: String?, now: Long): ApprovalNotice? {
    val elsewhere = reviews.filterNot { it.sessionId == activeSession }
    return elsewhere.firstOrNull { !it.expired(now) } ?: elsewhere.firstOrNull()
}

internal fun ApprovalNotice.canOpen(current: List<ApprovalNotice>, now: Long): Boolean =
    current.any { it === this } && !expired(now)
