package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.*
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.theme.*
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.profile.*

@OptIn(ExperimentalTestApi::class)
class AppearanceUiTest {
    @Test fun narrowProfileChoicesDriveTheLiveShellWithoutRemountingItsContent() = runComposeUiTest {
        val prefs = AppearanceState(InMemoryPreferenceBackend())
        var mounts = 0
        var dark = false
        setContent {
            CompositionLocalProvider(
                LocalWorkspaceMode provides WorkspaceMode.Browser,
                LocalReduceTransparency provides true,
                LocalDensity provides Density(1f, 2f),
                LocalAppearance provides prefs,
            ) {
                VadeTheme {
                    Box(Modifier.requiredSize(375.dp, 540.dp)) {
                        AppShell(
                            layout = workspaceLayoutFor(375.dp).navigationFor(prefs.skin, prefs.bar),
                            selectedTab = 3, onSelectTab = {}, topBar = {},
                            content = { padding ->
                                DisposableEffect(Unit) {
                                    mounts++
                                    onDispose { }
                                }
                                val isDark = VadeDesign.isDark
                                SideEffect { dark = isDark }
                                ProfilePage(
                                    contentPadding = padding,
                                    themeMode = prefs.theme,
                                    onThemeModeChange = prefs::chooseTheme,
                                )
                            },
                        )
                    }
                }
            }
        }
        onNode(hasScrollToIndexAction()).performScrollToKey("appearance")
        fun choose(label: String) {
            onNodeWithText(label).performScrollTo().performClick()
            onNodeWithText(label).assertIsSelected()
        }
        for (skin in Skin.entries) {
            choose(skin.label)
            for (bar in NavigationStyle.entries) {
                choose(bar.label)
                runOnIdle {
                    assertEquals(skin, prefs.skin)
                    assertEquals(bar, prefs.bar)
                    assertEquals(1, mounts)
                }
                VadeAppTabs.forEach { onNodeWithText(it.title).assertIsDisplayed() }
            }
        }
        choose("暗色")
        runOnIdle { assertTrue(dark) }
        choose("亮色")
        runOnIdle { assertFalse(dark) }
        runOnIdle { assertEquals(1, mounts) }
    }

    @Test fun desktopNavigationOnlyRevealsPanesOnClickAndRetainsTheTools() = runComposeUiTest {
        val store = InMemoryPreferenceBackend()
        val prefs = AppearanceState(store)
        val dock = DesktopDockState(store)
        val before = dock.layout
        setContent {
            CompositionLocalProvider(
                LocalWorkspaceMode provides WorkspaceMode.Desktop,
                LocalAppearance provides prefs,
                LocalReduceTransparency provides true,
            ) {
                VadeTheme {
                    Box(Modifier.requiredSize(720.dp, 560.dp)) {
                        DesktopWorkbench(dock, "离线", false, false, {}, {}) { pane ->
                            Text("pane-" + pane.name)
                        }
                    }
                }
            }
        }
        for (skin in Skin.entries) for (bar in NavigationStyle.entries) {
            runOnIdle { prefs.chooseSkin(skin); prefs.chooseBar(bar) }
            onNodeWithText("pane-Chat").assertIsDisplayed()
            runOnIdle { assertEquals(before, dock.layout) }
        }
        VadeAppTabs.forEachIndexed { index, tab ->
            onNodeWithText(tab.title).performClick()
            onNodeWithText("pane-" + primaryPanes[index].name).assertIsDisplayed()
        }
        onNodeWithText("终端").performClick()
        onNodeWithText("pane-Terminal").assertIsDisplayed()
        onNodeWithText("我的").performClick()
        onNodeWithText("pane-Settings").assertIsDisplayed()
    }
}
