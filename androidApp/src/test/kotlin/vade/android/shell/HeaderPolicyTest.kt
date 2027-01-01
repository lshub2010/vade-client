package vade.android.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.features.secondary.Destination
import vade.android.features.secondary.SecondaryRoutes

class HeaderPolicyTest {
    @Test fun rootTitlesRemainVisibleWithoutInventingABackTarget() {
        for ((tab, expected) in listOf(1 to "活动", 2 to "能力", 3 to "我的")) {
            val routes = SecondaryRoutes(tab)
            assertEquals(expected, routes.page.label)
            assertEquals(false, routes.canBack)
            assertEquals(null, routes.pop())
        }
    }

    @Test fun secondaryTitleAndBackUseExactlyTheScreenStack() {
        val routes = SecondaryRoutes(3)
        routes.visit(Destination.Settings)
        assertEquals("偏好设置", routes.page.label)
        assertTrue(routes.canBack)
        routes.visit(Destination.About)
        routes.visit(Destination.Settings)
        assertEquals(1, routes.depth)
        assertEquals(Destination.Settings, routes.pop())
        assertEquals(Destination.Profile, routes.page)
        assertEquals(false, routes.canBack)
    }

    @Test fun pendingItemsAreActionableOnAnyTabWithoutDecorativeActions() {
        val calls = mutableListOf<String>()
        fun reviews(approvals: Int, proposals: Int) = headerActions(
            onSearch = null, onNew = null, approvalCount = approvals, onApprovals = { calls.add("approval") },
            proposalCount = proposals, onProposals = { calls.add("proposal") }, onPanel = null, panelOpen = false,
        )
        assertTrue(reviews(0, 0).isEmpty())
        assertEquals(listOf("审核技能提案，3 条"), reviews(0, 3).map { it.label })
        assertEquals(listOf("查看待审批，2 条"), reviews(2, 0).map { it.label })
        val actions = reviews(2, 3)
        assertEquals(listOf(2, 3), actions.map { it.count })
        assertNotEquals(actions.first().icon, actions.last().icon)
        actions.forEach { it.invoke() }
        assertEquals(listOf("approval", "proposal"), calls)
    }

    @Test fun disabledReviewRoutesDoNotLeaveEmptyToolbarControls() {
        val actions = headerActions(null, null, 1, null, 1, null, null, panelOpen = false)
        assertTrue(actions.isEmpty())
    }

    @Test fun sessionCreationSearchAndTheTabletPanelSurviveOverflow() {
        val calls = mutableListOf<String>()
        val actions = headerActions(
            onSearch = { calls.add("search") }, onNew = { calls.add("create") },
            approvalCount = 0, onApprovals = null, proposalCount = 0, onProposals = null,
            onPanel = { calls.add("panel") }, panelOpen = true,
        )
        val slots = headerSlots(256f, 224f, 48f, actions.size)
        assertTrue(actions.first().primary)
        assertEquals(true, actions.last().selected)
        actions.drop(slots).forEach { it.invoke() }
        assertEquals(listOf("create", "search", "panel"), calls)
    }
}
