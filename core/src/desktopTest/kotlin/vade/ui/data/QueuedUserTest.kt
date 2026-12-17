package vade.ui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import kotlin.test.*
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.DraftStore
import vade.ui.protocol.*

class QueuedUserTest {
    private val id = "a".repeat(32)
    private val original = "b".repeat(32)
    private val text = "同一会话 🧭"
    private fun row(seq: Long, msg: String = id, extra: String = "") = """{"id":"$msg","role":"user",
        "session_id":"s","turn_id":"t","seq":$seq,"partial":false,"superseded_by":null,"tool_call_id":null,
        "content":"$text"$extra}"""
    private fun queued(seq: Long = 8, message: String? = row(seq), reason: String = "submit",
        flags: String = "", session: String? = "s"): String {
        val body = message?.let { ""","user_message":$it""" }.orEmpty()
        val payload = """{"turn_id":"t","state":"queued","client_msg_id":"peer",
            "user_message_id":"$id","reason":"$reason"$body$flags}"""
        return eventFrame("turn.queued", seq, payload, sessionId = session)
    }

    private fun snapshot(grant: String, quoted: Boolean, cursor: Long, rows: String = "") =
        """{"session_id":"s","from_seq":$cursor,"quote_v1":$quoted,"queued_user_v1":$grant,
        "snapshot":{"session":{"id":"s"},"from_seq":$cursor,"messages":[$rows],"turns":[]}}"""

    private fun paired(grant: String = "true", quoted: Boolean = true,
        check: suspend CoroutineScope.(ChatState, FakeTransport, FakeTransportFactory, VadeClient) -> Unit,
    ) = runBlocking {
        val factory = FakeTransportFactory()
        val source = RealSessionSource(dataTestConfig(), factory)
        source.connect()
        waitUntil { source.state.value == RealSessionState.Connected }
        val chat = ChatState("s", drafts = DraftStore(), turns = assertNotNull(source.adapters).turns("s"),
            wireDispatcher = Dispatchers.Unconfined)
        val events = launch(start = CoroutineStart.UNDISPATCHED) { chat.collectLiveEvents() }
        try {
            val wire = factory.transports.single()
            val load = async { chat.loadHistory() }
            val frame = wire.awaitSent()
            assertEquals("ui/attach" to """{"session_id":"s","quote_v1":true,"queued_user_v1":true}""", requestOf(frame))
            wire.push(responseFrame(idOf(frame), snapshot(grant, quoted, 7)))
            assertTrue(load.await())
            check(chat, wire, factory, assertNotNull(source.client))
        } finally {
            events.cancelAndJoin()
            chat.dispose()
            source.disconnect()
        }
    }

    @Test fun independentLiteralGrantAndNeverOnCreate() {
        assertEquals("""{"session_id":null}""", AttachParams(queuedUserV1 = true).toJson().toString())
        assertEquals("""{"session_id":"s","queued_user_v1":true}""", AttachParams("s", queuedUserV1 = true).toJson().toString())
        for (value in listOf("false", "1", "null", "\"true\"", "{}", "[]")) {
            assertFalse(AttachResult.fromJson(json(snapshot(value, true, 7))).queuedUserV1)
        }
        val reply = AttachResult.fromJson(json(snapshot("true", false, 7)))
        assertTrue(reply.queuedUserV1)
        assertFalse(reply.quoteV1)
    }

    @Test fun peerIsARealMessageNeverALocalSendOrAnAutomaticDownload() = paired { chat, wire, _, _ ->
        val parts = ContentPart.listToJson(listOf(ContentPart.QuotePart(original, "引用"),
            ContentPart.TextPart(text), ContentPart.FilePart("file", "text/plain", "user.txt", 3)))
        wire.push(queued(message = row(8, extra = ""","parts":$parts""")))
        waitUntil { chat.messages.size == 1 }
        val peer = chat.messages.single()
        assertEquals(id, peer.id)
        assertEquals(ChatRole.User, peer.role)
        assertEquals(original, peer.quote?.messageId)
        assertEquals(text, peer.bodyText)
        assertEquals(1, peer.attachments.size)
        assertTrue(chat.canQuote(id))
        assertNull(peer.clientMsgId)
        assertTrue(chat.queue.isEmpty())
        wire.push(queued())
        wire.push(queued(9))
        wire.push(queued(10, reason = "regenerate"))
        wire.push(queued(11, reason = "edit_resubmit"))
        wire.push(eventFrame("turn.delta", 12, """{"turn_id":"t","text":"答复"}""", sessionId = "s"))
        waitUntil { chat.messages.last().role == ChatRole.Assistant }
        assertEquals(listOf(text, "答复"), chat.messages.map { it.bodyText })
        assertEquals(1, wire.record.size)
    }

    @Test fun withoutQuotesTheBodyStillAppears() = paired(quoted = false) { chat, wire, _, _ ->
        wire.push(queued())
        waitUntil { chat.messages.isNotEmpty() }
        assertFalse(chat.quoteSupported)
        assertNull(chat.messages.single().quoteSource)
    }

    @Test fun unnegotiatedBodyStrippedFromBothEventStreams() = paired(grant = "\"true\"") { chat, wire, _, client ->
        val all = async(start = CoroutineStart.UNDISPATCHED) { client.allEvents.first() }
        val live = async(start = CoroutineStart.UNDISPATCHED) { client.events.first() }
        wire.push(queued())
        assertNull(assertIs<TurnQueued>(withTimeout(4000) { all.await() }).payload.userMessage)
        assertNull(assertIs<TurnQueued>(withTimeout(4000) { live.await() }).payload.userMessage)
        waitUntil { chat.lastNotice != null }
        assertTrue(chat.messages.isEmpty())
        assertEquals(1, wire.record.size)
    }

    @Test fun missingEnvelopeOrInconsistentRowNeverBecomesAUserMessage() = paired { chat, wire, _, _ ->
        var seq = 8L
        wire.push(queued(seq++, session = null))
        wire.push(queued(seq++, message = null))
        wire.push(queued(seq++, flags = ""","user_message_truncated":"true""" + '"'))
        for ((key, value) in mapOf("id" to JsonPrimitive("other"), "turn_id" to JsonPrimitive("other"),
            "session_id" to JsonPrimitive("elsewhere"), "partial" to JsonPrimitive(true),
            "superseded_by" to JsonPrimitive("later"), "role" to JsonPrimitive("assistant"),
            "seq" to JsonPrimitive(-1), "content" to JsonPrimitive(1))) {
            wire.push(queued(seq, JsonObject(json(row(seq)) + (key to value)).toString()))
            seq++
        }
        wire.push(eventFrame("turn.delta", seq, """{"turn_id":"t","text":"答复"}""", sessionId = "s"))
        waitUntil { chat.messages.isNotEmpty() }
        assertEquals("答复", chat.messages.single().bodyText)
        assertNotNull(chat.lastNotice)
        assertEquals(1, wire.record.size)
    }

    @Test fun previewIsNeverAnEditOrQuoteAndRealSnapshotReplacesIt() = paired { chat, wire, _, _ ->
        wire.push(queued(flags = ""","user_message_truncated":true"""))
        waitUntil { chat.messages.isNotEmpty() }
        assertTrue(chat.messages.single().incompleteProjection)
        assertFalse(chat.canEditMessage(id))
        assertFalse(chat.startEdit(id))
        assertFalse(chat.canQuote(id))
        assertFalse(chat.quote(id))
        val load = async { chat.loadHistory() }
        val reattach = wire.awaitSent()
        wire.push(responseFrame(idOf(reattach), snapshot("true", true, 10, row(8).replace(text, "完整正文"))))
        assertTrue(load.await())
        assertEquals("完整正文", chat.messages.single().bodyText)
        assertFalse(chat.messages.single().incompleteProjection)
        assertTrue(chat.canEditMessage(id))
    }

    @Test fun reconnectUsesExistingSnapshotForMissedPeerInputAndResumesAtTheNewCursor() = paired { chat, wire, factory, _ ->
        chat.updateDraft("本地草稿")
        wire.push(eventFrame("turn.delta", 8, """{"turn_id":"old","text":"早先"}""", sessionId = "s"))
        waitUntil { chat.messages.isNotEmpty() }
        wire.close()
        waitUntil { factory.transports.size >= 2 }
        val next = factory.transports[1]
        val attach = next.awaitSent()
        assertEquals(JsonPrimitive(true), json(requestOf(attach).second)["queued_user_v1"])
        assertEquals(JsonPrimitive(8L), json(requestOf(attach).second)["last_seq"])
        next.push(eventFrame("session.attached", 16,
            """{"session_id":"s","from_seq":15,"snapshot":true,"state":"open"}""", sessionId = "s"))
        next.push(responseFrame(idOf(attach), snapshot("true", true, 15, row(10))))
        waitUntil { chat.messages.any { it.id == id } }
        next.push(eventFrame("turn.delta", 17, """{"turn_id":"t","text":"新答复"}""", sessionId = "s"))
        waitUntil { chat.messages.size == 3 }
        assertEquals(listOf("早先", text, "新答复"), chat.messages.map { it.bodyText })
        assertEquals("本地草稿", chat.draft)
        assertEquals(1, next.record.size)
    }
}
