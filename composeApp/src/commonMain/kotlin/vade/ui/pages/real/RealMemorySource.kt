package vade.ui.pages.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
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
 * 三个筛选（文字 / 层级 / 状态）在 wire 上都有对应参数（`q` / `layer` / `status`），所以
 * 直接透传 —— 服务端是筛选的真相。客户端再过一遍 `filterMemories` 会把「服务端在别的字段
 * 上匹配到的行」误删（例如 `q` 命中正文而本地只比 text/namespace/tags 的写法并不等价）。
 *
 * ## 写动作：失败**抛**（与技能相反，理由在页面）
 *
 * `MemoryPage` 的三个写动作都包在 `submit { … }` 里，它 catch 了所有 Throwable 并把原因
 * 显示在页面上（`actionError`），然后 `source.refresh(query)` 重读。所以这里失败时抛
 * [VadeException]（`promote / restore`）或管理面原话（`archive`），成功时**先**就地改状态
 * （不等 refresh），页面随后的重读再用服务端真相覆盖。空 `reason` 直接拒绝：core 侧必填，
 * 假源也守同一条纪律。
 */
class RealMemorySource internal constructor(
    private val admin: AdminApi?,
) : MemorySource {

    private val _state = MutableStateFlow<MemoryState>(MemoryState.Loading)
    override val memories: StateFlow<MemoryState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false

    override suspend fun refresh(query: MemoryQuery) {
        if (_state.value !is MemoryState.Loaded) _state.value = MemoryState.Loading
        val api = admin ?: run {
            _state.value = MemoryState.Unauthorized(detail = NO_ADMIN)
            return
        }
        _state.value = when (val result = api.listMemory(query.toAdminQuery())) {
            is AdminResult.Ok -> {
                val now = epochNowMs()
                MemoryState.Loaded(result.value.items.map { it.toUiItem(now) })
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
                message = adminFailureMessage(result.code, result.message),
                retryable = adminRetryable(result.code),
            )
        }
    }

    /** `memory/admin/promote` —— 唯一能改「层级」的动作。成功后立即把那一行改成全局。 */
    override suspend fun promote(id: String) {
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        requireAck(api.promoteMemory(id), "promote")
        updateRow(id) { it.copy(layer = MemoryLayer.Global) }
    }

    /**
     * `memory/admin/archive` —— **必带非空 reason**。
     *
     * core 没有物理删除（`store.py`：「从不物理 DELETE」），所以「删除」这个用户概念在这里
     * 落成「归档 + 理由」，历史仍可 `restore` 回来。
     */
    override suspend fun archive(id: String, reason: String) {
        val trimmed = reason.trim()
        if (trimmed.isEmpty()) {
            throw VadeException(
                VadeErrorCodes.INVALID_ARGUMENT,
                "归档必须带一个非空理由（core 的 memory/admin/archive 要求 reason）",
            )
        }
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        requireAck(api.archiveMemory(id, trimmed), "archive")
        updateRow(id) { it.copy(status = MemoryStatus.Archived) }
    }

    /** `memory/admin/restore` —— 从归档恢复（core 侧置回 active）。 */
    override suspend fun restore(id: String) {
        val api = admin ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, NO_ADMIN)
        requireAck(api.restoreMemory(id), "restore")
        updateRow(id) { it.copy(status = MemoryStatus.Active) }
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
                result.message,
            )
        }
    }

    /** 写动作成功后的立即发布：只改命中的那一行，列表其它行原样。 */
    private fun updateRow(id: String, transform: (MemoryItem) -> MemoryItem) {
        val current = (_state.value as? MemoryState.Loaded) ?: return
        val index = current.items.indexOfFirst { it.id == id }
        if (index < 0) return
        _state.value = MemoryState.Loaded(
            current.items.toMutableList().also { it[index] = transform(it[index]) },
        )
    }
}

/** 页面筛选 → 管理面查询参数（`null` = 不筛这一维，**不**写成空串）。 */
internal fun MemoryQuery.toAdminQuery(): AdminMemoryQuery = AdminMemoryQuery(
    layer = layer?.let(::memoryLayerWire),
    status = status?.let(::memoryStatusWire),
    q = text.trim().takeIf { it.isNotEmpty() },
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
internal fun memoryStatusOf(raw: String): MemoryStatus = when (raw.trim()) {
    "staging" -> MemoryStatus.Staging
    "active" -> MemoryStatus.Active
    "archived" -> MemoryStatus.Archived
    "superseded" -> MemoryStatus.Superseded
    else -> MemoryStatus.Staging
}

/** 管理面的一条记忆 → 页面行。 */
internal fun AdminMemoryItem.toUiItem(nowMs: Long): MemoryItem = MemoryItem(
    id = id,
    text = text,
    layer = if (layer.trim() == "global") MemoryLayer.Global else MemoryLayer.Session,
    status = memoryStatusOf(status),
    createdAt = created_at,
    createdAtLabel = memoryTimeLabel(createdAt = created_at, nowMs = nowMs),
    namespace = namespace,
    tags = tags,
)
