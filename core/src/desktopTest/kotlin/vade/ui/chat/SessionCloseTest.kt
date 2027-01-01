package vade.ui.chat

import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import vade.ui.protocol.SessionAttached
import vade.ui.protocol.SessionAttachedPayload
import vade.ui.protocol.SessionUpdated
import vade.ui.protocol.SessionUpdatedPayload
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

class SessionCloseTest {
    private class Gateway : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic = false
        override val supportsClose = true
        var history = ChatHistory(listOf(
            ChatMessage("first", ChatRole.User, listOf(ContentPart.Text("retained"))),
            ChatMessage("answer", ChatRole.Assistant, listOf(ContentPart.Text("result"))),
        ))
        override fun transcript() = ChatTranscriptSource.ofSnapshot({ history }, { emptyFlow() })
        var calls = 0
        var onClose: suspend () -> Unit = {}
        override suspend fun closeSession(sessionId: String) {
            assertEquals("s", sessionId)
            calls++
            onClose()
        }
    }

    @Test
    fun onlyExplicitConfirmationClosesKeepsHistoryAndPreservesLocalDraft() = runBlocking {
        val remote = Gateway()
        val drafts = DraftStore()
        val state = ChatState("s", turns = remote, drafts = drafts)
        try {
            assertFalse(state.confirmSessionClose())
            assertTrue(state.loadHistory())
            state.updateDraft("unfinished")
            assertTrue(state.canCloseSession)
            assertEquals(0, remote.calls)
            assertTrue(state.confirmSessionClose())
            assertEquals(1, remote.calls)
            assertTrue(state.sessionClosed)
            assertFalse(state.confirmSessionClose())
            assertEquals(listOf("retained", "result"), state.messages.map { it.bodyText })
            assertEquals("unfinished", drafts.load("s"))
            state.updateDraft("forbidden")
            assertEquals("unfinished", state.draft)
            assertFalse(state.canSend)
            assertNull(state.submit())
            assertFalse(state.startEdit("first"))
            assertFalse(state.canRegenerate("answer"))
            assertFalse(state.regenerate("answer"))
            assertNull(state.stageUpload(PendingAttachment("x", "text/plain", 1)))
            assertFailsWith<VadeException> { state.submitPendingText("id", "outbox") }
            assertTrue(state.loadHistory()) // a stale, open replay cannot resurrect a closed transcript
            assertTrue(state.sessionClosed)
        } finally { state.dispose() }
    }

    @Test
    fun closedSnapshotOrMatchingLiveEventStopsEditingNotArchiveAndNotOtherSessions() = runBlocking {
        val remote = Gateway()
        val state = ChatState("s", turns = remote, drafts = DraftStore())
        val cold = ChatState("s", turns = remote, drafts = DraftStore())
        try {
            assertTrue(state.loadHistory())
            assertTrue(state.startEdit("first"))
            fun update(id: String, value: String?) = SessionUpdatedPayload.fromJson(JsonObject(buildMap {
                put("session_id", JsonPrimitive(id)); put("by", JsonPrimitive("device_id"))
                put("archived_at", JsonPrimitive(1L))
                if (value != null) put("state", JsonPrimitive(value))
            }))
            state.applyLiveEvent(SessionUpdated(1, false, update("s", null), "s"))
            state.applyLiveEvent(SessionUpdated(2, false, update("other", "closed"), "other"))
            assertFalse(state.sessionClosed)
            state.applyLiveEvent(SessionUpdated(3, false, update("s", "closed"), "s"))
            assertTrue(state.sessionClosed)
            assertNull(state.editingId)
            assertFalse(state.confirmEdit())
            remote.history = remote.history.copy(closed = true)
            assertTrue(cold.loadHistory())
            assertTrue(cold.sessionClosed)
            assertFalse(cold.canCloseSession)
            assertEquals(0, remote.calls)
        } finally { state.dispose(); cold.dispose() }
    }

    @Test
    fun refusalIsNotSuccessAndTheNewerLiveEventWinsARequestRace() = runBlocking {
        val remote = Gateway()
        val state = ChatState("s", turns = remote, drafts = DraftStore())
        try {
            remote.history = remote.history.copy(busy = true)
            assertTrue(state.loadHistory())
            assertFalse(state.canCloseSession)
            remote.history = remote.history.copy(busy = false)
            assertTrue(state.loadHistory())
            remote.onClose = { throw VadeException(VadeErrorCodes.UNSUPPORTED, "older Core") }
            assertFalse(state.confirmSessionClose())
            assertTrue(state.allowsChanges)
            assertTrue(state.closeNotice.orEmpty().contains("不支持"))
            remote.onClose = { throw VadeException(VadeErrorCodes.INVALID_ARGUMENT, "busy",
                JsonObject(mapOf("reason" to JsonPrimitive("turn_active")))) }
            assertFalse(state.confirmSessionClose())
            assertTrue(state.closeNotice.orEmpty().contains("排队"))
            remote.onClose = { throw IllegalStateException("lost reply") }
            assertFalse(state.confirmSessionClose())
            assertTrue(state.closeNeedsReload)
            assertFalse(state.allowsChanges)
            assertTrue(state.loadHistory())
            val started = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            remote.onClose = { started.complete(Unit); released.await(); error("lost reply") }
            val pending = async { state.confirmSessionClose() }
            started.await()
            assertFalse(state.allowsChanges)
            assertFalse(state.confirmSessionClose())
            state.applyLiveEvent(SessionAttached(4, false, SessionAttachedPayload("s", 3, "closed", true, null), "s"))
            released.complete(Unit)
            assertTrue(pending.await())
            assertTrue(state.sessionClosed)
            assertFalse(state.closeNeedsReload)
            assertEquals(4, remote.calls)
        } finally { state.dispose() }
    }
}
