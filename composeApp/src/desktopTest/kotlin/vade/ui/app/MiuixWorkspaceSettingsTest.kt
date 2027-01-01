package vade.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import vade.ui.buildconfig.VadeBuildConfig
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.PagePrimaryButton
import vade.ui.pages.PageTextButton
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.MiuixWorkspaceSettings
import vade.ui.pages.profile.VadeThemeMode

@OptIn(ExperimentalTestApi::class)
class MiuixWorkspaceSettingsTest {
    @Test fun workspaceActionsShareHeightAndWrapWithTheSameGap() = runComposeUiTest {
        setContent {
            VadeTheme {
                CompositionLocalProvider(LocalMiuixWorkspace provides true) {
                    Box(Modifier.requiredSize(172.dp, 112.dp)) {
                        WorkspaceActions {
                            PageTextButton("取消", {})
                            PagePrimaryButton("确认", {})
                            PageTextButton("刷新", {}, enabled = false)
                        }
                    }
                }
            }
        }
        val cancel = onNodeWithText("取消").fetchSemanticsNode().boundsInRoot
        val confirm = onNodeWithText("确认").fetchSemanticsNode().boundsInRoot
        val refresh = onNodeWithText("刷新").fetchSemanticsNode().boundsInRoot
        assertEquals(cancel.top, confirm.top)
        assertEquals(cancel.bottom, confirm.bottom)
        assertEquals(cancel.height, refresh.height)
        assertEquals(cancel.left, refresh.left)
        assertTrue(confirm.left > cancel.right)
        assertEquals(confirm.left - cancel.right, refresh.top - cancel.bottom)
    }

    @Test fun narrowSettingsWriteOnlyExplicitAppearanceAndRevealBuildVersionOnDemand() = runComposeUiTest {
        val store = InMemoryPreferenceBackend()
        val appearance = AppearanceState(store)
        setContent {
            VadeTheme(darkTheme = appearance.theme == VadeThemeMode.Dark, appearance = appearance) {
                Box(Modifier.requiredSize(360.dp, 525.dp)) {
                    MiuixWorkspaceSettings(appearance.theme, appearance::chooseTheme, appearance.temporary)
                }
            }
        }
        onNodeWithText("跟随系统").assertIsSelected()
        onNodeWithText("版本 ${VadeBuildConfig.VERSION}").assertDoesNotExist()
        onNodeWithText("设置仅在本次生效，未能保存到本机。").assertDoesNotExist()
        onNodeWithText("绑定管理面").assertDoesNotExist()
        onNodeWithText("终端").assertDoesNotExist()
        runOnIdle { assertTrue(store.snapshot().isEmpty()) }

        onNodeWithText("暗色").performClick()
        onNodeWithText("暗色").assertIsSelected()
        runOnIdle { assertEquals(mapOf("vade.appearance.theme" to "dark"), store.snapshot()) }

        onNodeWithText("关于 Vade").performScrollTo().performClick()
        onNodeWithText("版本 ${VadeBuildConfig.VERSION}").performScrollTo().assertIsDisplayed()
        onNodeWithText("Apache-2.0").performScrollTo().assertIsDisplayed()
        onNodeWithText("收起关于 Vade").performScrollTo().performClick()
        onNodeWithText("Apache-2.0").assertDoesNotExist()

        onNodeWithText("亮色").performScrollTo().performClick()
        onNodeWithText("亮色").assertIsSelected()
        runOnIdle { assertEquals(VadeThemeMode.Light, AppearanceState(store).theme) }
    }
}
