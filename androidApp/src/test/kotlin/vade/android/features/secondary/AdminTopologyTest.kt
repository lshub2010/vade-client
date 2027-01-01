package vade.android.features.secondary

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AdminTopologyTest {
    private fun node(
        id: String = "com.example.memory#one", state: String = "online",
        revoked: JsonElement? = JsonPrimitive(false), count: JsonElement? = JsonPrimitive(3),
    ) = buildJsonObject {
        put("id", id); put("kind", "module"); put("state", state)
        if (revoked != null) put("revoked", revoked)
        if (count != null) put("tool_count", count)
        put("last_seen", 123456789); put("auth_mode", "device_key")
        put("endpoint", "not-for-display"); putJsonArray("tool_names") { add("not-for-display") }
    }

    private fun parse(vararg items: JsonElement) =
        parseAdminNodes(buildJsonObject { put("items", JsonArray(items.toList())) })

    @Test fun emptySnapshotIsDistinctFromInvalidOrDuplicateRows() {
        assertTrue(parse().isEmpty())
        assertThrows(UserIssue::class.java) { parseAdminNodes(JsonObject(emptyMap())) }
        assertThrows(UserIssue::class.java) { parse(JsonNull) }
        assertThrows(UserIssue::class.java) { parse(node(), node()) }
        assertThrows(UserIssue::class.java) { parse(node(id = "bad\nname")) }
    }

    @Test fun noGuessingFromKindAuthOrTimeAndNoImplicitPresenceForRevokedRows() {
        assertEquals("在线", parse(node()).single().status)
        assertEquals("离线", parse(node(state = "offline")).single().status)
        for (s in listOf("pending", "degraded", "rejected", "new-state", "ONLINE"))
            assertEquals("状态未知", parse(node(state = s)).single().status)
        for (v in listOf(JsonPrimitive(true), JsonPrimitive("false"), JsonNull, null))
            assertEquals("状态未知", parse(node(revoked = v)).single().status)
    }

    @Test fun rolesComeOnlyFromCapabilitiesAndToolCountIsNotAnArrayLength() {
        assertTrue(parse(node()).single().roles.isEmpty())
        val item = JsonObject(node() + mapOf("kind" to JsonPrimitive("device"), "capabilities" to
            buildJsonArray { add("tools"); add("model"); add("tools"); add("future-feature") }))
        val row = parse(item).single()
        assertEquals("设备", row.kind)
        assertEquals(listOf("工具", "模型"), row.roles)
        assertEquals(3, row.toolCount)
        assertFalse(row.toString().contains("not-for-display"))
        assertFalse(row.toString().contains("device_key"))
        assertFalse(row.toString().contains("123456789"))
        assertEquals(0, parse(node(count = JsonPrimitive(0))).single().toolCount)
        for (v in listOf(JsonPrimitive("3"), JsonPrimitive(-1), JsonPrimitive(1.5), JsonNull, null))
            assertNull(parse(node(count = v)).single().toolCount)
    }
}
