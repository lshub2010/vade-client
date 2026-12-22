package vade.ui.app

import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.io.File
import kotlin.test.Test
import org.jetbrains.skia.Image
import vade.ui.ds.theme.AppearanceState
import vade.ui.pages.chat.WorkspaceDocuments
import vade.ui.pages.profile.VadeThemeMode

@OptIn(ExperimentalTestApi::class)
class MiuixWorkspaceDemoTest {
    @Test fun dashboardOpensSessionAlongsideInspector() = runDesktopComposeUiTest(1440, 960) {
        // The demo contains a live approval countdown. Drive a bounded number of frames.
        mainClock.autoAdvance = false
        setContent {
            val appearance = remember { MiuixAppearance(AppearanceState(SkinPreferenceBackend), VadeThemeMode.Dark) }
            WorkspaceHost(browser = false, miuixWorkspace = true, miuixAppearance = appearance) {
                ConnectionGate(demo = true) { sources ->
                    WorkspaceDocuments { VadeApp(realSources = sources) }
                }
            }
        }
        fun capture(name: String) {
            val dir = System.getenv("VADE_DEMO_SCREENSHOTS") ?: return
            val bitmap = onRoot().captureToImage().asSkiaBitmap()
            Image.makeFromBitmap(bitmap).use { image ->
                image.encodeToData()!!.use { data -> File(dir, "$name.png").writeBytes(data.bytes) }
            }
        }
        mainClock.advanceTimeBy(1100)
        onNodeWithText("工作区概览").assertIsDisplayed()
        onNodeWithText("常用操作").assertIsDisplayed()
        capture("desktopHome")
        onNodeWithText("把分页器换回游标").performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeBy(1500)
        onNodeWithTag("session-tools").assertIsDisplayed()
        onNodeWithText("会话附件").assertIsDisplayed()
        capture("desktopTalk")
        onNodeWithContentDescription("关闭会话工具").performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeBy(350)
        onNodeWithTag("session-tools").assertDoesNotExist()
    }
}
