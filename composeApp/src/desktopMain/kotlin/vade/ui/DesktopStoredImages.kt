package vade.ui

import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.app.StoredImageSaveResult
import vade.ui.app.WorkspaceImageDownloadRoute
import vade.ui.app.WorkspaceImageDownloader
import vade.ui.app.WorkspaceNoiseFactory
import vade.ui.app.WorkspaceStoredImage
import vade.ui.app.expectedStoredImageDigest
import vade.ui.app.requireStoredImage
import vade.ui.app.storedImageExtension
import vade.ui.app.storedImageName
import vade.ui.app.verifyStoredImage
import vade.ui.chat.UploadFailedException
import vade.ui.data.PairingRuntime
import vade.ui.data.RealSessionSource
import vade.ui.pages.real.RealAttachmentUploader
import vade.ui.protocol.platformHttpClient

private object AttachmentPickerAwt : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
}

internal class DesktopStoredImages(private val window: Frame) : WorkspaceImageDownloader {
    override fun bind(source: RealSessionSource): WorkspaceImageDownloadRoute? {
        val config = source.config
        if (!config.tls || config.allowInsecureTls) return null
        val factory = PairingRuntime.pairedFactory as? WorkspaceNoiseFactory ?: return null
        if (!factory.verifiedNoise || !source.usesFactory(factory)) return null
        val client = source.client ?: return null
        val check = client.routeConnectionCheck() ?: return null
        val catalogOwner = client.catalogOwner.value ?: return null
        val base = RealAttachmentUploader.baseUrlOf(config)
        return object : WorkspaceImageDownloadRoute {
            override fun isCurrent(): Boolean = PairingRuntime.pairedFactory === factory && factory.verifiedNoise &&
                source.usesFactory(factory) && source.client === client && client.catalogOwner.value === catalogOwner && check()

            private fun guard(current: () -> Boolean) {
                if (!isCurrent() || !current()) throw UploadFailedException("连接或消息已变更，未保存。")
            }

            override suspend fun read(image: WorkspaceStoredImage, current: () -> Boolean): ByteArray {
                guard(current)
                requireStoredImage(image)
                return withTimeoutOrNull(30_000L) {
                    val token = source.blobToken()
                    guard(current)
                    // Do not use the optional trust-all uploader here. Exactly one
                    // system-trusted TLS origin receives the short-lived device bearer.
                    val baseClient = platformHttpClient(false)
                    try {
                        val http = baseClient.config { followRedirects = false }
                        try {
                            http.prepareGet("$base/ui/blob/${image.fileId}") {
                                header(HttpHeaders.Authorization, "Bearer $token")
                                header(HttpHeaders.AcceptEncoding, "identity")
                            }.execute { response ->
                                guard(current)
                                if (response.status.value != 200) throw UploadFailedException(
                                    "无权读取或找不到附件。只有原上传设备可以下载。")
                                val encoding = response.headers.getAll(HttpHeaders.ContentEncoding)
                                if (encoding != null && encoding != listOf("identity")) {
                                    throw UploadFailedException("附件使用了不支持的传输格式。")
                                }
                                val digest = expectedStoredImageDigest(image,
                                    response.headers.getAll(HttpHeaders.ContentLength)?.singleOrNull(),
                                    response.headers.getAll(HttpHeaders.ContentType)?.singleOrNull(),
                                    response.headers.getAll(HttpHeaders.ETag)?.singleOrNull())
                                val bytes = ByteArray(image.size.toInt()) // validated <= 5 MiB
                                val channel = response.bodyAsChannel()
                                var offset = 0
                                while (offset < bytes.size) {
                                    currentCoroutineContext().ensureActive()
                                    guard(current)
                                    val n = channel.readAvailable(bytes, offset, minOf(65_536, bytes.size - offset))
                                    if (n < 0) throw UploadFailedException("图片下载不完整，未保存。")
                                    offset += n
                                }
                                val extra = ByteArray(1)
                                var remaining: Int
                                do {
                                    currentCoroutineContext().ensureActive()
                                    guard(current)
                                    remaining = channel.readAvailable(extra, 0, 1)
                                } while (remaining == 0)
                                if (remaining > 0) throw UploadFailedException("下载超出声明长度，未保存。")
                                verifyStoredImage(image, bytes, digest)
                                guard(current)
                                bytes
                            }
                        } finally { http.close() }
                    } finally { baseClient.close() }
                } ?: throw UploadFailedException("图片下载超时，未保存。")
            }

            override suspend fun save(image: WorkspaceStoredImage, bytes: ByteArray, current: () -> Boolean): StoredImageSaveResult {
                guard(current)
                val target = withContext(AttachmentPickerAwt) {
                    guard(current)
                    val dialog = FileDialog(window, "保存存储图片（原图未保留）", FileDialog.SAVE)
                    try {
                        dialog.file = storedImageName(image)
                        dialog.isVisible = true
                        dialog.files.singleOrNull()?.toPath()
                    } finally { dialog.dispose() }
                } ?: return StoredImageSaveResult.Cancelled
                guard(current) // user may have switched session or pairing in the native dialog
                return withContext(Dispatchers.IO) {
                    writeDesktopStoredImage(target, image, bytes) {
                        withContext(AttachmentPickerAwt) { guard(current) }
                    }
                }
            }
        }
    }
}

/** No automatic opening, no overwrite, and no partially written destination. */
internal suspend fun writeDesktopStoredImage(
    output: Path, image: WorkspaceStoredImage, bytes: ByteArray, guard: suspend () -> Unit,
): StoredImageSaveResult {
    val ext = storedImageExtension(image)
    if (!output.fileName.toString().endsWith(".$ext", ignoreCase = true) || bytes.size.toLong() != image.size) {
        return StoredImageSaveResult.Failed
    }
    val parent = output.toAbsolutePath().parent ?: return StoredImageSaveResult.Failed
    guard()
    val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    val temp = if (!("posix" in parent.fileSystem.supportedFileAttributeViews())) {
        Files.createTempFile(parent, ".vade-image-", ".part")
    } else Files.createTempFile(parent, ".vade-image-", ".part", privateMode)
    return try {
        Files.newOutputStream(temp, StandardOpenOption.WRITE).use { sink ->
            var offset = 0
            while (offset < bytes.size) {
                currentCoroutineContext().ensureActive()
                guard()
                val length = minOf(65_536, bytes.size - offset)
                sink.write(bytes, offset, length)
                offset += length
            }
        }
        guard()
        currentCoroutineContext().ensureActive()
        // Commit an already complete file without replacing any entry, including
        // a symlink placed after validation. No non-atomic overwrite fallback.
        Files.createLink(output, temp)
        StoredImageSaveResult.Saved
    } catch (_: FileAlreadyExistsException) {
        StoredImageSaveResult.Exists
    } catch (_: UnsupportedOperationException) {
        StoredImageSaveResult.Failed
    } finally {
        Files.deleteIfExists(temp)
    }
}
