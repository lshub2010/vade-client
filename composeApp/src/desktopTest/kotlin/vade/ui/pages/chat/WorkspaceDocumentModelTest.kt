package vade.ui.pages.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import vade.ui.chat.MdBlock

class WorkspaceDocumentModelTest {
    @Test fun proseHeadingAndInlineMathKeepOrderAndStyle() {
        val source = "# Ratio\n\n**Value** \\(x_i^2\\) then $\\frac{a}{b}$."
        val doc = WorkspaceDocumentModel.parse(source)
        assertIs<MdBlock.Heading>((doc.blocks.first() as DocumentBlock.MarkdownBlock).block)
        val text = (doc.blocks[1] as DocumentBlock.MarkdownBlock).block as MdBlock.Paragraph
        val spans = text.runs.flatMap(doc::inlineParts)
        assertEquals(listOf("x_i^2", "\\frac{a}{b}"), spans.mapNotNull { it.second?.tex })
        assertTrue(spans.first().first.bold)
        assertEquals("Value \\(x_i^2\\) then $\\frac{a}{b}$.", spans.joinToString("") { it.first.text })
    }

    @Test fun fencedAndInlineCodeDoNotBecomeMath() {
        val source = "```kt\n  val s = \"\$x\$\"\n\n```\n\nUse `\$z\$` or \$y\$"
        val doc = WorkspaceDocumentModel.parse(source)
        val code = (doc.blocks.first() as DocumentBlock.MarkdownBlock).block as MdBlock.Code
        assertEquals("kt", code.lang)
        assertEquals("  val s = \"\$x\$\"\n", code.code)
        assertEquals(listOf("y"), doc.math.map { it.tex })
    }

    @Test fun multilineDisplayMathAndSafeLiteralFallback() {
        val doc = WorkspaceDocumentModel.parse("before\n$$\n\\sqrt{b^2-4ac}\n$$\nafter")
        assertEquals("\\sqrt{b^2-4ac}", (doc.blocks[1] as DocumentBlock.Equation).formula.tex)
        assertIs<DocumentBlock.Literal>(WorkspaceDocumentModel.parse("$$\n\\frac{1}{2}").blocks.single())
        assertIs<DocumentBlock.Literal>(WorkspaceDocumentModel.parse("$$\\href{link}{text}$$").blocks.single())
        assertIs<DocumentBlock.Literal>(WorkspaceDocumentModel.parse("x".repeat(32_769)).blocks.single())
    }

    @Test fun pipeTablePreservesInlineCodeAndMathWithoutTreatingProseAsRows() {
        val doc = WorkspaceDocumentModel.parse("| Symbol | Value |\n| :--- | ---: |\n| `a|b` | \\(x^2\\) |")
        val rows = assertIs<DocumentBlock.Table>(doc.blocks.single()).rows
        assertEquals(2, rows.size)
        assertEquals("a|b", rows[1][0].single().text)
        assertTrue(rows[1][0].single().code)
        assertEquals("x^2", rows[1][1].flatMap(doc::inlineParts).single().second?.tex)
        assertIs<DocumentBlock.MarkdownBlock>(WorkspaceDocumentModel.parse("a | b").blocks.single())
    }

    @Test fun commandsAndNestedWorkAreBudgeted() {
        assertTrue(safeMath("\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}"))
        assertFalse(safeMath("\\begin{matrix}1\\end{cases}"))
        assertFalse(safeMath("\\input{x}"))
        assertFalse(safeMath("x^".repeat(80)))
        assertFalse(safeMath("{".repeat(100) + "x" + "}".repeat(100)))
        assertFalse(safeMath("\\begin{unknown}1\\end{unknown}"))
        assertTrue(WorkspaceDocumentModel.parse("Prices: \$5 and \$8.").math.isEmpty())
    }
}
