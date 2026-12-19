package vade.ui.pages.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.app.storedImage
import vade.ui.chat.AttachmentState
import vade.ui.chat.AttachmentView
import vade.ui.chat.ContentPart
import vade.ui.chat.PendingAttachment
import vade.ui.chat.StagedAttachment

class FreshUploadThumbnailTest {
    private val id = "blb_" + "1".repeat(26)
    private val selected = PendingAttachment("normalized.png", "image/png", 96, 20, 32)
    private val chip = StagedAttachment(
        AttachmentView(id, selected.name, selected.mime, AttachmentState.Uploaded, 1f),
        ContentPart.Image(id, selected.name, selected.sizeBytes, 20, 32, selected.mime),
        uploadedDetail = "已上传", uploadId = "exact-current-pick", pending = selected,
    )

    @Test
    fun onlyCompletedFreshPickMayFetchAndItMustRemainTheSameReceipt() {
        val receipt = assertNotNull(freshUploadReceipt(chip))
        assertTrue(receipt.stillPresent(listOf(chip)))
        assertFalse(receipt.stillPresent(emptyList()))
        assertFalse(receipt.stillPresent(listOf(chip, chip)))
        assertFalse(receipt.stillPresent(listOf(chip.copy(uploadId = "replacement"))))
        assertFalse(receipt.stillPresent(listOf(chip.copy(pending = selected.copy()))))
        assertFalse(receipt.stillPresent(listOf(chip.copy(part = ContentPart.File(id, "different.png", 96, "image/png")))))
        assertNull(freshUploadReceipt(chip.copy(attachment = chip.attachment.copy(state = AttachmentState.Uploading))))
        assertNull(freshUploadReceipt(chip.copy(attachment = chip.attachment.copy(state = AttachmentState.Failed))))
        assertNull(freshUploadReceipt(chip.copy(attachment = chip.attachment.copy(fileId = "blb_" + "2".repeat(26)))))
    }

    @Test
    fun priorRenderedBitmapCannotBeReusedWithDifferentPickerObject() {
        val original = assertNotNull(freshUploadReceipt(chip))
        val samePickedObject = assertNotNull(freshUploadReceipt(chip.copy()))
        val differentPickedObjectWithIdenticalData = assertNotNull(freshUploadReceipt(chip.copy(pending = selected.copy())))
        assertEquals(original, samePickedObject)
        assertEquals(original.hashCode(), samePickedObject.hashCode())
        assertNotEquals(original, differentPickedObjectWithIdenticalData)
    }

    @Test
    fun confirmedImageAsFileKeepsExplicitSaveButNeverStartsAnAutomaticThumbnailRead() {
        val file = ContentPart.File(id, selected.name, selected.sizeBytes, selected.mime)
        val downgraded = chip.copy(part = file, asFile = true)
        assertNotNull(file.storedImage()) // The existing explicit save route is still eligible.
        assertNull(freshUploadReceipt(downgraded))
        assertNull(freshUploadReceipt(downgraded.copy(asFile = false))) // The actual part is authoritative.
        assertNotNull(freshUploadReceipt(chip)) // A genuine, current image still qualifies.
    }

    @Test
    fun reopenedOrUnconfirmedDraftNeverMintsAThumbnailReceipt() {
        assertNull(freshUploadReceipt(chip.copy(requiresSelection = true)))
        assertNull(freshUploadReceipt(chip.copy(pending = null)))
        assertNull(freshUploadReceipt(chip.copy(uploadId = null)))
        assertNull(freshUploadReceipt(chip.copy(awaitingVision = true)))
        assertNull(freshUploadReceipt(chip.copy(pending = selected.copy(width = null))))
        assertNull(freshUploadReceipt(chip.copy(pending = selected.copy(sizeBytes = 95))))
    }
}
