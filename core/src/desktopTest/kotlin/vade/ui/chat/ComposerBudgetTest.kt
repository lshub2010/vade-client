package vade.ui.chat

import kotlin.test.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

class ComposerBudgetTest {
    @Test
    fun counterUsesTheCoreUnicodeBoundaryAndNeverTruncates() {
        assertNull(ComposerBudget.forText("😀".repeat(29_999)))
        assertEquals("30000 / 32000", ComposerBudget.forText("界".repeat(30_000))?.hint)
        assertFalse(checkNotNull(ComposerBudget.forText("😀".repeat(32_000))).overLimit)
        assertEquals("32001 / 32000 · 请拆分为 2 条或更多消息",
            ComposerBudget.forText("😀".repeat(32_000) + "字")?.hint)
        assertTrue(checkNotNull(ComposerBudget.forText("字".repeat(64_001))).hint.contains("3 条"))
    }

    @Test
    fun directAndKeyboardSubmitGuardsPreserveTextAndAttachments() {
        val drafts = DraftStore()
        val chat = ChatState("budget", drafts = drafts)
        try {
            val text = "😀".repeat(32_000)
            chat.updateDraft(text)
            assertTrue(chat.canSend)
            chat.attach()
            val before = chat.items.toList()
            val staged = chat.staged.toList()
            chat.updateDraft(text + "尾")
            assertFalse(chat.canSend)
            assertNull(chat.submit())
            assertEquals(before, chat.items)
            assertEquals(staged, chat.staged)
            assertEquals(text + "尾", drafts.load("budget"))
            chat.updateDraft(text)
            assertTrue(chat.canSend)
            assertFalse(checkNotNull(chat.draftBudget).overLimit)
        } finally { chat.dispose() }
    }

    @Test
    fun editingAndOfflineReplayCannotBypassTheLimit() = runBlocking {
        val gateway = object : ChatTurnGateway by InMemoryTurnGateway() {
            override val synthetic = false
            override fun transcript() = ChatTranscriptSource.ofSnapshot({
                ChatHistory(listOf(
                    ChatMessage("first", ChatRole.User, listOf(ContentPart.Text("unchanged"))),
                    ChatMessage("answer", ChatRole.Assistant, listOf(ContentPart.Text("answer"))),
                ))
            }, { emptyFlow() })
        }
        val chat = ChatState("s", turns = gateway, drafts = DraftStore())
        try {
            assertTrue(chat.loadHistory())
            val text = "字".repeat(40_000)
            assertTrue(chat.startEdit("first"))
            chat.updateEditDraft(text)
            assertFalse(chat.canConfirmEdit)
            assertFalse(chat.confirmEdit())
            assertEquals(text, chat.editDraft)
            assertEquals("unchanged", chat.messages.first().bodyText)
            chat.updateEditDraft("改好")
            assertTrue(chat.canConfirmEdit)
            assertNull(chat.editBudget)
            chat.cancelEdit()
            val error = assertFailsWith<VadeException> { chat.submitPendingText("once", text) }
            assertEquals(VadeErrorCodes.INVALID_ARGUMENT, error.code)
            chat.updateDraft("still editable")
            assertTrue(chat.canSend)
        } finally { chat.dispose() }
    }
}
