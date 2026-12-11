package vade.ui.pages.real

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

/**
 * 真 [ActivitySource]：`task/list`（RFC-0007 §6.1）→ 时间线行。
 *
 * ## 为什么是 `task/list` 而不是事件流
 *
 * 活动页要的是「**已经发生过什么**」，是读，不是订阅：`task/list` 的 `subagent_runs` /
 * `tasks` 表是生命周期的真相（事件只是增量）。本棒不挂事件流，页面 `refresh()` 一次读一次，
 * 语义与假源逐字一致。实时刷新（turn.* / task.* 事件 → 重读）属于事件接线那一棒。
 *
 * ## core 字段 → 状态字段
 *
 * | core（`task/list`，[TaskView]） | 状态（[ActivityEntry]） | 说明 |
 * |---|---|---|
 * | `task_id` | `id` | 空串行直接丢 |
 * | `name` | `title` | 缺失时退 `summary`，再退 `task_id`（三者都是 core 的原话，不编） |
 * | `kind` + `state` | `summary` | 「子代理 · running」这类，**状态原词**保留，四态压缩后仍可核对 |
 * | `state` | `status` | 四态压缩见 [toStatus] |
 * | `started_at` | `timeLabel` | 用全仓唯一一份 [relativeLabel] |
 * | `elapsed_ms` | `durationLabel` | 运行中「已运行 X」，已结束「耗时 X」 |
 * | `session_id` / `child_session_id` | —— | 本状态类型只有 `sessionTitle`（要标题），不拿 id 冒充标题 |
 * | —— | `sessionTitle` | **恒空**：`task/list` 不带会话标题，编一个就是假数据 |
 * | —— | `toolCount` | 恒 `0`：`task/list` 没有工具计数（那是 `task/log_tail` 的内容） |
 * | —— | `steps` | 恒空：每一步的工具调用要 `task/log_tail`，列表页每行一次 RPC 不可接受 |
 *
 * `steps` 空 = 展开后只有失败原因或什么都没有，与状态类型的 KDoc 一致（「空表 = 展开只有
 * failureReason 或什么都没有」）；页面不会画一条空明细。
 */
class RealActivitySource internal constructor(
    private val link: RealCoreLink,
) : ActivitySource {

    private val _state = MutableStateFlow<ActivityState>(ActivityState.Loading)
    override val activities: StateFlow<ActivityState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false

    override suspend fun refresh() {
        // 已有行在屏上时不闪空（stale-while-revalidate，与会话列表同一条口径）。
        if (_state.value !is ActivityState.Loaded) _state.value = ActivityState.Loading
        try {
            val client = link.client()
            val now = epochNowMs()
            val tasks = client.taskList(TaskListParams(limit = PAGE_LIMIT)).tasks
            val entries = tasks.mapNotNull { it.toEntry(now) }
            _state.value = if (entries.isEmpty()) ActivityState.Empty else ActivityState.Loaded(entries)
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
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
            // 顶层 summary 已当标题用了就不再重复；状态的**原词**永远带上（四态是压缩过的）。
            rawState?.let { add("状态 $it") }
            summary?.takeIf { it.isNotBlank() && it != headline }?.let { add(it) }
        }.joinToString(" · ")
        return ActivityEntry(
            id = taskId,
            title = headline,
            summary = summaryLine,
            status = status,
            timeLabel = startedAt?.let { relativeLabel(updatedAtMs = it, nowMs = nowMs) }.orEmpty(),
            durationLabel = elapsedMs?.let { durationLabel(it, running = status == ActivityStatus.Running) }.orEmpty(),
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

/**
 * `task.state`（RFC-0007 §4.2 七个值）→ 页面四态。
 *
 * 压缩规则（每一档都能在行上核对：`summary` 里带状态原词）：
 *  - `queued` / `waiting_approval` → [ActivityStatus.Queued]：都在「没开始跑」这一档；
 *  - `running` / `cancelling` → [ActivityStatus.Running]：还在飞，还可能被停；
 *  - `completed` → [ActivityStatus.Completed]；
 *  - `failed` / `cancelled` / 未知 → [ActivityStatus.Failed]：**未完成就是未完成**，
 *    绝不把 `cancelled` 或未认识的状态画成成功。
 */
private fun TaskState.toStatus(): ActivityStatus = when (this) {
    TaskState.QUEUED, TaskState.WAITING_APPROVAL -> ActivityStatus.Queued
    TaskState.RUNNING, TaskState.CANCELLING -> ActivityStatus.Running
    TaskState.COMPLETED -> ActivityStatus.Completed
    TaskState.FAILED, TaskState.CANCELLED, TaskState.UNKNOWN -> ActivityStatus.Failed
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
