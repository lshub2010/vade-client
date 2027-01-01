package vade.ui.pages.activity

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import vade.ui.protocol.TaskLogTailResult
import vade.ui.subagent.SubagentRunView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 活动页只读一个状态流。任务和独立子代理运行记录有各自的查询与身份，不能互作 ID。
 *
 * 四态互斥，与 `pages/sessions/SessionsSource` 同一口径：
 *
 * | 状态 | 说的是什么 | 不是 |
 * |------|-----------|------|
 * | [ActivityState.Loading] | 还没读到，读取在飞 | 不是「没有活动」 |
 * | [ActivityState.Loaded] | 读到了，有行 | —— |
 * | [ActivityState.Empty] | 读到了，答案就是空 | 不是失败 |
 * | [ActivityState.Failed] | 读失败 | 不是空列表 |
 */
interface ActivitySource {

    /** 时间线状态。页面只读这一个流。 */
    val activities: StateFlow<ActivityState>

    /** 是否假数据（决定页面画不画「假数据」提示）。默认 `false` = 按真源对待。 */
    val isFake: Boolean get() = false

    /** 重读一次（首读 / 重试都走这里）。 */
    suspend fun refresh()

    /** Active tab only. Real sources release their cursor scope as the tab leaves composition. */
    suspend fun whileVisible() { refresh() }

    /** View changes dispose the old connection grant and all page cursors. */
    val views: Boolean get() = false
    val lastView: ActivityView get() = ActivityView.TASKS
    suspend fun whileVisible(view: ActivityView) { whileVisible() }
    suspend fun move(grant: ActivityGrant, forward: Boolean) {}
    fun isCurrent(grant: ActivityGrant): Boolean = false
    suspend fun inspect(run: ActivityRun): SubagentRunView? = null
    fun reviewCancel(entry: ActivityEntry): CancelTask? = null
    suspend fun cancel(request: CancelTask): String? = null
    suspend fun sendToChild(entry: ActivityEntry, text: String): ChildDelivery? = null
    /** Visibility only. Neither method deletes server history or task output. */
    fun hideRecent(page: ActivityState.Loaded): Boolean = false
    suspend fun restoreRecent(page: ActivityState.Loaded) {}

    /** Read-only, explicitly opened task. Null = stale grant or source without a log channel. */
    suspend fun logTail(entry: ActivityEntry, cursor: String?): TaskLogTailResult? = null
}

enum class ActivityView(val label: String, internal val states: List<String>? = null) {
    TASKS("全部任务"),
    LIVE("进行中", listOf("queued", "running", "waiting_approval", "cancelling")),
    RECENT("最近结束", listOf("completed", "failed", "cancelled")),
    RUNS("子代理运行"),
}

/** A run is not a task. Keep the preview out of the list, and never call task/cancel with a run ID. */
data class ActivityRun internal constructor(val grant: ActivityGrant, val run: SubagentRunView) {
    val clock = if (run.state == vade.ui.subagent.SubagentState.RUNNING ||
        run.state == vade.ui.subagent.SubagentState.SPAWNED) ActivityElapsed(run.durationMs) else null
}

enum class ChildDelivery(val label: String) {
    Queued("已加入子会话队列。"),
    Unknown("发送结果未确认，请先核对子会话。"),
    Unsupported("此 Core 未启用子代理消息。"),
    ReadOnly("当前连接只读。"),
    Stale("配对已变更，请重新连接。"),
    Missing("任务或子会话已不可用。"),
}

/** One explicit confirmation bound to a single live row. Never persist or replay. */
class CancelTask internal constructor(internal val entry: ActivityEntry) {
    internal var used = false
    val question: String get() = "取消任务「${entry.title}」？子任务也可能受影响。已完成的操作不会撤销。"
}

/** Opaque lifetime identity; not an access token and never persisted or sent to Core. */
@Immutable
class ActivityGrant internal constructor()

/** 一次任务 / 工具调用的运行状态。各值互斥，页面各有各的标签与色调。 */
enum class ActivityStatus {
    /** 正在跑：有进度、可能还能停。 */
    Running,

    /** 排队等一个空闲槽位。 */
    Queued,

    /** 跑完了，成功。 */
    Completed,

    /** 跑完了，失败（行上带原因）。 */
    Failed,

    /** Explicit server terminal state. A cancellation is not a failed task. */
    Cancelled,
}

/** 时间线上的一步（工具调用、子代理一步、压缩事件…）。 */
@Immutable
data class ActivityStep(
    val id: String,
    val label: String,
    val timeLabel: String,
    val ok: Boolean = true,
)

/**
 * 时间线一行。
 *
 * @param title 一句话说清这次活动做了什么（会话标题 / 工具名 + 参数摘要）。
 * @param summary 副标题（模型、工具、来源会话）。空串 = 真源没给，不编。
 * @param durationLabel 已运行时长 / 总时长，例如「12 秒」「2 分 04 秒」。
 * @param toolCount 涉及的工具调用数（0 = 不显示）。
 * @param steps 展开后的明细步骤；空表 = 展开只有 [failureReason] 或什么都没有。
 * @param failureReason 失败原因（只在 [status] == [ActivityStatus.Failed] 时有值）。
 */
@Immutable
data class ActivityEntry(
    val id: String,
    val title: String,
    val summary: String = "",
    val status: ActivityStatus,
    val timeLabel: String = "",
    val durationLabel: String = "",
    val sessionTitle: String = "",
    val toolCount: Int = 0,
    val steps: List<ActivityStep> = emptyList(),
    val failureReason: String? = null,
    val progressPct: Int? = null,
    val logAvailable: Boolean = false,
    val grant: ActivityGrant? = null,
    val sessionId: String? = null,
    val childSessionId: String? = null,
    val cancellable: Boolean = false,
    val acceptsMessages: Boolean = false,
    val startedAt: Long? = null,
    val clock: ActivityElapsed? = null,
)

/** 活动时间线的状态。 */
sealed interface ActivityState {

    /** 首读在飞。**不能**画成空态。 */
    data object Loading : ActivityState

    /** 读到了。 */
    data class Loaded(
        val entries: List<ActivityEntry>,
        val runs: List<ActivityRun> = emptyList(),
        val view: ActivityView = ActivityView.TASKS,
        val page: Int = 1,
        val hasMore: Boolean = false,
        val grant: ActivityGrant? = null,
        val hiddenCount: Int = 0,
    ) : ActivityState

    /** 读到了，答案是空（core 真的没有活动记录）。 */
    data object Empty : ActivityState

    /** 读失败。[retryable] 决定重试有没有意义（超时 = 有；方法不支持 = 没有）。 */
    data class Failed(val message: String, val retryable: Boolean) : ActivityState
}

/** [ActivityState.Loaded] 里各状态的条数（页面顶部的汇总药丸用，纯函数）。 */
fun ActivityState.counts(): Map<ActivityStatus, Int> {
    val entries = (this as? ActivityState.Loaded)?.entries.orEmpty()
    return ActivityStatus.entries.associateWith { status -> entries.count { it.status == status } }
}

/** [FakeActivitySource] 停在哪个状态上。 */
enum class FakeActivityScenario {
    /** 正常夹具：1 运行中 / 3 已完成 / 1 失败。 */
    Fixtures,

    /** 读到了，但一条活动都没有。 */
    Empty,

    /** 读失败，可重试。 */
    FailedRetryable,
}

/**
 * 假数据源：让 [ActivityPage] 能独立渲染。
 *
 * 所有条目都只在本进程内存里，且 [isFake] 为 `true` —— 页面必须写明「假数据」。
 *
 * @param scenario 停在某个状态（展厅 / 截图用）。
 * @param loadDelayMs 首读延迟：`0` = 立即答完（截图不抖），`>0` = 能看见骨架屏。
 */
class FakeActivitySource(
    private val scenario: FakeActivityScenario = FakeActivityScenario.Fixtures,
    private val loadDelayMs: Long = 0L,
) : ActivitySource {

    private val _state = MutableStateFlow<ActivityState>(ActivityState.Loading)
    override val activities: StateFlow<ActivityState> = _state.asStateFlow()
    override val isFake: Boolean = true

    private var reloads = 0

    override suspend fun refresh() {
        _state.value = ActivityState.Loading
        if (loadDelayMs > 0) delay(loadDelayMs)
        reloads += 1
        _state.value = when (scenario) {
            FakeActivityScenario.Empty -> ActivityState.Empty
            FakeActivityScenario.FailedRetryable -> ActivityState.Failed(
                message = "TIMEOUT：core 在 10 秒内没有回包（第 $reloads 次读取）",
                retryable = true,
            )
            FakeActivityScenario.Fixtures -> ActivityState.Loaded(fixtureEntries())
        }
    }
}

/** 夹具：5 条，覆盖四个状态与「步骤明细 / 失败原因 / 无摘要」几种形状。 */
private fun fixtureEntries(): List<ActivityEntry> = listOf(
    ActivityEntry(
        id = "a-running",
        title = "正在改写分页器",
        summary = "工具调用 · apply_patch",
        status = ActivityStatus.Running,
        timeLabel = "刚刚开始",
        durationLabel = "已运行 46 秒",
        sessionTitle = "把分页器换回游标",
        toolCount = 3,
        steps = listOf(
            ActivityStep("s1", "读取 pages/List.kt", "12 秒前"),
            ActivityStep("s2", "运行 grep cursor", "8 秒前"),
            ActivityStep("s3", "apply_patch（等待中）", "正在执行", ok = true),
        ),
    ),
    ActivityEntry(
        id = "a-done-1",
        title = "构建缓存排查",
        summary = "子代理 · build-doctor",
        status = ActivityStatus.Completed,
        timeLabel = "12 分钟前",
        durationLabel = "耗时 3 分 12 秒",
        sessionTitle = "CI 构建缓存为什么一直失效",
        toolCount = 7,
        steps = listOf(
            ActivityStep("s1", "读取 gradle.properties", "12 分钟前"),
            ActivityStep("s2", "比对 cache key", "11 分钟前"),
            ActivityStep("s3", "输出结论（3 条建议）", "10 分钟前"),
        ),
    ),
    ActivityEntry(
        id = "a-done-2",
        title = "第三轮 UI 盘点",
        summary = "对话回合 · 14 条消息",
        status = ActivityStatus.Completed,
        timeLabel = "1 小时前",
        durationLabel = "耗时 6 分 40 秒",
        sessionTitle = "第三轮 UI 盘点",
        toolCount = 0,
    ),
    ActivityEntry(
        id = "a-failed",
        title = "运行 wasm 冒烟测试",
        summary = "工具调用 · shell",
        status = ActivityStatus.Failed,
        timeLabel = "2 小时前",
        durationLabel = "耗时 51 秒",
        sessionTitle = "Wasm 上的 backdrop 支持情况",
        toolCount = 2,
        steps = listOf(
            ActivityStep("s1", "启动 headless 浏览器", "2 小时前"),
            ActivityStep("s2", "断言像素差异", "2 小时前", ok = false),
        ),
        failureReason = "断言失败：画面与基线偏差 4.2%（阈值 1%）；canvas 后端没有像素验证。",
    ),
    ActivityEntry(
        id = "a-queued",
        title = "等待审批：删除旧快照",
        summary = "需要人工确认的工具调用",
        status = ActivityStatus.Queued,
        timeLabel = "队列第 1 位",
        durationLabel = "尚未开始",
        sessionTitle = "旧版迁移脚本（已归档）",
        toolCount = 1,
    ),
)
