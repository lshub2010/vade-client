package vade.ui.app

import androidx.compose.ui.unit.dp
import kotlin.test.*
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import vade.ui.ds.tokens.VadeTokens
import vade.ui.ds.tokens.contrastRatio
import vade.ui.ds.tokens.withSkin
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.PreferenceBackend
import vade.ui.pages.profile.VadeThemeMode

class AppearanceStateTest {
    @Test fun allCombinationsRoundTripWithoutTouchingOtherKeys() {
        for (mobile in listOf(false, true)) {
            val initial = mapOf("unrelated" to "do-not-touch")
            val store = InMemoryPreferenceBackend(initial)
            val prefs = AppearanceState(store, mobile)
            assertEquals(initial, store.snapshot())
            assertEquals(Skin.Glass, prefs.skin)
            assertEquals(NavigationStyle.FloatingBlur, prefs.bar)
            assertFalse(prefs.dark(false))
            assertTrue(prefs.dark(true))
            for (skin in Skin.entries) for (bar in NavigationStyle.entries) for (theme in VadeThemeMode.entries) {
                prefs.chooseSkin(skin)
                prefs.chooseBar(bar)
                prefs.chooseTheme(theme)
                val restored = AppearanceState(store, mobile)
                assertEquals(skin, restored.skin)
                assertEquals(bar, restored.bar)
                assertEquals(theme, restored.theme)
                assertFalse(prefs.temporary)
                val prefix = if (mobile) "android." else "vade.appearance."
                assertEquals(setOf("unrelated", prefix + "skin", prefix + "theme", prefix + "barStyle"),
                    store.snapshot().keys)
                assertEquals("do-not-touch", store.read("unrelated"))
                if (mobile && bar == NavigationStyle.FloatingBlur) assertEquals("floatingBlur", store.read("android.barStyle"))
            }
        }
    }

    @Test fun keepOldAndroidSettingsAndRejectUnknownValuesWithoutWriting() {
        val old = mapOf("android.theme" to "dark", "android.barStyle" to "floating")
        val store = InMemoryPreferenceBackend(old)
        val migrated = AppearanceState(store, mobile = true)
        assertEquals(Skin.Glass, migrated.skin)
        assertEquals(NavigationStyle.Floating, migrated.bar)
        assertTrue(migrated.dark(false))
        assertEquals(old, store.snapshot())
        val invalid = mapOf("android.theme" to "Dark!", "android.skin" to "other", "android.barStyle" to " ")
        val corrupt = AppearanceState(InMemoryPreferenceBackend(invalid), mobile = true)
        assertEquals(Skin.Glass, corrupt.skin)
        assertEquals(NavigationStyle.FloatingBlur, corrupt.bar)
        assertEquals(VadeThemeMode.FollowSystem, corrupt.theme)
    }

    @Test fun blockedStorageLeavesThisSessionUsableAndDoesNotClaimPersistence() {
        val prefs = AppearanceState(object : PreferenceBackend {
            override fun read(key: String): String? = error("blocked")
            override fun write(key: String, value: String?) = Unit
        })
        prefs.chooseSkin(Skin.Miuix)
        prefs.chooseBar(NavigationStyle.Fixed)
        prefs.chooseTheme(VadeThemeMode.Light)
        assertTrue(prefs.temporary)
        assertEquals(Skin.Miuix, prefs.skin)
        assertEquals(NavigationStyle.Fixed, prefs.bar)
        assertFalse(prefs.dark(true))
    }

    @Test fun palettesAreOnlyOneOfFiveDistinctDimensions() {
        for (dark in listOf(true, false)) {
            val all = Skin.entries.map { VadeTokens.of(dark).withSkin(it) }
            assertEquals(3, all.map { it.colors.primary }.distinct().size)
            assertEquals(3, all.map { it.radii.md }.distinct().size)
            assertEquals(3, all.map { it.spacing.space16 }.distinct().size)
            assertEquals(3, all.map { it.typography.body.fontSize }.distinct().size)
            assertEquals(3, all.map { it.motion.enter.transform(.37f) }.distinct().size)
            for (t in all) {
                assertTrue(contrastRatio(t.colors.onSurface, t.colors.surface) >= 4.5)
                assertTrue(contrastRatio(t.colors.onPrimary, t.colors.primary) >= 4.5)
            }
        }
    }

    @Test fun primaryRoutesAreStableAndMediumMiuixFloatingKeepsItsDock() {
        assertEquals(listOf(DockPane.Sessions, DockPane.Activity, DockPane.Capabilities, DockPane.Settings), primaryPanes)
        assertEquals(listOf("会话", "活动", "能力", "我的"), VadeAppTabs.map { it.title })
        for (skin in Skin.entries) for (bar in NavigationStyle.entries) {
            for (width in listOf(375, 599, 600, 700, 839, 840, 1200)) {
                val base = workspaceLayoutFor(width.dp)
                val result = base.navigationFor(skin, bar)
                val bottom = width < 600 || (width < 840 && skin == Skin.Miuix && bar == NavigationStyle.Floating)
                assertEquals(bottom, result.showsBottomBar)
                assertEquals(if (bottom) 0.dp else base.railWidth, result.railWidth)
                assertEquals(base.twoPane, result.twoPane)
                assertEquals(base.panelWidth, result.panelWidth)
            }
        }
    }
}
