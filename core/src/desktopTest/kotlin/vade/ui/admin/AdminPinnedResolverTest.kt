package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject

/** Synthetic credentials and MockEngine only. No platform preferences, device keys or live HTTP. */
class AdminPinnedResolverTest {
    private val address = "https://admin.example:8444"
    private val path = "/admin/api/devices"
    private val invite = "vade://bind?h=admin.example:8444&fp=0123456789abcdef&t=ABCD2345EFGH6789JKLM2345PQ&v=1"

    @Test fun nativeOnlyCertificatePinSurvivesParsingAndCannotEnterTheUnpinnedPlan() {
        val raw = "$invite&tls=0001020304050607"
        assertEquals("0001020304050607", parseBindUri(raw)?.tlsPin)
        assertIs<AdminBindPlan.Invalid>(planAdminBind(AdminBindForm(raw, password = "mock-password")))
        assertIs<AdminBindPlan.Ready>(planAdminBind(AdminBindForm(invite, password = "mock-password")))
        assertNull(parseBindUri("$invite&tls="))
        assertNull(parseBindUri("$invite&tls=xyz"))
        assertNull(parseBindUri("$raw&tls=abcdef0123456789"))
    }

    @Test fun unavailableOwnerNeverFallsBackToGenericProvider() = runBlocking {
        val cases = listOf<suspend () -> String?>({ null }, { " " }, { error("locked") })
        for (resolve in cases) {
            var count = 0
            var fallback = 0
            val http = HttpClient(MockEngine { count++; respond("{}") })
            val client = AdminClient(address, { fallback++; "stale" }, http, resolveForRequest = resolve)
            try {
                assertEquals(AdminResult.Unauthorized, client.get(path, JsonObject.serializer()))
                assertEquals(0, fallback)
                assertEquals(0, count)
            } finally { client.close() }
        }
    }

    @Test fun statusChecksDoNotRefreshOrTransmitAnd401DoesNotReplay() = runBlocking {
        var count = 0
        var resolutions = 0
        val rejections = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            count++
            assertEquals("Bearer mock-renewed", request.headers[HttpHeaders.Authorization])
            respond("{}", HttpStatusCode.Unauthorized)
        })
        val client = AdminClient(address, { null }, http, resolveForRequest = { resolutions++; "mock-renewed" },
            rejectedToken = { rejections += it })
        try {
            assertFalse(client.hasToken)
            assertFalse(client.toString().contains("mock-renewed"))
            assertEquals(0, resolutions)
            val response = client.send(HttpMethod.Post, path, JsonObject.serializer(), JsonObject(emptyMap()))
            assertEquals(AdminResult.Unauthorized, response)
            assertEquals(1, resolutions)
            assertEquals(1, count)
            assertEquals(listOf("mock-renewed"), rejections)
        } finally { client.close() }
    }

    @Test fun forbiddenDoesNotInvalidateOwner() = runBlocking {
        var rejected = false
        val http = HttpClient(MockEngine { respond("{}", HttpStatusCode.Forbidden) })
        val client = AdminClient(address, { null }, http, resolveForRequest = { "mock" }, rejectedToken = { rejected = true })
        try {
            assertEquals(AdminResult.Forbidden, client.get(path, JsonObject.serializer()))
            assertFalse(rejected)
        } finally { client.close() }
    }

    @Test fun resolverCancellationEscapesWithoutSending() = runBlocking {
        var count = 0
        val http = HttpClient(MockEngine { count++; respond("{}") })
        val client = AdminClient(address, { "stale" }, http, resolveForRequest = { throw CancellationException() })
        try {
            assertFailsWith<CancellationException> { client.get(path, JsonObject.serializer()) }
            assertEquals(0, count)
        } finally { client.close() }
    }
}
