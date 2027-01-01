package vade.ui.app

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalMiuixKeyboardFocus = staticCompositionLocalOf<State<Boolean>?> { null }

/** Observe, never consume: desktop mouse down can request focus without switching Compose's input mode. */
internal fun Modifier.observeMiuixFocusInput(keyboard: MutableState<Boolean>): Modifier =
    pointerInput(keyboard) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            keyboard.value = false
        }
    }.onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) keyboard.value = true
        false
    }

/** Focus state remains attached even while the ring is invisible to pointer users. */
@Composable
internal fun Modifier.miuixKeyboardFocusRing(visible: Boolean = true): Modifier {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalMiuixKeyboardFocus.current?.value != false
    val tracking = onFocusChanged { focused = it.isFocused }
    return if (focused && keyboard && visible) {
        tracking.border(2.dp, MiuixTheme.colorScheme.primary, RoundedCornerShape(9.dp))
    } else tracking
}
