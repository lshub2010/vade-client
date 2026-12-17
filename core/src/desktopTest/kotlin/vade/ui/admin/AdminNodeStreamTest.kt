package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.*
import kotlinx.coroutines.*

class AdminNodeStreamTest {
    private val headers = headersOf(HttpHeaders.ContentType, "text/event-stream; charset=utf-8")

    @Test fun idlessResyncIsNeverDeduplicatedAndOnlyNodesInvalidate() = runBlocking {
        val frames = listOf(
            ": ping", "id: 5\ndata: {\"type\":\"node.upsert\",\"enabled\":true}",
            "data: {\"type\":\"resync\",\"cursor\":5}",
            "id: 6\ndata: {\"type\":\"edge.state\"}",
            "data: {\"type\":\"resync\",\"cursor\":5}",
            "id: 7\ndata: {\"type\":\"approval.pending\"}",
            "id: 8\ndata: {\"type\":\"node.remove\"}",
        ).joinToString("\n\n", postfix = "\n\n")
        var changes = 0
        consumeNodeChanges(ByteReadChannel(frames.encodeToByteArray())) { changes++ }
        assertEquals(4, changes)
        assertFailsWith<java.io.EOFException> {
            consumeNodeChanges(ByteReadChannel("data: {\"type\":\"node.remove\"}".encodeToByteArray())) { changes++ }
        }
        assertEquals(4, changes) // partial frame must not apply
    }

    @Test fun malformedOrUnboundedDataCannotBeApplied() = runBlocking {
        for (value in listOf("[]", "invalid", "{}", " ".repeat(70_000) + "{\"type\":\"node.upsert\"}")) {
            val frame = "data: $value\n\n"
            var changes = 0
            assertFails { consumeNodeChanges(ByteReadChannel(frame.encodeToByteArray())) { changes++ } }
            assertEquals(0, changes)
        }
    }

    @Test fun staleOwnerCancelsAQuietConnectionWithoutReplaying() = runBlocking {
        var requests = 0
        var current = true
        val body = ByteChannel()
        val stream = HttpClient(MockEngine { request ->
            requests++
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/admin/api/stream", request.url.encodedPath)
            assertTrue(request.url.parameters.isEmpty())
            assertEquals("text/event-stream", request.headers[HttpHeaders.Accept])
            assertEquals("Bearer acc_fixture", request.headers[HttpHeaders.Authorization])
            respond(body, headers = headers)
        })
        val business = HttpClient(MockEngine { error("stream must use its dedicated client") })
        val paired = AdminClient("https://operator.example", { "acc_fixture" }, business,
            resolveForRequest = { "acc_fixture" }, streamHttp = stream)
        try {
            val end = withTimeout(3000) {
                paired.observeNodes({ current }, { current = false }, { fail("unexpected read-back") })
            }
            assertEquals(NodeStreamEnd.STALE, end)
            assertEquals(1, requests)
        } finally {
            body.cancel(CancellationException("done"))
            paired.close()
        }
    }

    @Test fun staticBearerAndAnUnauthorizedStreamNeverBecomeLive() = runBlocking {
        var requests = 0
        val stream = HttpClient(MockEngine {
            requests++
            respond("{}", HttpStatusCode.Unauthorized)
        })
        val regular = HttpClient(MockEngine { error("stream must not retry through business channel") })
        val anonymous = AdminClient("https://operator.example", { "acc_fixture" }, regular, streamHttp = stream)
        val paired = AdminClient("https://operator.example", { "acc_fixture" }, regular,
            resolveForRequest = { "acc_fixture" }, streamHttp = stream)
        try {
            assertNull(anonymous.nodeAccess)
            assertEquals(NodeStreamEnd.UNAVAILABLE, anonymous.observeNodes({ true }, { fail() }, { fail() }))
            assertEquals(0, requests)
            assertEquals(NodeStreamEnd.REJECTED, paired.observeNodes({ true }, { fail() }, { fail() }))
            assertEquals(1, requests)
        } finally { paired.close() }
    }
}
