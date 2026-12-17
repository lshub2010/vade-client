package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class SkillReviewTest {
    private val diff = "--- doc@1\n+++ doc@pending\n@@ -1 +1 @@\n-before\n+after"
    private fun detail(name: String = "doc", change: String = diff) = buildJsonObject {
        put("name", name)
        put("revision", 1)
        put("status", "active")
        put("body", "## When to Use\n## Procedure\n## Verification")
        put("pending_revision", 2)
        put("pending_diff", change)
    }.toString()

    private fun signed(engine: MockEngine) = AdminClient("https://local.invalid", { "mock" }, HttpClient(engine),
        resolveForRequest = { "mock" })

    @Test fun missingOrClippedChangesDoNotPermitApprovalAndTextIsReadOnly() = runBlocking {
        var count = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond(when (count++) {
                0 -> detail(change = "")
                1 -> detail(change = diff.padEnd(20_000, 'x'))
                else -> detail(name = "elsewhere")
            })
        }
        val client = signed(engine)
        try {
            val form = SkillReviewForm(checkNotNull(client.skillInstall), "doc", 2) { true }
            repeat(2) {
                form.load()
                assertEquals(listOf("Pitfalls"), form.detail?.missingHeadings())
                assertFalse(form.canApprove)
                assertTrue(form.canReject)
                form.propose(true); form.confirm()
                form.propose(false, "   "); form.confirm()
                assertNull(form.decision)
            }
            form.load()
            assertNull(form.detail)
            assertFalse(form.canReject)
            assertEquals(3, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun staleVersionIsNeverRetriedAndChangedOwnerNeverReceivesAnAction() = runBlocking {
        val engine = MockEngine { request ->
            when (request.method) {
                HttpMethod.Get -> respond(detail())
                HttpMethod.Post -> {
                    assertEquals("/admin/api/skills/doc/approve", request.url.encodedPath)
                    assertEquals(buildJsonObject { put("revision", 2) },
                        AdminJson.parseToJsonElement((request.body as TextContent).text))
                    respond("""{"code":"TOOL_CONFLICT","message":"private"}""", HttpStatusCode.Conflict)
                }
                else -> error("unexpected route")
            }
        }
        val client = signed(engine)
        try {
            var active = true
            val form = SkillReviewForm(checkNotNull(client.skillInstall), "doc", 2) { active }
            form.load()
            assertTrue(form.canApprove)
            form.propose(true)
            form.cancel()
            form.confirm()
            assertEquals(1, engine.requestHistory.size)
            form.propose(true)
            form.confirm(); form.confirm()
            assertFalse(form.success)
            assertNull(form.detail)
            assertFalse(form.notice.orEmpty().contains("private"))
            assertEquals(2, engine.requestHistory.size)
            form.load()
            form.propose(false, "reason")
            active = false
            form.confirm()
            form.dispose()
            assertEquals(3, engine.requestHistory.size)
            assertNull(form.decision)
        } finally { client.close() }
    }

    @Test fun plainTextDiffProjectionDoesNotConflateHeadersWithChanges() {
        assertEquals(listOf(SkillLineKind.Heading, SkillLineKind.Heading, SkillLineKind.Heading,
            SkillLineKind.Removed, SkillLineKind.Added), diff.lines().map(::skillLineKind))
        assertEquals(SkillLineKind.Context, skillLineKind("..."))
    }
}
