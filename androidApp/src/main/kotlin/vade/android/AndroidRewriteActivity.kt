package vade.android

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.content.Intent
import vade.ui.pages.profile.NotificationKind
import vade.android.features.secondary.SystemNotices
import vade.android.features.secondary.noticeActionOf
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.android.design.theme.VadeTheme
import vade.android.device.NativePairingPanel
import vade.android.features.chat.AndroidChat
import vade.android.features.secondary.SecondaryScreen
import vade.android.features.secondary.rememberSecondaryInbox
import vade.android.features.sessions.AndroidSessionSearch
import vade.android.features.sessions.AndroidSessions
import vade.android.features.sessions.SessionStatePanel
import vade.android.features.sessions.visibleSessionId
import vade.android.integration.rememberVadeConnection
import vade.android.shell.LocalCloseSessionDrawer
import vade.android.shell.VadeShell
import vade.android.shell.VadeBarStyle
import vade.ui.data.AndroidSourceEnv
import vade.ui.data.PairingStoreContext
import vade.ui.data.RealSessionState
import vade.ui.pages.sessions.SessionsState
import vade.ui.platform.Preferences
import vade.ui.platform.VadePreferenceContext

/** Launcher for the independent Android UI. The previous launcher remains intact as a fallback. */
class AndroidRewriteActivity : ComponentActivity() {
    private var noticeAction by mutableStateOf<String?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        noticeActionOf(intent.action)?.let { noticeAction = it }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        VadePreferenceContext.install(applicationContext)
        PairingStoreContext.install(applicationContext)
        noticeAction = noticeActionOf(intent?.action)
        AndroidSourceEnv.intentExtras = if (noticeAction == null) intent?.extras else null
        super.onCreate(savedInstanceState)
        systemBars(
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        )
        setContent {
            val pending = noticeAction
            VadeAndroidApp(onDarkChanged = ::systemBars, action = pending, consume = {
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
private fun VadeAndroidApp(onDarkChanged: (Boolean) -> Unit, action: String?, consume: () -> Boolean) {
    val connection = rememberVadeConnection()
    var themeMode by rememberSaveable { mutableStateOf(Preferences.read("android.theme") ?: "system") }
    var barStyle by rememberSaveable { mutableStateOf(Preferences.read("android.barStyle") ?: "floatingBlur") }
    val dark = when (themeMode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    LaunchedEffect(dark) { onDarkChanged(dark) }

    var route by rememberSaveable { mutableIntStateOf(0) }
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
    val inbox = rememberSecondaryInbox(connection.client)

    val currentId = visibleSessionId(selectedId, selectedEndpoint, connection.endpoint)
    val contextualId = visibleSessionId(recentSessionId, selectedEndpoint, connection.endpoint)
    // Follow server renames (including generated titles), not a stale label captured at tap time.
    val sessionRows = connection.sources?.sessions?.sessions?.collectAsState()?.value
    val liveTitle = (sessionRows as? SessionsState.Loaded)?.groups?.asSequence()
        ?.flatMap { it.sessions.asSequence() }?.firstOrNull { it.id == contextualId }?.title
        ?.takeIf(String::isNotBlank) ?: selectedTitle
    val budgetNotice = inbox.budgetNotice
    LaunchedEffect(inbox, budgetNotice) {
        budgetNotice?.let { notices.showSnackbar(it.label) }
    }
    LaunchedEffect(connection.endpoint) {
        if (connection.endpoint != null && selectedEndpoint != connection.endpoint) {
            selectedId = null
            recentSessionId = null
            selectedTitle = ""
        }
    }
    fun openSession(id: String, title: String = "会话") {
        workspace.returnToSearch = false
        workspace.match = null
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
    VadeTheme(darkTheme = dark) {
        Box(Modifier.fillMaxSize()) {
            val title = when (route) {
                0 -> if (currentId != null) liveTitle else "会话"
                1 -> "活动"
                2 -> "能力"
                else -> "我的"
            }
            val showBadges = Preferences.read("android.UnreadBadges") != "off"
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
                title = title,
                subtitle = if (route in 1..2 && contextualId != null) "最近会话：$liveTitle" else null,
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
                barStyle = when (barStyle) {
                    "fixed" -> VadeBarStyle.Fixed
                    "floating" -> VadeBarStyle.Floating
                    else -> VadeBarStyle.FloatingBlur
                },
            ) {
                if (route == 0) {
                    if (currentId != null && connection.sources != null) {
                        AndroidChat(sessionId = currentId, connection = connection, modifier = Modifier.fillMaxSize(),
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
                        sessionId = contextualId,
                        connection = connection,
                        modifier = Modifier.fillMaxSize(),
                        onOpenSession = { openSession(it) },
                        onTheme = { mode ->
                            themeMode = mode
                            Preferences.write("android.theme", mode)
                        },
                        onBarStyle = { mode ->
                            barStyle = mode
                            Preferences.write("android.barStyle", mode)
                        },
                        openAgents = openAgents,
                        onAgentsConsumed = { openAgents = false },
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
