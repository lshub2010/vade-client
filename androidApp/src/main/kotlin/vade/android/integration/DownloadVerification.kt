package vade.android.integration

import java.security.MessageDigest
import vade.ui.chat.UploadFailedException

private val fullBlobTag = Regex("\"sha256:([0-9a-f]{64})\"")
// RFC 9110 token characters (ASCII). This is syntax validation, not a new attachment-kind grant.
private val mimeToken = Regex("[A-Za-z0-9!#\$%&'*+.^_\u0060|~-]+")
private val byteLength = Regex("[0-9]{1,10}")

/** Metadata of a displayed message part, not a grant to read the blob. */
internal data class BlobDownloadSpec(val fileId: String, val size: Long, val mime: String, val sha256: String? = null) {
    val mediaType: String get() = downloadMime(mime)
    val limit: Long get() = (if (mediaType.startsWith("image/")) IMAGE_LIMIT else FILE_LIMIT).toLong()
}

private fun downloadMime(value: String?): String {
    val raw = value?.substringBefore(';')?.trim().orEmpty()
    val category = raw.substringBefore('/')
    val subtype = raw.substringAfter('/', "")
    if (category.length !in 1..80 || subtype.length !in 1..100 ||
        !mimeToken.matches(category) || !mimeToken.matches(subtype) || category.equals("audio", ignoreCase = true)) {
        throw UploadFailedException("附件格式缺失或不支持。")
    }
    return raw.lowercase()
}

internal fun expectedBlobDigest(spec: BlobDownloadSpec, length: String?, type: String?, etag: String?): String {
    if (length == null || !byteLength.matches(length) || length.toLongOrNull() != spec.size ||
        spec.size !in 1L..spec.limit) {
        throw UploadFailedException("附件长度与消息记录不符，或超出大小限制。")
    }
    if (downloadMime(type) != spec.mediaType) throw UploadFailedException("附件格式与消息记录不符。")
    // RFC-0004 §4.4: only the strong, full-blob ETag names the returned content bytes.
    val digest = etag?.let { fullBlobTag.matchEntire(it)?.groupValues?.get(1) }
        ?: throw UploadFailedException("Core 未提供可校验的附件摘要。")
    if (spec.sha256 != null && digest != spec.sha256) throw UploadFailedException("附件摘要与消息记录不符。")
    return digest
}

private const val THUMBNAIL_MAX_EDGE = 1024 // C-11 attach.thumb_px maximum
private const val THUMBNAIL_MIME = "image/webp"

internal fun requireThumbnailMime(value: String?) {
    if (value?.substringBefore(';')?.trim()?.lowercase() != THUMBNAIL_MIME) {
        throw UploadFailedException("缩略图格式不符。")
    }
}

internal fun requireThumbnailBounds(mime: String?, width: Int, height: Int) {
    requireThumbnailMime(mime)
    if (width !in 1..THUMBNAIL_MAX_EDGE || height !in 1..THUMBNAIL_MAX_EDGE) {
        throw UploadFailedException("缩略图尺寸超出限制。")
    }
}

internal class DownloadVerifier(private val size: Long, private val sha256: String?) {
    private val digest = sha256?.let { MessageDigest.getInstance("SHA-256") }
    private var counted = 0L

    /** Check before writing a block, including the first oversize block. */
    fun include(buffer: ByteArray, bytes: Int) {
        if (bytes !in 1..buffer.size || counted + bytes > size) {
            throw UploadFailedException("下载数据长度异常。")
        }
        counted += bytes
        digest?.update(buffer, 0, bytes)
    }

    fun finish() {
        if (counted != size) throw UploadFailedException("下载不完整，请重试。")
        if (digest != null && digest.digest().toHexString() != sha256) {
            throw UploadFailedException("附件校验失败，未保存文件。")
        }
    }
}
