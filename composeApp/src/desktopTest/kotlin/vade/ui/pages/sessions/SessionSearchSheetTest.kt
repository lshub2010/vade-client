package vade.ui.pages.sessions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import vade.ui.protocol.*
import kotlin.test.*
import vade.ui.data.VadeErrorCategory
import vade.ui.fitWindowToDesktop
import vade.ui.search.*

class SessionSearchSheetTest {
    private val rows = listOf(SessionItem("a", "Alpha"), SessionItem("b", "Beta", preview = "alpha"))
        .associateBy { it.id }

    private fun remote(block: suspend () -> SearchPage) = object : RemoteSearch {
        override suspend fun search(query: String, limit: Int, offset: Int): SearchPage {
            assertEquals("alpha", query)
            assertEquals(0, offset)
            return block()
        }
    }

    @Test fun restrictToCurrentRowsAndPreserveTotal() = runBlocking {
        val local = sessionMatches("alpha", rows, null, "本地")
        assertEquals(listOf("a", "b"), local.hits.map { it.session.id })
        val found = sessionMatches(" alpha ", rows.filterKeys { it == "b" },
            remote { SearchPage(local.hits, 2, SearchScope.CrossSession) }, "本地")
        assertEquals(listOf("b"), found.hits.map { it.session.id })
        assertTrue("1 / 2" in found.scope)
    }

    @Test fun distinguishUnsupportedFromFailureAndNeverRenderRawErrors() = runBlocking {
        for (code in listOf("-32601", "UNAVAILABLE")) {
            val page = sessionMatches("alpha", rows, remote {
                throw RemoteSearchException(VadeErrorCategory.Retryable, code, "sensitive text")
            }, "本地")
            assertEquals(code == "UNAVAILABLE", page.retry)
            assertFalse("sensitive" in page.scope)
            assertTrue("本地" in page.scope)
            assertEquals(2, page.hits.size)
        }
    }

    @Test fun cancellationIsNotAnEmptyResult() {
        assertFailsWith<CancellationException> {
            runBlocking { sessionMatches("alpha", rows, remote { throw CancellationException() }, "本地") }
        }
    }

    @Test fun connectedSearchRoundTripsTheActualCodecAndHonoursTheOpenCatalogue() = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(factory)
        try {
            client.connect()
            assertTrue(client.awaitConnected(5_000))
            val transport = factory.transports.single()
            val waiting = async { sessionMatches("alpha", rows, RemoteSearchReal(client), "本地") }
            val frame = transport.awaitSent()
            val (method, params) = requestOf(frame)
            assertEquals("session/search", method)
            assertTrue("alpha" in params)
            transport.push(responseFrame(idOf(frame), """
                {"results":[
                  {"session_id":"b","title":"Beta","updated_at":1700000000000,"matched_in":"body",
                   "message_id":"m1","snippet":"alpha in a message","snippet_offset":42,"archived":true},
                  {"session_id":"gone","title":"alpha","updated_at":1700000000000,"matched_in":"title",
                   "message_id":null,"snippet":null,"snippet_offset":null,"archived":false}
                ],"total":2}""".trimIndent()))
            val result = waiting.await()
            assertEquals("b", result.hits.single().session.id)
            assertEquals("alpha in a message", result.hits.single().snippet)
            assertTrue(result.hits.single().archived)
            assertTrue("1 / 2" in result.scope)
        } finally {
            client.close()
        }
    }

    @Test fun fitsDesktopWithoutForcingPhoneSizedWindows() {
        assertEquals(1280 to 840, fitWindowToDesktop(1920, 1080))
        val (w, h) = fitWindowToDesktop(800, 600)
        assertTrue(w in 1..800 && h in 1..600)
    }
}
