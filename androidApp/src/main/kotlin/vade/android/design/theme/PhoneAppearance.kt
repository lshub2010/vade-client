package vade.android.design.theme

import androidx.compose.runtime.*
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import vade.ui.pages.profile.PreferenceBackend

/**
 * The phone exposes two interface families. The old "glass" skin ID remains a
 * rendering and backwards-compatible storage detail. Nothing is migrated on read.
 * The shared desktop and web preferences are not consulted or modified.
 */
internal class PhoneAppearance(private val storage: PreferenceBackend) {
    private val skinKey = "android.skin"
    private val glassKey = "android.miuix.glass"
    private val navKey = "android.barStyle"
    private val initialSkin = runCatching { storage.read(skinKey) }.getOrNull()
    val state = AppearanceState(object : PreferenceBackend by storage {
        override fun read(key: String): String? {
            val value = runCatching { storage.read(key) }.getOrNull()
            return when (key) {
                skinKey -> value?.takeIf { id -> Skin.entries.any { it.id == id } } ?: Skin.Miuix.id
                navKey -> value?.takeIf { v -> v == "floatingBlur" || NavigationStyle.entries.any { it.id == v } }
                    ?: NavigationStyle.Fixed.id
                else -> value
            }
        }
    }, mobile = true)
    private var rememberedGlass by mutableStateOf(
        if (initialSkin == Skin.Material.id) runCatching { storage.read(glassKey) == "on" }.getOrDefault(false)
        else initialSkin == Skin.Glass.id
    )
    private var unsavedGlass by mutableStateOf(false)
    val temporary: Boolean get() = state.temporary || unsavedGlass
    val miuix: Boolean get() = state.skin != Skin.Material
    val glass: Boolean get() = state.skin == Skin.Glass
    val floating: Boolean get() = state.bar != NavigationStyle.Fixed
    val navigationBar: NavigationStyle get() = when {
        !floating -> NavigationStyle.Fixed
        glass -> NavigationStyle.FloatingBlur
        else -> NavigationStyle.Floating
    }

    private fun saveGlass(enabled: Boolean) {
        rememberedGlass = enabled
        val value = if (enabled) "on" else "off"
        unsavedGlass = !runCatching { storage.write(glassKey, value); storage.read(glassKey) == value }.getOrDefault(false)
    }

    fun chooseMiuix(enabled: Boolean) {
        if (miuix == enabled) return
        if (!enabled) saveGlass(glass)
        state.chooseSkin(if (!enabled) Skin.Material else if (rememberedGlass) Skin.Glass else Skin.Miuix)
    }

    fun chooseGlass(enabled: Boolean) {
        if (!miuix) return
        state.chooseSkin(if (enabled) Skin.Glass else Skin.Miuix)
        saveGlass(enabled)
    }

    fun chooseFloating(enabled: Boolean) {
        state.chooseBar(if (enabled) NavigationStyle.Floating else NavigationStyle.Fixed)
    }
}

internal val LocalPhoneAppearance = staticCompositionLocalOf<PhoneAppearance?> { null }
