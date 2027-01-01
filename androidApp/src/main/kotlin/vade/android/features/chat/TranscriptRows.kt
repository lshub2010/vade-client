package vade.android.features.chat

import vade.ui.chat.*

internal sealed interface TranscriptRow {
    val key: String
    data class Bubble(val message: ChatMessage) : TranscriptRow {
        override val key = "m:${message.id}"
    }
    data class Tools(val calls: List<ToolCall>) : TranscriptRow {
        override val key = "t:${calls.first().id}"
    }
}

/** Group adjacent related tools, but never bury a pending decision inside a fold. */
internal fun transcriptRows(items: List<ChatItem>): List<TranscriptRow> {
    val rows = mutableListOf<TranscriptRow>()
    val group = mutableListOf<ToolCall>()
    fun flush() {
        if (group.isNotEmpty()) rows += TranscriptRow.Tools(group.toList())
        group.clear()
    }
    for (item in items) when (item) {
        is ChatItem.Message -> {
            flush()
            rows += TranscriptRow.Bubble(item.message)
        }
        is ChatItem.Tool -> {
            val call = item.call
            val decision = call.state == ToolRunState.PendingApproval
            if (decision || group.lastOrNull()?.turnId != call.turnId || group.size >= 8) flush()
            group += call
            if (decision) flush()
        }
    }
    flush()
    return rows.asReversed()
}

internal fun quoteDraft(text: String, draft: String): String =
    text.trim().let { it.substring(0, it.offsetByCodePoints(0, minOf(120, it.codePointCount(0, it.length)))) }
        .lineSequence().joinToString("\n") { "> $it" } + "\n\n" + draft

private val tableRule = Regex(":?-{3,}:?")

/** Keep ambiguous/malformed tables as text rather than silently dropping cells. */
internal fun parseTable(text: String): List<List<String>>? {
    if (!text.contains('|') || text.contains("\\|")) return null
    val rows = text.lines().map { it.trim().removeSurrounding("|").split('|').map(String::trim) }
    val width = rows.first().size
    if (rows.size !in 2..128 || width !in 2..12 || rows.any { it.size != width }) return null
    if (!rows[1].all(tableRule::matches)) return null
    return rows.filterIndexed { index, _ -> index != 1 }
}
