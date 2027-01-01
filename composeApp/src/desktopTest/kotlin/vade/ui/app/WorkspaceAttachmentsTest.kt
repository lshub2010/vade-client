package vade.ui.app

import java.awt.datatransfer.*
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import vade.ui.clipboardImageSelection
import vade.ui.desktopSelection
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import vade.ui.chat.*
import vade.ui.readSelectedFile

class WorkspaceAttachmentsTest {
    @Test fun namesTypesAndImageBoundsAreCheckedBeforeStaging() {
        assertEquals(5 * 1024 * 1024, workspaceAttachmentLimit("image/png"))
        assertEquals(50 * 1024 * 1024, workspaceAttachmentLimit("application/pdf"))
        assertEquals(10 * 1024 * 1024, workspaceAttachmentLimit("text/plain"))
        assertEquals(100 * 1024 * 1024, workspaceAttachmentLimit("application/zip"))
        assertFailsWith<UploadFailedException> { workspaceAttachmentLimit("application/octet-stream") }
        assertFailsWith<UploadFailedException> {
            PickedAttachment("missing.txt", "text/plain", byteArrayOf()).asPending()
        }
        assertFailsWith<UploadFailedException> {
            PickedAttachment("folder/name.txt", "text/plain", byteArrayOf(1)).asPending()
        }
        assertFailsWith<UploadFailedException> {
            PickedAttachment("large.png", "image/png", byteArrayOf(1), 2049, 1).asPending()
        }
        val dimensions = PickedAttachment("ok.webp", "image/webp", "RIFF....WEBP".encodeToByteArray(), 2048, 2048).asPending()
        assertEquals(2048, dimensions.width)
    }

    @Test fun desktopReadsOnlyTheSelectedRegularFileAndReportsItsBasename() = runBlocking {
        val file = Files.createTempFile("vade-selected", ".txt")
        try {
            val content = "本地测试".encodeToByteArray()
            Files.write(file, content)
            val selected = readSelectedFile(file)
            assertEquals(file.fileName.toString(), selected.name)
            assertEquals("text/plain", selected.mime)
            assertContentEquals(content, selected.bytes)
            assertFailsWith<UploadFailedException> { readSelectedFile(file.parent) }
            Unit
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun identicalMetadataCannotRecoverAnotherRequestsBytes() = runBlocking {
        val bytes = SelectedBytes()
        val chat = ChatState("file-selection")
        try {
            val picked = PickedAttachment("note.txt", "text/plain", byteArrayOf(4, 2))
            val id = assertNotNull(bytes.stage(chat, picked))
            val request = assertNotNull(chat.staged.single { it.uploadId == id }.pending)
            assertContentEquals(picked.bytes, bytes.bytes(request))
            assertFailsWith<UploadFailedException> { bytes.bytes(request.copy()) }
            assertNull(bytes.stage(chat, picked))
            assertTrue(chat.cancelUpload(id))
            bytes.prune(chat)
            assertFailsWith<UploadFailedException> { bytes.bytes(request) }
            Unit
        } finally {
            bytes.release(chat)
            chat.dispose()
        }
    }


    @Test fun normalizedDesktopChoiceCarriesTheDigestOfTheSameRetainedBytes() = runBlocking {
        val file = Files.createTempFile("vade-original", ".png")
        val chat = ChatState("verified-normalized-picker")
        val selectedBytes = SelectedBytes()
        try {
            val original = BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB)
            original.setRGB(1, 2, 0x001C7E30)
            ImageIO.write(original, "png", file.toFile())
            val picked = readSelectedFile(file)
            val id = assertNotNull(selectedBytes.stage(chat, picked))
            val pending = assertNotNull(chat.staged.single { it.uploadId == id }.pending)
            val bytes = selectedBytes.bytes(pending)
            assertContentEquals(picked.bytes, bytes)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            assertEquals(digest, pending.imageSha256)
            assertFailsWith<UploadFailedException> { selectedBytes.bytes(pending.copy()) }
            Unit
        } finally {
            selectedBytes.release(chat)
            chat.dispose()
            Files.deleteIfExists(file)
        }
    }

    @Test fun retryKeepsBytesUntilSuccessThenReleasesThem() = runBlocking {
        val bytes = SelectedBytes()
        var attempts = 0
        val uploader = AttachmentUploader { request, _, _ ->
            assertContentEquals(byteArrayOf(42), bytes.bytes(request))
            attempts++
            if (attempts == 1) throw UploadFailedException("retry")
            "blb_test"
        }
        val chat = ChatState("file-retry", uploader = uploader)
        try {
            val id = assertNotNull(bytes.stage(chat, PickedAttachment("test.txt", "text/plain", byteArrayOf(42))))
            val request = assertNotNull(chat.staged.single { it.uploadId == id }.pending)
            chat.runUpload(id)
            bytes.prune(chat)
            assertTrue(chat.retryUpload(id))
            chat.runUpload(id)
            assertEquals(2, attempts)
            bytes.prune(chat)
            assertFailsWith<UploadFailedException> { bytes.bytes(request) }
            Unit
        } finally {
            bytes.release(chat)
            chat.dispose()
        }
    }

    @Test fun renamedExecutablesBinaryTextAndContainerMismatchesNeverStage() {
        for (file in listOf(
            PickedAttachment("report.png", "image/png", "MZ...".encodeToByteArray(), 1, 1),
            PickedAttachment("report.CmD", "text/plain", "document".encodeToByteArray()),
            PickedAttachment("report.txt", "text/plain", byteArrayOf(65, 0, 66)),
            PickedAttachment("report.txt", "text/plain", byteArrayOf(65, -1, 66)),
            PickedAttachment("report.txt", "text/plain", "%PDF-1.7".encodeToByteArray()),
            PickedAttachment("report.pdf", "application/pdf", "plain".encodeToByteArray()),
        )) assertFailsWith<UploadFailedException> { file.asPending() }
        checkWorkspaceFile("test.png", "image/png", MAX_IMAGE_INPUT.toLong())
        assertFailsWith<UploadFailedException> { checkWorkspaceFile("test.png", "image/png", MAX_IMAGE_INPUT + 1L) }
    }

    @Test fun batchesAreLazyAndBoundedWithPerFileErrorsAndNoCrossDraftDeliveries() = runBlocking {
        val owner = ChatState("batch")
        val bytes = SelectedBytes()
        val reads = mutableListOf<Int>()
        val selection = WorkspaceSelection(11) { index ->
            reads += index
            if (index == 1) throw UploadFailedException("拒绝")
            PickedAttachment("$index.txt", "text/plain", "file $index".encodeToByteArray())
        }
        val notice = assertNotNull(stageSelection(owner, bytes, selection))
        assertTrue("第 2 个：拒绝" in notice)
        assertTrue("最多 10 个" in notice)
        assertEquals((0..9).toList(), reads)
        assertEquals(9, owner.staged.size)
        owner.dispose()
        stageSelection(owner, bytes, selection)
        assertEquals(10, reads.size)
    }

    @Test fun reorderRetainsRequestAndUploadIdentityAndTheSubmissionFollowsTheChips() = runBlocking {
        val bytes = SelectedBytes()
        val owner = ChatState("order", uploader = AttachmentUploader { _, id, _ -> "blb_$id" })
        try {
            val ids = (0..3).map { assertNotNull(bytes.stage(owner, PickedAttachment("$it.txt", "text/plain", "file $it".encodeToByteArray()))) }
            val last = owner.staged.last()
            assertFalse(owner.moveStaged(-1, 0))
            assertFalse(owner.moveStaged(1, 4))
            assertFalse(owner.moveStaged(1, 1))
            assertTrue(owner.moveStaged(3, 0))
            assertSame(last, owner.staged.first())
            ids.forEach { owner.runUpload(it) }
            bytes.prune(owner)
            assertNull(bytes.stage(owner, PickedAttachment("renamed.txt", "text/plain", "file 0".encodeToByteArray())))
            assertTrue(owner.cancelUpload(ids[2]))
            assertNotNull(owner.submit())
            val message = owner.items.filterIsInstance<ChatItem.Message>().last { it.message.role == ChatRole.User }.message
            assertEquals(listOf("3.txt", "0.txt", "1.txt"), message.attachments.map { (it as ContentPart.File).name })
        } finally { bytes.release(owner); owner.dispose() }
    }

    @Test fun desktopMultiFileDropAndImagePasteNeverConsumeOrdinaryText() = runBlocking {
        assertNull(clipboardImageSelection(StringSelection("粘贴文字")))
        assertNull(desktopSelection(emptyList()))
        val image = BufferedImage(3000, 1200, BufferedImage.TYPE_INT_ARGB)
        val transfer = object : Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.imageFlavor
            override fun getTransferData(flavor: DataFlavor): Any = image
        }
        val pasted = assertNotNull(clipboardImageSelection(transfer)).read(0)
        assertEquals(2048, pasted.width)
        assertEquals(819, pasted.height)
        pasted.asPending()
        val store = SelectedBytes()
        val owner = ChatState("preview", uploader = AttachmentUploader { _, _, _ -> "blb_preview" })
        try {
            val id = assertNotNull(store.stage(owner, pasted))
            assertSame(pasted.bytes, store.images(owner)[id])
            owner.runUpload(id)
            store.prune(owner)
            assertNull(store.images(owner)[id])
            assertSame(pasted.bytes, store.images(owner)["blb_preview"])
            store.release(owner)
            assertNull(store.images(owner)["blb_preview"])
        } finally { owner.dispose() }
        val imagePath = Files.createTempFile("test-dimensions", ".png")
        val note = Files.createTempFile("test-drop", ".txt")
        try {
            ImageIO.write(image, "png", imagePath.toFile())
            Files.writeString(note, "selected notes")
            val batch = assertNotNull(desktopSelection(listOf(imagePath.toFile(), note.toFile())))
            assertEquals(2, batch.count)
            val normalized = batch.read(0).asPending()
            assertEquals(2048, normalized.width)
            assertTrue(normalized.sizeBytes in 1L..5242880L)
            assertEquals("text/plain", batch.read(1).asPending().mime)
        } finally { Files.deleteIfExists(imagePath); Files.deleteIfExists(note) }
        Unit
    }
}
