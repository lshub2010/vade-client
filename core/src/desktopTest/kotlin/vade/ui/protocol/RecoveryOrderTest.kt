package vade.ui.protocol

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatState
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState

/** The core emits session.attached from the snapshot handler. Its sink and ACK race. */
class RecoveryOrderTest {
    private fun verify(early: Boolean, native: Boolean = true) = runBlocking {
        val socket = FakeTransport()
        val factory = object : VadeTransportFactory {
            override suspend fun connect() = object : VadeTransport by socket {
                override val verifiedNativePeer = native
            }
        }
        val session = RealSessionSource(VadeClientConfig("localhost", 443, tls = true, keepaliveIntervalMs = null), factory)
        val sid = "s"
        val grant = if (native) """"native_approval_v1":true,"approval_lease":"0123456789abcdef0123456789abcdef",""" else ""
        val mask = """{"session_id":"s","turn_id":"t","request_id":"r","tool":"demo/preview","args":{"field":"private"},"args_truncated":true,"risk":"high","expires_at":2100000000000}"""
        fun ack(seq: Long) = """{"session_id":"s","from_seq":$seq,${grant}"snapshot":{"from_seq":$seq,"session":{"id":"s","state":"open"},"pending_approvals":[${if (seq == 3L && !native) mask else ""}]}}"""
        fun attached(seq: Long) = eventFrame("session.attached", seq + 1,
            """{"session_id":"s","from_seq":$seq,"state":"open","snapshot":true}""", sessionId = sid)
        fun delta(seq: Long, body: String) = eventFrame("turn.delta", seq,
            """{"turn_id":"t$seq","text":"$body"}""", sessionId = sid)
        try {
            session.connect()
            withTimeout(5_000) { session.state.first { it == RealSessionState.Connected } }
            val client = checkNotNull(session.client)
            val chat = ChatState(sid, turns = checkNotNull(session.adapters).turns(sid),
                wireDispatcher = Dispatchers.Unconfined)
            val reader = launch(start = CoroutineStart.UNDISPATCHED) { chat.collectLiveEvents() }
            fun shows(text: String) = chat.items.filterIsInstance<ChatItem.Message>().any { it.message.bodyText == text }
            try {
                val before = async { chat.loadHistory() }
                val first = socket.awaitSent()
                assertEquals("ui/attach", requestOf(first).first)
                socket.push(responseFrame(idOf(first), ack(310)))
                assertTrue(before.await())
                socket.push(attached(310))
                socket.push(delta(312, "prior"))
                waitUntil { shows("prior") }

                val refresh = async { chat.loadHistory() }
                val next = socket.awaitSent()
                assertEquals("ui/attach", requestOf(next).first)
                if (early) socket.push(attached(3))
                socket.push(responseFrame(idOf(next), ack(3)))
                assertTrue(refresh.await())
                if (!native) {
                    assertNull(client.currentApprovalLease(sid))
                    assertEquals(1, client.approvalNotices.value.size)
                    val row = chat.items.filterIsInstance<ChatItem.Tool>().single { chat.approvalRequestId(it.call.id) == "r" }
                    assertFalse(chat.canDecideApproval(row.call.id))
                    assertNull(chat.approvalReview(row.call.id))
                    assertFalse("private" in row.toString())
                    assertTrue(socket.drainSent().isEmpty())
                }
                if (!early) socket.push(attached(3))
                waitUntil { client.lastSeqFor(sid) == 4L }
                socket.push(delta(5, "fresh"))
                waitUntil { client.lastSeqFor(sid) == 5L && shows("fresh") }
            } finally {
                reader.cancelAndJoin()
                chat.dispose()
            }
        } finally {
            session.disconnect()
        }
    }
    @Test fun earlyAttachOnReadOnlySession() = verify(early = true, native = false)
    @Test fun normalAttachOnReadOnlySession() = verify(early = false, native = false)
    @Test fun earlyAttachAfterOlderSnapshot() = verify(true)
    @Test fun normalAttachAfterOlderSnapshot() = verify(false)

    private fun reloadBound(native: Boolean) = runBlocking {
        val socket = FakeTransport()
        val factory = object : VadeTransportFactory {
            override suspend fun connect() = object : VadeTransport by socket {
                override val verifiedNativePeer = native
            }
        }
        val session = RealSessionSource(VadeClientConfig("localhost", 443, tls = true, keepaliveIntervalMs = null), factory)
        val sid = "s"
        val grant = if (native) """"native_approval_v1":true,"approval_lease":"0123456789abcdef0123456789abcdef",""" else ""
        val proposal = """{"session_id":"s","turn_id":"t","request_id":"r","tool":"demo/preview","args":{"field":"private"},"args_truncated":${!native},"risk":"high","expires_at":2100000000000}"""
        fun ack(seq: Long) = """{"session_id":"s","from_seq":$seq,${grant}"snapshot":{"from_seq":$seq,"session":{"id":"s","state":"open"},"pending_approvals":[${if (seq == 3L) "" else proposal}]}}"""
        try {
            session.connect()
            withTimeout(5_000) { session.state.first { it == RealSessionState.Connected } }
            val chat = ChatState(sid, turns = checkNotNull(session.adapters).turns(sid),
                wireDispatcher = Dispatchers.Unconfined)
            val reader = launch(start = CoroutineStart.UNDISPATCHED) { chat.collectLiveEvents() }
            suspend fun reload(seq: Long) {
                val loading = async { chat.loadHistory() }
                val frame = socket.awaitSent()
                socket.push(responseFrame(idOf(frame), ack(seq)))
                assertTrue(loading.await())
            }
            try {
                reload(3)
                socket.push(eventFrame("session.attached", 4,
                    """{"session_id":"s","from_seq":3,"state":"open","snapshot":true}""", sessionId = sid))
                socket.push(eventFrame("turn.tool_call", 5,
                    """{"turn_id":"t","call_id":"call","tool":"demo__preview","args_digest":"sha256:local"}""", sessionId = sid))
                socket.push(eventFrame("turn.approval_required", 6, proposal, sessionId = sid))
                waitUntil { chat.approvalRequestId("call") == "r" }
                val before = chat.approvalReview("call")
                assertEquals(native, chat.canDecideApproval("call"))
                reload(6)
                val call = chat.items.filterIsInstance<ChatItem.Tool>().single().call
                assertEquals("call", call.id)
                assertEquals(vade.ui.chat.ToolRunState.PendingApproval, call.state)
                assertFalse("private" in call.toString())
                assertEquals(native, chat.canDecideApproval(call.id))
                if (native) assertNotSame(assertNotNull(before), assertNotNull(chat.approvalReview(call.id)))
                else assertNull(chat.approvalReview(call.id))
                socket.push(eventFrame("turn.approval_resolved", 7,
                    """{"session_id":"s","turn_id":"t","request_id":"r","decision":"deny","scope":"once","state":"running","by":"system"}""", sessionId = sid))
                waitUntil { chat.approvalOutcome("call") == vade.ui.chat.ApprovalOutcome.Denied }
                reload(7)
                assertFalse(chat.canDecideApproval("call"))
                assertNull(chat.approvalReview("call"))
                assertTrue(socket.drainSent().isEmpty())
            } finally {
                reader.cancelAndJoin()
                chat.dispose()
            }
        } finally {
            session.disconnect()
        }
    }

    @Test fun reloadingBoundCardRenewsOnlyCurrentNativeReview() = reloadBound(native = true)
    @Test fun reloadingBoundBrowserCardKeepsItReadOnly() = reloadBound(native = false)
}
