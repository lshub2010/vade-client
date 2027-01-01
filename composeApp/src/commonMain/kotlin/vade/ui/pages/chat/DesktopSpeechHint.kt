package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.SkinPreferenceBackend
import vade.ui.app.WorkspaceMode
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.chat.ChatViewport
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.profile.PreferenceBackend

private const val SeenKey = "vade.desktop.offlineVoiceHint.v1"

/**
 * D97: no verified local speech adapter in this build. Explain why, without
 * guessing the device's capabilities, requesting audio access or showing an
 * inactive mic. This is empty-state chrome, not a new conversation item.
 */
@Composable
internal fun DesktopSpeechHint(
    state: ChatState,
    viewport: ChatViewport,
    prefs: PreferenceBackend = SkinPreferenceBackend,
) {
    if (LocalWorkspaceMode.current != WorkspaceMode.Desktop || !state.isRealSource ||
        state.phase != ChatPhase.Ready || !state.allowsChanges || state.items.isNotEmpty() ||
        state.draft.isNotEmpty() || state.staged.isNotEmpty() || state.isStreaming) return
    val seen = remember(state, prefs) { prefs.read(SeenKey) == "seen" }
    // Keep the per-frame composer measurement out of the message list scope.
    if (seen || viewport.composerHeightPx <= 0) return

    // Do not consume the explanation while a scrolled-away pane is composed.
    var shown by remember(state, prefs) { mutableStateOf(false) }
    if (shown) LaunchedEffect(state, prefs) { prefs.write(SeenKey, "seen") }
    DsText(
        "桌面版暂不支持本机语音转写，已隐藏麦克风。请用键盘输入。",
        modifier = Modifier.onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            if (bounds.width > 0f && bounds.height > 0f &&
                bounds.width >= coordinates.size.width - 1f &&
                bounds.height >= coordinates.size.height - 1f
            ) shown = true
        },
        style = VadeDesign.typography.caption,
        color = VadeDesign.colors.textSecondary,
    )
}
