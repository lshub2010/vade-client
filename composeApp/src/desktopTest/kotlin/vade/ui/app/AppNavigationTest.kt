package vade.ui.app

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `AppNavState.selectTab` 的三种「重复点当前 tab」语义，以及返回 / 面板动作。
 *
 * 三种语义不是风格差异，是布局事实：双栏里列表就在旁边（不该关掉正在读的会话）、
 * 手机是抽屉（退回列表要保留选中）、侧栏单栏没有抽屉（只能清选中回列表根）。
 * 另外钉住「换 tab」与 `back()` —— 它们都会关详情，但选中的去留不同。
 */
class AppNavigationTest {

    private val compact = shellLayoutFor(599.dp)   // 底部栏
    private val railSingle = shellLayoutFor(600.dp) // 侧栏单栏
    private val railTwoPane = shellLayoutFor(840.dp) // 双栏
    private val large = shellLayoutFor(1200.dp)      // 双栏 + 右面板

    private fun navWithDetail(): AppNavState = AppNavState().apply { openDetail("s-1") }

    // --- 重复点当前 tab ---------------------------------------------------------

    @Test
    fun retappingInTwoPaneIsANoOp() {
        val nav = navWithDetail()
        nav.selectTab(0, railTwoPane)
        assertTrue(nav.detailOpen, "双栏重按 tab 不许关掉正在读的详情")
        assertEquals("s-1", nav.selectedItemId)
    }

    @Test
    fun retappingOnAPhoneReturnsToTheListButKeepsTheSelection() {
        val nav = navWithDetail()
        nav.selectTab(0, compact)
        assertFalse(nav.detailOpen, "手机抽屉：退回列表")
        assertEquals("s-1", nav.selectedItemId, "抽屉模型保留选中，点回去能恢复")
    }

    @Test
    fun retappingInASinglePaneRailClearsTheSelection() {
        val nav = navWithDetail()
        nav.selectTab(0, railSingle)
        assertFalse(nav.detailOpen)
        assertNull(nav.selectedItemId, "没有抽屉：清选中回列表根")
    }

    // --- 换 tab -----------------------------------------------------------------

    @Test
    fun switchingTabsClosesTheDetailButKeepsTheSelectedItem() {
        val nav = navWithDetail()
        nav.selectTab(1, railTwoPane)
        assertEquals(1, nav.selectedTab)
        assertFalse(nav.detailOpen, "切 tab 就是离开这一页")
        assertEquals("s-1", nav.selectedItemId, "回到会话 tab 时列表仍能标出它")
    }

    @Test
    fun tabIndexIsClampedToTheDeclaredFourTabs() {
        assertEquals(4, VadeAppTabs.size)
        val nav = AppNavState()
        nav.selectTab(99, railTwoPane)
        assertEquals(VadeAppTabs.lastIndex, nav.selectedTab)
        nav.selectTab(-5, railTwoPane)
        assertEquals(0, nav.selectedTab)

        assertEquals(VadeAppTabs.lastIndex, AppNavState(initialTab = 42).selectedTab)
        assertEquals(0, AppNavState(initialTab = -1).selectedTab)
    }

    @Test
    fun tabsKeepTheFrozenContractOrder() {
        assertEquals(
            listOf("sessions", "activity", "capabilities", "me"),
            VadeAppTabs.map { it.id },
            "FR-8.77：四个一级目的地，顺序是契约的一部分",
        )
    }

    // --- 返回 / 面板 -------------------------------------------------------------

    @Test
    fun backReleasesDetailAccordingToNavShape() {
        val phone = navWithDetail().apply { back(compact) }
        assertFalse(phone.detailOpen)
        assertEquals("s-1", phone.selectedItemId)

        val rail = navWithDetail().apply { back(railSingle) }
        assertFalse(rail.detailOpen)
        assertNull(rail.selectedItemId)
    }

    @Test
    fun backWithNoDetailIsANoOp() {
        val nav = AppNavState()
        nav.back(compact)
        assertFalse(nav.detailOpen)
        assertNull(nav.selectedItemId)
    }

    @Test
    fun panelStartsClosedUnlessAskedOpen() {
        assertFalse(AppNavState().rightPanelOpen)
        assertTrue(AppNavState(panelOpen = true).rightPanelOpen)
    }

    @Test
    fun panelTogglesAndCloses() {
        val nav = AppNavState()
        nav.togglePanel()
        assertTrue(nav.rightPanelOpen)
        nav.togglePanel()
        assertFalse(nav.rightPanelOpen)

        nav.togglePanel()
        nav.closePanel()
        assertFalse(nav.rightPanelOpen)
    }

    @Test
    fun closeDetailAndClearSelectionDifferOnlyInTheSelection() {
        val closed = navWithDetail().apply { closeDetail() }
        assertFalse(closed.detailOpen)
        assertEquals("s-1", closed.selectedItemId)

        val cleared = navWithDetail().apply { clearSelection() }
        assertFalse(cleared.detailOpen)
        assertNull(cleared.selectedItemId)
    }

    @Test
    fun openDetailWithoutIdKeepsThePreviousSelection() {
        val nav = AppNavState().apply { openDetail("s-9") }
        nav.closeDetail()
        nav.openDetail()
        assertTrue(nav.detailOpen)
        assertEquals("s-9", nav.selectedItemId)
    }

    @Test
    fun largeTierIsStillTwoPaneForRetapSemantics() {
        val nav = navWithDetail()
        nav.selectTab(0, large)
        assertTrue(nav.detailOpen, "≥1200dp 也是双栏，重复点 tab 一律 no-op")
    }

    @Test fun activitySessionBackReturnsOnlyToItsOriginalView() {
        for (layout in listOf(compact, railSingle, railTwoPane, large)) {
            val nav = AppNavState(initialTab = 1)
            nav.openActivitySession("child")
            assertEquals(0, nav.selectedTab)
            assertEquals("child", nav.selectedItemId)
            assertTrue(nav.detailOpen)
            nav.back(layout)
            assertFalse(nav.detailOpen)
            assertEquals(1, nav.selectedTab)
            nav.openActivitySession("parent")
            nav.openSession("search-result")
            nav.back(layout)
            assertEquals(0, nav.selectedTab)
        }
    }

    @Test fun oneBackFromAChildRestoresTheParentAndItsReadingOffset() {
        for (layout in listOf(compact, railSingle, railTwoPane, large)) {
            val nav = AppNavState(initialTab = 1)
            nav.openActivitySession("parent")
            assertFalse(nav.openRunChild("different", "child", 200))
            assertFalse(nav.openRunChild("parent", "parent", 200))
            assertTrue(nav.openRunChild("parent", "child", 200))
            assertEquals("child", nav.selectedItemId)
            assertNull(nav.returning)
            nav.back(layout)
            assertEquals("parent", nav.selectedItemId)
            assertTrue(nav.detailOpen)
            val anchor = checkNotNull(nav.returning)
            assertEquals(200, anchor.topPx)
            nav.consumed(anchor)
            assertNull(nav.returning)
            nav.back(layout)
            assertEquals(1, nav.selectedTab)
            assertFalse(nav.detailOpen)

            nav.openSession("parent")
            assertTrue(nav.openRunChild("parent", "child", null))
            nav.openSession("different")
            nav.back(layout)
            assertFalse(nav.detailOpen)
            assertNull(nav.returning)
        }
    }

    @Test fun readersNearTheEndStayAtTheEndOtherwiseUseTheReverseScrollOffset() {
        assertEquals(225, vade.ui.chat.runReadingTop(700, 475, 36))
        assertNull(vade.ui.chat.runReadingTop(700, 35, 36))
        assertNull(vade.ui.chat.runReadingTop(Int.MAX_VALUE, 475, 36))
        assertNull(vade.ui.chat.runReadingTop(700, 750, 36))
    }
}
