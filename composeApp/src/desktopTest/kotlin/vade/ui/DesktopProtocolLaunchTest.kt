package vade.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import vade.ui.DesktopProtocolLaunch.Hint
import vade.ui.DesktopProtocolLaunch.Ordinary
import vade.ui.DesktopProtocolLaunch.Reject

class DesktopProtocolLaunchTest {
    private val marker = "--vade-open"
    private val session = "vade://session/S_3-4"
    private val about = "vade://settings/about"

    private fun classify(vararg argv: String) = desktopProtocolLaunch(arrayOf(*argv))

    @Test fun offlinePackageProbeHasNoExternalInput() = verifyDesktopProtocolEnvelope()

    @Test fun ordinaryLaunchAndExistingCliRemainIndependent() {
        assertEquals(Ordinary, classify())
        assertEquals(Ordinary, classify("--verify-install"))
        assertEquals(Ordinary, classify("--dark", "--panel=open", "--dest=me", "--size=800x600"))
        assertEquals(Ordinary, classify("--module-link=vade://module/com.example.echo/home"))
        assertEquals(Ordinary, classify(session))
    }

    @Test fun onlyOneNamedSessionOrSupportedSettingsHint() {
        for (uri in listOf(session, "vade://session/" + "x".repeat(128),
            about, "vade://settings/appearance")) {
            assertEquals(Hint, classify(marker, uri))
        }
    }

    @Test fun markerCannotBeCombinedWithStartupFlagsOrAnExtraTarget() {
        assertEquals(Reject, classify(marker))
        assertEquals(Reject, classify(session, marker))
        for (other in listOf(marker, "--verify-install", "--demo", "--gallery", "--dark",
            "--module-link=$session", "--panel=open", "--size=800x600", "", about)) {
            assertEquals(Reject, classify(marker, session, other))
            assertEquals(Reject, classify(other, marker, session))
        }
        assertEquals(Reject, classify("--VADE-OPEN", session))
        assertEquals(Reject, classify(" $marker", session))
        assertEquals(Reject, classify("$marker=$session"))
    }

    @Test fun noCredentialOrWriteHintsNormalizationOrUnsupportedDestinations() {
        for (bad in listOf("", "--demo", " $session", "$session ", "$session\n",
            "$session?", "$session#fragment", "$session%20", "$session/other",
            "VADE://session/s", "vade://session/" + "s".repeat(129), "vade://session/.",
            "vade://settings/models", "vade://settings/devices", "vade://settings/admin",
            "vade://module/com.example.echo/home", "vade://bind", "vade://pair",
            "vade://install/item", "vade://approval/accept", "https://example.invalid/")) {
            assertEquals(Reject, classify(marker, bad))
        }
    }
}
