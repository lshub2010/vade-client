package vade.ui.pages.chat

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*
import vade.ui.chat.ChatState
import vade.ui.chat.DraftStore
import vade.ui.data.*
import vade.ui.pages.real.RealChatTurnGateway
import vade.ui.protocol.*

/** Real UI gateway, ChatState and reconnecting client; only the socket is a deterministic fixture. */
@OptIn(InternalComposeUiApi::class)
class WorkspaceTextOutboxTest {
    private class Harness {
        val factory = FakeTransportFactory()
        val paired = object : VadeTransportFactory by factory {
            override val sessionCookie get() = "test-credential"
        }
        val source = RealSessionSource(dataTestConfig(timeoutMs = 30_000).copy(tls = true), paired)
        val client get() = checkNotNull(source.client)
        var current = true
        val store = WorkspaceOutboxes { current && it === source.client }
        val box by lazy { store.open(client, "s") }
        val chat = ChatState("s", drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
            turns = RealChatTurnGateway(source, textOutbox = true))
        val wire get() = factory.transports.first()
        lateinit var view: Any

        fun submit(text: String): String {
            chat.updateDraft(text)
            assertTrue(box.submit(chat))
            assertEquals("", chat.draft)
            return box.rows.last().id
        }

        suspend fun reattach(): Pair<FakeTransport, String> {
            waitUntil { factory.transports.size >= 2 }
            val next = factory.transports[1]
            val frame = next.awaitSent()
            assertEquals("ui/attach", requestOf(frame).first)
            val params = json(requestOf(frame).second)
            assertEquals(JsonPrimitive(true), params["text_outbox_v1"])
            assertEquals(JsonPrimitive("s"), params["session_id"])
            assertEquals(JsonPrimitive(7), params["last_seq"])
            box.drain(chat)
            assertEquals(1, next.record.size, "Connected before attach is not a grant")
            return next to frame
        }

        suspend fun reply(next: FakeTransport, attach: String, result: String) {
            next.push(responseFrame(idOf(attach), result))
            waitUntil { client.textAttachment.value != null }
            box.observe(client.textAttachment.value)
        }
    }

    private fun snapshot(grant: String? = "true", seq: Int = 7, messages: String = "", turns: String = ""): String {
        val capability = grant?.let { ""","text_outbox_v1":$it""" }.orEmpty()
        return """{"session_id":"s","from_seq":$seq,"queued_user_v1":true$capability,
            "snapshot":{"session":{"id":"s","state":"open"},"from_seq":$seq,"messages":[$messages],"turns":[$turns]}}"""
    }
    private fun replay(grant: String = "true") =
        """{"session_id":"s","from_seq":8,"queued_user_v1":true,"text_outbox_v1":$grant,"snapshot":null}"""
    private fun message(n: Int) =
        """{"id":"m$n","role":"user","session_id":"s","turn_id":"t$n","seq":${8 + n},
        "partial":false,"superseded_by":null,"tool_call_id":null,"content":"文本$n"}"""
    private fun queued(n: Int, id: String) = eventFrame("turn.queued", 8L + n, """
        {"turn_id":"t$n","state":"queued","reason":"submit","client_msg_id":"$id",
        "user_message_id":"m$n","user_message":${message(n)}}""", sessionId = "s")

    private fun paired(grant: String? = "true", body: suspend CoroutineScope.(Harness) -> Unit) = runBlocking {
        val h = Harness()
        h.source.connect()
        waitUntil { h.source.state.value == RealSessionState.Connected }
        val events = launch(start = CoroutineStart.UNDISPATCHED) { h.chat.collectLiveEvents() }
        try {
            val load = async { h.chat.loadHistory() }
            val frame = h.wire.awaitSent()
            assertEquals("ui/attach", requestOf(frame).first)
            assertEquals(JsonPrimitive(true), json(requestOf(frame).second)["text_outbox_v1"])
            h.wire.push(responseFrame(idOf(frame), snapshot(grant)))
            assertTrue(load.await())
            h.view = h.box.enter()
            h.box.observe(h.client.textAttachment.value)
            body(h)
        } finally {
            events.cancelAndJoin()
            h.store.clear()
            h.chat.dispose()
            h.source.disconnect()
        }
    }

    @Test fun onlyConfirmedDeletionOfTheMatchingSessionRevokesTextAttachment() = paired { h ->
        val attached = assertNotNull(h.client.textAttachment.value)
        suspend fun delete(id: String, ok: Boolean) = coroutineScope {
            val write = async { h.client.sessionDelete(SessionDeleteParams(id)) }
            val frame = h.wire.awaitSent()
            assertEquals("session/delete", requestOf(frame).first)
            assertEquals(JsonPrimitive(id), json(requestOf(frame).second)["session_id"])
            h.wire.push(responseFrame(idOf(frame), """{"ok":$ok}"""))
            assertEquals(ok, write.await().ok)
        }
        delete("other", true)
        assertSame(attached, h.client.textAttachment.value)
        delete("s", false)
        assertSame(attached, h.client.textAttachment.value)
        delete("s", true)
        assertNull(h.client.textAttachment.value)
        assertNull(h.client.attachedSession)
    }

    @Test fun threeExplicitSendsDuringThirtySecondOutageRecoverInOrderExactlyOnce() = paired { h ->
        val gate = h.factory.gateAttempt(2)
        h.wire.close()
        waitUntil { h.box.offline(h.chat) }
        h.box.observe(null)
        val started = System.nanoTime()
        val enter = KeyEvent(Key.Enter, KeyEventType.KeyDown)
        for (n in 1..3) {
            h.chat.updateDraft("文本$n")
            assertFalse(handleComposerKey(enter, h.chat, true, true, composing = true, send = { fail("IME") }))
            assertTrue(handleComposerKey(enter, h.chat, true, true, send = { assertTrue(h.box.submit(h.chat)) }))
            assertTrue(h.chat.draft.isEmpty())
            h.box.drain(h.chat)
        }
        val ids = h.box.rows.map { it.id }
        assertEquals(3, ids.toSet().size)
        assertTrue(h.box.rows.all { it.status == TextStatus.Submitting })
        assertTrue(h.store.hasPending("s"))
        h.chat.updateDraft("这是新的草稿")
        delay(30_000)
        assertTrue(System.nanoTime() - started >= 30_000_000_000L)
        assertEquals(1, h.wire.record.size)
        gate.complete(Unit)
        val (next, frame) = h.reattach()
        h.reply(next, frame, replay())
        val delivery = async { h.box.drain(h.chat) }
        for (n in 1..3) {
            val submit = next.awaitSent()
            assertEquals("ui/submit", requestOf(submit).first)
            val params = json(requestOf(submit).second)
            assertEquals(JsonPrimitive(true), params["text_outbox_v1"])
            assertEquals(JsonPrimitive(ids[n - 1]), params["client_msg_id"])
            assertEquals(JsonPrimitive("文本$n"), params.getValue("content").jsonArray.single().jsonObject["text"])
            assertEquals(n + 1, next.record.size)
            next.push(queued(n, ids[n - 1]))
            next.push(queued(n, ids[n - 1]))
            next.push(responseFrame(idOf(submit), """{"turn_id":"t$n","queue_pos":$n}"""))
        }
        delivery.await()
        waitUntil { h.chat.messages.map { it.id } == listOf("m1", "m2", "m3") }
        assertEquals(listOf("文本1", "文本2", "文本3"), h.chat.messages.map { it.bodyText })
        assertEquals("这是新的草稿", h.chat.draft)
        assertTrue(ids.all(h.chat::hasAcceptedText))
        assertEquals(0, h.store.count)
        assertEquals(4, next.record.size)
    }

    @Test fun lostAckTimeoutRequiresAnExplicitSameIdRetryAndNeverResubmitsANewerDraft() = paired { h ->
        val id = h.submit("文本1")
        h.chat.updateDraft("下一条")
        val delivery = async { h.box.drain(h.chat) }
        val first = h.wire.awaitSent()
        assertEquals(JsonPrimitive(true), json(requestOf(first).second)["text_outbox_v1"])
        delivery.await()
        val row = h.box.rows.single()
        assertEquals(TextStatus.Timeout, row.status)
        assertTrue(row.status.label.contains("网络超时"))
        h.box.drain(h.chat)
        assertEquals(2, h.wire.record.size)
        h.box.retry(h.chat, row)
        val retry = async { h.box.drain(h.chat) }
        val second = h.wire.awaitSent()
        val params = json(requestOf(second).second)
        assertEquals(JsonPrimitive(id), params["client_msg_id"])
        assertEquals(JsonPrimitive(true), params["text_outbox_v1"])
        assertEquals(json(requestOf(first).second)["content"], params["content"])
        for (frame in listOf(first, second))
            h.wire.push(responseFrame(idOf(frame), """{"turn_id":"t1","queue_pos":0}"""))
        retry.await()
        assertEquals("文本1", h.chat.messages.single().bodyText)
        assertTrue(h.box.rows.isEmpty())
        assertEquals("下一条", h.chat.draft)
    }

    @Test fun snapshotProvesLostAckAndReplacesStaleRowsBeforeNextWrite() = paired { h ->
        val id = h.submit("文本1")
        val gate = h.factory.gateAttempt(2)
        val delivery = async { h.box.drain(h.chat) }
        h.wire.awaitSent()
        h.wire.close()
        delivery.await()
        waitUntil { h.box.offline(h.chat) }
        h.chat.applyLiveEvent(TurnDelta(6, false, TurnDeltaPayload("stale", "过时", 0, "text"), "s"))
        assertEquals("过时", h.chat.messages.single().bodyText)
        h.chat.updateDraft("新草稿")
        gate.complete(Unit)
        val (next, frame) = h.reattach()
        val turn = """{"id":"t1","session_id":"s","client_msg_id":"$id","user_message_id":"m1"}"""
        h.reply(next, frame, snapshot(seq = 1300, messages = message(1), turns = turn))
        waitUntil { h.chat.recoveredTextAttachment === h.client.textAttachment.value }
        assertTrue(h.chat.textResynced)
        h.box.drain(h.chat)
        assertTrue(h.box.rows.isEmpty())
        assertEquals("文本1", h.chat.messages.single().bodyText)
        assertEquals("新草稿", h.chat.draft)
        assertEquals(1, next.record.size)
    }

    @Test fun ambiguousDisconnectRequiresExplicitRetryAfterNamedReattach() = paired { h ->
        val id = h.submit("文本1")
        val delivery = async { h.box.drain(h.chat) }
        h.wire.awaitSent()
        h.wire.close()
        delivery.await()
        val (next, frame) = h.reattach()
        h.reply(next, frame, replay())
        h.box.drain(h.chat)
        assertEquals(1, next.record.size, "an ambiguous previous send cannot auto-retry")
        val row = h.box.rows.single()
        assertEquals(TextStatus.Uncertain, row.status)
        h.box.retry(h.chat, row)
        val recovery = async { h.box.drain(h.chat) }
        val send = next.awaitSent()
        val params = json(requestOf(send).second)
        assertEquals(JsonPrimitive(id), params["client_msg_id"])
        assertEquals(JsonPrimitive(true), params["text_outbox_v1"])
        next.push(responseFrame(idOf(send), """{"turn_id":"t1","queue_pos":0}"""))
        recovery.await()
        assertEquals(1, h.chat.messages.size)
        assertTrue(h.box.rows.isEmpty())
    }

    @Test fun deniedMalformedOrRevokedGrantNeverSends() {
        assertFalse("text_outbox_v1" in AttachParams(textOutboxV1 = true).toJson())
        for (grant in listOf("false", "null", "1", "\"true\"")) paired(grant) { h ->
            h.chat.updateDraft("保留")
            assertFalse(h.box.submit(h.chat))
            assertEquals("保留", h.chat.draft)
            assertEquals(1, h.wire.record.size)
        }
        paired { h ->
            val gate = h.factory.gateAttempt(2)
            h.wire.close()
            waitUntil { h.box.offline(h.chat) }
            h.submit("文本1")
            gate.complete(Unit)
            val (next, frame) = h.reattach()
            h.reply(next, frame, replay("false"))
            h.box.drain(h.chat)
            assertEquals(TextStatus.Paused, h.box.rows.single().status)
            assertFalse(h.box.canRetry(h.chat, h.box.rows.single()))
            assertEquals(1, next.record.size)
        }
    }

    @Test fun legacyOnlineTextStillUsesOrdinarySubmitButCannotBufferOffline() = paired(null) { h ->
        h.chat.updateDraft("普通消息")
        assertTrue(h.box.submit(h.chat))
        val frame = h.wire.awaitSent()
        assertEquals("ui/submit", requestOf(frame).first)
        assertFalse("text_outbox_v1" in json(requestOf(frame).second))
        h.wire.push(responseFrame(idOf(frame), """{"turn_id":"ordinary","queue_pos":0}"""))
        waitUntil { h.chat.draft.isEmpty() }
        h.factory.gateAttempt(2)
        h.wire.close()
        waitUntil { h.client.state.value is VadeConnectionState.Reconnecting }
        h.chat.updateDraft("留在草稿")
        assertFalse(h.box.submit(h.chat))
        assertTrue(h.box.rows.isEmpty())
        assertEquals("留在草稿", h.chat.draft)
    }

    @Test fun leavingSessionPausesEachEntryAndUnpairDropsTheInMemoryQueue() = paired { h ->
        val id = h.submit("文本1")
        h.box.leave(h.view)
        h.box.drain(h.chat)
        assertEquals(1, h.wire.record.size)
        assertFalse(h.store.hasPending("other"))
        assertSame(h.box, h.store.open(h.client, "s"))
        assertEquals(id, h.box.rows.single().id)
        assertFalse(h.box.rows.single().toString().contains("文本1"))
        h.view = h.box.enter()
        h.box.observe(h.client.textAttachment.value)
        h.box.drain(h.chat)
        assertEquals(TextStatus.Paused, h.box.rows.single().status)
        h.box.retry(h.chat, h.box.rows.single())
        h.current = false
        h.box.drain(h.chat)
        assertEquals(1, h.wire.record.size)
        h.store.clear()
        assertTrue(h.box.rows.isEmpty())
        assertEquals(0, h.store.count)
    }

    @Test fun capacityDoesNotDropTextAndChangingTheNamedAttachmentInvalidatesTheOldGrant() = paired { h ->
        repeat(20) { h.submit("文本$it") }
        h.chat.updateDraft("保留")
        assertFalse(h.box.submit(h.chat))
        assertEquals("保留", h.chat.draft)
        val binding = assertNotNull(h.box.active)
        val other = async { h.client.uiAttach(AttachParams("other", textOutboxV1 = true)) }
        val frame = h.wire.awaitSent()
        h.wire.push(responseFrame(idOf(frame), snapshot().replace("\"s\"", "\"other\"")))
        other.await()
        h.box.observe(h.client.textAttachment.value)
        h.box.drain(h.chat)
        val old = assertFailsWith<VadeException> {
            h.client.submitAttachedText(binding, "old", "旧会话", current = { true })
        }
        assertEquals(VadeErrorCodes.PERMISSION_DENIED, old.code)
        assertTrue(h.wire.record.none { requestOf(it).first == "ui/submit" })
        assertTrue(h.box.rows.all { it.status == TextStatus.Paused })
    }
}
