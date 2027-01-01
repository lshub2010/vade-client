package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import vade.ui.app.WorkspaceStoredImage
import vade.ui.app.storedImage
import vade.ui.chat.AttachmentState
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.chat.PendingAttachment
import vade.ui.chat.StagedAttachment

/** Scope is one real, completed picker-backed upload in this process. */
internal class FreshUploadReceipt internal constructor(
    val uploadedId: String,
    val part: ContentPart,
    val image: WorkspaceStoredImage,
    val width: Int,
    val height: Int,
    private val selected: PendingAttachment,
) {
    fun stillPresent(staged: List<StagedAttachment>): Boolean =
        staged.singleOrNull { it.uploadId == uploadedId }?.let {
            !it.requiresSelection && !it.awaitingVision && it.pending === selected &&
                it.attachment.state == AttachmentState.Uploaded && it.part == part &&
                it.attachment.fileId == image.fileId && it.attachment.mime == image.mime
        } == true

    // A Compose render/effect key; matching data must not stand in for the same picker selection.
    override fun equals(other: Any?): Boolean =
        other is FreshUploadReceipt && selected === other.selected && uploadedId == other.uploadedId &&
            part == other.part && image == other.image && width == other.width && height == other.height

    override fun hashCode(): Int = 31 * uploadedId.hashCode() + part.hashCode()
}

internal fun freshUploadReceipt(chip: StagedAttachment): FreshUploadReceipt? {
    // Draft recovery deliberately supplies neither this process's pick nor a
    // completed grant. Do not obtain a bearer or fetch for restored chips.
    if (chip.requiresSelection || chip.awaitingVision || chip.attachment.state != AttachmentState.Uploaded) return null
    val uploadId = chip.uploadId?.takeIf { it.isNotBlank() } ?: return null
    val selected = chip.pending ?: return null
    val width = selected.width?.takeIf { it in 1..2048 } ?: return null
    val height = selected.height?.takeIf { it in 1..2048 } ?: return null
    // A user-confirmed file stays a file card. MIME and picker dimensions
    // alone never authorize automatically reading a thumbnail for that card.
    val part = chip.part as? ContentPart.Image ?: return null
    val image = part.storedImage() ?: return null
    if (image.fileId != chip.attachment.fileId || image.mime != chip.attachment.mime ||
        image.mime != selected.mime || image.size != selected.sizeBytes) return null
    return FreshUploadReceipt(uploadId, chip.part, image, width, height, selected)
}

private data class UploadThumbOrigin(val chat: ChatState, val receipt: FreshUploadReceipt)

@Composable
internal fun freshUploadThumbnail(state: ChatState, chip: StagedAttachment): ServerThumbnail? {
    if (!state.isRealSource || state.isDisposed) return null
    val receipt = freshUploadReceipt(chip) ?: return null
    // Cancel immediately when the user removes/replaces the chip or submits the draft.
    return rememberServerThumbnail(receipt.image, receipt.width, receipt.height,
        UploadThumbOrigin(state, receipt)) {
        !state.isDisposed && receipt.stillPresent(state.staged)
    }
}
