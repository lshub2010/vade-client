package vade.android.features.secondary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.window.WindowDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import vade.android.design.components.VadeHeaderAction
import vade.ui.data.RealSessionState
import vade.ui.icon.VadeIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collect
import vade.android.design.components.VadeCard
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.android.integration.VadeConnection
import vade.android.shell.secondaryPageMotion
import vade.ui.admin.*
import vade.ui.pages.modules.CheckedNavigation
import vade.ui.navigation.GuardInboundRoute
import vade.ui.protocol.*

internal enum class Destination(val label: String) {
    Activity("活动"), Capabilities("能力"), Profile("我的"), Pair("连接到内核"),
    NativePair("设备公钥配对"), Bind("绑定管理面"), Devices("已绑定设备"), Settings("偏好设置"), About("关于与诊断"),
    Skills("技能"), Proposals("提案审核"), Memory("记忆"), Models("模型"), GlobalModel("全局默认模型"),
    Modules("模块"), Agents("子代理"), Usage("用量与预算"), Approvals("待审批"), Gallery("设计预览")
}

/** A nested route stack stays local to the selected bottom tab. Never save credentials or log data. */
@Composable
fun SecondaryScreen(
    tab: Int,
    sessionId: String?,
    connection: VadeConnection,
    modifier: Modifier = Modifier,
    recentTitle: String? = null,
    onOpenSession: ((String) -> Unit)? = null,
    openAgents: Boolean = false,
    onAgentsConsumed: () -> Unit = {},
    openApprovals: Boolean = false,
    onApprovalsConsumed: () -> Unit = {},
    openPairing: Boolean = false,
    onPairingConsumed: () -> Unit = {},
    inbox: SecondaryInbox = rememberSecondaryInbox(connection.client),
    link: CheckedNavigation? = null,
    onLinkConsumed: () -> Unit = {},
    onModuleSession: ((String) -> Unit)? = null,
    onModuleSettings: (String) -> Unit = {},
    nativePairingContent: (@Composable () -> Unit)? = null,
) {
    val home = when (tab) {
        1 -> Destination.Activity
        2 -> Destination.Capabilities
        else -> Destination.Profile
    }
    val stack = remember(home) { mutableStateListOf(home) }
    val page = stack.last()
    val previous = stack.getOrNull(stack.lastIndex - 1)
    var passiveEntry by remember(home) { mutableStateOf(false) }
    var linked by remember(home, connection.client) { mutableStateOf<CheckedNavigation.Module?>(null) }
    val go: (Destination) -> Unit = { next ->
        if (next != stack.last()) {
            passiveEntry = false
            if (next != Destination.Modules) linked = null
            val existing = stack.indexOf(next)
            if (existing < 0) stack.add(next) else while (stack.lastIndex > existing) stack.removeAt(stack.lastIndex)
        }
    }
    val back: () -> Unit = {
        if (stack.size > 1 && stack.removeAt(stack.lastIndex) == Destination.Modules) linked = null
        // A manual Back is not delivery of a pending external hint.
        passiveEntry = false
    }
    // The delivery belongs to this specific connection. It is never saved or replayed.
    LaunchedEffect(home, link) {
        if (link == null) return@LaunchedEffect
        val destination = when (link) {
            is CheckedNavigation.Module -> Destination.Modules.takeIf { home == Destination.Capabilities }
            is CheckedNavigation.Settings -> when (link.tab) {
                "appearance" -> Destination.Settings
                "about" -> Destination.About
                "models" -> Destination.Models
                else -> null
            }?.takeIf { home == Destination.Profile }
            is CheckedNavigation.Session -> null
        }
        if (destination != null && link.client === connection.client && link.current()) {
            go(home)
            linked = link as? CheckedNavigation.Module
            go(destination)
        }
        // Neither a stale link nor its successful landing may trigger automatic admin login.
        passiveEntry = true
        onLinkConsumed()
    }
    val abilityScroll = rememberScrollState()
    // Non-module subpages may own independent forms and requests not represented by chat state.
    GuardInboundRoute { stack.last() != home && stack.last() != Destination.Modules }
    // Do not compose the profile/admin landing page even transiently for a cold settings link.
    if (link != null) return
    var scopedAgents by remember(home) { mutableStateOf(false) }
    // Keep the initial scope through navigation consumption, but reset it on a normal entry.
    LaunchedEffect(inbox.requestedTask, home) {
        if (home == Destination.Activity && inbox.requestedTask != null) go(Destination.Activity)
    }
    LaunchedEffect(openAgents, home) {
        if (openAgents && home == Destination.Activity) {
            scopedAgents = sessionId != null
            go(Destination.Agents)
            onAgentsConsumed()
        }
    }
    LaunchedEffect(page) {
        if (!openAgents && page != Destination.Agents) scopedAgents = false
    }
    LaunchedEffect(openApprovals, home) {
        if (openApprovals) {
            go(if (home == Destination.Activity) Destination.Approvals else Destination.Proposals)
            onApprovalsConsumed()
        }
    }
    LaunchedEffect(openPairing, home) {
        if (openPairing) { go(Destination.Pair); onPairingConsumed() }
    }
    BackHandler(enabled = stack.size > 1, onBack = back)
    val client = connection.client
    val spacing = VadeDesign.spacing
    // Directory pages contain complete groups; labels stay closer to their own card (8dp).
    val groupGap = when (page) {
        Destination.Profile, Destination.Capabilities -> spacing.space20
        else -> spacing.space12
    }
    // A WS reconnect must not destroy a separate admin bind, a preference selection or a pairing form.
    val identity = when (page) {
        Destination.Memory, Destination.Skills, Destination.Proposals, Destination.Devices, Destination.GlobalModel -> connection.adminClient
        Destination.Activity, Destination.Agents, Destination.Approvals, Destination.Usage,
        Destination.Models, Destination.Modules -> client to sessionId
        else -> null
    }
    // Renew only on entering an admin screen. An expired access token does not mean a new binding.
    val management = when (page) {
        Destination.Profile, Destination.Bind, Destination.Capabilities, Destination.Memory,
        Destination.Skills, Destination.Proposals, Destination.Devices, Destination.GlobalModel -> connection.adminClient
        else -> null
    }
    LaunchedEffect(page, management, passiveEntry) {
        if (!passiveEntry && management != null && !management.hasToken) connection.resumeAdmin(management)
    }
    val pageModifier = modifier.secondaryPageMotion(tab, stack.lastIndex)
    key(home, page, identity, linked) {
        val scroll = if (page == Destination.Capabilities) abilityScroll else rememberScrollState()
        Column(
            pageModifier.fillMaxSize().semantics { paneTitle = page.label }.imePadding().verticalScroll(scroll)
                .padding(vade.android.shell.LocalShellPadding.current)
                .padding(horizontal = spacing.space16, vertical = spacing.space12),
            verticalArrangement = Arrangement.spacedBy(groupGap),
        ) {
            if (previous != null) {
                // Use the same handler as system back, including detail levels and in-flight bind guards.
                val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.space8)) {
                    VadeHeaderAction(VadeIcons.Back, "返回" + previous.label) {
                        if (dispatcher == null) back() else dispatcher.onBackPressed()
                    }
                    Text(page.label, Modifier.semantics { heading() },
                        style = VadeDesign.typography.title, color = VadeDesign.colors.textPrimary)
                }
            }
            if (!recentTitle.isNullOrBlank()) {
                Text("最近会话：$recentTitle", Modifier.padding(start = spacing.space4),
                    style = VadeDesign.typography.caption, color = VadeDesign.colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            when (page) {
                Destination.Profile -> Profile(connection, go, nativePairingContent != null)
                Destination.NativePair -> if (nativePairingContent != null) nativePairingContent() else NeedsConnection(connection, go)
                Destination.Pair -> PairDevice(connection)
                Destination.Bind -> BindAdmin(connection)
                Destination.Settings -> PreferencesPage(inbox)
                Destination.About -> Diagnostics(connection)
                Destination.Gallery -> if (debuggable()) vade.android.design.demo.DesignGallery() else Hint("仅调试版可见。")
                Destination.Capabilities -> CapabilityHome(connection, inbox, go)
                Destination.GlobalModel -> {
                    val admin = connection.adminClient
                    if (admin == null || !admin.hasToken) NeedsAdmin(go) else GlobalModel(admin, go)
                }
                Destination.Devices -> {
                    val admin = connection.adminClient
                    if (admin == null || !admin.hasToken) NeedsAdmin(go)
                    else Devices(admin, connection, go)
                }
                Destination.Memory, Destination.Skills, Destination.Proposals -> {
                    val admin = connection.admin
                    if (admin == null) NeedsAdmin(go) else if (page == Destination.Memory) {
                        val owner = connection.adminClient
                        key(admin, owner) {
                            Memories(admin, go) {
                                owner != null && connection.admin === admin && connection.adminClient === owner &&
                                    connection.adminOwner.state.value.client === owner
                            }
                        }
                    } else {
                        val owner = connection.adminClient
                        key(admin, owner, page) {
                            Skills(admin, page == Destination.Proposals, inbox, go) {
                                owner != null && connection.admin === admin && connection.adminClient === owner &&
                                    connection.adminOwner.state.value.client === owner
                            }
                        }
                    }
                }
                else -> if (client == null) NeedsConnection(connection, go) else when (page) {
                    Destination.Activity -> ActivityPage(client, sessionId, inbox, onOpenSession, go)
                    Destination.Agents -> Agents(client, sessionId, inbox, onOpenSession, scopedAgents, scroll)
                    Destination.Approvals -> Approvals(client, inbox, onOpenSession)
                    Destination.Usage -> Usage(client, sessionId, inbox)
                    Destination.Models -> Models(client, sessionId, go)
                    Destination.Modules -> Modules(client, sessionId, inbox, onModuleSession, onModuleSettings,
                        initial = linked?.takeIf { it.client === client && it.current() }?.key, leave = back)
                }
            }
            Spacer(Modifier.height(spacing.space24))
        }
    }
}

@Composable internal fun Section(text: String) {
    Text(text, Modifier.semantics { heading() }, style = VadeDesign.typography.subtitle, color = VadeDesign.colors.textPrimary)
}

@Composable internal fun Hint(text: String) {
    if (text.isNotBlank()) Text(text, style = VadeDesign.typography.caption, color = VadeDesign.colors.textSecondary)
}

@Composable internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    VadeCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8), content = content)
    }
}

@Composable internal fun Entry(title: String, caption: String, onClick: () -> Unit) {
    VadeCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4)) {
                Text(title, style = VadeDesign.typography.subtitle)
                if (caption.isNotBlank()) Hint(caption)
            }
            vade.ui.icon.VadeIcon(VadeIcons.ChevronRight, null, size = VadeDesign.metrics.iconSm,
                tint = VadeDesign.colors.textTertiary)
        }
    }
}

/** Keep every decision visible, even at large type. Only open-ended filters scroll sideways. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun Actions(content: @Composable () -> Unit) {
    val gap = VadeDesign.spacing.space8
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable internal fun FilterStrip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8), content = content)
}

@Composable internal fun NeedsAdmin(go: (Destination) -> Unit) {
    Panel {
        Section("需要管理权限")
        Hint(ANDROID_ADMIN_REAUTH_TEXT)
        VadeLiquidButton(primary = true, onClick = { go(Destination.Bind) }) { Text(ADMIN_BIND_ENTRY_LABEL, color = VadeDesign.colors.onAccent) }
    }
}

internal fun connectionTitle(connected: Boolean, busy: Boolean, state: RealSessionState, canRetry: Boolean): String =
    when {
        busy -> "正在连接"
        connected -> "已连接到内核"
        state is RealSessionState.Reconnecting -> "正在重连 · 第 ${state.attempt} 次"
        state == RealSessionState.Connecting -> "正在连接"
        canRetry -> "连接已断开"
        else -> "尚未连接到内核"
    }

@Composable internal fun NeedsConnection(connection: VadeConnection, go: (Destination) -> Unit) {
    val state = connection.connectionState
    val canRetry = connection.canRetryStored || connection.endpoint != null
    val waiting = connection.busy || state is RealSessionState.Reconnecting || state == RealSessionState.Connecting
    Panel {
        Section(connectionTitle(connection.connected, connection.busy, state, canRetry))
        Hint(connection.notice ?: if (waiting) "连接恢复后会自动更新。" else
            "连接后可查看任务进度、审批和会话用量。")
        if (waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!connection.busy) {
            if (canRetry && !waiting) VadeLiquidButton(primary = true, onClick = { connection.retry() }) { Text("重新连接", color = VadeDesign.colors.onAccent) }
            if (canRetry || waiting) VadeLiquidButton(onClick = { go(Destination.Pair) }) { Text("连接设置", color = VadeDesign.colors.textPrimary) }
            else VadeLiquidButton(primary = true, onClick = { go(Destination.Pair) }) { Text("配对设备", color = VadeDesign.colors.onAccent) }
        }
    }
}

// Never pass arbitrary transport exception text to the UI: it may contain an endpoint or a credential.
internal class UserIssue(val summary: String, val retry: Boolean = false, val auth: Boolean = false,
                         val readOnly: Boolean = false) : Exception(summary)

internal fun issue(t: Throwable): UserIssue = when (t) {
    is UserIssue -> t
    is TimeoutCancellationException -> UserIssue("连接超时，请检查网络后重试。", true)
    is CancellationException -> throw t
    is VadeException -> when {
        t.isMethodMissing() || t.code == "UNSUPPORTED" -> UserIssue("当前内核不支持这项功能。")
        t.code == "PROTOCOL_MISMATCH" -> UserIssue("内核返回的内容与当前版本不兼容。")
        t.code == "AUTH_FAILED" -> UserIssue("连接凭据已失效，请重新配对。")
        t.code == "MEMORY_FULL" -> UserIssue("记忆已满，请先在记忆页归档不再需要的条目。")
        t.code == "NOT_FOUND" -> UserIssue("找不到此记录，可能已被移除。", true)
        t.code == "BUDGET_EXCEEDED" -> UserIssue("用量已达到内核预算上限，请查看用量与预算。")
        t.code == "INVALID_ARGUMENT" -> UserIssue("请求参数不符合内核要求。")
        t.code == "READ_ONLY_SESSION" -> UserIssue("当前会话只读，不能执行此操作。", readOnly = true)
        t.code == "APPROVER_INVALID" -> UserIssue("当前连接不具备审批权限，请在获授权的设备上处理。")
        else -> UserIssue("请求未完成，请检查连接后重试。", true)
    }
    else -> UserIssue("无法读取数据，请检查连接。", true)
}

internal fun <T> AdminResult<T>.valueOrThrow(): T = when (this) {
    is AdminResult.Ok -> value
    AdminResult.Unauthorized -> throw UserIssue(ANDROID_ADMIN_REAUTH_TEXT, auth = true)
    AdminResult.Forbidden -> throw UserIssue("当前管理会话为只读，不能执行此操作。", readOnly = true)
    AdminResult.NotImplemented -> throw UserIssue("当前管理面不支持这项功能。")
    is AdminResult.Failure -> throw when (code) {
        "MEMORY_FULL" -> UserIssue("记忆已满，请先在记忆页归档不再需要的条目。")
        "INVALID_ARGUMENT" -> UserIssue("内核没有接受这些参数，请检查后再试。")
        else -> UserIssue("管理面请求未完成，请检查连接后重试。", true)
    }
}

@Composable internal fun FailureMessage(problem: UserIssue, go: ((Destination) -> Unit)? = null,
                                        retry: (() -> Unit)? = null) {
    Panel {
        Text(problem.summary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VadeDesign.colors.danger)
        if (problem.auth && go != null)
            VadeLiquidButton(onClick = { go(Destination.Bind) }) { Text(ADMIN_BIND_ENTRY_LABEL, color = VadeDesign.colors.textPrimary) }
        if (problem.retry && retry != null) VadeLiquidButton(onClick = retry) { Text("重试", color = VadeDesign.colors.textPrimary) }
    }
}

@Composable internal fun <T : Any> Remote(
    requestKey: Any?,
    go: ((Destination) -> Unit)? = null,
    fetch: suspend () -> T,
    retainOnRefresh: Boolean = false,
    body: @Composable (T) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    // Same-entity live updates must not dispose typed input, log polling or an in-flight mutation.
    // A changed account/filter/entity always starts fresh; never show stale actions after errors.
    var value by remember(if (retainOnRefresh) Unit else requestKey) { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<UserIssue?>(null) }
    var loading by remember { mutableStateOf(true) }
    val currentRequest by rememberUpdatedState(requestKey)
    val currentFetch by rememberUpdatedState(fetch)
    LaunchedEffect(if (retainOnRefresh) Unit else requestKey, attempt) {
        // A stream of progress events can outpace the round trip. Finish this snapshot
        // and read the newest pending revision, rather than cancelling every in-flight RPC.
        snapshotFlow { currentRequest }.conflate().collect {
            loading = true
            error = null
            try { value = currentFetch() } catch (t: Exception) {
                value = null
                error = issue(t)
            } finally { loading = false }
        }
    }
    if (loading && value == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    val failure = error
    if (failure != null) FailureMessage(failure, go) { attempt++ }
    else value?.let { body(it) }
}

@Stable internal class Mutation(private val scope: kotlinx.coroutines.CoroutineScope) {
    var working by mutableStateOf(false)
        private set
    var feedback by mutableStateOf<String?>(null)
        private set
    var failure by mutableStateOf<UserIssue?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var readOnly by mutableStateOf(false)
        private set

    fun run(block: suspend () -> String) {
        if (working || readOnly) return
        working = true
        failure = null
        feedback = null
        scope.launch {
            try {
                feedback = block()
                revision++
            } catch (t: Exception) {
                val e = issue(t)
                failure = e
                if (e.readOnly) readOnly = true
            } finally { working = false }
        }
    }
}

@Composable internal fun rememberMutation(): Mutation {
    val scope = rememberCoroutineScope()
    val operation = remember(scope) { Mutation(scope) }
    GuardInboundRoute { operation.working }
    return operation
}

@Composable internal fun Feedback(op: Mutation, go: ((Destination) -> Unit)? = null) {
    if (op.working) LinearProgressIndicator(Modifier.fillMaxWidth())
    op.feedback?.let { Hint(it) }
    op.failure?.let { FailureMessage(it, go) }
}

@Composable internal fun Confirm(title: String, message: String, action: String,
                                 dismiss: () -> Unit, accept: () -> Unit) =
    Confirm(title, message, action, dismiss, null, accept)

@Composable internal fun Confirm(title: String, message: String, action: String,
                                 dismiss: () -> Unit, decline: (() -> Unit)?, accept: () -> Unit) {
    val t = VadeDesign.tokens
    var visible by remember(title, message) { mutableStateOf(true) }
    WindowDialog(show = visible, title = title, onDismissRequest = { visible = false },
        onDismissFinished = dismiss, backgroundColor = t.colors.surfaceElevated) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(t.spacing.space16)) {
            Text(message, modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                style = t.typography.body)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                VadeLiquidTextButton(text = if (decline == null) "取消" else "拒绝", onClick = {
                    if (visible) { visible = false; decline?.invoke() }
                }, enabled = visible,
                    modifier = Modifier.weight(1f))
                VadeLiquidTextButton(text = action, enabled = visible, primary = true,
                    modifier = Modifier.weight(1f), onClick = {
                        if (visible) { visible = false; accept() }
                    })
            }
        }
    }
}
