package vade.ui.ds.theme

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import vade.ui.pages.profile.PreferenceBackend
import vade.ui.pages.profile.VadeThemeMode

enum class Skin(val id: String, val label: String) {
    Material("material", "Material"), Miuix("miuix", "Miuix"), Glass("glass", "玻璃"),
}

enum class NavigationStyle(val id: String, val label: String) {
    Fixed("fixed", "固定"), Floating("floating", "悬浮"), FloatingBlur("floating+blur", "悬浮模糊"),
}

private val VadeThemeMode.id: String get() = when (this) {
    VadeThemeMode.FollowSystem -> "system"
    VadeThemeMode.Light -> "light"
    VadeThemeMode.Dark -> "dark"
}

/**
 * FR-8.14–19: keep orthogonal choices above the theme, not in a page or a session.
 * Never write on startup. Android keeps the shipped keys and spelling for rollback.
 * The backend is the local platform preference store; no workspace or network dependency.
 */
@Stable
class AppearanceState(
    private val backend: PreferenceBackend,
    private val mobile: Boolean = false,
) {
    private val prefix = if (mobile) "android." else "vade.appearance."
    private fun read(key: String) = runCatching { backend.read(prefix + key) }.getOrNull()

    var skin by mutableStateOf(read("skin").let { id -> Skin.entries.find { it.id == id } ?: Skin.Glass })
        private set
    var bar by mutableStateOf(read("barStyle").let { id ->
        val canonical = if (mobile && id == "floatingBlur") NavigationStyle.FloatingBlur.id else id
        NavigationStyle.entries.find { it.id == canonical } ?: NavigationStyle.FloatingBlur
    })
        private set
    var theme by mutableStateOf(read("theme").let { id ->
        VadeThemeMode.entries.find { it.id == id } ?: VadeThemeMode.FollowSystem
    })
        private set

    private var unsaved by mutableStateOf(emptySet<String>())
    val temporary: Boolean get() = unsaved.isNotEmpty()

    private fun persist(key: String, value: String) {
        val saved = runCatching {
            backend.write(prefix + key, value)
            read(key) == value
        }.getOrDefault(false)
        unsaved = if (saved) unsaved - key else unsaved + key
    }

    fun chooseSkin(value: Skin) {
        skin = value
        persist("skin", value.id)
    }

    fun chooseBar(value: NavigationStyle) {
        bar = value
        persist("barStyle", if (mobile && value == NavigationStyle.FloatingBlur) "floatingBlur" else value.id)
    }

    fun chooseTheme(value: VadeThemeMode) {
        theme = value
        persist("theme", value.id)
    }

    fun dark(systemDark: Boolean): Boolean = when (theme) {
        VadeThemeMode.FollowSystem -> systemDark
        VadeThemeMode.Light -> false
        VadeThemeMode.Dark -> true
    }
}

val LocalAppearance = staticCompositionLocalOf<AppearanceState?> { null }
