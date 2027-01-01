package vade.android.integration

import vade.noise.PairingDrafts

import vade.noise.DraftCipher
import vade.noise.DraftProof
import vade.noise.SealedRows
import vade.ui.chat.ChatState
import vade.ui.chat.ChatTurnGateway
import vade.ui.chat.InMemoryTurnGateway
import vade.ui.chat.PendingAttachment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class PairingDraftsTest {
    private val sid = "same-session-42"
    private val index = SecretKeySpec(ByteArray(32) { (it + 17).toByte() }, "HmacSHA256")
    private val content = SecretKeySpec(ByteArray(32) { (it + 33).toByte() }, "AES")
    private val saved = CountDownLatch(1)
    private val rows = object : SealedRows {
        val data = mutableMapOf<String, String>()
        override fun load(id: String) = data[id]
        override fun save(id: String, payload: String?) {
            if (payload == null) data.remove(id) else data[id] = payload
            saved.countDown()
        }
    }
    private fun cookie(value: String = "test-pair-A") = requireNotNull(DraftProof.cookie(value))
    private fun cipher(proof: DraftProof = cookie(), host: String = "core.test", port: Int = 8443, tls: Boolean = true) =
        DraftCipher(index, content, proof, host, port, tls, rows)

    private fun owner(proof: DraftProof? = cookie()) =
        PairingDrafts({ true }, { proof?.let { cipher(it) } }, Dispatchers.Unconfined, Dispatchers.Unconfined)

    @Test fun sameSessionDifferentPairingColdRestoreAndSendClear() = runBlocking {
        val a = owner()
        assertTrue(a.prepare(sid))
        a.store.save(sid, "给 A 的内容 🧭")
        a.finish()
        val b = owner(cookie("test-pair-B"))
        assertTrue(b.prepare(sid))
        assertEquals("", b.store.load(sid))
        b.store.save(sid, "给 B 的内容")
        b.store.flush()
        b.retire()
        val a2 = owner(cookie())
        assertTrue(a2.prepare(sid))
        assertEquals("给 A 的内容 🧭", a2.store.load(sid))
        a2.store.clear(sid)
        a2.finish()
        val b2 = owner(cookie("test-pair-B"))
        assertTrue(b2.prepare(sid))
        assertEquals("给 B 的内容", b2.store.load(sid))
        assertNull(cipher().read("vade.draft.$sid"))
        assertEquals(1, rows.data.size)
        b2.finish()
    }

    @Test fun unsentFileReceiptsNeedTheSameCredentialAndCannotResumeARead() = runBlocking {
        val real = object : ChatTurnGateway by InMemoryTurnGateway() { override val synthetic = false }
        val original = owner()
        assertTrue(original.prepare(sid))
        val state = ChatState(sid, turns = real, drafts = original.store)
        assertNotNull(state.stageUpload(PendingAttachment("private-pick.txt", "text/plain", 17)))
        state.dispose()
        original.finish()
        assertEquals(1, rows.data.size)
        assertFalse(rows.data.toString().contains("private-pick.txt"))
        assertFalse(rows.data.toString().contains(sid))

        val other = owner(cookie("test-pair-B"))
        assertTrue(other.prepare(sid))
        val foreign = ChatState(sid, turns = real, drafts = other.store)
        assertTrue(foreign.staged.isEmpty())
        foreign.dispose()
        other.finish()

        val back = owner()
        assertTrue(back.prepare(sid))
        val restored = ChatState(sid, turns = real, drafts = back.store)
        val chip = restored.staged.single()
        assertEquals("private-pick.txt", chip.attachment.fileName)
        assertTrue(chip.requiresSelection)
        assertNull(chip.pending)
        assertNull(chip.uploadId)
        assertNull(restored.submit())
        restored.removeStaged(chip.attachment.fileId)
        restored.dispose()
        back.finish()
        assertTrue(rows.data.isEmpty())
    }

    @Test fun identityIncludesBothPeersTransportHostPortAndSession() {
        val local = ByteArray(32) { 7 }
        val remote = ByteArray(32) { 88 }
        val peers = DraftProof.peers(local, remote)
        val text = "private body"
        cipher(peers).write(sid, text) { true }
        assertEquals(text, cipher(DraftProof.peers(local.copyOf(), remote.copyOf())).read(sid))
        assertNull(cipher(DraftProof.peers(local.copyOf().apply { this[31]++ }, remote)).read(sid))
        assertNull(cipher(DraftProof.peers(local, remote.copyOf().apply { this[31]++ })).read(sid))
        assertNull(cipher(DraftProof.peers(remote, local)).read(sid))
        assertNull(cipher().read(sid))
        assertNull(cipher(peers, host = "other.test").read(sid))
        assertNull(cipher(peers, port = 9443).read(sid))
        assertNull(cipher(peers, tls = false).read(sid))
        assertNull(cipher(peers).read("other-session"))
        assertEquals(text, cipher(peers, host = "CORE.TEST").read(sid))
    }

    @Test fun unknownIdentityNeverReadsWritesOrDeletesUnprovenDrafts() = runBlocking {
        assertNull(DraftProof.cookie(null))
        assertNull(DraftProof.cookie("  "))
        rows.data["vade.draft.$sid"] = "legacy-unproven"
        val unknown = owner(null)
        assertTrue(unknown.prepare(sid))
        assertEquals("", unknown.store.load(sid))
        unknown.store.save(sid, "RAM only")
        unknown.store.flush()
        assertEquals("RAM only", unknown.store.load(sid))
        unknown.retire()
        val verified = owner()
        assertTrue(verified.prepare(sid))
        assertEquals("", verified.store.load(sid))
        verified.store.clear(sid)
        verified.finish()
        assertEquals(mapOf("vade.draft.$sid" to "legacy-unproven"), rows.data)
    }

    @Test fun retiringInvalidatesDebounceAndArgumentsAlreadyDispatched() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val old = PairingDrafts({ true }, { cipher() }, Dispatchers.Unconfined, io)
            assertTrue(old.prepare(sid))
            val release = CountDownLatch(1)
            try {
                io.executor.execute { release.await(3, TimeUnit.SECONDS) }
                old.store.save(sid, "queued-old")
                old.store.flush()
                old.store.save(sid, "debounced-old")
                old.retire()
                val next = owner(cookie("test-pair-B"))
                assertTrue(next.prepare(sid))
                next.store.save(sid, "new")
                next.finish()
            } finally { release.countDown() }
            withContext(io) { Unit }
            delay(550)
            assertNull(cipher().read("vade.draft.$sid"))
            assertEquals("new", cipher(cookie("test-pair-B")).read("vade.draft.$sid"))
            assertFalse(old.prepare(sid))
        }
    }

    @Test fun changingProofDuringCommitDropsWriteAndDelete() {
        val disk = cipher()
        var checks = 0
        disk.write(sid, "A") { ++checks == 1 }
        assertTrue(rows.data.isEmpty())
        disk.write(sid, "B") { true }
        checks = 0
        disk.write(sid, null) { ++checks == 1 }
        assertEquals("B", disk.read(sid))
    }

    @Test fun opaqueNamesRandomIvAadAndAuthenticatedCorruption() = runBlocking {
        val key = "vade.draft.$sid"
        val disk = cipher()
        disk.write(key, "secret message") { true }
        val first = rows.data.values.single()
        disk.write(key, "secret message") { true }
        val (name, second) = rows.data.entries.single()
        assertNotEquals(first, second)
        assertTrue(name.matches(Regex("[0-9a-f]{64}")))
        assertTrue(second.matches(Regex("[0-9a-f]+")))
        assertFalse(listOf(sid, "test-pair-A", "secret message", "core.test").any { it in rows.data.toString() })
        disk.write("other", "different") { true }
        rows.data[name] = rows.data.filterKeys { it != name }.values.single()
        assertTrue(runCatching { disk.read(key) }.isFailure) // same AES key, wrong AAD
        rows.data[name] = second.dropLast(1) + if (second.last() == '0') '1' else '0'
        val tampered = rows.data.toMap()
        val recovered = owner()
        assertTrue(recovered.prepare(sid))
        assertEquals("", recovered.store.load(sid))
        recovered.store.save(sid, "temporary")
        recovered.finish()
        assertEquals(tampered, rows.data)
    }

    @Test fun missingKeystoreIsMemoryOnlyNotPlaintextFallback() = runBlocking {
        val locked = PairingDrafts({ true }, { error("unavailable") }, Dispatchers.Unconfined, Dispatchers.Unconfined)
        assertTrue(locked.prepare(sid))
        locked.store.save(sid, "temporary")
        locked.store.flush()
        assertEquals("temporary", locked.store.load(sid))
        locked.finish()
        assertTrue(rows.data.isEmpty())
    }

    @Test fun onlyVerifiedOwnerCanRestoreAndUnverifiedScopeCannotUpgrade() = runBlocking {
        var proof: DraftProof? = cookie()
        var current = true
        var opens = 0
        fun bind() = PairingDrafts.forFactory({ current }, { proof }, { opens++; cipher(it) },
            Dispatchers.Unconfined, Dispatchers.Unconfined)
        val original = bind()
        assertTrue(original.prepare(sid))
        original.store.save(sid, "authenticated")
        original.finish()
        val snapshot = rows.data.toMap()
        proof = null
        val absent = bind()
        proof = cookie()
        assertTrue(absent.prepare(sid))
        assertEquals("", absent.store.load(sid))
        absent.store.save(sid, "unverified")
        absent.finish()
        assertEquals(1, opens)
        assertEquals(snapshot, rows.data)
        val restored = bind()
        assertTrue(restored.prepare(sid))
        assertEquals("authenticated", restored.store.load(sid))
        proof = cookie("rotated")
        restored.store.save(sid, "after-rotation")
        restored.finish()
        assertEquals(snapshot, rows.data)
        current = false
        val stale = bind()
        assertFalse(stale.prepare(sid))
        assertEquals(2, opens)
        stale.retire()
    }

    @Test fun authenticatedDebouncePreservesLatestTextAcrossActualColdRead() = runBlocking {
        val first = owner()
        assertTrue(first.prepare(sid))
        first.store.save(sid, "superseded")
        first.store.save(sid, "草".repeat(200))
        assertTrue(saved.await(3, TimeUnit.SECONDS))
        assertEquals("草".repeat(200), cipher().read("vade.draft.$sid"))
        first.retire()
        val cold = owner()
        assertTrue(cold.prepare(sid))
        assertEquals("草".repeat(200), cold.store.load(sid))
        cold.finish()
    }

    @Test fun retiredOwnerCannotPublishAnInFlightRead() = runBlocking {
        val blocked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val old = PairingDrafts({ true }, {
                blocked.countDown()
                resume.await(3, TimeUnit.SECONDS)
                cipher()
            }, Dispatchers.Unconfined, io)
            val task = java.util.concurrent.CompletableFuture.supplyAsync { runBlocking { old.prepare(sid) } }
            try {
                assertTrue(blocked.await(3, TimeUnit.SECONDS))
                old.retire()
            } finally { resume.countDown() }
            assertFalse(task.get(3, TimeUnit.SECONDS))
        }
    }
}
