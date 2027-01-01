package vade.ui.chat

import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import vade.ui.platform.InMemoryPreferenceStore
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

class DraftFilesTest {
    private val blob = "blb_" + "a".repeat(26)
    private val sealed = InMemoryPreferenceStore()
    private val text = InMemoryPreferenceStore()
    private fun owner() = DraftStore(store = text, sealedFileRows = sealed)
    private class Gateway : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic = false
        val release = CompletableDeferred<Unit>()
        var fail = false
        var calls = 0
        override suspend fun submit(sessionId: String, parts: List<ContentPart>, clientMsgId: String): SubmitReceipt {
            calls++
            release.await()
            if (fail) throw VadeException(VadeErrorCodes.INVALID_ARGUMENT, "fixture refusal")
            return SubmitReceipt("ack", 0)
        }
    }
    private fun chat(drafts: DraftStore = owner(), remote: Gateway = Gateway(), id: String = "a") =
        ChatState(id, drafts = drafts, turns = remote, wireDispatcher = Dispatchers.Unconfined,
            uploader = AttachmentUploader { picked, _, _ ->
                if (picked.width != null) normalizedJpeg.verifyUpload(picked)
                blob
            })

    private val normalizedJpeg = VerifiedImageFixture("gray32x32.jpg", "photo.jpg", "image/jpeg", 294, 32, 32)
    private val image = normalizedJpeg.pick
    private val doc = PendingAttachment("/private/local/report.pdf", "application/pdf", 211)

    @Test
    fun reopensInOrderWithoutGrantBytesProgressOrANetworkOperation() = runBlocking {
        val first = chat()
        val remote = Gateway()
        first.updateDraft("keep")
        assertNotNull(first.stageUpload(doc))
        first.runUpload(assertNotNull(first.stageUpload(image)))
        assertTrue(first.moveStaged(1, 0))
        first.dispose()
        val record = assertNotNull(sealed.read(DraftStore.filesKey("a")))
        assertTrue(record.contains(blob))
        assertFalse(record.contains(assertNotNull(image.imageSha256)), "restored draft metadata is not an upload grant")
        assertTrue(listOf("private", "local", "progress", "uploadId", "image/jpeg").none(record::contains))
        val second = chat(remote = remote)
        try {
            assertEquals("keep", second.draft)
            assertEquals(listOf("photo.jpg", "report.pdf"), second.staged.map { it.attachment.fileName })
            assertTrue(second.staged.all { it.requiresSelection && it.pending == null && it.uploadId == null &&
                it.attachment.state == AttachmentState.Failed && it.attachment.progress == 0f })
            assertEquals(blob, (second.staged.first().part as ContentPart.File).fileId)
            assertFalse(second.canSend)
            assertNull(second.submit())
            assertEquals(0, remote.calls)
            second.staged.toList().forEach { second.removeStaged(it.attachment.fileId) }
            assertTrue(second.canSend)
            assertTrue(sealed.snapshot().isEmpty())
            assertEquals("keep", text.read("vade.draft.a"))
        } finally { second.dispose() }
    }

    @Test
    fun ordinaryPreferencesNeverContainFileNamesAndMemoryEndsWithTheLogin() {
        val store = DraftStore(store = text)
        val first = chat(store)
        first.stageUpload(image)
        first.dispose()
        val other = chat(store, id = "b")
        assertTrue(other.staged.isEmpty())
        other.dispose()
        val reentered = chat(store)
        assertTrue(reentered.staged.single().requiresSelection)
        reentered.dispose()
        assertTrue(text.snapshot().isEmpty())
        store.forgetMemory()
        val next = chat(store)
        assertTrue(next.staged.isEmpty())
        next.dispose()
    }

    @Test
    fun successRemovesOnlyTheAcknowledgedFilesAndNotANewerDraft() = runBlocking {
        val gateway = Gateway()
        val state = chat(remote = gateway)
        try {
            state.updateDraft("original")
            state.runUpload(assertNotNull(state.stageUpload(image)))
            assertNotNull(state.submit())
            assertFalse(state.canStageFiles)
            assertNotNull(sealed.read(DraftStore.filesKey("a")))
            state.updateDraft("next")
            gateway.release.complete(Unit)
            assertTrue(state.canStageFiles)
            assertEquals("next", state.draft)
            assertTrue(sealed.snapshot().isEmpty())
            assertEquals(1, gateway.calls)
        } finally { state.dispose() }
    }

    @Test
    fun rejectionPreservesTheOriginalUploadAndDoesNotRetryByItself() = runBlocking {
        val gateway = Gateway().apply { fail = true }
        val state = chat(remote = gateway)
        try {
            state.runUpload(assertNotNull(state.stageUpload(image)))
            val ready = state.staged.single()
            assertNotNull(state.submit())
            gateway.release.complete(Unit)
            assertEquals(1, gateway.calls)
            assertEquals(ready, state.staged.single())
            assertTrue(state.canStageFiles)
            assertNotNull(sealed.read(DraftStore.filesKey("a")))
            gateway.fail = false
            assertNotNull(state.submit())
            assertEquals(2, gateway.calls)
            assertTrue(sealed.snapshot().isEmpty())
        } finally { state.dispose() }
    }

    @Test
    fun malformedReceiptsCannotReplaceTextOrInventPickerAccess() {
        text.write("vade.draft.a", "real draft")
        listOf("invalid", """[{"name":"../private/file"}]""", """[{"name":"ok","blob":"unknown"}]""",
            """[{"name":"ok","uri":"content://fixture"}]""", "A".repeat(16_385)).forEach { bad ->
            sealed.write(DraftStore.filesKey("a"), bad)
            val state = chat()
            assertEquals("real draft", state.draft)
            assertTrue(state.staged.isEmpty())
            state.dispose()
        }
    }
}
