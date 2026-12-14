package vade.android.integration

import android.net.Uri
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.RealSessionSource
import vade.ui.pages.real.BlobCredentials
import vade.ui.pages.real.KtorBlobChannel
import vade.ui.pages.real.RealAttachmentUploader
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.platformHttpClient

/** The same device credential gate handles reads and writes. No cookie or admin fallback. */
internal class AndroidUploader(
    private val session: RealSessionSource,
    private val picks: AndroidAttachmentBytes,
) : AttachmentUploader {
    private val base = RealAttachmentUploader.baseUrlOf(session.config)
    private val http = platformHttpClient(false)
    private val channel = KtorBlobChannel(base, BlobCredentials { token() }, http)
    private val delegate = RealAttachmentUploader(picks, channel)
    private val serial = Mutex()
    @Volatile private var closed = false

    private fun requireLive() {
        if (closed) throw UploadFailedException("连接已变更，请重试。")
    }

    suspend fun requireAttachmentAccess() { transfer { token(); Unit } }

    private suspend fun token(): String {
        requireLive()
        return try {
            session.blobToken().also { requireLive() }
        } catch (e: VadeException) {
            throw UploadFailedException(when (e.code) {
                VadeErrorCodes.PERMISSION_DENIED -> "当前会话没有附件权限，Core 要求设备凭据。"
                VadeErrorCodes.UNSUPPORTED -> "Core 未启用或不支持附件。"
                VadeErrorCodes.READ_ONLY_SESSION -> "当前会话只读，无法获取附件凭据。"
                else -> "无法获取附件凭据，请检查连接和权限。"
            })
        }
    }

    override suspend fun upload(
        request: PendingAttachment,
        uploadId: String,
        onProgress: (Float) -> Unit,
    ): String = serial.withLock {
        coroutineScope {
            val progress = Channel<Float>(Channel.CONFLATED)
            val reporter = launch { for (value in progress) onProgress(value) }
            try {
                transfer {
                    token() // Fail before loading or hashing a potentially large document.
                    delegate.upload(request, uploadId) { progress.trySend(it) }.also { requireLive() }
                }
            } finally {
                progress.close()
                reporter.join()
            }
        }
    }

    suspend fun thumbnail(fileId: String): ByteArray {
        val buffer = ByteArrayOutputStream()
        fetch(fileId, thumb = true) { buffer }
        return buffer.toByteArray()
    }

    suspend fun download(fileId: String, output: Uri) {
        if (output.scheme != "content") throw UploadFailedException("请选择有效的保存位置。")
        fetch(fileId, thumb = false) {
            picks.resolver.openOutputStream(output, "wt") ?: throw UploadFailedException("无法写入所选位置。")
        }
    }

    private suspend fun fetch(fileId: String, thumb: Boolean, output: () -> OutputStream) = transfer {
        if (!blobId.matches(fileId)) throw UploadFailedException("无效的附件标识。")
        val url = "$base/ui/blob/$fileId" + if (thumb) "?v=thumb" else ""
        val bearer = token()
        val limit = if (thumb) IMAGE_LIMIT else FILE_LIMIT
        withTimeoutOrNull(120_000L) {
            http.prepareGet(url) {
                header(HttpHeaders.Authorization, "Bearer $bearer")
            }.execute { response ->
                requireLive()
                val size = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1
                if (response.status.value != 200 || size !in 1L..limit.toLong()) {
                    throw UploadFailedException("附件不可用，或大小超出限制。")
                }
                val input = response.bodyAsChannel()
                val buffer = ByteArray(64 * 1024)
                var count = 0L
                output().use { sink ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        requireLive()
                        val bytes = input.readAvailable(buffer, 0, buffer.size)
                        if (bytes < 0) break
                        count += bytes
                        if (count > size) throw UploadFailedException("附件大小异常。")
                        sink.write(buffer, 0, bytes)
                    }
                    if (count != size) throw UploadFailedException("下载不完整，请重试。")
                }
            }
        } ?: throw UploadFailedException("下载超时，请检查网络后重试。")
    }

    private suspend fun <T> transfer(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: UploadFailedException) {
            throw e
        } catch (_: Exception) {
            throw UploadFailedException("附件传输失败，请检查网络及文件权限后重试。")
        }
    }

    fun close() {
        closed = true
        channel.close()
    }
}
