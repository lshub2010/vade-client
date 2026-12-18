package vade.android.integration

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.widget.Toast
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.RealSessionSource
import vade.ui.data.Sha256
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
    private val saveSerial = Mutex()
    private val freshThumbnails = LinkedHashMap<String, FreshUploadThumbnail>()
    private val thumbnailSlots = Semaphore(2)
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
                synchronized(freshThumbnails) { freshThumbnails.remove(uploadId) }
                val socket = withContext(Dispatchers.Main.immediate) {
                    if (!session.config.tls || session.config.allowInsecureTls ||
                        request.width == null || request.height == null) null else uploadSocket()
                }
                transfer {
                    token() // Fail before loading or hashing a potentially large document.
                    val id = delegate.upload(request, uploadId) { progress.trySend(it) }.also { requireLive() }
                    val digest = if (socket == null) null else picks.previewFor(request)?.let {
                        Sha256.hex(Sha256.digest(it))
                    }
                    if (socket != null && digest != null && blobId.matches(id)) {
                        withContext(Dispatchers.Main.immediate) {
                            if (socket()) synchronized(freshThumbnails) {
                                if (!closed) {
                                    freshThumbnails[uploadId] = FreshUploadThumbnail(uploadId, request, id, digest, socket)
                                    while (freshThumbnails.size > 64) freshThumbnails.remove(freshThumbnails.keys.first())
                                }
                            }
                        }
                    }
                    id
                }
            } finally {
                progress.close()
                reporter.join()
            }
        }
    }

    private fun uploadSocket(): (() -> Boolean)? {
        val opened = session.client ?: return null
        val owner = opened.catalogOwner.value ?: return null
        val current = opened.routeConnectionCheck() ?: return null
        return { !closed && session.client === opened && opened.catalogOwner.value === owner && current() }
    }

    fun freshThumbnail(id: String, request: PendingAttachment, fileId: String): FreshUploadThumbnail? =
        synchronized(freshThumbnails) { freshThumbnails[id] }?.takeIf {
            picks.previewFor(request) != null && it.matches(id, request, fileId)
        }

    suspend fun uploadedThumbnail(
        receipt: FreshUploadThumbnail, isCurrent: suspend () -> Boolean,
    ): UploadedThumbnail = thumbnailSlots.withPermit {
        val guard: suspend () -> Unit = {
            requireOwner {
                withContext(Dispatchers.Main.immediate) {
                    receipt.isCurrent() && synchronized(freshThumbnails) {
                        freshThumbnails[receipt.uploadId] === receipt
                    } && isCurrent()
                }
            }
        }
        guard()
        var unavailable: UploadedThumbnail? = null
        val buffer = ByteArrayOutputStream()
        fetch(receipt.fileId, thumb = true, guard = guard, freshSha = receipt.sourceSha256,
            onUnavailable = { unavailable = it },
        ) { bytes, size -> buffer.write(bytes, 0, size) }
        guard()
        unavailable ?: UploadedThumbnail.Bytes(buffer.toByteArray())
    }

    suspend fun thumbnail(fileId: String, isCurrent: suspend () -> Boolean): ByteArray {
        val buffer = ByteArrayOutputStream()
        fetch(fileId, thumb = true, guard = { requireOwner(isCurrent) }) { bytes, size ->
            buffer.write(bytes, 0, size)
        }
        requireOwner(isCurrent)
        return buffer.toByteArray()
    }

    /** Verify all bytes before showing the picker. No user document exists during network I/O. */
    suspend fun save(
        context: Context,
        spec: BlobDownloadSpec,
        chooseDestination: suspend (String) -> Uri?,
        isCurrent: suspend () -> Boolean,
    ): Boolean = transfer {
        saveSerial.withLock {
            requireOwner(isCurrent)
            val scratch = File.createTempFile("vade-attachment-", ".tmp", context.cacheDir)
            try {
                RandomAccessFile(scratch, "rw").use { stage ->
                    // Unlink while open. Android reclaims the staged bytes even
                    // if the process is stopped with the external picker visible.
                    if (!scratch.delete()) throw UploadFailedException("无法准备私有下载空间。")
                    fetch(spec.fileId, thumb = false, expected = spec, guard = { requireOwner(isCurrent) }) { bytes, size ->
                        stage.write(bytes, 0, size)
                    }
                    stage.seek(0L)
                    requireOwner(isCurrent)
                    val output = chooseDestination(spec.mediaType) ?: return@withLock false
                    publish(context, stage, output, spec.size, isCurrent)
                    true
                }
            } finally {
                if (scratch.exists()) scratch.delete()
            }
        }
    }

    private suspend fun requireOwner(isCurrent: suspend () -> Boolean) {
        requireLive()
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw UploadFailedException("会话、附件或连接已变更，请返回原消息重新保存。")
    }

    private suspend fun publish(
        context: Context, stage: RandomAccessFile, output: Uri, size: Long, isCurrent: suspend () -> Boolean,
    ) {
        // The picker may have created an empty placeholder before we receive its result.
        // A stale request must not open, query, or delete even that URI.
        currentCoroutineContext().ensureActive()
        if (closed || !isCurrent()) {
            throw UploadFailedException("会话或连接已变更，未写入附件；所选位置可能留有空文档。")
        }
        if (output.scheme != "content" || !DocumentsContract.isDocumentUri(context, output)) {
            throw UploadFailedException("请选择系统文件选择器中的有效保存位置。")
        }
        val resolver = picks.resolver
        var attemptedWrite = false
        try {
            requireOwner(isCurrent)
            attemptedWrite = true
            val sink = resolver.openOutputStream(output, "wt") ?: throw UploadFailedException("无法写入所选位置。")
            sink.use {
                val buffer = ByteArray(64 * 1024)
                var remaining = size
                while (remaining > 0L) {
                    requireOwner(isCurrent)
                    val count = minOf(remaining, buffer.size.toLong()).toInt()
                    stage.readFully(buffer, 0, count)
                    currentCoroutineContext().ensureActive()
                    it.write(buffer, 0, count)
                    remaining -= count
                }
                requireOwner(isCurrent)
            }
            requireOwner(isCurrent)
        } catch (error: Exception) {
            // This URI has to be from our still-current ACTION_CREATE_DOCUMENT result,
            // which creates a new document. A provider's delete flag alone is not consent.
            val removed = attemptedWrite && withContext(NonCancellable) {
                if (closed || !isCurrent()) false else {
                    val deletable = runCatching {
                        val column = DocumentsContract.Document.COLUMN_FLAGS
                        resolver.query(output, arrayOf(column), null, null, null)?.use { flags ->
                            val index = flags.getColumnIndex(column)
                            flags.moveToFirst() && index >= 0 &&
                                (flags.getInt(index) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                        } ?: false
                    }.getOrDefault(false)
                    deletable && !closed && isCurrent() &&
                        runCatching { DocumentsContract.deleteDocument(resolver, output) }.getOrDefault(false)
                }
            }
            if (error is CancellationException) {
                if (attemptedWrite && !removed) Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "保存已取消，所选位置可能仍有未完成文件。", Toast.LENGTH_LONG).show()
                }
                throw error
            }
            if (attemptedWrite && !removed) throw UploadFailedException("保存未完成，所选位置可能留有不完整文件。")
            throw error
        }
    }

    private suspend fun fetch(
        fileId: String,
        thumb: Boolean,
        expected: BlobDownloadSpec? = null,
        guard: suspend () -> Unit = {},
        freshSha: String? = null,
        onUnavailable: (UploadedThumbnail) -> Unit = {},
        consume: (ByteArray, Int) -> Unit,
    ) = transfer {
        if (!blobId.matches(fileId)) throw UploadFailedException("无效的附件标识。")
        guard()
        val url = "$base/ui/blob/$fileId" + if (thumb) "?v=thumb" else ""
        val bearer = token()
        guard()
        val limit = if (thumb) IMAGE_LIMIT else FILE_LIMIT
        withTimeoutOrNull(if (freshSha == null) 120_000L else 12_000L) {
            http.prepareGet(url) {
                header(HttpHeaders.Authorization, "Bearer $bearer")
                if (freshSha != null) {
                    header(HttpHeaders.Accept, "image/webp")
                    header(HttpHeaders.AcceptEncoding, "identity")
                    header(HttpHeaders.CacheControl, "no-store")
                }
            }.execute { response ->
                requireLive()
                guard()
                val status = response.status.value
                if (freshSha != null) uploadedThumbnailUnavailable(status)?.let {
                    onUnavailable(it)
                    return@execute
                }
                val length = response.headers.getAll(HttpHeaders.ContentLength)?.singleOrNull()
                if (freshSha != null) {
                    val encoding = response.headers.getAll(HttpHeaders.ContentEncoding)
                    if ((encoding != null && encoding != listOf("identity")) ||
                        response.headers.getAll(HttpHeaders.ContentRange) != null)
                        throw UploadFailedException("服务器缩略图传输格式无效。")
                    requireFreshThumbnailHeaders(length, response.headers.getAll(HttpHeaders.ETag)?.singleOrNull(), freshSha)
                }
                val size = length?.toLongOrNull() ?: -1
                if (response.status.value != 200 || size !in 1L..limit.toLong()) {
                    throw UploadFailedException("附件不可用，或大小超出限制。")
                }
                val type = response.headers.getAll(HttpHeaders.ContentType)?.singleOrNull()
                if (thumb) requireThumbnailMime(type)
                val digest = expected?.let {
                    expectedBlobDigest(it, length, type,
                        response.headers.getAll(HttpHeaders.ETag)?.singleOrNull())
                }
                // A thumbnail ETag names its source blob, not the bytes of the derived image.
                val verifier = DownloadVerifier(size, digest)
                val input = response.bodyAsChannel()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    requireLive()
                    guard()
                    val bytes = input.readAvailable(buffer, 0, buffer.size)
                    if (bytes < 0) break
                    if (bytes == 0) continue
                    verifier.include(buffer, bytes)
                    currentCoroutineContext().ensureActive()
                    if (freshSha != null) guard()
                    consume(buffer, bytes)
                }
                verifier.finish()
                guard()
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
        synchronized(freshThumbnails) { freshThumbnails.clear() }
        channel.close()
    }
}
