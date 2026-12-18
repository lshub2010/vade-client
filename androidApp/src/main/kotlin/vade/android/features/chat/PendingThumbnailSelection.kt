package vade.android.features.chat

import vade.android.integration.blobId
import vade.ui.chat.AttachmentState
import vade.ui.chat.ContentPart
import vade.ui.chat.PendingAttachment
import vade.ui.chat.StagedAttachment

internal class PendingThumbnailSelection(
    val id: String, val pick: PendingAttachment, val image: ContentPart.Image,
) {
    fun matches(staged: StagedAttachment): Boolean = staged.uploadId == id && staged.pending === pick &&
        staged.part == image && staged.attachment.fileId == image.fileId &&
        staged.attachment.state == AttachmentState.Uploaded && !staged.requiresSelection &&
        !staged.awaitingVision && !staged.asFile
}

internal fun freshThumbnailSelection(staged: StagedAttachment): PendingThumbnailSelection? {
    val id = staged.uploadId ?: return null
    val pick = staged.pending ?: return null
    val image = staged.part as? ContentPart.Image ?: return null
    if (!blobId.matches(image.fileId) || image.width !in 1..2048 || image.height !in 1..2048 ||
        image.width != pick.width || image.height != pick.height || image.mime != pick.mime ||
        image.size != pick.sizeBytes) return null
    return PendingThumbnailSelection(id, pick, image).takeIf { it.matches(staged) }
}
