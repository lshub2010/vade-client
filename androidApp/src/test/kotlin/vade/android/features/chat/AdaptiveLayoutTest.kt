package vade.android.features.chat

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.components.stackMetadata
import vade.android.design.tokens.VadeTokens

class AdaptiveLayoutTest {
    private val t = VadeTokens.light()

    @Test fun metadataAdaptsToPanesAndLargeTypeIndependently() {
        with(t.metrics) {
            assertTrue(stackMetadata(288.dp, 1f))
            assertTrue(stackMetadata(compactRowWidth, 1f))
            assertFalse(stackMetadata(380.dp, 1f))
            assertTrue(stackMetadata(640.dp, 1.45f))
        }
    }

    @Test fun shortImeStillHasOnePaddedLineBesideThePendingAnswer() {
        val chrome = t.metrics.touchTargetMin + (t.spacing.space8 + t.spacing.space4) * 2
        for (line in listOf(22.dp, 32.dp, 44.dp)) {
            val viewport = t.composerLimit(180.dp, line) - chrome
            assertTrue(viewport >= line + t.spacing.space12 * 2)
            assertTrue(viewport >= t.metrics.touchTargetMin)
        }
        assertEquals(90.dp, t.composerLimit(90.dp, 44.dp))
        assertEquals(500.dp * .52f, t.composerLimit(500.dp, 22.dp))
    }

    @Test fun overflowYieldsSpaceToModelBeforeHidingItsName() {
        assertEquals(ComposerTools(false, true, false), t.composerTools(288.dp, 1f, true, false))
        assertEquals(ComposerTools(true, true, false), t.composerTools(360.dp, 1f, true, false))
        assertEquals(ComposerTools(false, true, false), t.composerTools(360.dp, 1.45f, true, false))
        assertFalse(t.composerTools(600.dp, 1f, false, false).inlineSpeech)
    }

    @Test fun streamingKeepsStopAndQueueTargetsEvenAtMinimumWidths() {
        val fiveTargets = t.metrics.touchTargetMin * 5
        assertEquals(ComposerTools(false, false, false), t.composerTools(fiveTargets, 1.45f, false, true))
        assertTrue(t.composerTools(fiveTargets - 1.dp, 1f, false, true).scrollTools)
        assertEquals(ComposerTools(false, true, false), t.composerTools(288.dp, 1.45f, false, true))
    }

    @Test fun toolbarSpendsOnlySpareWidthOnGaps() {
        fun gap(width: Int, streaming: Boolean = true, scale: Float = 1f, speech: Boolean = false) =
            t.composerGap(width.dp, scale, t.composerTools(width.dp, scale, speech, streaming), streaming)
        assertEquals(0.dp, gap(240))
        assertEquals(4.dp, gap(256))
        assertEquals(0.dp, gap(272)) // The model name becomes visible at this width.
        assertEquals(8.dp, gap(304))
        assertEquals(0.dp, gap(288, scale = 1.45f))
        assertEquals(8.dp, gap(360, streaming = false, speech = true))
        for (width in 192..480) for (scale in listOf(1f, 1.3f, 2f)) {
            for (streaming in listOf(false, true)) {
                val tools = t.composerTools(width.dp, scale, true, streaming)
                val slots = 4 + (if (streaming) 1 else 0) + (if (tools.inlineSpeech) 1 else 0)
                val gap = t.composerGap(width.dp, scale, tools, streaming)
                if (!tools.scrollTools) assertTrue(t.metrics.touchTargetMin * slots + gap * (slots - 1) <= width.dp)
            }
        }
    }
}
