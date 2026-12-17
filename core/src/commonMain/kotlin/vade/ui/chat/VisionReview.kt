package vade.ui.chat

import kotlinx.serialization.json.JsonPrimitive
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/** A choice about one existing pick. It never contains bytes, a URI, or an instruction to submit. */
data class VisionReview(
    val uploadId: String,
    val name: String,
    val message: String,
    val asFileAllowed: Boolean,
    val canResume: Boolean,
    internal val selected: String?,
    internal val revision: Long?,
    internal val uploaded: Boolean,
) {
    val prompt get() = when {
        !asFileAllowed -> message
        uploaded -> "$message 改为文件后，模型不会读取图片。"
        else -> "$message 尚未上传。可作为文件保存，确认后仍需点击发送。"
    }
    val button get() = when {
        canResume -> "重新检查"
        uploaded -> "改为文件"
        else -> "作为文件上传"
    }
}

internal val StagedAttachment.visionCandidate: Boolean
    get() = !asFile && !requiresSelection && uploadId != null &&
        pending?.width != null && pending.height != null

internal fun List<StagedAttachment>.reviewImage(
    item: StagedAttachment, model: SessionModelSnapshot?,
): VisionReview? {
    if (!item.visionCandidate) return null
    val request = item.pending ?: return null
    val id = item.uploadId ?: return null
    val uploaded = item.attachment.state == AttachmentState.Uploaded
    val entry = model?.current
    val number = 1 + takeWhile { it.uploadId != id }.count {
        it.visionCandidate && it.attachment.state != AttachmentState.Failed
    }
    val reason = when {
        model?.unavailable == true -> "当前模型不可用，请先切换。"
        item.visionRejected -> "服务端未接受这张图片，请切换模型或移除图片。"
        // RFC-0004 §9: absent capabilities do NOT mean a text-only model.
        entry?.inputModalities == null -> null
        "image" !in entry.inputModalities -> "当前模型不支持读图。"
        entry.maxImageBytes != null && request.sizeBytes > entry.maxImageBytes ->
            "超过模型单图上限 ${formatBytes(entry.maxImageBytes)}。"
        entry.maxImagePx != null && maxOf(request.width ?: 0, request.height ?: 0) > entry.maxImagePx ->
            "超过模型长边上限 ${entry.maxImagePx} 像素。"
        entry.maxImagesPerTurn != null && number > entry.maxImagesPerTurn ->
            "此模型每轮最多支持 ${entry.maxImagesPerTurn} 张图片。"
        else -> null
    }
    if (reason == null && !item.awaitingVision) return null
    return VisionReview(
        id, request.name, reason ?: "模型或附件已更改，可以重新检查这张图片。",
        asFileAllowed = reason != null && model?.unavailable != true,
        canResume = reason == null, selected = model?.id,
        revision = model?.catalog?.revision, uploaded = uploaded,
    )
}

internal fun List<StagedAttachment>.firstVisionReview(model: SessionModelSnapshot?): VisionReview? =
    firstNotNullOfOrNull { item ->
        if (item.awaitingVision || item.attachment.state == AttachmentState.Uploaded) reviewImage(item, model)
        else null
    }

internal fun Throwable.isVisionRejection(): Boolean =
    this is VadeException && code == VadeErrorCodes.UNSUPPORTED &&
        (data?.get("capability") as? JsonPrimitive)?.content == "vision"
