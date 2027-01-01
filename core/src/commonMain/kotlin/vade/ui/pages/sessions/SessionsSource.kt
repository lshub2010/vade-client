package vade.ui.pages.sessions

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.data.VadeErrorCategory
import vade.ui.data.loadErrorCategoryOf
import vade.ui.protocol.VadeException
import vade.ui.protocol.isMethodMissing

/**
 * 会话列表页的数据缝（第 3A 棒**定义**，不实现真数据 —— 真源是第 5 棒）。
 *
 * 形状是刻意的：页面只认 [SessionsState] 这一个状态流，不认 `SessionSource`、不认协议、
 * 不认 `vade.ui.shell`。真源接线时只要让数据层实现 [SessionsSource]（`refresh()` /
 * `newSession()` 各投影一次调用），页面一行不用改。
 *
 * ## 四态 + 一个「已经读到」态，含义互斥
 *
 * | 状态 | 说的是什么 | 不是 |
 * |------|-----------|------|
 * | [SessionsState.Loading] | 还没读到，读取在飞 | 不是「没有会话」 |
 * | [SessionsState.Loaded] | 读到了（可能是 0 组） | —— |
 * | [SessionsState.Empty] | 读到了，答案就是**空** | 不是失败、不是未配对 |
 * | [SessionsState.Failed] | 读失败（分可重试 / 不可重试） | 不是空列表 |
 * | [SessionsState.Unpaired] | **没有数据源**（首次运行 / 凭据被拒） | 不是「core 上没有会话」 |
 *
 * 这条分界是子代理盘点里点名的「最容易丢的功能」：失败 ≠ 空 ≠ 不支持。三种状态在
 * [ListStatusBanner] 里有**三套不同的图标 + 文案**（见那个文件的分支）。
 *
 * ## 与旧实现的取舍（写进报告）
 *
 *  - 旧 `SessionSummary` 的 `bucket: TimeBucket` 时间桶分组，在本棒换成**用户分组**
 *    （folder 式单归属，与 `session/group.*` 契约一致）；置顶仍在组内排最前，
 *    组内按 `updatedAt` 降序。理由：本棒的长按菜单整条链（改图标 / 改颜色 / 重命名 /
 *    删除分组）作用的对象必须是用户分组 —— 时间桶没有图标、颜色、名字，也就没有那条链。
 *  - 未读数从旧实现的**布尔** `unread` 升级成 [SessionItem.unreadCount]：本棒要求列表项
 *    显示「未读数」，布尔画不出数字；`0` = 没有未读，`>0` = 显示计数徽标。
 */
interface SessionsSource {

    /** 列表状态。页面只读这一个流。 */
    val sessions: StateFlow<SessionsState>

    /**
     * 本仓 #3A 棒里唯一会答 `true` 的是 [FakeSessionsSource]；页面用它决定要不要画
     * 「假数据」那条横幅（`ListStatusBanner(fixture = …)`）。
     *
     * 默认 `false`：任何没表态的源都按真源处理 —— 假数据提示绝不能出现在真数据上。
     */
    val isFake: Boolean get() = false

    /**
     * 重读一次列表：首读、失败后的重试、事件触发的刷新都走这里。
     *
     * 实现必须遵守两条：已经在屏上的行在刷新期间**不闪空**（stale-while-revalidate），
     * 失败时**保留**旧行并落到 [SessionsState.Failed]（旧行 + 失败横幅，而不是空列表）。
     */
    suspend fun refresh()

    /** 新建会话；成功后由实现侧把新行送进 [sessions]（本棒只做本地占位）。 */
    suspend fun newSession()
}

/** 列表的四种「说明数据现状」的状态 + 已加载态。 */
sealed interface SessionsState {

    /** 首读在飞（或刷新时本来就没有行可留）。**不能**画成空态。 */
    data object Loading : SessionsState

    /** 读到了。组可以为空表（空表 ≠ 失败，见 [Empty] 的说明）。 */
    data class Loaded(val groups: List<SessionGroup>) : SessionsState

    /**
     * 读到了，答案是空。与 [Loading]（还没读到）和 [Unpaired]（没有数据源）三态互斥 ——
     * 三者分别画「骨架屏」「空态引导」「未配对引导」，文案与图标都不同。
     */
    data object Empty : SessionsState

    /**
     * 读失败。
     *
     * @param message 传输/协议原话（分类结论由 [kind] 与 [retryable] 决定，不拼进 message）。
     * @param retryable 重试是否**有意义**（可重试 / 需要重连 = true；方法不支持 / 参数错 = false）。
     * @param kind 失败的种类，决定图标与标题。默认 [FailureKind.Read]。这是对任务书里
     *   `Failed(message, retryable)` 的**唯一增量**：`-32601`（方法不支持）与一般读失败必须
     *   能分开画（不同文案 + 不同图标），否则「不支持」会被说成「出错」，用户会一直点重试。
     */
    data class Failed(
        val message: String,
        val retryable: Boolean,
        val kind: FailureKind = FailureKind.Read,
    ) : SessionsState

    /**
     * 没有数据源：首次运行（从未配对）或凭据被拒。
     *
     * @param lostRealData `true` = **曾经**有真数据，现在因为凭据/连接失效看不到了；
     *   `false` = 从来没连上过。两者文案不同：前者必须说清「不是会话被删了」，
     *   后者是「还没有配对」的引导。
     */
    data class Unpaired(val lostRealData: Boolean) : SessionsState
}

/** [SessionsState.Failed] 的两种「不一样」：读失败 vs 方法不支持。 */
enum class FailureKind {

    /** 普通读失败（超时 / 断线 / 内部错误…）。 */
    Read,

    /** core 没有这个方法（`-32601` / `NOT_FOUND + unknown method`）。重试永远不会变好。 */
    Unsupported,
}

/**
 * 一个分组（用户分组，folder 式单归属）。
 *
 * @param isDefault 「未分组」兜底桶：`groupId == null` 的会话都归在这里。它不是服务端上的
 *   一个真实分组记录，所以改名/改图标/改颜色/删除对它**全部禁用**（见 `GroupMenu`）。
 */
@Immutable
data class SessionGroup(
    val id: String,
    val title: String,
    val iconName: String? = null,
    val colorHex: String? = null,
    val isDefault: Boolean = false,
    val sessions: List<SessionItem> = emptyList(),
)

/** 列表一行（会话）。 */
@Immutable
data class SessionItem(
    val id: String,
    val title: String,
    /** 最后一条消息摘要。空串 = 真源没给（**不编内容**，也就不画那一行）。 */
    val preview: String = "",
    /** 时间标签（「刚刚」「昨天」…）。空串 = 真源缺 `updated_at`，不编时间。 */
    val updatedLabel: String = "",
    /** 组内排序键，越大越新。 */
    val updatedAt: Long = 0L,
    /** 未读数。`0` = 无未读；`>0` = 行尾计数徽标（**不是**布尔）。 */
    val unreadCount: Int = 0,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    /** `null` = 未分组（进 [SessionGroup.isDefault] 那个桶）。 */
    val groupId: String? = null,
    /** 本地新建、尚未被权威列表接管的占位行。 */
    val isDraft: Boolean = false,
    /** Terminal transcript lifecycle is independent of archive/pin status. */
    val closed: Boolean = false,
)

/** 「未分组」兜底桶的 id / 标题（列表页与菜单共用这一份）。 */
const val DEFAULT_GROUP_ID: String = "default"
const val DEFAULT_GROUP_TITLE: String = "未分组"

/**
 * 分组**写**动作的窄接口（本棒只由 [FakeSessionsSource] 实现）。
 *
 * 与 [SessionsSource] 分开是有意的：读与写是两条缝，第 5 棒接真数据时可以只实现读，
 * 菜单里的写动作拿到 `null` 就整条禁用（而不是点了没反应）。
 */
interface SessionGroupActions {

    /** `session/group.assign`；[groupId] 为 `null` = 移出分组。 */
    suspend fun moveSession(sessionId: String, groupId: String?)

    /** `session/group.update(name=…)`。 */
    suspend fun renameGroup(groupId: String, title: String)

    /** `session/group.update(icon=…)`；`null` = 清除图标。 */
    suspend fun setGroupIcon(groupId: String, iconName: String?)

    /** `session/group.update(color=…)`；`null` = 清除强调色。 */
    suspend fun setGroupColor(groupId: String, colorHex: String?)

    /**
     * `session/group.delete` —— **只删组不删会话**：组内会话的 `groupId` 置 `null`，
     * 它们回到「未分组」。实现必须保证会话行一条不少。
     */
    suspend fun deleteGroup(groupId: String)
}

/**
 * 异常 → [SessionsState.Failed]，分类结论全仓只有一份（[loadErrorCategoryOf]）。
 *
 * `-32601` / `NOT_FOUND + unknown method` 走 [FailureKind.Unsupported]，`retryable = false`；
 * 其余按 C-04 四桶判：可重试 / 需要重连 → 可重试，需要用户操作 / 致命 → 不可重试。
 *
 * **不吞异常**：调用方仍然把结果落到 [SessionsState.Failed]，绝不改成空列表。
 */
fun sessionsFailureOf(error: Throwable): SessionsState.Failed {
    if (error is VadeException && error.isMethodMissing()) {
        return SessionsState.Failed(
            message = error.message ?: "core 未注册 session/list",
            retryable = false,
            kind = FailureKind.Unsupported,
        )
    }
    val category = loadErrorCategoryOf(error)
    return SessionsState.Failed(
        message = error.message ?: error::class.simpleName ?: "unknown error",
        retryable = category == VadeErrorCategory.Retryable || category == VadeErrorCategory.NeedsReconnect,
        kind = FailureKind.Read,
    )
}

/** 一个用户的真实分组记录（读模型，投影成 [SessionGroup] 时用）。 */
@Immutable
data class GroupRecord(
    val id: String,
    val title: String,
    val iconName: String? = null,
    val colorHex: String? = null,
)

/**
 * 分组记录 + 会话行 → 页面要画的组表。纯函数（可单测，不碰组合）。
 *
 * 规则：
 *  1. 记录顺序即组顺序；「未分组」永远排在最后（它是兜底桶，不是用户排出来的一个分类）；
 *  2. `groupId` 为 `null`、或指向一条**不存在的记录**的行，都落进「未分组」——
 *     查不到组时不丢行（丢行的另一种写法叫「数据凭空消失」）；
 *  3. 组内排序：置顶优先，其次 `updatedAt` 降序。
 */
fun sessionsGroups(records: List<GroupRecord>, rows: List<SessionItem>): List<SessionGroup> {
    val known = records.map { it.id }.toSet()
    val byGroup = rows.groupBy { row ->
        row.groupId?.takeIf { it in known }
    }
    val buckets = records.map { record ->
        SessionGroup(
            id = record.id,
            title = record.title,
            iconName = record.iconName,
            colorHex = record.colorHex,
            sessions = sortSessions(byGroup[record.id].orEmpty()),
        )
    }
    val ungrouped = sortSessions(byGroup[null].orEmpty())
    return buckets + SessionGroup(
        id = DEFAULT_GROUP_ID,
        title = DEFAULT_GROUP_TITLE,
        isDefault = true,
        sessions = ungrouped,
    )
}

/** 组内排序：置顶优先，其次按 [SessionItem.updatedAt] 降序。 */
fun sortSessions(sessions: List<SessionItem>): List<SessionItem> =
    sessions.sortedWith(
        compareByDescending<SessionItem> { it.pinned }.thenByDescending { it.updatedAt },
    )

/** 一行属于哪个组（查不到就归兜底桶），菜单据此决定哪些动作可用。 */
fun groupOf(session: SessionItem, groups: List<SessionGroup>): SessionGroup? =
    groups.firstOrNull { it.id == session.groupId }
        ?: groups.firstOrNull { it.isDefault }

/**
 * 假数据源：让 [SessionsPage] 能**独立渲染**（本棒不接真 core）。
 *
 * 同时实现 [SessionGroupActions]，于是长按菜单的整条链在假数据上真的能跑通
 * （改分组 / 改图标 / 改颜色 / 重命名 / 删组 → 会话回到未分组）。所有改动都只在本进程内存里，
 * 且 [isFake] 为 `true` —— 界面必须写明「假数据」。
 *
 * @param scenario 让页面停在某个状态上（展厅 / 截图 / 单测各取所需）。
 * @param loadDelayMs 首读延迟：`0` = 立即答完（CI 截图不抖），`>0` = 能看见骨架屏。
 */
class FakeSessionsSource(
    private val scenario: FakeScenario = FakeScenario.Fixtures,
    private val loadDelayMs: Long = 0L,
) : SessionsSource, SessionGroupActions {

    private val _state = MutableStateFlow<SessionsState>(SessionsState.Loading)
    override val sessions: StateFlow<SessionsState> = _state.asStateFlow()
    override val isFake: Boolean = true

    private val records = fixtureGroupRecords().toMutableList()
    private val rows = fixtureRows().toMutableList()
    private var created = 0

    private fun emitLoaded() {
        _state.value = SessionsState.Loaded(sessionsGroups(records, rows))
    }

    override suspend fun refresh() {
        // 已有行在屏上就不闪空（stale-while-revalidate，与旧 loader 同一条口径）。
        if (_state.value !is SessionsState.Loaded) _state.value = SessionsState.Loading
        if (loadDelayMs > 0) delay(loadDelayMs)
        _state.value = when (scenario) {
            FakeScenario.FailedRetryable -> SessionsState.Failed(
                message = "TIMEOUT：core 在 10s 内没有回包",
                retryable = true,
            )

            FakeScenario.FailedUnsupported -> SessionsState.Failed(
                message = "NOT_FOUND：unknown method 'session/list'",
                retryable = false,
                kind = FailureKind.Unsupported,
            )

            FakeScenario.FirstRun -> SessionsState.Unpaired(lostRealData = false)
            FakeScenario.LostRealData -> SessionsState.Unpaired(lostRealData = true)
            // Empty 与 Fixtures 必须分开：夹具恒为 9 行，合在一起时 rows.isEmpty()
            // 永远为假 —— 选「空」实际得到「9 行」，空态在假源上根本复现不出来。
            FakeScenario.Empty -> SessionsState.Empty
            FakeScenario.Fixtures ->
                if (rows.isEmpty()) SessionsState.Empty else SessionsState.Loaded(sessionsGroups(records, rows))
        }
    }

    override suspend fun newSession() {
        // 没有数据源时新建只会失败：**不伪造**一个本地会话（旧实现 P1-6 的同一口径）。
        if (_state.value is SessionsState.Unpaired) return
        created += 1
        rows += SessionItem(
            id = "local-new-$created",
            title = if (created == 1) "新会话" else "新会话 $created",
            preview = "",
            updatedLabel = "刚刚",
            updatedAt = 9_000L + created,
            isDraft = true,
        )
        emitLoaded()
    }

    override suspend fun moveSession(sessionId: String, groupId: String?) {
        val index = rows.indexOfFirst { it.id == sessionId }
        if (index < 0) return
        rows[index] = rows[index].copy(groupId = groupId)
        emitLoaded()
    }

    override suspend fun renameGroup(groupId: String, title: String) {
        val index = records.indexOfFirst { it.id == groupId }
        if (index < 0) return
        records[index] = records[index].copy(title = title.trim().ifEmpty { records[index].title })
        emitLoaded()
    }

    override suspend fun setGroupIcon(groupId: String, iconName: String?) {
        val index = records.indexOfFirst { it.id == groupId }
        if (index < 0) return
        records[index] = records[index].copy(iconName = iconName)
        emitLoaded()
    }

    override suspend fun setGroupColor(groupId: String, colorHex: String?) {
        val index = records.indexOfFirst { it.id == groupId }
        if (index < 0) return
        records[index] = records[index].copy(colorHex = colorHex)
        emitLoaded()
    }

    override suspend fun deleteGroup(groupId: String) {
        records.removeAll { it.id == groupId }
        // 删组不删会话：组内会话的 groupId 置 null ⇒ 它们出现在「未分组」里。
        for (index in rows.indices) {
            if (rows[index].groupId == groupId) rows[index] = rows[index].copy(groupId = null)
        }
        emitLoaded()
    }
}

/** [FakeSessionsSource] 停在哪个状态上（只影响首读/重读，不影响菜单动作）。 */
enum class FakeScenario {
    /** 正常假数据（3 组 / 9 行）。 */
    Fixtures,

    /** 读到了，但一条会话都没有。 */
    Empty,

    /** 读失败，可重试（超时）。 */
    FailedRetryable,

    /** core 没有 session/list（`-32601` 一类的「不支持」）。 */
    FailedUnsupported,

    /** 首次运行：从未配对。 */
    FirstRun,

    /** 凭据被拒：曾经有真数据，现在看不到。 */
    LostRealData,
}

/** 假数据的分组记录（3 条：工作 / 研究，外加兜底「未分组」由 [sessionsGroups] 补）。 */
private fun fixtureGroupRecords(): List<GroupRecord> = listOf(
    GroupRecord(id = "g-work", title = "工作", iconName = "briefcase", colorHex = "#3B82F6"),
    GroupRecord(id = "g-research", title = "研究", iconName = "bulb", colorHex = "#8B5CF6"),
)

/** 假数据的会话行（9 行，覆盖置顶 / 未读 / 归档 / 未分组 / 空白摘要）。 */
private fun fixtureRows(): List<SessionItem> = listOf(
    SessionItem(
        id = "s-pager",
        title = "把分页器换回游标",
        preview = "游标比 offset 稳，翻页时不会重复行",
        updatedLabel = "刚刚",
        updatedAt = 900L,
        unreadCount = 3,
        pinned = true,
        groupId = "g-work",
    ),
    SessionItem(
        id = "s-build",
        title = "CI 构建缓存为什么一直失效",
        preview = "锁文件哈希每次都变，先看 gradle 的 cache key",
        updatedLabel = "12 分钟前",
        updatedAt = 860L,
        unreadCount = 1,
        groupId = "g-work",
    ),
    SessionItem(
        id = "s-audit",
        title = "第三轮 UI 盘点",
        preview = "失败/空/不支持三态必须分开画",
        updatedLabel = "1 小时前",
        updatedAt = 800L,
        groupId = "g-work",
    ),
    SessionItem(
        id = "s-archive",
        title = "旧版迁移脚本（已归档）",
        preview = "只在 1.x 数据上跑过一次",
        updatedLabel = "昨天",
        updatedAt = 700L,
        archived = true,
        groupId = "g-work",
    ),
    SessionItem(
        id = "s-vector",
        title = "向量检索的召回率",
        preview = "把 topK 从 8 调到 32，召回上去了但延迟翻倍",
        updatedLabel = "23 分钟前",
        updatedAt = 840L,
        unreadCount = 12,
        groupId = "g-research",
    ),
    SessionItem(
        id = "s-paper",
        title = "读一遍流式渲染那篇论文",
        preview = "重点是骨架屏与真实内容的切换时机",
        updatedLabel = "2 小时前",
        updatedAt = 780L,
        groupId = "g-research",
    ),
    SessionItem(
        id = "s-wasm",
        title = "Wasm 上的 backdrop 支持情况",
        preview = "canvas 后端没做过像素验证，先按降级处理",
        updatedLabel = "昨天",
        updatedAt = 690L,
        pinned = true,
        groupId = "g-research",
    ),
    SessionItem(
        id = "s-note",
        title = "随手记：今天要问的三件事",
        preview = "",
        updatedLabel = "3 天前",
        updatedAt = 400L,
    ),
    SessionItem(
        id = "s-empty-preview",
        title = "没有摘要的那条会话",
        preview = "",
        updatedLabel = "",
        updatedAt = 380L,
    ),
)
