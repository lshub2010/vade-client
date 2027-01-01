package vade.android.features.secondary

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.filter
import vade.android.integration.VadeConnection
import vade.ui.data.PairingRuntime
import vade.ui.data.PairingRuntimeState
import java.util.UUID
import top.yukonga.miuix.kmp.basic.Text
import vade.android.AndroidRewriteActivity
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.glass.VadeSwitchRow
import vade.android.design.tokens.VadeDesign
import vade.ui.pages.profile.NotificationKind
import vade.ui.platform.Preferences
import vade.ui.protocol.*

internal data class TaskSelection(val taskId: String, val sessionId: String?, val terminal: String? = null)

internal data class EventNotice(
    val identity: String,
    val kind: NotificationKind,
    val title: String,
    val task: TaskSelection? = null,
    val session: String? = null,
    val deadline: Long? = null,
)

internal fun eventNotice(event: VadeEvent, now: Long): EventNotice? = when (event) {
    is TurnApprovalRequired -> event.payload.takeIf { it.expiresAt > now }?.let {
        EventNotice("approval:${it.requestId}", NotificationKind.Approval,
            "有一项操作等待审批", deadline = it.expiresAt)
    }
    is SkillProposed -> event.payload.takeIf { it.status == "pending" }?.let {
        EventNotice("proposal:${it.name}:${it.revision}", NotificationKind.SkillProposal, "有一条技能提案待审核")
    }
    is TaskFinished -> TaskSelection(event.payload.taskId, event.sessionId, event.payload.state).finishedNotice()
    is TurnFailed -> event.sessionId?.takeIf { it.isNotBlank() }?.let {
        EventNotice("turn:$it:${event.payload.turnId}", NotificationKind.Failure, "有一条回复生成失败", session = it)
    }
    else -> null
}

/** One pairing only. External intents can never supply a session, task, tool or approval ID. */
internal class NoticeTickets {
    private val seen = linkedSetOf<String>()
    private val tickets = linkedMapOf<String, EventNotice>()

    fun issue(notice: EventNotice): String? {
        if (!seen.add(notice.identity)) return null
        while (seen.size > 200) seen.remove(seen.first())
        val ticket = UUID.randomUUID().toString()
        tickets[ticket] = notice
        return ticket
    }

    fun use(ticket: String, now: Long): EventNotice? =
        tickets.remove(ticket)?.takeIf { it.deadline == null || it.deadline > now }

    fun removeWhere(test: (EventNotice) -> Boolean): List<String> {
        val ids = tickets.filterValues(test).keys.toMutableList()
        ids.forEach(tickets::remove)
        while (tickets.size > 40) {
            val oldest = tickets.keys.first()
            tickets.remove(oldest)
            ids += oldest
        }
        return ids
    }
}

private const val OPT_IN = "android.systemNotices"
private const val ASKED = "android.systemNoticesRequested"
private const val CHANNEL = "vade_activity_v1"
private fun Context.missingGrant(): Boolean = Build.VERSION.SDK_INT >= 33 &&
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

private fun Context.allowed(): Boolean = runCatching {
    val manager = getSystemService(NotificationManager::class.java) ?: return false
    !missingGrant() && manager.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 26 || manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
}.getOrDefault(false)

@Composable
internal fun SystemNoticeSetting() {
    val context = LocalContext.current
    val owner = LocalView.current.findViewTreeLifecycleOwner()
    var enabled by remember { mutableStateOf(Preferences.read(OPT_IN) == "yes") }
    var ready by remember { mutableStateOf(context.allowed()) }
    var asked by rememberSaveable { mutableStateOf(Preferences.read(ASKED) == "yes") }
    var requesting by rememberSaveable { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    DisposableEffect(owner, context) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) ready = context.allowed()
        }
        owner?.lifecycle?.addObserver(listener)
        onDispose { owner?.lifecycle?.removeObserver(listener) }
    }
    fun persist(on: Boolean) {
        enabled = on
        Preferences.write(OPT_IN, if (on) "yes" else "no")
        if (!on) runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
            manager.activeNotifications.filter { it.id == 1 && it.tag?.startsWith("vade.activity.") == true }
                .forEach { manager.cancel(it.tag, it.id) }
        }.getOrNull()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requesting) {
            requesting = false
            ready = granted && context.allowed()
            persist(ready)
        }
    }
    VadeSwitchRow(checked = enabled, enabled = !requesting, onCheckedChange = { on ->
        ready = context.allowed()
        if (!on) persist(false)
        else when (noticeGrant(ready, context.missingGrant(), asked)) {
            NoticeGrant.Enable -> persist(true)
            NoticeGrant.Request -> {
                asked = true
                requesting = true
                Preferences.write(ASKED, "yes")
                runCatching { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                    .onFailure { requesting = false; showSettings = true }
            }
            NoticeGrant.Settings -> showSettings = true
        }
    }) {
        Text("同时发送系统通知", style = VadeDesign.typography.body)
        Hint("仅在应用与内核保持连接时接收。通知不含消息内容，关闭后仍可在应用内查看。")
    }
    if (!requesting && !ready && (enabled || asked || showSettings || !context.missingGrant())) {
        Hint(if (enabled) "已在 Vade 中开启，但系统权限或「活动提醒」频道已关闭。当前仅在应用内提醒。"
            else "当前仅在应用内提醒。请在系统设置中允许通知和「活动提醒」频道，再回来开启。")
        VadeLiquidTextButton("打开系统设置", onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null)))
            }.getOrNull()
        })
    }
}

private class NoticeCenter(private val context: Context, paired: PairingRuntimeState.Paired?) {
    private val vault = NoticeVault(context, paired)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val tickets = NoticeTickets()

    private fun allowed() = Preferences.read(OPT_IN) == "yes" && context.allowed()

    suspend fun resolve(action: String, inbox: SecondaryInbox, online: () -> Boolean): EventNotice? {
        val ticket = noticeActionOf(action)?.removePrefix(LAUNCH) ?: return null
        if (!online() || !allowed()) return null
        val now = System.currentTimeMillis()
        val live = tickets.use(ticket, now)
        val result = if (live != null && live.task == null) live
        else vault.access({ online() && allowed() }) { take(ticket, now, inbox::notificationEnabled) }
        return result?.takeIf { online() && allowed() && inbox.notificationEnabled(it.kind) }
    }

    private fun remove(test: (EventNotice) -> Boolean) {
        tickets.removeWhere(test).forEach { runCatching { manager?.cancel(noticeTag(it), 1) }.getOrNull() }
    }
    fun close(keepTasks: Boolean) { remove { !keepTasks || it.task == null } }

    @Suppress("DEPRECATION")
    suspend fun accept(event: VadeEvent, inbox: SecondaryInbox, online: () -> Boolean) {
        if (event is TurnApprovalResolved) {
            remove { it.identity == "approval:${event.payload.requestId}" }
            return
        }
        val now = System.currentTimeMillis()
        val notice = eventNotice(event, now) ?: return
        fun ready() = online() && allowed() && inbox.notificationEnabled(notice.kind)
        if (manager == null || !ready()) return
        val ticket = tickets.issue(notice) ?: return
        if (notice.task != null && (vault.access(::ready, issuing = true) { issue(ticket, notice.task, now) } != true || !ready())) {
            tickets.use(ticket, now)
            return
        }
        remove { (it.deadline ?: Long.MAX_VALUE) <= now }
        val open = Intent(context, AndroidRewriteActivity::class.java)
            .setAction(LAUNCH + ticket)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val click = PendingIntent.getActivity(context, 0, open,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "活动提醒", NotificationManager.IMPORTANCE_DEFAULT))
            Notification.Builder(context, CHANNEL).apply {
                notice.deadline?.let { setTimeoutAfter((it - now).coerceAtLeast(1)) }
                if (notice.task != null) setTimeoutAfter(TAP_LIFETIME)
            }
        } else Notification.Builder(context)
        val notification = builder.setSmallIcon(vade.ui.R.drawable.ic_vade_notice)
            .setContentTitle(notice.title).setContentText("点按打开 Vade 查看")
            .setContentIntent(click).setAutoCancel(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        manager.notify(noticeTag(ticket), 1, notification)
    }
}

/** Independent of the in-app inbox: a missing grant or a provider error must never
 * consume an event, dismiss an approval, or turn a notification tap into a decision. */
@Composable
internal fun SystemNotices(
    connection: VadeConnection, inbox: SecondaryInbox, action: String?, consume: () -> Boolean,
    unavailable: (String) -> Unit, navigate: (EventNotice) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val client = connection.client
    val paired = PairingRuntime.state as? PairingRuntimeState.Paired
    val center = remember(connection.workspace, paired) { NoticeCenter(context, paired) }
    fun online() = client != null && client === connection.client && paired != null && paired === PairingRuntime.state
    DisposableEffect(center) { onDispose { center.close(keepTasks = paired != null && paired === PairingRuntime.state) } }
    LaunchedEffect(center, client, inbox) {
        // The serial Keystore writer must not hold up unrelated chat deltas.
        client?.allEvents?.filter {
            it is TurnApprovalRequired || it is TurnApprovalResolved || it is SkillProposed ||
                it is TaskFinished || it is TurnFailed
        }?.buffer(16)?.collect { event ->
            try { center.accept(event, inbox, ::online) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* The independent in-app inbox remains authoritative. */ }
        }
    }
    val started = remember(action) { SystemClock.elapsedRealtime() }
    val restoring = client == null && (connection.busy || paired != null || PairingRuntime.state is PairingRuntimeState.NotBooted)
    LaunchedEffect(center, action, client, restoring) {
        if (action == null) return@LaunchedEffect
        // Null during a credential probe is not a rejection. A failed probe, sign-out or timeout
        // must not leave a stale navigation waiting for the next interactive login.
        val elapsed = SystemClock.elapsedRealtime() - started
        val stage = tapStage(online(), restoring, elapsed)
        if (stage == TapStage.Wait) delay(RESTORE_WINDOW - elapsed)
        val notice = if (stage == TapStage.Resolve) center.resolve(action, inbox, ::online) else null
        if (!consume()) return@LaunchedEffect // superseded by a newer tap
        if (stage != TapStage.Resolve || !online()) unavailable("未恢复原连接，未打开通知。连接后请在应用内查看。")
        else if (notice == null) unavailable("通知已失效、提醒已关闭或配对已变更。请在应用内查看。")
        else navigate(notice)
    }
}
