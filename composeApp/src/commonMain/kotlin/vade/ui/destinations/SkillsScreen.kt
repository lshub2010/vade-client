package vade.ui.destinations

import androidx.compose.foundation.background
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
import vade.ui.admin.SkillDetail
import vade.ui.admin.SkillSummary
import vade.ui.admin.adminUnauthorizedText
import vade.ui.icon.VadeIcons
import vade.ui.skin.BtnStyle
import vade.ui.skin.LocalSkin

/** core `skills.py:48` 的五个 status；UI 只按这五个分支着色/给操作。 */
const val SKILL_STATUS_ACTIVE: String = "active"
const val SKILL_STATUS_PENDING: String = "pending"
const val SKILL_STATUS_DISABLED: String = "disabled"
const val SKILL_STATUS_STALE: String = "stale"
const val SKILL_STATUS_UNAVAILABLE: String = "unavailable"

/**
 * 拒绝提案时写进审计的默认理由。
 *
 * core 的 `reject` **要求**非空 reason（`skills.py:312-314`，300 字符上限），所以 UI 不能
 * 发一个空串。本棒不造自由文本输入框（那是下一棒的交互细化），但理由必须是真话：
 * 这条审计属于「用户在技能页点的拒绝」，不是管理员写的审阅意见。
 */
const val SKILLS_DEFAULT_REJECT_REASON: String = "用户在技能页拒绝"

/**
 * 未授权卡正文的「卡里没有按钮」口径（= 独立目的地形态）。
 *
 * B10 · 值搬到了 `admin/AdminUnauthorized.kt`：那里是不依赖 Compose 的纯常量 + 纯函数，
 * 本机能真跑；这里保留这个名字是因为它是既有测试与文档的钉子。**两者必须是同一个字符串**
 * —— 别在这里又写一份字面量。B9 之后的正确出口在 App 内（「我的」→「绑定管理面」），
 * 旧文案「请在 core 的管理面完成设备绑定」会让用户去开浏览器找一个已经不存在的步骤。
 */
const val SKILLS_UNAUTHORIZED_TEXT: String = ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY
const val SKILLS_FORBIDDEN_TEXT: String =
    "只读：管理面把当前会话判为只读，写操作已隐藏。请用已绑定的设备（Bearer）会话打开。"
const val SKILLS_NOT_IMPLEMENTED_TEXT: String =
    "管理面尚未实现这个能力（501 UNSUPPORTED）；重试不会改变结果。"
const val SKILLS_EMPTY_TEXT: String =
    "core 还没有安装任何技能。安装入口在管理面；技能页只负责查看与审核。"

const val SKILLS_READONLY_TAG: String = "skills-readonly"
const val SKILLS_LOADING_TAG: String = "skills-loading"
const val SKILLS_EMPTY_TAG: String = "skills-empty"
const val SKILLS_ERROR_TAG: String = "skills-error"
const val SKILLS_ACTION_ERROR_TAG: String = "skills-action-error"

/**
 * B2 · 技能页（FR-8.63）的加载/空/错误三态，外加 401/403/501 各自独立的分支。
 *
 * 为什么 401、403、501 不能合并成「加载失败」：下一步动作完全不同 ——
 * 401 要去绑定设备、403 只能看、501 只能等 core 实现。把它们画成同一张「重试」卡，
 * 用户会反复点一个永远不会成功的按钮。
 */
enum class SkillsFailure {
    Unauthorized,
    Forbidden,
    NotImplemented,
    Transport,
}

sealed interface SkillsPhase {
    data object Loading : SkillsPhase
    data object Empty : SkillsPhase
    data class Content(val skills: List<SkillSummary>) : SkillsPhase
    data class Failure(val reason: SkillsFailure, val message: String) : SkillsPhase
}

/**
 * [SkillsScreen] 的纯状态。`readOnly` 一旦为真就不再回落：403 是一次**权限结论**，
 * 不是一次可重试的抖动；把按钮重新放出来只会制造第二次 403。
 */
data class SkillsUiState(
    val phase: SkillsPhase = SkillsPhase.Loading,
    val readOnly: Boolean = false,
    /** 只读的原因：未授权（没有 token）与 403（管理面拒绝）文案不同。 */
    val readOnlyReason: SkillsFailure? = null,
    val busy: String? = null,
    val actionError: String? = null,
) {
    /** 当前列表里的全部技能（非 Content 态为空）。 */
    val skills: List<SkillSummary>
        get() = (phase as? SkillsPhase.Content)?.skills.orEmpty()

    /** 审核队列：`status == pending`（core 把 pending 作为状态返回，见 `skills.py:206-208`）。 */
    val pending: List<SkillSummary>
        get() = skills.filter { it.status == SKILL_STATUS_PENDING }

    /** 只读态或没有 pending 时，绝不显示「批准」。 */
    val canApprove: Boolean
        get() = !readOnly && pending.isNotEmpty()

    /** 任何写操作（启停/批准/拒绝/回滚）的总闸门。 */
    val canWrite: Boolean
        get() = !readOnly
}

/**
 * 技能页的状态机。**不依赖 Compose UI**：测试直接构造它、注入假 [AdminApi] 并断言
 * 状态转移与「只读时零请求」，不需要渲染。
 *
 * 所有写操作先看 [SkillsUiState.readOnly]：只读时**直接 return**，一个 HTTP 请求都不发。
 * 这是「隐藏按钮」之外的第二道保险 —— 组合状态可能在一次点击与一次 403 回来之间过期。
 */
class SkillsController(private val api: AdminApi) {

    var state by mutableStateOf(
        SkillsUiState(
            readOnly = !api.writable,
            readOnlyReason = if (api.writable) null else SkillsFailure.Unauthorized,
        ),
    )
        private set

    suspend fun load() {
        state = state.copy(phase = SkillsPhase.Loading, actionError = null)
        when (val result = api.listSkills()) {
            is AdminResult.Ok -> {
                val items = result.value.items
                state = state.copy(
                    phase = if (items.isEmpty()) SkillsPhase.Empty else SkillsPhase.Content(items),
                    readOnly = state.readOnly || !api.writable,
                    busy = null,
                )
            }
            AdminResult.Unauthorized -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.Unauthorized, SKILLS_UNAUTHORIZED_TEXT),
                readOnly = true,
                readOnlyReason = SkillsFailure.Unauthorized,
                busy = null,
            )
            AdminResult.Forbidden -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.Forbidden, SKILLS_FORBIDDEN_TEXT),
                readOnly = true,
                readOnlyReason = SkillsFailure.Forbidden,
                busy = null,
            )
            AdminResult.NotImplemented -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.NotImplemented, SKILLS_NOT_IMPLEMENTED_TEXT),
                busy = null,
            )
            is AdminResult.Failure -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.Transport, result.message.ifBlank { "管理面读取失败" }),
                busy = null,
            )
        }
    }

    /** 启停（`PATCH`）：只有 active/disabled 两个状态可切换，pending 用 approve/reject。 */
    suspend fun setEnabled(skill: SkillSummary, enabled: Boolean) {
        if (state.readOnly) return
        if (skill.status != SKILL_STATUS_ACTIVE && skill.status != SKILL_STATUS_DISABLED) return
        mutate(skill.name) {
            api.setSkillStatus(skill.name, if (enabled) SKILL_STATUS_ACTIVE else SKILL_STATUS_DISABLED)
        }
    }

    /** 批准待审提案（用 pending 行自己的 revision 作 CAS token，见 `skills.py:296-301`）。 */
    suspend fun approve(skill: SkillSummary) {
        if (state.readOnly) return
        if (skill.status != SKILL_STATUS_PENDING) return
        mutate(skill.name) { api.approveSkill(skill.name, skill.revision) }
    }

    /** 拒绝待审提案；[reason] 不能为空（core 会 400），空白时退回审计用的默认理由。 */
    suspend fun reject(skill: SkillSummary, reason: String = SKILLS_DEFAULT_REJECT_REASON) {
        if (state.readOnly) return
        if (skill.status != SKILL_STATUS_PENDING) return
        val resolved = reason.trim().ifBlank { SKILLS_DEFAULT_REJECT_REASON }
        mutate(skill.name) { api.rejectSkill(skill.name, skill.revision, resolved) }
    }

    /**
     * 回滚到**当前 revision 之前最近的一版**。
     *
     * 列表行只有 `revision`，没有历史索引，所以先读详情（`history` 由后端给出，正文不含）；
     * 找不到更早版本时给出一条可读的失败，而不是猜 `revision - 1` —— 那个版本可能不存在，
     * core 会拒绝，用户却不知道为什么。
     */
    suspend fun rollback(name: String) {
        if (state.readOnly) return
        state = state.copy(busy = name, actionError = null)
        when (val detail = api.getSkill(name)) {
            is AdminResult.Ok -> {
                val target = detail.value.rollbackTarget()
                if (target == null) {
                    state = state.copy(busy = null, actionError = "没有可回滚的历史版本（当前 rev ${detail.value.revision}）")
                    return
                }
                mutate(name) { api.rollbackSkill(name, target) }
            }
            AdminResult.Unauthorized -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.Unauthorized, SKILLS_UNAUTHORIZED_TEXT),
                readOnly = true,
                readOnlyReason = SkillsFailure.Unauthorized,
                busy = null,
            )
            AdminResult.Forbidden -> state = state.copy(
                readOnly = true,
                readOnlyReason = SkillsFailure.Forbidden,
                busy = null,
                actionError = SKILLS_FORBIDDEN_TEXT,
            )
            AdminResult.NotImplemented -> state = state.copy(
                busy = null,
                actionError = SKILLS_NOT_IMPLEMENTED_TEXT,
            )
            is AdminResult.Failure -> state = state.copy(
                busy = null,
                actionError = detail.message.ifBlank { "读取技能详情失败" },
            )
        }
    }

    private suspend fun mutate(name: String, call: suspend () -> AdminResult<*>) {
        if (state.readOnly) return
        state = state.copy(busy = name, actionError = null)
        when (val result = call()) {
            is AdminResult.Ok -> load()
            AdminResult.Unauthorized -> state = state.copy(
                phase = SkillsPhase.Failure(SkillsFailure.Unauthorized, SKILLS_UNAUTHORIZED_TEXT),
                readOnly = true,
                readOnlyReason = SkillsFailure.Unauthorized,
                busy = null,
            )
            // 403 不丢掉已加载的列表：切只读、说明原因、把写按钮全部藏起来。
            AdminResult.Forbidden -> state = state.copy(
                readOnly = true,
                readOnlyReason = SkillsFailure.Forbidden,
                busy = null,
                actionError = SKILLS_FORBIDDEN_TEXT,
            )
            AdminResult.NotImplemented -> state = state.copy(
                busy = null,
                actionError = SKILLS_NOT_IMPLEMENTED_TEXT,
            )
            is AdminResult.Failure -> state = state.copy(
                busy = null,
                actionError = result.message.ifBlank { "操作失败" },
            )
        }
    }
}

/** 详情里「比当前小、且最大」的历史 revision；没有历史 = null。 */
internal fun SkillDetail.rollbackTarget(): Int? =
    history.map { it.revision }
        .filter { it < revision }
        .maxOrNull()

internal fun skillStatusLabel(status: String): String = when (status) {
    SKILL_STATUS_ACTIVE -> "启用"
    SKILL_STATUS_PENDING -> "待审核"
    SKILL_STATUS_DISABLED -> "已停用"
    SKILL_STATUS_STALE -> "已过期"
    SKILL_STATUS_UNAVAILABLE -> "不可用"
    else -> status.ifBlank { "未知" }
}

internal fun SkillsFailure.title(): String = when (this) {
    SkillsFailure.Unauthorized -> "未授权"
    SkillsFailure.Forbidden -> "只读"
    SkillsFailure.NotImplemented -> "管理面未实现"
    SkillsFailure.Transport -> "读取技能失败"
}

/**
 * B2 · 技能页。
 *
 * 布局：只读提示 → 三态（加载中 / 空 / 错误）→ 待审核队列 → 全部技能。
 * 只读时**整块写操作 Row 都不组合**（不是 disabled 后点了报错），审核队列仍可查看。
 *
 * [controller] 只给测试注入；生产调用只传 [api]，由 `remember(api)` 持有状态机。
 */
@Composable
fun SkillsScreen(
    api: AdminApi,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    controller: SkillsController? = null,
    /**
     * 0.2.0 B5 · 作为「我的」下的全屏子页打开时的返回入口。
     *
     * null（默认）= 独立目的地形态，不画返回（原有行为，逐字节不变）。
     * 非 null = 子页形态，标题行最前面多一个「返回」。**只加一个按钮**：标题仍然只有
     * 一个（本页自己的那一个），不另起一个 `SubpageHeader` —— 那会画出两个「技能」。
     */
    onBack: (() -> Unit)? = null,
    /**
     * B10 · 未授权卡里的「去绑定管理面」出口。
     *
     * 唯一的形态现在是**子页**：宿主（`ProfileScreen` 的 `SkillsSubpage`）总会传一个
     * 「打开绑定子页」的回调，卡上因此有按钮 —— 用户进了技能页看到「未授权」，当场就能去
     * 绑定，不用自己退回「我的」再找那一行。
     *
     * 默认 `null` 只是给「独立目的地形态」（不画按钮、正文直接说路径）留的口子：**全仓目前
     * 没有任何调用点传 null**，生产（`ProfileScreen.kt` 的两个调用点）与测试都是子页形态。
     * 之所以留着默认值而不是删掉：`null` 是「不画按钮」的无害退化 —— 正文与按钮共用同一个
     * 判据（`hasBindEntry = onBindAdmin != null`），不会指向不存在的控件；而如果把参数改成
     * 必填，调用方为了省事会写 `onBindAdmin = {}`，卡片照样说「点下面的按钮」却点不出任何
     * 东西，那比 null 更糟。
     *
     * **纯导航**：点什么都不会发请求。未授权时「零网络请求」的契约由 `AdminClient`
     * （空 token 直接返回 `Unauthorized`）撑着，与这里有没有按钮无关。
     */
    onBindAdmin: (() -> Unit)? = null,
) {
    val skin = LocalSkin.current
    val ctrl = controller ?: remember(api) { SkillsController(api) }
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
            UiText("技能", size = 20, weight = FontWeight.SemiBold)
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
                        .testTag(SKILLS_READONLY_TAG),
                )
            }
        }

        if (state.readOnly && state.phase is SkillsPhase.Content) {
            // 列表还能看时的常驻只读说明；失败态由下面的错误卡说同一件事，不重复。
            // B10 · 这一行**没有**按钮：它只在「只读 + 列表已渲染」时出现，此时屏幕上没有
            // 错误卡，也就没有卡上那个「去绑定管理面」按钮，唯一的出口是「我的」→「绑定管理面」。
            // 所以固定用「无入口」口径，不跟 `onBindAdmin` 走 —— 否则会说「点下面的按钮」而
            // 下面没有。
            UiText(
                text = when (state.readOnlyReason) {
                    SkillsFailure.Unauthorized -> adminUnauthorizedText(hasBindEntry = false)
                    else -> SKILLS_FORBIDDEN_TEXT
                },
                size = 12,
                color = skin.colors.onSurfaceVariant,
            )
        }

        when (val phase = state.phase) {
            SkillsPhase.Loading -> EmptyStateCard(
                icon = VadeIcons.Waiting,
                title = "正在加载技能",
                body = "正在从管理面读取技能列表与审核队列…",
                modifier = Modifier.testTag(SKILLS_LOADING_TAG),
            )

            SkillsPhase.Empty -> EmptyStateCard(
                icon = VadeIcons.Empty,
                title = "暂无技能",
                body = SKILLS_EMPTY_TEXT,
                modifier = Modifier.testTag(SKILLS_EMPTY_TAG),
            )

            is SkillsPhase.Failure -> EmptyStateCard(
                icon = VadeIcons.Failed,
                title = phase.reason.title(),
                // B10 · 未授权这一支的正文由「卡里有没有出口」决定（状态机不知道宿主接没接线）；
                // 其余分支照旧用状态机给的原文。
                body = if (phase.reason == SkillsFailure.Unauthorized) {
                    adminUnauthorizedText(hasBindEntry = onBindAdmin != null)
                } else {
                    phase.message
                },
                modifier = Modifier.testTag(SKILLS_ERROR_TAG),
                action = {
                    // 先抓成局部 val：下面要在分支里把非空的回调直接交给 Button。
                    val bindEntry = onBindAdmin
                    // 只有传输类失败值得重试；401/403/501 的下一步不是「再点一次」。
                    if (phase.reason == SkillsFailure.Transport) {
                        skin.Button(text = "重试", onClick = { scope.launch { ctrl.load() } })
                    } else if (phase.reason == SkillsFailure.Unauthorized && bindEntry != null) {
                        // B10 · 401 的下一步是「去绑定」：没有这个回调时这一步只能写在正文里。
                        skin.Button(
                            text = ADMIN_BIND_ENTRY_LABEL,
                            onClick = bindEntry,
                            style = BtnStyle.Text,
                        )
                    }
                },
            )

            is SkillsPhase.Content -> {
                if (state.pending.isNotEmpty()) {
                    SectionLabel("待审核（${state.pending.size}）")
                    state.pending.forEach { skill ->
                        SkillRow(
                            skill = skill,
                            state = state,
                            scope = scope,
                            controller = ctrl,
                        )
                    }
                }
                SectionLabel("全部技能（${phase.skills.size}）")
                phase.skills.forEach { skill ->
                    SkillRow(
                        skill = skill,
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
                modifier = Modifier.testTag(SKILLS_ACTION_ERROR_TAG),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SkillRow(
    skill: SkillSummary,
    state: SkillsUiState,
    scope: CoroutineScope,
    controller: SkillsController,
) {
    val skin = LocalSkin.current
    GroupCard {
        skin.ListItem(
            title = skill.name,
            subtitle = buildString {
                append(skillStatusLabel(skill.status))
                append(" · ")
                append(skill.origin)
                append(" · rev ")
                append(skill.revision)
                if (!skill.available) append(" · 不可用")
            },
        )
        if (!state.readOnly) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val enabled = state.busy == null
                if (skill.status == SKILL_STATUS_ACTIVE || skill.status == SKILL_STATUS_DISABLED) {
                    val turningOn = skill.status == SKILL_STATUS_DISABLED
                    skin.Button(
                        text = if (turningOn) "启用" else "停用",
                        onClick = { scope.launch { controller.setEnabled(skill, turningOn) } },
                        style = BtnStyle.Secondary,
                        enabled = enabled,
                    )
                }
                if (skill.status == SKILL_STATUS_PENDING) {
                    skin.Button(
                        text = "批准",
                        onClick = { scope.launch { controller.approve(skill) } },
                        style = BtnStyle.Primary,
                        enabled = enabled,
                    )
                    skin.Button(
                        text = "拒绝",
                        onClick = { scope.launch { controller.reject(skill) } },
                        style = BtnStyle.Danger,
                        enabled = enabled,
                    )
                }
                if (skill.revision > 0) {
                    skin.Button(
                        text = "回滚",
                        onClick = { scope.launch { controller.rollback(skill.name) } },
                        style = BtnStyle.Text,
                        enabled = enabled,
                    )
                }
            }
        }
        if (state.busy == skill.name) {
            UiText(
                text = "处理中…",
                size = 11,
                color = skin.colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
    }
}