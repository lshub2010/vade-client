package vade.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.browser.document
import org.w3c.dom.events.Event

/** Changing transparency must recompose paint only: never key the connection, draft or navigation on it. */
@Composable
internal fun rememberBrowserSolidSurfaces(): Boolean {
    fun current() = document.documentElement?.getAttribute("data-glass") == "solid"
    var solid by remember { mutableStateOf(current()) }
    DisposableEffect(Unit) {
        val refresh: (Event) -> Unit = { solid = current() }
        document.addEventListener("vade-glass-change", refresh)
        solid = current()
        onDispose { document.removeEventListener("vade-glass-change", refresh) }
    }
    return solid
}

internal fun setBrowserScreen(name: String) {
    document.documentElement?.setAttribute("data-screen", name)
}

/** Wait for the first composition to have a chance to paint before removing the boot surface. */
@Composable
internal fun AnnounceBrowserReady() {
    LaunchedEffect(Unit) {
        withFrameNanos { }
        document.documentElement?.setAttribute("data-ready", "true")
    }
}
