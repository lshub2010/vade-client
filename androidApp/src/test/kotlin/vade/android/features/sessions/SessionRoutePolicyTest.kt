package vade.android.features.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionRoutePolicyTest {
    @Test
    fun sessionIsOnlyRestoredForItsOwnEndpoint() {
        assertEquals("known", visibleSessionId("known", "wss://one.test", "wss://one.test"))
        assertNull(visibleSessionId("known", "wss://one.test", "wss://other.test"))
        assertNull(visibleSessionId("known", null, null))
        assertNull(visibleSessionId("known", "wss://one.test", null))
        assertNull(visibleSessionId("", "wss://one.test", "wss://one.test"))
    }

    @Test
    fun archiveCannotRepeatAnOldPage() {
        assertEquals(50, advancingSessionCursor(null, 50))
        assertEquals(100, advancingSessionCursor(50, 100))
        assertNull(advancingSessionCursor(50, 50))
        assertNull(advancingSessionCursor(50, 0))
        assertNull(advancingSessionCursor(50, null))
    }
}
