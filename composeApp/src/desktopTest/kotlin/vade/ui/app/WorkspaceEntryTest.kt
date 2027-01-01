package vade.ui.app

import androidx.compose.ui.unit.dp
import kotlin.test.*
import vade.ui.data.PairingRuntimeState
import vade.ui.data.StoredPairing
import vade.ui.protocol.TlsTrustMode

class WorkspaceEntryTest {
    @Test
    fun adminNavigationIsSeparateHttpsAndNeverAnApiOrCredentialUrl() {
        val origin = EntryEndpoint("example.test", 8443, true)
        assertEquals("https://example.test:8444", externalAdminAddress("https://example.test:8444/", origin))
        assertEquals("https://other.test:443", externalAdminAddress("https://other.test:443", origin))
        listOf("https://EXAMPLE.test:8443", "http://127.0.0.1:8444", "example.test:8444",
            "https://x@example.test:8444", "https://example.test:8444/admin/api/login",
            "https://example.test:8444/?token=fixture", "https://example.test:8444/#/login"
        ).forEach { assertNull(externalAdminAddress(it, origin)) }
    }

    private val origin = EntryEndpoint("core.example", 8443, true)
    private val saved = StoredPairing(origin.host, origin.port, origin.tls, TlsTrustMode.SystemChain, "test-pairing")

    @Test fun firstRunNormalizesTlsButDoesNotAcceptAnOriginChange() {
        assertEquals(origin, parseEntryEndpoint(" Core.Example "))
        assertEquals(origin, parseEntryEndpoint("https://core.example:8443", origin))
        assertNull(parseEntryEndpoint("https://core.example:443", origin))
        assertNull(parseEntryEndpoint("https://other.example:8443", origin))
        for (invalid in listOf(
            "", "http://core.example:8443", "https://core.example:0", "https://core.example:65536",
            "https://me@core.example:8443", "core.example/path", "core.example#fragment", "core.example?key",
        )) assertNull(parseEntryEndpoint(invalid), invalid)
        assertEquals(EntryEndpoint("localhost", 8080, false), parseEntryEndpoint("http://localhost:8080"))
    }

    @Test fun restoreRequiresSameOriginAndSystemCertificateChecks() {
        assertTrue(canRestoreEntry(saved, null))
        assertTrue(canRestoreEntry(saved, origin))
        assertFalse(canRestoreEntry(saved.copy(port = 443), origin))
        assertFalse(canRestoreEntry(saved.copy(host = "old.example"), origin))
        assertFalse(canRestoreEntry(saved.copy(tls = false), null))
        assertFalse(canRestoreEntry(saved.copy(trustMode = TlsTrustMode.InsecureConfirmed), null))
    }

    @Test fun initialRecoveryAndRevocationGiveDifferentActions() {
        val fresh = PairingRuntimeState.Unpaired()
        assertNull(connectionNotice(fresh))
        val kept = assertNotNull(connectionNotice(fresh.copy(storedCredentialKept = true)))
        val rejected = assertNotNull(connectionNotice(fresh.copy(credentialRejected = true)))
        val disconnected = assertNotNull(connectionNotice(fresh.copy(disconnected = true)))
        assertTrue("重试" in kept)
        assertTrue("新码" in rejected)
        assertTrue("已断开" in disconnected)
    }

    @Test fun narrowAndWideScreensKeepAnOperableConversation() {
        assertTrue(workspaceLayoutFor(375.dp).showsBottomBar)
        assertFalse(workspaceLayoutFor(800.dp).twoPane)
        assertFalse(workspaceLayoutFor(839.dp).twoPane)
        assertFalse(workspaceLayoutFor(959.dp, 660.dp, desktop = true).twoPane)
        assertFalse(workspaceLayoutFor(1280.dp, 639.dp, desktop = true).twoPane)
        assertTrue(workspaceLayoutFor(960.dp, 640.dp, desktop = true).twoPane)
        for (width in listOf(840, 1080, 1199, 1200, 1366, 1920)) {
            val layout = workspaceLayoutFor(width.dp)
            assertTrue(layout.twoPane)
            assertEquals(width >= 1200, layout.hasRightPanel)
            assertTrue(width.dp - layout.railWidth - layout.listWidth - layout.panelWidth - 2.dp >= 440.dp)
        }
    }

    @Test fun rightPanelChoicesSurviveAnotherInstanceAndNeverSqueezeChat() {
        val storage = vade.ui.pages.profile.InMemoryPreferenceBackend()
        WorkspacePanelPrefs(storage).also { it.togglePreview(); it.resize(PanelWidth.Wide) }
        val saved = WorkspacePanelPrefs(storage)
        assertEquals(PanelWidth.Wide, saved.width)
        assertFalse(saved.showPreview)
        val wide = workspaceLayoutFor(1200.dp, 800.dp, true, saved.width)
        assertTrue(wide.hasRightPanel)
        assertTrue(1200.dp - wide.panelWidth - wide.listWidth - wide.railWidth - 2.dp >= 440.dp)
    }

    @Test fun commandOpenedFromSettingsNavigatesToTheRequestedSession() {
        val state = AppNavState(initialTab = 3)
        state.openSession("opened")
        assertEquals(0, state.selectedTab)
        assertTrue(state.detailOpen)
        assertEquals("opened", state.selectedItemId)
    }
}
