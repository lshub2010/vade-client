package vade.ui.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** An omitted or clipped argument is not a complete review, even when it still parses as JSON. */
internal fun JsonObject.hasCompleteApprovalArgs(): Boolean =
    ("args_truncated" !in this || boolStrict("args_truncated") == false) &&
        ("truncated" !in this || boolStrict("truncated") == false) &&
        ("args_omitted_chars" !in this || lngStrict("args_omitted_chars") == 0L) &&
        ("omitted_chars" !in this || lngStrict("omitted_chars") == 0L)

fun TurnApprovalRequiredPayload.canReview(session: String, now: Long): Boolean =
    session.isNotBlank() && sessionId == session && requestId.isNotBlank() &&
        turnId.isNotBlank() && !turnId.startsWith("page:") &&
        tool.isNotBlank() && args is JsonObject && risk in setOf("low", "medium", "high") &&
        expiresAt > now

/** Data validation only. A parsed snapshot is never evidence of a native approval lease. */
fun VadeSnapshot.pendingTurnApprovals(owner: String, now: Long): List<TurnApprovalRequiredPayload> {
    return uniquePendingRows(owner).filter { it.canReview(owner, now) }
}

/** Discard any supplied arguments, even if a legacy peer failed to redact them. */
internal fun VadeSnapshot.pendingTurnNotices(owner: String): List<TurnApprovalRequiredPayload> =
    uniquePendingRows(owner).filter {
        it.sessionId == owner && it.requestId.isNotBlank() && it.turnId.isNotBlank() &&
            !it.turnId.startsWith("page:") && it.expiresAt > 0 && it.tool.isNotBlank()
    }.take(256).map {
        it.copy(args = kotlinx.serialization.json.JsonNull, taskName = null, taskId = null, depth = null)
    }

internal fun VadeSnapshot.uniquePendingRows(owner: String): List<TurnApprovalRequiredPayload> {
    if (owner.isBlank() || session?.id != owner || session.state == "closed") return emptyList()
    val rows = (pendingApprovals as? JsonArray)?.filterIsInstance<JsonObject>() ?: return emptyList()
    // Validate identifiers first, without discarding malformed *bodies* yet: an invalid
    // body must still invalidate every twin carrying the same well-formed identifier.
    val keyed = rows.mapNotNull { row ->
        val id = try {
            row.mustStr("request_id")
        } catch (_: PayloadDecodeException) {
            return@mapNotNull null
        }
        if (id.isBlank()) return@mapNotNull null
        id to row
    }
    val counts = keyed.groupingBy { it.first }.eachCount()
    return keyed.mapNotNull { (id, row) ->
        if (counts[id] != 1) return@mapNotNull null
        try {
            TurnApprovalRequiredPayload.fromJson(row)
        } catch (_: PayloadDecodeException) {
            null // One bad row cannot cancel recovery of the rest of the session.
        }
    }
}
