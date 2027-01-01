package vade.ui.module

import kotlinx.serialization.json.*
import kotlin.test.*
import vade.ui.protocol.*

class PageApprovalTest {
    private val args = buildJsonObject { put("format", "plain") }
    private val second = ToolCallParams("module", "inst", "page", "read", args, "client", "s", "call", "request")
    private val offer = ApprovalOffer("request", "module/read", args, "high", 5_000L,
        "sha256:b584ec093d46c1568b82ac43b20f48d95407a77e74cc5b1a9b58df3405524297")

    @Test fun textInputAppliesScalarLimitEvenWithoutAnExplicitLength() {
        assertEquals("hello", boundedModuleInput("hello", 0))
        assertEquals("中😀", boundedModuleInput("中😀👋", 2))
        assertEquals("hello", boundedModuleInput("hello\ud800world", 50))
        assertEquals("😀".repeat(4096), boundedModuleInput("😀".repeat(4097), 0))
    }

    @Test fun pythonSortedUnicodeDigest() {
        val data = Json.parseToJsonElement("""{"z":1,"a":[{"😀":true,"\ue000":null},"中文\n"]}""").jsonObject
        assertEquals("sha256:e90c87b4eb1512f5c2cb10127d77b79f7b5917f24cc2256b60bf36077156cfef", pageArgsDigest(data))
    }

    @Test fun refuseUnqualifiedPartialAndWrongReceipts() {
        assertTrue(matchesPageApproval(second, offer, 4999L))
        assertFalse(matchesPageApproval(second, offer, 5000L))
        for (bad in listOf(
            offer.copy(argsDigest = null), offer.copy(args = JsonNull),
            offer.copy(tool = "read"), offer.copy(tool = "other/read"), offer.copy(tool = "a/module/read"),
            offer.copy(requestId = ""), offer.copy(expiresAt = null), offer.copy(risk = "unknown"),
            offer.copy(argsDigest = "sha256:bogus"), offer.copy(args = buildJsonObject { put("format", "rich") }),
        )) assertFalse(matchesPageApproval(second, bad, 0L))
        for (bad in listOf(second.copy(sessionId = null), second.copy(approvalId = null), second.copy(callId = " ")))
            assertFalse(matchesPageApproval(bad, offer, 0L))
    }

    @Test fun aClippedPageOfferIsNotAReviewEvenIfItLooksLikeTheExpectedObject() {
        val original = buildJsonObject {
            put("request_id", offer.requestId)
            put("tool", offer.tool)
            put("args", args)
            put("risk", "high")
            put("expires_at", 5_000L)
            put("args_digest", offer.argsDigest)
        }
        assertTrue(matchesPageApproval(second, ApprovalOffer.fromJson(original), 0))
        for ((key, flag) in listOf(
            "args_truncated" to JsonPrimitive(true), "truncated" to JsonPrimitive(true),
            "args_omitted_chars" to JsonPrimitive(1), "omitted_chars" to JsonPrimitive(1),
        )) {
            val clipped = ApprovalOffer.fromJson(JsonObject(original + (key to flag)))
            assertFalse(matchesPageApproval(second, clipped, 0))
        }
    }

    @Test fun failClosedOnUnboundOrConflictingTerminalOutput() {
        val result = ToolCallResult("call", "ok", null, args, null)
        assertSame(result, verifiedPageResult(result, "call"))
        for (bad in listOf(
            result.copy(status = "approval_required"), result.copy(status = "future"),
            result.copy(approval = offer), result.copy(result = null), result.copy(callId = "other"),
            result.copy(status = "failed"), result.copy(error = ToolCallError("false", "ignored", false)),
        )) assertFailsWith<VadeException> { verifiedPageResult(bad, "call") }
    }
}
