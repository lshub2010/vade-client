package vade.android.shell

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.ui.app.shellLayoutFor

class ShellPolicyTest {
    @Test fun rightPaneIsAvailableOnlyFromTwelveHundredSafeDp() {
        assertEquals(false, shellLayoutFor(1199.dp).hasRightPanel)
        assertEquals(true, shellLayoutFor(1200.dp).hasRightPanel)
        assertEquals(true, shellLayoutFor(1200.dp).twoPane)
    }

    @Test fun compactKeepsChatAndRevealsListOnReselect() {
        assertEquals(ShellAction.OpenList, tabAction(0, 0, true, true, false, true))
    }

    @Test fun narrowRailReturnsToRootButWideKeepsSelection() {
        assertEquals(ShellAction.CloseDetail, tabAction(0, 0, true, true, false, false))
        assertEquals(ShellAction.KeepDetail, tabAction(0, 0, true, true, true, false))
    }

    @Test fun ordinaryTabsDoNotInheritSessionDrawerBehavior() {
        for (i in 1..3) {
            assertEquals(ShellAction.Select, tabAction(i, i, true, true, false, true))
            assertEquals(ShellAction.Select, tabAction(i, 0, true, true, false, true))
        }
        assertEquals(ShellAction.Select, tabAction(0, 0, true, false, false, true))
    }

    @Test fun tabCentresAndTheirRtlMirrorAgree() {
        for (i in 0..3) {
            val x = 40f + i * 80f
            assertEquals(i, nearestTab(tabPosition(x, 320f, 4f, false)))
            assertEquals(i, nearestTab(tabPosition(320f - x, 320f, 4f, true)))
        }
    }

    @Test fun overscrollCannotActivateANonexistentDestination() {
        val left = tabPosition(-1000f, 400f, 4f, false)
        val right = tabPosition(1400f, 400f, 4f, false)
        assertTrue(left in -.04f..0f)
        assertTrue(right in 3f..3.04f)
        assertEquals(0, nearestTab(left))
        assertEquals(3, nearestTab(right))
        assertEquals(0, nearestTab(tabPosition(10f, 0f, 0f, false)))
        assertEquals(0, nearestTab(Float.NaN))
    }

    @Test fun countersAreBoundedAndDoNotSuggestPhantomNotifications() {
        assertEquals(null, badgeText(-1))
        assertEquals(null, badgeText(0))
        assertEquals("1", badgeText(1))
        assertEquals("99", badgeText(99))
        assertEquals("99+", badgeText(Int.MAX_VALUE))
    }

    @Test fun narrowHeadersKeepATouchTargetForOverflow() {
        assertEquals(0, headerSlots(110f, 112f, 48f, 3))
        assertEquals(1, headerSlots(208f, 112f, 48f, 3))
        assertEquals(1, headerSlots(255f, 112f, 48f, 3))
        assertEquals(3, headerSlots(256f, 112f, 48f, 3))
        assertEquals(0, headerSlots(256f, 224f, 48f, 3)) // double font size
        assertEquals(0, headerSlots(256f, 112f, 48f, 0))
    }

    @Test fun drawerCanBeFlickedClosedOrReversedBeforeRelease() {
        assertTrue(dismissDrawer(.93f, 650f, 520f))
        assertTrue(!dismissDrawer(.4f, -530f, 520f))
        assertTrue(!dismissDrawer(.93f, 180f, 520f))
        assertTrue(dismissDrawer(.58f, 0f, 520f))
    }

    @Test fun screenReadersHearAnExactActionSpecificCount() {
        assertEquals(null, notificationLabel(1, 0))
        assertEquals(null, notificationLabel(2, -1))
        assertEquals("127 条活动通知", notificationLabel(1, 127))
        assertEquals("127 条技能提案待审核", notificationLabel(2, 127))
        assertEquals(null, notificationLabel(3, 127))
    }

    @Test fun lensStaysMonotoneAndSymmetricAtBothEdges() {
        for (width in listOf(224f, 320f, 396f, 440f)) {
            var previous = -1f
            for (x in -100..600) {
                val at = tabPosition(x.toFloat(), width, 4f, false)
                assertTrue(at >= previous)
                assertEquals(at, tabPosition(width - x, width, 4f, true), .00001f)
                previous = at
            }
        }
    }
}
