package vade.ui.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import vade.ui.protocol.eventFrame
import vade.ui.protocol.obj
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import vade.ui.chat.ChatFixtures
import vade.ui.chat.ChatState
import vade.ui.chat.DraftStore
import vade.ui.chat.MessageQuote
import vade.ui.chat.MessageState
import vade.ui.protocol.AttachParams
import vade.ui.protocol.AttachResult
import vade.ui.protocol.ContentPart
import vade.ui.protocol.EditResubmitParams
import vade.ui.protocol.FakeTransport
import vade.ui.protocol.FakeTransportFactory
import vade.ui.protocol.MessageEdited
import vade.ui.protocol.MessageEditedPayload
import vade.ui.protocol.SubmitParams
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.errorFrame
import vade.ui.protocol.idOf
import vade.ui.protocol.quoteExcerpt
import vade.ui.protocol.requestOf
import vade.ui.protocol.responseFrame
import vade.ui.protocol.str
import vade.ui.protocol.waitUntil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FR-8.30 / draft RFC-0019: chat state → real adapters → real JSON frames on a test transport. */
class QuoteReplyTest {
    private val original = "a".repeat(32)
    private val reply = "b".repeat(32)
    private val edited = "c".repeat(32)
    private val preview = "  [literal](x)<tag>\n第二段"
    private val quote = ContentPart.QuotePart(original, preview)
    private val body = ContentPart.TextPart("答复")

    private fun snapshot(
        grant: String = "true",
        sourceText: String = preview,
        extras: String = "",
    ) = """{"session_id":"s","from_seq":7,"quote_v1":$grant,"snapshot":{
        "session":{"id":"s"},"from_seq":7,"messages":[
          {"id":"$original","role":"user","session_id":"s","turn_id":"t","content":${JsonPrimitive(sourceText)}}$extras
        ],"turns":[{"id":"t","session_id":"s","user_message_id":"$original"}]}}"""

    private suspend fun load(chat: ChatState, wire: FakeTransport, reply: String) = coroutineScope {
        val load = async { chat.loadHistory() }
        val frame = wire.awaitSent()
        assertEquals("ui/attach" to """{"session_id":"s","quote_v1":true,"queued_user_v1":true}""", requestOf(frame))
        wire.push(responseFrame(idOf(frame), reply))
        assertTrue(load.await())
    }

    private fun chatTest(
        response: String = snapshot(),
        block: suspend (ChatState, FakeTransport, RealSessionSource, FakeTransportFactory) -> Unit,
    ) {
        runBlocking {
            val factory = FakeTransportFactory()
            val source = RealSessionSource(dataTestConfig(), factory)
            source.connect()
            waitUntil { source.state.value == RealSessionState.Connected }
            val chat = ChatState(
                sessionId = "s", drafts = DraftStore(),
                turns = assertNotNull(source.adapters).turns("s"),
                wireDispatcher = Dispatchers.Unconfined,
            )
            try {
                val wire = factory.transports.single()
                load(chat, wire, response)
                block(chat, wire, source, factory)
            } finally {
                chat.dispose()
                source.disconnect()
            }
        }
    }


    private val liveText = "🌍".repeat(120) + "甲\n 乙"
    private val liveId = "live:t"

    private fun lookupReply(
        seq: Long = 9,
        text: String = liveText,
        grant: String = "true",
        extraRow: String = "",
    ) = """{"session_id":"s","from_seq":$seq,"quote_v1":$grant,"snapshot":{
        "session":{"id":"s"},"from_seq":$seq,"queue":{"running":null,"pending":[]},
        "pending_inputs":[],"pending_approvals":[],
        "messages":[{"id":"$original","role":"user","session_id":"s","turn_id":"t","content":"prompt"},
          {"id":"$reply","role":"assistant","session_id":"s","turn_id":"t","partial":false,
            "content":${JsonPrimitive(text)}}$extraRow],
        "turns":[{"id":"t","session_id":"s","state":"completed","user_message_id":"$original"}]}}"""

    private fun afterLiveAnswer(block: suspend (ChatState, FakeTransport, RealSessionSource) -> Unit) {
        chatTest { chat, wire, source, _ ->
            coroutineScope {
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { chat.collectLiveEvents() }
                try {
                    wire.push(eventFrame("turn.delta", 8,
                        """{"turn_id":"t","text":${JsonPrimitive(liveText)}}""", sessionId = "s"))
                    waitUntil { chat.isStreaming }
                    assertFalse(chat.quote(liveId))
                    wire.push(eventFrame("turn.completed", 9,
                        """{"turn_id":"t","state":"completed","usage":{"prompt_tokens":1,"completion_tokens":3,"total_tokens":4}}""",
                        sessionId = "s"))
                    waitUntil { chat.canQuote(liveId) }
                    assertEquals(1, wire.record.size) // completion is NOT an automatic attach
                    assertNull(chat.draftQuote)
                    chat.updateDraft("回复草稿")
                    block(chat, wire, source)
                } finally { collector.cancel() }
            }
        }
    }

    private suspend fun inspect(chat: ChatState, wire: FakeTransport): Long {
        assertTrue(chat.quote(liveId))
        assertFalse(chat.quote(liveId))
        assertFalse(chat.canSend)
        assertNull(chat.submit())
        assertFalse(chat.canRegenerate(liveId))
        assertFailsWith<IllegalStateException> { chat.submitPendingText("pending", "queued") }
        val frame = wire.awaitSent()
        assertEquals("ui/attach" to """{"session_id":"s","quote_v1":true,"queued_user_v1":true}""", requestOf(frame))
        assertNotNull(chat.quoteCheckNotice)
        return idOf(frame)
    }

    @Test
    fun manualLiveQuoteUsesOneVerifiedSnapshotAndPreservesNewerCursorAndOriginalRow() = afterLiveAnswer { chat, wire, source ->
        chat.attach(ChatFixtures.nextStaged(1))
        val staged = chat.staged.toList()
        val id = inspect(chat, wire)
        wire.push(eventFrame("session.attached", 10,
            """{"session_id":"s","from_seq":9,"snapshot":true}""", sessionId = "s"))
        waitUntil { source.client?.lastSeqFor("s") == 10L }
        wire.push(responseFrame(id, lookupReply()))
        waitUntil { chat.quoteCheckNotice == null }
        assertEquals(MessageQuote(reply, "🌍".repeat(120)), chat.draftQuote)
        assertEquals(10L, source.client?.lastSeqFor("s"))
        assertEquals(listOf(original, liveId), chat.messages.map { it.id })
        assertEquals(1, chat.quoteTargetIndex(reply))
        assertEquals("回复草稿", chat.draft)
        assertEquals(staged, chat.staged.toList())
        chat.cancelQuote()
        assertTrue(chat.quote(liveId)) // verified alias, no second lookup
        assertEquals(2, wire.record.size)
        assertEquals(reply, chat.draftQuote?.messageId)
    }

    @Test
    fun matchingExcerptIsNotMatchingBodyAndCancelNeverSends() = afterLiveAnswer { chat, wire, _ ->
        val id = inspect(chat, wire)
        wire.push(responseFrame(id, lookupReply(text = liveText.replace("甲", "丙"))))
        waitUntil { chat.quoteCheckNotice?.contains("无法") == true }
        assertNull(chat.draftQuote)
        assertNull(chat.submit())
        assertFalse(chat.canSend)
        assertEquals("回复草稿", chat.draft)
        chat.cancelQuote()
        assertTrue(chat.canSend)
        assertEquals(2, wire.record.size)
    }

    @Test
    fun cancelDuringReadDiscardsLateAnswer() = afterLiveAnswer { chat, wire, _ ->
        val id = inspect(chat, wire)
        chat.cancelQuote()
        wire.push(responseFrame(id, lookupReply()))
        waitUntil { chat.quoteCheckNotice == null }
        assertNull(chat.draftQuote)
        assertNull(chat.messages.last().quoteSource)
        assertEquals(2, wire.record.size)
    }

    @Test
    fun anotherClientAdvancingSnapshotRequiresExplicitReloadWithoutSwallowingEvents() = afterLiveAnswer { chat, wire, source ->
        val id = inspect(chat, wire)
        val concurrent = lookupReply(seq = 11).replace("\"pending\":[]", "\"pending\":[{\"turn_id\":\"other\"}]")
            .replace("\"pending_inputs\":[]", "\"pending_inputs\":[{}]")
        wire.push(responseFrame(id, concurrent))
        waitUntil { chat.quoteCheckNotice?.contains("重新打开") == true }
        assertEquals(9L, source.client?.lastSeqFor("s"))
        assertTrue(chat.quoteNeedsReopen)
        chat.cancelQuote()
        assertFalse(chat.canSend)
        assertNull(chat.draftQuote)
        assertNull(chat.submit())
        assertEquals("回复草稿", chat.draft)
        wire.push(eventFrame("turn.delta", 10, """{"turn_id":"other","text":"next"}""", sessionId = "s"))
        waitUntil { chat.messages.last().bodyText == "next" }
        assertEquals(2, wire.record.size)
    }

    @Test
    fun malformedCapabilityCannotAuthorizeLiveRows() = afterLiveAnswer { chat, wire, _ ->
        val id = inspect(chat, wire)
        wire.push(responseFrame(id, lookupReply(grant = "\"true\"")))
        waitUntil { chat.quoteCheckNotice?.contains("重新打开") == true }
        assertFalse(chat.quoteSupported)
        assertNull(chat.draftQuote)
        assertNull(chat.submit())
        assertEquals(2, wire.record.size)
    }

    @Test
    fun onlyUniqueSameSessionAssistantWithoutBusyOrTruncatedState() {
        fun verify(reply: String) = verifiedLiveQuote(json(reply).obj("snapshot")!!, "s", "t", liveText)
        val good = lookupReply()
        assertNotNull(verify(good))
        for (bad in listOf(
            good.replace("\"assistant\"", "\"user\""),
            good.replace("\"session_id\":\"s\"", "\"session_id\":\"other\""),
            good.replace("\"partial\":false", "\"partial\":true"),
            good.replace("\"completed\"", "\"running\""),
            good.replace("\"turn_id\":\"t\"", "\"turn_id\":\"other\""),
            good.replace(reply, "live:t"),
            good.replace("\"partial\":false", "\"partial\":false,\"superseded_by\":\"$edited\""),
            lookupReply(extraRow = """,{"role":"assistant","session_id":"s","turn_id":"t","id":"$edited"}"""),
        )) assertNull(verify(bad))
        for (bad in listOf(
            good.replace("\"pending_inputs\":[]", "\"pending_inputs\":[{}]"),
            good.replace("\"pending_approvals\":[]", "\"pending_approvals\":[{}]"),
            good.replace("\"pending\":[]", "\"pending\":[{}]"),
            good.replace("\"running\":null", "\"running\":\"other\""),
            good.replace("\"queue\":", "\"truncated\":true,\"queue\":"),
        )) assertFailsWith<IllegalStateException> { verify(bad) }
    }


    @Test
    fun noInspectionDuringAmbiguousSendOrBeforeIdle() = afterLiveAnswer { chat, wire, _ ->
        assertNotNull(chat.submit())
        val request = wire.awaitSent()
        assertEquals("ui/submit", requestOf(request).first)
        assertFalse(chat.quote(liveId))
        wire.push(errorFrame(idOf(request), VadeException.CLIENT_TIMEOUT_CODE, "result unknown"))
        waitUntil { chat.messages.last().state == MessageState.Failed }
        assertFalse(chat.quote(liveId))
        assertEquals(listOf("ui/attach", "ui/submit"), wire.record.map { requestOf(it).first })
    }

    @Test
    fun remoteQueueOrUnownedLiveTextNeverTriggersLookup() {
        afterLiveAnswer { chat, wire, source ->
            wire.push(eventFrame("queue.updated", 10,
                """{"session_id":"s","running":"other","pending":[]}""", sessionId = "s"))
            waitUntil { source.client?.lastSeqFor("s") == 10L && !chat.canQuote(liveId) }
            assertFalse(chat.quote(liveId))
            assertEquals(1, wire.record.size)
        }
        chatTest { chat, wire, _, _ ->
            chat.applyLiveEvent(vade.ui.protocol.TurnDelta(8, false,
                vade.ui.protocol.TurnDeltaPayload("t", liveText, 0, "text"), sessionId = null))
            chat.applyLiveEvent(vade.ui.protocol.TurnCompleted(9, false,
                vade.ui.protocol.TurnCompletedPayload.fromJson(json(
                    """{"turn_id":"t","state":"completed","usage":{"prompt_tokens":1,"completion_tokens":3,"total_tokens":4}}""")),
                sessionId = "s"))
            assertFalse(chat.quote(liveId))
            assertEquals(1, wire.record.size)
        }
    }

    @Test
    fun anotherSessionWinningWhileReadingCannotReceiveOldQuote() = afterLiveAnswer { chat, wire, source ->
        val lookup = inspect(chat, wire)
        coroutineScope {
            val later = async { source.chatSnapshot("different") }
            val frame = wire.awaitSent()
            assertEquals("ui/attach" to """{"session_id":"different","quote_v1":true,"queued_user_v1":true}""", requestOf(frame))
            wire.push(responseFrame(idOf(frame),
                """{"session_id":"different","from_seq":3,"quote_v1":true,"snapshot":{"session":{"id":"different"},"from_seq":3}}"""))
            later.await()
        }
        wire.push(responseFrame(lookup, lookupReply()))
        waitUntil { chat.quoteNeedsReopen }
        assertNull(chat.draftQuote)
        assertFalse(chat.quoteSupported)
        assertNull(chat.submit())
        assertTrue(wire.record.none { requestOf(it).first == "ui/submit" })
        assertEquals(3L, source.client?.lastSeqFor("different"))
    }

    @Test
    fun exactOptInOnlyAndNoExtensionOnCreate() {
        assertEquals("""{"session_id":null}""", AttachParams(quoteV1 = true).toJson().toString())
        assertEquals("""{"session_id":"s"}""", AttachParams("s").toJson().toString())
        assertFalse(AttachResult.fromJson(json("""{"session_id":"s"}""")).quoteV1)
        for (value in listOf("false", "1", "null", "\"true\"", "{}", "[]")) {
            assertFalse(AttachResult.fromJson(json(snapshot(value))).quoteV1, value)
        }
        assertTrue(AttachResult.fromJson(json(snapshot())).quoteV1)
    }

    @Test
    fun scalarBoundaryKeepsWhitespaceAndWholeSurrogatePairs() {
        val prefix = " " + "界".repeat(118) + "🫶"
        assertEquals(prefix, quoteExcerpt(prefix + "🚲".repeat(180)))
        assertEquals("🚲".repeat(120), quoteExcerpt("🚲".repeat(300)))
        assertNull(quoteExcerpt(" ".repeat(120) + "later"))
        assertNull(quoteExcerpt("\uD800xyz"))
        assertNull(quoteExcerpt("xyz\uDC00"))
    }

    @Test
    fun malformedQuotesFailClosedAndEditsCannotSupplyNewQuote() {
        val bad = listOf(
            listOf(quote), listOf(quote, quote, body), listOf(body, quote),
            listOf(quote, ContentPart.TextPart("  ")), listOf(quote.copy(text = "💬".repeat(121)), body),
            listOf(quote.copy(messageId = "../bad"), body), listOf(quote.copy(messageId = "F".repeat(32)), body),
            listOf(quote) + List(20) { body },
        )
        for (parts in bad) {
            val ex = assertFailsWith<VadeException> { SubmitParams("s", "c", parts).toJson() }
            assertEquals(VadeErrorCodes.INVALID_ARGUMENT, ex.code)
        }
        assertFailsWith<VadeException> { EditResubmitParams("s", reply, listOf(quote, body), "c").toJson() }
        val parts = listOf(quote, body)
        assertEquals(parts, ContentPart.fromJson(ContentPart.listToJson(parts)))
        val malformed = json("""{"p":[{"type":"quote","message_id":"$original","text":42},{"type":"text","text":"body"}]}""")
        assertEquals(listOf<ContentPart>(ContentPart.TextPart("body")), ContentPart.fromJson(malformed["p"]))
    }

    @Test
    fun threeHundredScalarsProduceOneLeadingQuoteAndOneSend() {
        val prefix = "🌍".repeat(120)
        chatTest(snapshot(sourceText = prefix + "字".repeat(180))) { chat, wire, _, _ ->
            assertTrue(chat.quoteSupported)
            assertTrue(chat.quote(original))
            assertEquals(MessageQuote(original, prefix), chat.draftQuote)
            assertFalse(chat.canSend)
            assertNull(chat.submit())
            chat.cancelQuote()
            assertNull(chat.draftQuote)
            assertTrue(chat.quote(original))
            chat.updateDraft("答复")
            val id = assertNotNull(chat.submit())
            assertNull(chat.submit())
            val frame = wire.awaitSent()
            assertEquals("ui/submit", requestOf(frame).first)
            val params = json(requestOf(frame).second)
            assertEquals(id, params.str("client_msg_id"))
            assertEquals(listOf(quote.copy(text = prefix), body), ContentPart.fromJson(params["content"]))
            assertEquals(0, chat.quoteTargetIndex(original))
            assertEquals("答复", chat.messages.last().bodyText)
            assertEquals(prefix, chat.messages.last().quote?.text)
            wire.push(responseFrame(idOf(frame), """{"turn_id":"t2","queue_pos":0}"""))
            waitUntil { chat.draftQuote == null && chat.draft.isEmpty() }
            assertEquals(listOf("ui/attach", "ui/submit"), wire.record.map { requestOf(it).first })
        }
    }

    @Test
    fun oneRejectedQuotedFileDoesNotSilentlyReplayAsTextOrLoseTheChip() {
        chatTest { chat, wire, _, _ ->
            assertTrue(chat.quote(original))
            chat.attach(ChatFixtures.nextStaged(1))
            chat.tickUploads(1f)
            assertNotNull(chat.submit())
            val frame = wire.awaitSent()
            val content = ContentPart.fromJson(json(requestOf(frame).second)["content"])
            assertEquals(quote, content.first())
            assertTrue(content.last() is ContentPart.FilePart)
            wire.push(errorFrame(idOf(frame), "INVALID_ARGUMENT", "quote no longer available"))
            waitUntil { chat.messages.last().state == MessageState.Failed && chat.staged.size == 1 }
            assertEquals(MessageQuote(original, preview), chat.draftQuote)
            assertEquals(1, wire.record.count { requestOf(it).first == "ui/submit" })
        }
    }

    @Test
    fun snapshotKeepsQuoteLiteralAndOriginalAttachmentOrderAndEditMarker() {
        val image = ContentPart.ImagePart("img", "image/png", "cat.png", 11, 2, 3, "abc")
        val file = ContentPart.FilePart("f", "text/plain", "memo.txt", 10)
        val wire = ContentPart.listToJson(listOf(quote, file, body, image))
        val raw = json("""{"rows":[
            {"id":"$original","session_id":"s","role":"user","content":"original","superseded_by":"$edited"},
            {"id":"$reply","session_id":"s","role":"user","parts":$wire}
        ]}""")
        val row = snapshotToMessages(raw["rows"], "s", quoted = true).last()
        assertEquals(MessageQuote(original, preview, changed = true), row.quote)
        assertEquals("答复", row.bodyText)
        assertEquals(listOf("memo.txt", "cat.png"), row.attachments.map {
            when (it) {
                is vade.ui.chat.ContentPart.File -> it.name
                is vade.ui.chat.ContentPart.Image -> it.name
                else -> error("not an attachment")
            }
        })
        val legacy = ContentPart.listToJson(listOf(ContentPart.TextPart("> old"), file, body, image))
        val old = json("""{"rows":[{"id":"$reply","role":"user","parts":$legacy}]}""")
        val projected = snapshotToMessages(old["rows"]).single()
        assertNull(projected.quote)
        assertEquals("> old\n答复", projected.bodyText)
        assertEquals(2, projected.attachments.size)
    }

    @Test
    fun onlyVerifiedRowsAreEligibleAndEditMarksWithoutRewritingSnapshot() {
        val parts = ContentPart.listToJson(listOf(quote, body))
        val extras = """,
            {"id":"$reply","session_id":"s","role":"user","parts":$parts},
            {"id":"d$reply","session_id":"s","turn_id":"t","role":"user","content":"catalog"},
            {"id":"$edited","session_id":"other","turn_id":"t","role":"assistant","content":"foreign"},
            {"id":"${"e".repeat(32)}","session_id":"s","turn_id":"t","role":"assistant","partial":true,"content":"partial"},
            {"id":"${"f".repeat(32)}","session_id":"s","turn_id":"t","role":"assistant","parts":[
                {"type":"text","text":"a"},{"type":"text","text":"b"}]}"""
        chatTest(snapshot(extras = extras)) { chat, _, _, _ ->
            assertFalse(chat.messages.any { it.id == edited })
            assertFalse(chat.canQuote("d$reply"))
            assertFalse(chat.canQuote("e".repeat(32)))
            assertFalse(chat.canQuote("live:t"))
            assertTrue(chat.quote("f".repeat(32)))
            assertEquals("a\nb", chat.draftQuote?.text)
            assertTrue(chat.quote(original))
            val event = MessageEditedPayload(original, "s", edited, "t3", "new body", 9L)
            chat.applyLiveEvent(MessageEdited(8, false, event.copy(sessionId = "other"), "other"))
            assertFalse(assertNotNull(chat.draftQuote).changed)
            chat.applyLiveEvent(MessageEdited(9, false, event, "s"))
            val expected = MessageQuote(original, preview, changed = true)
            assertEquals(expected, chat.messages.single { it.id == reply }.quote)
            assertEquals(expected, chat.draftQuote)
            assertEquals(0, chat.quoteTargetIndex(edited))
            assertTrue(chat.quote(original))
            assertEquals(MessageQuote(edited, "new body"), chat.draftQuote)
        }
    }

    @Test
    fun oldPeerCanSendTextWithoutSecondAttachOrQuote() {
        chatTest(snapshot(grant = "\"true\"")) { chat, wire, _, _ ->
            assertFalse(chat.quoteSupported)
            assertFalse(chat.quote(original))
            chat.updateDraft("答复")
            assertNotNull(chat.submit())
            val frame = wire.awaitSent()
            assertEquals(listOf<ContentPart>(body), ContentPart.fromJson(json(requestOf(frame).second)["content"]))
            wire.push(responseFrame(idOf(frame), """{"turn_id":"t2","queue_pos":1}"""))
            waitUntil { chat.draft.isEmpty() }
            assertEquals(2, wire.record.size)
        }
    }

    @Test
    fun oldDraftCannotMigrateIntoReplacementClientWithSameSessionId() {
        chatTest { chat, _, source, factory ->
            assertTrue(chat.quote(original))
            chat.updateDraft("unsent")
            source.disconnect()
            source.connect()
            waitUntil { source.state.value == RealSessionState.Connected }
            val next = factory.transports.last()
            coroutineScope {
                val other = async { source.chatSnapshot("s") }
                val frame = next.awaitSent()
                next.push(responseFrame(idOf(frame), snapshot()))
                other.await()
            }
            assertFalse(chat.quoteSupported)
            assertNull(chat.submit())
            assertFalse(next.record.any { requestOf(it).first == "ui/submit" })
        }
    }

    @Test
    fun newSocketMustNegotiateAgainAndNeverRepeatsAnAmbiguousQuotedSubmit() {
        chatTest { chat, wire, source, factory ->
            val client = assertNotNull(source.client)
            val quoted = SubmitParams("s", "request", listOf(quote, body))
            assertFailsWith<VadeException> { client.uiSubmit(quoted.copy(sessionId = "other")) }
            assertTrue(chat.quote(original))
            chat.updateDraft("答复")
            assertNotNull(chat.submit())
            assertEquals("ui/submit", requestOf(wire.awaitSent()).first)
            wire.close()
            waitUntil { factory.transports.size >= 2 }
            val next = factory.transports[1]
            val attach = next.awaitSent()
            assertEquals("ui/attach", requestOf(attach).first)
            assertEquals(JsonPrimitive(true), json(requestOf(attach).second)["quote_v1"])
            assertFailsWith<VadeException> { client.uiSubmit(quoted) }
            next.push(responseFrame(idOf(attach), """{"session_id":"s","from_seq":7,"snapshot":null}"""))
            waitUntil { chat.messages.last().state == MessageState.Failed }
            assertFalse(chat.quoteSupported)
            assertNull(chat.submit())
            assertEquals("答复", chat.draft)
            assertEquals(1, next.record.size)
            assertEquals(1, wire.record.count { requestOf(it).first == "ui/submit" })
        }
    }
}
