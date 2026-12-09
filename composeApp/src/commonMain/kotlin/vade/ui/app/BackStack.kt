package vade.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 应用外壳的返回栈 —— 行为口径照旧实现（`shell/BackDispatch.kt`），但结构更简单：
 *
 * 三级优先级，逐级交还：
 *  1. **层先关**：抽屉 / 对话框 / 右面板，以及任何「盖在页面上的表面」；
 *  2. 层都关了才**退页面**（手机详情、模块子页…）；
 *  3. 页面栈也空了，[dispatch] 返回 `false` —— 调用方把行为交还系统（Android 允许退出 App）。
 *
 * 与旧实现的两点差别（都是本棒刻意收窄的）：
 *  - 层与页面分开两个栈，而不是一个混合栈 —— 视觉上「层压页面」是硬语义，
 *    分开之后「先层后页」是结构保证，不依赖每个调用点的组合顺序；
 *  - 页面只存「退一层做什么」，不存路由字符串：本棒没有真实路由，页面身份由
 *    `BackPage(enabled = …)` 的组合序决定，第 3/4 棒接真路由时再长出 key。
 *
 * 层的栈内顺序沿用旧规则：**最高优先级里最后压入的那层先处理**（topmost wins）。
 * 优先级只给「必须先于所有普通层被问到」的确认层用（比如 TLS 警告），普通层不要填。
 */
@Stable
class AppBackStack {

    /** 栈元素：回调 + 优先级。 */
    internal class Layer(val onBack: () -> Unit, val priority: Int)

    /** 页面元素：退一层做什么。 */
    internal class Page(val onBack: () -> Unit)

    private val layers = mutableStateListOf<Layer>()
    private val pages = mutableStateListOf<Page>()

    /** 当前接管返回的层数。 */
    val layerDepth: Int get() = layers.size

    /** 当前页面栈深度。 */
    val pageDepth: Int get() = pages.size

    /** 总深度（层 + 页面）。 */
    val depth: Int get() = layerDepth + pageDepth

    /** 是否有任何一级接管返回（真值直接驱动 [BackHandler] 的 `enabled`）。 */
    val isHandling: Boolean get() = depth > 0

    /** 入栈一层。由 [BackLayer] 在 enabled 时调用；返回句柄供出栈配对。 */
    internal fun pushLayer(priority: Int, onBack: () -> Unit): Layer =
        Layer(onBack, priority).also { layers.add(it) }

    /** 出栈一层（按句柄）。 */
    internal fun popLayer(layer: Layer) {
        layers.remove(layer)
    }

    /** 压一个页面。 */
    internal fun pushPage(onBack: () -> Unit): Page =
        Page(onBack).also { pages.add(it) }

    /** 弹一个页面（按句柄；已被 [dispatch] 弹出时是 no-op）。 */
    internal fun popPage(page: Page) {
        pages.remove(page)
    }

    /**
     * 派发一次返回。
     *
     * 顺序是硬约束：层 → 页面 → 交还系统。返回 `true` = 已消费；`false` = 这一层没有
     * 可退的东西，调用方必须把行为交还系统（Android 系统返回退出 App、Esc 不处理）。
     */
    fun dispatch(): Boolean {
        if (layers.isNotEmpty()) {
            var chosen = layers.first()
            for (index in 1 until layers.size) {
                val layer = layers[index]
                // `>=` 让同优先级的后压入者胜出（栈序 = 视觉层叠：后组成的在上面）。
                if (layer.priority >= chosen.priority) chosen = layer
            }
            chosen.onBack()
            return true
        }
        if (pages.isNotEmpty()) {
            // 先出栈再回调：回调里关状态会触发重组，composable 的 DisposableEffect 随后
            // 再 pop 一次也只是 no-op；反过来（先回调后出栈）会让同一页面在一帧内被退两次。
            val page = pages.removeAt(pages.lastIndex)
            page.onBack()
            return true
        }
        return false
    }

    companion object {
        /** 普通层：栈序 = 组合序。 */
        const val PriorityDefault = 0

        /** 必须压住整页的确认层（TLS 自签警告等）。 */
        const val PriorityAlert = 100
    }
}

/**
 * 返回栈的 CompositionLocal。组合根（`VadeApp`）provide 一次；孤立子树（组件预览、
 * 单独的组合测试）里 [BackLayer] / [BackPage] 退化为 no-op —— 行为仍可断言，但接不到
 * 系统返回。生产树必须由组合根 provide。
 */
val LocalAppBackStack = staticCompositionLocalOf<AppBackStack?> { null }

/**
 * 把一段组合注册成返回栈的一层。
 *
 * `enabled` 为真 → 入栈；为假或本组合离开 → 出栈。开关 N 次之后 [AppBackStack.depth]
 * 必须回到 0（层泄漏是这类栈最常见的腐化方式，所以用 DisposableEffect 配对而不是手动
 * 注册/反注册）。
 */
@Composable
fun BackLayer(
    enabled: Boolean,
    onBack: () -> Unit,
    priority: Int = AppBackStack.PriorityDefault,
    content: @Composable () -> Unit = {},
) {
    val stack = LocalAppBackStack.current
    val latestOnBack by rememberUpdatedState(onBack)
    val stableOnBack = remember { { latestOnBack() } }
    if (stack == null) {
        // 孤立子树（组件预览 / 单独测试）：没有栈可登记，内容照常组合。
        content()
        return
    }
    DisposableEffect(stack, enabled, priority) {
        val layer = if (enabled) stack.pushLayer(priority, stableOnBack) else null
        onDispose { layer?.let(stack::popLayer) }
    }
    content()
}

/**
 * 把一段组合注册成返回栈的**一个页面**（层都关完之后的第二级）。
 *
 * 只登记「退一层做什么」，页面身份 = 组合序：先组成的页面在下面，后组成的在上面。
 * 手机详情、侧栏详情、将来的模块子页都走这里；不要另起一套页面返回机制。
 */
@Composable
fun BackPage(enabled: Boolean, onBack: () -> Unit) {
    val stack = LocalAppBackStack.current ?: return
    val latestOnBack by rememberUpdatedState(onBack)
    val stableOnBack = remember { { latestOnBack() } }
    DisposableEffect(stack, enabled) {
        val page = if (enabled) stack.pushPage(stableOnBack) else null
        onDispose { page?.let(stack::popPage) }
    }
}

/**
 * 系统返回 → 返回栈的桥。组合根挂一次。
 *
 * 栈非空时拦截系统返回并把行为交给 [AppBackStack.dispatch]；栈空时不拦截，系统默认
 * （可退出 App）。Android 上是真的系统返回键 / 返回手势；Desktop / Wasm 的 [BackHandler]
 * actual 是空实现 —— 那一端由 `VadeApp` 根节点的 **Esc** 预览键处理，派发的是同一个
 * 返回栈（见 `VadeApp` 的 `onPreviewKeyEvent`）。所以三端只有**一个**返回栈、一份语义。
 */
@Composable
fun BackHost(stack: AppBackStack) {
    BackHandler(enabled = stack.isHandling) { stack.dispatch() }
}

/**
 * 系统返回挂点（expect）。
 *
 * `enabled = true` 时拦截系统返回并调 [onBack]；`false` 时绝不拦截（系统默认，允许退出）。
 *
 * 三端策略：
 *  - **Android**：actual = `androidx.activity.compose.BackHandler`，挂靠 `ComponentActivity`
 *    的 `OnBackPressedDispatcher`（本仓 `MainActivity` 已是 `ComponentActivity + setContent`，
 *    owner 就位，零新增依赖）；
 *  - **Desktop**：actual 为空（JVM 没有系统返回）；Esc 在 `VadeApp` 根节点上派发同一个栈；
 *  - **WasmJs**：actual 为空（浏览器没有系统返回键）；Esc 同上。浏览器「后退按钮」的镜像
 *    不属本棒：真实接线（第 3/4 棒接组合根时）沿用旧 `shell/BackDispatch.wasmJs.kt` 的
 *    `HistoryMirror` 即可，那套账目已在旧壳里验证过，不要在 `app/` 里再写第二套。
 */
@Composable
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)
