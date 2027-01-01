package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class ModuleInvitesTest {
    private val address = "https://admin.example:8444"
    private val mid = "com.example.hello"
    private val code = "山月-ABC234"
    private val invitation = """{"invite_id":"abcdefghijklmnop","purpose":"module","pair_code":"$code",
        "expires_at":1180,"node_id":"$mid#pending","qr_payload":"vade://pair?c=$code&p=module"}"""

    @Test fun staticTokenAndPlaintextEndpointsNeverExposeTheAction() {
        val http = HttpClient(MockEngine { error("unexpected request") })
        try {
            assertNull(HttpAdminApi(AdminClient(address, { "static" }, http)).moduleInvites)
            val plain = AdminClient("http://127.0.0.1:8444", { null }, http, resolveForRequest = { "demo" })
            assertNull(HttpAdminApi(plain).moduleInvites)
        } finally { http.close() }
    }

    @Test fun signedModuleScopeAndSingleShotRevocationNoImplicitRepeats() = runBlocking {
        var resolutions = 0
        val requests = mutableListOf<String>()
        val http = HttpClient(MockEngine { req ->
            requests += req.method.value
            assertEquals("Bearer approved", req.headers[HttpHeaders.Authorization])
            when (req.method) {
                HttpMethod.Post -> {
                    assertEquals("/admin/api/invites", req.url.encodedPath)
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString())
                    assertEquals(buildJsonObject { put("purpose", "module"); put("module_id", mid); put("ttl", 180) }, body)
                    respond(invitation)
                }
                HttpMethod.Delete -> {
                    assertEquals("/admin/api/invites/abcdefghijklmnop", req.url.encodedPath)
                    assertEquals(0, req.body.toByteArray().size)
                    respond("""{"ok":true}""")
                }
                else -> error("unexpected method")
            }
        })
        val client = AdminClient(address, { null }, http, resolveForRequest = { resolutions++; "approved" })
        try {
            val form = ModuleInviteForm(assertNotNull(HttpAdminApi(client).moduleInvites), { 1000L }) { true }
            for (bad in listOf("", "a", "A.b", "com.a.b/", "com.123", "com.example.x#node", "a." + "b".repeat(127))) {
                form.update(bad)
                assertFalse(form.canIssue)
                form.proposeIssue(); form.confirm()
            }
            form.update(mid)
            assertTrue(form.canIssue)
            assertEquals(0, resolutions)
            form.proposeIssue()
            assertNotNull(form.confirmation)
            assertEquals(0, resolutions)
            form.update("com.different")
            form.confirm()
            assertEquals(0, resolutions)
            form.update(mid)
            form.proposeIssue()
            form.confirm()
            assertTrue(form.code == code)
            assertFalse(form.toString().contains(code))
            form.update("com.other")
            assertEquals(mid, form.module)
            form.proposeIssue(); form.confirm()
            form.proposeRevoke()
            form.cancel()
            form.confirm()
            assertEquals(1, resolutions)
            form.proposeRevoke(); form.confirm()
            form.proposeRevoke(); form.confirm()
            assertFalse(form.pending)
            assertNull(form.code)
            assertEquals(listOf("POST", "DELETE"), requests)
            assertEquals(2, resolutions)
        } finally { client.close() }
    }

    @Test fun expiryAndOwnerChangeDropCodeEvenWhenClockMovesBack() = runBlocking {
        var now = 1000L
        var current = true
        val http = HttpClient(MockEngine { respond(invitation) })
        val client = AdminClient(address, { null }, http, resolveForRequest = { "demo" })
        try {
            val form = ModuleInviteForm(assertNotNull(client.moduleInvites), { now }) { current }
            form.update(mid)
            form.proposeIssue(); form.confirm()
            assertTrue(form.pending)
            now = 1170L
            form.tick()
            assertEquals(10L, form.remaining)
            now = 1000L
            form.tick()
            assertEquals(10L, form.remaining)
            now = 1180L
            form.tick()
            assertNull(form.code)
            assertFalse(form.pending)
            now = 1000L
            form.proposeIssue(); form.confirm()
            assertTrue(form.pending)
            current = false
            assertNull(form.code)
            form.tick()
            assertFalse(form.pending)
            form.dispose()
            assertFalse(form.canIssue)
        } finally { client.close() }
    }

    @Test fun lateResponseFromRetiredOwnerIsNeverDisplayed() = runBlocking {
        val request = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var current = true
        val http = HttpClient(MockEngine {
            request.complete(Unit)
            release.await()
            respond(invitation)
        })
        val client = AdminClient(address, { null }, http, resolveForRequest = { "demo" })
        try {
            val form = ModuleInviteForm(assertNotNull(client.moduleInvites), { 1000L }) { current }
            form.update(mid)
            val job = launch { form.proposeIssue(); form.confirm() }
            withTimeout(3000) { request.await() }
            current = false
            release.complete(Unit)
            job.join()
            assertNull(form.code)
            assertFalse(form.pending)
        } finally { client.close() }
    }

    @Test fun wrongPurposeModuleOrReplyShapeNeverDisclosesASecret() = runBlocking {
        val payloads = listOf(invitation.replace("module", "browser"),
            invitation.replace(mid, "another.module"), invitation.replace("1180", "\"1180\""),
            invitation.replace("abcdefghijklmnop", "unknown"))
        for (payload in payloads) {
            val http = HttpClient(MockEngine { respond(payload) })
            val client = AdminClient(address, { null }, http, resolveForRequest = { "demo" })
            try {
                val result = client.issueModuleInvite(mid)
                assertIs<AdminResult.Failure>(result)
                assertFalse(result.toString().contains(code))
                val form = ModuleInviteForm(assertNotNull(client.moduleInvites), { 1000L }) { true }
                form.update(mid)
                form.proposeIssue(); form.confirm()
                assertNull(form.code)
                assertFalse(form.notice.orEmpty().contains(code))
            } finally { client.close() }
        }
    }

    @Test fun explicitInstanceIsBoundToTheReviewAndCannotFallBackToAnUnrestrictedCode() = runBlocking {
        var requests = 0
        val http = HttpClient(MockEngine { request ->
            requests++
            val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            assertEquals("worker-1", body["instance_id"]?.jsonPrimitive?.content)
            respond(if (requests == 1) invitation else invitation.replace("#pending", "#worker-1"))
        })
        val client = AdminClient(address, { "approved" }, http, resolveForRequest = { "approved" })
        try {
            val form = ModuleInviteForm(assertNotNull(client.moduleInvites), { 1000L }) { true }
            form.update(mid)
            for (bad in listOf("-bad", "Upper", "one/two", "worker#one", "_", "x".repeat(33))) {
                form.updateInstance(bad)
                assertFalse(form.canIssue)
                form.proposeIssue(); form.confirm()
            }
            form.updateInstance("worker-1")
            form.proposeIssue()
            assertTrue(assertNotNull(form.confirmation).contains("$mid#worker-1"))
            form.updateInstance("worker-2")
            form.confirm()
            assertEquals(0, requests)
            form.updateInstance("worker-1")
            form.proposeIssue(); form.confirm()
            assertNull(form.code, "a generic receipt cannot satisfy a per-instance request")
            assertEquals(1, requests)
            form.proposeIssue(); form.confirm()
            assertEquals(code, form.code)
            assertEquals(2, requests)
            form.updateInstance("")
            assertEquals("worker-1", form.instance)
            form.dispose()
        } finally { client.close() }
    }
}
