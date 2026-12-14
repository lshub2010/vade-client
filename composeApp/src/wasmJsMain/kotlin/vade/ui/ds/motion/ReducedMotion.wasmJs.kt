package vade.ui.ds.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.window
import org.w3c.dom.events.Event

/** Track the live browser preference, including changes with the workspace open. */
@Composable
actual fun rememberReducedMotion(): Boolean {
    val query = remember { runCatching { window.matchMedia("(prefers-reduced-motion: reduce)") }.getOrNull() }
    var reduced by remember { mutableStateOf(query?.matches == true) }
    DisposableEffect(query) {
        val update: (Event) -> Unit = { reduced = query?.matches == true }
        query?.addEventListener("change", update)
        reduced = query?.matches == true
        onDispose { query?.removeEventListener("change", update) }
    }
    return reduced
}
