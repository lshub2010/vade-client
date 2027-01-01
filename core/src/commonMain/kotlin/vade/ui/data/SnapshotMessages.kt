package vade.ui.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ContentPart as UiContentPart
import vade.ui.chat.MessageQuote
import vade.ui.chat.MessageState
import vade.ui.chat.quoteFrom
import vade.ui.protocol.arr
import vade.ui.protocol.ContentPart as ProtocolContentPart
import vade.ui.protocol.bool
import vade.ui.protocol.str

/**
 * `ui/attach` snapshot → the UI thread (`SessionSource.messages`).
 *
 * Row shape is core's `Message.to_dict()` (`core/vade/session/models.py`):
 * `{id, session_id, turn_id, role, content, seq, name, tool_call_id, created_at,
 * partial, superseded_by, parts[]}` where parts carry the RFC-0004 §6.3 content-part
 * shapes. Rows written before `parts` existed are rendered from `content` — core
 * synthesises one text part for them (`wire_parts`), and so do we here, so both shapes
 * decode identically.
 *
 * Tool-role rows are skipped on purpose: tool cards are event-driven UI (turn.tool_call
 * / turn.tool_result), not snapshot message rows.
 */
internal fun snapshotToMessages(
    element: JsonElement?,
    sessionId: String? = null,
    turns: JsonArray? = null,
    quoted: Boolean = false,
): List<ChatMessage> {
    val rows = element as? JsonArray ?: return emptyList()
    val users = if (!quoted) emptyMap() else turns.orEmpty().mapNotNull {
        val turn = it as? JsonObject ?: return@mapNotNull null
        if (turn.str("session_id") != sessionId) return@mapNotNull null
        (turn.str("id") ?: return@mapNotNull null) to turn.str("user_message_id")
    }.toMap()
    val changed = mutableSetOf<String>()
    val messages = rows.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        if ("session_id" in row && sessionId != null && row.str("session_id") != sessionId) return@mapNotNull null
        val sameSession = quoted && sessionId != null && row.str("session_id") == sessionId
        val message = snapshotRowToMessage(row, sameSession) ?: return@mapNotNull null
        if (!sameSession) return@mapNotNull message
        if (!row.str("superseded_by").isNullOrBlank()) changed += message.id
        val turnId = row.str("turn_id")
        val source = turnId != null && turnId in users && !message.isPartial && message.id !in changed &&
            (message.role == ChatRole.Assistant || (message.role == ChatRole.User && users[turnId] == message.id))
        if (source) message.copy(quoteSource = quoteFrom(message.id, message.bodyText)) else message
    }
    if (changed.isEmpty()) return messages
    return messages.map { message ->
        val ref = message.quote
        if (ref != null && ref.messageId in changed) message.copy(quote = ref.copy(changed = true)) else message
    }
}

private fun snapshotRowToMessage(row: JsonObject, quoted: Boolean): ChatMessage? {
    val id = row.str("id") ?: return null
    val role = when (row.str("role")) {
        "user" -> ChatRole.User
        "assistant" -> ChatRole.Assistant
        "system" -> ChatRole.System
        else -> return null
    }
    val wire = ProtocolContentPart.fromJson(row["parts"])
    val parts = wire.mapNotNull(::toUiPart)
    // Malformed, duplicate or out-of-order quotes never become links. Retain the original
    // body and attachments, including a legacy peer's explicitly projected text fallback.
    val raw = row.arr("parts").orEmpty()
    val ref = (wire.firstOrNull() as? ProtocolContentPart.QuotePart)?.takeIf {
        quoted && role == ChatRole.User && raw.size in 2..20 && raw.size == wire.size &&
            wire.count { it is ProtocolContentPart.QuotePart } == 1 && it.messageId != id &&
            parts.any { p -> p !is UiContentPart.Text || p.text.isNotBlank() }
    }
    val body = if (parts.isEmpty()) {
        listOf(UiContentPart.Text(row.str("content").orEmpty()))
    } else {
        parts
    }
    val partial = row.bool("partial") == true
    return ChatMessage(
        id = id,
        role = role,
        parts = body,
        quote = ref?.let { MessageQuote(it.messageId, it.text) },
        state = if (partial) MessageState.Interrupted else MessageState.Completed,
        partialChars = if (partial) body.codePointCount() else 0,
    )
}

private fun toUiPart(part: ProtocolContentPart): UiContentPart? = when (part) {
    is ProtocolContentPart.TextPart -> UiContentPart.Text(part.text)
    is ProtocolContentPart.ImagePart -> UiContentPart.Image(
        fileId = part.fileId,
        name = part.name,
        size = part.size,
        width = part.width,
        height = part.height,
        mime = part.mime,
        sha256 = part.sha256,
    )
    is ProtocolContentPart.FilePart -> UiContentPart.File(
        fileId = part.fileId,
        name = part.name,
        size = part.size,
        mime = part.mime,
    )
    // v1 keeps audio reserved on the wire (D97) and the UI model has no audio part.
    is ProtocolContentPart.AudioPart, is ProtocolContentPart.QuotePart -> null
}

/**
 * RFC-0006 partial_chars is CODE POINTS already streamed — count code points, not
 * UTF-16 units (a low surrogate never starts a code point; common-safe arithmetic).
 */
private fun List<UiContentPart>.codePointCount(): Int =
    filterIsInstance<UiContentPart.Text>()
        .joinToString("\n") { it.text }
        .count { !it.isLowSurrogate() }
