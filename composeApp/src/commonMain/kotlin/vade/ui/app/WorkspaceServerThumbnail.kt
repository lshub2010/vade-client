package vade.ui.app

internal const val MAX_STORED_THUMB_BYTES = 5 * 1024 * 1024
private const val MAX_STORED_THUMB_EDGE = 1024 // exact Core C-11 attach.thumb_px maximum
private val thumbnailLength = Regex("[0-9]{1,7}")
private val thumbnailTag = Regex("\"sha256:([0-9a-f]{64})-thumb\"")

/** The thumbnail ETag names the SOURCE, not the derived WebP bytes. */
internal fun serverThumbnailLength(
    image: WorkspaceStoredImage, length: String?, mediaType: String?, etag: String?,
): Int? {
    requireStoredImage(image)
    if (length == null || !thumbnailLength.matches(length) ||
        mediaType?.substringBefore(';')?.trim()?.lowercase() != "image/webp") return null
    val sourceDigest = etag?.let { thumbnailTag.matchEntire(it)?.groupValues?.get(1) } ?: return null
    if (image.sha256.isNotEmpty() && image.sha256 != sourceDigest) return null
    return length.toIntOrNull()?.takeIf { it in 30..MAX_STORED_THUMB_BYTES }
}

/** Core derives one opaque static RGB VP8 WebP image, not a container for user-supplied chunks. */
internal fun canonicalServerThumbnailDimensions(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.size !in 30..MAX_STORED_THUMB_BYTES) return null
    fun u(i: Int) = bytes[i].toInt() and 255
    fun le(i: Int, count: Int): Long =
        (0 until count).fold(0L) { n, j -> n or (u(i + j).toLong() shl (8 * j)) }
    fun tag(i: Int, expected: String) = expected.indices.all { u(i + it) == expected[it].code }
    if (!tag(0, "RIFF") || le(4, 4) != bytes.size - 8L || !tag(8, "WEBP") || !tag(12, "VP8 ")) return null
    val length = le(16, 4)
    if (length < 10L || 20L + length + (length and 1L) != bytes.size.toLong() ||
        (u(20) and 1) != 0 || u(23) != 0x9d || u(24) != 0x01 || u(25) != 0x2a) return null
    val width = (le(26, 2) and 0x3fffL).toInt()
    val height = (le(28, 2) and 0x3fffL).toInt()
    return if (width in 1..MAX_STORED_THUMB_EDGE && height in 1..MAX_STORED_THUMB_EDGE) width to height else null
}
