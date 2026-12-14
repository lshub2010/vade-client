package vade.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.theme.VadeTheme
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
                Box(Modifier.requiredSize(1008.dp, 585.dp)) {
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
}
