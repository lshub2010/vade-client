package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import vade.ui.app.LocalWorkspaceMode
import vade.ui.chat.ChatState
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

@Composable
internal fun Modifier.workspaceFocusRing(): Modifier {
    if (LocalWorkspaceMode.current == null) return this
    var focused by remember { mutableStateOf(false) }
    val tracked = onFocusChanged { focused = it.isFocused }
    return if (focused) tracked.border(2.dp, VadeDesign.colors.primary, RoundedCornerShape(10.dp)) else tracked
}

/** Stable upload identity survives a progress event or cancel while a handle is being dragged. */
@Composable
internal fun AttachmentHandle(state: ChatState, id: String) {
    val colors = VadeDesign.colors
    fun position() = state.staged.indexOfFirst { (it.uploadId ?: it.attachment.fileId) == id }
    fun move(offset: Int): Boolean {
        val from = position()
        return from >= 0 && state.moveStaged(from, from + offset)
    }
    val current = position()
    val count = state.staged.size
    var dragging by remember { mutableStateOf(false) }
    Box(
        Modifier.size(44.dp)
            .background(if (dragging) colors.primary.copy(alpha = .18f) else colors.background, RoundedCornerShape(12.dp))
            .workspaceFocusRing()
            .semantics {
                contentDescription = "移动附件，第 ${current + 1} 个，共 $count 个。左右方向键调整顺序。"
                customActions = buildList {
                    if (current > 0) add(CustomAccessibilityAction("移到前一位") { move(-1) })
                    if (current < count - 1) add(CustomAccessibilityAction("移到后一位") { move(1) })
                }
            }
            .onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) false
                else when (it.key) {
                    Key.DirectionLeft -> move(-1)
                    Key.DirectionRight -> move(1)
                    Key.MoveHome -> move(-current)
                    Key.MoveEnd -> move(count - 1 - current)
                    else -> false
                }
            }
            .focusable()
            .pointerInput(state, id) {
                var distance = 0f
                val stride = (44 + 230 + 8).dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f; dragging = true },
                    onDragCancel = { dragging = false },
                    onDragEnd = {
                        val from = position()
                        if (from >= 0) {
                            val steps = (distance / stride).roundToInt()
                            state.moveStaged(from, (from + steps).coerceIn(0, state.staged.lastIndex))
                        }
                        dragging = false
                    },
                ) { change, delta ->
                    change.consume()
                    distance += delta
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        VadeIcon(VadeIcons.PageList, null, size = 18.dp, tint = if (dragging) colors.primary else colors.textSecondary)
    }
}
