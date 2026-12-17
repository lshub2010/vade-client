package vade.ui.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import vade.ui.data.snapshotToMessages
import vade.ui.protocol.TurnQueued

/** RFC-0022: validate before reusing the snapshot parser. Metadata only; no network work. */
internal fun TurnQueued.peerUserRow(session: String, quoted: Boolean): ChatMessage? {
    if (session.isBlank() || sessionId != session || payload.reason != "submit" || payload.turnId.isBlank()) return null
    val id = payload.userMessageId?.takeIf(String::isNotBlank) ?: return null
    val row = payload.userMessage ?: return null
    val content = row["content"] as? JsonPrimitive ?: return null
    val rowSeq = row["seq"] as? JsonPrimitive ?: return null
    if (row["id"] != JsonPrimitive(id) || row["role"] != JsonPrimitive("user") ||
        row["turn_id"] != JsonPrimitive(payload.turnId) || row["session_id"] != JsonPrimitive(session) ||
        rowSeq.isString || rowSeq.longOrNull != seq || !content.isString ||
        row["partial"] != JsonPrimitive(false) || row["superseded_by"] != JsonNull ||
        row["tool_call_id"] != JsonNull
    ) return null
    val preview = payload.userMessageTruncated
    // Oversize fallback is a plain-text preview. Ignore parts even if supplied; no
    // attachment, quote metadata or editor should treat the preview as authoritative.
    if (preview) return content.content.takeIf(String::isNotBlank)?.let {
        ChatMessage(id, ChatRole.User, listOf(ContentPart.Text(it)), badges = listOf("消息预览"),
            incompleteProjection = true)
    }
    val message = runCatching {
        snapshotToMessages(JsonArray(listOf(row)), session, quoted = quoted).singleOrNull()
    }.getOrNull() ?: return null
    if (message.role != ChatRole.User || message.isPartial ||
        (message.bodyText.isBlank() && message.attachments.isEmpty())
    ) return null
    return if (quoted) message.copy(quoteSource = quoteFrom(id, message.bodyText)) else message
}
