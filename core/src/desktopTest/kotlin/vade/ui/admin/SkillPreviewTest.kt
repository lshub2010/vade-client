package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class SkillPreviewTest {
    @Test fun onlyTextIsPostedAndNoInstallerCredentialIsRetained() = runBlocking {
        val source = "---\nname: 演示\n---\n正文\n"
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("/admin/api/skills/install/preview", request.url.encodedPath)
            assertEquals("Bearer mock", request.headers[HttpHeaders.Authorization])
            assertEquals(buildJsonObject { put("source", "upload"); put("content", source) },
                AdminJson.parseToJsonElement((request.body as TextContent).text))
            respond("""{"name":"演示","frontmatter":{"description":"说明","requires_tools":["read"]},
                "excerpt":"正文","conflict":true,"conflict_with":"pending","missing_tools":["read"],
                "missing_sections":["Steps"],"valid":false,"preview_token":"one-use-secret"}""")
        }
        val client = AdminClient("https://local.invalid", { "mock" }, HttpClient(engine))
        try {
            val result = assertIs<AdminResult.Ok<SkillPreview>>(HttpAdminApi(client).previewSkill(source))
            val preview = result.value
            assertEquals("演示", preview.name)
            assertEquals("说明", preview.description)
            assertEquals("正文", preview.excerpt)
            assertEquals(false, preview.valid)
            assertTrue(preview.conflict)
            assertEquals("pending", preview.conflictWith)
            assertEquals(listOf("read"), preview.requiredTools)
            assertEquals(listOf("read"), preview.missingTools)
            assertEquals(listOf("Steps"), preview.missingSections)
            assertFalse(result.toString().contains("one-use-secret"))
            assertEquals(1, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun oversizedOrUnauthenticatedTextNeverLeavesClient() = runBlocking {
        var token: String? = null
        val engine = MockEngine { error("No request expected") }
        val client = AdminClient("https://local.invalid", { token }, HttpClient(engine))
        try {
            val api = HttpAdminApi(client)
            assertSame(AdminResult.Unauthorized, api.previewSkill("demo"))
            token = "mock"
            for (source in listOf(" ", "x\u0000y", "a\ud800", "\udc00b", "文".repeat(333_334),
                "\n".repeat(550_000) + "x")) {
                assertIs<AdminResult.Failure>(api.previewSkill(source))
            }
            assertTrue(engine.requestHistory.isEmpty())
        } finally { client.close() }
    }

    @Test fun errorsAreSanitizedAndUnsupportedIsNotAnEmptyResult() = runBlocking {
        var requests = 0
        val engine = MockEngine {
            when (requests++) {
                0 -> respond("""{"valid":true,"preview_token":"sensitive"}""")
                1 -> respond("""{"code":"sensitive","message":"sensitive"}""", HttpStatusCode.BadRequest)
                2 -> respond("{}", HttpStatusCode.Forbidden)
                else -> respond("{}", HttpStatusCode.NotImplemented)
            }
        }
        val client = AdminClient("https://local.invalid", { "mock" }, HttpClient(engine))
        try {
            val api = HttpAdminApi(client)
            repeat(2) { assertFalse(assertIs<AdminResult.Failure>(api.previewSkill("doc")).toString().contains("sensitive")) }
            assertSame(AdminResult.Forbidden, api.previewSkill("doc"))
            assertSame(AdminResult.NotImplemented, api.previewSkill("doc"))
        } finally { client.close() }
    }

    @Test fun onlyTrustedBoundOriginsCanReceiveADocument() = runBlocking {
        for (url in listOf("http://remote.invalid:8444", "https://host.invalid/other", "https://admin:secret@host.invalid",
            "https://host.invalid?token=secret", "invalid", "ftp://localhost")) {
            val engine = MockEngine { error("Document must not leave the client") }
            val client = AdminClient(url, { "mock" }, HttpClient(engine))
            try {
                val api = HttpAdminApi(client)
                assertNull(api.skillPreviewTarget)
                assertIs<AdminResult.Failure>(api.previewSkill("demo"))
                assertTrue(engine.requestHistory.isEmpty())
            } finally { client.close() }
        }
        for (url in listOf("https://example.invalid:8444", "http://127.0.0.1:8444", "http://[::1]:8444")) {
            val engine = MockEngine { respond("""{"conflict":false,"name":"demo","valid":true}""") }
            val client = AdminClient(url, { "mock" }, HttpClient(engine))
            try {
                val api = HttpAdminApi(client)
                assertEquals(url, api.skillPreviewTarget)
                assertIs<AdminResult.Ok<SkillPreview>>(api.previewSkill("demo 📝"))
                assertEquals(1, engine.requestHistory.size)
            } finally { client.close() }
        }
    }
}
