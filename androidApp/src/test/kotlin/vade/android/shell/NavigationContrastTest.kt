package vade.android.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.tokens.VadeColors
import vade.android.design.tokens.VadeGlassTokens

class NavigationContrastTest {
    @Test
    fun labelsStayLegibleOnSolidSurfacesAndSelectedTabs() {
        for (palette in listOf(VadeColors.light(), VadeColors.dark())) {
            with(palette) {
                for (base in listOf(background, surface, surfaceElevated)) {
                    readable(textPrimary, base)
                    readable(textSecondary, base)
                    readable(textTertiary, base)
                    readable(accent, accent.copy(alpha = SelectionTint).compositeOver(base))
                }
                readable(onAccent, accent)
                readable(onDanger, danger)
            }
        }
    }

    @Test
    fun flatDockAndHeaderLabelsStayLegibleOverOppositeExtremes() {
        val glass = VadeGlassTokens()
        for (palette in listOf(VadeColors.light(), VadeColors.dark())) {
            with(palette) {
                for (underlay in listOf(Color.Black, Color.White)) {
                    val dock = surfaceElevated.copy(alpha = glass.dockTintAlpha).compositeOver(underlay)
                    val header = background.copy(alpha = glass.headerTintAlpha).compositeOver(underlay)
                    readable(textSecondary, dock)
                    readable(accent, accent.copy(alpha = SelectionTint).compositeOver(dock))
                    readable(textPrimary, header)
                    readable(textSecondary, header)
                }
            }
        }
    }

    @Test
    fun glassDockKeepsBackdropVisibleAndOutlinesOnlyItsGlyphs() {
        val glass = VadeGlassTokens()
        for ((palette, selection) in listOf(
            VadeColors.light() to Color.Black,
            VadeColors.dark() to Color.White,
        )) {
            val surface = palette.surfaceElevated.copy(alpha = glass.dockSurfaceAlpha)
            // The catalog tint leaves 60% of the sampled scene visible between glyphs.
            val light = surface.compositeOver(Color.White)
            val dark = surface.compositeOver(Color.Black)
            assertTrue(light.red - dark.red >= .59f)
            for (base in listOf(light, dark)) {
                val outline = palette.surfaceElevated.copy(alpha = glass.dockTintAlpha).compositeOver(base)
                readable(palette.textSecondary, outline)
                readable(palette.accent, outline)
                // The resting indicator overlays both the accent ink and its outline.
                val indicator = selection.copy(alpha = .1f)
                readable(indicator.compositeOver(palette.accent), indicator.compositeOver(outline))
            }
        }
    }

    private fun readable(text: Color, fill: Color) {
        val a = text.luminance()
        val b = fill.luminance()
        val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
        assertTrue("$text against $fill: $ratio", ratio >= 4.5f)
    }
}
