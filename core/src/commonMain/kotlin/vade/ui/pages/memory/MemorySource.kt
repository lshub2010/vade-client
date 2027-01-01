package vade.ui.pages.memory

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 记忆页的数据缝（第 4B 棒定义形状，不接真管理面）。
 *
 * 旧 `destinations/MemoryScreen.kt` 走 `AdminApi`（`/admin/api/memory*`），只有
 * 列表 / 统计 / 详情 / promote / archive / restore 六条路由。本棒把这条链收成
 * [MemoryState] 一个流，并把「检索」做成 [MemoryQuery]（文字 + 层级 + 状态）——
 * 旧页只有两个下拉式筛选，没有文字搜索。
 *
 * **一条必须写死的约束**：真 core 没有 edit 端点（`PATCH` 是 405），也没有 delete
 * （`store.py` 的注释写明「从不物理 DELETE」）。所以接口只有 promote / archive /
 * restore 三个写动作——「删除」这个用户概念落成「归档 + 必填理由」，历史仍可
 * restore 回来；页面不画编辑入口。
 */
interface MemorySource {

    /** 当前筛选下的条目状态。页面只读这一个流。 */
    val memories: StateFlow<MemoryState>

    /** 是否假数据（决定页面画不画「假数据」提示）。 */
    val isFake: Boolean get() = false

    /** A browser admin cookie can read but must never advertise a write path. */
    val writable: Boolean get() = true
    val inspection: vade.ui.admin.MemoryInspection? get() = null

    /** 按 [query] 重读一次（首读 / 换筛选 / 重试都走这里）。 */
    suspend fun refresh(query: MemoryQuery)

    /**
     * 只允许暂存候选晋升为全局记忆。服务端可能生成新 ID 或合并到已有条目。
     * 不是把已生效的 session 记忆改成 global。
     */
    suspend fun promote(id: String)

    /**
     * 归档一条记忆（core `memory/admin/archive`，**必带非空 reason**）。
     *
     * core 没有物理删除——`store.py` 的注释写明「从不物理 DELETE」。所以「删除」这个
     * 用户概念在这里落成「归档 + 理由」，历史仍可 restore 回来。
     */
    suspend fun archive(id: String, reason: String)

    /** 从归档恢复（core `memory/admin/restore`）。 */
    suspend fun restore(id: String)
}

/** 记忆的层级（与 core `memory.py` 的 layer 字段一致）。 */
enum class MemoryLayer {
    /** 只属于某个会话。 */
    Session,

    /** 全局可见。 */
    Global,
}

/** 记忆的生命周期状态。 */
enum class MemoryStatus {
    /** 待定：已抽取，还没被确认。 */
    Staging,

    /** 生效：会进入提示词。 */
    Active,

    /** 已归档：不再生效，但保留。 */
    Archived,

    /** 已被更新的条目取代。 */
    Superseded,
}

/**
 * 一条记忆。
 *
 * @param createdAt 排序键（毫秒）；`0` = 真源没给时间（页面写「时间未知」，不编 1970）。
 * @param namespace 来源命名空间；空串 = 不显示。
 * @param tags 标签（空表 = 没有标签，不是「没读到」）。
 */
@Immutable
data class MemoryItem(
    val id: String,
    val text: String,
    val layer: MemoryLayer,
    val status: MemoryStatus,
    val createdAt: Long = 0L,
    val createdAtLabel: String = "",
    val namespace: String = "",
    val tags: List<String> = emptyList(),
    val recognized: Boolean = true,
) {
    val canPromote: Boolean get() = recognized && status == MemoryStatus.Staging
    val canArchive: Boolean get() = recognized && status == MemoryStatus.Active
    val canRestore: Boolean get() = recognized && status == MemoryStatus.Archived
}

/**
 * 检索条件。三个字段都可为空：
 *  - [text] 空串 = 不按文字过滤；否则匹配正文 / 标签 / 命名空间（大小写不敏感）；
 *  - [layer] / [status] 为 `null` = 不筛这一维（**不**用「空串」表达「全部」）。
 */
@Immutable
data class MemoryQuery(
    val text: String = "",
    val layer: MemoryLayer? = null,
    val status: MemoryStatus? = null,
    val namespace: String = "",
    val sinceSeconds: Long? = null,
    val untilSeconds: Long? = null,
    val cursor: String? = null,
)

/** 记忆列表的状态。 */
sealed interface MemoryState {

    /** 首读 / 换筛选在飞。 */
    data object Loading : MemoryState

    /** 读到了（可能是空，空也是一种答案 —— 页面按 [MemoryQuery] 决定文案）。 */
    data class Loaded(
        val items: List<MemoryItem>, val next: String? = null, val query: MemoryQuery? = null,
    ) : MemoryState

    /** 没有管理面凭据（401）。 */
    data class Unauthorized(val detail: String = "") : MemoryState

    /**
     * 读失败。[readOnly] = 管理面判只读（403），列表可能仍可看但写操作全关。
     */
    data class Failed(
        val message: String,
        val retryable: Boolean,
        val readOnly: Boolean = false,
    ) : MemoryState
}

/**
 * 客户端过滤（纯函数，可单测）。
 *
 * 与「让服务端过滤」的差别：文字检索在真源上有可能是 `memory/search`（本棒不假设存在），
 * 假源与页面共用这一份实现，所以行为可核对。
 */
fun filterMemories(items: List<MemoryItem>, query: MemoryQuery): List<MemoryItem> {
    val needle = query.text.trim()
    return items
        .asSequence()
        .filter { query.layer == null || it.layer == query.layer }
        .filter { query.namespace.isBlank() || it.namespace == query.namespace.trim() }
        .filter { query.sinceSeconds == null || it.createdAt / 1000 >= query.sinceSeconds }
        .filter { query.untilSeconds == null || it.createdAt / 1000 <= query.untilSeconds }
        .filter { query.status == null || it.status == query.status }
        .filter { item ->
            needle.isEmpty() ||
                item.text.contains(needle, ignoreCase = true) ||
                item.namespace.contains(needle, ignoreCase = true) ||
                item.tags.any { tag -> tag.contains(needle, ignoreCase = true) }
        }
        .sortedByDescending { it.createdAt }
        .toList()
}

/** 层级 → 中文标签。 */
fun MemoryLayer.label(): String = when (this) {
    MemoryLayer.Session -> "会话"
    MemoryLayer.Global -> "全局"
}

/** 状态 → 中文标签。 */
fun MemoryStatus.label(): String = when (this) {
    MemoryStatus.Staging -> "待定"
    MemoryStatus.Active -> "生效"
    MemoryStatus.Archived -> "已归档"
    MemoryStatus.Superseded -> "已被取代"
}

/** 时间标签：时间戳 → 「今天 / 昨天 / 3 天前 / 具体日期」。纯函数，不碰平台时钟。 */
fun memoryTimeLabel(createdAt: Long, nowMs: Long = 0L): String {
    if (createdAt <= 0L) return "时间未知"
    if (nowMs <= 0L) return ""
    val deltaDays = (nowMs - createdAt) / 86_400_000L
    return when {
        deltaDays <= 0L -> "今天"
        deltaDays == 1L -> "昨天"
        deltaDays < 30L -> "$deltaDays 天前"
        else -> "一个月以前"
    }
}

/** [FakeMemorySource] 停在哪个状态上。 */
enum class FakeMemoryScenario {
    /** 正常夹具：8 条，覆盖两种层级与四种状态。 */
    Fixtures,

    /** 读到了，但一条记忆都没有。 */
    Empty,

    /** 没有管理面凭据（401）。 */
    Unauthorized,

    /** 读失败，可重试。 */
    FailedRetryable,
}

/**
 * 假数据源：让 [MemoryPage] 的「搜索 / 筛选 / 提升 / 归档 / 恢复」整条链真的能跑。
 *
 * 所有改动只在本进程内存里；[isFake] 为 `true`。
 */
class FakeMemorySource(
    private val scenario: FakeMemoryScenario = FakeMemoryScenario.Fixtures,
    private val loadDelayMs: Long = 0L,
) : MemorySource {

    private val _state = MutableStateFlow<MemoryState>(MemoryState.Loading)
    override val memories: StateFlow<MemoryState> = _state.asStateFlow()
    override val isFake: Boolean = true

    private val items = fixtureMemories().toMutableList()

    override suspend fun refresh(query: MemoryQuery) {
        if (_state.value !is MemoryState.Loaded) _state.value = MemoryState.Loading
        if (loadDelayMs > 0) delay(loadDelayMs)
        _state.value = when (scenario) {
            FakeMemoryScenario.Empty -> MemoryState.Loaded(emptyList())
            FakeMemoryScenario.Unauthorized -> MemoryState.Unauthorized(
                detail = "401：缺少管理员访问令牌（Bearer）",
            )
            FakeMemoryScenario.FailedRetryable -> MemoryState.Failed(
                message = "TIMEOUT：管理面在 10 秒内没有回包",
                retryable = true,
            )
            FakeMemoryScenario.Fixtures -> MemoryState.Loaded(filterMemories(items.toList(), query))
        }
    }

    override suspend fun promote(id: String) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        if (!items[index].canPromote) return
        items[index] = items[index].copy(layer = MemoryLayer.Global, status = MemoryStatus.Active)
        publish()
    }

    override suspend fun archive(id: String, reason: String) {
        // 空理由不发：core 侧 reason 必填，假源也守同一条纪律，免得接线时才发现。
        if (reason.isBlank()) return
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        if (!items[index].canArchive) return
        items[index] = items[index].copy(status = MemoryStatus.Archived)
        publish()
    }

    override suspend fun restore(id: String) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        if (!items[index].canRestore) return
        items[index] = items[index].copy(status = MemoryStatus.Active)
        publish()
    }

    /**
     * 把 `items` 的**当前**内容发布出去。
     *
     * 写动作原来写的是 `Loaded((_state.value as? Loaded)?.items.orEmpty())` —— 那是
     * **状态里的旧列表**，不是刚改过的 `items`，所以 promote/archive/restore 之后
     * UI 立刻看到的还是旧值，得再 refresh 一次才变。三个写动作共用这一个出口。
     */
    private fun publish() {
        _state.value = MemoryState.Loaded(items.toList())
    }
}

/** 夹具：8 条，覆盖会话 / 全局、待定 / 生效 / 已归档 / 已被取代，含标签与命名空间。 */
private fun fixtureMemories(): List<MemoryItem> = listOf(
    MemoryItem(
        id = "m1",
        text = "用户偏好：回复里的结论先写，推导过程放后面。",
        layer = MemoryLayer.Global,
        status = MemoryStatus.Active,
        createdAt = 3_000L,
        createdAtLabel = "刚刚",
        namespace = "preferences",
        tags = listOf("风格", "回复"),
    ),
    MemoryItem(
        id = "m2",
        text = "这个仓库的测试必须用 gradle 的 compileKotlinDesktop 任务名，不是 compileKotlinJvm。",
        layer = MemoryLayer.Session,
        status = MemoryStatus.Active,
        createdAt = 2_900L,
        createdAtLabel = "12 分钟前",
        namespace = "build",
        tags = listOf("gradle", "构建"),
    ),
    MemoryItem(
        id = "m3",
        text = "活动页的时间线只画 core 真发过的事件，不要补占位行。",
        layer = MemoryLayer.Session,
        status = MemoryStatus.Staging,
        createdAt = 2_700L,
        createdAtLabel = "40 分钟前",
        namespace = "ui",
        tags = listOf("活动", "纪律"),
    ),
    MemoryItem(
        id = "m4",
        text = "用户不接受把失败画成空列表：失败、空、不支持三态必须分开。",
        layer = MemoryLayer.Global,
        status = MemoryStatus.Active,
        createdAt = 2_500L,
        createdAtLabel = "2 小时前",
        namespace = "ui",
        tags = listOf("纪律", "空态"),
    ),
    MemoryItem(
        id = "m5",
        text = "临时结论：分页器换成游标后延迟没有变差（待复核）。",
        layer = MemoryLayer.Session,
        status = MemoryStatus.Staging,
        createdAt = 2_300L,
        createdAtLabel = "5 小时前",
        namespace = "pager",
        tags = listOf("待复核"),
    ),
    MemoryItem(
        id = "m6",
        text = "旧的迁移脚本只在 1.x 数据上跑过，不要在新库上重复执行。",
        layer = MemoryLayer.Global,
        status = MemoryStatus.Archived,
        createdAt = 1_900L,
        createdAtLabel = "昨天",
        namespace = "legacy",
        tags = emptyList(),
    ),
    MemoryItem(
        id = "m7",
        text = "Wasm 上的 backdrop 没有做过像素验证，按降级处理。",
        layer = MemoryLayer.Session,
        status = MemoryStatus.Superseded,
        createdAt = 1_700L,
        createdAtLabel = "2 天前",
        namespace = "wasm",
        tags = listOf("wasm"),
    ),
    MemoryItem(
        id = "m8",
        text = "没有时间戳也没有标签的那条记忆。",
        layer = MemoryLayer.Session,
        status = MemoryStatus.Active,
        createdAt = 0L,
        createdAtLabel = "",
        namespace = "",
        tags = emptyList(),
    ),
)
