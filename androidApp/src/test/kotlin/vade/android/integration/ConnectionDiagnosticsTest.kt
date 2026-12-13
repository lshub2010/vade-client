package vade.android.integration

import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test
import vade.ui.data.RealSessionState

class ConnectionDiagnosticsTest {
    @Test fun transportLabelNeverInfersNoiseFromTlsOrAnInactiveDevice() {
        assertEquals(TransportMark.Offline, transportMark(false,true,true,true))
        assertEquals(TransportMark.Noise, transportMark(true,true,false,false))
        assertEquals(TransportMark.Tls, transportMark(true,false,true,true))
        assertEquals(TransportMark.Unverified, transportMark(true,false,true,false))
        assertEquals(TransportMark.Plain, transportMark(true,false,false,true))
    }

    @Test fun diagnosticZipUsesAClosedVocabularyAndBoundedEventWindow() {
        val events = ConnectionHistory()
        repeat(150) { events.record(RealSessionState.Connecting, it.toLong()) }
        assertEquals(100, events.snapshot().size)
        val zip = diagnosticZip(9, "1.0-mytoken-key-password", 31, TransportMark.Noise, events.snapshot())
        assertTrue(zip.size < 5 * 1024 * 1024)
        val files = mutableMapOf<String, String>()
        ZipInputStream(zip.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                files[entry.name] = input.readBytes().decodeToString()
            }
        }
        assertEquals(setOf("app.txt", "connections.csv"), files.keys)
        assertFalse(Regex("token|key|password", RegexOption.IGNORE_CASE).containsMatchIn(files.toString()))
        assertTrue(files.getValue("connections.csv").lines()[1].startsWith("50,"))
        events.clear()
        assertTrue(events.snapshot().isEmpty())
    }
}
