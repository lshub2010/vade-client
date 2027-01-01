package vade.ui.app

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import vade.noise.nativeBackend
import vade.ui.chat.PendingAttachment
import vade.ui.chat.ChatState
import vade.ui.pages.real.RealChatTurnGateway
import vade.ui.data.*
import vade.ui.pages.real.RealSources
import vade.ui.platform.DesktopSecretFile
import vade.ui.protocol.*

class DesktopNoiseTest {
    @Test
    fun packagedUniFfiRoundTripsAndUnlocksTheSamePublicKey() = runBlocking {
        val root = Files.createTempDirectory("vade-native-test")
        val path = root.resolve("key")
        try {
            val vault = DesktopDeviceVault(assertNotNull(nativeBackend), DesktopSecretFile(path, "test-desktop"))
            val password = "Vade test vault passphrase".toCharArray()
            val created = vault.open(password, true)
            val publicKey = created.publicKey
            assertTrue(Regex("[0-9a-f]{64}").matches(publicKey))
            assertEquals(16, created.fingerprint.length)
            created.close()
            val second = vault.open(password, false)
            try {
                assertEquals(publicKey, second.publicKey)
                assertFails { second.factory(EntryEndpoint("127.0.0.1", 8443, false), publicKey) }
                assertFails { second.factory(EntryEndpoint("example.test", 8443, false), "ca".repeat(32)) }
            } finally { second.close() }
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(root)
        }
        Unit
    }

    @org.junit.Test(timeout = 90_000L)
    fun normalPairingMountAuthorizesARealBlobWithoutUsingTheBrowserCookie() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val core = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT for an owned isolated Core", python != null && core != null)
        runBlocking {
            val root = Files.createTempDirectory("vade-native-test")
            val path = root.resolve("key")
            val old = PairingStores.storeOverride
            check(PairingRuntime.pairedFactory == null)
            PairingStores.storeOverride = InMemoryPairingStore()
            val vault = DesktopDeviceVault(assertNotNull(nativeBackend), DesktopSecretFile(path, "test-desktop"))
            val user = vault.open("Vade test vault passphrase".toCharArray(), true)
            val process = ProcessBuilder(
                python, "-B", "../androidApp/src/testNoise/live_core.py", core, user.publicKey,
            ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                val ready = process.inputStream.bufferedReader().lineSequence().first { it.startsWith("READY ") }
                val (_, port, pin) = ready.split(" ")
                val target = EntryEndpoint("127.0.0.1", port.toInt(), false)
                withTimeout(55_000L) {
                    pairWorkspaceDevice(target, user, pin)
                    user.close() // onboarding is disposed when the signed-in tree appears
                    val paired = assertIs<PairingRuntimeState.Paired>(PairingRuntime.state)
                    assertNull(paired.factory.sessionCookie)
                    assertNull(PairingStores.load())
                    lateinit var pendingSession: String
                    val sources = assertNotNull(RealSources.of(sessionSourceFrom(RawSourceStrings(null, null, null)), admin = null))
                    val http = platformHttpClient(false)
                    try {
                        val session = sources.session
                        session.connect()
                        session.state.first { it == RealSessionState.Connected }
                        assertEquals(WorkspaceProtection.Noise, currentWorkspaceProtection(paired, session.config, session.state.value))
                        assertTrue(sources.needsDraftRead)
                        assertTrue(sources.prepareDrafts("my-private-session"))
                        sources.drafts.save("my-private-session", "my-private-draft")
                        sources.drafts.flush()
                        val dir = path.resolveSibling("key.drafts")
                        withTimeout(5_000) {
                            while (!Files.exists(dir) || Files.list(dir).use { files -> files.noneMatch { it.fileName.toString().length == 64 } }) delay(10)
                        }
                        val row = Files.list(dir).use { it.findFirst().orElseThrow() }
                        assertFalse(row.fileName.toString().contains("my-private-session"))
                        assertFalse(Files.readString(row).contains("my-private-draft"))
                        val unrelated = assertNotNull(RealSources.of(RealSessionSource(target.host, target.port), admin = null))
                        try {
                            assertFalse(unrelated.needsDraftRead)
                            assertEquals("", unrelated.drafts.load("my-private-session"))
                        } finally { unrelated.close() }
                        val attachments = WorkspaceAttachments(null, WorkspaceMode.Desktop, sources, null)
                        attachments.verifyAuthority()
                        val body = "desktop user attachment".repeat(120).encodeToByteArray()
                        val pick = PendingAttachment("user.txt", "text/plain", body.size.toLong())
                        val file = sources.uploaderFor { body }.upload(pick, "verified-upload") {}
                        val token = session.blobToken()
                        val fetched = http.get("${target.address}/ui/blob/$file") {
                            header(HttpHeaders.Authorization, "Bearer $token")
                        }
                        assertContentEquals(body, fetched.bodyAsBytes())
                        val client = assertNotNull(session.client)
                        val id = client.uiAttach(AttachParams()).sessionId
                        pendingSession = id
                        val moduleAttach = client.uiAttach(AttachParams(id, forceSnapshot = true, queuedUserV1 = true))
                        assertFalse(moduleAttach.queuedUserV1)
                        client.uiSubmit(SubmitParams(id, "desktop-test", listOf(ContentPart.FilePart(file, pick.mime, pick.name, pick.sizeBytes))))
                        // Exercise the normal ChatState gateway, not just a raw RPC.
                        assertTrue(sources.prepareDrafts(id))
                        val chat = ChatState(id, turns = RealChatTurnGateway(session), drafts = sources.drafts)
                        try {
                            withTimeout(10_000) {
                                do {
                                    assertTrue(chat.loadHistory())
                                    if (!chat.canCloseSession) delay(50)
                                } while (!chat.canCloseSession)
                            }
                            assertTrue(chat.messages.isNotEmpty())
                            // This fixture explicitly authorized a module key, NOT a UI device.
                            // Successful Noise, uploads and submit must not imply broader grants.
                            assertFalse(chat.confirmSessionClose())
                            assertFalse(chat.sessionClosed)
                            assertTrue(chat.closeNotice.orEmpty().contains("权限"))
                            assertFalse(session.chatSnapshot(id).closed)
                            // A separate, unsent pick. Do not upload it merely because
                            // the draft will be reopened with the same verified key.
                            assertNotNull(chat.stageUpload(PendingAttachment("private-unsent.txt", "text/plain", 19)))
                            withTimeout(5_000) {
                                while (Files.list(dir).use { files -> files.filter { it.fileName.toString().length == 64 }.count() } != 2L) delay(10)
                            }
                            Files.list(dir).use { files ->
                                files.filter { it.fileName.toString().length == 64 }.forEach {
                                    assertFalse(Files.readString(it).contains("private-unsent.txt"))
                                }
                            }
                        } finally { chat.dispose() }
                    } finally {
                        http.close()
                        sources.close()
                    }
                    assertEquals("", sources.drafts.load("my-private-session"))
                    PairingRuntime.unpair()
                    val restored = vault.open("Vade test vault passphrase".toCharArray(), false)
                    try { pairWorkspaceDevice(target, restored, pin) } finally { restored.close() }
                    val reopened = assertNotNull(RealSources.of(sessionSourceFrom(RawSourceStrings(null, null, null)), admin = null))
                    try {
                        assertTrue(reopened.prepareDrafts("my-private-session"))
                        assertEquals("my-private-draft", reopened.drafts.load("my-private-session"))
                        reopened.drafts.clear("my-private-session")
                        assertTrue(reopened.prepareDrafts(pendingSession))
                        val restoredChat = ChatState(pendingSession, turns = RealChatTurnGateway(reopened.session),
                            drafts = reopened.drafts)
                        try {
                            val receipt = restoredChat.staged.single()
                            assertEquals("private-unsent.txt", receipt.attachment.fileName)
                            assertTrue(receipt.requiresSelection)
                            assertNull(receipt.pending)
                            assertNull(receipt.uploadId)
                            assertFalse(restoredChat.canSend)
                            restoredChat.removeStaged(receipt.attachment.fileId)
                        } finally { restoredChat.dispose() }
                        val dir = path.resolveSibling("key.drafts")
                        withTimeout(5_000) {
                            while (Files.list(dir).use { it.findAny().isPresent }) delay(10)
                        }
                    } finally { reopened.close() }
                }
            } finally {
                user.close()
                PairingRuntime.unpair()
                PairingStores.storeOverride = old
                process.outputStream.close()
                if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroy()
                val dir = path.resolveSibling("key.drafts")
                if (Files.exists(dir)) {
                    Files.list(dir).use { it.forEach(Files::deleteIfExists) }
                    Files.deleteIfExists(dir)
                }
                Files.deleteIfExists(path)
                Files.deleteIfExists(root)
            }
        }
    }
}
