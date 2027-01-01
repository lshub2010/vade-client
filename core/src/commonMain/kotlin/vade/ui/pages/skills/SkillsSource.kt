package vade.ui.pages.skills

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 技能页的数据缝（第 4B 棒定义形状，不接真管理面）。
 *
 * 旧 `destinations/SkillsScreen.kt` 走的是 `AdminApi`（`GET/PATCH /admin/api/skills*`），
 * 401 / 403 / 501 各有独立分支。本棒把那条链收成 [SkillsState] 一个流：
 *
 *  - 真源接入（第 5 棒）时让管理面适配器投影成这个流，页面一行不用改；
 *  - 「未授权」不是「出错」也不是「空列表」—— 它是 [SkillsState.Unauthorized]，
 *    页面上给的是**绑定入口**，不是重试按钮（重试永远不会成功）。
 */
interface SkillsSource {

    /** 技能列表状态。页面只读这一个流。 */
    val skills: StateFlow<SkillsState>

    /** 是否假数据（决定页面画不画「假数据」提示）。 */
    val isFake: Boolean get() = false

    /** A browser admin cookie can read but must never advertise a write path. */
    val writable: Boolean get() = true

    /** 重读一次列表（首读 / 重试）。 */
    suspend fun refresh()

    /**
     * 启用 / 停用一条技能。
     *
     * 只有 [SkillStatus.Enabled] 与 [SkillStatus.Disabled] 可切换（与 core 的
     * `PATCH /skills/<name>` 一致）；其余状态实现侧必须直接忽略，页面也不给开关。
     */
    suspend fun setEnabled(id: String, enabled: Boolean)
}

/** 一条技能的运行状态（对应 core `skills.py` 的 status 字段）。 */
enum class SkillStatus {
    /** 已启用，可被会话调用。 */
    Enabled,

    /** 已装但被停用。 */
    Disabled,

    /** 提案待审核：批准 / 拒绝前不可切换启停。 */
    Pending,

    /** 装了但当前不可用（依赖缺失 / 版本过期）。 */
    Unavailable,
}

/**
 * 一条技能。
 *
 * @param origin 来源（「内置」「本地安装」「上游提案」…）。空串 = 真源没报。
 * @param revision 当前修订号；`0` = 真源没给。
 */
@Immutable
data class SkillEntry(
    val id: String,
    val title: String,
    val description: String = "",
    val status: SkillStatus,
    val origin: String = "",
    val revision: Int = 0,
    /** 不可用原因（只对 [SkillStatus.Unavailable] 有意义）。 */
    val unavailableReason: String = "",
    /** Missing tools and "pending" can coexist. Do not hide an unavailable proposal. */
    val awaitingReview: Boolean = status == SkillStatus.Pending,
)

/** 技能列表的状态。 */
sealed interface SkillsState {

    /** 首读在飞。 */
    data object Loading : SkillsState

    /** 读到了。 */
    data class Loaded(val skills: List<SkillEntry>) : SkillsState

    /** 读到了，core 一个技能都没装。 */
    data object Empty : SkillsState

    /**
     * 没有管理面凭据（401）。下一步是「去绑定」，不是「重试」。
     *
     * @param detail 管理面原话（若有），原样展示以便核对。
     */
    data class Unauthorized(val detail: String = "") : SkillsState

    /**
     * 读失败。
     *
     * @param readOnly 管理面把当前会话判为只读（403）：列表可能还能看，但写操作全关。
     */
    data class Failed(
        val message: String,
        val retryable: Boolean,
        val readOnly: Boolean = false,
    ) : SkillsState
}

/** 启用 / 停用是否可写（待审核与不可用的行没有开关）。 */
fun SkillEntry.canToggle(): Boolean =
    !awaitingReview && (status == SkillStatus.Enabled || status == SkillStatus.Disabled)

/** 状态 → 中文标签（页面与汇总共用一份）。 */
fun SkillStatus.label(): String = when (this) {
    SkillStatus.Enabled -> "已启用"
    SkillStatus.Disabled -> "已停用"
    SkillStatus.Pending -> "待审核"
    SkillStatus.Unavailable -> "不可用"
}

/** [FakeSkillsSource] 停在哪个状态上。 */
enum class FakeSkillsScenario {
    /** 正常夹具：5 条，覆盖启用 / 停用 / 待审核 / 不可用。 */
    Fixtures,

    /** 读到了，但一个技能都没有。 */
    Empty,

    /** 没有管理面凭据（401）。 */
    Unauthorized,

    /** 读失败，可重试。 */
    FailedRetryable,
}

/**
 * 假数据源：让 [SkillsPage] 能独立渲染，并让「启用 / 停用」这条链真的可跑。
 *
 * 所有改动只在本进程内存里；[isFake] 为 `true` —— 页面必须写明「假数据」。
 */
class FakeSkillsSource(
    private val scenario: FakeSkillsScenario = FakeSkillsScenario.Fixtures,
    private val loadDelayMs: Long = 0L,
) : SkillsSource {

    private val _state = MutableStateFlow<SkillsState>(SkillsState.Loading)
    override val skills: StateFlow<SkillsState> = _state.asStateFlow()
    override val isFake: Boolean = true

    private val items = fixtureSkills().toMutableList()

    override suspend fun refresh() {
        if (_state.value !is SkillsState.Loaded) _state.value = SkillsState.Loading
        if (loadDelayMs > 0) delay(loadDelayMs)
        _state.value = when (scenario) {
            FakeSkillsScenario.Empty -> SkillsState.Empty
            FakeSkillsScenario.Unauthorized -> SkillsState.Unauthorized(
                detail = "401：缺少管理员访问令牌（Bearer）",
            )
            FakeSkillsScenario.FailedRetryable -> SkillsState.Failed(
                message = "TIMEOUT：管理面在 10 秒内没有回包",
                retryable = true,
            )
            FakeSkillsScenario.Fixtures ->
                if (items.isEmpty()) SkillsState.Empty else SkillsState.Loaded(items.toList())
        }
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        if (_state.value !is SkillsState.Loaded) return
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        val current = items[index]
        if (!current.canToggle()) return
        items[index] = current.copy(
            status = if (enabled) SkillStatus.Enabled else SkillStatus.Disabled,
        )
        _state.value = SkillsState.Loaded(items.toList())
    }
}

/** 夹具：5 条，覆盖四种状态与「无来源 / 无修订号」。 */
private fun fixtureSkills(): List<SkillEntry> = listOf(
    SkillEntry(
        id = "pdf-extract",
        title = "PDF 抽取",
        description = "从 PDF / 扫描件提取文本与表格。",
        status = SkillStatus.Enabled,
        origin = "内置",
        revision = 7,
    ),
    SkillEntry(
        id = "commit-hygiene",
        title = "提交卫生检查",
        description = "提交前检查 diff：临时调试语句、密钥、超长行。",
        status = SkillStatus.Enabled,
        origin = "本地安装",
        revision = 3,
    ),
    SkillEntry(
        id = "changelog-writer",
        title = "变更日志撰写",
        description = "按提交历史生成面向用户的变更说明。",
        status = SkillStatus.Disabled,
        origin = "本地安装",
        revision = 1,
    ),
    SkillEntry(
        id = "sql-reviewer",
        title = "SQL 审查（上游提案）",
        description = "检查慢查询与缺失索引，给出改写建议。",
        status = SkillStatus.Pending,
        origin = "上游提案",
        revision = 2,
    ),
    SkillEntry(
        id = "browser-smoke",
        title = "浏览器冒烟测试",
        description = "用无头浏览器跑一组页面断言。",
        status = SkillStatus.Unavailable,
        origin = "本地安装",
        revision = 0,
        unavailableReason = "未安装 Playwright 运行时；装好后会自动恢复。",
    ),
)
