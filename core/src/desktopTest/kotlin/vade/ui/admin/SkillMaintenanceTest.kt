package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class SkillMaintenanceTest {
    private val row = SkillDetail(name = "local-doc", body = "Revision two", revision = 2, status = "active",
        history = listOf(SkillHistoryEntry(1, 212), SkillHistoryEntry(2, 312)))
    private val path = "/admin/api/skills/local-doc"
    private val raw get() = wire(row)
    private fun wire(item: SkillDetail) = buildJsonObject {
        put("name", item.name); put("body", item.body); put("revision", item.revision)
        put("pending_revision", JsonNull); put("pending_diff", JsonNull); put("status", item.status)
        putJsonArray("history") {
            item.history.forEach { entry ->
                addJsonObject { put("revision", entry.revision); put("bytes", entry.bytes) }
            }
        }
    }
    private fun signed(engine: MockEngine) = AdminClient("https://fixture.invalid", { "local" }, HttpClient(engine),
        resolveForRequest = { "local" })

    @Test fun onlyTypedApprovedTargetsWithoutAPendingSiblingAreEligible() = runBlocking {
        val engine = MockEngine { error("no request before confirmation") }
        val client = signed(engine)
        try {
            val access = checkNotNull(HttpAdminApi(client).skillInstall)
            for (name in listOf("", "other", "Local-doc", "local-doc "))
                assertNull(SkillMaintenance.uninstall(access, row, name) { true })
            for (changed in listOf(row.copy(status = "pending"), row.copy(status = "future"),
                row.copy(pending_revision = 3), row.copy(pending_diff = "awaiting review"),
                row.copy(name = ""), row.copy(body = ""))) {
                assertNull(SkillMaintenance.uninstall(access, changed, changed.name) { true })
                assertNull(SkillMaintenance.rollback(access, changed, changed.history.first()) { true })
            }
            val old = row.history.first()
            assertNull(SkillMaintenance.rollback(access, row.copy(history = listOf(old, old)), old) { true })
            assertNull(SkillMaintenance.rollback(access, row, row.history.last()) { true })
            assertNull(SkillMaintenance.rollback(access, row, old.copy(bytes = 10)) { true })
            assertNull(SkillMaintenance.uninstall(access, row, row.name) { false })
            var active = true
            val action = checkNotNull(SkillMaintenance.uninstall(access, row, row.name) { active })
            assertTrue("同名待审" in action.description)
            assertFalse(row.body in action.toString())
            active = false
            assertFalse(action.confirm().verified)
            active = true
            assertFalse(action.confirm().verified)
            assertTrue(engine.requestHistory.isEmpty())
        } finally { client.close() }
    }

    @Test fun recheckNeverMutatesAFreshProposalAnOlderServerOrAChangedOwner() = runBlocking {
        var active = true
        var check = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals(path, request.url.encodedPath)
            val response = when (++check) {
                1 -> JsonObject(raw + ("pending_revision" to JsonPrimitive(3)))
                2 -> JsonObject(raw - "pending_revision")
                3 -> JsonObject(raw + ("body" to JsonPrimitive("Changed")))
                else -> raw.also { active = false }
            }
            respond(response.toString())
        }
        val client = signed(engine)
        try {
            val access = checkNotNull(HttpAdminApi(client).skillInstall)
            repeat(4) {
                val action = checkNotNull(SkillMaintenance.uninstall(access, row, row.name) { active })
                assertFalse(action.confirm().verified)
                assertFalse(action.confirm().verified)
            }
            assertEquals(4, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun removalIsSingleUseAndRequiresTheServerToStopListingTheName() = runBlocking {
        var count = 0
        val engine = MockEngine { request ->
            when (request.method) {
                HttpMethod.Delete -> {
                    assertEquals(path, request.url.encodedPath)
                    count++
                    respond("""{"ok":true}""")
                }
                HttpMethod.Get -> if (request.url.encodedPath == path) respond(raw.toString()) else {
                    assertEquals("/admin/api/skills", request.url.encodedPath)
                    respond(when (count) {
                        1 -> "{}"
                        2 -> """{"items":[{"name":"local-doc"}]}"""
                        else -> """{"items":[]}"""
                    })
                }
                else -> error("unexpected action")
            }
        }
        val client = signed(engine)
        try {
            val access = checkNotNull(HttpAdminApi(client).skillInstall)
            for (expected in listOf(false, false, true)) {
                val action = checkNotNull(SkillMaintenance.uninstall(access, row, row.name) { true })
                assertEquals(expected, action.confirm().verified)
                assertFalse(action.confirm().verified)
            }
            assertEquals(3, count)
            assertEquals(9, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun rollbackUsesTheOlderRevisionAndVerifiesOnlyAnAppendedRevision() = runBlocking {
        var changed = false
        var appendedBytes = 0L
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) {
                assertEquals("$path/rollback", request.url.encodedPath)
                assertEquals("""{"to_revision":1}""", (request.body as TextContent).text)
                changed = true
                respond("""{"name":"local-doc","status":"active","revision":3}""")
            } else {
                assertEquals(path, request.url.encodedPath)
                val response = if (changed) row.copy(body = "Revision one", revision = 3,
                    history = row.history + SkillHistoryEntry(3, appendedBytes)) else row
                respond(wire(response).toString())
            }
        }
        val client = signed(engine)
        try {
            val access = checkNotNull(HttpAdminApi(client).skillInstall)
            assertTrue(engine.requestHistory.isEmpty())
            // The body is 12 bytes. The history counts SKILL.md including frontmatter.
            // A matching body length is not evidence of an exact historical append.
            for ((size, valid) in listOf(12L to false, 312L to false, 212L to true)) {
                changed = false
                appendedBytes = size
                val action = checkNotNull(SkillMaintenance.rollback(access, row, row.history.first()) { true })
                assertEquals(valid, action.confirm().verified)
                assertFalse(action.confirm().verified)
            }
            assertEquals(9, engine.requestHistory.size)
        } finally { client.close() }
    }
}
