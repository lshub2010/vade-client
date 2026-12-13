package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import vade.ui.admin.AdminResult.Failure
import vade.ui.admin.AdminResult.Forbidden
import vade.ui.admin.AdminResult.NotImplemented
import vade.ui.admin.AdminResult.Ok
import vade.ui.admin.AdminResult.Unauthorized

/**
 * B1 · [AdminClient] 的行为测试（`MockEngine`，不起 socket）。
 *
 * 覆盖四件事，全部是**线缆行为**而不是「函数存在」：
 *  1. 200 → [Ok]，且 body 按 DTO 实际解析出来（名字/状态/revision 都断言到值）；
 *  2. 401/403/501 各自落到独立结果，**不是** [Failure]；
 *  3. 每个请求都带 `Authorization: Bearer <token>`；
 *  4. token 不出现在 `toString()`、错误结果或异常文案里（异常文案里故意回显 token 也擦掉）。
 */
class AdminClientTest {

    private val baseUrl = "https://127.0.0.1:8444"
    private val token = "acc_test_secret_do_not_log"

    private val skillsJson = """
        {"items":[{
          "name":"demo-skill",
          "description":"a demo",
          "revision":4,
          "status":"pending",
          "origin":"evolve",
          "available":true,
          "unavailable_reason":"",
          "last_used_at":null,
          "fail_count":2,
          "derived_from":"base-skill",
          "hardware":null
        }]}
    """.trimIndent()

    /** 一个脚本化的 client；[reply] 决定状态与 body，返回值同时可用于捕获请求。 */
    private fun client(
        tokenValue: String? = token,
        reply: (HttpRequestData) -> Pair<HttpStatusCode, String>,
    ): AdminClient {
        val engine = MockEngine { request ->
            val (status, body) = reply(request)
            respond(
                content = body,
                status = status,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        return AdminClient(baseUrl = baseUrl, tokenProvider = { tokenValue }, http = HttpClient(engine))
    }

    @Test
    fun conditionalWritePreservesStrongTagAndRefusesWildcardOrMalformedHeaders() = runBlocking {
        val seen = mutableListOf<String?>()
        val http = client { request ->
            seen.add(request.headers[HttpHeaders.IfMatch])
            HttpStatusCode.OK to "{}"
        }
        val serializer = kotlinx.serialization.json.JsonObject.serializer()
        suspend fun write(tag: String) = http.send(io.ktor.http.HttpMethod.Put, "/admin/api/config",
            serializer, ifMatch = tag)
        assertTrue(write("\"cfg-123\"") is Ok)
        for (bad in listOf("*", "", "abc", "W/\"weak\"", "\"abcd\r\n\"", "\"a\",\"b\""))
            assertTrue(write(bad) is Failure)
        http.get("/admin/api/config", serializer)
        assertEquals(listOf("\"cfg-123\"", null), seen)
        http.close()
    }

    @Test
    fun a2xxBodyIsParsedIntoTheContractDto() = runBlocking {
        val client = client { HttpStatusCode.OK to skillsJson }

        when (val result = client.get("/admin/api/skills", SkillList.wireSerializer)) {
            is Ok -> {
                val item = result.value.items.single()
                assertEquals("demo-skill", item.name)
                assertEquals("pending", item.status)
                assertEquals(4, item.revision)
                assertEquals("evolve", item.origin)
                assertEquals(2, item.fail_count)
                assertEquals("base-skill", item.derived_from)
                assertTrue(item.available)
            }
            else -> throw AssertionError("200 必须是 Ok，实际 $result")
        }
    }

    @Test
    fun status401MapsToUnauthorizedNotFailure() = runBlocking {
        val client = client { HttpStatusCode.Unauthorized to """{"code":"AUTH_FAILED","message":"no"}""" }
        val result = client.get("/admin/api/skills", SkillList.wireSerializer)
        assertEquals(Unauthorized, result, "401 是「去绑定设备」，不是可重试的 Failure")
    }

    @Test
    fun status403MapsToForbiddenNotFailure() = runBlocking {
        val client = client { HttpStatusCode.Forbidden to """{"code":"READ_ONLY_SESSION","message":"read only"}""" }
        val result = client.get("/admin/api/skills", SkillList.wireSerializer)
        assertEquals(Forbidden, result, "403 必须切成只读态，不能混成加载失败")
    }

    @Test
    fun status501MapsToNotImplementedNotFailure() = runBlocking {
        val client = client { HttpStatusCode.NotImplemented to """{"code":"UNSUPPORTED","message":"not yet"}""" }
        val result = client.get("/admin/api/skills", SkillList.wireSerializer)
        assertEquals(NotImplemented, result, "501 是「契约有、实现没有」；重试永远不成功")
    }

    @Test
    fun everyRequestCarriesTheBearerToken() = runBlocking {
        var seen: String? = null
        val client = client { request ->
            seen = request.headers[HttpHeaders.Authorization]
            HttpStatusCode.OK to """{"items":[]}"""
        }

        client.get("/admin/api/skills", SkillList.wireSerializer)

        assertEquals("Bearer $token", seen)
    }

    @Test
    fun aMissingTokenSendsNoRequestAtAll() = runBlocking {
        var calls = 0
        val client = client(tokenValue = null) {
            calls += 1
            HttpStatusCode.OK to """{"items":[]}"""
        }

        val result = client.get("/admin/api/skills", SkillList.wireSerializer)

        assertEquals(Unauthorized, result, "没有 token = 未授权态，不是一个网络失败")
        assertEquals(0, calls, "没有 token 时一个请求都不许发")
        assertFalse(client.hasToken)
    }

    @Test
    fun theTokenNeverAppearsInToStringOutput() = runBlocking {
        val client = client { HttpStatusCode.OK to """{"items":[]}""" }
        val ok = client.get("/admin/api/skills", SkillList.wireSerializer)

        assertFalse(client.toString().contains(token), "AdminClient.toString 必须掩码 token")
        assertFalse(ok.toString().contains(token), "结果对象也不能带 token")
        assertTrue(client.toString().contains("hasToken=true"), "只暴露「有没有」，不暴露值")
    }

    @Test
    fun aThrownMessageThatEchoesTheTokenIsRedacted() = runBlocking {
        val client = client {
            throw IllegalStateException("request failed while sending Bearer $token")
        }

        val result = client.get("/admin/api/skills", SkillList.wireSerializer)

        val failure = result as? Failure
            ?: throw AssertionError("传输异常应落 Failure，实际 $result")
        assertFalse(failure.message.contains(token), "异常文案里回显的 token 也必须在进结果前擦掉")
        assertTrue(failure.message.contains("***"), "被擦掉的位置要有可见标记")
    }
}
