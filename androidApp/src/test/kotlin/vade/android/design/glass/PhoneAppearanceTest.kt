package vade.android.design.glass

import org.junit.Assert.*
import org.junit.Test
import vade.android.design.theme.PhoneAppearance
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.VadeThemeMode

class PhoneAppearanceTest {
    @Test fun freshInstallUsesSolidMiuixAndFixedBarWithoutStartupWrites() {
        val store = InMemoryPreferenceBackend()
        val phone = PhoneAppearance(store)
        assertTrue(phone.miuix)
        assertFalse(phone.glass)
        assertEquals(NavigationStyle.Fixed, phone.navigationBar)
        assertTrue(store.snapshot().isEmpty())
    }

    @Test fun oldGlassIsANestedOptionAndMaterialNeverGetsFrostedNavigation() {
        val saved = mapOf("android.skin" to "glass", "android.barStyle" to "floatingBlur",
            "android.theme" to "dark", "unrelated" to "preserve")
        val store = InMemoryPreferenceBackend(saved)
        val phone = PhoneAppearance(store)
        assertTrue(phone.miuix && phone.glass)
        assertEquals(NavigationStyle.FloatingBlur, phone.navigationBar)
        assertEquals(saved, store.snapshot())
        phone.chooseMiuix(false)
        val material = PhoneAppearance(store)
        assertEquals(Skin.Material, material.state.skin)
        assertFalse(material.glass)
        assertEquals(NavigationStyle.Floating, material.navigationBar)
        material.chooseGlass(true)
        assertFalse(material.glass)
        material.chooseMiuix(true)
        assertTrue(material.glass)
        material.chooseGlass(false)
        val solid = PhoneAppearance(store)
        assertTrue(solid.miuix && !solid.glass)
        assertEquals(NavigationStyle.Floating, solid.navigationBar)
        assertEquals(VadeThemeMode.Dark, solid.state.theme)
        assertEquals("preserve", store.read("unrelated"))
    }
}
