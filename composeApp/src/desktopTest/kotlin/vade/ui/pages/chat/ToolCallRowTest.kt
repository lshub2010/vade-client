package vade.ui.pages.chat

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import vade.ui.chat.ChatPreset
import vade.ui.chat.ChatState
import vade.ui.chat.DraftStore
import vade.ui.chat.ToolCall
import vade.ui.chat.ToolResult
import vade.ui.chat.ToolRunState
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.theme.VadeTheme

@OptIn(ExperimentalTestApi::class)
class ToolCallRowTest {
    @Test fun reducedMotionStopsAnInFlightChevronAndDoesNotReplayIt() = runComposeUiTest {
        val expanded = mutableStateOf(false)
        val reduced = mutableStateOf(false)
        lateinit var angle: State<Float>
        setContent {
            val current = rememberExpansionAngle(expanded.value, VadeMotion.StandardMs, "test", reduced.value)
            SideEffect { angle = current }
        }
        mainClock.autoAdvance = false
        runOnIdle {
            assertEquals(0f, angle.value)
            expanded.value = true
        }
        mainClock.advanceTimeBy(64)
        runOnIdle {
            assertTrue(angle.value > 0f && angle.value < 180f, "normal motion must interpolate")
            reduced.value = true
        }
        mainClock.advanceTimeByFrame()
        runOnIdle {
            assertEquals(180f, angle.value)
            expanded.value = false
        }
        mainClock.advanceTimeByFrame()
        runOnIdle {
            assertEquals(0f, angle.value)
            reduced.value = false
        }
        mainClock.advanceTimeByFrame()
        runOnIdle {
            assertEquals(0f, angle.value)
            expanded.value = true
        }
        mainClock.advanceTimeBy(64)
        runOnIdle { assertTrue(angle.value > 0f && angle.value < 180f) }
        mainClock.advanceTimeBy(VadeMotion.StandardMs.toLong())
        runOnIdle { assertEquals(180f, angle.value) }
    }

    @Test fun failureOpensOnceAndCanBeCollapsedButApprovalCannot() = runComposeUiTest {
        val state = ChatState("row", preset = ChatPreset.Composer, drafts = DraftStore())
        val running = ToolCall("a", "t", "echo", state = ToolRunState.Running)
        val call = mutableStateOf(running)
        setContent { VadeTheme(darkTheme = false) { ToolCallRow(state, call.value) } }
        onNodeWithContentDescription("展开工具卡").assertExists()

        val failure = running.copy(state = ToolRunState.Failed, result = ToolResult(false, "timeout"))
        runOnIdle { call.value = failure }
        onNodeWithText("timeout").assertExists()
        onNodeWithContentDescription("收起工具卡").performClick()
        onNodeWithText("timeout").assertDoesNotExist()
        runOnIdle { call.value = failure.copy(result = ToolResult(false, "details")) }
        onNodeWithText("details").assertDoesNotExist()
        onNodeWithContentDescription("展开工具卡").performClick()
        onNodeWithText("details").assertExists()

        runOnIdle {
            call.value = running.copy(id = "b", state = ToolRunState.PendingApproval, risk = "high", argsPreview = "pending")
        }
        onNodeWithText("pending").assertExists()
        onNodeWithContentDescription("收起工具卡").assertDoesNotExist()
        onNodeWithContentDescription("展开工具卡").assertDoesNotExist()
    }
}
