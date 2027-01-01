package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import vade.ui.pages.memory.MemoryQuery as UiQuery
import vade.ui.pages.memory.MemoryState
import vade.ui.pages.memory.MemoryStatus
import vade.ui.pages.real.RealMemorySource
import vade.ui.pages.real.toUiItem
import vade.ui.protocol.VadeException

class MemoryInspectionTest {
    private val base = "/admin/api/memory"
    private val item = """{"id":"m-1","text":"Reviewed","layer":"global","status":"staging","namespace":"user:default","created_at":1700000000,"supersedes":["older"]}"""
    private val chain = """[{"id":"older","status":"superseded","created_at":1600000000}]"""
    private fun detail(row: String = item) = row.dropLast(1) + ""","chain":$chain}"""
    private fun page(row: String = item, cursor: String? = null) =
        """{"items":[$row],"next_cursor":${cursor?.let { "\"$it\"" } ?: "null"}}"""
    private fun client(engine: MockEngine) = AdminClient("https://fixture.invalid", { "fixture" },
        HttpClient(engine), resolveForRequest = { "fixture" })

    @Test fun dateRangeIsInclusiveInUtcAndNeverSilentlyWidensABadFilter() {
        val epoch = checkNotNull(MemoryDateRange.parse("1970-01-01", "1970-01-01"))
        assertEquals(0L, epoch.start)
        assertEquals(86_399L, epoch.end)
        val leap = checkNotNull(MemoryDateRange.parse("2024-02-29", "2024-03-01"))
        assertEquals(172_799L, leap.end!! - leap.start!!)
        assertNull(checkNotNull(MemoryDateRange.parse("", "2024-10-10")).start)
        assertNull(checkNotNull(MemoryDateRange.parse("2024-10-10", "")).end)
        assertNull(MemoryDateRange.parse("", ""))
        assertNull(MemoryDateRange.parse("2024-12-31", "2024-12-30"))
        assertNull(MemoryDateRange.parse("2025-02-29", ""))
        assertNull(MemoryDateRange.parse("2024-03-12T12:00:00Z", ""))
    }

    @Test fun inspectionOnlyUsesTheSignedOwnerAndTheRequestedRecord() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("Bearer fixture", request.headers[HttpHeaders.Authorization])
            assertEquals(HttpMethod.Get, request.method)
            when (request.url.encodedPath) {
                "$base/stats" -> respond("""{"global_count":10,"global_limit":10,"archived_count":3,"staging_count":2,"evolve":{"label":"not-for-display"}}""")
                "$base/m-1" -> respond(detail())
                "$base/m-2" -> respond(detail())
                "$base/m-3" -> respond(detail(item.replace("m-1", "m-3")).replace("superseded", "unknown"))
                else -> error("unreviewed route")
            }
        }
        val client = client(engine)
        val old = AdminClient("https://fixture.invalid", { "static" }, HttpClient(MockEngine { error("unused") }))
        try {
            assertNull(HttpAdminApi(old).memoryInspection)
            assertFalse(RealMemorySource(HttpAdminApi(old)).writable)
            val access = checkNotNull(HttpAdminApi(client).memoryInspection)
            val cap = assertIs<AdminResult.Ok<MemoryCapacity>>(access.capacity()).value
            assertTrue(cap.full)
            assertEquals("全局 10 / 10 · 暂存 2 · 归档 3", cap.label)
            val snapshot = assertIs<AdminResult.Ok<MemoryInspectionResult>>(access.detail("m-1")).value
            assertTrue(snapshot.matches(snapshot.item.copy(hit_count = 8)))
            assertFalse(snapshot.matches(snapshot.item.copy(session_id = "other")))
            assertEquals("older", snapshot.chain.single().id)
            assertEquals("superseded", snapshot.chain.single().status)
            assertEquals("m-1", snapshot.item.id)
            for (id in listOf("m-2", "m-3", "stats", "", "a/b"))
                assertIs<AdminResult.Failure>(access.detail(id))
            assertEquals(4, engine.requestHistory.size)
        } finally { client.close(); old.close() }
    }

    @Test fun signedListUsesAllFiltersAndConsumesCandidateInsteadOfInventingAnActiveId() = runBlocking {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                base -> {
                    val q = request.url.parameters
                    assertEquals("user:default", q["namespace"])
                    assertEquals("staging", q["status"])
                    assertEquals("Reviewed", q["q"])
                    assertEquals("25", q["limit"])
                    assertEquals("150", q["from"])
                    assertEquals("160", q["to"])
                    assertEquals("opaque+page==", q["cursor"])
                    respond(page(cursor = "next"))
                }
                "$base/m-1" -> respond(detail())
                "$base/m-1/promote" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    respond("""{"ok":true}""")
                }
                else -> error("wrong request")
            }
        }
        val client = client(engine)
        try {
            val source = RealMemorySource(HttpAdminApi(client))
            val query = UiQuery(text = " Reviewed ", status = MemoryStatus.Staging, namespace = "user:default",
                sinceSeconds = 150, untilSeconds = 160, cursor = "opaque+page==")
            source.refresh(query)
            val listed = assertIs<MemoryState.Loaded>(source.memories.value)
            assertEquals(query, listed.query)
            assertEquals("next", listed.next)
            assertEquals(1_700_000_000_000L, listed.items.single().createdAt)
            assertTrue(listed.items.single().canPromote)
            assertFailsWith<VadeException> { source.archive("m-1", "reason") }
            assertFailsWith<VadeException> { source.restore("m-1") }
            source.promote("m-1")
            val after = assertIs<MemoryState.Loaded>(source.memories.value)
            assertTrue(after.items.isEmpty())
            assertNull(after.next)
            assertFailsWith<VadeException> { source.promote("m-1") }
            assertEquals(3, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun staleDetailCannotMutateAnotherVersionAndUnknownStatusIsNeverActionable() = runBlocking {
        val engine = MockEngine { request ->
            check(request.method == HttpMethod.Get)
            if (request.url.encodedPath == base) respond(page())
            else respond(detail(item.replace("Reviewed", "Edited")))
        }
        val client = client(engine)
        try {
            val source = RealMemorySource(HttpAdminApi(client))
            source.refresh(UiQuery())
            assertFailsWith<VadeException> { source.promote("m-1") }
            assertEquals(2, engine.requestHistory.size)
            val unknown = MemoryItem(id = "new", layer = "global", status = "unknown",
                created_at = 1_700_000_000L).toUiItem(1_700_000_123_000L)
            assertEquals("今天", unknown.createdAtLabel)
            assertFalse(unknown.canPromote || unknown.canArchive || unknown.canRestore)
            val layer = MemoryItem(id = "layer", layer = "future", status = "active").toUiItem(0)
            assertFalse(layer.canPromote || layer.canArchive || layer.canRestore)
        } finally { client.close() }
    }

    @Test fun archiveTrimsReasonAndRejectsNegativeAckWithoutHidingTheRecord() = runBlocking {
        val active = item.replace("staging", "active")
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                base -> respond(page(active))
                "$base/m-1" -> respond(detail(active))
                "$base/m-1/archive" -> {
                    assertEquals("""{"reason":"outdated"}""", (request.body as TextContent).text)
                    respond("""{"ok":false}""")
                }
                else -> error("unsupported")
            }
        }
        val client = client(engine)
        try {
            val source = RealMemorySource(HttpAdminApi(client))
            source.refresh(UiQuery())
            assertFailsWith<VadeException> { source.promote("m-1") }
            assertFailsWith<VadeException> { source.archive("m-1", " ") }
            assertFailsWith<VadeException> { source.archive("m-1", "a".repeat(301)) }
            assertEquals(1, engine.requestHistory.size)
            assertFailsWith<VadeException> { source.archive("m-1", " outdated ") }
            assertTrue(assertIs<MemoryState.Loaded>(source.memories.value).items.single().canArchive)
            assertEquals(3, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun invalidFiltersAndCursorsDoNotCauseLoopsOrLeakRawErrors() = runBlocking {
        val engine = MockEngine { request ->
            when (request.url.parameters["cursor"]) {
                "loop" -> respond(page(cursor = "loop"))
                "repeat" -> respond(page("$item,$item"))
                "oversize" -> respond(page((1..26).joinToString { item.replace("m-1", "id$it") }))
                "quota" -> respond("""{"code":"MEMORY_FULL","message":"private-note"}""", HttpStatusCode.Conflict)
                else -> error("unrequested")
            }
        }
        val client = client(engine)
        try {
            val source = RealMemorySource(HttpAdminApi(client))
            for (query in listOf(UiQuery(namespace = "NOT VALID"), UiQuery(text = "x".repeat(201)),
                    UiQuery(cursor = "bad cursor"), UiQuery(sinceSeconds = 60, untilSeconds = 59))) {
                source.refresh(query)
                assertFalse(assertIs<MemoryState.Failed>(source.memories.value).retryable)
            }
            assertEquals(0, engine.requestHistory.size)
            for (cursor in listOf("loop", "repeat", "oversize", "quota")) {
                source.refresh(UiQuery(cursor = cursor))
                val problem = assertIs<MemoryState.Failed>(source.memories.value)
                assertFalse("private-note" in problem.message)
                if (cursor == "quota") assertTrue("容量" in problem.message)
            }
            assertEquals(4, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun delayedResponsesDoNotReplaceTheVisibleFilter() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val client = client(MockEngine { request ->
            if (request.url.parameters["q"] == "previous") {
                started.complete(Unit)
                finish.await()
                respond(page())
            } else respond("""{"items":[]}""")
        })
        try {
            val source = RealMemorySource(HttpAdminApi(client))
            val first = async { source.refresh(UiQuery(text = "previous")) }
            started.await()
            source.refresh(UiQuery(text = "current"))
            finish.complete(Unit)
            first.await()
            val visible = assertIs<MemoryState.Loaded>(source.memories.value)
            assertEquals("current", visible.query?.text)
            assertTrue(visible.items.isEmpty())
        } finally { finish.complete(Unit); client.close() }
    }
}
