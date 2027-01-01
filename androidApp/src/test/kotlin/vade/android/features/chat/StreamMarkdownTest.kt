package vade.android.features.chat

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.Markdown
import vade.ui.chat.MdBlock

class StreamMarkdownTest {
    private fun equivalent(raw: String, frame: MarkdownFrame) {
        val actual = frame.blocks + frame.literal?.let(Markdown::parse).orEmpty()
        assertEquals(raw.takeLast(100), Markdown.parse(raw), actual)
    }

    private fun prefixes(raw: String) {
        val cache = StreamMarkdown()
        for (i in 0..raw.length) {
            val input = raw.take(i)
            equivalent(input, cache.render(input))
        }
    }

    @Test fun everyPrefixMatchesTheExistingParserAcrossSplitFencesAndLineEndings() {
        prefixes("前言\r\n```kotlin\r\nval a = 2\n\n~~~\n# not title\n- x\n```\r\n下一段🧭\r尾部")
        prefixes("### Heading\n~~~ sql\nselect\n\n'```'\n~~~\n正文\n```unfinished\nsource\n\nend")
        prefixes("### 标题\r\n**粗\r体**\n继续 _斜体_\r\n> \r\n> `代码`\r\n下划线 args_preview")
    }

    @Test fun listRunsStayTogetherUntilTheNextBlockKind() {
        val text = "- 一\n+ 二\n* 三\n1. A\n2) B\n3) C\n普通文本\n\n结尾"
        prefixes(text)
        val frame = StreamMarkdown().render(text)
        val groups = frame.blocks.filterIsInstance<MdBlock.Bullets>()
        assertEquals(listOf(false, true), groups.map { it.ordered })
        assertEquals(listOf(3, 3), groups.map { it.items.size })
    }

    @Test fun partialTableIsLiteralUntilItsParagraphIsClosed() {
        val cache = StreamMarkdown()
        val table = "| A | B |\n| :--- | ---: |\n| 1 | 2 |\n"
        for (i in 1..table.length) {
            val item = cache.render(table.take(i))
            assertEquals(table.take(i), item.literal)
            assertTrue(item.blocks.isEmpty())
        }
        val frame = cache.render(table + "\n后文")
        val first = frame.blocks.first() as MdBlock.Paragraph
        assertEquals(listOf(listOf("A", "B"), listOf("1", "2")), parseTable(first.runs.joinToString("") { it.text }))
        assertNull(parseTable("a|b\n---|---\npartial"))
        assertNull(parseTable("a\\|b\n---|---\n1|2"))
        prefixes("before\n" + table + "\n后文")
    }

    @Test fun completedBlocksAreReusedWithoutReparsing() {
        val calls = mutableListOf<String>()
        val cache = StreamMarkdown { input -> calls += input; Markdown.parse(input) }
        val prefix = "# 结论\n\n段落 **确认**。\n\n```kt\nval x = 1\n\nrun(x)\n```\n"
        val closed = cache.render(prefix).blocks
        assertEquals(3, closed.size)
        calls.clear()
        for (n in 1..100) {
            val tail = "尾".repeat(n)
            val frame = cache.render(prefix + tail)
            closed.indices.forEach { assertSame(closed[it], frame.blocks[it]) }
            assertEquals(tail, calls.last())
        }
        assertEquals(100, calls.size)
        assertTrue(calls.none { it.contains("结论") || it.contains("段落") || it.contains("run(x)") })
        assertEquals("val x = 1\n\nrun(x)", (closed.last() as MdBlock.Code).code)
    }

    @Test fun interruptionRewriteAndShorteningDiscardUnrelatedPrefix() {
        val cache = StreamMarkdown()
        val inputs = listOf("# old\n\n```kt\nold code", "## replacement\n\nbody", "##", "", "新内容", "新内容\n\n***")
        inputs.forEach { value -> equivalent(value, cache.render(value)) }
        assertEquals(Markdown.parse("独立消息"), cache.render("独立消息").blocks)
    }

    @Test fun incompleteInlineMarkersAndInertUnsupportedSyntaxSurvive() {
        val raw = "**未结束\n[文本](javascript:danger)\n<script>literal</script>\n\n[link](https://example.invalid/)\n"
        prefixes(raw)
        val frame = StreamMarkdown().render("**没有关闭")
        assertEquals("**没有关闭", (frame.blocks.single() as MdBlock.Paragraph).runs.single().text)
        assertEquals(">", StreamMarkdown().render(">").literal)
    }

    @Test fun noNewSchemesOrStreamingOpenActions() {
        for (url in listOf("https://example.invalid", "http://example.invalid")) {
            assertNull(markdownUrl(url, false))
            assertEquals(url, markdownUrl(url, true))
        }
        for (url in listOf(null, "", "javascript:alert", "data:text/plain,hello", "file:///a", "https:example.invalid")) {
            assertNull(markdownUrl(url, true))
            assertNull(markdownUrl(url, false))
        }
    }

    @Test fun oversizedOpenBlockStaysLiteralRatherThanReparsingEveryFrame() {
        val prefix = "# 首段\n\n"
        val long = "正文".repeat(5_000)
        val cache = StreamMarkdown()
        val first = cache.render(prefix + long)
        assertEquals(long, first.literal)
        val next = cache.render(prefix + long + "\n\n末段")
        assertSame(first.blocks.first(), next.blocks.first())
        assertEquals(long + "\n\n末段", next.literal)
        equivalent(prefix + long + "\n\n末段", next)
    }

    @Test fun seededMixedStreamsRoundTripAtEveryChunkBoundary() {
        val r = Random(9321)
        val tokens = listOf("# h", "#", "#### no", "  - ", "  * a", "+ b", "1) e", "002. z", "\t", " ", "",
            "> next", "_a_", " *a", "**b", "[x](#)", "~~~", "```", "```kv", "~~~ble", "🧭", "x|y", "---|---", "|", "\u2028")
        repeat(120) {
            val cache = StreamMarkdown()
            var input = ""
            repeat(20) {
                input += tokens.random(r) + listOf("\r\n", "\r", "\n", "\n\n", "").random(r)
                equivalent(input, cache.render(input))
            }
        }
    }
}
