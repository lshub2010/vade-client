package vade.ui.app

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Vade 应用外壳的四档断点。
 *
 * 口径沿用 `shell/Breakpoints.kt`（FR-8.76 / 任务书 §2.1）——数字与旧实现逐项相同，
 * 只是换了包与类型名，不重新发明一套：
 *
 * | 宽度        | 导航             | 分栏                |
 * |-------------|------------------|---------------------|
 * | < 600 dp    | 底部栏，4 tab     | 单栏                |
 * | 600–839 dp  | 侧栏 80 dp        | 单栏（≥720 dp 双栏） |
 * | 840–1199 dp | 侧栏 72 dp + 列表 300 dp | 双栏         |
 * | ≥ 1200 dp   | 双栏             | 双栏 + 可折叠右面板  |
 *
 * `600–839` 的「单栏 / 双栏」不是含糊其辞：旧实现在 720 dp 处再切一刀
 * （`<720` = 侧栏只在单栏页之间切换，`≥720` = 列表常驻在详情左边），这一刀保留，
 * 因为列表与详情是否并排会改变「重复点当前 tab」的语义（见 `AppNavState.selectTab`）。
 *
 * 宽度是**容器宽度**（`BoxWithConstraints.maxWidth`），不是物理像素：桌面 1280 px 窗口
 * 在 1.0 密度下是 1280 dp，1.5 密度下约 853 dp。
 */
enum class ShellTier(val id: String, val label: String) {
    /** 手机竖屏：底部栏，单栏。 */
    Compact("compact", "小于 600dp · 底部栏 + 单栏"),

    /** 小平板 / 分屏：侧栏，单栏（≥720 dp 起双栏）。 */
    Medium("medium", "600 到 839dp · 侧栏 80dp · 单栏/双栏"),

    /** 平板横屏 / 小桌面：侧栏 + 列表 + 详情。 */
    Expanded("expanded", "840 到 1199dp · 侧栏 72dp + 列表 300dp"),

    /** 桌面：双栏 + 可折叠右面板。 */
    Large("large", "1200dp 起 · 双栏 + 右面板"),
}

/** 导航形态：底部栏 / 侧栏。 */
enum class NavMode {
    BottomBar,
    Rail,
}

/**
 * 一档断点解出来的外壳几何。纯数据，可传、可测、可缓存。
 *
 * 消费方式：
 *  - [AppShell] 只读 [nav] / [railWidth] / [hasRightPanel] / [panelWidth]（它负责壳与导航）；
 *  - 内容（`VadeApp` / 展厅）读 [twoPane] / [listWidth] 决定要不要自己切左右两栏
 *    ——[AppShell] 不会替调用方切分栏，这是「内容留白而非容器留白」的同一原则：
 *    壳只交出几何，布局的最后一公里由内容自己决定。
 */
@Immutable
data class ShellLayout(
    val tier: ShellTier,
    /** 导航形态。 */
    val nav: NavMode,
    /** 侧栏宽度；底部栏档为 0。 */
    val railWidth: Dp,
    /** 双栏时左侧列表宽度；单栏档为 0。 */
    val listWidth: Dp,
    /** 列表与详情是否并排。 */
    val twoPane: Boolean,
    /** 本档位是否提供右面板（只有 [ShellTier.Large] 为真）。 */
    val hasRightPanel: Boolean,
    /** 右面板展开宽度；无面板档位为 0。 */
    val panelWidth: Dp,
) {
    /** 是否渲染底部栏（即不渲染侧栏）。 */
    val showsBottomBar: Boolean get() = nav == NavMode.BottomBar

    /** 是否渲染侧栏。 */
    val showsRail: Boolean get() = nav == NavMode.Rail

    /** 一行给人看的形态摘要（展厅标题 / 诊断用）。 */
    val contentLabel: String
        get() = when {
            !twoPane && hasRightPanel -> "侧栏 ${railWidth.value.toInt()}dp · 单栏 + 右面板"
            twoPane && hasRightPanel -> "侧栏 ${railWidth.value.toInt()}dp · 双栏 + 右面板"
            twoPane -> "侧栏 ${railWidth.value.toInt()}dp · 列表 ${listWidth.value.toInt()}dp + 详情"
            showsBottomBar -> "底部栏 · 单栏"
            else -> "侧栏 ${railWidth.value.toInt()}dp · 单栏"
        }
}

/**
 * 把容器宽度映射成 [ShellLayout]。纯函数，不读 composition。
 *
 * 断点边界按「左闭右开」：`599.dp` 仍是 Compact，`600.dp` 进 Medium。
 */
fun shellLayoutFor(width: Dp): ShellLayout = when {
    width < 600.dp -> ShellLayout(
        tier = ShellTier.Compact,
        nav = NavMode.BottomBar,
        railWidth = 0.dp,
        listWidth = 0.dp,
        twoPane = false,
        hasRightPanel = false,
        panelWidth = 0.dp,
    )

    width < 720.dp -> ShellLayout(
        tier = ShellTier.Medium,
        nav = NavMode.Rail,
        railWidth = 80.dp,
        listWidth = 0.dp,
        twoPane = false,
        hasRightPanel = false,
        panelWidth = 0.dp,
    )

    width < 840.dp -> ShellLayout(
        tier = ShellTier.Medium,
        nav = NavMode.Rail,
        railWidth = 80.dp,
        listWidth = 280.dp,
        twoPane = true,
        hasRightPanel = false,
        panelWidth = 0.dp,
    )

    width < 1200.dp -> ShellLayout(
        tier = ShellTier.Expanded,
        nav = NavMode.Rail,
        railWidth = 72.dp,
        listWidth = 300.dp,
        twoPane = true,
        hasRightPanel = false,
        panelWidth = 0.dp,
    )

    else -> ShellLayout(
        tier = ShellTier.Large,
        nav = NavMode.Rail,
        railWidth = 72.dp,
        listWidth = 300.dp,
        twoPane = true,
        hasRightPanel = true,
        panelWidth = 320.dp,
    )
}

/**
 * `BoxWithConstraints` 的薄包装：量一次容器宽度，把 [ShellLayout] 交给内容。
 *
 * 调用方负责给一个有限尺寸的 [modifier]（通常是 `fillMaxSize()` / 定宽展厅格子），
 * 否则 `maxWidth` 是无穷大，断点会落到 [ShellTier.Large]。
 */
@Composable
fun ShellLayoutHost(
    modifier: Modifier = Modifier,
    content: @Composable (ShellLayout) -> Unit,
) {
    BoxWithConstraints(modifier) {
        content(shellLayoutFor(maxWidth))
    }
}
