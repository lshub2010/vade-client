package vade.ui.pages.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
import vade.ui.admin.SkillSummary
import vade.ui.data.VadeErrorCategory
import vade.ui.data.VadeErrorMapping
import vade.ui.pages.skills.SkillEntry
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsSource
import vade.ui.pages.skills.SkillsState
import vade.ui.pages.skills.canToggle

/**
 * 真 [SkillsSource]：管理面 `GET /admin/api/skills` + `PATCH /admin/api/skills/{name}`。
 *
 * ## 为什么走管理面而不是数据面
 *
 * 数据面协议里**没有**技能方法（`schema/rpc.json` 的 `VadeMethod` 表里一个都没有；
 * `grep -c 'admin' rpc.json` 为 0 而 `/admin*` 明写 404）。技能列表 / 启停只在
 * `/admin/api/skills*` 上，所以本源的出网点是 [AdminApi]，与聊天/会话那条 WebSocket 无关。
 *
 * ## core 字段 → 状态字段
 *
 * | core（`skills.py` `_summary()`） | 状态（[SkillEntry]） | 说明 |
 * |---|---|---|
 * | `name` | `id` **与** `title` | core 没有「显示名」字段：名称就是标题，不编一个中文名 |
 * | `description` | `description` | 原话 |
 * | `status` + `available` | `status` | 见 [skillStatusOf]；`available=false` 一律不可用 |
 * | `origin` | `origin` | 原样（`manual` / 提案来源…），不翻译成我们自己的一套说法 |
 * | `revision` | `revision` | 整数原样；页面用它做「修订 n」 |
 * | `unavailable_reason` | `unavailableReason` | 不可用原因只说 core 说的那句 |
 *
 * ## 四种管理面结果 → 四种页面状态（不合并）
 *
 *  - `Ok` → `Loaded` / `Empty`（`items` 为空是「core 一个技能都没装」）；
 *  - `Unauthorized`（401 / 没有 token）→ [SkillsState.Unauthorized]：下一步是去绑定，
 *    **不是**重试；
 *  - `Forbidden`（403）→ `Failed(readOnly = true)`：列表还能看，但启停全关；
 *  - `NotImplemented`（501）→ `Failed(retryable = false)`：契约有、实现没有，重试永远不变；
 *  - `Failure` → `Failed(retryable = 按 C-04 分类)`。
 *
 * ## 写动作（`setEnabled`）的失败不抛给页面
 *
 * `SkillsPage` 的开关在 `scope.launch { source.setEnabled(...) }` 里调用，**没有** try/catch：
 * 抛出去会打断组合作用域（整页崩）。所以写失败在这里落成一条 `Failed` 状态 ——
 * 用户看到的是带原因的失败横幅 + 重试入口，而不是「开关弹回去但什么都不说」。
 */
class RealSkillsSource constructor(
    private val admin: AdminApi?,
) : SkillsSource {

    /** A native review page must correspond to the exact owner of these rows. */
    fun isOwnedBy(api: AdminApi): Boolean = admin === api

    private val _state = MutableStateFlow<SkillsState>(SkillsState.Loading)
    override val skills: StateFlow<SkillsState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false
    override val writable: Boolean get() = admin?.writable == true

    override suspend fun refresh() {
        // 已有列表在屏上时不闪空（stale-while-revalidate，与其它源同一条口径）。
        if (_state.value !is SkillsState.Loaded) _state.value = SkillsState.Loading
        val api = admin ?: run {
            _state.value = SkillsState.Unauthorized(detail = NO_ADMIN)
            return
        }
        _state.value = when (val result = api.listSkills()) {
            is AdminResult.Ok ->
                if (result.value.items.isEmpty()) {
                    SkillsState.Empty
                } else {
                    SkillsState.Loaded(result.value.items.map(SkillSummary::toEntry))
                }

            is AdminResult.Unauthorized -> SkillsState.Unauthorized(detail = UNAUTHORIZED_DETAIL)
            is AdminResult.Forbidden -> SkillsState.Failed(
                message = FORBIDDEN_DETAIL,
                retryable = false,
                readOnly = true,
            )

            is AdminResult.NotImplemented -> SkillsState.Failed(
                message = NOT_IMPLEMENTED_DETAIL,
                retryable = false,
            )

            is AdminResult.Failure -> SkillsState.Failed(
                message = adminFailureMessage(result.code, result.message),
                retryable = adminRetryable(result.code),
            )
        }
    }

    /**
     * 启用 / 停用：`PATCH /skills/{name}` body `{"status":"active"|"disabled"}`。
     *
     * 成功后**立即**把那一行换成 core 回显的 summary（不等 refresh）；失败落成 `Failed`
     * 状态（见类注释：这里不能抛）。只有 `Enabled` / `Disabled` 两种状态可切，其余直接忽略
     * —— 与接口契约一致（待审核的提案要先批准）。
     */
    override suspend fun setEnabled(id: String, enabled: Boolean) {
        val current = (_state.value as? SkillsState.Loaded) ?: return
        // A pending update and its active predecessor share an ID. Only the live
        // row is toggleable; never overwrite the proposal with the PATCH receipt.
        val entry = current.skills.singleOrNull { it.id == id && it.canToggle() } ?: return
        val api = admin ?: run {
            _state.value = SkillsState.Unauthorized(detail = NO_ADMIN)
            return
        }
        val result = api.setSkillStatus(id, if (enabled) "active" else "disabled")
        when (result) {
            is AdminResult.Ok -> {
                val updated = result.value.toEntry()
                if (updated.id != id || updated.awaitingReview) {
                    _state.value = SkillsState.Failed("技能回执与操作不符，请刷新。", retryable = true)
                    return
                }
                val latest = (_state.value as? SkillsState.Loaded) ?: return
                _state.value = SkillsState.Loaded(
                    latest.skills.map { if (it === entry) updated else it },
                )
            }

            is AdminResult.Unauthorized -> _state.value = SkillsState.Unauthorized(detail = UNAUTHORIZED_DETAIL)
            is AdminResult.Forbidden -> _state.value = SkillsState.Failed(
                message = FORBIDDEN_DETAIL,
                retryable = false,
                readOnly = true,
            )

            is AdminResult.NotImplemented -> _state.value = SkillsState.Failed(
                message = NOT_IMPLEMENTED_DETAIL,
                retryable = false,
            )

            is AdminResult.Failure -> _state.value = SkillsState.Failed(
                message = adminFailureMessage(result.code, result.message),
                retryable = adminRetryable(result.code),
            )
        }
    }
}

/**
 * `SkillSummary` → [SkillEntry]。
 *
 * 状态优先级：`available = false` 压过 `status`（装了但依赖缺失 / 版本过期的行，core 会同时
 * 给 `status = unavailable` 与 `available = false`，两者一致；但若只有 `available = false`，
 * 「不可用」仍比「已启用」真）。未知 `status` 一律落 [SkillStatus.Unavailable] 并写明原词
 * —— 绝不把不认识的状态画成「已启用」。
 */
fun SkillSummary.toEntry(): SkillEntry {
    val rawStatus = status.trim()
    val mapped = when {
        !available -> SkillStatus.Unavailable
        rawStatus == STATUS_ACTIVE -> SkillStatus.Enabled
        rawStatus == STATUS_DISABLED -> SkillStatus.Disabled
        rawStatus == STATUS_PENDING -> SkillStatus.Pending
        rawStatus == STATUS_STALE -> SkillStatus.Unavailable
        rawStatus == STATUS_UNAVAILABLE -> SkillStatus.Unavailable
        else -> SkillStatus.Unavailable
    }
    val reason = unavailable_reason.takeIf { it.isNotBlank() }
        ?: when {
            mapped != SkillStatus.Unavailable -> ""
            rawStatus.isBlank() -> "core 没有报状态（status 字段缺失）"
            // 认识的状态（active/disabled/pending/stale/unavailable）就是 core 没给原因：
            // 不编一句它没说过的话。
            rawStatus in KNOWN_STATUSES -> ""
            else -> "core 报了一个本客户端不认识的状态（$rawStatus）"
        }
    return SkillEntry(
        id = name,
        title = name,
        description = description,
        status = mapped,
        origin = origin,
        revision = revision,
        unavailableReason = reason,
        awaitingReview = rawStatus == STATUS_PENDING,
    )
}

/** 管理面 `Failure` 的一行文案：有 C-04 码就带上码，没有就只给原话。 */
internal fun adminFailureMessage(code: String?, message: String): String =
    if (code.isNullOrBlank()) message else "$code：$message"

/**
 * 管理面 `Failure` 是否值得重试：有 C-04 名就查全仓唯一那张分类表
 * （[VadeErrorMapping]），没有码（传输层异常）按最温和的一档 —— 可重试。
 */
internal fun adminRetryable(code: String?): Boolean {
    if (code.isNullOrBlank()) return true
    val category = VadeErrorMapping.categoryOf(code)
    return category == VadeErrorCategory.Retryable || category == VadeErrorCategory.NeedsReconnect
}

/** 没有管理面凭据时的统一说法（技能与记忆共用）。 */
internal const val NO_ADMIN: String =
    "还没有绑定管理面：技能与记忆走 /admin/api，需要先绑定管理面地址与设备令牌" +
        "（数据面的配对 cookie 不能当 Bearer 用，拿它请求只会稳定 401）"

const val UNAUTHORIZED_DETAIL: String = "401：管理面拒绝了这个请求（没有令牌或令牌已过期）"

internal const val FORBIDDEN_DETAIL: String = "403：当前会话被管理面判为只读，写操作已全部关闭"

internal const val NOT_IMPLEMENTED_DETAIL: String = "501：这个 core 还没有实现 /admin/api 的这条路由"

private const val STATUS_ACTIVE = "active"
private const val STATUS_DISABLED = "disabled"
private const val STATUS_PENDING = "pending"
private const val STATUS_STALE = "stale"
private const val STATUS_UNAVAILABLE = "unavailable"

/** core `skills.py:48` 声明的全部 status 值；不在表里的一律当「不认识」。 */
private val KNOWN_STATUSES: Set<String> =
    setOf(STATUS_ACTIVE, STATUS_DISABLED, STATUS_PENDING, STATUS_STALE, STATUS_UNAVAILABLE)
