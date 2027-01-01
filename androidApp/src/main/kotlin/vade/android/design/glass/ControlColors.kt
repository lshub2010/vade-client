package vade.android.design.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import vade.android.design.tokens.VadeColors
import vade.android.design.tokens.VadeGlassTokens

internal data class ButtonColors(val fill: Color, val ink: Color, val emphasized: Boolean, val strongBacking: Boolean) {
    // The catalog applies an additional 75% tint behind emphasized surfaces.
    fun opacity(glass: VadeGlassTokens): Float =
        if (emphasized && !strongBacking) glass.tintAlpha else glass.composerAlpha
}

internal fun VadeColors.buttonColors(
    primary: Boolean = false,
    selected: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    pressed: Boolean = false,
): ButtonColors {
    val emphasized = primary || selected || destructive
    val normal = when {
        destructive -> danger
        emphasized -> accent
        else -> surfaceElevated
    }
    val fill = when {
        !enabled && emphasized -> textTertiary
        !enabled -> lerp(surfaceElevated, textSecondary, .22f)
        pressed && emphasized -> lerp(normal, textPrimary, .35f)
        pressed -> lerp(normal, accent, .28f)
        else -> normal
    }
    val ink = when {
        destructive -> onDanger
        emphasized -> onAccent
        else -> textPrimary
    }
    return ButtonColors(fill, ink, emphasized, strongBacking = !enabled || destructive)
}

internal data class SwitchTracks(val on: Color, val off: Color)

internal fun VadeColors.switchColors(enabled: Boolean): SwitchTracks =
    if (enabled) SwitchTracks(on = accent, off = textTertiary)
    else SwitchTracks(on = lerp(accent, surfaceElevated, .32f), off = lerp(textTertiary, surfaceElevated, .35f))
