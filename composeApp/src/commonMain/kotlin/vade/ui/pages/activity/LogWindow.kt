package vade.ui.pages.activity

import vade.ui.protocol.TaskLogTailParams
import vade.ui.protocol.TaskLogTailResult

internal const val MAX_LOG_ROWS = 200
internal const val MAX_LOG_BYTES = 65_536

/** No paths or arbitrary task IDs come from the view. This is the list grant, not an auth token. */
internal fun ActivityEntry.tailRequest(cursor: String?): TaskLogTailParams {
    require(logAvailable && id.isNotBlank())
    require(cursor == null || cursor.isNotBlank())
    return TaskLogTailParams(
        taskId = id,
        lines = MAX_LOG_ROWS,
        maxBytes = MAX_LOG_BYTES,
        cursor = cursor,
        follow = cursor != null,
        waitMs = if (cursor == null) 0 else 3_000,
    )
}

/** The displayed tail, never a transcript. Dropped/paused rows are not kept in a second buffer. */
internal data class LogWindow(
    val rows: List<String> = emptyList(),
    val cursor: String? = null,
    val eof: Boolean = false,
    val clipped: Boolean = false,
    val lost: Boolean = false,
    val unseen: Boolean = false,
) {
    fun append(result: TaskLogTailResult, paused: Boolean): LogWindow {
        if (unseen) return this
        if (paused && (result.lines.isNotEmpty() || result.lost || result.truncated != null)) {
            // Stop polling as soon as the badge is lit. Resume with one fresh tail, not an unbounded backlog.
            return copy(unseen = true)
        }
        var clippedRows = clipped || result.truncated != null || result.lines.size > MAX_LOG_ROWS
        val reverse = mutableListOf<String>()
        var budget = MAX_LOG_BYTES
        fun keep(raw: String): Boolean {
            val bytes = raw.encodeToByteArray()
            if (bytes.size <= budget) {
                reverse += raw
                budget -= bytes.size
                return true
            }
            clippedRows = true
            if (reverse.isEmpty()) {
                var end = MAX_LOG_BYTES
                while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end--
                reverse += bytes.decodeToString(endIndex = end)
                budget = 0
            }
            return false
        }
        for (line in result.lines.takeLast(MAX_LOG_ROWS).asReversed()) {
            val stream = when (line.stream) {
                "stdout", "stderr", "core" -> line.stream
                else -> "log"
            }
            // Neither ANSI/OSC nor embedded bidi controls are UI commands. One record = one logical row.
            val raw = line.text.take(MAX_LOG_BYTES)
            if (raw.length < line.text.length) clippedRows = true
            val safe = buildString {
                append("[$stream] ")
                for (c in raw) append(
                    when (c) {
                        in '\u0000'..'\u001f', in '\u007f'..'\u009f',
                        in '\u2028'..'\u202e', in '\u2066'..'\u2069' -> ' '
                        else -> c
                    },
                )
            }
            if (!keep(safe)) {
                budget = 0
                break
            }
        }
        if (!result.lost) for (row in rows.asReversed()) {
            if (reverse.size == MAX_LOG_ROWS || !keep(row)) {
                clippedRows = true
                break
            }
        }
        return LogWindow(
            rows = reverse.asReversed(),
            cursor = result.cursor?.takeIf { it.isNotBlank() && it.length <= 1_024 },
            eof = result.eof,
            clipped = clippedRows,
            lost = lost || result.lost,
        )
    }
}
