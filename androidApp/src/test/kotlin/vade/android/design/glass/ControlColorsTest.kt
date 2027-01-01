package vade.android.design.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.tokens.VadeColors
import vade.android.design.tokens.VadeGlassTokens

class ControlColorsTest {
    private val themes = listOf(VadeColors.light(), VadeColors.dark())

    @Test
    fun pressedDisabledAndSelectedChangeTheSurfaceItself() {
        for (c in themes) {
            for (primary in listOf(false, true)) {
                val rest = c.buttonColors(primary)
                val pressed = c.buttonColors(primary, pressed = true)
                val disabled = c.buttonColors(primary, enabled = false)
                assertEquals(3, setOf(rest.fill, pressed.fill, disabled.fill).size)
                assertEquals(disabled, c.buttonColors(primary, enabled = false, pressed = true))
            }
            assertNotEquals(c.buttonColors().fill, c.buttonColors(selected = true).fill)
            assertNotEquals(c.buttonColors(enabled = false).fill, c.buttonColors(selected = true, enabled = false).fill)
            assertEquals(c.danger, c.buttonColors(destructive = true).fill)
            val enabled = c.switchColors(true)
            val disabled = c.switchColors(false)
            assertEquals(4, setOf(enabled.on, enabled.off, disabled.on, disabled.off).size)
            assertEquals(c.accent, enabled.on)
        }
    }

    @Test
    fun labelsStayLegibleOnWhiteAndBlackBackdrops() {
        val glass = VadeGlassTokens()
        for (theme in themes) for (underlay in listOf(Color.White, Color.Black)) {
            for (enabled in listOf(true, false)) for (pressed in listOf(true, false)) {
                val states = listOf(
                    theme.buttonColors(enabled = enabled, pressed = pressed),
                    theme.buttonColors(selected = true, enabled = enabled, pressed = pressed),
                    theme.buttonColors(destructive = true, enabled = enabled, pressed = pressed),
                )
                for (state in states) {
                    val tinted = if (state.emphasized) state.fill.copy(alpha = .75f).compositeOver(underlay) else underlay
                    val background = state.fill.copy(alpha = state.opacity(glass)).compositeOver(tinted)
                    val a = background.luminance()
                    val b = state.ink.luminance()
                    val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                    assertTrue("$state on $underlay: $ratio", ratio >= 4.5f)
                }
            }
        }
    }
}
