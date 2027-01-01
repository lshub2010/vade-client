package vade.ui.pages.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.WorkspaceMode
import vade.ui.chat.ChatState
import vade.ui.chat.ChatViewport
import vade.ui.chat.ChatTranscriptSource
import vade.ui.chat.DraftStore
import vade.ui.ds.theme.VadeTheme
import vade.ui.pages.profile.PreferenceBackend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DesktopSpeechHintTest {
    @Test fun oneVisibleExplanationWithoutMicrophoneOrTranscriptChange() = runComposeUiTest {
        val writes = mutableListOf<Pair<String, String?>>()
        val prefs = object : PreferenceBackend {
            override fun read(key: String) = writes.lastOrNull { it.first == key }?.second
            override fun write(key: String, value: String?) { writes += key to value }
        }
        var mode by mutableStateOf(WorkspaceMode.Browser)
        val viewport = ChatViewport("empty", 24)
        val chat = ChatState("empty", drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
            transcript = ChatTranscriptSource.of({ emptyList() }, { emptyFlow() }))
        try {
            setContent {
                VadeTheme {
                    CompositionLocalProvider(LocalWorkspaceMode provides mode) {
                        Box(Modifier.requiredSize(285.dp, 150.dp)) { DesktopSpeechHint(chat, viewport, prefs) }
                    }
                }
            }
            val hint = onNodeWithText("暂不支持本机语音转写", substring = true)
            hint.assertDoesNotExist()
            runOnIdle { runBlocking { check(chat.loadHistory()) } }
            hint.assertDoesNotExist()
            runOnIdle {
                assertTrue(writes.isEmpty())
                mode = WorkspaceMode.Desktop
            }
            hint.assertDoesNotExist()
            runOnIdle {
                assertTrue(writes.isEmpty())
                viewport.composerHeightPx = 60
            }
            hint.assertIsDisplayed()
            onNodeWithContentDescription("麦克风").assertDoesNotExist()
            runOnIdle {
                assertEquals("vade.desktop.offlineVoiceHint.v1", writes.single().first)
                assertEquals("seen", writes.single().second)
                assertTrue(chat.items.isEmpty())
                assertTrue(chat.draft.isEmpty())
                chat.updateDraft("手动输入")
            }
            hint.assertDoesNotExist()
            runOnIdle { chat.updateDraft("") }
            hint.assertDoesNotExist()
            runOnIdle { assertEquals(1, writes.size) }
        } finally {
            chat.dispose()
        }
    }
}
