package vade.ui.destinations

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import vade.ui.UiText
import vade.ui.admin.ADMIN_BIND_ENTRY_LABEL
import vade.ui.admin.ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminResult
import vade.ui.admin.MemoryItem
import vade.ui.admin.MemoryQuery
import vade.ui.admin.adminUnauthorizedText
import vade.ui.icon.VadeIcons
import vade.ui.skin.BtnStyle
import vade.ui.skin.LocalSkin

/**
 * B3 · 记忆页（`/admin/api/memory*`，core `memory.py:277-286`）。
 *
 * core 只有六条路由：列表、统计、详情、promote、archive、restore。**没有 edit**
 * （C-08 明确声明 `PATCH` 为 405，`memory.py` 的路由表里也没有注册）——所以本页
 * 不提供任何「修改文本」入口；[MemoryItem.text] 只读展示。任何看起来像编辑的东西
 * 都是客户端凭空造出来的能力，会稳定 405。
 *
 * 本文件与 `SkillsScreen.kt` 同一结构：纯状态机 [MemoryController]（不依赖 Compose）
 * + 三态渲染。测试直接构造状态机、注入假 [AdminApi]，断言状态转移与「哪些请求真的发了」。
 */

const val MEMORY_LAYER_SESSION: String = "session"
const val MEMORY_LAYER_GLOBAL: String = "global"

const val MEMORY_STATUS_STAGING: String = "staging"
const val MEMORY_STATUS_ACTIVE: String = "active"
const val MEMORY_STATUS_ARCHIVED: String = "archived"
const val MEMORY_STATUS_SUPERSEDED: String = "superseded"

/** core `memory.py` 的 `_MAX_TEXT`：archive 的 reason ≤ 300 字符。 */
const val MEMORY_ARCHIVE_REASON_MAX: Int = 300

/**
 * 未授权卡正文的「卡里没有按钮」口径（= 独立目的地形态）。
 * B10 · 与 `SKILLS_UNAUTHORIZED_TEXT` 同源（`admin/AdminUnauthorized.kt`）：技能页与记忆页
 * 回答的是同一个问题，各写一份必然漂移。旧文案把用户指去 core 的管理面，B9 之后绑定就在
 * App 内（「我的」→「绑定管理面」），照着旧文案做会白跑一趟。
 */
const val MEMORY_UNAUTHORIZED_TEXT: String = ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY
const val MEMORY_FORBIDDEN_TEXT: String =
    "只读：管理面把当前会话判为只读，写操作已隐藏。请用已绑定的设备（Bearer）会话打开。"
const val MEMORY_NOT_IMPLEMENTED_TEXT: String =
    "管理面尚未实现这个能力（501 UNSUPPORTED）；重试不会改变结果。"
const val MEMORY_EMPTY_TEXT: String =
    "当前筛选下没有记忆条目。换一个 layer / status，或清空筛选再看。"
const val MEMORY_ARCHIVE_REASON_REQUIRED_TEXT: String =
    "归档必须填写理由：core 会把空 reason 判为 INVALID_ARGUMENT（`memory.py` `_text`）。"

const val MEMORY_READONLY_TAG: String = "memory-readonly"
const val MEMORY_LOADING_TAG: String = "memory-loading"
const val MEMORY_EMPTY_TAG: String = "memory-empty"
const val MEMORY_ERROR_TAG: String = "memory-error"
const val MEMORY_ACTION_ERROR_TAG: String = "memory-action-error"

/**
 * 操作可用性矩阵（AC 要求**在代码里**体现且可测）。
 *
 * | status     | promote            | archive | restore |
 * |------------|--------------------|---------|---------|
 * | staging    | ✅（layer=session） | ✅      | ❌      |
 * | active     | ✅（layer=session） | ✅      | ❌      |
 * | archived   | ❌                 | ❌      | ✅      |
 * | superseded | ❌                 | ❌      | ❌      |
 *
 * promote 的 layer 限制来自语义：`global` 层已经在全局，没有「晋升」这回事；core 的
 * `admin_promote` 只对会话层有意义（`memory.py` 的 promote 路由无 body，层由条目自身
 * 决定）。UI 不能给 `global` 画一个点了没效果的按钮。
 */
fun canPromoteMemory(item: MemoryItem): Boolean =
    item.layer == MEMORY_LAYER_SESSION &&
        (item.status == MEMORY_STATUS_STAGING || item.status == MEMORY_STATUS_ACTIVE)

/** staging/active 可归档；archived/superseded 不可（已经是终态）。 */
fun canArchiveMemory(item: MemoryItem): Boolean =
    item.status == MEMORY_STATUS_STAGING || item.status == MEMORY_STATUS_ACTIVE

/** 只有 archived 可恢复。 */
fun canRestoreMemory(item: MemoryItem): Boolean =
    item.status == MEMORY_STATUS_ARCHIVED

/** 401/403/501 与传输失败必须分开：下一步动作完全不同。 */
enum class MemoryFailure {
    Unauthorized,
    Forbidden,
    NotImplemented,
    Transport,
}

sealed interface MemoryPhase {
    data object Loading : MemoryPhase
    data object Empty : MemoryPhase
    data class Content(val items: List<MemoryItem>) : MemoryPhase
    data class Failure(val reason: MemoryFailure, val message: String) : MemoryPhase
}

/**
 * [MemoryScreen] 的纯状态。
 *
 * `readOnly` 一旦为真就不回落：403 是权限结论，不是可重试的抖动。`archiveTargetId`
 * 是「正在填写归档理由」的那一条；同一时刻只允许一条（理由输入框是单实例，避免一屏
 * 多个输入框互相覆盖）。
 */
data class MemoryUiState(
    val phase: MemoryPhase = MemoryPhase.Loading,
    val layerFilter: String? = null,
    val statusFilter: String? = null,
    val readOnly: Boolean = false,
    val readOnlyReason: MemoryFailure? = null,
    val busy: String? = null,
    val actionError: String? = null,
    val archiveTargetId: String? = null,
    val archiveReason: String = "",
) {
    /** 当前列表（非 Content 态为空）。 */
    val items: List<MemoryItem>
        get() = (phase as? MemoryPhase.Content)?.items.orEmpty()

    /** 任何写操作的总闸门。 */
    val canWrite: Boolean
        get() = !readOnly

    /** 正在填写归档理由的条目（目标被刷新掉时为 null）。 */
    val archiveTarget: MemoryItem?
        get() = items.firstOrNull { it.id == archiveTargetId }
}

/**
 * 记忆页状态机。**不依赖 Compose**，测试直接构造。
 *
 * 每个写操作先看 [MemoryUiState.readOnly]，再看操作矩阵：不满足就**直接 return**，
 * 一个 HTTP 请求都不发。这是「按钮不组合」之外的第二道保险——组合状态可能在一次
 * 点击与一次 403 回来之间过期。
 */
class MemoryController(private val api: AdminApi) {

    var state by mutableStateOf(
        MemoryUiState(
            readOnly = !api.writable,
            readOnlyReason = if (api.writable) null else MemoryFailure.Unauthorized,
        ),
    )
        private set

    suspend fun load() {
        state = state.copy(phase = MemoryPhase.Loading, actionError = null)
        val query = MemoryQuery(layer = state.layerFilter, status = state.statusFilter)
        when (val result = api.listMemory(query)) {
            is AdminResult.Ok -> {
                val items = result.value.items
                state = state.copy(
                    phase = if (items.isEmpty()) MemoryPhase.Empty else MemoryPhase.Content(items),
                    readOnly = state.readOnly || !api.writable,
                    busy = null,
                )
            }
            AdminResult.Unauthorized -> state = state.copy(
                phase = MemoryPhase.Failure(MemoryFailure.Unauthorized, MEMORY_UNAUTHORIZED_TEXT),
                readOnly = true,
                readOnlyReason = MemoryFailure.Unauthorized,
                busy = null,
            )
            AdminResult.Forbidden -> state = state.copy(
                phase = MemoryPhase.Failure(MemoryFailure.Forbidden, MEMORY_FORBIDDEN_TEXT),
                readOnly = true,
                readOnlyReason = MemoryFailure.Forbidden,
                busy = null,
            )
            AdminResult.NotImplemented -> state = state.copy(
                phase = MemoryPhase.Failure(MemoryFailure.NotImplemented, MEMORY_NOT_IMPLEMENTED_TEXT),
                busy = null,
            )
            is AdminResult.Failure -> state = state.copy(
                phase = MemoryPhase.Failure(MemoryFailure.Transport, result.message.ifBlank { "管理面读取失败" }),
                busy = null,
            )
        }
    }

    /** 改 layer 筛选并重读（`null` = 不筛选，区别于空串，见 `memory.py:216-223`）。 */
    suspend fun setLayerFilter(layer: String?) {
        if (state.layerFilter == layer) return
        state = state.copy(layerFilter = layer)
        load()
    }

    /** 改 status 筛选并重读。 */
    suspend fun setStatusFilter(status: String?) {
        if (state.statusFilter == status) return
        state = state.copy(statusFilter = status)
        load()
    }

    /** 晋升会话层条目到全局；只有 session + staging/active 可晋升。 */
    suspend fun promote(item: MemoryItem) {
        if (state.readOnly || !canPromoteMemory(item)) return
        mutate(item.id) { api.promoteMemory(item.id) }
    }

    /** 打开某条的归档理由输入框（不写请求）。 */
    fun beginArchive(item: MemoryItem) {
        if (state.readOnly || !canArchiveMemory(item)) return
        state = state.copy(archiveTargetId = item.id, archiveReason = "", actionError = null)
    }

    fun cancelArchive() {
        state = state.copy(archiveTargetId = null, archiveReason = "")
    }

    /** 理由按 core 的 300 字符上限截断（超长 core 会 400，不必让用户先撞一次）。 */
    fun updateArchiveReason(value: String) {
        state = state.copy(archiveReason = value.take(MEMORY_ARCHIVE_REASON_MAX))
    }

    /** 确认归档：理由为空白时**不发请求**，只给一条可读错误（core 会拒绝 `{}`/空 reason）。 */
    suspend fun confirmArchive() {
        val item = state.archiveTarget ?: return
        archive(item, state.archiveReason)
    }

    /**
     * 归档。[reason] 必须先 trim 非空——core 的 `_text(body.get("reason"))` 对缺失/空白一律
     * `INVALID_ARGUMENT`，客户端发一个 `{}` 只会稳定 400，还多一条错误审计。
     */
    suspend fun archive(item: MemoryItem, reason: String) {
        if (state.readOnly || !canArchiveMemory(item)) return
        val resolved = reason.trim()
        if (resolved.isBlank()) {
            state = state.copy(actionError = MEMORY_ARCHIVE_REASON_REQUIRED_TEXT)
            return
        }
        state = state.copy(archiveTargetId = null, archiveReason = "")
        mutate(item.id) { api.archiveMemory(item.id, resolved) }
    }

    /** 恢复归档条目；只有 archived 可恢复。 */
    suspend fun restore(item: MemoryItem) {
        if (state.readOnly || !canRestoreMemory(item)) return
        mutate(item.id) { api.restoreMemory(item.id) }
    }

    private suspend fun mutate(id: String, call: suspend () -> AdminResult<*>) {
        if (state.readOnly) return
        state = state.copy(busy = id, actionError = null)
        when (val result = call()) {
            is AdminResult.Ok -> load()
            AdminResult.Unauthorized -> state = state.copy(
                phase = MemoryPhase.Failure(MemoryFailure.Unauthorized, MEMORY_UNAUTHORIZED_TEXT),
                readOnly = true,
                readOnlyReason = MemoryFailure.Unauthorized,
                busy = null,
            )
            // 403 不丢掉已加载的列表：切只读、说明原因、把写按钮全部藏起来。
            AdminResult.Forbidden -> state = state.copy(
                readOnly = true,
                readOnlyReason = MemoryFailure.Forbidden,
                busy = null,
                actionError = MEMORY_FORBIDDEN_TEXT,
            )
            AdminResult.NotImplemented -> state = state.copy(
                busy = null,
                actionError = MEMORY_NOT_IMPLEMENTED_TEXT,
            )
            is AdminResult.Failure -> state = state.copy(
                busy = null,
                actionError = result.message.ifBlank { "操作失败" },
            )
        }
    }
}

internal fun memoryLayerLabel(layer: String): String = when (layer) {
    MEMORY_LAYER_SESSION -> "会话"
    MEMORY_LAYER_GLOBAL -> "全局"
    else -> layer.ifBlank { "未知" }
}

internal fun memoryStatusLabel(status: String): String = when (status) {
    MEMORY_STATUS_STAGING -> "待定"
    MEMORY_STATUS_ACTIVE -> "生效"
    MEMORY_STATUS_ARCHIVED -> "已归档"
    MEMORY_STATUS_SUPERSEDED -> "已被取代"
    else -> status.ifBlank { "未知" }
}

internal fun MemoryFailure.title(): String = when (this) {
    MemoryFailure.Unauthorized -> "未授权"
    MemoryFailure.Forbidden -> "只读"
    MemoryFailure.NotImplemented -> "管理面未实现"
    MemoryFailure.Transport -> "读取记忆失败"
}

/**
 * `created_at` → `yyyy-MM-dd HH:mm`（UTC）。
 *
 * core 的 `_view()` 只是把 `meta.created_at` 原样透出，契约没写单位；module 页的
 * Datetime 按 epoch **秒** 解释，这里用数量级兜底：> 10^11 视为毫秒，否则视为秒。
 * 0/负值 = 后端没给时间，显示「时间未知」而不是 1970。
 */
internal fun memoryTimeLabel(createdAt: Long): String {
    if (createdAt <= 0L) return "时间未知"
    val epochSec = if (createdAt > 100_000_000_000L) createdAt / 1000L else createdAt
    val days = epochSec / 86400L
    val rem = epochSec % 86400L
    val (y, m, d) = civilFromDays(days)
    return buildString {
        append(y.toString().padStart(4, '0'))
        append('-').append(m.toString().padStart(2, '0'))
        append('-').append(d.toString().padStart(2, '0'))
        append(' ')
        append((rem / 3600L).toString().padStart(2, '0'))
        append(':')
        append(((rem % 3600L) / 60L).toString().padStart(2, '0'))
    }
}

/** Howard Hinnant 的 civil_from_days：纯整数历法，commonMain 可用（无 java.time）。 */
private fun civilFromDays(z: Long): Triple<Long, Int, Int> {
    val shifted = z + 719468L
    val era = (if (shifted >= 0) shifted else shifted - 146096L) / 146097L
    val doe = shifted - era * 146097L
    val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
    val y = yoe + era * 400L
    val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
    val mp = (5L * doy + 2L) / 153L
    val d = doy - (153L * mp + 2L) / 5L + 1L
    val m = if (mp < 10L) mp + 3L else mp - 9L
    return Triple(if (m <= 2L) y + 1L else y, m.toInt(), d.toInt())
}

/**
 * B3 · 记忆页。
 *
 * 布局：只读提示 → layer 筛选 → status 筛选 → 三态（加载/空/错误）→ 条目列表。
 * 只读时**整块写操作 Row 都不组合**（不是 disabled），列表仍可查看。
 * 没有编辑入口：条目正文只渲染为文本，不存在任何写 text 的控件（core 无 edit 端点）。
 *
 * [controller] 只给测试注入；生产调用只传 [api]，由 `remember(api)` 持有状态机。
 */
@Composable
fun MemoryScreen(
    api: AdminApi,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    controller: MemoryController? = null,
    /**
     * 0.2.0 B5 · 作为「我的」下的全屏子页打开时的返回入口。
     * null（默认）= 独立目的地形态，原有行为不变；非 null = 标题行前多一个「返回」。
     */
    onBack: (() -> Unit)? = null,
    /**
     * B10 · 未授权卡里的「去绑定管理面」出口。
     *
     * 唯一的形态现在是**子页**：宿主（`ProfileScreen` 的 `MemorySubpage`）总会传一个「打开
     * 绑定子页」的回调，卡上因此有按钮，点了由宿主把绑定子页打开。**不发任何请求**：
     * 「未授权时零网络请求」由 `AdminClient`（空 token 直接返回 `Unauthorized`）撑着，
     * 与按钮无关。
     *
     * 默认 `null` 只是给「独立目的地形态」（不画按钮、正文直接说路径）留的口子：**全仓目前
     * 没有任何调用点传 null**，生产与测试都是子页形态。保留默认值而不是改成必填 —— `null`
     * 是「不画按钮」的无害退化，文案与按钮共用 `onBindAdmin != null` 这一个判据；改成必填
     * 只会诱使调用方写空 lambda，卡片说「点下面的按钮」而按钮点了没反应。
     */
    onBindAdmin: (() -> Unit)? = null,
) {
    val skin = LocalSkin.current
    val ctrl = controller ?: remember(api) { MemoryController(api) }
    LaunchedEffect(ctrl) { ctrl.load() }
    val scope = rememberCoroutineScope()
    val state = ctrl.state

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                skin.Button(text = "返回", onClick = onBack, style = BtnStyle.Text)
                Spacer(Modifier.width(4.dp))
            }
            UiText("记忆", size = 20, weight = FontWeight.SemiBold)
            if (state.readOnly) {
                Spacer(Modifier.width(8.dp))
                UiText(
                    text = "只读",
                    size = 11,
                    color = skin.colors.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(skin.shapes.xs))
                        .background(skin.colors.surfaceVariant)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag(MEMORY_READONLY_TAG),
                )
            }
        }

        if (state.readOnly && state.phase is MemoryPhase.Content) {
            // B10 · 这一行没有按钮（列表已经画出来了），固定用「无入口」口径。
            UiText(
                text = when (state.readOnlyReason) {
                    MemoryFailure.Unauthorized -> adminUnauthorizedText(hasBindEntry = false)
                    else -> MEMORY_FORBIDDEN_TEXT
                },
                size = 12,
                color = skin.colors.onSurfaceVariant,
            )
        }

        SectionLabel("层级")
        FilterRow {
            FilterChip("全部", selected = state.layerFilter == null) {
                scope.launch { ctrl.setLayerFilter(null) }
            }
            FilterChip("会话", selected = state.layerFilter == MEMORY_LAYER_SESSION) {
                scope.launch { ctrl.setLayerFilter(MEMORY_LAYER_SESSION) }
            }
            FilterChip("全局", selected = state.layerFilter == MEMORY_LAYER_GLOBAL) {
                scope.launch { ctrl.setLayerFilter(MEMORY_LAYER_GLOBAL) }
            }
        }

        SectionLabel("状态")
        FilterRow {
            FilterChip("全部", selected = state.statusFilter == null) {
                scope.launch { ctrl.setStatusFilter(null) }
            }
            FilterChip("待定", selected = state.statusFilter == MEMORY_STATUS_STAGING) {
                scope.launch { ctrl.setStatusFilter(MEMORY_STATUS_STAGING) }
            }
            FilterChip("生效", selected = state.statusFilter == MEMORY_STATUS_ACTIVE) {
                scope.launch { ctrl.setStatusFilter(MEMORY_STATUS_ACTIVE) }
            }
            FilterChip("已归档", selected = state.statusFilter == MEMORY_STATUS_ARCHIVED) {
                scope.launch { ctrl.setStatusFilter(MEMORY_STATUS_ARCHIVED) }
            }
            FilterChip("已被取代", selected = state.statusFilter == MEMORY_STATUS_SUPERSEDED) {
                scope.launch { ctrl.setStatusFilter(MEMORY_STATUS_SUPERSEDED) }
            }
        }

        when (val phase = state.phase) {
            MemoryPhase.Loading -> EmptyStateCard(
                icon = VadeIcons.Waiting,
                title = "正在加载记忆",
                body = "正在从管理面读取记忆条目…",
                modifier = Modifier.testTag(MEMORY_LOADING_TAG),
            )

            MemoryPhase.Empty -> EmptyStateCard(
                icon = VadeIcons.Empty,
                title = "没有记忆条目",
                body = MEMORY_EMPTY_TEXT,
                modifier = Modifier.testTag(MEMORY_EMPTY_TAG),
            )

            is MemoryPhase.Failure -> EmptyStateCard(
                icon = VadeIcons.Failed,
                title = phase.reason.title(),
                // B10 · 未授权这一支的正文由「卡里有没有出口」决定；其余分支用状态机原文。
                body = if (phase.reason == MemoryFailure.Unauthorized) {
                    adminUnauthorizedText(hasBindEntry = onBindAdmin != null)
                } else {
                    phase.message
                },
                modifier = Modifier.testTag(MEMORY_ERROR_TAG),
                action = {
                    // 先抓成局部 val：下面要在分支里把非空的回调直接交给 Button。
                    val bindEntry = onBindAdmin
                    // 只有传输类失败值得重试；401/403/501 的下一步不是「再点一次」。
                    if (phase.reason == MemoryFailure.Transport) {
                        skin.Button(text = "重试", onClick = { scope.launch { ctrl.load() } })
                    } else if (phase.reason == MemoryFailure.Unauthorized && bindEntry != null) {
                        // B10 · 401 的下一步是「去绑定」：没有这个回调时这一步只能写在正文里。
                        skin.Button(
                            text = ADMIN_BIND_ENTRY_LABEL,
                            onClick = bindEntry,
                            style = BtnStyle.Text,
                        )
                    }
                },
            )

            is MemoryPhase.Content -> {
                SectionLabel("记忆（${phase.items.size}）")
                phase.items.forEach { item ->
                    MemoryRow(
                        item = item,
                        state = state,
                        scope = scope,
                        controller = ctrl,
                    )
                }
            }
        }

        state.actionError?.let { message ->
            UiText(
                text = message,
                size = 12,
                color = skin.colors.error,
                modifier = Modifier.testTag(MEMORY_ACTION_ERROR_TAG),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun FilterRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    LocalSkin.current.Button(
        text = label,
        onClick = onClick,
        style = if (selected) BtnStyle.Primary else BtnStyle.Text,
    )
}

/**
 * 一条记忆。正文只读：core 没有 edit 端点，这里**不组合**任何输入正文的控件。
 * 归档理由输入框只在用户点了「归档」之后出现在该条下方。
 */
@Composable
private fun MemoryRow(
    item: MemoryItem,
    state: MemoryUiState,
    scope: CoroutineScope,
    controller: MemoryController,
) {
    val skin = LocalSkin.current
    GroupCard {
        skin.ListItem(
            title = item.text.ifBlank { "（无正文）" },
            subtitle = buildString {
                append(memoryLayerLabel(item.layer))
                append(" · ")
                append(memoryStatusLabel(item.status))
                append(" · ")
                append(memoryTimeLabel(item.created_at))
                if (item.namespace.isNotBlank()) {
                    append(" · ")
                    append(item.namespace)
                }
            },
        )
        if (item.tags.isNotEmpty()) {
            UiText(
                text = item.tags.joinToString(" · "),
                size = 11,
                color = skin.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }

        if (!state.readOnly) {
            val canPromote = canPromoteMemory(item)
            val canArchive = canArchiveMemory(item)
            val canRestore = canRestoreMemory(item)
            if (canPromote || canArchive || canRestore) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val enabled = state.busy == null
                    if (canPromote) {
                        skin.Button(
                            text = "晋升",
                            onClick = { scope.launch { controller.promote(item) } },
                            style = BtnStyle.Secondary,
                            enabled = enabled,
                        )
                    }
                    if (canArchive) {
                        skin.Button(
                            text = "归档",
                            onClick = { controller.beginArchive(item) },
                            style = BtnStyle.Danger,
                            enabled = enabled,
                        )
                    }
                    if (canRestore) {
                        skin.Button(
                            text = "恢复",
                            onClick = { scope.launch { controller.restore(item) } },
                            style = BtnStyle.Primary,
                            enabled = enabled,
                        )
                    }
                }
            }
        }

        if (state.archiveTargetId == item.id) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                skin.TextField(
                    value = state.archiveReason,
                    onValueChange = { controller.updateArchiveReason(it) },
                    placeholder = "归档理由（必填，≤ $MEMORY_ARCHIVE_REASON_MAX 字符）",
                    label = "归档理由",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    skin.Button(
                        text = "确认归档",
                        onClick = { scope.launch { controller.confirmArchive() } },
                        style = BtnStyle.Danger,
                        enabled = state.busy == null,
                    )
                    skin.Button(
                        text = "取消",
                        onClick = { controller.cancelArchive() },
                        style = BtnStyle.Text,
                        enabled = state.busy == null,
                    )
                }
            }
        }

        if (state.busy == item.id) {
            UiText(
                text = "处理中…",
                size = 11,
                color = skin.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
    }
}
