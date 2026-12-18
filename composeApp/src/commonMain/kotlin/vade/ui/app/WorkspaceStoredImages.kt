package vade.ui.app

import androidx.compose.runtime.staticCompositionLocalOf
import vade.ui.chat.ContentPart
import vade.ui.chat.UploadFailedException
import vade.ui.data.RealSessionSource
import vade.ui.data.Sha256

/** Metadata of the committed message, never a grant. Core rechecks device ownership. */
internal data class WorkspaceStoredImage(
    val fileId: String,
    val name: String,
    val size: Long,
    val mime: String,
    val sha256: String = "",
)

internal fun ContentPart.storedImage(): WorkspaceStoredImage? {
    val image = when (this) {
        is ContentPart.Image -> {
            if (width !in 1..2048 || height !in 1..2048) return null
            WorkspaceStoredImage(fileId, name, size, mime, sha256)
        }
        // Text-only model downgrade is deliberately a file part. It stays a file card.
        is ContentPart.File -> WorkspaceStoredImage(fileId, name, size, mime)
        is ContentPart.Text -> return null
    }
    return image.takeIf { runCatching { requireStoredImage(it) }.isSuccess }
}

internal interface WorkspaceImageDownloader {
    fun bind(source: RealSessionSource): WorkspaceImageDownloadRoute?
}

internal interface WorkspaceImageDownloadRoute {
    fun isCurrent(): Boolean
    suspend fun thumbnail(image: WorkspaceStoredImage, current: () -> Boolean): ByteArray? = null
    suspend fun read(image: WorkspaceStoredImage, current: () -> Boolean): ByteArray
    suspend fun save(image: WorkspaceStoredImage, bytes: ByteArray, current: () -> Boolean): StoredImageSaveResult
}

internal enum class StoredImageSaveResult { Saved, Requested, Cancelled, Exists, Failed }

internal val LocalWorkspaceImageDownloader = staticCompositionLocalOf<WorkspaceImageDownloader?> { null }
internal data class WorkspaceImageSource(val platform: WorkspaceImageDownloader, val session: RealSessionSource)
internal val LocalWorkspaceImageSource = staticCompositionLocalOf<WorkspaceImageSource?> { null }

private val imageId = Regex("blb_[0-9a-z]{26}")
private val sha256Hex = Regex("[0-9a-f]{64}")
private val strongImageTag = Regex("\"sha256:([0-9a-f]{64})\"")
private val storedImageLength = Regex("[0-9]{1,7}")
private val storedImageMimes = mapOf("image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp")

internal fun requireStoredImage(image: WorkspaceStoredImage) {
    if (!imageId.matches(image.fileId) || image.mime !in storedImageMimes ||
        image.size !in 1..workspaceAttachmentLimit(image.mime).toLong() ||
        (image.sha256.isNotEmpty() && !sha256Hex.matches(image.sha256))) {
        throw UploadFailedException("存储图片的标识、格式或长度无效。")
    }
}

internal fun expectedStoredImageDigest(
    image: WorkspaceStoredImage, length: String?, type: String?, etag: String?,
): String {
    requireStoredImage(image)
    if (length == null || !storedImageLength.matches(length) || length.toLongOrNull() != image.size ||
        type?.substringBefore(';')?.trim()?.lowercase() != image.mime) {
        throw UploadFailedException("存储图片的长度或格式与消息记录不符。")
    }
    val hash = etag?.let { strongImageTag.matchEntire(it)?.groupValues?.get(1) }
        ?: throw UploadFailedException("Core 未返回可校验的图片摘要。")
    if (image.sha256.isNotEmpty() && image.sha256 != hash) {
        throw UploadFailedException("存储图片的摘要与消息记录不符。")
    }
    return hash
}

internal fun verifyStoredImage(image: WorkspaceStoredImage, bytes: ByteArray, digest: String) {
    requireStoredImage(image)
    if (bytes.size.toLong() != image.size || Sha256.hex(Sha256.digest(bytes)) != digest) {
        throw UploadFailedException("存储图片校验失败，未保存文件。")
    }
    checkWorkspaceContent(image.mime, bytes)
}

internal fun storedImageExtension(image: WorkspaceStoredImage): String {
    requireStoredImage(image)
    return storedImageMimes.getValue(image.mime)
}

internal fun storedImageName(image: WorkspaceStoredImage): String {
    val stem = image.name.substringBeforeLast('.', image.name)
        .map { c -> if (c.isLetterOrDigit() || c == '-' || c == '_') c else '_' }
        .joinToString("").trim('_').take(80).ifBlank { "图片" }
    // Prefix also avoids Windows device names even with a user-selected base name.
    return "Vade-$stem.${storedImageExtension(image)}"
}
