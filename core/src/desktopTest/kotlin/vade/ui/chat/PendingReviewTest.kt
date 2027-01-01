package vade.ui.chat

import kotlinx.serialization.json.*
import kotlin.test.*
import vade.ui.protocol.VadeSnapshot
import vade.ui.protocol.pendingTurnApprovals

class PendingReviewTest {
    private val good = Json.parseToJsonElement(
        """{"request_id":"r","session_id":"s","turn_id":"t","tool":"m/read","risk":"high","args":{"value":7},"expires_at":1234}"""
    ).jsonObject
    private fun parse(vararg rows: JsonElement, owner: String = "s", now: Long = 1_000L) =
        VadeSnapshot.fromJson(buildJsonObject {
            put("session", buildJsonObject { put("id", "s"); put("state", "open") })
            put("pending_approvals", JsonArray(rows.toList()))
        }).pendingTurnApprovals(owner, now)

    @Test fun completeDetailsOnlyForTheExactLiveOwner() {
        assertEquals("r", parse(good).single().requestId)
        assertTrue(parse(good, owner = "other").isEmpty())
        assertTrue(parse(good, now = 1234).isEmpty())
        for (key in listOf("tool","turn_id","session_id","risk","args","request_id","expires_at")) {
            assertTrue(parse(JsonObject(good - key)).isEmpty(), key)
        }
    }

    @Test fun rejectClippedWrongTypeExpiredAndPageRows() {
        for ((key, bad) in listOf(
            "args_truncated" to JsonPrimitive(true), "truncated" to JsonPrimitive(true),
            "args_omitted_chars" to JsonPrimitive(1), "args_omitted_chars" to JsonPrimitive("0"),
            "args_truncated" to JsonPrimitive("false"), "args_truncated" to JsonNull,
            "tool" to JsonPrimitive(""), "turn_id" to JsonPrimitive("page:foo"),
            "expires_at" to JsonPrimitive("1234"), "expires_at" to JsonPrimitive(999),
            "session_id" to JsonPrimitive("other"), "session_id" to JsonPrimitive(14),
            "args" to JsonArray(emptyList()), "args" to JsonNull, "risk" to JsonPrimitive("unknown"),
        )) {
            assertTrue(parse(JsonObject(good + (key to bad))).isEmpty(), key)
        }
    }

    @Test fun aBadTwinSuppressesOnlyThatRequest() {
        val broken = JsonObject(good + ("expires_at" to JsonPrimitive("1234")))
        val other = JsonObject(good + ("request_id" to JsonPrimitive("other")))
        assertEquals(listOf("other"), parse(good, broken, other, JsonNull).map { it.requestId })
        assertEquals(listOf("other"), parse(broken, other).map { it.requestId })
        assertTrue(parse(good, good).isEmpty())
    }
}
