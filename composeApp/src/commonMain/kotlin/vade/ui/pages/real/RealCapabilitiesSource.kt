package vade.ui.pages.real

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import vade.ui.data.ModuleCatalog
import vade.ui.data.ModuleCatalogState
import vade.ui.data.ModuleLoadError
import vade.ui.data.VadeErrorCategory
import vade.ui.module.ModuleDeclaration
import vade.ui.pages.capabilities.CapabilitiesSource
import vade.ui.pages.capabilities.CapabilitiesState
import vade.ui.pages.capabilities.CapabilityKind
import vade.ui.pages.capabilities.CapabilityModule
import vade.ui.pages.sessions.sessionsFailureOf
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.isMethodMissing

/**
 * 真 [CapabilitiesSource]：把 `RealSessionSource` 的**模块清单通道**（`ui/modules` →
 * [ModuleCatalog]）投影成能力页已经在画的 [CapabilitiesState]。
 *
 * ## 为什么是「观察」而不是「每次 refresh 现拉」
 *
 * [ModuleCatalog] 的真相不在本类：清单与连接同生命周期（`connect()` 建、`disconnect()`
 * 释放），拉取、去抖、revision 比较、失效（`module.status`）都由 loader 自己管 —— 页面源若
 * 另存一份，就会出现「loader 说 A、页面说 B」的两份真相。所以本类只做两件事：
 *
 *  1. `refresh()` → 触发一次拉取（首次 `ensureLoaded()`，之后 `retry()`）；
 *  2. 用 `snapshotFlow { moduleCatalog?.state }` **订阅** loaders 的快照并把状态搬进
 *     [capabilities]（`ModuleCatalogState` 是 snapshot state，不是 Flow —— 组合外读它不会
 *     收到通知，`snapshotFlow` 是唯一不依赖组合的正确订阅方式）。
 *
 * `snapshotFlow` 同时跟踪 `moduleCatalog`（外层 `mutableStateOf`）与 `state`（内层），
 * 所以「冷启动先组合、后连上」时 loader 一出现就会重新求值 —— 否则能力页会永远停在
 * Loading（那正是第 7 棒前 P1-1 那一类「真模式是假的」）。
 *
 * ## core 字段 → 状态字段
 *
 * | core（`ui/modules` → [ModuleDeclaration]） | 状态（[CapabilityModule]） | 说明 |
 * |---|---|---|
 * | `instance_id`（空则 `module_id`） | `id` | 一个模块可能有多个实例，instance 才是稳定标识 |
 * | `display_name` | `title` | core 的显示名，不改写 |
 * | —— | `kind` | 恒 [CapabilityKind.Integration]：清单里的模块是外部集成（MCP / 插件） |
 * | `version`（`string\|null`） | `version` | `null` → 空串（页面写「版本未报」，不编一个） |
 * | `online` | `available` | `false` → 附一句不可用原因 |
 * | `pages[]` | `pageCount` | 声明的页面数；`0` = 不出入口 |
 * | —— | `description` / `permissions` | 清单里没有这两个字段 → 恒空（不编说明、不编权限） |
 *
 * ## 失败态
 *
 * [ModuleCatalogState.Failed] 已经是分类好的结论（C-04 桶 + code + 原话），这里逐字搬进
 * [CapabilitiesState.Failed]：`unsupported = error.capabilityMissing`（core 没注册
 * `ui/modules`），`retryable` 只在「可重试 / 需要重连」两桶为 true。**不吞、不降级成空表**。
 */
class RealCapabilitiesSource internal constructor(
    private val link: RealCoreLink,
    scope: CoroutineScope,
) : CapabilitiesSource {

    private val _state = MutableStateFlow<CapabilitiesState>(CapabilitiesState.Loading)
    override val capabilities: StateFlow<CapabilitiesState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」提示。 */
    override val isFake: Boolean get() = false

    init {
        scope.launch {
            snapshotFlow { link.real.moduleCatalog?.state }.collect { catalogState ->
                // null = 还没连上（loader 未建）：保持现状（初始是 Loading），不谎报失败。
                if (catalogState != null) _state.value = catalogState.toCapabilitiesState()
            }
        }
    }

    override suspend fun refresh() {
        try {
            val catalog = link.real.moduleCatalog ?: run {
                // 连接建立后 loader 才会被建出来：先确保连接，再重新取一次。
                link.client()
                link.real.moduleCatalog
            } ?: throw VadeException(
                VadeErrorCodes.UNAVAILABLE,
                NO_CATALOG,
            )
            // 首次进入用幂等的 ensureLoaded（反复进出不重复发帧）；已经有结果时重读一次。
            if (catalog.state is ModuleCatalogState.Loading) catalog.ensureLoaded() else catalog.retry()
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            val failure = sessionsFailureOf(t)
            _state.value = CapabilitiesState.Failed(
                message = realFailureMessage(failure),
                retryable = failure.retryable,
                // 与 sessionsFailureOf 同一条判定（-32601 / NOT_FOUND + unknown method）。
                unsupported = (t as? VadeException)?.isMethodMissing() == true,
            )
        }
    }

    private companion object {
        const val NO_CATALOG: String =
            "模块清单通道没有建立：真源已连上，但 ui/modules 的 loader 还没就绪。请恢复连接后重试。"
    }
}

/** [ModuleCatalogState] → [CapabilitiesState]。纯函数（可单测，不碰组合）。 */
internal fun ModuleCatalogState.toCapabilitiesState(): CapabilitiesState = when (this) {
    is ModuleCatalogState.Loading -> CapabilitiesState.Loading
    is ModuleCatalogState.Failed -> capabilitiesFailureOf(error)
    is ModuleCatalogState.Ready ->
        if (declarations.isEmpty()) {
            // core 明说 0 个模块：空，不是失败，也不是没读到。
            CapabilitiesState.Empty
        } else {
            CapabilitiesState.Loaded(declarations.map(ModuleDeclaration::toCapabilityModule))
        }
}

/** 一次失败的清单拉取 → 页面失败态（分类、code、原话全部来自 loader，不重算）。 */
internal fun capabilitiesFailureOf(error: ModuleLoadError): CapabilitiesState.Failed =
    CapabilitiesState.Failed(
        message = error.label,
        retryable = error.category == VadeErrorCategory.Retryable ||
            error.category == VadeErrorCategory.NeedsReconnect,
        unsupported = error.capabilityMissing,
    )

/** 一条声明 → 一个能力项（映射表见 [RealCapabilitiesSource] 的类注释）。 */
internal fun ModuleDeclaration.toCapabilityModule(): CapabilityModule = CapabilityModule(
    id = instanceId.takeIf { it.isNotBlank() } ?: moduleId,
    title = moduleTitle,
    kind = CapabilityKind.Integration,
    version = moduleVersion.orEmpty(),
    available = online,
    unavailableReason = if (online) "" else OFFLINE_REASON,
    pageCount = pages.size,
    description = "",
    permissions = emptyList(),
)

/** `online = false` 的统一说法（core 只给布尔，原因它不说，我们也不编）。 */
internal const val OFFLINE_REASON: String = "core 报告该模块当前离线（online = false）"
