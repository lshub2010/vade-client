package vade.ui.app

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import vade.ui.data.PairingRuntimeState
import vade.ui.data.RealSessionState
import vade.ui.protocol.*

class WorkspaceProtectionTest {
    private val target = EntryEndpoint("core.example", 8443, true)

    @Test fun noiseRequiresAConfirmedDeviceHandshakeNotAnAdminRegistration() {
        val noise = dataProtection("device_key", target, verifiedTls = false, verifiedNoise = true)
        val browser = dataProtection("browser_session", target, verifiedTls = true)
        assertTrue("端到端加密" in noise.label && "Noise" in noise.detail)
        assertTrue("仅 TLS" in browser.label && "端到端加密" !in browser.label)
        assertNotEquals(noise.tone, browser.tone)
        for (mark in listOf(noise, browser, WorkspaceProtection.Unverified, WorkspaceProtection.Local)) {
            assertTrue("不含静态存储" in mark.detail)
            assertFalse("只读" in mark.label + mark.detail) // D100: no permission inference
        }
        for (mode in listOf("device_key", "module_key", "browser_session ", "DEVICE_KEY", null)) {
            assertEquals(WorkspaceProtection.Unknown, dataProtection(mode, target, verifiedTls = true))
        }
        assertEquals(WorkspaceProtection.Unknown, dataProtection("browser_session", target, true, true))
    }

    @Test fun previewAndActiveLoopbackNeverImplyTls() {
        assertTrue("仅 TLS" in target.pairingHint())
        for (host in listOf("localhost", "127.0.0.1", "[::1]")) {
            val clear = assertNotNull(parseEntryEndpoint("http://$host:8443"))
            assertTrue("无 TLS" in clear.pairingHint() && "明文" in clear.pairingHint())
            assertEquals(WorkspaceProtection.Local, dataProtection("browser_session", clear, true))
            assertEquals(WorkspaceProtection.Browser, dataProtection("browser_session", clear.copy(tls = true), true))
        }
        assertFalse("本机" in target.copy(tls = false).pairingHint())
        assertEquals(WorkspaceProtection.Unknown, dataProtection("browser_session", target.copy(tls = false), false))
        assertEquals(WorkspaceProtection.Unverified, dataProtection("browser_session", target, false))
    }

    @Test fun restoredKtorPairUsesBrowserScopeOnlyWhileTheSameEndpointIsConnected() = runBlocking {
        val config = VadeClientConfig(target.host, target.port, tls = true)
        val factory = KtorTransportFactory(config)
        val paired = PairingRuntimeState.Paired(factory, target.host, target.port, tls = true)
        val connected = RealSessionState.Connected
        try {
            assertEquals(WorkspaceProtection.Browser, currentWorkspaceProtection(paired, config, connected))
            for (link in listOf(RealSessionState.Disconnected, RealSessionState.Connecting, RealSessionState.Reconnecting(1, 50))) {
                assertEquals(WorkspaceProtection.Offline, currentWorkspaceProtection(paired, config, link))
            }
            for (other in listOf(config.copy(host = "new.example"), config.copy(port = 1234),
                config.copy(tls = false), config.copy(allowInsecureTls = true))) {
                assertEquals(WorkspaceProtection.Unknown, currentWorkspaceProtection(paired, other, connected))
            }
            val unknown = object : VadeTransportFactory {
                override val sessionCookie: String? get() = error("never read credentials")
                override suspend fun connect(): VadeTransport = error("never dial")
            }
            assertEquals(WorkspaceProtection.Unknown, currentWorkspaceProtection(paired.copy(factory = unknown), config, connected))
        } finally { factory.dispose() }
        assertEquals(WorkspaceProtection.Offline, currentWorkspaceProtection(paired, config, connected))
    }
}
