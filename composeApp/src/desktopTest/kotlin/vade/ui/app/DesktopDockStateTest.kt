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
    @Test fun passiveFocusKeepsSavedLayoutAndCannotInstallAHiddenPane() {
        val prefs = DockTestPrefs(DockLayoutCodec.encode(DockLayout.TaskFocus))
        val dock = DesktopDockState(prefs)
        val baseline = dock.layout
        assertFalse(dock.focusConfigured(DockPane.Context))
        assertEquals(DockPane.Chat, dock.selected)
        assertEquals(0, dock.focusRequest)
        assertTrue(dock.focusConfigured(DockPane.Tasks))
        assertEquals(DockPane.Tasks, dock.selected)
        assertEquals(1, dock.focusRequest)
        assertFalse(dock.focusConfigured(DockPane.Settings))
        assertEquals(baseline, dock.layout)
        assertEquals(baseline, DesktopDockState(prefs).layout)
        assertEquals(0, prefs.writes)
        dock.reveal(DockPane.Context)
        assertTrue(DockPane.Context in dock.layout.visible)
        assertEquals(1, prefs.writes) // manual reveal still saves newly opened panes
        assertTrue(dock.focusConfigured(DockPane.Context))
        assertEquals(1, prefs.writes)
    }

    @Test fun linkedSessionDoesNotScheduleAPersistentDockReveal() {
        val nav = AppNavState()
        nav.openLinkedSession("read")
        assertTrue(nav.linkedSession)
        assertEquals("read", nav.selectedItemId)
        nav.openSession("manual")
        assertFalse(nav.linkedSession)
        assertEquals("manual", nav.selectedItemId)
    }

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

    @Test fun collapsingSessionsDoesNotDestroyCustomSlotsOrPersistTheFold() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.move(DockPane.Sessions, 2)
        assertTrue(dock.shift(DockPane.Sessions, -1))
        val writes = prefs.writes
        dock.toggleList(columns = true)
        assertEquals(DockPane.Chat, dock.selected)
        assertFalse(DockPane.Sessions in dock.layout.visible)
        assertFalse(dock.focusConfigured(DockPane.Sessions))
        assertEquals(writes, prefs.writes)

        assertTrue(dock.shift(DockPane.Tasks, 1))
        dock.resizeColumns(1, 2, 5, persist = true)
        dock.close(DockPane.Artifacts)
        dock.reveal(DockPane.Memory)
        val saved = DesktopDockState(prefs).layout
        assertEquals(listOf(DockPane.Sessions, DockPane.Tasks, DockPane.Memory), saved.columns.last())
        assertEquals(listOf(25, 53, 25), saved.widths)
        assertFalse(DockPane.Sessions in dock.layout.visible)
        dock.toggleList(columns = true)
        assertEquals(saved, dock.layout)
        assertEquals(DockPane.Memory, dock.selected)
    }

    @Test fun compactAndMaximizedViewsReturnToTheOriginalPane() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.reveal(DockPane.Tasks)
        dock.toggleList(columns = false)
        assertEquals(DockPane.Sessions, dock.selected)
        dock.toggleList(columns = false)
        assertEquals(DockPane.Tasks, dock.selected)
        dock.maximize(DockPane.Artifacts)
        dock.toggleList(columns = true)
        assertEquals(DockPane.Sessions, dock.maximized)
        dock.toggleList(columns = true)
        assertEquals(DockPane.Artifacts, dock.maximized)
        assertEquals(0, prefs.writes)
    }

    @Test fun listFoldCanNeverEmptyTheWorkbenchAndPresetClearsIt() {
        val dock = DesktopDockState(DockTestPrefs())
        dock.toggleList(columns = true)
        dock.close(DockPane.Artifacts)
        dock.close(DockPane.Tasks)
        dock.close(DockPane.Chat)
        assertEquals(listOf(DockPane.Chat), dock.layout.visible)
        dock.reveal(DockPane.Sessions)
        dock.close(DockPane.Chat)
        dock.toggleList(columns = true)
        assertEquals(listOf(DockPane.Sessions), dock.layout.visible)
        dock.reveal(DockPane.Chat)
        dock.toggleList(columns = true)
        dock.preset(DockLayout.TaskFocus)
        assertEquals(DockLayout.TaskFocus, dock.layout)
    }

    @Test fun shortcutReversesWithoutEditingTheDefaultLayoutOrPersistingThePreview() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.reveal(DockPane.Tasks)
        dock.toggleContext(columns = true)
        assertEquals(DockPane.Context, dock.selected)
        assertEquals(listOf(DockPane.Tasks, DockPane.Artifacts, DockPane.Context), dock.layout.columns.last())
        assertEquals(0, prefs.writes)
        dock.resizeColumns(0, 1, 4, persist = true)
        assertEquals(listOf(29, 44, 30), DesktopDockState(prefs).layout.widths)
        assertFalse(DockPane.Context in DesktopDockState(prefs).layout.visible)
        dock.toggleContext(columns = true)
        assertEquals(DockPane.Tasks, dock.selected)
        assertEquals(DesktopDockState(prefs).layout, dock.layout)
        assertEquals(1, prefs.writes)
    }

    @Test fun foldingAnExplicitlyPositionedPanelPreservesOtherPanesAndSlot() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.toggleContext(columns = true)
        dock.move(DockPane.Context, 0)
        assertTrue(dock.shift(DockPane.Context, -1))
        dock.reveal(DockPane.Terminal)
        val configured = DesktopDockState(prefs).layout
        val writes = prefs.writes
        dock.toggleContext(columns = true)
        assertFalse(dock.focusConfigured(DockPane.Context))
        assertEquals(DockPane.Terminal, dock.selected)
        dock.toggleList(columns = true)
        assertFalse(DockPane.Sessions in dock.layout.visible)
        assertFalse(DockPane.Context in dock.layout.visible)
        dock.toggleContext(columns = true)
        assertEquals(listOf(DockPane.Context), dock.layout.columns.first())
        dock.toggleList(columns = true)
        assertEquals(configured, dock.layout)
        assertEquals(writes, prefs.writes)
    }

    @Test fun contextInCompactOrMaximizedModeReturnsToTheSamePane() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.reveal(DockPane.Artifacts)
        dock.toggleContext(columns = false)
        assertEquals(DockPane.Context, dock.selected)
        dock.toggleContext(columns = false)
        assertEquals(DockPane.Artifacts, dock.selected)
        dock.maximize(DockPane.Tasks)
        dock.toggleContext(columns = true)
        assertEquals(DockPane.Context, dock.maximized)
        dock.toggleContext(columns = true)
        assertEquals(DockPane.Tasks, dock.maximized)
        assertEquals(0, prefs.writes)
    }

    @Test fun contextShortcutCannotEmptyADockOrOverrideAPreset() {
        val prefs = DockTestPrefs()
        val dock = DesktopDockState(prefs)
        dock.preset(DockLayout.EmptyChat)
        dock.toggleContext(columns = true)
        dock.close(DockPane.Chat)
        dock.toggleContext(columns = true)
        assertEquals(listOf(DockPane.Context), dock.layout.visible)
        assertEquals(dock.layout, DesktopDockState(prefs).layout)
        dock.preset(DockLayout.TaskFocus)
        assertEquals(DockLayout.TaskFocus, dock.layout)
        dock.toggleContext(columns = true)
        dock.close(DockPane.Context)
        assertEquals(DockLayout.TaskFocus, DesktopDockState(prefs).layout)
    }
}
