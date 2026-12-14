package vade.ui.pages.real

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import vade.ui.pages.activity.ActivityGrant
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
) : ActivitySource {

    private val _state = MutableStateFlow<ActivityState>(ActivityState.Loading)
    override val activities: StateFlow<ActivityState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false


    /** One cursor scope per connected, visible tab. Nothing retained after leaving it. */
    private class Visible(val client: VadeClient, val scope: CoroutineScope) {
        val grant = ActivityGrant()
    }
    private var active: Visible? = null
    private val reads = Mutex()

    override suspend fun whileVisible() {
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
            val owner = Visible(current, CoroutineScope(context + SupervisorJob(context[Job])))
            active = owner
            try {
                // Treat events only as invalidation. Collapse a whole burst to one authoritative task/list;
                // never put event payloads directly into rows or fetch logs for unopened tasks.
                val updates = Channel<Unit>(Channel.CONFLATED)
                coroutineScope {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        current.events.collect { event ->
                            if (event is TaskStarted || event is TaskStatus ||
                                event is TaskProgress || event is TaskFinished) updates.trySend(Unit)
                        }
                    }
                    refresh()
                    for (ignored in updates) {
                        delay(500)
                        updates.tryReceive()
                        refresh()
                    }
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

    override suspend fun refresh() = reads.withLock {
        val owner = active ?: return@withLock
        val client = owner.client
        if (!owns(owner)) return@withLock
        // 已有行在屏上时不闪空（stale-while-revalidate，与会话列表同一条口径）。
        if (_state.value !is ActivityState.Loaded) _state.value = ActivityState.Loading
        try {
            val now = epochNowMs()
            val tasks = client.taskList(TaskListParams(limit = PAGE_LIMIT)).tasks
            currentCoroutineContext().ensureActive()
            if (!owns(owner)) return@withLock
            val unique = tasks.groupingBy { it.taskId }.eachCount()
            val entries = tasks.filter { unique[it.taskId] == 1 }.mapNotNull { it.toEntry(now) }
            _state.value = if (entries.isEmpty()) ActivityState.Empty else ActivityState.Loaded(entries)
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            if (!owns(owner)) return@withLock
            val failure = sessionsFailureOf(t)
            // ActivityState.Failed 没有 kind 字段：把「不支持」写进文案，重试与否仍是 false，
            // 用户不会对着一个永远成功的按钮猛点。
            _state.value = ActivityState.Failed(
                message = realFailureMessage(failure),
                retryable = failure.retryable,
            )
        }
    }

    /** `TaskView` → [ActivityEntry]；`task_id` 为空就是一行画不出来的畸形数据，丢掉。 */
    private fun TaskView.toEntry(nowMs: Long): ActivityEntry? {
        if (taskId.isBlank()) return null
        val state = stateEnum
        val rawState = this.state?.takeIf { it.isNotBlank() }
        val status = state.toStatus()
        val headline = name?.takeIf { it.isNotBlank() }
            ?: summary?.takeIf { it.isNotBlank() }
            ?: taskId
        val summaryLine = buildList {
            kind?.takeIf { it.isNotBlank() }?.let { add(KIND_LABELS[it] ?: it) }
            // 顶层 summary 已当标题用了就不再重复；状态的**原词**永远带上（保留细分状态）。
            rawState?.let { add("状态 $it") }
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
            grant = active?.grant,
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
