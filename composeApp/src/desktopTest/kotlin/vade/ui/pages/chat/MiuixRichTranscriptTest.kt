package vade.ui.pages.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ContentPart
import vade.ui.ds.theme.VadeTheme

@OptIn(ExperimentalTestApi::class)
class MiuixRichTranscriptTest {
    @Test fun ownBubbleContainsCodeAndTwoTypesetEquationsWithoutAVisibleAuthorLabel() = runComposeUiTest {
        val text = "# Notes\n\nInline \\(x^2\\)\n\n$$\\frac{1}{\\sqrt{2}}$$\n\n```kotlin\nval n = 2\n```"
        setContent {
            VadeTheme(darkTheme = true) {
                WorkspaceDocuments {
                    Box(Modifier.requiredSize(370.dp, 450.dp)) {
                        MiuixTranscriptMessage(ChatMessage("test", ChatRole.User, listOf(ContentPart.Text(text))))
                    }
                }
            }
        }
        onNodeWithText("你").assertDoesNotExist()
        onNodeWithText("我").assertDoesNotExist()
        onNodeWithText("Notes", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("val n = 2", useUnmergedTree = true).assertIsDisplayed()
        // These semantics belong to the equation renderer's measured drawing canvas.
        // Showing literal TeX with the same accessible source text cannot pass.
        onNodeWithContentDescription("x squared", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("fraction: 1 over square root of 2", useUnmergedTree = true).assertIsDisplayed()
    }
}
