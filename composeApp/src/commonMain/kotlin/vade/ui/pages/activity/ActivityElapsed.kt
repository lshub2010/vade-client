package vade.ui.pages.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

/**
 * An active item can run for minutes without a progress event. Tick the last reported elapsed
 * duration, not the Core wall clock. Every new server read replaces the anchor; no polling RPCs.
 */
class ActivityElapsed internal constructor(private val initial: Long) {
    private val start = TimeSource.Monotonic.markNow()
    internal fun value(): Long = addElapsed(initial, start.elapsedNow().inWholeMilliseconds)
}

internal fun addElapsed(initial: Long, delta: Long): Long {
    val safe = initial.coerceAtLeast(0)
    return safe + delta.coerceIn(0, Long.MAX_VALUE - safe)
}

@Composable
internal fun observedElapsed(anchor: ActivityElapsed?, visible: Boolean): Long? {
    if (anchor == null || !visible) return null
    val elapsed by produceState(anchor.value(), anchor) {
        while (true) {
            value = anchor.value()
            delay(1_000L - value % 1_000L)
        }
    }
    return elapsed
}
