// Kyant 2.0.2, Apache-2.0; see ../NOTICE.md. Vade: controlled value, row-owned
// taps/semantics, adaptive track height, horizontal drag cancellation, colors and reduced motion.
package com.kyant.backdrop.catalog.components

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.catalog.utils.DampedDragAnimation
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

@Composable
internal fun LiquidToggle(
    selected: Boolean,
    onSelect: (Boolean) -> Unit,
    backdrop: Backdrop,
    accentColor: Color,
    trackColor: Color,
    thumbColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    reducedMotion: Boolean = false,
    refraction: Boolean = true,
    trackHeight: Dp = 28f.dp,
) {
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { 20f.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    val target = if (selected) 1f else 0f
    val currentOnSelect by rememberUpdatedState(onSelect)
    var fraction by remember(selected, enabled, isLtr, dragWidth) { mutableFloatStateOf(target) }
    var dragging by remember(selected, enabled, isLtr, dragWidth) { mutableStateOf(false) }
    // A drag may start and finish between frames, leaving dragging == false both times.
    var releaseId by remember { mutableIntStateOf(0) }
    fun finishDrag() {
        dragging = false
        releaseId++
    }
    val dampedDragAnimation = remember(animationScope, enabled, reducedMotion) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = target,
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.5f,
            // Its default pointer inspector also commits on cancellation. Only use the
            // upstream spring here: scrolling a settings page must not toggle a switch.
            onDragStarted = {},
            onDragStopped = {},
            onDrag = { _, _ -> },
        )
    }
    val drag = if (!enabled) Modifier else Modifier.pointerInput(
        selected, dampedDragAnimation, isLtr, dragWidth,
    ) {
        detectHorizontalDragGestures(
            onDragStart = {
                dragging = true
                fraction = target
                if (!reducedMotion) dampedDragAnimation.press()
            },
            onDragEnd = {
                val next = fraction >= .5f
                finishDrag()
                if (next != selected) currentOnSelect(next)
            },
            onDragCancel = { finishDrag() },
        ) { change, amount ->
            change.consume()
            val delta = amount / dragWidth
            fraction = (fraction + if (isLtr) delta else -delta).fastCoerceIn(0f, 1f)
            if (!reducedMotion) dampedDragAnimation.updateValue(fraction)
        }
    }

    // Return to the actual value even if a module rejects or defers a proposed change.
    LaunchedEffect(dampedDragAnimation, selected, dragging, releaseId, isLtr, dragWidth) {
        if (!dragging && !reducedMotion) {
            if (target != dampedDragAnimation.targetValue) dampedDragAnimation.animateToValue(target)
            else dampedDragAnimation.release()
        }
    }
    fun position(): Float = if (!reducedMotion) dampedDragAnimation.value
        else if (dragging) fraction else target

    val trackBackdrop = rememberLayerBackdrop()

    Box(
        modifier.then(drag),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .layerBackdrop(trackBackdrop)
                .clip(Capsule())
                .drawBehind {
                    val fraction = position()
                    drawRect(lerp(trackColor, accentColor, fraction))
                }
                .size(64f.dp, trackHeight)
        )

        Box(
            Modifier
                .graphicsLayer {
                    val fraction = position()
                    val padding = 2f.dp.toPx()
                    translationX =
                        if (isLtr) lerp(padding, padding + dragWidth, fraction)
                        else lerp(-padding, -(padding + dragWidth), fraction)
                }
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        backdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val progress = dampedDragAnimation.pressProgress
                            val scaleX = lerp(2f / 3f, 0.75f, progress)
                            val scaleY = lerp(0f, 0.75f, progress)
                            scale(scaleX, scaleY) {
                                drawBackdrop()
                            }
                        }
                    ),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        blur(8f.dp.toPx() * (1f - progress))
                        if (refraction) lens(
                            5f.dp.toPx() * progress,
                            10f.dp.toPx() * progress,
                            chromaticAberration = true
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.5f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                            alpha = progress
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 4f.dp,
                            color = Color.Black.copy(alpha = 0.05f)
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 4f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 50f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(thumbColor.copy(alpha = 1f - progress))
                    }
                )
                .size(40f.dp, trackHeight - 4f.dp)
        )
    }
}
