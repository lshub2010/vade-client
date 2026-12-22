package vade.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import vade.ui.ds.theme.VadeTheme

@OptIn(ExperimentalTestApi::class)
class MiuixCapsuleWorkspaceTest {
    @Composable
    private fun Fixture(width: Int, detail: Boolean, select: () -> Unit, back: () -> Unit) {
        VadeTheme(darkTheme = false) {
            Box(Modifier.requiredSize(width.dp, 480.dp)) {
                MiuixWorkspaceOverlayLayout(enabled = true, modifier = Modifier.fillMaxSize()) {
                    MiuixCapsuleWorkspace(
                        selectedTab = 0, detailOpen = detail, sessionTitle = "短标题", status = "演示工作区",
                        showWideRail = true, onToggleWideRail = null, onSelectTab = {}, onBack = back,
                        onNew = {}, onSearch = {}, onManage = null,
                        chooser = { Text("工作区") }, artifacts = { Text("产物") },
                        sessions = { after -> TextButton(text = "打开样例", onClick = { select(); after() }) },
                    ) { Text("正文示例") }
                }
            }
        }
    }

    @Test fun selectedDimIsVisibleAgainstBothStockPalettes() {
        val light = lightColorScheme()
        val dark = darkColorScheme()
        assertEquals(light.surface to light.onSurface, miuixSessionCapsuleColors(light))
        assertEquals(dark.surfaceContainerHighest to dark.onSurfaceContainerHighest, miuixSessionCapsuleColors(dark))
        for (palette in listOf(light, dark)) {
            val (idle, _) = miuixSessionCapsuleColors(palette)
            val selected = palette.windowDimming.copy(alpha = .09f).compositeOver(idle)
            assertTrue(selected.luminance() < idle.luminance(), "Selection should darken the neutral capsule")
        }
    }

    @Test fun wideHeaderBelongsToPageAndCapsulesAreSpacedWithFillTail() = runComposeUiTest {
        setContent { Fixture(800, true, {}, {}) }
        val rail = onNodeWithTag("miuix-rail").fetchSemanticsNode().boundsInRoot
        val header = onNodeWithTag("miuix-page-header").fetchSemanticsNode().boundsInRoot
        val first = onNodeWithTag("miuix-destinations").fetchSemanticsNode().boundsInRoot
        val utility = onNodeWithTag("miuix-workspace-tools").fetchSemanticsNode().boundsInRoot
        val second = onNodeWithTag("miuix-status").fetchSemanticsNode().boundsInRoot
        val last = onNodeWithTag("miuix-session-capsule").fetchSemanticsNode().boundsInRoot
        val tools = onNodeWithTag("miuix-rail-tools").fetchSemanticsNode().boundsInRoot
        assertTrue(header.left >= rail.right - 1)
        assertTrue(first.bottom < utility.top && utility.bottom < second.top && second.bottom < last.top)
        assertTrue(last.height > second.height && last.bottom > rail.bottom - rail.height / 20)
        assertTrue(tools.center.x > last.center.x && tools.center.y > last.center.y)
        onNodeWithContentDescription("快捷键").performClick()
        onNodeWithText("键盘快捷键").assertIsDisplayed()
        onNodeWithText("关闭").performClick()
    }

    @Test fun compactSelectionSwapsEntireRailForSinglePageAndBackRestoresIt() = runComposeUiTest {
        val current = mutableStateOf(false)
        setContent { Fixture(390, current.value, { current.value = true }, { current.value = false }) }
        onNodeWithText("打开样例").performClick()
        onNodeWithTag("miuix-rail").assertDoesNotExist()
        onNodeWithText("短标题").assertIsDisplayed()
        onNodeWithContentDescription("返回").performClick()
        onNodeWithTag("miuix-page-header").assertDoesNotExist()
        onNodeWithText("打开样例").assertIsDisplayed()
    }

    @Test fun toolPaneAdaptsAndCloseRestoresTheConversation() = runComposeUiTest {
        val width = mutableStateOf(940)
        val tool = mutableStateOf<ChatTool?>(ChatTool.Overview)
        setContent {
            VadeTheme(darkTheme = false) {
                Box(Modifier.requiredSize(width.value.dp, 480.dp)) {
                    MiuixChatDesk(tool.value, { tool.value = it }, null, PanelWidth.Normal,
                        context = { Text("会话上下文") }) { Text("对话内容") }
                }
            }
        }
        onNodeWithText("对话内容").assertExists()
        onNodeWithText("会话上下文").assertExists()
        runOnIdle { width.value = 390 }
        onNodeWithText("对话内容").assertDoesNotExist()
        onNodeWithText("会话上下文").assertIsDisplayed()
        onNodeWithContentDescription("关闭会话工具").performClick()
        onNodeWithTag("session-tools").assertDoesNotExist()
        onNodeWithText("对话内容").assertIsDisplayed()
    }
}
