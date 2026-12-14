package vade.ui.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import vade.ui.pages.profile.PreferenceBackend

private class DockTestPrefs(initial: String? = null) : PreferenceBackend {
    private var value = initial
    var writes = 0
        private set

    override fun read(key: String): String? = value

    override fun write(key: String, value: String?) {
        writes++
        this.value = value
    }
}

class DesktopDockStateTest {
    @Test fun splitUsesMinimaToKeepChatWritable() {
        val sizes = fitDockWeights(listOf(20, 14, 69), listOf(15, 35, 15))
        assertEquals(103, sizes.sum())
        assertEquals(listOf(20, 35, 48), sizes)
        assertEquals(listOf(25, 48, 30), fitDockWeights(listOf(25, 48, 30), listOf(15, 35, 15)))
    }

    @Test fun terminalRecognizesRouterAndFixtureNamesWithoutMatchingUnrelatedTools() {
        listOf("shell_exec", "shell.which", "shell__shell_exec", "shell2__shell_which")
            .forEach { assertTrue(isDesktopShellTool(it), it) }
        listOf("basic__shell_exec", "shell__app", "shellb__shell_exec", "prefix_shell.exec")
            .forEach { assertFalse(isDesktopShellTool(it), it) }
    }

    @Test fun layoutRoundTripsIncludingPaneOrderAndSizes() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.reveal(DockPane.Skills)
        dock.move(DockPane.Skills, 0)
        dock.swap(DockPane.Sessions, DockPane.Tasks)
        dock.resizeColumns(0, 1, 6, persist = true)
        dock.resizeVertical(DockPane.Tasks, DockPane.Skills, -4, persist = true)
        assertEquals(dock.layout, DesktopDockState(prefs).layout)
        assertEquals(listOf(DockPane.Tasks, DockPane.Skills), dock.layout.columns[0])
        assertEquals(31, dock.layout.widths[0])
    }

    @Test fun staleAndCorruptLayoutsCannotDuplicateOrLoseEveryPane() {
        val partial = DockLayoutCodec.decode("Sessions,Sessions,Removed/Chat/Chat|2,41,90|Sessions:-10")
        assertEquals(listOf(DockPane.Sessions, DockPane.Chat), partial.visible)
        assertEquals(14, partial.widths.first())
        assertEquals(15, partial.heights[DockPane.Sessions])
        assertEquals(DockLayout.Default, DockLayoutCodec.decode("Old//|4,8,9|"))
        assertEquals(DockLayout.Default, DockLayoutCodec.decode(null))
    }

    @Test fun closingMaximizedPaneReturnsToRemainingLayoutAndLastPaneCannotClose() {
        val dock = DesktopDockState(DockTestPrefs())
        dock.preset(DockLayout.EmptyChat)
        dock.close(DockPane.Chat)
        assertEquals(listOf(DockPane.Chat), dock.layout.visible)
        dock.reveal(DockPane.Terminal)
        dock.maximize(DockPane.Terminal)
        assertEquals(DockPane.Terminal, dock.maximized)
        dock.close(DockPane.Terminal)
        assertEquals(null, dock.maximized)
        assertEquals(DockPane.Chat, dock.selected)
    }

    @Test fun resizingPreservesTotalAndDoesNotWriteEveryDragTick() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        val total = dock.layout.widths.sum()
        dock.resizeColumns(0, 1, 10_000, persist = false)
        dock.resizeVertical(DockPane.Tasks, DockPane.Artifacts, -10_000, persist = false)
        assertEquals(total, dock.layout.widths.sum())
        assertEquals(14, dock.layout.widths[1])
        assertEquals(15, dock.layout.heights[DockPane.Tasks])
        assertEquals(0, prefs.writes)
        dock.persist()
        assertEquals(1, prefs.writes)
    }

    @Test fun keyboardMoveKeepsOneCopyAndRejectsInvalidMoves() {
        val dock = DesktopDockState(DockTestPrefs())
        assertFalse(dock.shift(DockPane.Tasks, -1))
        assertTrue(dock.shift(DockPane.Tasks, 1))
        assertEquals(listOf(DockPane.Artifacts, DockPane.Tasks), dock.layout.columns.last())
        dock.move(DockPane.Tasks, -1)
        assertEquals(1, dock.layout.visible.count { it == DockPane.Tasks })
    }
}
