package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ManagementDevicesTest {
    private val local = "01".repeat(8)
    private val peer = "02".repeat(8)
    private val path = "/admin/api/devices"
    private fun signed(engine: MockEngine) = AdminClient("https://fixture.invalid", { "signed" },
        HttpClient(engine), resolveForRequest = { "signed" })

    private fun row(id: String, label: String = "Test", hardware: Boolean = false, enrolled: Int = 1) =
        """{"device_id":"$id","fp8":"$id","label":"$label","alg":"${if (hardware) "p256" else "ed25519"}","hardware_backed":$hardware,"attested":false,"added_at":$enrolled,"last_used_at":3.4,"added_from_ip":"not-for-display"}"""

    private fun page(vararg items: String) = """{"items":[${items.joinToString()}],"max":5}"""

    @Test fun onlySignedOwnersSeeAnUnambiguousDirectoryAndHardwareIsNotAttested() = runBlocking {
        val client = signed(MockEngine { respond(page(row(peer, hardware = true), row(local))) })
        val old = AdminClient("https://fixture.invalid", { "static" }, HttpClient(MockEngine { error("unused") }))
        try {
            assertNull(HttpAdminApi(old).managementDevices)
            val access = checkNotNull(HttpAdminApi(client).managementDevices)
            val form = ManagementDevices(access, local) { true }
            form.refresh()
            assertEquals(5, form.maximum)
            assertEquals(local, form.rows.first().id)
            assertTrue("软件密钥" in form.rows.first().protection)
            assertTrue("未核验" in form.rows.last().protection)
            assertTrue("1970-01-01 00:00:03 UTC" in form.rows.last().times)
            assertFalse(form.canPropose(form.rows.first()))
            form.propose(form.rows.first())
            assertNull(form.question)
            val stale = form.rows.last()
            form.refresh()
            assertFalse(form.canPropose(stale))
            form.propose(form.rows.last())
            assertTrue(peer in form.question.orEmpty())
            assertFalse("not-for-display" in form.question.orEmpty())
            form.cancel()
            assertFalse(form.confirm())
            form.dispose()
            assertTrue(form.rows.isEmpty())
        } finally { client.close(); old.close() }
    }

    @Test fun missingOwnerAndDuplicateRowsNeverBecomeInteractive() = runBlocking {
        var n = 0
        val client = signed(MockEngine {
            respond(when (++n) {
                1 -> page(row(peer))
                2 -> page(row(local), row(peer), row(peer))
                else -> page(row(local), row(peer).replace("ed25519", "unknown"))
            })
        })
        try {
            val form = ManagementDevices(checkNotNull(HttpAdminApi(client).managementDevices), local) { true }
            repeat(3) {
                form.refresh()
                assertTrue(form.rows.isEmpty())
                assertNotNull(form.notice)
            }
        } finally { client.close() }
    }

    @Test fun refreshedRegistrationAndRetiredOwnersStopTheActionBeforeAnyWrite() = runBlocking {
        var reads = 0
        var active = true
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond(page(row(local), row(peer, enrolled = ++reads)))
        }
        val client = signed(engine)
        try {
            val form = ManagementDevices(checkNotNull(HttpAdminApi(client).managementDevices), local) { active }
            form.refresh()
            form.propose(form.rows.last())
            assertFalse(form.confirm())
            assertTrue("未提交" in form.notice.orEmpty())
            form.refresh()
            form.propose(form.rows.last())
            active = false
            assertFalse(form.confirm())
            assertEquals(3, engine.requestHistory.size)
        } finally { client.close() }
    }

    @Test fun aConfirmedSelfRevocationIsHandedOffOnceOnlyToAnOwnerSupportingLocalRetirement() = runBlocking {
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Get) respond(page(row(local), row(peer)))
            else {
                assertEquals(HttpMethod.Post, request.method)
                assertEquals("$path/$local/revoke", request.url.encodedPath)
                assertEquals("{}", (request.body as TextContent).text)
                respond("""{"ok":true}""")
            }
        }
        val client = signed(engine)
        try {
            val form = ManagementDevices(checkNotNull(HttpAdminApi(client).managementDevices), local,
                allowSelf = true) { true }
            form.refresh()
            form.propose(form.rows.first())
            assertTrue("本机" in form.question.orEmpty())
            assertTrue(form.confirm())
            assertFalse(form.confirm())
            assertTrue(form.rows.isEmpty())
            assertEquals(3, engine.requestHistory.size)
        } finally { client.close() }
    }
}
