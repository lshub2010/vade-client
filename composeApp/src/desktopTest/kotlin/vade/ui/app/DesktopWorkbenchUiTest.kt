package vade.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.PreferenceBackend

class DesktopWorkbenchUiTest {
    @OptIn(ExperimentalTestApi::class)
    @Test fun narrowViewStillOpensAndClosesANormallyDockedPane() = runComposeUiTest {
        val prefs = object : PreferenceBackend {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String?) = Unit
        }
        val dock = DesktopDockState(prefs)
        setContent {
            VadeTheme(darkTheme = false) {
                Box(Modifier.requiredSize(540.dp, 510.dp)) {
                    DesktopWorkbench(dock, "本地测试", false, false, {}, {}) { pane ->
                        Text("view-${pane.name}")
                    }
                }
            }
        }
        onNodeWithText("view-Chat").assertIsDisplayed()
        onNodeWithText("终端").performClick()
        onNodeWithText("view-Terminal").assertIsDisplayed()
        runOnIdle { assertEquals(listOf(DockPane.Tasks, DockPane.Artifacts, DockPane.Terminal), dock.layout.columns.last()) }
        onNodeWithContentDescription("关闭 终端").performClick()
        runOnIdle { assertTrue(DockPane.Terminal !in dock.layout.visible) }
        onNodeWithText("view-Sessions").assertIsDisplayed()
        onNodeWithText("产物").performClick()
        onNodeWithText("view-Artifacts").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun draggingDividerChangesWidthAndPersistsIt() = runComposeUiTest {
        val written = mutableListOf<String>()
        val dock = DesktopDockState(object : PreferenceBackend {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String?) { if (value != null) written += value }
        })
        val initial = dock.layout.widths.first()
        setContent {
            VadeTheme(darkTheme = false) {
                Box(Modifier.requiredSize(960.dp, 640.dp)) {
                    DesktopWorkbench(dock, "本地测试", false, false, {}, {}) { pane ->
                        Text("view-${pane.name}")
                    }
                }
            }
        }
        onNodeWithContentDescription("调整第 1 和 2 栏的宽度").performTouchInput {
            down(center)
            moveBy(Offset(36f, 0f), delayMillis = 40)
            moveBy(Offset(36f, 0f), delayMillis = 40)
            up()
        }
        runOnIdle {
            assertTrue(dock.layout.widths.first() > initial)
            assertEquals(dock.layout, DockLayoutCodec.decode(written.last()))
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun shortOrNarrowWindowOnlyShowsTheSelectedPaneThenRestoresTheSplit() = runComposeUiTest {
        val dock = DesktopDockState(InMemoryPreferenceBackend())
        var size by mutableStateOf(960.dp to 640.dp)
        setContent {
            VadeTheme(darkTheme = false) {
                Box(Modifier.requiredSize(size.first, size.second)) {
                    DesktopWorkbench(dock, "离线", false, false, {}, {}) { pane ->
                        Text("view-${pane.name}")
                    }
                }
            }
        }
        onNodeWithText("view-Sessions").assertIsDisplayed()
        onNodeWithText("view-Chat").assertIsDisplayed()
        onNodeWithText("view-Artifacts").assertIsDisplayed()
        for (small in listOf(959.dp to 640.dp, 1008.dp to 585.dp, 800.dp to 600.dp)) {
            runOnIdle { size = small }
            onNodeWithText("view-Chat").assertIsDisplayed()
            onNodeWithText("view-Sessions").assertDoesNotExist()
        }
        runOnIdle { size = 960.dp to 640.dp }
        onNodeWithText("view-Sessions").assertIsDisplayed()
        runOnIdle { assertEquals(DockLayout.Default, dock.layout) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun compactCommandsSurviveLargeTextAndTheProposalBadge() = runComposeUiTest {
        val dock = DesktopDockState(InMemoryPreferenceBackend())
        var searches = 0
        var creations = 0
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                VadeTheme(darkTheme = false) {
                    Box(Modifier.requiredSize(320.dp, 440.dp)) {
                        DesktopWorkbench(dock, "本地测试", false, true, { creations++ }, { searches++ },
                            tools = { Spacer(Modifier.width(72.dp)) }) { pane -> Text("view-${pane.name}") }
                    }
                }
            }
        }
        onNodeWithContentDescription("搜索").assertIsDisplayed().performClick()
        onNodeWithContentDescription("新建").assertIsDisplayed().performClick()
        onNodeWithContentDescription("布局").assertIsDisplayed().performClick()
        onNodeWithText("仅对话").assertIsDisplayed().performClick()
        onNodeWithText("view-Chat").assertIsDisplayed()
        runOnIdle {
            assertEquals(1, searches)
            assertEquals(1, creations)
            assertEquals(DockLayout.EmptyChat, dock.layout)
        }
    }
}
