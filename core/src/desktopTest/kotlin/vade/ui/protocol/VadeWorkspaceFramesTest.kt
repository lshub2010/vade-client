package vade.ui.protocol

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VadeWorkspaceFramesTest {
    @Test fun scopeMustEchoAndSurvivesReconnect() = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(factory)
        client.connect()
        check(client.awaitConnected())
        val wire = factory.transports.single()
        try {
            val rejected = async {
                runCatching { client.attach(AttachParams("chat", workspaceId = "ws_a")) }
            }
            val bad = wire.awaitSent()
            assertEquals("ws_a", (VadeJson.default.parseToJsonElement(requestOf(bad).second).jsonObject["workspace_id"] as JsonPrimitive).content)
            wire.push(responseFrame(idOf(bad), """{"session_id":"chat","from_seq":1,"snapshot":null}"""))
            assertEquals(VadeErrorCodes.PROTOCOL_MISMATCH, (rejected.await().exceptionOrNull() as VadeException).code)
            wire.drainSent()
            val attached = async { client.attach(AttachParams("chat", workspaceId = "ws_a")) }
            val good = wire.awaitSent()
            wire.push(responseFrame(idOf(good), """{"session_id":"chat","workspace_id":"ws_a","from_seq":2,"snapshot":null}"""))
            assertEquals("chat", attached.await().sessionId)
            wire.close()
            waitUntil { factory.transports.size >= 2 }
            val resumed = factory.transports[1].awaitSent()
            assertEquals("ui/attach", requestOf(resumed).first)
            assertTrue(requestOf(resumed).second.contains("workspace_id"))
            assertTrue(requestOf(resumed).second.contains("ws_a"))
        } finally { client.close() }
    }

    @Test fun oldAttachHasNoWorkspaceCapabilityFieldsAndRowsAreStrict() {
        val p = AttachParams("old").toJson()
        assertFalse(p.containsKey("workspace_id"))
        assertFalse(p.containsKey("workspace_shared_origin_v1"))
        val rows = VadeJson.default.parseToJsonElement("""{"artifacts":[{"artifact_id":"id","title":"x","kind":"external"}]}""").jsonObject
        assertFailsWith<VadeException> { workspaceRows(rows, "artifacts", "artifact_id", 50) }
    }
}
