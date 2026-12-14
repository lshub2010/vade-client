package vade.android.features.secondary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.conflate
import androidx.compose.foundation.text.selection.SelectionContainer
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import top.yukonga.miuix.kmp.window.WindowListPopup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import vade.android.design.components.stackMetadata
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import vade.android.design.components.VadeAction
import vade.ui.icon.VadeIcons
import vade.ui.pages.profile.PreferenceBackend
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.ui.admin.SkillProposalInbox
import vade.ui.app.SkinPreferenceBackend
import vade.ui.pages.profile.NotificationKind
import vade.ui.pages.profile.NotificationPrefs
import vade.ui.protocol.*

/** Kept by the app, not by the Activity tab, so navigations don't lose real-time events. */
@Stable
class SecondaryInbox(backend: PreferenceBackend = SkinPreferenceBackend) {
    private val proposals = SkillProposalInbox()
    private val notices = mutableStateMapOf<String, String>()
    private val prefs = NotificationPrefs(backend)
    private val settings = prefs.snapshot().toList().toMutableStateMap()
    internal var requestedTask by mutableStateOf<TaskSelection?>(null)
    internal val submitted = mutableStateMapOf<String, ApprovalDecision>()

    internal fun notificationEnabled(kind: NotificationKind) = settings[kind] == true
    internal fun setNotification(kind: NotificationKind, enabled: Boolean) {
        prefs.setEnabled(kind, enabled)
        settings[kind] = prefs.isEnabled(kind)
        if (kind == NotificationKind.SkillProposal) syncProposalCount()
        if (!enabled && (kind == NotificationKind.TaskDone || kind == NotificationKind.Failure)) {
            notices.filterValues { (it == "failed") == (kind == NotificationKind.Failure) }.keys.forEach(notices::remove)
        }
    }
    private fun syncProposalCount() {
        proposalCount = if (notificationEnabled(NotificationKind.SkillProposal)) proposals.unreadCount else 0
    }
    internal fun expire(now: Long) {
        approvals.values.filter { it.expiresAt <= now }.forEach { closeApproval(it.requestId) }
    }
    private fun closeApproval(id: String) {
        submitted.remove(id)
        approvals.remove(id)
    }
    internal fun awaiting(request: TurnApprovalRequiredPayload, now: Long): Boolean =
        request.expiresAt > now && approvals[request.requestId] == request && request.requestId !in submitted

    internal val approvals = mutableStateMapOf<String, TurnApprovalRequiredPayload>()
    internal val lastUsage = mutableStateMapOf<String, ObservedTurn>()
    internal var budgetNotice by mutableStateOf<BudgetNotice?>(null)
        private set
    private val budgetKeys = LinkedHashSet<String>()
    private val finishedTasks = LinkedHashSet<String>()
    internal val hiddenTasks = mutableStateMapOf<String, Boolean>()
    internal fun hideHistory(tasks: List<TaskView>) {
        tasks.filter { it.state in TaskFilter.History.states }.forEach { hiddenTasks[it.taskId] = true }
        while (hiddenTasks.size > 200) hiddenTasks.remove(hiddenTasks.keys.first())
    }
    internal val approvalNoticeCount: Int get() =
        if (notificationEnabled(NotificationKind.Approval)) approvals.size else 0
    internal val failures = mutableStateMapOf<String, String>()
    internal var taskRevision by mutableIntStateOf(0)
        private set
    internal var agentRevision by mutableIntStateOf(0)
        private set
    internal var moduleRevision by mutableIntStateOf(0)
        private set
    internal var proposalRevision by mutableIntStateOf(0)
        private set
    var proposalCount by mutableIntStateOf(0)
        private set
    val activityCount: Int get() = notices.size + approvalNoticeCount
    fun readActivity() = notices.clear()
    fun readProposals() { proposals.markAllRead(); proposalCount = 0 }

    internal fun resolveProposal(name: String) {
        proposals.resolve(name)
        syncProposalCount()
        proposalRevision++
    }

    internal fun receive(event: VadeEvent) {
        when (event) {
            is TurnApprovalRequired -> {
                val request = event.payload
                if (request.expiresAt > System.currentTimeMillis()) {
                    approvals[request.requestId] = request.copy(sessionId = request.sessionId ?: event.sessionId)
                }
            }
            is TurnApprovalResolved -> closeApproval(event.payload.requestId)
            is TurnCompleted -> event.sessionId?.let {
                lastUsage[it] = ObservedTurn(event.payload.turnId, "已完成", event.payload.usage)
            }
            is TurnFailed -> event.sessionId?.let {
                lastUsage[it] = ObservedTurn(event.payload.turnId, "失败", event.payload.usage)
                val id = "turn:$it:${event.payload.turnId}"
                if (finishedTasks.add(id) && notificationEnabled(NotificationKind.Failure)) notices[id] = "failed"
                while (finishedTasks.size > 200) finishedTasks.remove(finishedTasks.first())
            }
            is TurnInterrupted -> event.sessionId?.let {
                lastUsage[it] = ObservedTurn(event.payload.turnId, "已中断", event.payload.usage)
            }
            is UsageBudget -> {
                val alert = budgetAlert(event.payload, event.sessionId, System.currentTimeMillis())
                if (alert != null && budgetKeys.add(alert.key)) {
                    budgetNotice = alert
                    while (budgetKeys.size > 100) budgetKeys.remove(budgetKeys.first())
                }
            }
            is TaskFinished -> {
                val task = event.payload
                val failed = task.state == "failed"
                if (failed) failures[task.taskId] = taskFailure(task.code)
                if (finishedTasks.add(task.taskId) &&
                    notificationEnabled(if (failed) NotificationKind.Failure else NotificationKind.TaskDone))
                    notices[task.taskId] = task.state
                while (finishedTasks.size > 200) finishedTasks.remove(finishedTasks.first())
                taskRevision++
            }
            is TaskStarted, is TaskProgress, is TaskStatus -> taskRevision++
            is SkillProposed -> {
                proposals.onProposed(event.payload)
                syncProposalCount()
                proposalRevision++
            }
            is SubagentSpawned, is SubagentStatus, is SubagentResult -> agentRevision++
            is ModuleStatus -> moduleRevision++
            else -> Unit
        }
        for (entries in listOf(failures, notices)) while (entries.size > 50) entries.remove(entries.keys.first())
        while (lastUsage.size > 50) lastUsage.remove(lastUsage.keys.first())
    }
}

@Composable fun rememberSecondaryInbox(client: VadeClient?): SecondaryInbox {
    // Never carry data, pending requests or approval IDs across connections.
    val inbox = remember(client) { SecondaryInbox() }
    LaunchedEffect(client) { client?.allEvents?.collect { inbox.receive(it) } }
    val nextDeadline = inbox.approvals.values.minOfOrNull { it.expiresAt }
    LaunchedEffect(inbox, nextDeadline) {
        if (nextDeadline != null) {
            delay((nextDeadline - System.currentTimeMillis()).coerceAtLeast(0L))
            inbox.expire(System.currentTimeMillis())
        }
    }
    return inbox
}

internal fun taskLabel(value: String?): String = when (value) {
    "completed", "succeeded" -> "已完成"
    "failed" -> "失败"
    "cancelling" -> "取消中"
    "cancelled" -> "已取消"
    "spawned" -> "已创建"
    "queued" -> "排队中"
    "running" -> "运行中"
    "waiting_approval" -> "等待审批"
    "waiting_input" -> "等待输入"
    else -> "未知状态"
}

internal fun TaskView.canStop() = stateEnum in setOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.WAITING_APPROVAL)

internal enum class TaskFilter(val title: String, val states: List<String>, val empty: String) {
    Live("进行中", listOf("running", "queued", "waiting_approval", "cancelling"), "暂无进行中的任务"),
    Failed("最近失败", listOf("failed"), "没有失败记录"),
    History("最近 50 条", listOf("completed", "failed", "cancelled"), "还没有结束的任务"),
}

internal fun elapsedLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return when {
        ms < 1000 -> "${ms.coerceAtLeast(0)} 毫秒"
        seconds < 60 -> "$seconds 秒"
        else -> "${seconds / 60} 分 ${seconds % 60} 秒"
    }
}

@Composable internal fun ActivityPage(client: VadeClient, sessionId: String?, inbox: SecondaryInbox,
    openSession: ((String) -> Unit)?, go: (Destination) -> Unit) {
    var onlyCurrent by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(TaskFilter.Live) }
    var refresh by remember { mutableIntStateOf(0) }
    var task by remember { mutableStateOf<TaskSelection?>(null) }
    LaunchedEffect(inbox.requestedTask) {
        inbox.requestedTask?.let {
            task = it
            inbox.requestedTask = null
        }
    }
    val focus = inbox.requestedTask ?: task
    // Keep the trailing revision even if progress never goes quiet. Unlike debounce this
    // refreshes during a long job, while Remote serializes in-flight RPCs.
    var revision by remember(inbox) { mutableIntStateOf(inbox.taskRevision) }
    LaunchedEffect(inbox) {
        snapshotFlow { inbox.taskRevision }.conflate().collect {
            revision = it
            delay(500)
        }
    }
    LaunchedEffect(revision, focus) { if (focus == null) inbox.readActivity() }
    if (focus != null) {
        BackHandler { task = null }
        VadeLiquidButton(onClick = { task = null; refresh++ }) { Text("返回任务列表", color = VadeDesign.colors.textPrimary) }
        key(client, focus) {
            var showContent by remember { mutableStateOf(focus.terminal == null) }
            Remote(refresh to (if (focus.terminal == null) revision else 0), fetch = {
                val rows = client.taskList(focus.query()).tasks
                focus.findDetail(rows) ?: throw UserIssue(if (focus.terminal == null) "任务不在最近 50 条记录中。"
                    else "无法在原会话的最近 50 条历史记录中核实这项任务。")
            }, retainOnRefresh = true) { row ->
                if (showContent) TaskDetails(client, row, openSession, inbox.failures[row.taskId]) { refresh++ }
                else Panel {
                    // Opening a system notification must not reveal the task body or start log polling.
                    Section((if (row.kind == "subagent") "子代理任务" else "后台任务") + taskLabel(row.state))
                    row.elapsedMs?.let { Hint("用时 " + elapsedLabel(it)) }
                    Hint("已核对来源会话。任务内容默认隐藏。")
                    VadeLiquidTextButton(text = "显示任务内容", onClick = { showContent = true })
                }
            }
        }
        return
    }
    NavGroup(null, go,
        Link(Destination.Approvals, VadeIcons.Pending, count = inbox.approvals.size),
        Link(Destination.Agents, VadeIcons.Spawned),
        Link(Destination.Usage, VadeIcons.PageChart))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val t = VadeDesign.tokens
        val stacked = t.metrics.stackMetadata(maxWidth, LocalDensity.current.fontScale)
        Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Section("后台任务") }
                if (sessionId != null && !stacked) TaskScope(onlyCurrent) { onlyCurrent = it }
                VadeAction(VadeIcons.Refresh, "刷新任务") { refresh++ }
            }
            if (sessionId != null && stacked) TaskScope(onlyCurrent) { onlyCurrent = it }
        }
    }
    Segments(TaskFilter.entries.map { it to it.title }, filter) { filter = it }
    val id = sessionId.takeIf { onlyCurrent }
    key(id, filter) {
        Remote(refresh to revision, fetch = {
            client.taskList(TaskListParams(sessionId = id, limit = 50, states = filter.states))
        }, retainOnRefresh = true) { records ->
            val history = filter != TaskFilter.Live
            val visible = if (!history) records.tasks else records.tasks.filterNot { it.taskId in inbox.hiddenTasks }
            if (history) Actions {
                if (visible.isNotEmpty()) VadeLiquidButton(onClick = { inbox.hideHistory(visible) }) {
                    Text("在本机隐藏这些记录")
                }
                if (inbox.hiddenTasks.isNotEmpty()) VadeLiquidButton(onClick = { inbox.hiddenTasks.clear() }) {
                    Text("恢复已隐藏记录")
                }
            }
            if (visible.isEmpty()) EmptyState(filter.empty, when {
                records.tasks.isNotEmpty() -> "本次连接已在本机隐藏，内核记录未删除。"
                onlyCurrent -> "当前仅显示所选会话。"
                else -> "已查看全部会话。"
            })
            else {
                val limit = records.limits?.maxConcurrent?.takeIf { it > 0 }
                Hint("运行中 ${records.runningCount}" + (limit?.let { " / $it" } ?: "") +
                    if (records.nextCursor != null) " · 仅显示最近 50 条" else "")
                for (row in visible) key(row.taskId) {
                    VadeTask(row, inbox.failures[row.taskId]) { task = TaskSelection(row.taskId, row.sessionId) }
                }
            }
        }
    }
}

@Composable
private fun TaskScope(onlyCurrent: Boolean, select: (Boolean) -> Unit) {
    val t = VadeDesign.tokens
    val scopes = listOf("全部会话", "当前会话")
    var expanded by remember { mutableStateOf(false) }
    Box {
        VadeLiquidButton(selected = expanded, onClick = { expanded = true }) {
            Text(scopes[if (onlyCurrent) 1 else 0], style = t.typography.body)
            vade.ui.icon.VadeIcon(VadeIcons.ChevronDown, null, size = t.metrics.iconSm, tint = if (expanded) t.colors.onAccent else t.colors.accent)
        }
        WindowListPopup(show = expanded, onDismissRequest = { expanded = false }) {
            ListPopupColumn {
                scopes.forEachIndexed { index, title ->
                    DropdownImpl(text = title, optionSize = scopes.size, index = index,
                        isSelected = onlyCurrent == (index == 1), onSelectedIndexChange = {
                            select(it == 1)
                            expanded = false
                        })
                }
            }
        }
    }
}

@Composable private fun VadeTask(row: TaskView, failure: String?, open: () -> Unit) {
    val t = VadeDesign.tokens
    val pct = row.pct?.coerceIn(0, 100)
    vade.android.design.components.VadeCard(Modifier.fillMaxWidth(), onClick = open) {
        Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                Text(row.name?.ifBlank { null } ?: row.taskId, Modifier.weight(1f), style = t.typography.subtitle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(taskLabel(row.state), style = t.typography.caption, color = when (row.stateEnum) {
                    TaskState.FAILED -> t.colors.danger
                    TaskState.WAITING_APPROVAL -> t.colors.warning
                    TaskState.RUNNING -> t.colors.accent
                    else -> t.colors.textSecondary
                })
            }
            if (pct != null && row.canStop()) LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
            (failure ?: row.action ?: row.summary)?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Hint(listOfNotNull(row.elapsedMs?.let(::elapsedLabel), pct?.let { "$it%" }).joinToString(" · "))
        }
    }
}

@Composable private fun TaskDetails(client: VadeClient, task: TaskView, openSession: ((String) -> Unit)?,
                                    failure: String?, refresh: () -> Unit) {
    val op = rememberMutation()
    var cancel by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    Panel {
        Section(task.name?.takeIf(String::isNotBlank) ?: task.taskId)
        Hint(listOfNotNull(taskLabel(task.state), task.kind, task.pct?.let { "$it%" }, task.elapsedMs?.let(::elapsedLabel)).joinToString(" · "))
        failure?.let { Text(it, color = VadeDesign.colors.danger) }
        task.action?.let { Text(it) }
        task.summary?.let { Text(it) }
        task.parentId?.let { Hint("上级任务 $it") }
        if (openSession != null) {
            task.sessionId?.let { id -> VadeLiquidTextButton(text = "查看来源会话",
                onClick = { openSession(id) }) }
            task.childSessionId?.let { id -> VadeLiquidTextButton(text = "进入子会话",
                onClick = { openSession(id) }) }
        }
        if (task.retryable == true && task.state == "failed") Hint("内核未提供独立的任务重试接口，请在来源会话中重新发起。")
        if (task.kind == "subagent" && !task.childSessionId.isNullOrBlank() && task.canStop() && !stopped && !op.readOnly) {
            TextField(message, { message = it.take(2000) }, label = "给子代理补充说明", modifier = Modifier.fillMaxWidth().editorSurface(),
                colors = editorColors(),
                cursorBrush = SolidColor(VadeDesign.colors.accent))
            VadeLiquidButton(primary = true, enabled = message.isNotBlank() && !op.working, onClick = {
                val text = message.trim()
                op.run {
                    val result = client.subagentMessage(SubagentMessageParams(task.taskId, text))
                    if (!result.ok) throw UserIssue("内核未接受这条消息。")
                    if (message.trim() == text) message = ""
                    "消息已提交" + (result.delivery?.let { " · $it" } ?: "")
                }
            }) { Text("发送说明", color = VadeDesign.colors.onAccent) }
        }
        if (task.canStop() && !stopped && !op.readOnly) VadeLiquidTextButton(text = "取消任务",
            enabled = !op.working, onClick = { cancel = true })
        Feedback(op)
    }
    if (cancel) Confirm("取消任务？", task.name ?: task.taskId, "确认取消", { cancel = false }) {
        cancel = false
        op.run {
            val result = client.taskCancel(TaskCancelParams(task.taskId, "用户在活动页取消"))
            if (!result.ok) throw UserIssue("未能取消，请刷新任务状态。")
            stopped = true
            refresh()
            if (result.forced) "已停止等待，后台任务可能仍在结束中。" else taskLabel(result.state)
        }
    }
    VadeLiquidButton(onClick = refresh, enabled = !op.working) { Text("刷新任务状态", color = VadeDesign.colors.textPrimary) }
    if (task.logAvailable == true) TaskLogs(client, task.taskId)
    else Hint("此任务没有可用日志。")
}

@Composable private fun TaskLogs(client: VadeClient, taskId: String) = key(client, taskId) {
    var follow by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf<LogWindow?>(null) }
    var problem by remember { mutableStateOf<UserIssue?>(null) }
    var pending by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    fun refresh(toEnd: Boolean = false) {
        view = null
        pending = false
        jump = toEnd
        attempt++
    }
    LaunchedEffect(attempt, follow) {
        problem = null
        try {
            while (true) {
                val before = view
                if (before != null && (before.eof || before.cursor == null)) break
                // Paused means the reader's visible text and scroll offset are frozen.
                // Poll only one line; do not consume the cursor until the reader opts in.
                val paused = before != null && !follow
                if (paused) {
                    if (pending) break
                    delay(4_000)
                }
                val longPoll = before != null && follow
                val next = client.taskLogTail(TaskLogTailParams(
                    taskId, lines = if (paused) 1 else LOG_LINES, maxBytes = LOG_BYTES,
                    cursor = before?.cursor, follow = longPoll, waitMs = if (longPoll) 5_000 else null,
                ))
                if (paused && (next.lines.isNotEmpty() || next.lost || next.truncated != null)) {
                    pending = true
                    break
                }
                pending = false
                view = (before ?: LogWindow()).append(next)
                if (next.eof || next.cursor == null) break
                if (longPoll) delay(500)
            }
        } catch (t: Exception) { problem = issue(t) }
    }
    val window = view
    LaunchedEffect(follow, window, scroll.maxValue) {
        if (window != null && (follow || jump)) {
            withFrameNanos { }
            scroll.scrollTo(scroll.maxValue)
            jump = false
        }
    }
    Panel {
        Section("日志 · 最近 200 行")
        Actions {
            Choice("跟随新日志", follow) { follow = !follow }
            VadeLiquidButton(onClick = { refresh() }) { Text("刷新") }
        }
        if (problem == null && window == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (window?.truncated == true) Hint("部分日志已截断或过期。")
        problem?.let { FailureMessage(it) { refresh() } }
        if (window != null) {
            if (window.lines.isEmpty() && problem == null) Hint("暂无日志。")
            else Box(Modifier.fillMaxWidth().heightIn(max = VadeDesign.metrics.touchTargetMin * 5).verticalScroll(scroll)) {
                SelectionContainer {
                    Text(window.lines.joinToString("\n") { "[${it.stream}] ${it.text}" }, style = VadeDesign.typography.caption)
                }
            }
            if (pending) VadeLiquidButton(onClick = { refresh(toEnd = true) }) { Text("↓ 有新日志") }
            else if (window.eof) Hint("已到日志末尾。")
        }
    }
}

internal fun remainingSeconds(expires: Long, now: Long): Long {
    if (expires <= now) return 0
    val delta = expires - now
    return (delta - 1) / 1000 + 1
}

@Composable internal fun Approvals(client: VadeClient, inbox: SecondaryInbox, openSession: ((String) -> Unit)?,
                                  canApprove: Boolean) {
    val op = rememberMutation()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var confirming by remember { mutableStateOf<TurnApprovalRequiredPayload?>(null) }
    val permitted by rememberUpdatedState(canApprove)
    val hasPending = inbox.approvals.isNotEmpty()
    LaunchedEffect(hasPending) {
        if (hasPending) while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    if (!hasPending) EmptyState("暂无待审批", "仅显示当前连接收到且未过期的请求。", VadeIcons.Pending)
    else if (!canApprove) Panel {
        Section("当前连接仅可查看")
        Hint("请在具有审批权限的设备上处理。绑定管理面不会改变此连接的权限。")
    }
    fun decide(request: TurnApprovalRequiredPayload, decision: ApprovalDecision) {
        op.run {
            if (!permitted || !inbox.awaiting(request, System.currentTimeMillis()))
                throw UserIssue("此审批已失效或当前连接没有权限。")
            val ack = client.approvalDecide(ApprovalDecideParams(request.requestId, decision))
            if (!ack.ok) throw UserIssue("内核没有确认审批结果。")
            // ACK only confirms submission. A resolved broadcast can even arrive before the ACK.
            if (inbox.awaiting(request, System.currentTimeMillis())) inbox.submitted[request.requestId] = decision
            "已提交，请以内核返回的最终结果为准。"
        }
    }
    Feedback(op)
    for (request in inbox.approvals.values.sortedBy { it.expiresAt }) key(request.requestId) {
        Panel {
            val seconds = remainingSeconds(request.expiresAt, now)
            Section(request.tool)
            Hint(listOfNotNull(request.taskName, "风险：${request.risk}", "剩余 $seconds 秒").joinToString(" · "))
            LinearProgressIndicator(progress = { (seconds / 60f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            SelectionContainer { Text(request.args.toString(), style = VadeDesign.typography.caption) }
            request.sessionId?.let { id -> if (openSession != null) VadeLiquidTextButton(text = "查看会话",
                onClick = { openSession(id) }) }
            when {
                seconds == 0L -> Hint("请求已过期。")
                request.requestId in inbox.submitted -> Hint("已提交，等待内核确认。")
                canApprove -> Actions {
                    VadeLiquidButton(enabled = !op.working, onClick = { decide(request, ApprovalDecision.DENY) }) { Text("拒绝") }
                    VadeLiquidButton(primary = true, enabled = !op.working, onClick = { confirming = request }) { Text("仅允许这次", color = VadeDesign.colors.onAccent) }
                }
            }
        }
    }
    confirming?.let { request ->
        if (canApprove && inbox.awaiting(request, now)) {
            Confirm("仅批准本次调用？", "${request.tool} · ${request.risk}\n${request.args}", "批准这次", { confirming = null }) {
                confirming = null
                decide(request, ApprovalDecision.APPROVE)
            }
        } else LaunchedEffect(request) { confirming = null }
    }
}

@Composable internal fun Usage(client: VadeClient, sessionId: String?, inbox: SecondaryInbox) {
    if (sessionId == null) {
        EmptyState("还未选择会话", "请先打开一个会话，再查看用量与预算。", VadeIcons.PageChart)
        return
    }
    Hint("以下按所选会话统计。今日内核用量包含其他会话。")
    val turn = inbox.lastUsage[sessionId]
    val recent = turn?.usage
    var refresh by remember { mutableIntStateOf(0) }
    VadeLiquidButton(onClick = { refresh++ }) { Text("刷新用量", color = VadeDesign.colors.textPrimary) }
    Panel {
        Section("最近一轮" + (turn?.let { " · ${it.state}" } ?: ""))
        if (turn == null) Hint("当前连接尚未收到本会话的轮次用量。")
        else if (recent == null || recent.source == "none") Hint("本轮未收到可靠的用量数据，并不代表没有消耗。")
        else {
            Text("输入 ${recent.promptTokens} · 输出 ${recent.completionTokens} · 总计 ${recent.totalTokens}")
            Hint("模型 ${recent.modelId ?: "暂无数据"} · 提供方 ${recent.provider ?: "暂无数据"} · 来源 ${recent.source ?: "暂无数据"}")
            Hint("缓存 ${recent.cachedTokens ?: "暂无数据"} · 推理 ${recent.reasoningTokens ?: "暂无数据"} · 步数 ${recent.steps ?: "暂无数据"}")
        }
    }
    Remote(Triple(refresh, turn, inbox.budgetNotice?.key), fetch = {
        client.sessionUsageGet(SessionUsageGetParams(sessionId)).also {
            if (it.sessionId != sessionId) throw UserIssue("内核返回了其他会话的用量。")
        }
    }) { report ->
        Panel {
            Section("会话累计")
            Text("${report.totalTokens ?: "暂无数据"} tokens", style = VadeDesign.typography.title)
            val chat = report.chat
            val aux = report.aux
            Hint("对话 ${chat?.totalTokens ?: "暂无数据"} · 辅助调用 ${aux?.totalTokens ?: "暂无数据"}")
            if (chat != null) {
                Text("对话输入 ${chat.promptTokens} · 输出 ${chat.completionTokens}")
                Hint("共 ${chat.turns} 轮" + if (chat.partialTurns > 0) " · ${chat.partialTurns} 轮计量不完整" else "")
            }
            if (aux != null) Hint("辅助调用 ${aux.calls} 次，内核仅提供合计。")
            if (chat != null && aux != null && report.totalTokens != null && chat.totalTokens + aux.totalTokens != report.totalTokens)
                Hint("分类合计与内核给出的总数不一致。")
            report.byModel.forEach { Text("${it.modelId ?: "未知模型"} · ${it.totalTokens} tokens · ${it.turns} 轮") }
        }
        Panel {
            Section("预算")
            val budget = report.budget
            if (budget == null) Hint("暂无预算数据。") else {
                val ratio = budget.ratio
                if (ratio != null && ratio.isFinite()) LinearProgressIndicator(progress = { ratio.coerceIn(0.0, 1.0).toFloat() }, modifier = Modifier.fillMaxWidth())
                Text("会话已用 ${budget.used}" + if (budget.limit > 0) " / ${budget.limit} tokens" else " tokens")
                BudgetLabel(budget.stateEnum, budget.enforced)
            }
            report.day?.let {
                Text("今日内核已用 ${it.coreTotalTokens}" + if (it.coreLimit > 0) " / ${it.coreLimit} tokens" else " tokens")
                Hint("本会话今日 ${it.sessionTokens} · UTC 日界")
                BudgetLabel(it.stateEnum, null)
            }
        }
    }
}

internal data class RunBranch(val run: SubagentRunView, val depth: Int)

/** A later cursor may contain a missing parent. Rebuild from all loaded pages; stay finite on cycles. */
internal fun runTree(rows: List<SubagentRunView>): List<RunBranch> {
    val descendants = rows.groupBy { it.parentSessionId }
    val children = rows.mapNotNull { it.childSessionId }.toSet()
    val seen = mutableSetOf<String>()
    val tree = mutableListOf<RunBranch>()
    val stack = ArrayDeque<RunBranch>()
    fun visit(root: SubagentRunView) {
        stack.addLast(RunBranch(root, 0))
        while (stack.isNotEmpty()) {
            val branch = stack.removeLast()
            if (!seen.add(branch.run.runId)) continue
            tree.add(branch)
            val child = branch.run.childSessionId ?: continue
            descendants[child].orEmpty().asReversed().forEach { stack.addLast(RunBranch(it, branch.depth + 1)) }
        }
    }
    rows.filterNot { it.parentSessionId in children }.forEach(::visit)
    rows.filterNot { it.runId in seen }.forEach(::visit)
    return tree
}

@Composable internal fun Agents(client: VadeClient, sessionId: String?, inbox: SecondaryInbox,
    openSession: ((String) -> Unit)?, scoped: Boolean, scroll: ScrollState) {
    var current by remember { mutableStateOf(scoped && sessionId != null) }
    var detail by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    // Keep the directory outside the detail branch. A back action must not lose older pages.
    var cursor by remember(current) { mutableStateOf<String?>(null) }
    var rows by remember(current) { mutableStateOf<List<SubagentRunView>>(emptyList()) }
    var previousRevision by remember(current) { mutableIntStateOf(-1) }
    val seenCursors = remember(current) { mutableSetOf<String>() }
    var expanded by remember(current) { mutableStateOf(false) }
    var returnTo by remember(current) { mutableIntStateOf(0) }
    var restoring by remember(current) { mutableStateOf(false) }
    fun closeDetail() {
        restoring = true
        detail = null
    }
    val id = detail
    if (id != null) {
        LaunchedEffect(id) { scroll.scrollTo(0) }
        BackHandler { closeDetail() }
        Actions {
            VadeLiquidButton(onClick = { closeDetail() }) { Text("返回子代理列表", color = VadeDesign.colors.textPrimary) }
            VadeAction(VadeIcons.Refresh, "刷新子代理") { refresh++ }
        }
        Remote(inbox.agentRevision to refresh, fetch = { client.subagentGet(SubagentGetParams(id)) }, retainOnRefresh = true) { run ->
            Panel {
                Section(run.label)
                Text("${taskLabel(run.state)} · ${elapsedLabel(run.durationMs)}")
                run.errorCode?.let { Text("错误码：$it", color = VadeDesign.colors.danger) }
                run.resultPreview?.let {
                    Section("结果预览")
                    Text(it.take(500))
                    Hint("最多显示 500 个字符，完整内容仅在子会话中查看。")
                }
                if (openSession != null) {
                    run.childSessionId?.let { child -> VadeLiquidButton(primary = true, onClick = { openSession(child) }) { Text("打开子会话", color = VadeDesign.colors.onAccent) } }
                    VadeLiquidTextButton(text = "查看父会话",
                        onClick = { openSession(run.parentSessionId) })
                }
            }
            Panel {
                Section("运行信息")
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
                        Hint("运行 ID：${run.runId}")
                        Hint("父会话：${run.parentSessionId}")
                        run.childSessionId?.let { Hint("子会话：$it") }
                        run.resultDigest?.let { Hint("结果指纹：$it") }
                        run.resultChars?.let { Hint("结果长度：$it") }
                    }
                }
            }
        }
        return
    }
    if (sessionId != null) Segments(listOf(false to "全部会话", true to "当前会话"), current) { current = it }
    key(current) {
        val revision = inbox.agentRevision
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Hint("已加载 ${rows.size} 条 · 其中运行中 ${rows.count { it.state == "running" }} 个")
            }
            VadeAction(VadeIcons.Refresh, "刷新列表") { cursor = null; seenCursors.clear(); refresh++ }
        }
        Remote(Triple(cursor, refresh, revision), fetch = {
            val scope = sessionId.takeIf { current }
            val next = cursor
            val latest = if (previousRevision != revision && next != null) {
                client.subagentList(SubagentListParams(scope, limit = 50)).runs
            } else emptyList()
            val result = client.subagentList(SubagentListParams(scope, limit = 50, cursor = next))
            rows = (if (next == null) result.runs else latest + result.runs + rows).distinctBy { it.runId }
                .sortedByDescending { it.createdAt }
            previousRevision = revision
            result
        }, retainOnRefresh = true) { page ->
            if (restoring) LaunchedEffect(Unit) {
                withFrameNanos { }
                scroll.scrollTo(returnTo)
                restoring = false
            }
            val branches = remember(rows) { runTree(rows) }
            val hiddenDepth = (branches.maxOfOrNull { it.depth } ?: 0) - 2
            if (hiddenDepth > 0) VadeLiquidButton(selected = expanded, onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起第 4 层及以下" else "展开更深的 $hiddenDepth 层")
            }
            if (rows.isEmpty()) EmptyState(if (current) "当前会话没有子代理" else "还没有子代理记录", icon = VadeIcons.Spawned)
            else for ((run, depth) in branches) if (depth < 3 || expanded) key(run.runId) {
                if (depth == 0) Hint("父会话 · ${run.parentSessionId}")
                Box(Modifier.padding(start = VadeDesign.spacing.space16 * depth.coerceAtMost(3))) {
                    Entry(run.label, listOfNotNull(taskLabel(run.state), elapsedLabel(run.durationMs),
                        run.errorCode, run.resultPreview?.take(80)).joinToString(" · ")) {
                        returnTo = scroll.value
                        detail = run.runId
                    }
                }
            }
            page.nextCursor?.takeIf { it.isNotEmpty() && it != cursor && it !in seenCursors }?.let { next ->
                VadeLiquidButton(onClick = { seenCursors.add(next); cursor = next }) { Text("加载更多") }
            }
        }
    }
}
