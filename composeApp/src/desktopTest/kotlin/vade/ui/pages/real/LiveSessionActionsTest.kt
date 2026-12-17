package vade.ui.pages.real

import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import vade.ui.app.EntryEndpoint
import vade.ui.data.*
import vade.ui.meta.SessionMenuItem
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.SessionListParams
import vade.ui.protocol.VadeClientConfig
import vade.ui.protocol.VadeTransportFactory

/** Real loopback Core, two ephemeral JVM browser pairings. Not a Web/Wasm or TLS acceptance test. */
class LiveSessionActionsTest {
    @org.junit.Test(timeout = 90_000)
    fun onlyTheScratchTranscriptIsMutatedAndEachWriteIsReadBackFromAnotherPairing() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Needs an isolated Core test checkout", python != null && root != null)
        runBlocking {
            val server = ProcessBuilder(python, "-B", "../tools/live-client-fixture.py", root)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val peers = mutableListOf<Pair<RealSessionSource, VadeTransportFactory>>()
            try {
                val pipe = server.inputStream.bufferedReader()
                val port = pipe.lineSequence().first { it.startsWith("READY ") }.substringAfter(" ").toInt()
                val target = EntryEndpoint("127.0.0.1", port, tls = false)
                suspend fun pair(): RealSessionSource {
                    val accepted = assertIs<PairingAttempt.Connected>(firstRunPairingAttempt(target.raw(), pipe.readLine()))
                    val source = RealSessionSource(VadeClientConfig(target.host, target.port), accepted.factory)
                    peers += source to accepted.factory
                    source.connect()
                    source.state.first { it is RealSessionState.Connected }
                    return source
                }
                withTimeout(50_000) {
                    val author = pair()
                    val observer = assertNotNull(pair().client)
                    val source = RealSessionsSource(RealCoreLink(author))
                    val id = assertNotNull(source.createAndResolve())
                    suspend fun observed(archive: Boolean = false) =
                        observer.sessionList(SessionListParams(archived = archive)).sessions.singleOrNull { it.sessionId == id }
                    val deleted = mutableListOf<String>()
                    suspend fun apply(action: SessionMenuItem) {
                        val row = assertIs<SessionsState.Loaded>(source.catalog.value)
                            .groups.flatMap { it.sessions }.single { it.id == id }
                        val edit = assertNotNull(source.edit(row))
                        if (action == SessionMenuItem.Rename) edit.meta.onMenuItem(id, action)
                        if (action == SessionMenuItem.Delete) edit.meta.requestDelete(id)
                        assertTrue(source.commit(edit, action, "临时会话🌊", { true }) { deleted += it }, edit.error)
                    }
                    apply(SessionMenuItem.Rename)
                    assertEquals("临时会话🌊", observed()?.title)
                    apply(SessionMenuItem.TogglePin)
                    assertNotNull(observed()?.pinnedAt)
                    apply(SessionMenuItem.ToggleArchive)
                    assertNull(observed())
                    assertNotNull(observed(true))
                    source.loadArchive()
                    assertIs<SessionsState.Loaded>(source.archive.value)
                    apply(SessionMenuItem.ToggleArchive)
                    assertNotNull(observed())
                    apply(SessionMenuItem.Delete)
                    assertEquals(listOf(id), deleted)
                    assertNull(observed())
                    assertNull(observed(true))
                    assertNull(author.client?.attachedSession)
                }
            } finally {
                peers.forEach { (session, factory) ->
                    session.disconnect()
                    try { factory.revokeSession() } finally { factory.dispose() }
                }
                server.outputStream.close()
                if (!server.waitFor(10, TimeUnit.SECONDS)) server.destroy()
            }
        }
    }
}
