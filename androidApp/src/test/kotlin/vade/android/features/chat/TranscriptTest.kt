package vade.android.features.chat

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*

class TranscriptTest {
    private fun tool(id: String, state: ToolRunState = ToolRunState.Succeeded, turn: String = "one") =
        ChatItem.Tool(ToolCall(id, turn, "read", argsPreview = "private-args", state = state,
            result = ToolResult(true, "private-results")))

    private val message = ChatItem.Message(ChatMessage("m", ChatRole.User, listOf(
        ContentPart.Text("两行\n\"Hello\""), ContentPart.File("blob-secret", "readme", 10, "text/plain"),
    )))

    @Test fun groupsAdjacentCallsAndIsolatesApprovals() {
        val rows = transcriptRows(listOf(message, tool("a"), tool("b"), tool("c", ToolRunState.PendingApproval),
            tool("d"), tool("e", turn = "two")))
        assertEquals(listOf("t:e", "t:d", "t:c", "t:a", "m:m"), rows.map { it.key })
        assertEquals(listOf("a", "b"), (rows[3] as TranscriptRow.Tools).calls.map { it.id })
        assertEquals(1, (rows[2] as TranscriptRow.Tools).calls.size)
    }

    @Test fun exportOmitsToolDetailsAndBlobIds() {
        val items = listOf(message, tool("secret-id"))
        for (json in listOf(false, true)) {
            val text = exportTranscript(items, json)
            assertFalse(text.contains("private-"))
            assertFalse(text.contains("secret"))
            assertTrue(text.contains("readme"))
            if (json) {
                val array = Json.parseToJsonElement(text).jsonArray
                assertEquals(message.message.projection, array[0].jsonObject.getValue("text").jsonPrimitive.content)
                assertEquals("tool", array[1].jsonObject.getValue("role").jsonPrimitive.content)
            }
        }
    }

    @Test fun countdownRoundsUp() {
        assertEquals(2, remaining(1001, 0))
        assertEquals(1, remaining(1001, 1000))
        assertEquals(0, remaining(1001, 1002))
    }

    @Test fun quoteIsBoundedAndPreservesDraft() {
        assertEquals("> one\n> two\n\ndraft", quoteDraft("one\ntwo", "draft"))
        assertEquals(124, quoteDraft("k".repeat(800), "").length)
    }

    @Test fun subsampleBeforeDecoding() {
        assertEquals(1, sampleSize(150, 180, 192))
        assertEquals(32, sampleSize(4800, 3200, 192))
    }

    @Test fun tablesAreRectangular() {
        assertEquals(listOf(listOf("x", "y"), listOf("1", "2")), parseTable("|x|y|\n|:---|---:|\n|1|2|"))
        assertNull(parseTable("x|y\n---|---\n1"))
        assertNull(parseTable("x|y\na|b"))
    }
}
