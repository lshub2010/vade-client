package vade.ui.pages.real

import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import vade.ui.app.EntryEndpoint
import vade.ui.chat.ChatState
import vade.ui.chat.ChatRole
import vade.ui.chat.DraftStore
import vade.ui.data.*
import vade.ui.protocol.*

/** Real Ktor browser-session credentials on JVM. This is not a browser/JS CSRF test. */
class LiveBrowserPeerTest {
    @org.junit.Test(timeout = 90_000)
    fun twoPairedClientsRetainTheSameReadOnlyTranscriptAfterExplicitClose() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT for an owned isolated Core", python != null && root != null)
        runBlocking {
            val server = ProcessBuilder(python, "-B", "../tools/live-client-fixture.py", root)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val peers = mutableListOf<Pair<RealSessionSource, VadeTransportFactory>>()
            val chats = mutableListOf<ChatState>()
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
                    val observer = pair()
                    assertNotSame(author.client, observer.client)
                    val authorWire = assertNotNull(author.client)
                    val id = author.createSession()
                    fun chat(source: RealSessionSource) =
                        ChatState(id, turns = RealChatTurnGateway(source), drafts = DraftStore()).also(chats::add)
                    val a = chat(author)
                    val b = chat(observer)
                    val localEvents = launch(start = CoroutineStart.UNDISPATCHED) { a.collectLiveEvents() }
                    val events = launch(start = CoroutineStart.UNDISPATCHED) { b.collectLiveEvents() }
                    try {
                        assertTrue(a.loadHistory())
                        assertTrue(b.loadHistory())
                        val text = "同一会话 · retained 🧭"
                        a.updateDraft(text)
                        val started = System.nanoTime()
                        assertNotNull(a.submit())
                        // The model is still blocked. No fresh attach, HTTP fetch or model
                        // token can make this pass instead of the second sink's live event.
                        withTimeout(5_000) {
                            while (b.messages.none { it.role == ChatRole.User && it.bodyText == text }) delay(5)
                        }
                        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                        println("AC-10 submit to peer ChatState before model release: $elapsed ms")
                        assertEquals(1, b.messages.count { it.bodyText == text })
                        assertTrue(b.messages.none { it.role == ChatRole.Assistant })
                        assertEquals(1, a.messages.count { it.bodyText == text })
                        assertNull(b.messages.single { it.bodyText == text }.clientMsgId)
                        assertEquals(0, b.queue.size)
                        val busy = assertFailsWith<VadeException> { authorWire.sessionClose(SessionCloseParams(id)) }
                        assertEquals(VadeErrorCodes.INVALID_ARGUMENT, busy.code)
                        assertEquals("turn_active", busy.reason)
                        server.outputStream.write("release\n".encodeToByteArray())
                        server.outputStream.flush()
                        withTimeout(12_000) {
                            do {
                                assertTrue(a.loadHistory())
                                if (!a.canCloseSession) delay(60)
                            } while (!a.canCloseSession)
                        }
                        assertEquals(1, a.messages.count { it.bodyText == text })
                        assertTrue(a.confirmSessionClose(), a.closeNotice)
                        assertTrue(a.sessionClosed)
                        withTimeout(6_000) { while (!b.sessionClosed) delay(10) }
                        assertFalse(b.canSend)
                        assertTrue(b.loadHistory())
                        assertTrue(b.sessionClosed)
                        assertEquals(1, b.messages.count { it.bodyText == text })
                        assertTrue(authorWire.sessionArchive(SessionArchiveParams(id, true)).ok)
                        assertTrue(authorWire.sessionArchive(SessionArchiveParams(id, false)).ok)
                        assertEquals("closed", authorWire.sessionList(SessionListParams()).sessions.single { it.sessionId == id }.state)
                    } finally {
                        events.cancelAndJoin()
                        localEvents.cancelAndJoin()
                    }
                }
            } finally {
                chats.forEach { it.dispose() }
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
