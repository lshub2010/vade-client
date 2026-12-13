package vade.android.features.chat

import vade.ui.chat.Markdown
import vade.ui.chat.MdBlock

internal data class MarkdownFrame(val blocks: List<MdBlock>, val literal: String? = null)

/**
 * Per visible assistant row, after TranscriptFrames. Only complete physical lines
 * may prove a block boundary. Formatting remains the shared parser's decision.
 * Nothing here changes the message, the clipboard source or the transcript.
 */
internal class StreamMarkdown(private val parse: (String) -> List<MdBlock> = Markdown::parse) {
    private enum class Kind { Prose, Ordered, Unordered }

    private var previous = ""
    private var start = 0
    private var line = 0
    private var cursor = 0
    private var fence: String? = null
    private var kind: Kind? = null
    private var literalOnly = false
    private val closed = mutableListOf<MdBlock>()

    fun render(text: String): MarkdownFrame {
        if (!text.startsWith(previous)) {
            start = 0; line = 0; cursor = 0
            fence = null; kind = null; literalOnly = false
            closed.clear()
        }
        previous = text
        while (!literalOnly && cursor < text.length) {
            if (cursor - start >= LIMIT || closed.size >= MAX_BLOCKS) {
                literalOnly = true
                break
            }
            val ch = text[cursor]
            if (ch != '\n' && ch != '\r') { cursor++; continue }
            if (ch == '\r' && cursor + 1 == text.length) break // possible split CRLF
            val end = cursor + if (ch == '\r' && text[cursor + 1] == '\n') 2 else 1
            completeLine(text.substring(line, cursor), end)
            line = end
            cursor = end
        }
        val tail = text.substring(start)
        val done = closed.toList()
        if (tail.isEmpty()) return MarkdownFrame(done)
        // A half-written row must not make the table toggle between a grid and text.
        // An exceptionally long block stays literal until the normal terminal render.
        if (literalOnly || tail.length > LIMIT || (fence == null && '|' in tail)) {
            return MarkdownFrame(done, tail)
        }
        val open = parse(tail)
        if (tail.isNotBlank() && open.all { it is MdBlock.Paragraph && it.runs.isEmpty() }) {
            return MarkdownFrame(done, tail)
        }
        return MarkdownFrame(done + open)
    }

    private fun completeLine(raw: String, end: Int) {
        val t = raw.trim()
        val marker = fence
        when {
            marker != null -> if (t.startsWith(marker)) seal(end)
            t.isEmpty() -> seal(end)
            t.startsWith("```") || t.startsWith("~~~") -> {
                seal(line)
                fence = t.take(3)
            }
            HEADING.matches(t) -> {
                seal(line)
                seal(end)
            }
            else -> {
                val list = LIST_ITEM.matchEntire(raw)
                val next = when {
                    list == null -> Kind.Prose
                    list.groupValues[2].isNotEmpty() -> Kind.Ordered
                    else -> Kind.Unordered
                }
                if (next != kind) seal(line)
                kind = next
            }
        }
    }

    private fun seal(end: Int) {
        if (end > start) {
            val raw = previous.substring(start, end)
            if (raw.isNotBlank()) closed += parse(raw)
            start = end
        }
        fence = null
        kind = null
    }

    private companion object {
        const val LIMIT = 8_192
        const val MAX_BLOCKS = 256
        // Mirror only the line classifier in Markdown.kt; prefix parity tests guard drift.
        val HEADING = Regex("^(#{1,4})\\s+(.*)$")
        val LIST_ITEM = Regex("^\\s*([-*+]|(\\d{1,3})[.)])\\s+(.*)$")
    }
}

/** Keep the terminal allowlist exactly as before. No link can be activated mid-stream. */
internal fun markdownUrl(value: String?, interactive: Boolean): String? =
    value?.takeIf { interactive && (it.startsWith("https://") || it.startsWith("http://")) }
