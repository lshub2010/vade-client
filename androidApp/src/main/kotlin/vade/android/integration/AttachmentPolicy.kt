package vade.android.integration

import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import vade.ui.chat.UploadFailedException

internal const val IMAGE_LIMIT = 5 * 1024 * 1024
internal const val FILE_LIMIT = 100 * 1024 * 1024
internal val blobId = Regex("blb_[0-9a-z]{26}")

internal fun attachmentLimit(mime: String): Int = when (mime) {
    "image/jpeg", "image/webp", "image/png" -> IMAGE_LIMIT
    "application/pdf", "application/zip",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> FILE_LIMIT
    else -> if (mime.matches(Regex("text/[a-z0-9.+_-]{1,80}"))) FILE_LIMIT
    else throw UploadFailedException("暂不支持此文件格式。请选择 JPEG、PNG、WebP、PDF、文本、ZIP 或 Office 文件。")
}

internal suspend fun InputStream.measureBounded(limit: Int): Long {
    val buffer = ByteArray(32 * 1024)
    var count = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        if (n < 0) return count
        count += n
        if (n == 0 || count > limit) throw UploadFailedException("文件不可读取或超出大小限制。")
    }
}

internal suspend fun InputStream.readExact(size: Int): ByteArray {
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        currentCoroutineContext().ensureActive()
        val n = read(bytes, offset, minOf(65536, size - offset))
        if (n <= 0) throw UploadFailedException("文件已变更，请重新选择。")
        offset += n
    }
    if (read() != -1) throw UploadFailedException("文件已变更，请重新选择。")
    return bytes
}

/** Capture limits are distinct from the compressed data-plane limits. */
internal const val PICKED_IMAGE_LIMIT = 10 * 1024 * 1024
internal fun mobilePickLimit(mime: String): Int = when {
    mime.startsWith("image/") -> PICKED_IMAGE_LIMIT
    mime.startsWith("text/") -> 10 * 1024 * 1024
    else -> 20 * 1024 * 1024
}

internal fun checkPickedName(name: String) {
    if (name.trimEnd('.', ' ').substringAfterLast('.', "").lowercase() in
        setOf("exe", "dll", "bat", "cmd", "msi", "com", "apk")) {
        throw UploadFailedException("出于安全考虑，不接收可执行文件。")
    }
}

internal fun validateSelection(bytes: ByteArray, mime: String) {
    fun signature(vararg chars: Int) =
        bytes.size >= chars.size && chars.indices.all { bytes[it].toInt() and 255 == chars[it] }
    if (signature(77, 90) || signature(127, 69, 76, 70) || signature(35, 33) ||
        signature(207, 250, 237, 254) || signature(206, 250, 237, 254) || signature(202, 254, 186, 190))
        throw UploadFailedException("出于安全考虑，不接收可执行文件。")
    val kind = when {
        signature(255, 216, 255) -> "image/jpeg"
        signature(137, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
        signature(82, 73, 70, 70) && bytes.size >= 12 &&
            bytes.decodeToString(8, 12) == "WEBP" -> "image/webp"
        signature(37, 80, 68, 70, 45) -> "application/pdf"
        signature(80, 75, 3, 4) || signature(80, 75, 5, 6) -> "application/zip"
        else -> null
    }
    if (kind == "application/zip" && mime.startsWith("application/vnd.openxmlformats-officedocument.")) return
    if (kind == null && mime.startsWith("text/")) {
        val decoder = Charsets.UTF_8.newDecoder()
        val input = java.nio.ByteBuffer.wrap(bytes)
        val scratch = java.nio.CharBuffer.allocate(4096)
        while (true) {
            val status = decoder.decode(input, scratch, true)
            if (status.isError) throw UploadFailedException("请选择 UTF-8 编码的文本文件。")
            if (status.isUnderflow) break
            scratch.clear()
        }
        if (bytes.none { it == 0.toByte() }) return
    }
    if (kind != mime) throw UploadFailedException("文件内容与格式不符，请换一个文件。")
}

internal data class ImageBounds(val width: Int, val height: Int)

internal fun compressedBounds(width: Int, height: Int): ImageBounds {
    if (width !in 1..8000 || height !in 1..8000)
        throw UploadFailedException("图片无法读取或长边超过 8000 像素。")
    val span = maxOf(width, height)
    if (span <= 2048) return ImageBounds(width, height)
    return ImageBounds((width * 2048 / span).coerceAtLeast(1), (height * 2048 / span).coerceAtLeast(1))
}
