package vade.android.integration

import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException

/** Process memory only. A draft, equal pick, or another socket cannot acquire this receipt. */
internal class FreshUploadThumbnail(
    val uploadId: String,
    private val pick: PendingAttachment,
    val fileId: String,
    val sourceSha256: String,
    private val socketIsCurrent: () -> Boolean,
) {
    fun matches(id: String, request: PendingAttachment, blob: String): Boolean =
        uploadId == id && pick === request && fileId == blob && socketIsCurrent()

    fun isCurrent(): Boolean = socketIsCurrent()
}

internal sealed interface UploadedThumbnail {
    data class Bytes(val value: ByteArray) : UploadedThumbnail
    data object Missing : UploadedThumbnail
    data object Unsupported : UploadedThumbnail
}

internal fun uploadedThumbnailUnavailable(status: Int): UploadedThumbnail? = when (status) {
    404, 410 -> UploadedThumbnail.Missing
    415 -> UploadedThumbnail.Unsupported
    else -> null
}

private val thumbLength = Regex("[0-9]{1,7}")
private val thumbEtag = Regex("\"sha256:([0-9a-f]{64})-thumb\"")

internal fun requireFreshThumbnailHeaders(length: String?, etag: String?, sourceSha256: String) {
    // The derivative ETag names the original stored compressed bytes, not the WebP itself.
    if (length == null || !thumbLength.matches(length) ||
        (length.toLongOrNull() ?: -1L) !in 1L..IMAGE_LIMIT.toLong() ||
        etag?.let { thumbEtag.matchEntire(it)?.groupValues?.get(1) } != sourceSha256
    ) throw UploadFailedException("服务器缩略图校验失败。")
}
