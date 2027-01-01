package vade.android.integration

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import vade.ui.chat.UploadFailedException

internal data class UploadImage(val bytes: ByteArray, val mime: String, val name: String)

/** Keep only the compressed, correctly oriented pixels. Arbitrary EXIF (including GPS) and
 * the original selected URI are not retained in the upload request or sent to Core. */
internal suspend fun compressSelection(original: ByteArray, mime: String, name: String): UploadImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(original, 0, original.size, bounds)
    if (bounds.outMimeType != mime) throw UploadFailedException("图片内容与格式不符。")
    val target = compressedBounds(bounds.outWidth, bounds.outHeight)
    val runtime = Runtime.getRuntime()
    val remaining = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
    if (remaining < 16L * target.width * target.height + 16L * 1024 * 1024)
        throw UploadFailedException("可用内存不足，请选择较小的图片。")
    currentCoroutineContext().ensureActive()
    var bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(original))) { decoder, info, _ ->
            if (info.isAnimated) throw UploadFailedException("不支持动图，请先导出静态图片。")
            val size = compressedBounds(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(size.width, size.height)
        }
    } else legacyImage(original, bounds, mime)
    try {
        // PNG keeps transparency. Never send the original file as a compression fallback.
        val transparent = bitmap.hasAlpha()
        val format = if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val uploadMime = if (transparent) "image/png" else "image/jpeg"
        val suffix = if (transparent) ".png" else ".jpg"
        val outputName = name.substringBeforeLast('.').take(175).ifBlank { "图片" } + suffix
        repeat(5) {
            currentCoroutineContext().ensureActive()
            val output = BoundedImageStream()
            if (!bitmap.compress(format, 90, output)) throw UploadFailedException("图片压缩失败，请换一张图片。")
            if (!output.full) return UploadImage(output.result(), uploadMime, outputName)
            val smaller = Bitmap.createScaledBitmap(bitmap, maxOf(1, bitmap.width * 3 / 4),
                maxOf(1, bitmap.height * 3 / 4), true)
            if (smaller !== bitmap) bitmap.recycle()
            bitmap = smaller
        }
        throw UploadFailedException("压缩后仍超过 5 MiB，请选择较小的图片。")
    } finally { bitmap.recycle() }
}

private class BoundedImageStream : OutputStream() {
    private val data = ByteArrayOutputStream()
    var full = false
        private set
    override fun write(b: Int) {
        if (data.size() >= IMAGE_LIMIT) full = true
        if (!full) data.write(b)
    }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > IMAGE_LIMIT - data.size()) full = true
        if (!full) data.write(bytes, offset, length)
    }
    fun result() = data.toByteArray()
}

private fun legacyImage(bytes: ByteArray, bounds: BitmapFactory.Options, mime: String): Bitmap {
    val options = BitmapFactory.Options()
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) > 2048 * sample) sample *= 2
    options.inSampleSize = sample
    val orientation = if (mime == "image/jpeg") {
        bytes.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
    } else 1
    val transform = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: throw UploadFailedException("图片解码失败，请换一张图片。")
    if (transform.isIdentity) return decoded
    val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, transform, true)
    if (rotated !== decoded) decoded.recycle()
    return rotated
}
