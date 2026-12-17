package vade.android.design.glass

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.theme.androidTokens
import vade.ui.ds.theme.Skin
import vade.ui.ds.tokens.contrastRatio

class AppearanceTierTest {
    @Test fun neverProbeAnUnsupportedShaderOrAssumeSoftwareAcceleration() {
        var shaders = 0
        val probe = { shaders++; true }
        for (api in listOf(24, 30)) assertEquals(VadeGlassTier.Flat, resolveGlassTier(api, true, { true }, probe))
        for (api in listOf(31, 32)) assertEquals(VadeGlassTier.Blur, resolveGlassTier(api, true, { true }, probe))
        assertEquals(VadeGlassTier.Flat, resolveGlassTier(33, false, { true }, probe))
        assertEquals(VadeGlassTier.Flat, resolveGlassTier(33, true, { error("bad driver") }, probe))
        assertEquals(0, shaders)
        assertEquals(VadeGlassTier.Blur, resolveGlassTier(33, true, { true }, { error("no shader") }))
        assertEquals(VadeGlassTier.Refraction, resolveGlassTier(33, true, { true }, probe))
        assertEquals(1, shaders)
    }

    @Test fun skinsKeepApprovedAndroidControlHeightsAndTextContrast() {
        for (dark in listOf(true, false)) {
            val all = Skin.entries.map { androidTokens(dark, it) }
            assertEquals(3, all.map { it.colors.accent }.distinct().size)
            assertEquals(3, all.map { it.radii.lg }.distinct().size)
            assertEquals(3, all.map { it.typography.body.fontSize }.distinct().size)
            assertEquals(3, all.map { it.spacing.space16 }.distinct().size)
            assertEquals(3, all.map { it.motion.enter.transform(.37f) }.distinct().size)
            for (t in all) {
                assertTrue(t.metrics.touchTargetMin >= 48.dp)
                assertTrue(t.metrics.segmentTrackHeight >= 64.dp)
                assertTrue(t.metrics.choiceMinHeight >= 56.dp)
                assertTrue(contrastRatio(t.colors.textPrimary, t.colors.surface) >= 4.5)
                assertTrue(contrastRatio(t.colors.onAccent, t.colors.accent) >= 4.5)
                // Native policy warnings (FR-9.67) use this exact foreground and backing.
                assertEquals(1f, t.colors.surface.alpha, 0f)
                assertEquals(1f, t.colors.danger.alpha, 0f)
                assertTrue(contrastRatio(t.colors.danger, t.colors.surface) >= 4.5)
            }
        }
    }
}
