package vade.ui.app

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `shellLayoutFor` 的四档断点。
 *
 * 这些数字是外壳行为的根：导航形态、是否双栏、列表宽度、右面板全部从宽度推出来。
 * 它们「看起来显然」，但边界错 1dp 就会让 600dp 的平板掉回手机壳、让 1199dp 的窗口
 * 丢掉右面板 —— 所以每个交界点两侧都钉住，而不是只测几个中间值。
 */
class BreakpointsTest {

    @Test
    fun compactBelow600() {
        for (width in listOf(0, 320, 480, 599)) {
            val layout = shellLayoutFor(width.dp)
            assertEquals(ShellTier.Compact, layout.tier, "${width}dp 应是 Compact")
            assertEquals(NavMode.BottomBar, layout.nav)
            assertTrue(layout.showsBottomBar)
            assertFalse(layout.showsRail)
            assertEquals(0.dp, layout.railWidth)
            assertEquals(0.dp, layout.listWidth)
            assertFalse(layout.twoPane)
            assertFalse(layout.hasRightPanel)
            assertEquals(0.dp, layout.panelWidth)
        }
    }

    @Test
    fun mediumRailSinglePaneAt600Through719() {
        for (width in listOf(600, 640, 719)) {
            val layout = shellLayoutFor(width.dp)
            assertEquals(ShellTier.Medium, layout.tier, "${width}dp 应是 Medium")
            assertEquals(NavMode.Rail, layout.nav)
            assertTrue(layout.showsRail)
            assertFalse(layout.showsBottomBar)
            assertEquals(80.dp, layout.railWidth)
            assertEquals(0.dp, layout.listWidth)
            assertFalse(layout.twoPane, "${width}dp 还没到 720 的双栏线")
            assertFalse(layout.hasRightPanel)
        }
    }

    @Test
    fun mediumRailTurnsTwoPaneExactlyAt720() {
        for (width in listOf(720, 780, 839)) {
            val layout = shellLayoutFor(width.dp)
            assertEquals(ShellTier.Medium, layout.tier, "${width}dp 仍是 Medium")
            assertEquals(NavMode.Rail, layout.nav)
            assertEquals(80.dp, layout.railWidth)
            assertEquals(280.dp, layout.listWidth)
            assertTrue(layout.twoPane, "${width}dp 起列表常驻在详情左边")
            assertFalse(layout.hasRightPanel)
        }
    }

    @Test
    fun expandedFrom840Through1199() {
        for (width in listOf(840, 1024, 1199)) {
            val layout = shellLayoutFor(width.dp)
            assertEquals(ShellTier.Expanded, layout.tier, "${width}dp 应是 Expanded")
            assertEquals(NavMode.Rail, layout.nav)
            assertEquals(72.dp, layout.railWidth)
            assertEquals(300.dp, layout.listWidth)
            assertTrue(layout.twoPane)
            assertFalse(layout.hasRightPanel)
            assertEquals(0.dp, layout.panelWidth)
        }
    }

    @Test
    fun largeFrom1200WithRightPanel() {
        for (width in listOf(1200, 1280, 1920)) {
            val layout = shellLayoutFor(width.dp)
            assertEquals(ShellTier.Large, layout.tier, "${width}dp 应是 Large")
            assertEquals(NavMode.Rail, layout.nav)
            assertEquals(72.dp, layout.railWidth)
            assertEquals(300.dp, layout.listWidth)
            assertTrue(layout.twoPane)
            assertTrue(layout.hasRightPanel)
            assertEquals(320.dp, layout.panelWidth)
        }
    }

    @Test
    fun tierFlipsExactlyOnTheDocumentedNumbers() {
        fun tierAt(width: Int) = shellLayoutFor(width.dp).tier

        assertEquals(ShellTier.Compact, tierAt(599))
        assertEquals(ShellTier.Medium, tierAt(600))
        assertEquals(ShellTier.Medium, tierAt(839))
        assertEquals(ShellTier.Expanded, tierAt(840))
        assertEquals(ShellTier.Expanded, tierAt(1199))
        assertEquals(ShellTier.Large, tierAt(1200))
    }

    @Test
    fun contentLabelNamesTheActualShape() {
        assertEquals("底部栏 · 单栏", shellLayoutFor(599.dp).contentLabel)
        assertEquals("侧栏 80dp · 单栏", shellLayoutFor(600.dp).contentLabel)
        assertEquals("侧栏 80dp · 列表 280dp + 详情", shellLayoutFor(720.dp).contentLabel)
        assertEquals("侧栏 72dp · 列表 300dp + 详情", shellLayoutFor(840.dp).contentLabel)
        assertEquals("侧栏 72dp · 双栏 + 右面板", shellLayoutFor(1200.dp).contentLabel)
    }

    @Test
    fun everyTierHasItsOwnIdAndLabel() {
        assertEquals(
            listOf("compact", "medium", "expanded", "large"),
            ShellTier.entries.map { it.id },
        )
        assertEquals(
            ShellTier.entries.size,
            ShellTier.entries.map { it.label }.toSet().size,
            "四档文案不能重名，展厅标题与诊断都靠它区分",
        )
    }
}
