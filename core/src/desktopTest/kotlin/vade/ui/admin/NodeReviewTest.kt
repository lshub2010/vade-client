package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class NodeReviewTest {
    private val id = "com.example.notes#one"
    private val sibling = "com.example.notes#two"
    private val shared = "com.example.shared#other"
    private val root = "/admin/api/nodes"
    private val target = "$root/com.example.notes%23one"
    private val tag = "\"node-v1-${"a".repeat(32)}\""
    private val directory = """{"governance_v2":true,"disabled_ids":[],"items":[{
        "id":"$id","module_id":"com.example.notes","instance_id":"one","kind":"module",
        "state":"online","revoked":false,"tool_count":1}]}"""
    private val legacy = directory.replace("\"governance_v2\":true,", "")
    private val details = """{"id":"$id","module_node_ids":["$id","$sibling"],
        "etag":${JsonPrimitive(tag)},"enabled":true,"connected":true,
        "impact":{"tool_count":1,"tool_names":["summary"],"sessions_affected":null},
        "revocation":{"node_ids":["$id","$shared"],"tool_count":2,
            "tool_names":["com.example.notes/summary","com.example.shared/report"]},
        "concurrency":{"declared":"pooled","effective":"pooled","options":["pooled"]},
        "risks":[{"name":"summary","declared":"low","effective":"medium"}]}"""
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private val row = parseNodeDirectory(json(directory))!!.single()
    private fun inspect(body: String = details) = parseNodeReview(json(body), row)
    private fun client(engine: MockEngine) = AdminClient("https://admin.example:8444", { null },
        HttpClient(engine), resolveForRequest = { "local" })

    @Test fun displayedScopeDiffersByOperationAndNeverInfersMissingSessionCount() {
        val review = assertNotNull(inspect())
        assertTrue(review.summary.contains("会话数未知"))
        val tool = review.tools.single()
        val raise = review.actionsFor(tool).single()
        assertTrue(raise.question.contains(sibling))
        assertFalse(raise.question.contains(shared))
        assertEquals(json("""{"risk":{"summary":"high"}}"""), raise.changes)
        val revoke = review.controls.single { it.permanent }
        assertTrue(revoke.question.contains(shared))
        assertTrue(revoke.question.contains("com.example.shared/report"))
        assertFalse(revoke.question.contains(sibling))
        assertFalse(review.controls.any { it.kind == NodeMutation.CONCURRENCY })
        assertTrue(review.controls.any { it.kind == NodeMutation.DISCONNECT })
        val inactive = details.replace("\"connected\":true", "\"connected\":false")
        assertFalse(assertNotNull(inspect(inactive)).controls.any { it.kind == NodeMutation.DISCONNECT })
    }

    @Test fun inconsistentScopesOrUnknownLevelsNeverBecomeActions() {
        val variants = listOf(
            details.replace("node-v1-", "limit-v1-"),
            details.replace("node-v1-", "node-v2-"),
            details.replace("\"$id\",\"$sibling\"", "\"$sibling\""),
            details.replace(sibling, shared),
            details.replace(shared, id),
            details.replace(shared, "com.example.shared#UNSUPPORTED"),
            details.replace("\"enabled\":true", "\"enabled\":\"true\""),
            details.replace("\"enabled\":true", "\"enabled\":false"),
            details.replace("com.example.shared/report", "com.example.unknown/report"),
            details.replace("summary", "unlisted name"),
            details.replace("\"tool_count\":2", "\"tool_count\":9"),
            details.replace("\"sessions_affected\":null", "\"sessions_affected\":-1"),
            details.replace("\"declared\":\"low\"", "\"declared\":\"high\""),
            details.replace("\"effective\":\"medium\"", "\"effective\":\"unknown\""),
            details.replace("[\"pooled\"]", "[\"pooled\",\"mirrored\"]"),
            details.replace("\"$shared\"", (0..65).joinToString(",") { "\"com.example.shared#n$it\"" }),
        )
        for ((index, text) in variants.withIndex()) assertNull(inspect(text), "variant $index")
    }

    @Test fun lostPreviewNeverDowngradesAndAuthenticationChangesInvalidateConfirmation() = runBlocking {
        var listing = directory
        var body = "{}"
        var active = true
        val admin = client(MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            when (req.url.encodedPath) {
                root -> {
                    assertEquals("1", req.url.parameters["governance_v2"])
                    respond(listing)
                }
                "$target/governance" -> respond(body)
                else -> error("unexpected read")
            }
        })
        val model = NodeDirectory(assertNotNull(admin.nodeAccess)) { active }
        try {
            model.refresh()
            model.review(model.rows.single())
            assertNull(model.preview)
            model.confirm()
            body = details
            model.review(model.rows.single())
            val previous = assertNotNull(model.preview)
            model.cancel()
            model.review(model.rows.single())
            model.choose(previous.controls.first())
            assertNull(model.question)
            model.choose(assertNotNull(model.preview).controls.first())
            assertNotNull(model.question)
            active = false
            model.confirm()
            active = true
            listing = legacy
            model.refresh()
            assertFalse(model.hasSnapshot)
            assertNull(model.preview)
            assertNull(model.question)
            model.confirm()
        } finally { model.dispose(); admin.close() }
    }

    @Test fun conflictRefreshesWithoutRepeatingAConfirmedScopedWrite() = runBlocking {
        var writes = 0
        val admin = client(MockEngine { req ->
            when (req.method) {
                HttpMethod.Get -> respond(if (req.url.encodedPath == root) directory else details)
                HttpMethod.Patch -> {
                    assertEquals(target, req.url.encodedPath)
                    assertEquals(listOf(tag), req.headers.getAll(HttpHeaders.IfMatch))
                    assertEquals(json("""{"enabled":false}"""), json(req.body.toByteArray().decodeToString()))
                    writes++
                    respond("""{"code":"TOOL_CONFLICT","message":"changed"}""", HttpStatusCode.Conflict)
                }
                else -> error("unexpected request")
            }
        })
        val model = NodeDirectory(assertNotNull(admin.nodeAccess)) { true }
        try {
            model.refresh()
            model.review(model.rows.single())
            model.choose(assertNotNull(model.preview).controls.first())
            model.confirm()
            assertTrue(model.notice.orEmpty().contains("未重试"))
            assertTrue(model.hasSnapshot)
            assertNull(model.preview)
            model.confirm()
            assertEquals(1, writes)
        } finally { model.dispose(); admin.close() }
    }

    @Test fun revokeVerifiesExactlyTheReviewedBindingsAndNeverResendsAnIncompleteReceipt() = runBlocking {
        var writes = 0
        val admin = client(MockEngine { req ->
            when (req.method) {
                HttpMethod.Get -> respond(if (req.url.encodedPath == root) directory else details)
                HttpMethod.Post -> {
                    assertEquals("$target/revoke", req.url.encodedPath)
                    assertEquals(listOf(tag), req.headers.getAll(HttpHeaders.IfMatch))
                    assertEquals(json("{}"), json(req.body.toByteArray().decodeToString()))
                    writes++
                    respond("""{"ok":true,"connections_closed":1,"unbound":["$id"],"audit_id":null}""")
                }
                else -> error("unexpected request")
            }
        })
        val model = NodeDirectory(assertNotNull(admin.nodeAccess)) { true }
        try {
            model.refresh()
            model.review(model.rows.single())
            val review = assertNotNull(model.preview)
            model.choose(review.controls.single { it.permanent })
            model.cancel()
            model.confirm()
            assertEquals(0, writes)
            model.review(model.rows.single())
            model.choose(assertNotNull(model.preview).controls.single { it.permanent })
            model.confirm()
            assertTrue(model.notice.orEmpty().contains("未能确认"))
            assertFalse(model.hasSnapshot)
            model.confirm()
            assertEquals(1, writes)
        } finally { model.dispose(); admin.close() }
    }
}
