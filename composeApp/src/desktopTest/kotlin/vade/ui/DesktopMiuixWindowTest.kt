package vade.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import top.yukonga.miuix.kmp.window.MiuixWindowBackgroundType

class DesktopMiuixWindowTest {
    @Test
    fun nativeAcrylicOnlyWhenSupportedAndAllowed() {
        assertEquals(MiuixWindowBackgroundType.Acrylic, desktopWindowBackground(true, false, false))
    }

    @Test
    fun nativeOpaqueFallbackForOptOutHighContrastUnknownOrUnsupported() {
        listOf(
            desktopWindowBackground(true, true, false),
            desktopWindowBackground(true, false, true),
            desktopWindowBackground(true, false, null),
            desktopWindowBackground(false, false, false),
        ).forEach { assertEquals(MiuixWindowBackgroundType.None, it) }
    }
}
