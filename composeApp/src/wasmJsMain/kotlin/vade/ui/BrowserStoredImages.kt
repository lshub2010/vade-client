@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.JsAny
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import vade.ui.app.StoredImageSaveResult
import vade.ui.app.WorkspaceImageDownloadRoute
import vade.ui.app.WorkspaceImageDownloader
import vade.ui.app.WorkspaceStoredImage
import vade.ui.app.expectedStoredImageDigest
import vade.ui.app.requireStoredImage
import vade.ui.app.storedImageName
import vade.ui.app.verifyStoredImage
import vade.ui.chat.UploadFailedException
import vade.ui.data.PairingRuntime
import vade.ui.data.RealSessionSource
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeTransportFactory

private const val MAX_STORED_BYTES = 5 * 1024 * 1024
private const val MAX_THUMB_BYTES = 5 * 1024 * 1024
private const val THUMB_EDGE = 1024
private val thumbnailTag = Regex("\"sha256:([0-9a-f]{64})-thumb\"")

/** Discovery is read-only, credential-free, and confined to the active paired page. */
@Composable
internal fun rememberBrowserStoredImageDownloader(source: RealSessionSource?): WorkspaceImageDownloader? {
    // RealSessionSource.client is volatile, not Compose state. Observe its connection
    // state before reading the client, then use the observable exact socket owner.
    val state = source?.connectionState?.collectAsState()?.value
    val client = remember(source, state) { source?.client }
    val owner = client?.catalogOwner?.collectAsState()?.value
    val factory = PairingRuntime.pairedFactory
    var ready by remember(source, client, owner, factory) { mutableStateOf<BrowserStoredImages?>(null) }
    LaunchedEffect(source, client, owner, factory) {
        if (source != null && client != null && owner != null && factory != null) {
            val scope = BrowserOwnerScope(source, client, owner, factory, window.location.origin)
            if (scope.isCurrent() && supportsOwnerRead(scope) && scope.isCurrent()) {
                ready = BrowserStoredImages(scope)
                while (scope.isCurrent()) delay(250)
                // A same-origin tab can replace the cookie without changing this
                // composable immediately. Retire the presentation and all routes.
                ready = null
            }
        }
    }
    return ready?.takeIf { it.scope.isCurrent() }
}

private class BrowserOwnerScope(
    val source: RealSessionSource,
    private val client: VadeClient,
    private val owner: VadeClient.CatalogOwner,
    private val factory: VadeTransportFactory,
    val origin: String,
) {
    fun isCurrent(): Boolean {
        val page = window.location
        val config = source.config
        val port = page.port.toIntOrNull() ?: 443
        return page.protocol == "https:" && page.origin == origin &&
            config.tls && !config.allowInsecureTls && config.host.equals(page.hostname, ignoreCase = true) &&
            config.port == port && PairingRuntime.pairedFactory === factory && source.usesFactory(factory) &&
            source.client === client && client.ownsCatalog(owner) && factory.requiresDisconnectBeforePairing &&
            !factory.browserSubmissionProof().isNullOrBlank()
    }

    val reads = Semaphore(2)

    fun proof(): String? = if (isCurrent()) factory.browserSubmissionProof() else null
}

private class BrowserStoredImages(val scope: BrowserOwnerScope) : WorkspaceImageDownloader {
    override fun bind(source: RealSessionSource): WorkspaceImageDownloadRoute? =
        if (scope.source === source && scope.isCurrent()) BrowserStoredImageRoute(scope) else null
}

private class BrowserStoredImageRoute(private val scope: BrowserOwnerScope) : WorkspaceImageDownloadRoute {
    private var lastVerified: Pair<WorkspaceStoredImage, String>? = null

    override fun isCurrent(): Boolean = scope.isCurrent()

    override suspend fun read(image: WorkspaceStoredImage, current: () -> Boolean): ByteArray {
        lastVerified = null
        requireStoredImage(image)
        val response = request(image, "stored", image.size.toInt(), MAX_STORED_BYTES, current)
        verifyOrClear(response.bytes) {
            val digest = expectedStoredImageDigest(image, response.length, response.type, response.etag)
            verifyStoredImage(image, response.bytes, digest)
            requireCurrent(current)
            lastVerified = image to digest
        }
        return response.bytes
    }

    override suspend fun thumbnail(image: WorkspaceStoredImage, current: () -> Boolean): ByteArray {
        requireStoredImage(image)
        val response = request(image, "thumbnail", null, MAX_THUMB_BYTES, current)
        verifyOrClear(response.bytes) {
            val digest = thumbnailTag.matchEntire(response.etag)?.groupValues?.get(1)
            if (response.type != "image/webp" || digest == null ||
                (image.sha256.isNotEmpty() && image.sha256 != digest) ||
                !validServerThumbnail(response.bytes)) {
                throw UploadFailedException("无法校验服务器缩略图。")
            }
            requireCurrent(current)
        }
        return response.bytes
    }

    override suspend fun save(
        image: WorkspaceStoredImage, bytes: ByteArray, current: () -> Boolean,
    ): StoredImageSaveResult {
        requireCurrent(current)
        val receipt = lastVerified
        if (receipt == null || receipt.first != image) return StoredImageSaveResult.Failed
        verifyStoredImage(image, bytes, receipt.second)
        requireCurrent(current)
        // This separate explicit click needs current user activation. No window.open,
        // direct server URL, credential copying, auto-open, or persisted blob URL.
        return if (requestLocalImageSave(bytes.toInt8Array(), storedImageName(image))) {
            StoredImageSaveResult.Requested
        } else StoredImageSaveResult.Failed
    }

    private fun requireCurrent(current: () -> Boolean) {
        if (!current() || !scope.isCurrent()) throw UploadFailedException("附件、会话或连接已变更。")
    }

    private suspend fun request(
        image: WorkspaceStoredImage, variant: String, exact: Int?, cap: Int, current: () -> Boolean,
    ): ImageReply = scope.reads.withPermit {
        requireCurrent(current)
        val proof = scope.proof() ?: throw UploadFailedException("此页登录已变更，请重新连接。")
        val valid = { current() && scope.proof() == proof }
        val result = withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine<ImageReply> { wait ->
                if (!valid()) {
                    wait.resumeWithException(UploadFailedException("附件、会话或连接已变更。"))
                    return@suspendCancellableCoroutine
                }
                val cleanup = fetchOwnedImage(
                    scope.origin, proof, image.fileId, variant, exact ?: 0, cap,
                    if (variant == "thumbnail") "image/webp" else image.mime,
                    { wait.isActive && valid() },
                    { data, length, type, etag ->
                        if (wait.isActive) {
                            if (valid()) wait.resume(ImageReply(Int8Array(data).toByteArray(), length, type, etag))
                            else wait.resumeWithException(UploadFailedException("附件、会话或连接已变更。"))
                        }
                    },
                    {
                        if (wait.isActive) wait.resumeWithException(
                            UploadFailedException("该附件不可用，或此浏览器登录没有读取权限。"),
                        )
                    },
                )
                wait.invokeOnCancellation { cancelImageFetch(cleanup) }
            }
        } ?: throw UploadFailedException("读取附件超时。")
        if (!valid()) {
            result.bytes.fill(0)
            throw UploadFailedException("附件、会话或连接已变更。")
        }
        result
    }
}

private data class ImageReply(val bytes: ByteArray, val length: String, val type: String, val etag: String)

private inline fun verifyOrClear(bytes: ByteArray, check: () -> Unit) {
    try {
        check()
    } catch (problem: Throwable) {
        bytes.fill(0)
        throw problem
    }
}

/**
 * Core currently derives a fresh, RGB, lossy Pillow WebP. Bound pixel memory
 * *before* handing the bytes to the image decoder. An unsupported encoding
 * becomes the ordinary type-icon fallback, never a second network request.
 */
internal fun validServerThumbnail(bytes: ByteArray): Boolean {
    if (bytes.size !in 30..MAX_THUMB_BYTES) return false
    fun u(i: Int) = bytes[i].toInt() and 255
    fun le(i: Int, count: Int): Long = (0 until count).fold(0L) { n, j -> n or (u(i + j).toLong() shl (8 * j)) }
    fun tag(i: Int, expected: String) = expected.indices.all { u(i + it) == expected[it].code }
    if (!tag(0, "RIFF") || le(4, 4) != bytes.size - 8L || !tag(8, "WEBP") || !tag(12, "VP8 ")) return false
    val length = le(16, 4)
    if (length < 10L || 20L + length + (length and 1L) != bytes.size.toLong() ||
        (u(20) and 1) != 0 || u(23) != 0x9d || u(24) != 0x01 || u(25) != 0x2a) return false
    val width = le(26, 2) and 0x3fffL
    val height = le(28, 2) and 0x3fffL
    return width in 1L..THUMB_EDGE.toLong() && height in 1L..THUMB_EDGE.toLong()
}

private suspend fun supportsOwnerRead(scope: BrowserOwnerScope): Boolean =
    withTimeoutOrNull(5000L) {
        suspendCancellableCoroutine<Boolean> { wait ->
            if (!scope.isCurrent()) {
                wait.resume(false)
                return@suspendCancellableCoroutine
            }
            val cleanup = probeOwnerRead(scope.origin) { supported ->
                if (wait.isActive) wait.resume(supported && scope.isCurrent())
            }
            wait.invokeOnCancellation { cancelImageFetch(cleanup) }
        }
    } == true

@JsFun("""(origin, done) => {
    const aborter = new AbortController();
    if (location.protocol !== 'https:' || location.origin !== origin) {
        done(false);
        return () => aborter.abort();
    }
    const target = origin + '/ui/blob/read';
    fetch(target, {
        method: 'OPTIONS', mode: 'same-origin', credentials: 'omit', redirect: 'error',
        cache: 'no-store', referrerPolicy: 'strict-origin', signal: aborter.signal
    }).then(resp => {
        done(!resp.redirected && resp.url === target && resp.status === 204 &&
            resp.headers.get('x-vade-blob-read') === 'owner-post-v1');
    }).catch(() => done(false));
    return () => aborter.abort();
}""")
private external fun probeOwnerRead(origin: String, done: (Boolean) -> Unit): JsAny

@JsFun("""(origin, proof, file, variant, exact, cap, expectedMime, isCurrent, done, fail) => {
    const aborter = new AbortController();
    let bytes;
    let reader;
    const target = origin + '/ui/blob/read';
    const run = async () => {
        if (location.protocol !== 'https:' || location.origin !== origin || !isCurrent()) throw 0;
        const response = await fetch(target, {
            method: 'POST', mode: 'same-origin', credentials: 'same-origin', redirect: 'error',
            cache: 'no-store', referrerPolicy: 'strict-origin', signal: aborter.signal,
            headers: {'content-type': 'application/json', 'x-vade-csrf': proof, 'accept': expectedMime},
            body: JSON.stringify({file_id: file, variant})
        });
        if (!isCurrent() || response.status !== 200 || response.url !== target || response.redirected ||
            response.headers.get('x-vade-blob-read') !== 'owner-post-v1' ||
            response.headers.get('x-vade-file-id') !== file ||
            response.headers.get('x-vade-blob-variant') !== variant ||
            response.headers.get('x-content-type-options') !== 'nosniff' ||
            response.headers.has('content-range') ||
            !/^private,\s*no-store$/i.test(response.headers.get('cache-control') || '')) throw 0;
        const length = response.headers.get('content-length') || '';
        const type = response.headers.get('content-type') || '';
        const etag = response.headers.get('etag') || '';
        if (!/^[1-9][0-9]{0,6}$/.test(length) || type !== expectedMime ||
            !/^"sha256:[0-9a-f]{64}(-thumb)?"$/.test(etag) || !response.body) throw 0;
        const n = Number(length);
        if (n > cap || (exact > 0 && n !== exact)) throw 0;
        bytes = new Uint8Array(n);
        reader = response.body.getReader();
        let filled = 0;
        for (;;) {
            if (!isCurrent()) throw 0;
            const chunk = await reader.read();
            if (!isCurrent()) throw 0;
            if (chunk.done) break;
            if (chunk.value.length > n - filled) throw 0;
            bytes.set(chunk.value, filled);
            filled += chunk.value.length;
        }
        if (filled !== n || !isCurrent()) throw 0;
        done(bytes.buffer, length, type, etag);
    };
    run().catch(() => {
        aborter.abort();
        fail();
    }).finally(() => {
        if (bytes) bytes.fill(0);
        if (reader) reader.releaseLock();
    });
    return () => aborter.abort();
}""")
private external fun fetchOwnedImage(
    origin: String, proof: String, file: String, variant: String, exact: Int, cap: Int, expectedMime: String,
    isCurrent: () -> Boolean, done: (ArrayBuffer, String, String, String) -> Unit, fail: () -> Unit,
): JsAny

@JsFun("(cancel) => cancel()")
private external fun cancelImageFetch(cancel: JsAny)

@JsFun("""(data, name) => {
    if (navigator.userActivation?.isActive !== true || location.protocol !== 'https:' || !document.body) return false;
    const link = document.createElement('a');
    if (!('download' in link)) return false;
    let objectUrl;
    let requested = false;
    const revoke = () => {
        if (objectUrl) URL.revokeObjectURL(objectUrl);
        objectUrl = null;
        removeEventListener('pagehide', revoke);
    };
    try {
        objectUrl = URL.createObjectURL(new Blob([data], {type: 'application/octet-stream'}));
        link.href = objectUrl;
        link.download = name;
        link.rel = 'noopener noreferrer';
        link.hidden = true;
        document.body.appendChild(link);
        link.click();
        requested = true;
        addEventListener('pagehide', revoke, {once:true});
        setTimeout(revoke, 15000);
        return true;
    } catch (_) {
        return false;
    } finally {
        link.remove();
        data.fill(0);
        if (!requested) revoke();
    }
}""")
private external fun requestLocalImageSave(data: Int8Array, name: String): Boolean
