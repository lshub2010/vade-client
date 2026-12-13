package vade.android.integration

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import vade.ui.chat.PendingAttachment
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
}
