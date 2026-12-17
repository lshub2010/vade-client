package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class AdminNodesTest {
    private val name = "com.example.assistant#instance-A"
    private val module = """{"id":"$name","module_id":"com.example.assistant","instance_id":"instance-A",
        "state":"offline","revoked":false,"kind":"module","tool_count":3,"capabilities":["tools","bridge"],
        "endpoint":"private","auth_mode":"private","tool_names":["private"]}"""
    private fun snapshot(disabled: String? = "[]", row: String = module): String {
        val field = disabled?.let { ""","disabled_ids":$it""" }.orEmpty()
        return """{"items":[$row]$field}"""
    }
    private fun rows(text: String) = parseNodeDirectory(Json.parseToJsonElement(text).jsonObject)
    private fun receipt(enabled: Boolean, id: String = name) =
        """{"id":"$id","ok":true,"impact":{"tool_count":3,"sessions_affected":2,
           "changes":{"enabled":$enabled}},"audit_unavailable":true}"""

    @Test fun presenceAndAdministrativeStateAreIndependent() {
        val old = assertNotNull(rows(snapshot(null))).single()
        assertEquals("离线", old.status)
        assertNull(old.enabled)
        assertEquals("管理状态未知", old.management)
        val offline = assertNotNull(rows(snapshot())).single()
        assertEquals(true, offline.enabled)
        val disabled = assertNotNull(rows(snapshot("""["$name"]"""))).single()
        assertEquals(false, disabled.enabled)
        assertEquals("已停用", disabled.management)
        assertEquals(listOf("工具", "桥接"), disabled.roles)
        assertFalse(disabled.toString().contains("private"))
    }

    @Test fun unknownMalformedOrRevokedRowsCannotBeSwitched() {
        for (ids in listOf("null", "1", """["$name","$name"]""", """["missing"]""", """[{}]""")) {
            assertNull(rows(snapshot(ids))?.single()?.enabled)
        }
        for (row in listOf(module.replace("offline","rejected"), module.replace("offline","pending"),
            module.replace("false","true"), module.replace("false","\"false\""),
            module.replaceFirst(name, "different#instance-A"),
            module.replace("instance-A","invalid/segment"), module.replace("\"module\"","\"device\""))) {
            assertNull(rows(snapshot(row = row))?.single()?.enabled)
        }
        assertNull(rows(snapshot(row = "$module,$module")))
        assertNull(rows("""{"items":[null]}"""))
    }

    @Test fun exactSignedOwnerAndDoubleConfirmationForEveryWrite() = runBlocking {
        var enabled = true
        var current = true
        var gets = 0
        val patches = mutableListOf<Boolean>()
        val http = HttpClient(MockEngine { request ->
            when (request.method) {
                HttpMethod.Get -> {
                    gets++
                    assertEquals("1", request.url.parameters["governance_v1"])
                    respond(snapshot(if (enabled) "[]" else """["$name"]"""))
                }
                HttpMethod.Patch -> {
                    assertEquals("/admin/api/nodes/com.example.assistant%23instance-A", request.url.encodedPath)
                    assertTrue(request.url.fragment.isEmpty())
                    val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString())
                    assertEquals(buildJsonObject { put("enabled", !enabled) }, body)
                    enabled = !enabled
                    patches += enabled
                    respond(receipt(enabled))
                }
                else -> error("unexpected method")
            }
        })
        val client = AdminClient("https://admin.example:8444", { null }, http, resolveForRequest = { "demo" })
        try {
            val model = NodeDirectory(assertNotNull(HttpAdminApi(client).nodeAccess)) { current }
            model.refresh()
            val old = model.rows.single()
            model.propose(old)
            assertTrue(model.question.orEmpty().contains("3 个工具"))
            assertTrue(patches.isEmpty())
            model.cancel()
            model.confirm()
            assertTrue(patches.isEmpty())
            model.propose(old)
            model.confirm()
            assertEquals(listOf(false), patches)
            assertEquals(false, model.rows.single().enabled)
            assertTrue(model.notice.orEmpty().contains("审计记录不可用"))
            model.propose(old)
            model.confirm()
            assertEquals(1, patches.size)
            model.propose(model.rows.single())
            assertTrue(model.question.orEmpty().contains("重新注册"))
            model.confirm()
            assertEquals(listOf(false, true), patches)
            assertEquals(3, gets)
            model.propose(model.rows.single())
            current = false
            model.confirm()
            model.refresh()
            assertEquals(2, patches.size)
            assertEquals(3, gets)
            model.dispose()
            assertTrue(model.rows.isEmpty())
        } finally { client.close() }
    }

    @Test fun wrongNodeReceiptRequiresExplicitRefreshInsteadOfRepeatingPatch() = runBlocking {
        var sent = 0
        val http = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Get) respond(snapshot())
            else {
                sent++
                respond(receipt(false, "other"))
            }
        })
        val client = AdminClient("https://admin.example:8444", { null }, http, resolveForRequest = { "demo" })
        try {
            val model = NodeDirectory(assertNotNull(client.nodeAccess)) { true }
            model.refresh()
            model.propose(model.rows.single())
            model.confirm()
            assertFalse(model.hasSnapshot)
            assertTrue(model.notice.orEmpty().contains("未能确认"))
            model.confirm()
            assertEquals(1, sent)
        } finally { client.close() }
    }
}
