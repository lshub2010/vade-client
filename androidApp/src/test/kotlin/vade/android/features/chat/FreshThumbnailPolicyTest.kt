package vade.android.features.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import vade.android.integration.FreshUploadThumbnail
import vade.android.integration.requireFreshThumbnailHeaders
import vade.android.integration.UploadedThumbnail
import vade.android.integration.uploadedThumbnailUnavailable
import vade.ui.chat.AttachmentState
import vade.ui.chat.AttachmentView
import vade.ui.chat.ContentPart
import vade.ui.chat.PendingAttachment
import vade.ui.chat.StagedAttachment
import vade.ui.chat.UploadFailedException

class FreshThumbnailPolicyTest {
    private val fileId = "blb_" + "a".repeat(26)
    private val pick = PendingAttachment("same.png", "image/png", 128, 32, 16)
    private val image = ContentPart.Image(fileId, pick.name, pick.sizeBytes, 32, 16, pick.mime)
    private val staged = StagedAttachment(
        AttachmentView(fileId, pick.name, pick.mime, AttachmentState.Uploaded), image, "uploaded",
        uploadId = "pending-one", pending = pick,
    )

    @Test fun completedSelectionNeverGrantsRestoredUnsentOrDowngradedFiles() {
        assertNotNull(freshThumbnailSelection(staged))
        assertNull(freshThumbnailSelection(staged.copy(requiresSelection = true)))
        assertNull(freshThumbnailSelection(staged.copy(pending = null)))
        assertNull(freshThumbnailSelection(staged.copy(uploadId = null)))
        assertNull(freshThumbnailSelection(staged.copy(awaitingVision = true)))
        assertNull(freshThumbnailSelection(staged.copy(asFile = true)))
        assertNull(freshThumbnailSelection(staged.copy(attachment = staged.attachment.copy(state = AttachmentState.Uploading))))
        assertNull(freshThumbnailSelection(staged.copy(attachment = staged.attachment.copy(state = AttachmentState.Failed))))
        assertNull(freshThumbnailSelection(staged.copy(part = ContentPart.File(fileId, pick.name, 128, pick.mime))))
    }

    @Test fun inFlightSelectionRemainsBoundToItsExactLiveChip() {
        val selection = checkNotNull(freshThumbnailSelection(staged))
        assertTrue(selection.matches(staged))
        assertFalse(selection.matches(staged.copy(pending = pick.copy())))
        assertFalse(selection.matches(staged.copy(uploadId = "other")))
        assertFalse(selection.matches(staged.copy(part = image.copy(fileId = "blb_" + "b".repeat(26)))))
        assertFalse(selection.matches(staged.copy(attachment = staged.attachment.copy(fileId = "other"))))
    }

    @Test fun downgradedAndRestoredChipsDoNotReadLocalImageBytes() {
        assertTrue(allowsLocalImageThumbnail(staged))
        assertFalse(allowsLocalImageThumbnail(staged.copy(asFile = true)))
        assertFalse(allowsLocalImageThumbnail(staged.copy(requiresSelection = true)))
        assertFalse(allowsLocalImageThumbnail(staged.copy(pending = null)))
        assertTrue(PendingThumbnailPickKey(pick) == PendingThumbnailPickKey(pick))
        assertFalse(PendingThumbnailPickKey(pick) == PendingThumbnailPickKey(pick.copy()))
    }

    @Test fun sameBlobDoesNotReplaceTheUploadIdentityOrReconnect() {
        var activeSocket = true
        val receipt = FreshUploadThumbnail("pending-one", pick, fileId, "a".repeat(64)) { activeSocket }
        assertTrue(receipt.matches("pending-one", pick, fileId))
        assertFalse(receipt.matches("pending-two", pick, fileId))
        assertFalse(receipt.matches("pending-one", pick.copy(), fileId))
        assertFalse(receipt.matches("pending-one", pick, "blb_" + "b".repeat(26)))
        activeSocket = false
        assertFalse(receipt.matches("pending-one", pick, fileId))
    }

    @Test fun onlyMissingAndUnsupportedBecomeTheirOwnTypeIconStates() {
        assertTrue(uploadedThumbnailUnavailable(404) === UploadedThumbnail.Missing)
        assertTrue(uploadedThumbnailUnavailable(410) === UploadedThumbnail.Missing)
        assertTrue(uploadedThumbnailUnavailable(415) === UploadedThumbnail.Unsupported)
        assertNull(uploadedThumbnailUnavailable(200))
        assertNull(uploadedThumbnailUnavailable(403))
    }

    @Test fun requiresBoundedLengthAndExactStrongSourceEtag() {
        val digest = "a".repeat(64)
        val valid = "\"sha256:$digest-thumb\""
        requireFreshThumbnailHeaders("42", valid, digest)
        for (length in listOf(null, "0", "5242881", "+42", "0042, 0042")) {
            assertThrows(UploadFailedException::class.java) { requireFreshThumbnailHeaders(length, valid, digest) }
        }
        for (tag in listOf(null, "W/$valid", "\"sha256:$digest\"", valid + ", " + valid,
            "\"sha256:${"b".repeat(64)}-thumb\"")) {
            assertThrows(UploadFailedException::class.java) { requireFreshThumbnailHeaders("42", tag, digest) }
        }
    }
}
