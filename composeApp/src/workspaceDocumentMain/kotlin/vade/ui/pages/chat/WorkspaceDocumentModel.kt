package vade.ui.pages.chat

import vade.ui.chat.Markdown
import vade.ui.chat.MdBlock
import vade.ui.chat.MdRun

internal data class Formula(val tex: String, val source: String)
internal sealed interface DocumentBlock {
    data class MarkdownBlock(val block: MdBlock) : DocumentBlock
    data class Equation(val formula: Formula) : DocumentBlock
    data class Table(val rows: List<List<List<MdRun>>>) : DocumentBlock
    data class Literal(val source: String) : DocumentBlock
}

internal data class WorkspaceDocumentModel(
    val blocks: List<DocumentBlock>,
    val math: List<Formula>,
) {
    fun inlineParts(run: MdRun): List<Pair<MdRun, Formula?>> {
        if (math.isEmpty() || MARK !in run.text) return listOf(run to null)
        val result = mutableListOf<Pair<MdRun, Formula?>>()
        var start = 0
        for (token in TOKEN.findAll(run.text)) {
            val formula = math.getOrNull(token.groupValues[1].toIntOrNull() ?: -1) ?: continue
            if (token.range.first > start) result += run.copy(text = run.text.substring(start, token.range.first)) to null
            result += run.copy(text = formula.source) to formula
            start = token.range.last + 1
        }
        if (start < run.text.length) result += run.copy(text = run.text.substring(start)) to null
        return result
    }

    companion object {
        private const val MARK = '\uFFFC'
        private val TOKEN = Regex("\uFFFC([0-9]{1,2})\uFFFC")
        private const val MAX_MATH = 48
        private val FENCE = Regex("^(`{3,}|~{3,})(.*)$")

        fun parse(source: String): WorkspaceDocumentModel {
            // No reserved-marker collision, excessive object trees, or repeated token scans.
            if (MARK in source || source.length > 32_768 || source.count { it == '\n' } > 400)
                return WorkspaceDocumentModel(listOf(DocumentBlock.Literal(source)), emptyList())
            val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            if (lines.any { it.length > 4096 })
                return WorkspaceDocumentModel(listOf(DocumentBlock.Literal(source)), emptyList())
            val blocks = mutableListOf<DocumentBlock>()
            val formulas = mutableListOf<Formula>()
            val prose = mutableListOf<String>()
            var formulaCount = 0
            fun flush() {
                if (prose.isEmpty()) return
                Markdown.parse(prose.joinToString("\n")).forEach { blocks += DocumentBlock.MarkdownBlock(it) }
                prose.clear()
            }
            fun mask(line: String): String {
                val out = StringBuilder()
                var i = 0
                while (i < line.length) {
                    if (line[i] == '`') {
                        var size = 1
                        while (i + size < line.length && line[i+size] == '`') size++
                        val end = line.indexOf("`".repeat(size), i + size)
                        val next = if (end < 0) line.length else end + size
                        out.append(line.substring(i, next)); i = next; continue
                    }
                    val paren = line.startsWith("\\(", i)
                    val dollar = line[i] == '$' && line.getOrNull(i+1)?.isWhitespace() == false && line.getOrNull(i+1) != '$'
                    if (!paren && !dollar) {
                        val next = if (line[i] == '\\' && i+1 < line.length) i+2 else i+1
                        out.append(line.substring(i, next)); i = next; continue
                    }
                    val openLen = if (paren) 2 else 1
                    val close = if (paren) "\\)" else "$"
                    var end = i + openLen
                    while (end < line.length && end-i <= 770) {
                        if (line.startsWith(close, end) && (paren || (end > i+1 &&
                                    !line[end-1].isWhitespace() && line.getOrNull(end+1)?.isDigit() != true))) break
                        end += if (line[end] == '\\' && end+1 < line.length) 2 else 1
                    }
                    if (end >= line.length || !line.startsWith(close, end) || end-i > 770) {
                        out.append(line.substring(i, i + openLen)); i += openLen; continue
                    }
                    val raw = line.substring(i, end + close.length)
                    val tex = line.substring(i+openLen, end)
                    if (formulaCount < MAX_MATH && safeMath(tex)) {
                        out.append(MARK).append(formulas.size).append(MARK)
                        formulas += Formula(tex, raw); formulaCount++
                    } else out.append(raw)
                    i = end + close.length
                }
                return out.toString()
            }
            var index = 0
            while (index < lines.size) {
                val line = lines[index]
                val trimmed = line.trim()
                val fence = FENCE.matchEntire(trimmed)
                if (fence != null) {
                    flush()
                    val marker = fence.groupValues[1]
                    val lang = fence.groupValues[2].trim()
                    val start = ++index
                    while (index < lines.size) {
                        val end = lines[index].trim()
                        if (end.length >= marker.length && end.all { it == marker[0] }) break
                        index++
                    }
                    val code = lines.subList(start, index).joinToString("\n")
                    blocks += DocumentBlock.MarkdownBlock(MdBlock.Code(lang.take(40), code))
                    if (index < lines.size) index++
                    continue
                }
                // A pipe row alone is just prose. Only recognize a table when a complete
                // delimiter row establishes the column count. Escaped/code pipes are data.
                val columns = tableCells(line)
                if (columns != null && index + 1 < lines.size) {
                    val divider = tableCells(lines[index+1])
                    if (divider != null && divider.size == columns.size &&
                        divider.all { it.matches(TABLE_DIVIDER) }) {
                        flush()
                        val table = mutableListOf(columns.map { Markdown.parseInline(mask(it)) })
                        index += 2
                        while (index < lines.size && table.size < 80) {
                            val cells = tableCells(lines[index]) ?: break
                            if (cells.size != columns.size) break
                            table += cells.map { Markdown.parseInline(mask(it)) }
                            index++
                        }
                        blocks += DocumentBlock.Table(table)
                        continue
                    }
                }
                val open = when {
                    trimmed.startsWith("$$") -> "$$"
                    trimmed.startsWith("\\[") -> "\\["
                    else -> null
                }
                if (open != null) {
                    val close = if (open == "$$") "$$" else "\\]"
                    val start = index
                    if (!(trimmed.length >= 4 && trimmed.endsWith(close))) {
                        index++
                        while (index < lines.size && !lines[index].trimEnd().endsWith(close)) index++
                    }
                    flush()
                    val end = (index + 1).coerceAtMost(lines.size)
                    val raw = lines.subList(start, end).joinToString("\n")
                    val delimited = raw.trim()
                    val closed = index < lines.size && delimited.length >= 4
                    val tex = if (closed) delimited.substring(2, delimited.length-2).trim() else ""
                    if (closed && formulaCount < MAX_MATH && safeMath(tex)) {
                        blocks += DocumentBlock.Equation(Formula(tex, raw)); formulaCount++
                    } else blocks += DocumentBlock.Literal(raw)
                    index = end
                    continue
                }
                prose += mask(line)
                index++
            }
            flush()
            return WorkspaceDocumentModel(blocks, formulas)
        }
    }
}

private val TABLE_DIVIDER = Regex(":?-{3,}:?")

private fun tableCells(line: String): List<String>? {
    if ('|' !in line) return null
    val s = line.trim().removePrefix("|").removeSuffix("|")
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var i = 0
    var fence = 0
    while (i < s.length) {
        when {
            s[i] == '\\' && s.getOrNull(i+1) == '|' -> { cell.append('|'); i += 2 }
            s[i] == '`' -> {
                val start = i++
                while (i < s.length && s[i] == '`') i++
                val count = i-start
                if (fence == 0 || fence == count) fence = if (fence == 0) count else 0
                cell.append(s.substring(start, i))
            }
            s[i] == '|' && fence == 0 -> {
                cells += cell.toString().trim(); cell.clear(); i++
                if (cells.size >= 8) return null
            }
            else -> cell.append(s[i++])
        }
    }
    cells += cell.toString().trim()
    return cells.takeIf { it.size in 2..8 && fence == 0 }
}

// Mathematical typesetting only. Do not hand a general macro, style, file, link, or external
// resource command to the renderer. Conservative bounds keep layout cost finite during streaming.
private val mathWords = ("""
    frac dfrac tfrac sqrt binom sum prod int oint iint lim sin cos tan sec csc cot log ln exp
    abs min max inf sup det gcd mod pmod bmod left right big Big le leq ge geq ne neq approx
    sim simeq cong equiv propto times div cdot pm mp infinity infty partial nabla ldots cdots
    vdots ddots dots to mapsto rightarrow leftarrow leftrightarrow Rightarrow Leftarrow Leftrightarrow
    in notin subset supset subseteq supseteq cup cap emptyset varnothing forall exists land lor
    neg mid perp parallel angle degree alpha beta gamma delta epsilon varepsilon zeta eta theta
    vartheta iota kappa lambda mu nu xi omicron pi varpi rho varrho sigma varsigma tau upsilon
    phi varphi chi psi omega Gamma Delta Theta Lambda Xi Pi Sigma Upsilon Phi Psi Omega
    mathbb mathrm mathbf mathit mathcal mathsf mathtt text overline underline hat bar vec dot ddot
    quad qquad lvert rvert lVert rVert langle rangle lfloor rfloor lceil rceil operatorname
    begin end matrix pmatrix bmatrix vmatrix Vmatrix cases aligned
""").trim().split(Regex("\\s+")).toSet()
private val mathEnvironments = setOf("matrix", "pmatrix", "bmatrix", "vmatrix", "Vmatrix", "cases", "aligned")
internal fun safeMath(s: String): Boolean {
    if (s.isBlank() || s.length > 768) return false
    var depth = 0; var i = 0; var scripts = 0; var operators = 0
    val environments = mutableListOf<String>()
    while (i < s.length) {
        when (val c = s[i++]) {
            '{' -> if (++depth > 12) return false
            '}' -> if (--depth < 0) return false
            '^', '_' -> if (++scripts > 28) return false
            '\\' -> {
                if (++operators > 80 || i >= s.length) return false
                if (s[i] !in 'a'..'z' && s[i] !in 'A'..'Z') {
                    if (s[i++] !in ",;!: {}|_\\") return false
                    continue
                }
                val from = i
                while (i < s.length && (s[i] in 'a'..'z' || s[i] in 'A'..'Z')) i++
                val word = s.substring(from, i)
                if (word !in mathWords) return false
                if (word == "begin" || word == "end") {
                    val close = s.indexOf('}', i)
                    if (s.getOrNull(i) != '{' || close !in (i+1)..(i+12)) return false
                    val env = s.substring(i + 1, close)
                    if (env !in mathEnvironments) return false
                    if (word == "begin") { if (environments.size >= 3) return false; environments += env }
                    else if (environments.isEmpty() || environments.removeAt(environments.lastIndex) != env) return false
                    i = close + 1
                }
            }
            '$', '#', '%', '\u0000' -> return false
            else -> if ((c.code < 32 && !c.isWhitespace()) || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069') return false
        }
    }
    return depth == 0 && environments.isEmpty()
}
