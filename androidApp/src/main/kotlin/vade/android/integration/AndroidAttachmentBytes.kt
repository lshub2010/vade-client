package vade.android.integration

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.InputStream
import java.util.IdentityHashMap
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.BlobByteSource
import vade.ui.data.Sha256

/** Retain only picker grants in this composition. Equal display names and sizes are not
 * authority to read a different document, even if the user switched conversations. */
class AndroidAttachmentBytes internal constructor(internal val resolver: ContentResolver) : BlobByteSource {
    private class Pick(val uri: Uri? = null, val compressed: ByteArray? = null)
    private val picks = IdentityHashMap<PendingAttachment, Pick>()
    @Volatile private var generation = 0L

    suspend fun register(uri: Uri): PendingAttachment {
        val owner = generation
        return pickerIo {
            if (uri.scheme != "content") throw UploadFailedException("请从系统选择器选择文件。")
            val mime = resolver.getType(uri)?.lowercase().orEmpty()
            attachmentLimit(mime)
            val limit = mobilePickLimit(mime)
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            var name = "附件"
            var declared: Long? = null
            resolver.query(uri, columns, null, null, null)?.use { row ->
                if (row.moveToFirst()) {
                    val label = row.getColumnIndex(columns[0])
                    val size = row.getColumnIndex(columns[1])
                    if (label >= 0) name = row.getString(label).orEmpty()
                        .substringAfterLast('/').substringAfterLast('\\')
                        .filterNot { it.isISOControl() }.trim().take(180).ifBlank { "附件" }
                    if (size >= 0 && !row.isNull(size)) declared = row.getLong(size).takeIf { it >= 0 }
                }
            }
            checkPickedName(name)
            val pick = Pick(uri)
            val size = declared ?: open(pick).use { it.measureBounded(limit) }
            if (size !in 1L..limit.toLong()) throw UploadFailedException(
                "文件不能为空，当前类型上限 ${limit / 1024 / 1024} MiB。")
            if (mime.startsWith("image/")) {
                val original = open(pick).use { it.readExact(size.toInt()) }
                val image = try {
                    validateSelection(original, mime)
                    compressSelection(original, mime, name)
                } finally { original.fill(0) }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                remember(owner, Pick(compressed = image.bytes), image.name, image.mime, image.bytes.size.toLong())
            } else {
                remember(owner, pick, name, mime, size)
            }
        }
    }

    suspend fun registerPhoto(jpeg: ByteArray): PendingAttachment {
        val owner = generation
        return pickerIo {
            if (jpeg.size !in 1..IMAGE_LIMIT) throw UploadFailedException("照片须小于或等于 5 MiB。")
            remember(owner, Pick(compressed = jpeg.copyOf()), "照片-${UUID.randomUUID()}.jpg", "image/jpeg", jpeg.size.toLong())
        }
    }

    private fun remember(owner: Long, pick: Pick, name: String, mime: String, size: Long): PendingAttachment {
        val limit = attachmentLimit(mime)
        if (size <= 0 || size > limit) throw UploadFailedException("文件不能为空，图片上限 5 MiB，其他文件上限 100 MiB。")
        val bounds = if (mime.startsWith("image/")) {
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                open(pick).use { BitmapFactory.decodeStream(it, null, this) }
                if (outMimeType != mime || outWidth !in 1..2048 || outHeight !in 1..2048) {
                    throw UploadFailedException("图片格式不符或分辨率超过 2048 × 2048。")
                }
            }
        } else null
        val imageHash = if (bounds != null) {
            // Image/camera choices are retained as normalized bytes, never as
            // an original URI. The transport verifies this digest before upload.
            val normalized = pick.compressed ?: throw UploadFailedException("图片未压缩，请重新选择。")
            Sha256.hex(Sha256.digest(normalized))
        } else null
        val request = PendingAttachment(name, mime, size, bounds?.outWidth, bounds?.outHeight, imageHash)
        synchronized(picks) {
            if (generation != owner) throw UploadFailedException("连接已变更，请重新选择。")
            if (picks.size >= 64 || picks.values.sumOf { it.compressed?.size ?: 0 } + (pick.compressed?.size ?: 0) > 4 * IMAGE_LIMIT) {
                throw UploadFailedException("已选附件过多，请先发送或移除。")
            }
            picks[request] = pick
        }
        return request
    }

    override suspend fun bytes(request: PendingAttachment): ByteArray = pickerIo {
        val pick = synchronized(picks) { picks[request] } ?: throw UploadFailedException("请重新选择文件。")
        val runtime = Runtime.getRuntime()
        val remaining = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
        if (remaining < 3 * request.sizeBytes + 8L * 1024 * 1024) throw UploadFailedException("可用内存不足，请选择较小的文件。")
        open(pick).use { it.readExact(request.sizeBytes.toInt()) }.also { validateSelection(it, request.mime) }
    }

    private fun open(pick: Pick): InputStream = pick.compressed?.inputStream()
        ?: pick.uri?.let { resolver.openInputStream(it) } ?: throw UploadFailedException("无法打开附件。")

    internal fun previewFor(request: PendingAttachment): ByteArray? = synchronized(picks) { picks[request]?.compressed }
    fun release(request: PendingAttachment) { synchronized(picks) { picks.remove(request) } }
    fun clear() { synchronized(picks) { picks.clear(); generation++ } }

    private suspend fun <T> pickerIo(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: UploadFailedException) {
            throw e
        } catch (_: Exception) {
            throw UploadFailedException("无法读取附件，请检查文件权限后重新选择。")
        }
    }
}
