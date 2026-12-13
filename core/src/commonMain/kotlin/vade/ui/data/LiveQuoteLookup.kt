package vade.ui.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vade.ui.chat.MessageQuote
import vade.ui.chat.quoteFrom
import vade.ui.protocol.arr
import vade.ui.protocol.obj
import vade.ui.protocol.strStrict

/**
 * This is NOT a tolerant rendering decoder. Require one authoritative, unambiguous
 * final assistant text. Compare before taking the 120-scalar excerpt. No prefix,
 * trim, Markdown, case folding, synthetic row id or fallback to a different turn.
 */
internal fun verifiedLiveQuote(
    snapshot: JsonObject,
    session: String,
    turn: String,
    text: String,
): MessageQuote? {
    val queue = checkNotNull(snapshot.obj("queue"))
    check(queue["running"] == JsonNull && queue.arr("pending")?.isEmpty() == true &&
        snapshot.arr("pending_inputs")?.isEmpty() == true &&
        snapshot.arr("pending_approvals")?.isEmpty() == true &&
        snapshot["running_partial"].absentOrNull() &&
        listOf("truncated", "pending_truncated", "content_truncated").all {
            it !in snapshot || snapshot[it] == JsonPrimitive(false)
        })
    if (turn.isBlank() || session.isBlank() || text.isBlank() ||
        snapshot.obj("session")?.strStrict("id") != session) return null
    val turns = snapshot.arr("turns") ?: return null
    val sourceTurn = turns.filterIsInstance<JsonObject>().singleOrNull { it.strStrict("id") == turn }
        ?: return null
    if (sourceTurn.strStrict("session_id") != session || sourceTurn.strStrict("state") != "completed" ||
        !sourceTurn["superseded_by"].absentOrNull()) return null
    val rows = snapshot.arr("messages")?.filterIsInstance<JsonObject>() ?: return null
    val row = rows.singleOrNull { it.strStrict("turn_id") == turn && it.strStrict("role") == "assistant" }
        ?: return null
    val id = row.strStrict("id") ?: return null
    if (row.strStrict("session_id") != session || rows.count { it.strStrict("id") == id } != 1 ||
        row["partial"] != JsonPrimitive(false) || !row["superseded_by"].absentOrNull() ||
        !row["tool_call_id"].absentOrNull() || row.strStrict("content") != text) return null
    if ("parts" in row) {
        val parts = row["parts"] as? JsonArray ?: return null
        val body = parts.map {
            val part = it as? JsonObject ?: return null
            if (part.strStrict("type") != "text") return null
            part.strStrict("text") ?: return null
        }.joinToString("\n")
        if (body != text) return null
    }
    return quoteFrom(id, text)
}

private fun kotlinx.serialization.json.JsonElement?.absentOrNull() = this == null || this == JsonNull
