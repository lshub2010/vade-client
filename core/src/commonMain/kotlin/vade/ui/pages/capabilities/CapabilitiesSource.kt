package vade.ui.pages.capabilities

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 能力页的数据缝（第 4B 棒定义形状，不接真 core）。
 *
 * 旧 `destinations/CapabilitiesScreen.kt` 读的是 `ui/modules` 清单（`ModuleCatalog`）与
 * 模块页面源；本棒把那条链收成一个流：[CapabilitiesState]。真源接入（第 5 棒）时让
 * `ui/modules` 的 loader 投影成这个状态，页面一行不用改。
 *
 * 与旧页的对应关系：
 *  - 旧页的「模块」三态卡（加载 / 失败 + 重试 / 方法不存在）→ [CapabilitiesState] 的
 *    Loading / Failed(retryable=false 时是「不支持」) / Empty；
 *  - 旧页的模块行（显示名 / 身份 / 版本 / 在线态 / 页数）→ [CapabilityModule]；
 *  - 旧页的「模块页面」入口 → 行展开里的页面数与说明（本棒不做模块页宿主，那是
 *    独立的一棒；入口保留在行内，点了展开而不是跳走）。
 */
interface CapabilitiesSource {

    /** 模块清单状态。页面只读这一个流。 */
    val capabilities: StateFlow<CapabilitiesState>

    /** 是否假数据（决定页面画不画「假数据」提示）。 */
    val isFake: Boolean get() = false

    /** 重读一次。 */
    suspend fun refresh()
}

/** 能力 / 模块的种类 —— 页面按它分组（旧页是按清单顺序平铺的）。 */
enum class CapabilityKind {
    /** 可被调用的工具（文件、终端、浏览器…）。 */
    Tool,

    /** 提供推理的模型 / provider。 */
    Model,

    /** 已安装的技能包。 */
    Skill,

    /** 外部集成（MCP、Webhook…）。 */
    Integration,
}

/**
 * 一个能力 / 模块实例。
 *
 * @param id 稳定标识（清单里的 `module_id` / `instance_id`）。
 * @param version 版本号；空串 = core 没报（页面写「版本未报」，不编一个）。
 * @param available `false` = 装了但当前不可用（离线 / 权限 / 依赖缺失）。
 * @param unavailableReason 不可用原因；`available == true` 时为空。
 * @param pageCount 该模块声明的 UI 页面数（0 = 没有页面，页面不画入口）。
 * @param description 一句话说明这个能力做什么。
 * @param permissions 需要的权限清单（空表 = core 没报，不是「无权限」）。
 */
@Immutable
data class CapabilityModule(
    val id: String,
    val title: String,
    val kind: CapabilityKind,
    val version: String = "",
    val available: Boolean = true,
    val unavailableReason: String = "",
    val pageCount: Int = 0,
    val description: String = "",
    val permissions: List<String> = emptyList(),
)

/** 一个分组（按 [CapabilityKind]）。 */
@Immutable
data class CapabilityGroup(
    val kind: CapabilityKind,
    val modules: List<CapabilityModule>,
)

/** 模块清单的状态。 */
sealed interface CapabilitiesState {

    /** 首读在飞。 */
    data object Loading : CapabilitiesState

    /** 读到了（可能一个模块都没有，那种情况是 [Empty]）。 */
    data class Loaded(val modules: List<CapabilityModule>) : CapabilitiesState

    /** 读到了，core 明确报告没有模块。 */
    data object Empty : CapabilitiesState

    /**
     * 读失败。
     *
     * @param retryable `false` 的两种含义都在文案里分开：方法不存在（core 太老）与
     *   一般不可重试失败 —— 见 [unsupported]。
     * @param unsupported core 没有模块清单方法（`-32601` 一类）。重试永远不会变好。
     */
    data class Failed(
        val message: String,
        val retryable: Boolean,
        val unsupported: Boolean = false,
    ) : CapabilitiesState
}

/**
 * 平铺清单 → 分组。纯函数（可单测）。
 *
 * 规则：只输出**有模块**的组（空组不画一条空标题）；组顺序固定按 [CapabilityKind.entries]，
 * 所以刷新不会让分组跳来跳去。
 */
fun capabilityGroups(modules: List<CapabilityModule>): List<CapabilityGroup> =
    CapabilityKind.entries.mapNotNull { kind ->
        val inKind = modules.filter { it.kind == kind }
        if (inKind.isEmpty()) null else CapabilityGroup(kind = kind, modules = inKind)
    }

/** [FakeCapabilitiesSource] 停在哪个状态上。 */
enum class FakeCapabilitiesScenario {
    /** 正常夹具：4 种类型 / 7 个模块，含两个不可用。 */
    Fixtures,

    /** 读到了，但一个模块都没有。 */
    Empty,

    /** 读失败，可重试。 */
    FailedRetryable,

    /** core 没有 `ui/modules`（方法不存在，重试无意义）。 */
    Unsupported,
}

/**
 * 假数据源：让 [CapabilitiesPage] 能独立渲染。
 *
 * @param scenario 停在某个状态（展厅 / 截图用）。
 * @param loadDelayMs 首读延迟：`0` = 立即答完，`>0` = 能看见加载卡。
 */
class FakeCapabilitiesSource(
    private val scenario: FakeCapabilitiesScenario = FakeCapabilitiesScenario.Fixtures,
    private val loadDelayMs: Long = 0L,
) : CapabilitiesSource {

    private val _state = MutableStateFlow<CapabilitiesState>(CapabilitiesState.Loading)
    override val capabilities: StateFlow<CapabilitiesState> = _state.asStateFlow()
    override val isFake: Boolean = true

    override suspend fun refresh() {
        _state.value = CapabilitiesState.Loading
        if (loadDelayMs > 0) delay(loadDelayMs)
        _state.value = when (scenario) {
            FakeCapabilitiesScenario.Empty -> CapabilitiesState.Empty
            FakeCapabilitiesScenario.FailedRetryable -> CapabilitiesState.Failed(
                message = "TIMEOUT：core 在 10 秒内没有回包",
                retryable = true,
            )
            FakeCapabilitiesScenario.Unsupported -> CapabilitiesState.Failed(
                message = "NOT_FOUND：unknown method 'ui/modules'",
                retryable = false,
                unsupported = true,
            )
            FakeCapabilitiesScenario.Fixtures -> CapabilitiesState.Loaded(fixtureModules())
        }
    }
}

/** 夹具：7 个模块，覆盖四种类型、可用 / 不可用、有页面 / 无页面、有权限 / 未报权限。 */
private fun fixtureModules(): List<CapabilityModule> = listOf(
    CapabilityModule(
        id = "tool.files",
        title = "文件工具",
        kind = CapabilityKind.Tool,
        version = "1.4.0",
        pageCount = 0,
        description = "读写工作区文件；写操作需要审批。",
        permissions = listOf("fs.read", "fs.write"),
    ),
    CapabilityModule(
        id = "tool.shell",
        title = "终端",
        kind = CapabilityKind.Tool,
        version = "1.2.1",
        pageCount = 1,
        description = "在受限 shell 里执行命令；超时与输出上限由 core 决定。",
        permissions = listOf("proc.spawn"),
    ),
    CapabilityModule(
        id = "tool.browser",
        title = "浏览器",
        kind = CapabilityKind.Tool,
        version = "0.9.0",
        available = false,
        unavailableReason = "未安装 Playwright 运行时",
        pageCount = 0,
        description = "驱动真实浏览器读页面。",
        permissions = listOf("net.outbound"),
    ),
    CapabilityModule(
        id = "model.default",
        title = "默认推理模型",
        kind = CapabilityKind.Model,
        version = "2026-11",
        pageCount = 0,
        description = "会话未单独指定模型时使用。",
    ),
    CapabilityModule(
        id = "model.vision",
        title = "视觉模型",
        kind = CapabilityKind.Model,
        version = "",
        pageCount = 0,
        description = "读图与截图理解；版本号由 provider 上报，本实例没有报。",
    ),
    CapabilityModule(
        id = "skill.pdf",
        title = "PDF 抽取",
        kind = CapabilityKind.Skill,
        version = "2.0.3",
        pageCount = 1,
        description = "从 PDF / 扫描件提取文本。",
        permissions = listOf("fs.read"),
    ),
    CapabilityModule(
        id = "mcp.notes",
        title = "笔记服务（MCP）",
        kind = CapabilityKind.Integration,
        version = "1.0.0",
        available = false,
        unavailableReason = "服务端握手失败（连接被拒）",
        pageCount = 2,
        description = "把本地笔记库作为工具暴露给会话。",
        permissions = listOf("net.local", "fs.read"),
    ),
)
