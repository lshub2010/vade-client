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

/** Read both flags: OS enforcement may change while the effective solid preference stays true. */
@Composable
internal fun rememberRailTransparency(): vade.ui.app.RailTransparency {
    fun button() = document.getElementById("contrast") as? org.w3c.dom.HTMLButtonElement
    fun snapshot() = (button()?.getAttribute("aria-pressed") == "true") to (button()?.disabled != false)
    var flags by remember { mutableStateOf(snapshot()) }
    DisposableEffect(Unit) {
        val refresh: (Event) -> Unit = { flags = snapshot() }
        document.addEventListener("vade-glass-change", refresh)
        flags = snapshot()
        onDispose { document.removeEventListener("vade-glass-change", refresh) }
    }
    return vade.ui.app.RailTransparency(flags.first, flags.second) { button()?.takeUnless { it.disabled }?.click() }
}
