package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import vade.ui.pages.real.toEntry
import vade.ui.pages.skills.canToggle

class SkillInstallTest {
    private val proof = "12".repeat(32)
    private val preview = """{"name":"reviewed","valid":true,"preview_token":"$proof","frontmatter":{},"conflict":false}"""
    private val receipt = """{"name":"reviewed","revision":0,"origin":"install","status":"pending"}"""
    private val target = "https://local.invalid:8444"
    private val source = checkNotNull(SkillImport.document("Local fixture only"))
    private fun owner(engine: MockEngine) = AdminClient(target, { "signed" }, HttpClient(engine),
        resolveForRequest = { "signed" })

    @Test fun missingAToolDoesNotHideAPendingReviewOrMakeItToggleable() {
        val unavailable = SkillSummary("wait", status = "pending", available = false).toEntry()
        assertTrue(unavailable.awaitingReview)
        assertFalse(unavailable.canToggle())
    }

    @Test fun onlyASpecificSignedAdminCanSendAndPreviewNeverApproves() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("Bearer signed", request.headers[HttpHeaders.Authorization])
            when (request.url.encodedPath) {
                "/admin/api/skills/install/preview" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals(source.request(), AdminJson.parseToJsonElement((request.body as TextContent).text))
                    respond(preview)
                }
                "/admin/api/skills" -> {
                    assertEquals(HttpMethod.Get, request.method)
                    respond("""{"items":[]}""")
                }
                "/admin/api/skills/install" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertEquals(buildJsonObject { put("preview_token", proof) },
                        AdminJson.parseToJsonElement((request.body as TextContent).text))
                    respond(receipt)
                }
                else -> error("unexpected route")
            }
        }
        val legacy = AdminClient(target, { "static" }, HttpClient(MockEngine { error("unused") }))
        val local = AdminClient("http://127.0.0.1", { "local" }, HttpClient(MockEngine { error("unused") }),
            resolveForRequest = { "local" })
        try {
            assertNull(HttpAdminApi(legacy).skillInstall)
            assertNull(HttpAdminApi(local).skillInstall)
        } finally { legacy.close(); local.close() }
        val client = owner(engine)
        try {
            val form = SkillInstallForm(checkNotNull(HttpAdminApi(client).skillInstall)) { true }
            form.inspect(source)
            assertTrue(form.canPropose)
            assertFalse(form.preview.toString().contains(proof))
            assertFalse(source.toString().contains("fixture"))
            form.confirm()
            form.propose()
            assertContains(checkNotNull(form.confirmation), target)
            assertFalse(form.confirmation.orEmpty().contains(proof))
            form.cancelProposal()
            form.confirm()
            assertEquals(1, engine.requestHistory.size)
            form.propose()
            form.confirm()
            assertEquals("pending", form.pending?.status)
            assertEquals(0, form.pending?.revision)
            assertFalse(form.canPropose)
            form.confirm(); form.propose(); form.confirm()
            assertEquals(3, engine.requestHistory.size)
            form.dispose()
            assertNull(form.pending)
            assertNull(form.preview)
        } finally { client.close() }
    }

    @Test fun expiryEditUnbindAndNavigationAllRetireTheGrant() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals("/admin/api/skills/install/preview", request.url.encodedPath)
            respond(preview)
        }
        val client = owner(engine)
        try {
            val now = TestTimeSource()
            var current = true
            val form = SkillInstallForm(checkNotNull(client.skillInstall), now) { current }
            form.inspect(source); form.propose()
            now += 60.seconds
            form.confirm()
            assertContains(form.notice.orEmpty(), "过期")
            assertNull(form.confirmation)
            form.inspect(source); form.propose(); form.clear(); form.confirm()
            form.inspect(source); form.propose(); current = false; form.confirm()
            current = true
            form.inspect(source); form.propose(); form.dispose(); form.confirm()
            assertEquals(4, engine.requestHistory.size)
            assertNull(form.preview)
            assertFalse(form.canPropose)
        } finally { client.close() }
    }

    @Test fun invalidConflictingMissingAndUnconfirmedInputsAreNeverSubmitted() = runBlocking {
        var round = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/admin/api/skills/install/preview" -> respond(when (round++) {
                    0 -> preview.replace(":true", ":false")
                    1 -> preview.replace(proof, "")
                    2 -> preview.replace("\"conflict\":false", "\"conflict\":true,\"conflict_with\":\"pending\"")
                    else -> preview
                })
                "/admin/api/skills" -> respond("""{"items":[$receipt]}""")
                else -> error("unexpected route")
            }
        }
        val client = owner(engine)
        try {
            val form = SkillInstallForm(checkNotNull(client.skillInstall)) { true }
            repeat(3) {
                form.inspect(source)
                assertFalse(form.canPropose)
                form.propose(); form.confirm()
            }
            form.inspect(source); form.propose(); form.confirm()
            assertContains(form.notice.orEmpty(), "变化")
            assertEquals(5, engine.requestHistory.size)
            assertNull(form.pending)
        } finally { client.close() }
    }

    @Test fun unknownOutcomeAndMalformedRepliesNeverReplayAndNeverEchoSource() = runBlocking {
        var round = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/admin/api/skills/install/preview" -> respond(preview)
                "/admin/api/skills" -> respond("""{"items":[]}""")
                "/admin/api/skills/install" -> when (round++) {
                    0 -> respond("""{"code":"$proof","message":"private"}""", HttpStatusCode.BadGateway)
                    1 -> respond(receipt.replace("\"revision\":0,", ""))
                    2 -> respond(receipt.replace("reviewed", "different"))
                    else -> respond(receipt.replace("pending", "active"))
                }
                else -> error("unexpected route")
            }
        }
        val client = owner(engine)
        try {
            val form = SkillInstallForm(checkNotNull(client.skillInstall)) { true }
            repeat(4) {
                form.inspect(source); form.propose(); form.confirm()
                assertNull(form.pending)
                assertFalse(form.canPropose)
                assertContains(form.notice.orEmpty(), "未确认")
                assertFalse(form.notice.orEmpty().contains("private"))
                assertFalse(form.notice.orEmpty().contains(proof))
                form.propose(); form.confirm()
            }
            assertEquals(4, round)
        } finally { client.close() }
    }

    @Test fun selectionIsBoundedAndTheClientOnlyForwardsAnExplicitHttpsAddress() = runBlocking {
        assertNull(SkillImport.document(""))
        assertNull(SkillImport.document("bad\u0000text"))
        assertNull(SkillImport.document("bad\ud800"))
        assertNull(SkillImport.document("文".repeat(22_000)))
        assertNotNull(SkillImport.document("a".repeat(65_536)))
        assertNull(SkillImport.markdown(byteArrayOf(-1, 0)))
        for (bad in listOf("http://example.invalid/", "https://example.invalid/secret?key=abc",
            "https://user@example.invalid/", "https://example.invalid/file#tag", "https:///missing")) {
            assertNull(SkillImport.https(bad))
        }
        val address = "https://example.invalid/skills/demo.zip"
        val selection = checkNotNull(SkillImport.https(address))
        assertFalse(selection.toString().contains(address))
        val engine = MockEngine { request ->
            assertEquals("local.invalid", request.url.host)
            assertEquals(buildJsonObject { put("source", "url"); put("url", address) },
                AdminJson.parseToJsonElement((request.body as TextContent).text))
            respond("{}", HttpStatusCode.Forbidden)
        }
        val client = owner(engine)
        try {
            val form = SkillInstallForm(checkNotNull(client.skillInstall)) { true }
            form.inspect(selection)
            assertTrue(form.denied)
            assertNotNull(form.notice)
            form.inspect(selection)
            assertEquals(1, engine.requestHistory.size)
        } finally { client.close() }
    }
}
