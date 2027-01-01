package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class LocalModuleDirectoryTest {
    private val host = "https://admin.example:8444"
    private val path = "/admin/api/local-modules"
    private val digest = "ab".repeat(32)
    private val token = "\"local-v1-${"1".repeat(32)}\""
    private val secret = "  模拟口令 🔬  "
    private val accepted = """{"state":"installing"}"""

    private fun entry(state: String = "available", tag: String? = token) = buildJsonObject {
        put("module_id", "org.example.test")
        put("instance_id", "local-1")
        put("version", "1.0.0")
        put("source", "approved-1")
        put("sha256", digest)
        put("state", state)
        if (tag != null) put("etag", tag)
    }

    private fun list(vararg rows: JsonObject) = buildJsonObject { put("items", JsonArray(rows.asList())) }
    private fun owner(engine: MockEngine, resolve: suspend () -> String? = { "signed" }) =
        AdminClient(host, { null }, HttpClient(engine), resolveForRequest = resolve)
    private fun access(client: AdminClient) = checkNotNull(HttpAdminApi(client).localModules)
    private fun LocalModuleDirectory.select(): LocalReview {
        propose(rows.single())
        return checkNotNull(review)
    }

    @Test fun noPlaintextNoStaticTokensNoUntrustedProvenance() {
        val engine = MockEngine { error("must not send") }
        val http = HttpClient(engine)
        try {
            assertNull(HttpAdminApi(AdminClient(host, { "static" }, http)).localModules)
            assertNull(HttpAdminApi(AdminClient("http://127.0.0.1:8444", { null }, http,
                resolveForRequest = { "signed" })).localModules)
            assertNull(localCatalog(list(entry(), entry())))
            assertNull(localCatalog(list(entry("ready"))))
            assertNull(localCatalog(list(entry("started", null))))
            assertNull(localCatalog(list(entry(tag = "*"))))
            assertNull(localCatalog(list(entry(tag = "W/$token"))))
            for ((key, value) in mapOf("sha256" to "0", "module_id" to "org.a#foo", "instance_id" to "../x",
                "source" to "file:///path", "version" to "1.0\u202e", "path" to "hello", "password" to "x")) {
                assertNull(localCatalog(list(JsonObject(entry() + (key to JsonPrimitive(value))))))
            }
            for (state in listOf("ready", "installing", "failed", "offline", "blocked", "available")) {
                val item = checkNotNull(localCatalog(list(entry(state, null)))).single()
                assertNull(item.action)
                assertEquals(state == "ready", item.state == LocalState.READY)
            }
            assertFalse(LocalModuleDirectory.validPassword(""))
            assertFalse(LocalModuleDirectory.validPassword("\ud800"))
            assertFalse(LocalModuleDirectory.validPassword("a".repeat(257)))
            assertTrue(LocalModuleDirectory.validPassword("🚀".repeat(256)))
        } finally { http.close() }
    }

    @Test fun publicProfileLabelWarnsButCannotGrantAuthority() {
        fun prospect(tag: String?) = checkNotNull(localCatalog(list(JsonObject(
            entry(tag = tag) + ("source" to JsonPrimitive("public-profile-loopback"))
        )))).single()
        assertNull(prospect(null).action)
        val view = LocalReview(prospect(token), host, TestTimeSource().markNow())
        assertContains(view.warning, "公开配置")
        assertContains(view.warning, "会话内容")
        assertContains(view.warning, "完整清单摘要")
        assertContains(view.warning, "取消")
        assertContains(view.warning, "不是安全沙箱")
        assertFalse(view.warning.contains(token))
        assertFalse(view.warning.contains("已验证"))
    }

    @Test fun nativeReviewExactDispatchAndPollingOnlyReadyIsConnected() = runTest {
        var stage = 0
        val engine = MockEngine { req ->
            assertEquals("Bearer signed", req.headers[HttpHeaders.Authorization])
            assertEquals("no-store", req.headers[HttpHeaders.CacheControl])
            assertFalse(req.url.toString().contains("?"))
            when (req.method) {
                HttpMethod.Get -> {
                    assertEquals(path, req.url.encodedPath)
                    assertNull(req.headers[HttpHeaders.IfMatch])
                    assertEquals(0, req.body.toByteArray().size)
                    respond(list(when (++stage) {
                        1, 2 -> entry()
                        3 -> entry("installing", null)
                        4 -> entry("offline", null)
                        else -> entry("ready", null)
                    }).toString())
                }
                HttpMethod.Post -> {
                    assertEquals(2, stage)
                    assertEquals("$path/install", req.url.encodedPath)
                    assertEquals(listOf(token), req.headers.getAll(HttpHeaders.IfMatch))
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString())
                    assertEquals(buildJsonObject {
                        put("module_id", "org.example.test")
                        put("instance_id", "local-1")
                        put("sha256", digest)
                        put("password", secret)
                    }, body)
                    respond(accepted, HttpStatusCode.Accepted)
                }
                else -> error("unexpected request")
            }
        }
        val client = owner(engine)
        try {
            val model = LocalModuleDirectory(access(client)) { true }
            model.refresh()
            val review = model.select()
            assertContains(review.warning, host)
            assertContains(review.warning, "不是安全沙箱")
            assertEquals(digest, review.item.sha256)
            assertFalse(review.item.toString().contains(token))
            model.confirm(review, secret)
            assertEquals(LocalState.INSTALLING, model.rows.single().state)
            model.confirm(review, secret)
            model.watch()
            assertEquals(LocalState.READY, model.rows.single().state)
            assertNull(model.rows.single().action)
            assertEquals(listOf("GET", "GET", "POST", "GET", "GET", "GET"),
                engine.requestHistory.map { it.method.value })
        } finally { client.close() }
    }

    @Test fun cancelTimeoutStaleReviewAndDisposalAreNotPermission() = runBlocking {
        val now = TestTimeSource()
        val engine = MockEngine { respond(list(entry()).toString()) }
        val client = owner(engine)
        try {
            val model = LocalModuleDirectory(access(client), now) { true }
            model.refresh()
            val old = model.select()
            model.cancel()
            val next = model.select()
            model.confirm(old, secret)
            assertSame(next, model.review)
            now += 90.seconds
            model.confirm(next, secret)
            assertContains(model.notice.orEmpty(), "过期")
            val last = model.select()
            model.dispose()
            model.confirm(last, secret)
            assertTrue(model.rows.isEmpty())
            assertEquals(1, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun changesAfterReviewOrDuringTokenRotationCannotAuthorizeInstallation() = runBlocking {
        var changed = false
        var current = true
        var resolutions = 0
        val engine = MockEngine {
            respond(list(if (changed) entry(tag = token.replace("111", "222")) else entry()).toString())
        }
        val client = owner(engine) {
            if (++resolutions == 4) current = false
            "signed"
        }
        try {
            val model = LocalModuleDirectory(access(client)) { current }
            model.refresh()
            val before = model.select()
            changed = true
            model.confirm(before, secret)
            assertContains(model.notice.orEmpty(), "变化")
            model.confirm(model.select(), secret)
            assertEquals(4, resolutions)
            assertEquals(listOf("GET", "GET", "GET"), engine.requestHistory.map { it.method.value })
            assertTrue(model.rows.isEmpty())
        } finally { client.close() }
    }

    @Test fun failuresAndAmbiguousAcknowledgementsNeverReplayOrSurfaceCredentials() = runBlocking {
        for (status in listOf(200, 202, 401, 403, 409, 429, 500)) {
            val engine = MockEngine { req ->
                if (req.method == HttpMethod.Get) respond(list(entry("failed")).toString())
                else respond(when (status) {
                    200 -> accepted
                    202 -> """{"state":"ready"}"""
                    409 -> """{"code":"TOOL_CONFLICT","message":"$secret"}"""
                    else -> """{"code":"$secret","message":"$secret"}"""
                }, HttpStatusCode.fromValue(status))
            }
            val client = owner(engine)
            try {
                val model = LocalModuleDirectory(access(client)) { true }
                model.refresh()
                val review = model.select()
                model.confirm(review, secret)
                model.confirm(review, secret)
                assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
                assertNull(model.review)
                val notice = assertNotNull(model.notice)
                assertFalse(notice.contains(secret))
                assertTrue(model.rows.none { it.state == LocalState.READY })
                if (status in setOf(401, 403)) assertTrue(model.rows.isEmpty())
                if (status in setOf(200, 202, 500)) assertContains(notice, "未确认")
            } finally { client.close() }
        }
    }

    @Test fun legacyCoreAndOfflineWithoutValidatorAreReadOnly() = runBlocking {
        var legacy = true
        val engine = MockEngine {
            if (legacy) respond("""{"code":"NOT_FOUND"}""", HttpStatusCode.NotFound)
            else respond(list(entry("offline", null)).toString())
        }
        val client = owner(engine)
        try {
            val model = LocalModuleDirectory(access(client)) { true }
            model.refresh()
            assertContains(model.notice.orEmpty(), "不支持")
            legacy = false
            model.refresh()
            model.propose(model.rows.single())
            assertNull(model.review)
            assertTrue(HttpAdminApi(client).moduleInvites != null)
        } finally { client.close() }
    }
}
