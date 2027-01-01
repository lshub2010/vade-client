package vade.android.integration

import vade.noise.DeviceNotVerified
import vade.noise.DeviceTarget
import vade.noise.deviceAddressAllowed
import vade.noise.deviceFp
import vade.noise.handshakePayload
import vade.noise.handshakeWire
import vade.noise.nativeBackend
import vade.noise.parsePublicKey
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import vade.ui.chat.PendingAttachment
import vade.ui.chat.ApprovalOutcome
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatState
import vade.ui.chat.Decision
import vade.ui.data.BlobByteSource
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.pages.real.BlobCredentials
import vade.ui.pages.real.RealAttachmentUploader
import vade.ui.protocol.*

class DeviceNoiseTest {
    @Test fun wireRejectsMalformedEnvelopes() {
        val body = ByteArray(48) { it.toByte() }
        val wire = handshakeWire(body)
        assertArrayEquals(body, handshakePayload(wire))
        for (offset in 0..19) {
            val damaged = wire.copyOf().also { it[offset]++ }
            assertThrows(IllegalArgumentException::class.java) { handshakePayload(damaged) }
        }
        assertThrows(IllegalArgumentException::class.java) { handshakePayload(wire + 0) }
        assertThrows(IllegalArgumentException::class.java) { handshakeWire(ByteArray(65536)) }
    }

    @Test fun pinAndBearerPolicy() {
        assertNull(parsePublicKey("00".repeat(32)))
        assertNull(parsePublicKey("a".repeat(63)))
        assertNull(parsePublicKey("z".repeat(64)))
        assertNull(parsePublicKey("青松-AAAAAA"))
        assertEquals("630dcd2966c43366", deviceFp(ByteArray(32) { it.toByte() }.toHexString()))
        assertFalse(deviceAddressAllowed("core.local", false))
        assertTrue(deviceAddressAllowed("core.local", true))
        assertTrue(deviceAddressAllowed("127.0.0.1", false))
    }

    @Test fun nativeIdentityRoundTrip() {
        val backend = checkNotNull(nativeBackend)
        val seed = backend.generateSeed()
        try {
            val key = backend.publicKey(seed)
            assertEquals(64, key.length)
            assertEquals(key, backend.publicKey(seed))
            assertEquals(16, deviceFp(key).length)
        } finally { seed.fill(0) }
    }

    @Test(timeout = 90_000L) fun realCoreAuthorizesKnownKeyAndDeniesApproval() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT for isolated Core E2E", python != null && root != null)
        val backend = checkNotNull(nativeBackend)
        val seed = backend.generateSeed()
        val process = ProcessBuilder(
            python, "-B", "src/testNoise/live_core.py", root, backend.publicKey(seed),
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val ready = process.inputStream.bufferedReader().lineSequence().first { it.startsWith("READY ") }
            val (_, portStr, pinStr) = ready.split(" ")
            val port = portStr.toInt()
            val pin = checkNotNull(parsePublicKey(pinStr))
            val target = DeviceTarget("127.0.0.1", port, false, pin)
            runBlocking {
                withTimeout(55_000) {
                    val unlisted = backend.factory(target) { backend.generateSeed() }
                    val wrong = backend.factory(
                        DeviceTarget(target.host, port, false, pin.copyOf().also { it[0]++ }),
                    ) { seed.copyOf() }
                    for (factory in listOf(unlisted, wrong)) {
                        try {
                            assertNull(factory.sessionCookie)
                            val rejected = runCatching { factory.connect().close() }.exceptionOrNull()
                            assertTrue("Unauthenticated connection must fail", rejected is DeviceNotVerified)
                        } finally { factory.dispose() }
                    }
                    val factory = backend.factory(target) { seed.copyOf() }
                    val session = RealSessionSource(VadeClientConfig(target.host, port), factory)
                    val http = platformHttpClient(false)
                    try {
                        session.connect()
                        session.state.first { it == RealSessionState.Connected }
                        val token = session.blobToken()
                        assertEquals(43, token.length)
                        val client = checkNotNull(session.client)
                        val denied = runCatching {
                            client.approvalDecide(ApprovalDecideParams("nonexistent", ApprovalDecision.DENY))
                        }.exceptionOrNull()
                        assertEquals("APPROVER_INVALID", (denied as? VadeException)?.code)
                        val base = "http://127.0.0.1:$port"
                        val body = "android-e2e".repeat(260).encodeToByteArray()
                        val uploader = RealAttachmentUploader(
                            BlobByteSource { body }, BlobCredentials { session.blobToken() }, base, http,
                        )
                        val pick = PendingAttachment("sample.txt", "text/plain", body.size.toLong())
                        val file = uploader.upload(pick, "test-upload") {}
                        val fetched = http.get("$base/ui/blob/$file") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                        }
                        assertArrayEquals(body, fetched.bodyAsBytes())
                        val sessionId = client.uiAttach(AttachParams()).sessionId
                        val part = ContentPart.FilePart(file, pick.mime, pick.name, pick.sizeBytes)
                        client.uiSubmit(SubmitParams(sessionId, "android-e2e", listOf(part)))
                    } finally {
                        session.disconnect()
                        http.close()
                        factory.dispose()
                    }
                }
            }
        } finally {
            seed.fill(0)
            process.outputStream.close()
            if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroy()
        }
    }

    @Test(timeout = 90_000L) fun realCoreBindsApprovalToCurrentNativeSession() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT for isolated Core E2E", python != null && root != null)
        val backend = checkNotNull(nativeBackend)
        val seed = backend.generateSeed()
        val process = ProcessBuilder(
            python, "-B", "src/testNoise/live_approval.py", root, backend.publicKey(seed),
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val output = process.inputStream.bufferedReader()
            val ready = output.lineSequence().first { it.startsWith("READY ") }
            val (_, portStr, pinStr, certificate) = ready.split(" ")
            val target = DeviceTarget("127.0.0.1", portStr.toInt(), true, checkNotNull(parsePublicKey(pinStr)))
            // No changes to system trust, no hostname override, and no trust-all manager.
            val cert = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(
                java.util.Base64.getDecoder().decode(certificate).inputStream(),
            )
            val store = java.security.KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setCertificateEntry("loopback", cert)
            }
            val trust = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm(),
            ).apply { init(store) }.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single()
            val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            val http = io.ktor.client.HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
                install(io.ktor.client.plugins.websocket.WebSockets)
                followRedirects = false
                engine { config { sslSocketFactory(tls.socketFactory, trust) } }
            }
            runBlocking {
                withTimeout(55_000) {
                    val factory = vade.noise.DeviceTransportFactory(target, { seed.copyOf() }, http)
                    val session = RealSessionSource(VadeClientConfig(target.host, portStr.toInt(), tls = true), factory)
                    try {
                        session.connect()
                        session.state.first { it == RealSessionState.Connected }
                        val client = checkNotNull(session.client)
                        val sid = session.createSession()
                        assertNull(client.currentApprovalLease(sid))
                        session.chatSnapshot(sid)
                        val first = checkNotNull(session.currentApprovalLease(sid))
                        assertNull(session.currentApprovalLease("not-this-session"))
                        suspend fun forApproval(label: String): TurnApprovalRequired {
                            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                                client.events.filterIsInstance<TurnApprovalRequired>().first { it.sessionId == sid }
                            }
                            client.uiSubmit(SubmitParams(sid, label, listOf(ContentPart.TextPart("preview"))))
                            return waiting.await().also {
                                assertSame(session.currentApprovalLease(sid), it.approvalLeaseToken)
                                assertTrue(it.payload.canReview(sid, System.currentTimeMillis()))
                            }
                        }
                        val offer = forApproval("first")
                        val id = offer.payload.requestId
                        // Fresh attach must recover the *actual* pending offer after missing its event.
                        val chat = ChatState(sid, turns = checkNotNull(session.adapters).turns(sid),
                            wireDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
                        assertTrue(chat.loadHistory())
                        val next = checkNotNull(session.currentApprovalLease(sid))
                        assertNotSame(first, next)
                        val stale = runCatching {
                            session.decideReviewedApproval(sid, id, ApprovalDecision.APPROVE, ApprovalScope.ONCE, first)
                        }.exceptionOrNull()
                        assertEquals("APPROVER_INVALID", (stale as? VadeException)?.code)
                        suspend fun decide(request: String, decision: ApprovalDecision) {
                            val result = async(start = CoroutineStart.UNDISPATCHED) {
                                client.events.filterIsInstance<TurnApprovalResolved>().first {
                                    it.sessionId == sid && it.payload.requestId == request
                                }
                            }
                            val call = chat.items.filterIsInstance<ChatItem.Tool>().single {
                                chat.approvalRequestId(it.call.id) == request
                            }.call.id
                            val review = checkNotNull(chat.approvalReview(call))
                            assertEquals(offer.payload.args, review.args)
                            val allow = decision == ApprovalDecision.APPROVE
                            assertTrue(chat.decideApproval(call, if (allow) Decision.Approve else Decision.Deny, review))
                            assertFalse(chat.decideApproval(call, Decision.Approve, review))
                            val resolved = result.await()
                            assertEquals(decision.raw, resolved.payload.decision)
                            assertEquals(ApprovalOutcome.Pending, chat.approvalOutcome(call))
                            chat.applyLiveEvent(resolved)
                            assertEquals(if (allow) ApprovalOutcome.Allowed else ApprovalOutcome.Denied, chat.approvalOutcome(call))
                            assertNull(chat.approvalReview(call))
                        }
                        try {
                            decide(id, ApprovalDecision.APPROVE)
                            val second = forApproval("second")
                            chat.applyLiveEvent(second)
                            decide(second.payload.requestId, ApprovalDecision.DENY)
                        } finally { chat.dispose() }
                        // C-19 page actions are synchronous and never recovered from a turn snapshot.
                        suspend fun proposePage(label: String): vade.ui.module.PageReview {
                            val args = offer.payload.args as kotlinx.serialization.json.JsonObject
                            val params = ToolCallParams("com.example.download", "dl-1", "queue", "preview", args, label, sid)
                            val token = checkNotNull(client.currentApprovalLease(sid))
                            val reply = client.uiToolCallAuthorized(params, token)
                            return vade.ui.module.PageReview.from(client, token, params, reply)
                        }
                        val expired = proposePage("clock-adjusted")
                        assertTrue(checkNotNull(expired.details()).contains("截止时间"))
                        assertFalse(expired.current(Long.MAX_VALUE))
                        assertFalse(expired.current())
                        assertTrue(runCatching { expired.decide(ApprovalDecision.APPROVE) }.isFailure)
                        val revoked = proposePage("prior-attachment")
                        session.chatSnapshot(sid)
                        assertNull(revoked.details())
                        assertTrue(runCatching { revoked.decide(ApprovalDecision.APPROVE) }.isFailure)
                        val blocked = proposePage("declined")
                        assertNull(blocked.decide(ApprovalDecision.DENY))
                        assertTrue(runCatching { blocked.decide(ApprovalDecision.APPROVE) }.isFailure)
                        val approved = proposePage("accepted")
                        assertTrue(checkNotNull(approved.details()).contains("com.example.download/preview"))
                        assertEquals(ToolCallStatus.OK, approved.decide(ApprovalDecision.APPROVE)?.statusEnum)
                        assertTrue(runCatching { approved.decide(ApprovalDecision.APPROVE) }.isFailure)
                        session.detach(sid)
                        assertNull(session.currentApprovalLease(sid))
                    } finally {
                        session.disconnect()
                        factory.dispose()
                    }
                }
            }
            process.outputStream.write("verify\n".encodeToByteArray())
            process.outputStream.flush()
            assertTrue(output.lineSequence().any { it == "VERIFIED" })
        } finally {
            seed.fill(0)
            process.outputStream.close()
            if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroy()
        }
        assertEquals(0, process.exitValue())
    }
}
