package vade.android.design.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.glass.buttonColors
import vade.android.design.tokens.VadeTokens

class ControlLayoutTest {
    private val themes = listOf(VadeTokens.light(), VadeTokens.dark())

    @Test fun preferencesFitThreeFourCharacterOptionsAndUseMenuForBiggerType() {
        for (t in themes) {
            // 16dp outer and inner gutters on either side; two gaps and Miuix contour insets.
            val gutters = t.spacing.space16 * 4
            assertEquals(246.dp, t.segmentStripWidth(3, 60.dp))
            assertTrue(t.segmentStripWidth(6, 60.dp) > 360.dp)
            for (width in listOf(360.dp, 375.dp)) {
                assertTrue(t.segmentStripWidth(3, 15.dp * 4) + gutters <= width)
                assertTrue(t.segmentStripWidth(3, 30.dp * 4) + gutters > width)
            }
            assertEquals(t.metrics.touchTargetMin, t.segmentWidth(0.dp))
            assertEquals(t.metrics.segmentMaxWidth, t.segmentWidth(1000.dp))
        }
    }

    @Test fun selectionPlatesAndThumbGainHeightWithoutShrinkingTapTargets() {
        for (t in themes) {
            val m = t.metrics
            assertTrue(t.segmentHeight(22.dp) - 10.dp >= m.touchTargetMin)
            assertTrue(t.segmentHeight(44.dp) > t.segmentHeight(22.dp))
            assertTrue(m.choiceMinHeight > m.touchTargetMin)
            assertTrue(m.switchTrackHeight > 28.dp)
            assertTrue(m.switchTrackHeight < m.choiceMinHeight)
            assertTrue(m.actionPlate < m.touchTargetMin)
            assertTrue(m.actionPlate > m.iconLg)
        }
    }

    @Test fun solidHeaderInkAndSegmentLabelsContrastInBothThemes() {
        for (t in themes) with(t.colors) {
            val track = border.compositeOver(surface)
            readable(textSecondary, track)
            readable(onAccent, accent)
            assertTrue(contrast(accent, track) >= 3f)
            for (pressed in listOf(true, false)) for (active in listOf(true, false)) {
                val button = buttonColors(selected = active, pressed = pressed)
                assertEquals(1f, button.fill.alpha, 0f)
                readable(button.ink, button.fill)
            }
        }
    }

    private fun readable(ink: Color, base: Color) = assertTrue(contrast(ink, base) >= 4.5f)

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
    }
}
