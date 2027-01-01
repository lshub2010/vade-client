package vade.ui.pages.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
import vade.ui.admin.MEMORY_PAGE_SIZE
import vade.ui.admin.isValidMemoryPage
import vade.ui.admin.validMemoryCursor
import vade.ui.admin.validMemoryId
import vade.ui.admin.MemoryQuery as AdminMemoryQuery
import vade.ui.data.epochNowMs
import vade.ui.pages.memory.MemoryItem
import vade.ui.pages.memory.MemoryLayer
import vade.ui.pages.memory.MemoryQuery
import vade.ui.pages.memory.MemorySource
import vade.ui.pages.memory.MemoryState
import vade.ui.pages.memory.MemoryStatus
import vade.ui.pages.memory.memoryTimeLabel
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.admin.MemoryItem as AdminMemoryItem

/**
 * 真 [MemorySource]：管理面 `GET /admin/api/memory` + `promote / archive / restore`。
 *
 * ## 数据面还是管理面？（任务书要求先确认的那一条）
 *
 * **管理面**。`grep -ni memory` 在 `ui/protocol/` 里只命中错误码 `MEMORY_FULL` 与一句
 * 注释；`VadeClient` 上没有任何 `memory/…` 方法。记忆的读写路由全部挂在
 * `/admin/api/memory*`（`core/vade/admin/memory.py`），所以本源的出网点与技能一样是
 * [AdminApi]，不走那条 WebSocket。
 *
 * ## core 字段 → 状态字段
 *
 * | core（`memory.py` `_view()`） | 状态（[MemoryItem]） | 说明 |
 * |---|---|---|
 * | `id` | `id` | 原样（core 的 uuid） |
 * | `text` | `text` | 原话，不截断（页面自己限行） |
 * | `layer`（`session\|global`） | `layer` | `global` → Global，其余（含未知）→ Session |
 * | `status`（四个值） | `status` | 见 [memoryStatusOf]；未知 → Staging（不冒充「生效」） |
 * | `created_at` | `createdAt` + `createdAtLabel` | 标签用全仓唯一一份 [memoryTimeLabel]；`0` = 「时间未知」 |
 * | `namespace` | `namespace` | 原样 |
 * | `tags` | `tags` | 原样（空表 = 没有标签，不是「没读到」） |
 * | `session_id` / `turn_id` / `hit_count` / `expires_at` | —— | 状态类型里没有对应字段，不硬塞 |
 *
 * ## 筛选：交给服务端，不在客户端二次过滤
 *
 * 文字、命名空间、层级、状态、创建时间与游标在 wire 上都有对应参数，所以
 * 直接透传 —— 服务端是筛选的真相。客户端再过一遍 `filterMemories` 会把「服务端在别的字段
 * 上匹配到的行」误删（例如 `q` 命中正文而本地只比 text/namespace/tags 的写法并不等价）。
 *
 * ## 写动作：失败**抛**（与技能相反，理由在页面）
 *
 * `MemoryPage` 的三个写动作都包在 `submit { … }` 里，它 catch 了所有 Throwable 并把原因
 * 显示在页面上（`actionError`），然后 `source.refresh(query)` 重读。所以这里失败时抛
 * [VadeException]。成功后移除旧的可操作快照，页面重读；绝不把原 ID 直接改成全局生效。
 * 空 `reason` 直接拒绝：core 侧必填，
 * 假源也守同一条纪律。
 */
class RealMemorySource constructor(
    private val admin: AdminApi?,
) : MemorySource {

    private val _state = MutableStateFlow<MemoryState>(MemoryState.Loading)
    override val memories: StateFlow<MemoryState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false
    override val writable: Boolean get() = admin?.writable == true && inspection != null
    override val inspection get() = admin?.memoryInspection
    private var generation = 0L

    override suspend fun refresh(query: MemoryQuery) {
        val ticket = ++generation
        _state.value = MemoryState.Loading
        val problem = query.problem()
        if (problem != null) {
            _state.value = MemoryState.Failed(problem, retryable = false)
            return
        }
        val api = admin ?: run {
            _state.value = MemoryState.Unauthorized(detail = NO_ADMIN)
            return
        }
        val result = api.listMemory(query.toAdminQuery())
        if (generation != ticket) return
        _state.value = when (result) {
            is AdminResult.Ok -> {
                val now = epochNowMs()
                val page = result.value
                val next = page.next_cursor
                if (!page.isValidMemoryPage(listOfNotNull(query.cursor))) {
                    MemoryState.Failed("管理面返回了重复条目或无效分页，请重新查询。", retryable = true)
                } else MemoryState.Loaded(page.items.map { it.toUiItem(now) }, next, query)
            }

            is AdminResult.Unauthorized -> MemoryState.Unauthorized(detail = UNAUTHORIZED_DETAIL)
            is AdminResult.Forbidden -> MemoryState.Failed(
                message = FORBIDDEN_DETAIL,
                retryable = false,
                readOnly = true,
            )

            is AdminResult.NotImplemented -> MemoryState.Failed(
                message = NOT_IMPLEMENTED_DETAIL,
                retryable = false,
            )

            is AdminResult.Failure -> MemoryState.Failed(
                message = memoryProblem(result.code),
                retryable = adminRetryable(result.code),
            )
        }
    }

    /** Promotion consumes a staging ID; the active ID can be new or a deduplicated existing row. */
    override suspend fun promote(id: String) {
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        val row = review(id) { it.canPromote }
        requireAck(api.promoteMemory(id), "promote")
        retire(row)
    }

    /**
     * `memory/admin/archive` —— **必带非空 reason**。
     *
     * core 没有物理删除（`store.py`：「从不物理 DELETE」），所以「删除」这个用户概念在这里
     * 落成「归档 + 理由」，历史仍可 `restore` 回来。
     */
    override suspend fun archive(id: String, reason: String) {
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.length > 300) {
            throw VadeException(
                VadeErrorCodes.INVALID_ARGUMENT,
                "请提供不超过 300 字的归档理由。",
            )
        }
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        val row = review(id) { it.canArchive }
        requireAck(api.archiveMemory(id, trimmed), "archive")
        retire(row)
    }

    /** Restoration can be refused by policy or quota. Never assume an active status. */
    override suspend fun restore(id: String) {
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        val row = review(id) { it.canRestore }
        requireAck(api.restoreMemory(id), "restore")
        retire(row)
    }

    /**
     * `{"ok": false}` 也是失败：core 用 200 + `ok=false` 表达「没做成」时，静默当成成功会让
     * 界面显示一个假的「已归档」。
     */
    private fun requireAck(result: AdminResult<vade.ui.admin.AdminAck>, action: String) {
        when (result) {
            is AdminResult.Ok ->
                if (!result.value.ok) {
                    throw VadeException(
                        VadeErrorCodes.INTERNAL,
                        "管理面对 $action 回了 ok=false（没有给出原因）",
                    )
                }

            is AdminResult.Unauthorized -> throw VadeException(VadeErrorCodes.AUTH_FAILED, UNAUTHORIZED_DETAIL)
            is AdminResult.Forbidden -> throw VadeException(VadeErrorCodes.READ_ONLY_SESSION, FORBIDDEN_DETAIL)
            is AdminResult.NotImplemented -> throw VadeException(VadeErrorCodes.UNSUPPORTED, NOT_IMPLEMENTED_DETAIL)
            is AdminResult.Failure -> throw VadeException(
                result.code ?: VadeErrorCodes.INTERNAL,
                memoryProblem(result.code),
            )
        }
    }

    /** Only act on the exact row the operator just reviewed. Do not trust display fallbacks. */
    private suspend fun review(id: String, allowed: (MemoryItem) -> Boolean): MemoryItem {
        if (!writable) throw VadeException(VadeErrorCodes.READ_ONLY_SESSION, FORBIDDEN_DETAIL)
        val page = _state.value as? MemoryState.Loaded
        val row = page?.items?.singleOrNull { it.id == id }
        if (row == null || !allowed(row) || !validMemoryId(id))
            throw VadeException(VadeErrorCodes.INVALID_ARGUMENT, "记录已变化或不支持该操作，请刷新。")
        val detail = inspection?.detail(id)
        val current = (detail as? AdminResult.Ok)?.value?.item
        if (_state.value !== page || !writable || current == null || current.text != row.text ||
            current.namespace != row.namespace || current.layer != memoryLayerWire(row.layer) ||
            current.status != memoryStatusWire(row.status) || current.created_at.toMemoryMillis() != row.createdAt ||
            current.tags != row.tags)
            throw VadeException(VadeErrorCodes.INVALID_ARGUMENT, "未能核对当前记录，请刷新列表后再操作。")
        return row
    }

    private fun retire(row: MemoryItem) {
        val current = _state.value as? MemoryState.Loaded ?: return
        if (current.items.none { it === row }) return
        _state.value = current.copy(items = current.items.filterNot { it === row }, next = null)
    }
}

internal fun MemoryQuery.problem(): String? = when {
    text.trim().length > 200 -> "搜索词不能超过 200 字。"
    namespace.isNotBlank() && !namespace.trim().matches(Regex("[a-z0-9][a-z0-9:_-]{0,63}")) ->
        "命名空间应为 1 到 64 位小写字母、数字、冒号、横线或下划线，以字母或数字开头。"
    (sinceSeconds ?: 0) < 0 || (untilSeconds ?: 0) < 0 ||
        (sinceSeconds != null && untilSeconds != null && sinceSeconds > untilSeconds) -> "时间范围无效。"
    cursor != null && !validMemoryCursor(cursor) -> "分页已失效，请重新查询。"
    else -> null
}

private fun memoryProblem(code: String?): String = when (code) {
    "MEMORY_FULL" -> "记忆容量已满，请先查看容量和整理不再需要的条目。"
    "INVALID_ARGUMENT" -> "请检查筛选条件、记录状态和归档理由。"
    "NOT_FOUND" -> "记忆已变化或不存在，请刷新列表。"
    "UNSUPPORTED", "UNAVAILABLE" -> "记忆模块当前不可用。"
    "PERMISSION_DENIED" -> "当前记录受权限或遗忘规则限制。"
    else -> "管理面未确认结果。请刷新列表，不要重复提交。"
}

/** C-08 uses Unix seconds. Accommodate older millisecond samples without multiplying twice. */
private fun Long.toMemoryMillis() = when {
    this <= 0 -> 0L
    this <= 9_999_999_999L -> this * 1000L
    else -> this
}

/** 页面筛选 → 管理面查询参数（`null` = 不筛这一维，**不**写成空串）。 */
fun MemoryQuery.toAdminQuery(): AdminMemoryQuery = AdminMemoryQuery(
    layer = layer?.let(::memoryLayerWire),
    status = status?.let(::memoryStatusWire),
    q = text.trim().takeIf { it.isNotEmpty() },
    namespace = namespace.trim().takeIf(String::isNotEmpty),
    from = sinceSeconds, to = untilSeconds, cursor = cursor, limit = MEMORY_PAGE_SIZE,
)

/** 层级 → wire 值（`memory.py:38`）。 */
internal fun memoryLayerWire(layer: MemoryLayer): String = when (layer) {
    MemoryLayer.Session -> "session"
    MemoryLayer.Global -> "global"
}

/** 状态 → wire 值（`memory.py:39`）。 */
internal fun memoryStatusWire(status: MemoryStatus): String = when (status) {
    MemoryStatus.Staging -> "staging"
    MemoryStatus.Active -> "active"
    MemoryStatus.Archived -> "archived"
    MemoryStatus.Superseded -> "superseded"
}

/**
 * wire 的 `status` → 页面状态。未知值落 [MemoryStatus.Staging]（「待定」）：
 * 把一个不认识的状态画成「生效」会让它看起来已经进了提示词，那是错的。
 */
fun memoryStatusOf(raw: String): MemoryStatus = when (raw.trim()) {
    "staging" -> MemoryStatus.Staging
    "active" -> MemoryStatus.Active
    "archived" -> MemoryStatus.Archived
    "superseded" -> MemoryStatus.Superseded
    else -> MemoryStatus.Staging
}

/** 管理面的一条记忆 → 页面行。 */
fun AdminMemoryItem.toUiItem(nowMs: Long): MemoryItem = MemoryItem(
    id = id,
    text = text,
    layer = if (layer.trim() == "global") MemoryLayer.Global else MemoryLayer.Session,
    status = memoryStatusOf(status),
    createdAt = created_at.toMemoryMillis(),
    createdAtLabel = memoryTimeLabel(createdAt = created_at.toMemoryMillis(), nowMs = nowMs),
    recognized = layer in setOf("global", "session") && status in setOf("active", "staging", "archived", "superseded"),
    namespace = namespace,
    tags = tags,
)
