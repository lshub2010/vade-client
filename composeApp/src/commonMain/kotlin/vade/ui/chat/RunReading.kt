package vade.ui.chat

import androidx.compose.runtime.*
import vade.ui.app.AppNavState

/** Only the live viewport and a top offset are needed. No chat text, job output or draft is retained. */
internal class RunReading(val nav: AppNavState) {
    var viewport: ChatViewport? = null

    fun topOf(parent: String): Int? {
        val current = viewport?.takeIf { it.sessionId == parent } ?: return null
        return runReadingTop(current.scroll.maxValue, current.scroll.value, current.nearBottomPx)
    }
}

/** The timeline scrolls in reverse. Preserve the top instead of jumping when new rows arrived. */
internal fun runReadingTop(maximum: Int, value: Int, threshold: Int): Int? =
    if (maximum == Int.MAX_VALUE || value <= threshold || value > maximum) null else maximum - value

internal val LocalRunReading = staticCompositionLocalOf<RunReading?> { null }

@Composable
internal fun ObserveRunReading(viewport: ChatViewport, state: ChatState) {
    val reading = LocalRunReading.current ?: return
    DisposableEffect(viewport, reading) {
        reading.viewport = viewport
        onDispose { if (reading.viewport === viewport) reading.viewport = null }
    }
    val origin = reading.nav.returning?.takeIf { it.id == viewport.sessionId } ?: return
    if (state.phase != ChatPhase.Ready) return
    LaunchedEffect(origin, state, viewport) {
        val top = origin.topPx
        if (top != null) {
            // Wait for history and layout; a placeholder would clamp the offset to zero.
            withFrameNanos { }
            withFrameNanos { }
            val scroll = viewport.scroll
            if (reading.nav.returning === origin && reading.viewport === viewport &&
                !scroll.isScrollInProgress && scroll.maxValue != Int.MAX_VALUE) {
                scroll.scrollTo((scroll.maxValue - top).coerceAtLeast(0))
            }
        }
        reading.nav.consumed(origin)
    }
}
