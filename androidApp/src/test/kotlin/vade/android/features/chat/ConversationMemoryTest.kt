package vade.android.features.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import vade.ui.chat.*
import vade.ui.protocol.TurnQueued
import vade.ui.protocol.TurnQueuedPayload
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

class ConversationMemoryTest {
    private var seq = 0
    private fun outbox(timeoutMs: Long = 10_000L) = TextOutbox({ "offline-${++seq}" }, timeoutMs)

    @Test fun externalSessionCheckNeverDrainsOrDiscardsAnotherConversation() {
        val memory = ConversationMemory()
        val box = memory.outbox("s")
        assertFalse(memory.hasPending("s"))
        assertTrue(box.queueText("not sent"))
        val initial = box.entries.single()
        assertTrue(memory.hasPending("s"))
        assertFalse(memory.hasPending("other"))
        assertTrue(memory.hasPending("s"))
        assertEquals(initial, box.entries.single())
        assertFalse(box.draining)
        memory.forget("s")
        assertFalse(memory.hasPending("s"))
    }

    @Test fun queueLimitsAndIdsAreIndependentOfUserText() {
        val box = outbox()
        val scalar = String(Character.toChars(0x20000))
        assertFalse(box.queueText("  "))
        assertFalse(box.queueText(scalar.repeat(MAX_TEXT + 1)))
        assertTrue(box.queueText(scalar.repeat(MAX_TEXT)))
        repeat(19) { assertTrue(box.queueText("repeat")) }
        assertFalse(box.queueText("overflow"))
        assertEquals(20, box.entries.map { it.clientId }.toSet().size)
        assertFalse(box.hasSpace)
        box.discard("offline-1")
        assertTrue(box.hasSpace)
        assertTrue(box.queueText("last"))
        assertEquals("offline-21", box.entries.last().clientId)
    }

    @Test fun pendingAndUnreadBelongToOnePairingAndSession() {
        val a = ConversationMemory()
        val b = ConversationMemory()
        val first = a.outbox("s")
        first.queueText("private")
        a.mark("s", true)
        assertFalse(b.marked("s"))
        assertTrue(b.outbox("s").entries.isEmpty())
        assertSame(first, a.outbox("s"))
        a.outbox("other").queueText("other")
        a.forget("s")
        assertFalse(a.marked("s"))
        assertTrue(first.entries.isEmpty())
        assertTrue(a.outbox("s").entries.isEmpty())
        val other = a.outbox("other")
        assertEquals("other", other.entries.single().text)
        a.mark("other", true)
        a.clear()
        assertTrue(other.entries.isEmpty())
        assertFalse(a.marked("other"))
    }

    @Test fun interruptionStopsFifoAndRecheckPreventsCrossPairDelivery() = runBlocking {
        val box = outbox()
        listOf("a", "b", "c").forEach { box.queueText(it) }
        var current = true
        assertEquals(1, box.drain({ current }) {
            assertEquals("a", it.text)
            assertEquals(Delivery.Sending, it.state)
            box.discard(it.clientId)
            assertEquals(3, box.entries.size)
            assertEquals(0, box.drain({ true }) { fail("double send") })
            current = false
        })
        assertEquals(listOf("b", "c"), box.entries.map { it.text })
        assertEquals(0, box.drain({ false }) { fail("stale session") })
        assertEquals(0, box.drain({ true }) { box.clear() })
        assertTrue(box.entries.isEmpty())
        assertFalse(box.draining)
    }

    @Test fun timeoutNeedsExplicitRetryWithSameIdAndPayloadBeforeNextEntry() = runBlocking {
        val box = outbox(50)
        val sent = mutableListOf<Pair<String, String>>()
        box.queueText(" first ")
        box.queueText("second")
        assertEquals(0, box.drain({ true }) {
            sent.add(it.clientId to it.text)
            delay(10_000)
        })
        assertEquals(Delivery.Timeout, box.entries.first().state)
        box.retry("offline-2")
        assertEquals(0, box.drain({ true }) { fail("no automatic retry") })
        box.retry("offline-1")
        assertEquals(2, box.drain({ true }) { sent.add(it.clientId to it.text) })
        assertEquals(listOf("offline-1" to "first", "offline-1" to "first", "offline-2" to "second"), sent)
        assertTrue(box.entries.isEmpty())
    }

    @Test fun cancellationIsNotAnAutomaticRetryAndSnapshotReconcilesOnlyPositiveIds() = runBlocking {
        val box = outbox()
        box.queueText("same")
        box.queueText("same")
        val thrown = runCatching {
            box.drain({ true }) { throw CancellationException("leave") }
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertFalse(box.draining)
        assertEquals(Delivery.Uncertain, box.entries.first().state)
        box.reconcile { false }
        assertEquals(2, box.entries.size)
        box.reconcile { it == "offline-1" }
        assertEquals("offline-2", box.entries.single().clientId)
        assertTrue(box.canDrain)
    }

    @Test fun typedFailureDoesNotExposeSensitiveDetailsOrRepeatDeniedMessages() = runBlocking {
        for ((code, delivery) in mapOf(
            "-32601" to Delivery.Unsupported, VadeErrorCodes.PERMISSION_DENIED to Delivery.Denied,
            VadeErrorCodes.UNAVAILABLE to Delivery.Uncertain, VadeErrorCodes.BUDGET_EXCEEDED to Delivery.Budget,
        )) {
            val box = outbox()
            box.queueText("text")
            assertEquals(0, box.drain({ true }) { throw VadeException(code, "SECRET") })
            val entry = box.entries.single()
            assertEquals(delivery, entry.state)
            assertFalse(entry.state.label.contains("SECRET"))
            box.retry(entry.clientId)
            assertEquals(delivery.retryable, box.canDrain)
        }
    }

    private class Wire : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic: Boolean get() = false
        var submissions = 0
        var onSubmit: suspend (String) -> SubmitReceipt = { SubmitReceipt("t", 2) }
        override suspend fun submit(sessionId: String, parts: List<ContentPart>, clientMsgId: String): SubmitReceipt {
            assertEquals("s", sessionId)
            assertEquals(listOf(ContentPart.Text("queued")), parts)
            submissions++
            return onSubmit(clientMsgId)
        }
    }

    private suspend fun loaded(wire: Wire, received: Set<String> = emptySet()): ChatState {
        val source = ChatTranscriptSource.ofSnapshot({ ChatHistory(emptyList(), receivedClientIds = received) }, { emptyFlow() })
        return ChatState("s", turns = wire, transcript = source, drafts = DraftStore()).also {
            assertTrue(it.loadHistory())
            it.updateDraft("new draft")
        }
    }

    private fun queued(id: String) = TurnQueued(
        1L, false, TurnQueuedPayload("t", "queued", id, "t", 1, null, "server-message", "submit"), "s",
    )

    @Test fun acceptedOutboxUsesOneEchoAndRealQueueHandleWithoutErasingDraft() = runBlocking {
        val wire = Wire()
        val chat = loaded(wire)
        chat.submitPendingText("c", "queued")
        assertEquals("t", chat.queue.single().turnId)
        assertEquals(2, chat.queue.single().queuePos)
        chat.applyLiveEvent(queued("c"))
        assertEquals("server-message", (chat.items.single() as ChatItem.Message).message.id)
        assertEquals("server-message", chat.queue.single().messageId)
        assertEquals("new draft", chat.draft)
        chat.submitPendingText("c", "queued")
        assertEquals(1, wire.submissions)
        chat.dispose()
    }

    @Test fun eventBeforeLostAcknowledgementCommitsExactlyOnce() = runBlocking {
        val wire = Wire()
        val chat = loaded(wire)
        wire.onSubmit = { id ->
            chat.applyLiveEvent(queued(id))
            throw VadeException(VadeErrorCodes.UNAVAILABLE, "lost after acknowledgement")
        }
        val box = outbox()
        box.queueText("queued")
        assertEquals(1, box.drain({ true }, chat::hasAcceptedText) { chat.submitPendingText(it.clientId, it.text) })
        assertEquals("server-message", (chat.items.single() as ChatItem.Message).message.id)
        assertTrue(box.entries.isEmpty())
        assertTrue(chat.canSend)
        assertEquals("new draft", chat.draft)
        chat.dispose()
    }

    @Test fun lostRequestReleasesGateWithoutInventingAnEchoAndKnownSnapshotNeverResends() = runBlocking {
        val wire = Wire()
        val chat = loaded(wire, setOf("existing"))
        chat.submitPendingText("existing", "queued")
        assertEquals(0, wire.submissions)
        wire.onSubmit = { throw CancellationException("interrupted") }
        assertTrue(runCatching { chat.submitPendingText("missing", "queued") }.exceptionOrNull() is CancellationException)
        assertTrue(chat.items.isEmpty())
        assertTrue(chat.queue.isEmpty())
        assertTrue(chat.canSend)
        assertFalse(chat.hasAcceptedText("missing"))
        chat.dispose()
    }

    @Test fun findSearchesOnlyVisibleMessageProjectionAndNeverSplitsSurrogates() {
        val scalar = String(Character.toChars(0x20000))
        val text = scalar.repeat(40) + "aBc" + scalar.repeat(70)
        val rows = transcriptRows(listOf(
            ChatItem.Message(ChatMessage("one", ChatRole.User, listOf(ContentPart.Text(text)))),
            ChatItem.Tool(ToolCall("tool", "t", "abc", "private", state = ToolRunState.Succeeded)),
        ))
        assertTrue(findMessages(rows, "  ").isEmpty())
        assertTrue(findMessages(rows, "private").isEmpty())
        val hit = findMessages(rows, " ABC ").single()
        assertEquals("m:one", hit.key)
        assertEquals("…" + scalar.repeat(32) + "aBc" + scalar.repeat(64) + "…", hit.excerpt)
        assertEquals("> " + scalar.repeat(120) + "\n\n", quoteDraft(scalar.repeat(130), ""))
    }
}
