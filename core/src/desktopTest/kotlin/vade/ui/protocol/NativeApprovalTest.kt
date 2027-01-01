package vade.ui.protocol

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.serialization.json.*

/** C-05 native approval opt-in: a wire echo, a socket and a committed session are all required. */
class NativeApprovalTest {
    private val request = AttachParams(sessionId = "s", nativeApprovalV1 = true, forceSnapshot = true)
    private val offer = """{"session_id":"s","turn_id":"turn","request_id":"r","tool":"demo/preview","args":{"value":2},"risk":"high","expires_at":2100000000000}"""
    private val decision = ApprovalDecideParams("r", ApprovalDecision.APPROVE)
    private val secret = "abcd".repeat(8)
    private val grant = """{"session_id":"s","from_seq":3,"native_approval_v1":true,"approval_lease":"$secret","snapshot":{"from_seq":3,"session":{"id":"s","state":"open"},"pending_approvals":[$offer]}}"""

    private fun given(native: Boolean = true, block: suspend CoroutineScope.(VadeClient, FakeTransport) -> Unit) =
        runBlocking {
            val socket = FakeTransport()
            val factory = object : VadeTransportFactory {
                override suspend fun connect() = object : VadeTransport by socket {
                    override val verifiedNativePeer = native
                }
            }
            val client = VadeClient(VadeClientConfig("localhost", 443, tls = true, keepaliveIntervalMs = null), factory)
            try {
                client.connect()
                withTimeout(8_000) {
                    client.state.first { it == VadeConnectionState.Connected }
                    block(client, socket)
                }
            } finally { client.close() }
        }

    private suspend fun attach(
        client: VadeClient, socket: FakeTransport, params: AttachParams = request,
        answer: String = grant, expectOptIn: Boolean = true,
    ): AttachResult = coroutineScope {
        val result = async { client.uiAttach(params) }
        val first = socket.awaitSent()
        assertEquals("ui/attach", requestOf(first).first)
        val obj = Json.parseToJsonElement(requestOf(first).second).jsonObject
        assertEquals(if (expectOptIn) JsonPrimitive(true) else null, obj["native_approval_v1"])
        assertFalse("approval_lease" in obj)
        assertNull(client.currentApprovalLease("s"))
        socket.push(responseFrame(idOf(first), answer))
        result.await()
    }

    @Test fun ordinarySocketCannotInheritClaimedCapability() = given(false) { client, socket ->
        assertNull(attach(client, socket, expectOptIn = false).approvalLeaseToken)
        assertNull(client.currentApprovalLease("s"))
    }

    @Test fun missingProofWrongShapeAndUnrequestedEchoStayReadOnly() = given { client, socket ->
        for (bad in listOf(
            grant.replace(secret, ""), grant.replace(secret, secret.uppercase()), grant.replace(secret, "invalid"),
            grant.replace("true", "\"true\""), grant.replace("true", "false"),
            grant.replace("open", "closed"), grant.replaceFirst("\"from_seq\":3", "\"from_seq\":4"),
        )) {
            assertNull(attach(client, socket, answer = bad).approvalLeaseToken)
            assertNull(client.currentApprovalLease("s"))
        }
        assertNull(attach(client, socket, request.copy(nativeApprovalV1 = false), expectOptIn = false).approvalLeaseToken)
    }

    @Test fun exactCommittedSessionSendsOnceAndRejectsStaleUi() = given { client, socket ->
        val result = attach(client, socket)
        val token = assertNotNull(result.approvalLeaseToken)
        assertSame(token, client.currentApprovalLease("s"))
        assertNull(client.currentApprovalLease("other"))
        assertFalse(result.toString().contains(secret))
        val sent = async { client.approvalDecideAuthorized("s", decision, token) }
        val frame = socket.awaitSent()
        assertEquals("approval/decide", requestOf(frame).first)
        val fields = Json.parseToJsonElement(requestOf(frame).second).jsonObject
        assertEquals(JsonObject(decision.toJson() + mapOf(
            "approval_lease" to JsonPrimitive(secret), "session_id" to JsonPrimitive("s"),
        )), fields)
        socket.push(responseFrame(idOf(frame), """{"ok":true}"""))
        assertTrue(sent.await().ok)
        val attachedAgain = assertNotNull(attach(client, socket).approvalLeaseToken)
        assertNotSame(token, attachedAgain) // even an erroneous repeated wire lease cannot revive a stale click
        assertFailsWith<VadeException> { client.approvalDecideAuthorized("s", decision, token) }
        assertFailsWith<VadeException> { client.approvalDecideAuthorized("other", decision, attachedAgain) }
        assertTrue(socket.drainSent().isEmpty())
    }

    @Test fun eventUsesItsOriginalLeaseAndPreAckEventsCannotAcquireANewOne() = given { client, socket ->
        val early = async(start = CoroutineStart.UNDISPATCHED) {
            client.events.filterIsInstance<TurnApprovalRequired>().first()
        }
        val opening = async { client.uiAttach(request) }
        val frame = socket.awaitSent()
        socket.push(eventFrame("turn.approval_required", 1, offer, sessionId = "s"))
        assertNull(early.await().approvalLeaseToken)
        socket.push(responseFrame(idOf(frame), grant))
        val token = assertNotNull(opening.await().approvalLeaseToken)
        val arrival = async(start = CoroutineStart.UNDISPATCHED) {
            client.events.filterIsInstance<TurnApprovalRequired>().first()
        }
        socket.push(eventFrame("turn.approval_required", 4, offer, sessionId = "s"))
        val event = arrival.await()
        assertSame(token, event.approvalLeaseToken)
        assertNull(event.copy().approvalLeaseToken)
        assertNotSame(token, attach(client, socket).approvalLeaseToken)
        assertSame(token, event.approvalLeaseToken)
    }

    @Test fun matchingAckIsRequired() = given { client, socket ->
        val token = assertNotNull(attach(client, socket).approvalLeaseToken)
        for (invalid in listOf("{}", """{"ok":false}""", """{"ok":"true"}""", """{"ok":true,"error":"no"}""")) {
            val sent = async { runCatching { client.approvalDecideAuthorized("s", decision, token) } }
            socket.push(responseFrame(idOf(socket.awaitSent()), invalid))
            assertEquals(VadeErrorCodes.PROTOCOL_MISMATCH, (sent.await().exceptionOrNull() as VadeException).code)
        }
    }
    @Test fun afterSnapshotRollbackUseLowerAuthoritativeCursor() = given {client,socket ->
        val oldFrame = grant.replace("from_seq\":3","from_seq\":310")
        assertNotNull(attach(client,socket,answer=oldFrame).approvalLeaseToken)
        assertEquals(310L,client.lastSeqFor("s"))
        val reset = attach(client, socket, answer = grant.replace("\"r\"", "\"new-id\""))
        assertNotNull(reset.approvalLeaseToken)
        assertTrue(reset.resetApprovalCursor)
        assertEquals(3L, client.lastSeqFor("s"))
        assertEquals("new-id", client.approvalNotices.value.single().requestId)
    }
    @Test fun lateReattachAfterExplicitDetachMustNotPublishAuthority() = given {client,socket ->
        assertNotNull(attach(client,socket).approvalLeaseToken)
        val reload=async {runCatching { client.uiAttach(request) }}
        val firstFrame = socket.awaitSent()
        val detaching=async {client.uiDetach(DetachParams("s"))}
        val secondFrame=socket.awaitSent()
        socket.push(responseFrame(idOf(secondFrame),"""{"ok":true}"""))
        assertTrue(detaching.await().ok)
        assertNull(client.currentApprovalLease("s"))
        socket.push(responseFrame(idOf(firstFrame),grant))
        reload.await()
        assertNull(client.currentApprovalLease("s"))
    }

    @Test fun lateDetachAckDoesNotRevokeANewerSessionAttach() = given { client, socket ->
        assertNotNull(attach(client, socket).approvalLeaseToken)
        val detaching = async { client.uiDetach(DetachParams("s")) }
        val old = socket.awaitSent()
        val current = assertNotNull(attach(client, socket).approvalLeaseToken)
        socket.push(responseFrame(idOf(old), """{"ok":true}"""))
        assertTrue(detaching.await().ok)
        assertSame(current, client.currentApprovalLease("s"))
    }

    @Test fun redactedReminderWaitsForMatchingServerResolutionAndNeverDecides() = given(false) { client, socket ->
        val redacted = grant.replace("demo/preview", "private/activity")
            .replace("""{"value":2}""", """{},"args_truncated":true""")
        assertNull(attach(client, socket, answer = redacted, expectOptIn = false).approvalLeaseToken)
        val row = client.approvalNotices.value.single()
        assertFalse("private" in row.toString())
        assertEquals(1L, row.seconds(row.expiresAt - 1))
        assertEquals(0L, row.seconds(row.expiresAt))
        assertEquals(0L, row.seconds(row.expiresAt - 1))
        assertSame(row, client.approvalNotices.value.single())

        suspend fun resolve(seq: Long, turn: String) {
            val arrived = async(start = CoroutineStart.UNDISPATCHED) {
                client.events.filterIsInstance<TurnApprovalResolved>().first { it.seq == seq }
            }
            val data = """{"session_id":"s","turn_id":"$turn","request_id":"r","decision":"deny","scope":"once","state":"running","by":"system"}"""
            socket.push(eventFrame("turn.approval_resolved", seq, data, sessionId = "s"))
            arrived.await()
        }
        resolve(4L, "unrelated")
        assertSame(row, client.approvalNotices.value.single())
        resolve(5L, "turn")
        assertTrue(client.approvalNotices.value.isEmpty())
        assertNull(attach(client, socket, answer = redacted, expectOptIn = false).approvalLeaseToken)
        assertTrue(client.approvalNotices.value.isEmpty())
        assertTrue(socket.drainSent().isEmpty())
    }

    @Test fun strictRequestIdsAndMalformedTwinsAreHandledPerRow() = given { client, socket ->
        val source = Json.parseToJsonElement(offer).jsonObject
        fun withId(id: JsonElement) = JsonObject(source + ("request_id" to id)).toString()
        val damaged = offer.replace("2100000000000", "false")
        val survivor = withId(JsonPrimitive("5"))
        val invalidIds = listOf(
            JsonPrimitive(5), JsonNull, JsonPrimitive(true), JsonObject(emptyMap()),
            JsonArray(emptyList()), JsonPrimitive(" "),
        ).map(::withId)
        val rows = (invalidIds + listOf(offer, damaged, survivor)).joinToString(",")
        val result = attach(client, socket, answer = grant.replace(offer, rows))
        val snapshot = assertNotNull(result.snapshot)
        assertEquals(listOf("5"), snapshot.pendingTurnApprovals("s", 1_000L).map { it.requestId })
        assertEquals(listOf("5"), snapshot.pendingTurnNotices("s").map { it.requestId })
        assertEquals(listOf("5"), client.approvalNotices.value.map { it.requestId })
        assertTrue(socket.drainSent().isEmpty())
    }

    @Test fun pageOffersAndDuplicateSnapshotRowsNeverBecomeTurnReminders() = given { client, socket ->
        val page = grant.replace("\"turn\"", "\"page:only\"")
        assertNotNull(attach(client, socket, answer = page).approvalLeaseToken)
        assertTrue(client.approvalNotices.value.isEmpty())
        val duplicate = grant.replace(offer, "$offer,$offer")
        assertNotNull(attach(client, socket, answer = duplicate).approvalLeaseToken)
        assertTrue(client.approvalNotices.value.isEmpty())
    }

    @Test fun finishedManualAttachBeatsDelayedAutomaticReattach() = runBlocking {
        val wire = FakeTransport()
        val transport = object : VadeTransport by wire { override val verifiedNativePeer = true }
        val factory = object : VadeTransportFactory { override suspend fun connect() = transport }
        val client = VadeClient(VadeClientConfig("localhost", 443, tls = true, autoReattach = true,
            keepaliveIntervalMs = null), factory)
        try {
            client.connect()
            assertTrue(client.awaitConnected())
            assertNull(client.plannedReattach(transport)) // no prior subscription on a first connection
            val first = assertNotNull(attach(client, wire).approvalLeaseToken)
            val wrongSocket = assertNotNull(client.plannedReattach(FakeTransport()))
            withTimeout(2_000) { wrongSocket() }
            assertSame(first, client.currentApprovalLease("s"))
            val delayed = assertNotNull(client.plannedReattach(transport))
            val latest = assertNotNull(attach(client, wire).approvalLeaseToken)
            assertNotSame(first, latest)
            withTimeout(2_000) { delayed() }
            assertSame(latest, client.currentApprovalLease("s"))
            val stale = assertNotNull(client.plannedReattach(transport))
            val detach = async { client.uiDetach(DetachParams("s")) }
            val frame = wire.awaitSent()
            assertNull(client.plannedReattach(transport))
            wire.push(responseFrame(idOf(frame), """{"ok":true}"""))
            assertTrue(detach.await().ok)
            withTimeout(2_000) { stale() }
            assertNull(client.currentApprovalLease("s"))
            assertTrue(wire.drainSent().isEmpty())
        } finally {
            client.close()
        }
    }

    @Test fun failedCreateDoesNotSuppressResumingTheExistingSession() = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(factory)
        try {
            client.connect()
            assertTrue(client.awaitConnected())
            val socket = factory.transports.single()
            val initial = async { client.uiAttach(AttachParams("s")) }
            socket.push(responseFrame(idOf(socket.awaitSent()), """{"session_id":"s","from_seq":0}"""))
            assertEquals("s", initial.await().sessionId)
            val creating = async { runCatching { client.uiAttach(AttachParams()) } }
            val create = socket.awaitSent()
            assertEquals("""{"session_id":null}""", requestOf(create).second)
            assertNull(client.plannedReattach(socket))
            socket.push(errorFrame(idOf(create), "INVALID_ARGUMENT", "failed create"))
            assertIs<VadeException>(creating.await().exceptionOrNull())
            assertEquals("s", client.attachedSession)
            val restore = assertNotNull(client.plannedReattach(socket))
            val resuming = async { restore() }
            val frame = socket.awaitSent()
            assertEquals("""{"session_id":"s","last_seq":0}""", requestOf(frame).second)
            socket.push(responseFrame(idOf(frame), """{"session_id":"s","from_seq":0}"""))
            resuming.await()
            withTimeout(2_000) { restore() }
            assertTrue(socket.drainSent().isEmpty())
        } finally {
            client.close()
        }
    }
}
