package vade.ui.app

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import vade.ui.icon.VadeIcons

/**
 * 一个一级导航项。
 *
 * 图标是**矢量**（`vade.ui.icon.VadeIcons`），渲染只经 `VadeIcon` —— 本包不允许
 * 字符 / 汉字当图标（`IconGuardTest` 扫描整个 commonMain）。
 */
@Immutable
data class AppTab(
    val id: String,
    val title: String,
    val icon: ImageVector,
)

/**
 * 四个一级目的地。顺序是契约的一部分（FR-8.77）：会话 / 活动 / 能力 / 我的，
 * 第三个以后的入口都要先经过 RFC。第 2 棒的壳只有这四个 tab，没有设置页
 * （设置是「我的」的子页）。
 */
val VadeAppTabs: List<AppTab> = listOf(
    AppTab("sessions", "会话", VadeIcons.Chat),
    AppTab("activity", "活动", VadeIcons.Activity),
    AppTab("capabilities", "能力", VadeIcons.Grid),
    AppTab("me", "我的", VadeIcons.Person),
)

/**
 * 外壳的导航状态（本棒只有状态，不接真实数据）。
 *
 * 三个状态量彼此独立：
 *  - [selectedTab]：当前一级 tab；
 *  - [selectedItemId]：tab 内「被选中的条目」（第 2 棒只有会话有这个维度）。
 *    **它和 [detailOpen] 分开**是刻意的：手机抽屉模型里「退回列表」要保留选中，
 *    侧栏单栏里「退回列表根」要清掉选中，两者共用 [detailOpen] 会分不出区别；
 *  - [detailOpen]：详情是否在屏；
 *  - [rightPanelOpen]：右面板（只有 ≥1200 dp 才有意义）。
 *
 * 所有写入口都通过方法，不做公开可写字段：三端 + 测试只依赖这五个动作。
 */
@Stable
class AppNavState(
    initialTab: Int = 0,
    panelOpen: Boolean = false,
) {
    private var activityOrigin = false
    internal var linkedSession by mutableStateOf(false)
        private set

    /** A single run deep link, never a cross-session breadcrumb history. */
    internal class Parent(val id: String, val topPx: Int?, val fromActivity: Boolean)
    private var parent: Parent? = null
    internal var returning: Parent? by mutableStateOf(null)
        private set

    private fun forgetOrigin() {
        activityOrigin = false
        linkedSession = false
        parent = null
        returning = null
    }

    internal fun openRunChild(from: String, child: String, topPx: Int?): Boolean {
        if (from != selectedItemId || !detailOpen || child.isBlank() || from == child) return false
        val prior = Parent(from, topPx?.coerceAtLeast(0), activityOrigin)
        openSession(child)
        parent = prior
        return true
    }

    internal fun consumed(anchor: Parent) {
        if (returning === anchor) returning = null
    }

    /** 当前一级 tab（下标对应 [VadeAppTabs]）。 */
    var selectedTab: Int by mutableIntStateOf(initialTab.coerceIn(0, VadeAppTabs.lastIndex))
        private set

    /** tab 内当前选中的条目 id；`null` = 没有选中。 */
    var selectedItemId: String? by mutableStateOf(null)
        private set

    /** 详情是否在屏。 */
    var detailOpen: Boolean by mutableStateOf(false)
        private set

    /** 右面板是否展开。 */
    var rightPanelOpen: Boolean by mutableStateOf(panelOpen)
        private set

    /**
     * 点一级 tab。**重复点当前 tab 的三种语义**（任务书要求区分）：
     *
     * | 形态 | 行为 | 为什么 |
     * |------|------|--------|
     * | 双栏（[ShellLayout.twoPane]） | **no-op** | 列表就在详情左边，用户正在读的会话不该被关掉 |
     * | 手机（底部栏） | 详情态 → 退回列表，**保留选中** | 抽屉模型的「滑回列表」：选中还在，点回去能恢复 |
     * | 侧栏单栏 | 详情态 → 退回列表根，**清掉选中** | 没有抽屉，清选中回列表根是唯一合理的「退一层」 |
     *
     * 这是纯状态迁移：不改 [selectedItemId] 以外的任何东西，也没有副作用。
     *
     * `layout` 必须由调用方传**当前真实**的档位（`AppShell`/`VadeApp` 每帧算出来的那个），
     * 不许在状态里缓存一份旧断点——窗口跨档时缓存会悄悄用错语义。
     */
    fun selectTab(index: Int, layout: ShellLayout) {
        val target = index.coerceIn(0, VadeAppTabs.lastIndex)
        if (target != selectedTab || !layout.twoPane) forgetOrigin()
        if (target != selectedTab) {
            selectedTab = target
            // 换 tab = 离开这一页：详情关闭。选中 id 保留（回到会话 tab 时列表仍能标出它），
            // 但详情不自动弹回——切 tab 是用户明确要离开当前页。
            detailOpen = false
            return
        }
        when {
            // 双栏：no-op（列表在旁边，重复点 tab 不该清掉正在读的会话）。
            layout.twoPane -> Unit
            // 手机：滑回列表、保留选中。
            layout.nav == NavMode.BottomBar -> detailOpen = false
            // 侧栏单栏：清选中回列表根。
            else -> {
                detailOpen = false
                selectedItemId = null
            }
        }
    }

    /** A global search or creation command can originate on any top-level tab. */
    fun openSession(id: String) {
        selectedTab = 0
        openDetail(id)
    }

    /** A link may only focus a configured dock pane, even from the later focus effect. */
    internal fun openLinkedSession(id: String) {
        openSession(id)
        linkedSession = true
    }

    /** One back action returns to Activity, unless another destination was explicitly selected. */
    fun openActivitySession(id: String) {
        openSession(id)
        activityOrigin = true
    }

    /** 打开详情（沿用当前选中条目）。 */
    fun openDetail() {
        forgetOrigin()
        detailOpen = true
    }

    /** 打开某个条目的详情（同时记住选中）。 */
    fun openDetail(id: String) {
        forgetOrigin()
        selectedItemId = id
        detailOpen = true
    }

    /** 关闭详情、回到列表；手机抽屉语义下**保留选中**。 */
    fun closeDetail() {
        forgetOrigin()
        detailOpen = false
    }

    /** Never return from a child task to a transcript that has just been deleted. */
    internal fun forgetDeleted(id: String) {
        if (selectedItemId == id) clearSelection()
        if (parent?.id == id) parent = null
        if (returning?.id == id) returning = null
    }

    /** 清选中并关闭详情（侧栏 / 双栏的「退一层」）。 */
    fun clearSelection() {
        forgetOrigin()
        detailOpen = false
        selectedItemId = null
    }

    /**
     * 返回动作（顶栏返回键、系统返回、Esc 共用这一个入口）。
     *
     * 语义按导航形态分叉，和 [selectTab] 的「重复点」同源：
     *  - 底部栏（手机）：关闭详情、保留选中（抽屉模型）；
     *  - 侧栏 / 双栏：清选中回列表根；
     *  - 没开详情：什么都不做，返回栈随后把行为交还系统。
     */
    fun back(layout: ShellLayout) {
        if (!detailOpen) return
        parent?.let { origin ->
            openSession(origin.id)
            activityOrigin = origin.fromActivity
            returning = origin
            return
        }
        val toActivity = activityOrigin
        if (layout.nav == NavMode.BottomBar) closeDetail() else clearSelection()
        if (toActivity) selectedTab = 1
    }

    /** 开合右面板。 */
    fun togglePanel() {
        rightPanelOpen = !rightPanelOpen
    }

    /** 关闭右面板（返回栈 / 面板上的关闭按钮）。 */
    fun closePanel() {
        rightPanelOpen = false
    }
}
