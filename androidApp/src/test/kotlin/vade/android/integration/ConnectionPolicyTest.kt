package vade.android.integration

import org.junit.Assert.*
import org.junit.Test
import vade.ui.admin.AdminResult
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminAck
import kotlinx.coroutines.runBlocking

class ConnectionPolicyTest {
    @Test fun explicitEndpointOnly() {
        val parsed = checkNotNull(pairingInput(" Core.Local ", " 8443 ", true))
        assertEquals("real", parsed.source)
        assertEquals("core.local", parsed.host)
        assertEquals("8443", parsed.port)
        assertNull(parsed.pairCode)
        assertTrue(parsed.tls)
        assertEquals("[::1]", pairingInput("[::1]", "443", true)?.host)
        for (host in listOf("", "https://a", "a:80", "u@host", "a/b", "a#x", "a?b", "a b")) {
            assertNull(host, pairingInput(host, "443", true))
        }
        for (port in listOf("", "0", "65536", "1.5", "-1", "+443", "80/")) {
            assertNull(port, pairingInput("localhost", port, false))
        }
    }

    @Test fun cleartextRestricted() {
        assertTrue(cleartextAllowed("127.0.0.1"))
        assertTrue(cleartextAllowed("localhost"))
        assertFalse(cleartextAllowed("10.0.2.2"))
        assertTrue(cleartextAllowed("10.0.2.2", debug = true))
        assertTrue(cleartextAllowed("10.0.3.2", debug = true))
        assertFalse(cleartextAllowed("core.local"))
        assertFalse(cleartextAllowed("core.local", debug = true))
        assertFalse(cleartextAllowed("192.168.1.1"))
        assertFalse(cleartextAllowed("core.local.example.org"))
    }

    @Test fun unsafeStoredCredentialsFailBeforeAnyClientIsConstructed() {
        val stale = vade.ui.protocol.VadeClientConfig("remote.example", 443, tls = true,
            allowInsecureTls = true)
        for (config in listOf(stale, stale.copy(host = "localhost"),
            stale.copy(host = "core.local", tls = false, allowInsecureTls = false),
            stale.copy(host = "10.0.2.2", tls = false, allowInsecureTls = false))) {
            assertThrows(StoredTransportBlocked::class.java) { verifiedRestore(config, debug = false) }
        }
    }

    @Test fun rebindingDoesNotReplayOrPublishOldResponses() = runBlocking {
        var attempts = 0
        val unavailable = CurrentAdmin { null }
        lateinit var bound: AdminApi
        bound = object : AdminApi by unavailable {
            override val writable = true
            override suspend fun promoteMemory(id: String): AdminResult<AdminAck> {
                attempts++
                bound = unavailable
                return AdminResult.Ok(AdminAck(ok = true))
            }
        }
        val route = CurrentAdmin { bound }
        assertTrue(route.writable)
        assertSame(AdminResult.Unauthorized, route.promoteMemory("one"))
        assertFalse(route.writable)
        assertEquals(1, attempts)
    }

    @Test fun noAdminMeansNoWrites() = runBlocking {
        val admin = CurrentAdmin { null }
        assertFalse(admin.writable)
        assertSame(AdminResult.Unauthorized, admin.approveSkill("demo", 1))
        assertSame(AdminResult.Unauthorized, admin.listMemory())
    }
}
