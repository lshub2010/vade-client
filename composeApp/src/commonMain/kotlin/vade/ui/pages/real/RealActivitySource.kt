package vade.ui.pages.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import vade.ui.pages.activity.ActivityGrant
import vade.ui.pages.activity.ActivityRun
import vade.ui.pages.activity.ActivityView
import vade.ui.pages.activity.CancelTask
import vade.ui.pages.activity.ChildDelivery
import vade.ui.protocol.SubagentGetParams
import vade.ui.protocol.SubagentListParams
import vade.ui.protocol.SubagentResult
import vade.ui.protocol.SubagentSpawned
import vade.ui.protocol.SubagentStatus
import vade.ui.protocol.TaskCancelParams
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.subagent.SubagentRunView
import vade.ui.subagent.toRunView
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import vade.ui.data.RealSessionState
import vade.ui.pages.activity.tailRequest
import vade.ui.protocol.TaskLogTailResult
import vade.ui.protocol.TaskStarted
import vade.ui.protocol.TaskProgress
import vade.ui.protocol.TaskStatus
import vade.ui.protocol.TaskFinished
import vade.ui.protocol.VadeClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.data.epochNowMs
import vade.ui.data.relativeLabel
import vade.ui.pages.activity.ActivityEntry
import vade.ui.pages.activity.ActivitySource
import vade.ui.pages.activity.ActivityState
import vade.ui.pages.activity.ActivityStatus
import vade.ui.pages.sessions.sessionsFailureOf
import vade.ui.protocol.TaskListParams
import vade.ui.protocol.TaskState
import vade.ui.protocol.TaskView

/** Current task/list is authoritative. Visible pages coalesce event invalidations;
 * the only log read is for the explicitly opened row from this connection. */
class RealActivitySource internal constructor(
    private val link: RealCoreLink,
    /** A composer panel uses a dedicated, strictly parent-scoped read lifetime. */
    internal val runParent: String? = null,
) : ActivitySource {
    init { require(runParent == null || runParent.isNotBlank()) }

    private val _state = MutableStateFlow<ActivityState>(ActivityState.Loading)
    override val activities: StateFlow<ActivityState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false


    /** One cursor scope per connected, visible tab. Nothing retained after leaving it. */
    private class Visible(val client: VadeClient, val scope: CoroutineScope, val view: ActivityView) {
        var grant = ActivityGrant()
        val cursors = mutableListOf<String?>(null)
        var next: String? = null
        var readOnly = false
        val pending = mutableSetOf<String>()
    }
    override val views get() = true
    override var lastView: ActivityView = ActivityView.TASKS
        private set
    private var active: Visible? = null
    private val reads = Mutex()
    private data class RecentKey(val id: String, val session: String?, val start: Long?)
    private fun ActivityEntry.recentKey() = RecentKey(id, sessionId, startedAt)
    private val hidden = mutableSetOf<RecentKey>()

    private fun currentRecent(page: ActivityState.Loaded) = page.view == ActivityView.RECENT &&
        page === _state.value && page.grant?.let(::isCurrent) == true

    override fun hideRecent(page: ActivityState.Loaded): Boolean {
        if (!currentRecent(page) || page.entries.isEmpty() || page.entries.any { it.cancellable }) return false
        page.entries.forEach { hidden.add(it.recentKey()) }
        _state.value = page.copy(entries = emptyList(), hiddenCount = hidden.size)
        return true
    }

    override suspend fun restoreRecent(page: ActivityState.Loaded) {
        val owner = active ?: return
        reads.withLock {
            if (currentRecent(page) && owns(owner)) {
                hidden.clear()
                readPage(owner)
            }
        }
    }

    override suspend fun whileVisible() = whileVisible(ActivityView.TASKS)

    override suspend fun whileVisible(view: ActivityView) {
        require(runParent == null || view == ActivityView.RUNS)
        lastView = view
        _state.value = ActivityState.Loading
        try {
            link.real.connect()
        } catch (cause: Throwable) {
            cause.rethrowIfCancelled()
            val failure = sessionsFailureOf(cause)
            _state.value = ActivityState.Failed(realFailureMessage(failure), failure.retryable)
            return
        }
        link.real.state.collectLatest { state ->
            val current = link.real.client
            if (state !is RealSessionState.Connected || current == null) {
                _state.value = if (state is RealSessionState.Reconnecting || state is RealSessionState.Disconnected) {
                    ActivityState.Failed("连接已断开，重新连接后再读取活动记录", true)
                } else ActivityState.Loading
                return@collectLatest
            }
            val context = currentCoroutineContext()
            val owner = Visible(current, CoroutineScope(context + SupervisorJob(context[Job])), view)
            active = owner
            try {
                // Treat events only as invalidation. Collapse a whole burst to one authoritative task/list;
                // never put event payloads directly into rows or fetch logs for unopened tasks.
                val updates = Channel<Unit>(Channel.CONFLATED)
                coroutineScope {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        var burst: Job? = null
                        current.allEvents.collect { event ->
                            val relevant = if (view == ActivityView.RUNS)
                                event is SubagentSpawned || event is SubagentStatus || event is SubagentResult
                            else event is TaskStarted || event is TaskStatus || event is TaskProgress || event is TaskFinished
                            if (!relevant || runParent != null && event.sessionId != runParent) return@collect
                            // Progress is coalesced to at most two reads/sec. A terminal event
                            // should not spend another half second waiting behind that timer.
                            if (event is TaskFinished || event is SubagentResult) {
                                burst?.cancel()
                                burst = null
                                updates.trySend(Unit)
                            } else if (burst?.isActive != true) {
                                burst = launch { delay(500); updates.trySend(Unit) }
                            }
                        }
                    }
                    refresh()
                    for (ignored in updates) refresh()
                }
            } finally {
                owner.scope.cancel()
                if (active === owner) {
                    active = null
                    _state.value = ActivityState.Loading
                }
            }
        }
    }

    private fun owns(owner: Visible) = active === owner && link.real.client === owner.client &&
        link.real.state.value is RealSessionState.Connected

    override suspend fun logTail(entry: ActivityEntry, cursor: String?): TaskLogTailResult? {
        val owner = active ?: return null
        fun allowed() = owns(owner) && entry.logAvailable && owner.grant === entry.grant &&
            (_state.value as? ActivityState.Loaded)?.entries?.singleOrNull { it.id == entry.id }
                ?.let { it.grant === owner.grant && it.logAvailable } == true
        if (!allowed()) return null
        // Both the row effect and tab/connection lifetime can terminate a long poll. Never
        // reacquire the latest client when resuming a cursor issued by another connection.
        val request = owner.scope.async {
            if (!allowed()) null else owner.client.taskLogTail(entry.tailRequest(cursor))
        }
        return try {
            val result = request.await()
            currentCoroutineContext().ensureActive()
            result.takeIf { allowed() }
        } finally {
            request.cancel()
        }
    }

    override fun isCurrent(grant: ActivityGrant): Boolean {
        val owner = active ?: return false
        return owns(owner) && grant === owner.grant &&
            (_state.value as? ActivityState.Loaded)?.grant === grant
    }

    override suspend fun refresh() {
        val owner = active ?: return
        reads.withLock { if (owns(owner)) readPage(owner) }
    }

    override suspend fun move(grant: ActivityGrant, forward: Boolean) {
        val owner = active ?: return
        reads.withLock {
            if (!isCurrent(grant) || owner.grant !== grant) return@withLock
            if (forward) {
                val next = owner.next ?: return@withLock
                if (next in owner.cursors) return@withLock
                owner.cursors.add(next)
            } else {
                if (owner.cursors.size == 1) return@withLock
                owner.cursors.removeAt(owner.cursors.lastIndex)
            }
            owner.grant = ActivityGrant()
            owner.next = null
            _state.value = ActivityState.Loading
            readPage(owner)
        }
    }

    private suspend fun readPage(owner: Visible) {
        val view = owner.view
        val cursor = owner.cursors.last()
        if (_state.value !is ActivityState.Loaded) _state.value = ActivityState.Loading
        try {
            val now = epochNowMs()
            val entries: List<ActivityEntry>
            val runs: List<ActivityRun>
            val next: String?
            if (view == ActivityView.RUNS) {
                val page = owner.client.subagentList(SubagentListParams(
                    sessionId = runParent, limit = PAGE_LIMIT, cursor = cursor,
                ))
                val seen = mutableSetOf<String>()
                runs = page.runs.map { raw ->
                    check(RUN_ID.matches(raw.runId) && seen.add(raw.runId) && raw.parentSessionId.isNotBlank())
                    check(runParent == null || raw.parentSessionId == runParent)
                    ActivityRun(owner.grant, raw.toRunView().copy(resultPreview = null))
                }
                next = page.nextCursor
                entries = emptyList()
            } else {
                val page = owner.client.taskList(TaskListParams(limit = PAGE_LIMIT, cursor = cursor, states = view.states))
                val unique = page.tasks.groupingBy { it.taskId }.eachCount()
                entries = page.tasks.filter { unique[it.taskId] == 1 }.mapNotNull { it.toEntry(now, owner) }
                next = if (view == ActivityView.RECENT) null else page.nextCursor
                runs = emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (!owns(owner)) return
            // Cursors are opaque, local to one connection, mode and page history.
            owner.next = next?.takeIf { it.isNotBlank() && it !in owner.cursors }
            val recent = view == ActivityView.RECENT
            if (recent) hidden.retainAll(entries.map { it.recentKey() }.toSet())
            val visible = if (!recent) entries else entries.filterNot { it.recentKey() in hidden }
            val hiddenCount = if (recent) hidden.size else 0
            _state.value = if (entries.isEmpty() && runs.isEmpty() && cursor == null && owner.next == null)
                ActivityState.Empty
            else ActivityState.Loaded(visible, runs, view, owner.cursors.size, owner.next != null,
                owner.grant, hiddenCount)
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            if (!owns(owner)) return
            val failure = sessionsFailureOf(t)
            _state.value = ActivityState.Failed(realFailureMessage(failure), failure.retryable)
        }
    }

    override suspend fun inspect(run: ActivityRun): SubagentRunView? {
        val owner = active ?: return null
        fun visible() = owner.view == ActivityView.RUNS && isCurrent(run.grant) &&
            (_state.value as? ActivityState.Loaded)?.runs?.any {
                it.run.runId == run.run.runId && it.run.parentSessionId == run.run.parentSessionId &&
                    it.run.childSessionId == run.run.childSessionId
            } == true
        if (!visible()) return null
        val request = owner.scope.async {
            if (visible()) owner.client.subagentGet(SubagentGetParams(run.run.runId)).toRunView() else null
        }
        return try {
            val detail = request.await() ?: return null
            currentCoroutineContext().ensureActive()
            detail.takeIf {
                visible() && it.runId == run.run.runId && it.parentSessionId == run.run.parentSessionId &&
                    (run.run.childSessionId == null || run.run.childSessionId == it.childSessionId) &&
                    validRunPreview(it.resultPreview)
            }
        } finally { request.cancel() }
    }

    private fun cancellable(owner: Visible, entry: ActivityEntry): Boolean {
        val grant = entry.grant ?: return false
        if (!isCurrent(grant) || owner.grant !== grant || owner.readOnly || !entry.cancellable) return false
        return (_state.value as? ActivityState.Loaded)?.entries?.singleOrNull { it.id == entry.id }?.let {
            it.grant === grant && it.cancellable && it.startedAt == entry.startedAt &&
                it.sessionId == entry.sessionId && it.title == entry.title && it.childSessionId == entry.childSessionId
        } == true
    }

    override suspend fun sendToChild(entry: ActivityEntry, text: String): ChildDelivery? {
        val owner = active ?: return null
        val client = owner.client
        val catalog = client.catalogOwner.value ?: return null
        fun eligible() = entry.acceptsMessages && cancellable(owner, entry) &&
            (_state.value as? ActivityState.Loaded)?.entries?.any {
                it.id == entry.id && it.acceptsMessages
            } == true
        if (!eligible() || text.isBlank() || text.length > 2000 || !owner.pending.add(entry.id)) return null
        return try {
            val result = client.sendReviewedTaskMessage(
                vade.ui.protocol.SubagentMessageParams(entry.id, text), catalog, ::eligible,
            )
            when {
                !owns(owner) || owner.grant !== entry.grant -> null
                result.ok && result.delivery == "queued" -> ChildDelivery.Queued
                else -> ChildDelivery.Unknown
            }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            when ((failure as? VadeException)?.code) {
                VadeErrorCodes.UNSUPPORTED -> ChildDelivery.Unsupported
                VadeErrorCodes.READ_ONLY_SESSION -> {
                    owner.readOnly = true
                    ChildDelivery.ReadOnly
                }
                VadeErrorCodes.ORIGIN_MISMATCH -> ChildDelivery.Stale
                VadeErrorCodes.NOT_FOUND -> ChildDelivery.Missing
                else -> ChildDelivery.Unknown
            }
        } finally {
            owner.pending.remove(entry.id)
        }
    }

    override fun reviewCancel(entry: ActivityEntry): CancelTask? {
        val owner = active ?: return null
        return if (cancellable(owner, entry) && entry.id !in owner.pending) CancelTask(entry) else null
    }

    override suspend fun cancel(request: CancelTask): String? {
        val owner = active ?: return null
        val entry = request.entry
        if (request.used || !cancellable(owner, entry) || !owner.pending.add(entry.id)) return null
        request.used = true
        val pending = owner.scope.async {
            if (!cancellable(owner, entry)) null
            else owner.client.taskCancel(TaskCancelParams(entry.id, "用户在活动页取消"))
        }
        val uncertain = "未能确认取消结果，请刷新核对，不要重复提交。"
        try {
            val response = pending.await() ?: return null
            currentCoroutineContext().ensureActive()
            if (!owns(owner) || owner.grant !== entry.grant) return null
            val notice = when {
                !response.ok -> uncertain
                response.forced -> "Core 已停止等待，无法确认执行端已停止。"
                response.stateEnum == TaskState.CANCELLED -> "任务已取消。"
                response.stateEnum == TaskState.CANCELLING -> "已请求取消，请以任务的最新状态为准。"
                response.stateEnum == TaskState.COMPLETED -> "任务已经完成，没有取消已完成的操作。"
                response.stateEnum == TaskState.FAILED -> "任务已失败，没有再次执行。"
                else -> uncertain
            }
            return notice
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (!owns(owner) || owner.grant !== entry.grant) return null
            return when ((failure as? VadeException)?.code) {
                VadeErrorCodes.READ_ONLY_SESSION -> {
                    owner.readOnly = true
                    "当前连接只读，不能取消任务。"
                }
                VadeErrorCodes.NOT_FOUND -> "任务已不在当前列表，请刷新。"
                VadeErrorCodes.ORIGIN_MISMATCH -> "配对已更换，请重新连接后核对任务。"
                VadeErrorCodes.PERMISSION_DENIED -> "没有取消此任务的权限。"
                else -> uncertain
            }
        } finally {
            pending.cancel()
            // Exactly one write. Only read back on this owner, even if the
            // expanded row is no longer mounted or its reply did not arrive.
            owner.scope.launch {
                try {
                    if (owns(owner) && owner.grant === entry.grant) refresh()
                    if (owns(owner) && owner.grant === entry.grant && !owner.readOnly) {
                        delay(3_500)
                        if (owns(owner) && owner.grant === entry.grant) refresh()
                    }
                } finally { owner.pending.remove(entry.id) }
            }
        }
    }

    /** `TaskView` → [ActivityEntry]；`task_id` 为空就是一行画不出来的畸形数据，丢掉。 */
    private fun TaskView.toEntry(nowMs: Long, owner: Visible): ActivityEntry? {
        if (taskId.isBlank()) return null
        val state = stateEnum
        val rawState = this.state?.takeIf { it.isNotBlank() }
        val status = state.toStatus()
        val headline = name?.takeIf { it.isNotBlank() }
            ?: summary?.takeIf { it.isNotBlank() }
            ?: taskId
        val summaryLine = buildList {
            kind?.takeIf { it.isNotBlank() }?.let { add(KIND_LABELS[it] ?: it) }
            // 只有更细粒度的状态需要补充说明；普通状态已由标签呈现。
            when (state) {
                TaskState.WAITING_APPROVAL -> add("等待审批")
                TaskState.CANCELLING -> add("正在取消")
                else -> Unit
            }
            summary?.takeIf { it.isNotBlank() && it != headline }?.let { add(it) }
        }.joinToString(" · ")
        val start = startedAt
        val end = endedAt
        val duration = if (status == ActivityStatus.Running || status == ActivityStatus.Queued) elapsedMs
            else if (start != null && start >= 0 && end != null && end >= start) end - start else elapsedMs
        return ActivityEntry(
            id = taskId,
            title = headline,
            summary = summaryLine,
            status = status,
            progressPct = pct?.takeIf { it in 0..100 },
            logAvailable = logAvailable == true,
            grant = owner.grant,
            sessionId = sessionId?.takeIf { it.isNotBlank() },
            childSessionId = childSessionId?.takeIf { it.isNotBlank() },
            startedAt = startedAt,
            clock = elapsedMs?.takeIf { it >= 0 && status == ActivityStatus.Running }
                ?.let { vade.ui.pages.activity.ActivityElapsed(it) },
            acceptsMessages = kind == "subagent" && !childSessionId.isNullOrBlank() && childSessionId != sessionId,
            cancellable = !owner.readOnly && state in setOf(TaskState.RUNNING, TaskState.QUEUED, TaskState.WAITING_APPROVAL),
            timeLabel = startedAt?.let { relativeLabel(updatedAtMs = it, nowMs = nowMs) }.orEmpty(),
            durationLabel = duration?.let { durationLabel(it, running = status == ActivityStatus.Running) }.orEmpty(),
            sessionTitle = "",
            toolCount = 0,
            steps = emptyList(),
            failureReason = if (status == ActivityStatus.Failed) {
                if (state == TaskState.UNKNOWN) {
                    "core 报了一个本客户端不认识的状态（${rawState ?: "缺 state 字段"}）：不把它画成成功，" +
                        "请按 core 日志核对。"
                } else {
                    // task/list 没有错误正文（只有 state + retryable）：说清是哪个状态终止的，
                    // 不编一句 core 没说过的话。
                    "任务以状态 $rawState 结束${if (retryable == true) "（core 标记可重试）" else ""}。"
                }
            } else {
                null
            },
        )
    }

    private companion object {
        /** 一次最多取多少条任务（RFC-0007 §6.1 的服务端上限 200，页面一屏用不到那么多）。 */
        const val PAGE_LIMIT = 50
        val RUN_ID = Regex("run_[0-9a-fA-F]{32}")

        /** `kind` 的中文说法；未知 kind 原样显示（不吞、不改写）。 */
        val KIND_LABELS = mapOf("subagent" to "子代理", "job" to "作业")
    }
}

/** Neither unknown outcomes nor in-progress cancellation count as successful termination. */
internal fun TaskState.toStatus(): ActivityStatus = when (this) {
    TaskState.QUEUED, TaskState.WAITING_APPROVAL -> ActivityStatus.Queued
    TaskState.RUNNING, TaskState.CANCELLING -> ActivityStatus.Running
    TaskState.COMPLETED -> ActivityStatus.Completed
    TaskState.CANCELLED -> ActivityStatus.Cancelled
    TaskState.FAILED, TaskState.UNKNOWN -> ActivityStatus.Failed
}

/** `elapsed_ms` → 「已运行 2 分 04 秒」/「耗时 51 秒」。`<= 0` 不出标签（不编 0 秒）。 */
internal fun durationLabel(elapsedMs: Long, running: Boolean): String {
    if (elapsedMs <= 0L) return ""
    val totalSeconds = elapsedMs / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val text = when {
        minutes <= 0L -> "$seconds 秒"
        seconds == 0L -> "$minutes 分"
        else -> "$minutes 分 ${seconds.toString().padStart(2, '0')} 秒"
    }
    return if (running) "已运行 $text" else "耗时 $text"
}


/** C-05 subagent/get returns at most 500 Unicode scalar values, not 500 UTF-16 code units. */
internal fun validRunPreview(value: String?): Boolean {
    if (value == null) return true
    if (value.length > 1_000) return false
    var index = 0
    var count = 0
    while (index < value.length) {
        val current = value[index++]
        if (current.isHighSurrogate()) {
            if (index == value.length || !value[index++].isLowSurrogate()) return false
        } else if (current.isLowSurrogate()) return false
        if (++count > 500) return false
    }
    return true
}
