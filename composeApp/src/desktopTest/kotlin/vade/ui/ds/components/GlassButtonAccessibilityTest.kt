package vade.ui.ds.components

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.theme.VadeTheme

@OptIn(ExperimentalTestApi::class)
class GlassButtonAccessibilityTest {
    @Test
    fun namedActionExposesAButtonRoleAndKeepsItsEnabledState() = runComposeUiTest {
        var clickCount = 0
        setContent {
            VadeTheme {
                Column {
                    GlassButton(onClick = { clickCount++ }) { Text("使用设备密钥 · 支持附件上传") }
                    GlassButton(onClick = { error("Disabled action must not run") }, enabled = false) {
                        Text("配对并连接")
                    }
                }
            }
        }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val deviceKey = onNodeWithText("使用设备密钥 · 支持附件上传")
        deviceKey.assert(button).assertIsEnabled().performClick()
        runOnIdle { assertEquals(1, clickCount) }
        onNodeWithText("配对并连接").assert(button).assertIsNotEnabled()
    }
}
