package vade.android.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.design.glass.VadeGlassTier
import vade.android.design.glass.resolveGlassTier
import vade.android.design.theme.androidTokens
import vade.ui.app.navigationFor
import vade.ui.app.shellLayoutFor
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.Skin
import vade.ui.ds.tokens.contrastRatio
import vade.ui.ds.tokens.over
import vade.ui.pages.profile.InMemoryPreferenceBackend

class AdaptiveRailAppearanceTest {
    @Test fun allNineChoicesRespectBreakpointsAndKeepTargetWidths() {
        for (width in listOf(359, 599, 600, 719, 720, 839, 840, 1199, 1200, 1600)) {
            for (skin in Skin.entries) for (style in VadeBarStyle.entries) {
                val layout = shellLayoutFor(width.dp).navigationFor(skin, style)
                val bottom = width < 600 || width < 840 && skin == Skin.Miuix && style == VadeBarStyle.Floating
                assertEquals("$width $skin $style", bottom, layout.showsBottomBar)
                assertEquals(width >= 720, layout.twoPane)
                assertEquals(width >= 1200, layout.hasRightPanel)
                val allocated = if (bottom) 0.dp else if (width < 840) 80.dp else 72.dp
                assertEquals(allocated, layout.railWidth)
                if (!bottom) for (tier in VadeGlassTier.entries) {
                    val chrome = railChrome(style, tier)
                    val target = allocated - (chrome.outerInset + chrome.itemInset) * 2
                    assertEquals(if (width < 840) 64.dp else 56.dp, target)
                    assertTrue(target >= 48.dp)
                    assertEquals(style == VadeBarStyle.Fixed, chrome.fixed)
                }
            }
        }
    }

    @Test fun supportedAndFallbackRailsHaveDifferentFacesAndFixedIsStillEdgeAttached() {
        val api31 = resolveGlassTier(31, true, { true }, { error("no shader on API 31") })
        val api33 = resolveGlassTier(33, true, { true }, { true })
        val software = resolveGlassTier(33, false, { error("no hardware") }, { error("no hardware") })
        val old = resolveGlassTier(30, true, { error("no RenderEffect on API 30") }, { error("old") })
        for (tier in listOf(api31, api33, software, old)) {
            assertEquals(RailFace.Edge, railChrome(VadeBarStyle.Fixed, tier).face)
            assertEquals(0.dp, railChrome(VadeBarStyle.Fixed, tier).outerInset)
            assertEquals(RailFace.Solid, railChrome(VadeBarStyle.Floating, tier).face)
            assertEquals(4.dp, railChrome(VadeBarStyle.Floating, tier).outerInset)
            val frosted = railChrome(VadeBarStyle.FloatingBlur, tier)
            assertEquals(4.dp, frosted.outerInset)
            assertEquals(if (tier == VadeGlassTier.Flat) RailFace.FrostedFallback else RailFace.Frosted, frosted.face)
        }
        assertEquals(VadeGlassTier.Blur, api31)
        assertEquals(VadeGlassTier.Refraction, api33)
        assertEquals(VadeGlassTier.Flat, software)
        assertEquals(VadeGlassTier.Flat, old)
    }

    @Test fun unknownLocalChoiceKeepsDefaultRailSafeAndDoesNotRewriteStorage() {
        val saved = mapOf("android.skin" to "futureSkin", "android.barStyle" to "futureBar")
        val backend = InMemoryPreferenceBackend(saved)
        val appearance = AppearanceState(backend, mobile = true)
        assertEquals(Skin.Glass, appearance.skin)
        assertEquals(VadeBarStyle.FloatingBlur, appearance.bar)
        assertEquals(72.dp, shellLayoutFor(840.dp).navigationFor(appearance.skin, appearance.bar).railWidth)
        assertEquals(RailFace.FrostedFallback, railChrome(appearance.bar, VadeGlassTier.Flat).face)
        assertEquals(saved, backend.snapshot())
    }

    @Test fun selectedAndOrdinaryInkKeepContrastAgainstRailAndFallbackTints() {
        for (skin in Skin.entries) for (dark in listOf(false, true)) {
            val t = androidTokens(dark, skin)
            val c = t.colors
            // Neither rail treatment adds a bright highlight under the labels.
            val frost = listOf(Color.White, Color.Black).map { backdrop ->
                c.surfaceElevated.copy(alpha = RailGlassTint).over(backdrop)
            }
            for (fill in listOf(c.surface, c.surfaceElevated) + frost) {
                val selected = c.accent.copy(alpha = SelectionTint).over(fill)
                assertTrue("$skin $dark $fill", contrastRatio(c.textSecondary, fill) >= 4.5)
                assertTrue("$skin $dark $selected", contrastRatio(c.accent, selected) >= 4.5)
            }
        }
    }
}
