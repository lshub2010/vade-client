package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import vade.ui.chat.ChatState

/** The workspace keeps the complete event timeline, including interactive rows and pending uploads. */
@Composable
internal fun MiuixWorkspaceChat(
    state: ChatState, connected: Boolean, modifier: Modifier = Modifier, externalRuntime: Boolean = false,
) = key(state) {
    ChatPage(state = state, modifier = modifier, connected = connected, externalRuntime = externalRuntime,
        advancedContent = {})
}
