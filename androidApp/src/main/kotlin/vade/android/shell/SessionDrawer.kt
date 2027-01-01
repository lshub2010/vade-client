package vade.android.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.components.VadeHeaderAction
import vade.android.design.motion.VadeMotion
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.VadeIcons

/** The sheet and its scrim share one progress signal. The detail stays mounted underneath. */
@Composable
internal fun SessionDrawer(
    open: Boolean, reduced: Boolean, close: () -> Unit, list: @Composable () -> Unit,
) {
    val t = VadeDesign.tokens
    val edge = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val fling = with(LocalDensity.current) { t.metrics.drawerFling.toPx() }
    val animation = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val mounted by remember { derivedStateOf { animation.value > 0f || drag != null } }
    val latestClose by rememberUpdatedState(close)
    val focus = remember { FocusRequester() }
    val state = rememberDraggableState { dx ->
        val progress = drag ?: animation.value
        drag = (progress - dx * edge / width).coerceIn(0f, 1f)
    }
    LaunchedEffect(open, reduced) {
        val target = if (open) 1f else 0f
        drag?.let { animation.snapTo(it) }
        drag = null
        when {
            reduced -> animation.snapTo(target)
            open -> animation.animateTo(target, tween(t.motion.drawerMs, easing = t.motion.drawer))
            else -> animation.animateTo(target, tween(VadeMotion.DrawerExitMs, easing = t.motion.enter))
        }
    }
    if (!open && !mounted) return
    LaunchedEffect(open) { if (open) focus.requestFocus() }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = drag ?: animation.value }
            .background(t.colors.scrim).clickable(
                interactionSource = null, indication = null, onClick = close,
            ).clearAndSetSemantics {},
    )
    Column(
        Modifier.fillMaxHeight().padding(end = t.spacing.space48)
            .widthIn(max = t.metrics.drawerMaxWidth).fillMaxWidth().onSizeChanged { width = it.width.coerceAtLeast(1) }
            .graphicsLayer { translationX = edge * size.width * (1f - (drag ?: animation.value)) }
            .clip(RoundedCornerShape(topEnd = t.radii.xl, bottomEnd = t.radii.xl))
            .background(t.colors.background)
            .draggable(
                state = state, orientation = Orientation.Horizontal, enabled = open,
                onDragStarted = {
                    animation.stop()
                    drag = animation.value
                },
                onDragStopped = { velocity ->
                    val position = drag ?: return@draggable
                    animation.snapTo(position)
                    drag = null
                    when {
                        dismissDrawer(position, velocity * edge, fling) -> latestClose()
                        reduced -> animation.snapTo(1f)
                        else -> animation.animateTo(1f, tween(t.motion.standardMs, easing = t.motion.enter))
                    }
                },
            )
            .pointerInput(Unit) { detectTapGestures {} }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
            .semantics {
                paneTitle = "会话列表"
                dismiss { latestClose(); true }
            },
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = t.metrics.topBarHeight)
                .padding(start = t.spacing.space20, end = t.spacing.space8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("会话", style = t.typography.title, color = t.colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() })
            VadeHeaderAction(VadeIcons.Close, "收起会话列表", Modifier.focusRequester(focus), onClick = close)
        }
        CompositionLocalProvider(LocalCloseSessionDrawer provides close) {
            Box(Modifier.weight(1f)) { list() }
        }
    }
}
