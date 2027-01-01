package vade.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.browser.document
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import vade.ui.app.LocalMiuixAppearance

/** Match the small HTML footer/dialog and browser chrome to the same stock palette as Compose. */
@Composable
internal fun SyncWebMiuixPalette() {
    val appearance = LocalMiuixAppearance.current ?: return
    val dark = appearance.dark(isSystemInDarkTheme())
    val colors = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
    SideEffect {
        val root = document.documentElement as? HTMLElement ?: return@SideEffect
        val css = mapOf(
            "--paper" to colors.background,
            "--surface" to colors.surface,
            "--ink" to colors.onSurface,
            "--muted" to colors.onSurfaceVariantSummary,
            "--line" to colors.dividerLine,
            "--accent" to colors.primary,
            "--wash" to colors.secondaryVariant,
            "--interaction-ink" to colors.onSecondaryVariant,
            "--reload-bg" to colors.secondaryVariant,
            "--reload-ink" to colors.onSecondaryVariant,
            "--glass" to colors.surface.copy(alpha = .94f),
            "--dialog-dimmer" to colors.windowDimming,
        )
        css.forEach { (name, value) -> root.style.setProperty(name, value.toCssColor()) }
        root.style.setProperty("color-scheme", if (dark) "dark" else "light")
        val themeTags = document.querySelectorAll("meta[name=theme-color]")
        repeat(themeTags.length) { index ->
            (themeTags.item(index) as? Element)?.setAttribute("content", colors.background.toCssColor())
        }
    }
}

private fun Color.toCssColor(): String {
    val argb = toArgb().toUInt().toString(16).padStart(8, '0')
    val alpha = argb.take(2)
    return "#" + argb.drop(2) + (if (alpha == "ff") "" else alpha)
}
