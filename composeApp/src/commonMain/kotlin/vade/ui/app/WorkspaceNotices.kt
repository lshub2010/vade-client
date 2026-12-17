package vade.ui.app

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.pages.PageTextButton
import vade.ui.pages.profile.NotificationKind
import vade.ui.pages.profile.NotificationPrefs
import vade.ui.protocol.*

internal enum class SystemDelivery { Unsupported, NeedsGesture, Blocked, Available }

/** Platform adapters receive only fixed, local strings. No owner, task IDs, arguments or result text. */
internal interface WorkspaceBell {
    fun status(): SystemDelivery
    fun ask(done: (SystemDelivery) -> Unit)
    fun notify(title: String, body: String, activate: () -> Unit)
    fun dismiss()
}

internal val LocalWorkspaceBell = staticCompositionLocalOf<WorkspaceBell?> { null }
internal val LocalWorkspaceNotices = staticCompositionLocalOf<WorkspaceNotices?> { null }
internal const val SYSTEM_NOTICE_PREF = "vade.notifications.v1.system"

internal class SafeNotice(val kind: NotificationKind, val session: String? = null, val task: String? = null) {
    val body get() = when (kind) {
        NotificationKind.TaskDone -> "任务已结束，打开活动页查看结果。"
        NotificationKind.SkillProposal -> "有新的技能提案待审核。"
        NotificationKind.Approval -> "有操作需要在会话中确认。"
        NotificationKind.Failure -> "有一轮会话未能完成，打开会话查看。"
    }
    override fun toString() = "SafeNotice($kind)"
}

internal class TaskJump(val id: String)
internal class TaskHint(val state: TaskState, val forced: Boolean, val code: String?)

/**
 * One paired workspace lifetime, including reconnects, never persisted.
 * Accept event IDs only as lookup hints. The detail row always comes from task/list.
 */
internal class WorkspaceNotices {
    val usage = WorkspaceUsage()
    private val seen = LinkedHashSet<String>()
    private val hints = mutableStateMapOf<String, TaskHint>()
    private val hintOrder = ArrayDeque<String>()
    private val pending = mutableStateListOf<String>()
    private val skillHints = mutableStateMapOf<String, Int>()

    // A data-plane hint is not an admin grant. It only lights the badge and never triggers
    // activity against another origin. A successful explicit list load can acknowledge it.
    val skillCount: Int get() = skillHints.size
    fun skillCheckpoint(): Map<String, Int> = skillHints.toMap()
    fun acknowledgeSkills(snapshot: Map<String, Int>) {
        snapshot.forEach { (name, revision) -> if (skillHints[name] == revision) skillHints.remove(name) }
    }
    private var disposed = false

    var jump by mutableStateOf<TaskJump?>(null)
        private set
    val count: Int get() = pending.size

    fun record(event: VadeEvent): SafeNotice? {
        if (disposed) return null
        usage.record(event)
        fun accept(prefix: String, id: String): Boolean {
            if (id.isBlank() || id.length > 256 || !seen.add("$prefix:$id")) return false
            if (seen.size > 2048) seen.remove(seen.first())
            return true
        }
        val session = event.sessionId?.takeIf { it.isNotBlank() && it.length <= 256 }
        return when (event) {
            is TaskFinished -> {
                val p = event.payload
                if (p.stateEnum !in setOf(TaskState.FAILED, TaskState.CANCELLED, TaskState.COMPLETED) ||
                    !accept("task", p.taskId)) return null
                if (pending.size == 50) pending.removeAt(0)
                pending.add(p.taskId)
                if (hintOrder.size == 200) hints.remove(hintOrder.removeFirst())
                hintOrder.addLast(p.taskId)
                hints[p.taskId] = TaskHint(p.stateEnum, p.forced == true,
                    p.code?.takeIf { it.matches(Regex("[A-Z][A-Z_0-9]{0,63}")) })
                SafeNotice(NotificationKind.TaskDone, task = p.taskId)
            }
            is TurnApprovalRequired -> if (session != null && accept("approval", event.payload.requestId))
                SafeNotice(NotificationKind.Approval, session) else null
            is TurnFailed -> if (session != null && accept("failure", event.payload.turnId))
                SafeNotice(NotificationKind.Failure, session) else null
            is SkillProposed -> {
                val p = event.payload
                if (p.origin != "proposal" || p.status != "pending" || p.name.isBlank() ||
                    p.name.length > 255 || p.revision < 0 || p.revision <= (skillHints[p.name] ?: -1) ||
                    !accept("skill", "${p.name}:${p.revision}")) return null
                if (p.name !in skillHints && skillHints.size >= 50) skillHints.remove(skillHints.keys.first())
                skillHints[p.name] = p.revision
                SafeNotice(NotificationKind.SkillProposal)
            }
            else -> null
        }
    }

    fun hint(id: String): TaskHint? = hints[id]

    fun request(id: String? = pending.lastOrNull()): Boolean {
        if (disposed || id == null || id !in hints) return false
        jump = TaskJump(id)
        return true
    }

    fun resolved(request: TaskJump) {
        if (jump !== request) return
        pending.remove(request.id)
        jump = null
    }

    fun read(id: String) { pending.remove(id) }

    fun dispose() {
        disposed = true
        usage.clear()
        seen.clear()
        hints.clear()
        hintOrder.clear()
        pending.clear()
        skillHints.clear()
        jump = null
    }
}

@Composable
internal fun ObserveWorkspaceNotices(
    session: RealSessionSource, prefs: NotificationPrefs, inbox: WorkspaceNotices,
    onOpen: (SafeNotice) -> Unit,
) {
    val bell = LocalWorkspaceBell.current
    val foreground by rememberUpdatedState(LocalWindowInfo.current.isWindowFocused)
    val open by rememberUpdatedState(onOpen)
    val scope = rememberCoroutineScope()
    DisposableEffect(inbox) {
        onDispose {
            inbox.dispose()
            bell?.dismiss()
        }
    }
    LaunchedEffect(session, inbox, prefs, bell) {
        session.state.collectLatest { state ->
            val owner = session.client
            if (state !is RealSessionState.Connected || owner == null) {
                // Reconnecting the same client preserves notices; explicit disconnect does not
                // carry a previous identity's counters into a new client.
                if (state is RealSessionState.Disconnected || owner == null) inbox.usage.clear()
                bell?.dismiss()
                return@collectLatest
            }
            fun current() = session.client === owner && session.state.value is RealSessionState.Connected
            owner.allEvents.collect { event ->
                if (!current()) return@collect
                val alert = inbox.record(event) ?: return@collect
                // Approval cards and task badges remain available even if OS delivery is off or denied.
                if (foreground || bell == null || !prefs.isEnabled(alert.kind) ||
                    SkinPreferenceBackend.read(SYSTEM_NOTICE_PREF) != "on") return@collect
                try {
                    if (bell.status() == SystemDelivery.Available) bell.notify("Vade", alert.body) {
                        scope.launch { if (current()) open(alert) }
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* Unavailable OS delivery never interrupts the in-app path. */ }
            }
        }
    }
}

@Composable
internal fun taskTabLabel(tab: AppTab): String {
    if (tab.id != "activity") return tab.title
    val count = LocalWorkspaceNotices.current?.count ?: 0
    return if (count > 0) "${tab.title} $count" else tab.title
}

@Composable
internal fun TaskCompletionBadge(onOpen: () -> Unit) {
    val inbox = LocalWorkspaceNotices.current ?: return
    if (inbox.count == 0) return
    PageTextButton("已结束 ${inbox.count}", { if (inbox.request()) onOpen() })
}

/** The only permission entry. Denial, dismissal or unsupported hosts always leave the badge available. */
@Composable
internal fun WorkspaceSystemNoticeOption() {
    val bell = LocalWorkspaceBell.current ?: return
    if (LocalWorkspaceNotices.current == null) return
    var status by remember(bell) { mutableStateOf(bell.status()) }
    var enabled by remember(bell) { mutableStateOf(SkinPreferenceBackend.read(SYSTEM_NOTICE_PREF) == "on") }
    var asking by remember(bell) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, bell) { if (focused) status = bell.status() }
    val caption = when {
        asking -> "请在系统或浏览器中选择"
        enabled -> "关闭系统通知"
        status == SystemDelivery.Available -> "启用系统通知"
        status == SystemDelivery.NeedsGesture -> "请求浏览器通知权限"
        status == SystemDelivery.Blocked -> "通知权限被拒绝，请在浏览器设置中更改"
        else -> "此环境不支持系统通知"
    }
    PageTextButton(caption, {
        if (enabled) {
            SkinPreferenceBackend.write(SYSTEM_NOTICE_PREF, "off")
            enabled = false
            bell.dismiss()
        } else if (!asking) {
            asking = true
            bell.ask { result ->
                scope.launch {
                    status = result
                    asking = false
                    if (result == SystemDelivery.Available) {
                        SkinPreferenceBackend.write(SYSTEM_NOTICE_PREF, "on")
                        enabled = SkinPreferenceBackend.read(SYSTEM_NOTICE_PREF) == "on"
                    }
                }
            }
        }
    }, enabled = !asking && (enabled || status == SystemDelivery.Available || status == SystemDelivery.NeedsGesture))
}

/** Only metadata crosses tabs. In particular a browser can navigate but cannot decide. */
@Composable
internal fun WorkspaceApprovalReminder(
    session: RealSessionSource,
    shown: String?,
    modifier: androidx.compose.ui.Modifier,
    onReview: (String) -> Unit,
) {
    val client = session.client ?: return
    val notices by client.approvalNotices.collectAsState()
    val unseen = notices.filterNot { it.sessionId == shown }
    if (unseen.isEmpty()) return
    var now by remember(client, unseen) { mutableLongStateOf(vade.ui.data.epochNowMs()) }
    LaunchedEffect(client, unseen) {
        while (unseen.any { !it.expired(now) }) {
            kotlinx.coroutines.delay(500)
            now = vade.ui.data.epochNowMs()
        }
    }
    val row = unseen.firstOrNull { !it.expired(now) } ?: unseen.first()
    val seconds = row.seconds(now)
    PageTextButton(
        label = if (seconds > 0) "待审批 · ${seconds} 秒 · 查看会话" else "已过期 · 等待内核确认",
        modifier = modifier,
        enabled = seconds > 0,
        onClick = {
            if (client === session.client && session.state.value is RealSessionState.Connected &&
                row in client.approvalNotices.value && !row.expired(vade.ui.data.epochNowMs())) {
                onReview(row.sessionId)
            }
        },
    )
}
