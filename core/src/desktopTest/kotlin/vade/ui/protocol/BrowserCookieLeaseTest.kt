package vade.ui.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class BrowserCookieLeaseTest {
    @Test fun aTabNeverAdoptsAReplacementLogin() {
        var cookie: String? = "first-session-proof"
        val first = BrowserCookieLease { cookie }
        assertNull(first.proof())
        first.bind()
        assertEquals(cookie, first.proof())
        assertFalse(first.toString().contains("first-session-proof"))
        cookie = null
        assertNull(first.proof())
        cookie = "next-session-proof"
        first.bind()
        assertNull(first.proof())
        val second = BrowserCookieLease { cookie }
        second.bind()
        assertEquals(cookie, second.proof())
        first.retire()
        assertEquals(cookie, second.proof())
        second.retire()
        second.bind()
        assertNull(second.proof())
    }

    @Test fun aMissingCompanionCannotBeSuppliedBySomeLaterTab() {
        for (missing in listOf(null, "", " ")) {
            var cookie: String? = missing
            val lease = BrowserCookieLease { cookie }
            lease.bind()
            assertNull(lease.proof())
            cookie = "unrelated"
            lease.bind()
            assertNull(lease.proof())
        }
    }
}
