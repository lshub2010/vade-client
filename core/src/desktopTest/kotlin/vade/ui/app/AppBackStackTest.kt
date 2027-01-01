package vade.ui.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `AppBackStack.dispatch` 的三级优先级：层 → 页面 → 交还系统。
 *
 * 这是返回键/手势/Esc 共用的唯一状态机。「层和页面分开两个栈」是硬语义，不是实现细节：
 * 如果哪天有人把两层合并成一个混合栈，`layersBeatPages` 会立刻变红。
 */
class AppBackStackTest {

    @Test
    fun emptyStackHandsBackToTheSystem() {
        val stack = AppBackStack()
        assertFalse(stack.isHandling)
        assertEquals(0, stack.depth)
        assertFalse(stack.dispatch(), "栈空必须返回 false，调用方才能把返回交还系统")
    }

    @Test
    fun layersBeatPages() {
        val stack = AppBackStack()
        var pageBacks = 0
        var layerBacks = 0
        stack.pushPage { pageBacks += 1 }
        stack.pushLayer(AppBackStack.PriorityDefault) { layerBacks += 1 }

        assertTrue(stack.dispatch())
        assertEquals(0, pageBacks, "先关层，页面一步都不许退")
        assertEquals(1, layerBacks)
        assertEquals(1, stack.pageDepth)
        assertEquals(1, stack.layerDepth, "dispatch 只调回调，不替层出栈（层由 DisposableEffect 配对）")
    }

    @Test
    fun widePanelClosesBeforeAnInlineEditIsDiscarded() {
        val stack = AppBackStack()
        var editDraft = "unsaved edit"
        val panel = stack.pushLayer(AppBackStack.PriorityDefault) {}
        // Editing can start after the right panel is already visible.
        stack.pushPage { editDraft = "" }

        assertTrue(stack.dispatch())
        assertEquals("unsaved edit", editDraft)
        assertEquals(1, stack.pageDepth)
        // The panel leaves composition before the next Back event.
        stack.popLayer(panel)
        assertTrue(stack.dispatch())
        assertEquals("", editDraft)
        assertFalse(stack.isHandling)
    }

    @Test
    fun pagesAreLifo() {
        val stack = AppBackStack()
        val order = mutableListOf<String>()
        stack.pushPage { order += "first" }
        stack.pushPage { order += "second" }

        assertTrue(stack.dispatch())
        assertEquals(listOf("second"), order, "后压入的页面先退")
        assertEquals(1, stack.pageDepth, "被派发的页面必须已经出栈（回调里再 pop 一次是 no-op）")

        assertTrue(stack.dispatch())
        assertEquals(listOf("second", "first"), order)
        assertFalse(stack.dispatch(), "页面栈空了就交还系统")
    }

    @Test
    fun samePriorityTopmostLayerWins() {
        val stack = AppBackStack()
        val order = mutableListOf<String>()
        stack.pushLayer(AppBackStack.PriorityDefault) { order += "below" }
        stack.pushLayer(AppBackStack.PriorityDefault) { order += "above" }

        stack.dispatch()
        assertEquals(listOf("above"), order)
    }

    @Test
    fun alertLayerOutranksANormalLayerRegardlessOfStackOrder() {
        val stack = AppBackStack()
        val order = mutableListOf<String>()
        // 先压警告层，再压普通层：普通层在视觉上更晚出现，但警告必须仍然先被问到。
        stack.pushLayer(AppBackStack.PriorityAlert) { order += "alert" }
        stack.pushLayer(AppBackStack.PriorityDefault) { order += "normal" }

        stack.dispatch()
        assertEquals(listOf("alert"), order)
    }

    @Test
    fun poppingAHandleRemovesExactlyThatLayer() {
        val stack = AppBackStack()
        var backs = 0
        val layer = stack.pushLayer(AppBackStack.PriorityDefault) { backs += 1 }
        assertEquals(1, stack.layerDepth)

        stack.popLayer(layer)
        assertEquals(0, stack.layerDepth)
        assertFalse(stack.dispatch(), "层没了、页面也空 → 交还系统")
        assertEquals(0, backs)
    }

    @Test
    fun depthIsTheSumOfBothStacks() {
        val stack = AppBackStack()
        stack.pushLayer(AppBackStack.PriorityDefault) {}
        stack.pushLayer(AppBackStack.PriorityAlert) {}
        stack.pushPage {}
        stack.pushPage {}

        assertEquals(2, stack.layerDepth)
        assertEquals(2, stack.pageDepth)
        assertEquals(4, stack.depth)
        assertTrue(stack.isHandling)
    }

    @Test
    fun dispatchConsumesExactlyOneStepPerCall() {
        val stack = AppBackStack()
        var layerBacks = 0
        var pageBacks = 0
        stack.pushLayer(AppBackStack.PriorityDefault) { layerBacks += 1 }
        stack.pushPage { pageBacks += 1 }

        // 回调不自己出栈（真实调用方由组合的 DisposableEffect 配对），这里手动收尾，
        // 模拟两帧之间用户又按了一次返回。
        assertEquals(true, stack.dispatch())
        assertEquals(1, layerBacks)
        assertEquals(0, pageBacks)
    }

    @Test
    fun clearingPagesLeavesLayersUntouched() {
        val stack = AppBackStack()
        stack.pushLayer(AppBackStack.PriorityDefault) {}
        val page = stack.pushPage {}
        stack.popPage(page)

        assertEquals(1, stack.layerDepth)
        assertEquals(0, stack.pageDepth)
        assertTrue(stack.dispatch(), "层还在就仍由层接管")
    }
}
