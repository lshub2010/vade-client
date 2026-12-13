@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import kotlin.JsFun
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.JsAny
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import vade.ui.app.PickedAttachment
import vade.ui.app.WorkspacePicker
import vade.ui.app.WorkspaceSelection
import vade.ui.app.checkWorkspaceFile
import vade.ui.app.checkWorkspaceContent
import vade.ui.chat.UploadFailedException
import vade.ui.data.BlobHttpChannel
import vade.ui.data.BlobHttpRequest
import vade.ui.data.BlobHttpResponse

/**
 * Only a user gesture may open the native picker. A fresh input per invocation
 * also allows selecting the same file again after removing it from the draft.
 */
internal object BrowserPicker : WorkspacePicker {
    override suspend fun pick(): WorkspaceSelection? {
        csrfOrFail()
        val files = suspendCancellableCoroutine<BrowserBatch?> { wait ->
            val cleanup = openPicker(
                { if (wait.isActive) wait.resume(it) },
                { if (wait.isActive) wait.resumeWithException(UploadFailedException("未能打开文件选择器，请再点一次附件按钮。")) },
            )
            wait.invokeOnCancellation { cancelBrowserOperation(cleanup) }
        } ?: return null
        return files.selection()
    }

    override fun observe(onDrop: (WorkspaceSelection) -> Unit, onHover: (Boolean) -> Unit): () -> Unit {
        val off = listenForFiles({ onDrop(it.selection()) }, onHover)
        return { cancelBrowserOperation(off) }
    }
}

private fun BrowserBatch.selection() = WorkspaceSelection(length) { index ->
    csrfOrFail()
    val file = item(index)
    val mime = when (file.type.lowercase()) {
        "application/x-zip-compressed" -> "application/zip"
        "image/jpg" -> "image/jpeg"
        "" -> when (file.name.substringAfterLast('.').lowercase()) {
            "md", "txt", "log" -> "text/plain"
            "csv" -> "text/csv"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            else -> ""
        }
        else -> file.type.lowercase()
    }
    checkWorkspaceFile(file.name, mime, file.size.toLong())
    val data = suspendCancellableCoroutine<ArrayBuffer> { wait ->
        val cleanup = readSelection(file, { if (wait.isActive) wait.resume(it) }, {
            if (wait.isActive) wait.resumeWithException(UploadFailedException("无法读取文件，请检查读取权限。"))
        })
        wait.invokeOnCancellation { cancelBrowserOperation(cleanup) }
    }
    val bytes = Int8Array(data).toByteArray()
    if (!mime.startsWith("image/")) return@WorkspaceSelection PickedAttachment(file.name, mime, bytes)
    checkWorkspaceContent(mime, bytes)
    suspendCancellableCoroutine { wait ->
        val cleanup = normalizeImage(data, mime, { buffer, width, height, type ->
            if (wait.isActive) {
                val suffix = if (type == "image/jpeg") ".jpg" else ".png"
                val name = if (type == mime) file.name else file.name.substringBeforeLast('.') + suffix
                wait.resume(PickedAttachment(name, type, Int8Array(buffer).toByteArray(), width, height))
            }
        }, { reason ->
            if (wait.isActive) wait.resumeWithException(UploadFailedException(reason))
        })
        wait.invokeOnCancellation { cancelBrowserOperation(cleanup) }
    }
}

private external interface BrowserFile : JsAny {
    val name: String
    val type: String
    val size: Double
}

private external interface BrowserBatch : JsAny {
    val length: Int
    fun item(index: Int): BrowserFile
}

@JsFun("""(done, fail) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.hidden = true;
    input.multiple = true;
    input.accept = 'image/jpeg,image/png,image/webp,.pdf,.zip,.docx,.xlsx,.pptx,text/*,.md,.csv,.txt,.log';
    const cleanup = () => { input.onchange = input.oncancel = null; input.remove(); };
    input.onchange = () => {
        const files = Array.from(input.files);
        cleanup();
        done(files.length ? {length: files.length, item: i => files[i]} : null);
    };
    input.oncancel = () => { cleanup(); done(null); };
    document.body.appendChild(input);
    try {
        if (input.showPicker) input.showPicker();
        else if (navigator.userActivation && !navigator.userActivation.isActive) { cleanup(); fail(); }
        else input.click();
    } catch (_) { cleanup(); fail(); }
    return cleanup;
}""")
private external fun openPicker(done: (BrowserBatch?) -> Unit, fail: () -> Unit): JsAny

// Browser FileList becomes unreadable outside drop/paste. Snapshot only file handles in
// the user event. Never ask for clipboard permissions, parse arbitrary HTML or follow URLs.
@JsFun("""(offer, hover) => {
    const app = document.getElementById('vade-app');
    const hasFiles = e => e.dataTransfer && Array.from(e.dataTransfer.types).includes('Files');
    const inside = e => !document.querySelector('dialog[open]') && e.composedPath().includes(app);
    const receive = (e, transfer) => {
        if (!inside(e) || !transfer || !transfer.files.length) return;
        const files = Array.from(transfer.files);
        e.preventDefault();
        e.stopPropagation();
        offer({length: files.length, item: i => files[i]});
    };
    const over = e => {
        if (!hasFiles(e)) return;
        e.preventDefault();
        const active = inside(e);
        // Compose's window drag handler otherwise changes copy to move. Chromium
        // cancels a copy-only OS file drop in that case. Leave text drags alone.
        if (active) e.stopPropagation();
        e.dataTransfer.dropEffect = active ? 'copy' : 'none';
        hover(active);
    };
    const leave = e => { if (!app.contains(e.relatedTarget)) hover(false); };
    const end = () => hover(false);
    const drop = e => {
        end();
        if (hasFiles(e)) {
            e.preventDefault();
            receive(e, e.dataTransfer);
        }
    };
    const paste = e => receive(e, e.clipboardData);
    const handlers = {dragenter:over, dragover:over, dragleave:leave, dragend:end, drop, paste, blur:end};
    for (const [event, fn] of Object.entries(handlers)) window.addEventListener(event, fn, true);
    return () => {
        for (const [event, fn] of Object.entries(handlers)) window.removeEventListener(event, fn, true);
    };
}""")
private external fun listenForFiles(offer: (BrowserBatch) -> Unit, hover: (Boolean) -> Unit): JsAny

@JsFun("""(file, done, fail) => {
    const reader = new FileReader();
    const cleanup = () => {
        reader.onload = reader.onerror = reader.onabort = null;
        if (reader.readyState === 1) reader.abort();
    };
    reader.onerror = reader.onabort = () => { cleanup(); fail(); };
    reader.onload = () => { cleanup(); done(reader.result); };
    try { reader.readAsArrayBuffer(file); } catch (_) { cleanup(); fail(); }
    return cleanup;
}""")
private external fun readSelection(file: BrowserFile, done: (ArrayBuffer) -> Unit, fail: () -> Unit): JsAny

// Never upload the original or its EXIF. Browser rasterization applies orientation and
// produces a single still frame. Preserve transparency by scaling down PNG, not flattening it.
@JsFun("""(data, mime, done, fail) => {
    const img = new Image();
    const canvas = document.createElement('canvas');
    let url, active = true;
    const cleanup = () => {
        active = false;
        img.onload = img.onerror = null;
        img.removeAttribute('src');
        if (url) URL.revokeObjectURL(url);
        canvas.width = canvas.height = 0;
    };
    const error = () => { if (active) { cleanup(); fail('无法转换图片，请换一张静态图片。'); } };
    img.onerror = error;
    img.onload = () => {
        const w = img.naturalWidth, h = img.naturalHeight;
        if (Math.min(w,h) < 1 || Math.max(w,h) > 8000) {
            cleanup(); fail('图片长边不能超过 8000 像素。'); return;
        }
        const render = limit => {
            if (!active) return;
            const scale = Math.min(1, limit / Math.max(w,h));
            const width = canvas.width = Math.max(1, Math.round(w * scale));
            const height = canvas.height = Math.max(1, Math.round(h * scale));
            try {
                const context = canvas.getContext('2d');
                context.imageSmoothingQuality = 'high';
                context.drawImage(img, 0, 0, width, height);
                canvas.toBlob(blob => {
                    if (!active) return;
                    if (!blob || !blob.size) return error();
                    if (blob.size > 5242880) {
                        if (limit <= 768) return error();
                        render(Math.floor(limit * 0.75)); return;
                    }
                    blob.arrayBuffer().then(buffer => {
                        if (!active) return;
                        cleanup(); done(buffer, width, height, blob.type);
                    }, error);
                }, mime === 'image/jpeg' ? mime : 'image/png', 0.90);
            } catch (_) { error(); }
        };
        render(2048);
    };
    try { img.src = url = URL.createObjectURL(new Blob([data], {type:mime})); } catch (_) { error(); }
    return cleanup;
}""")
private external fun normalizeImage(
    data: ArrayBuffer, mime: String, done: (ArrayBuffer, Int, Int, String) -> Unit, fail: (String) -> Unit,
): JsAny

@JsFun("(cancel) => cancel()")
private external fun cancelBrowserOperation(cancel: JsAny)

/** Read only the readable double-submit cookie. The HttpOnly session never enters Kotlin. */
@JsFun("""() => {
    try {
        const prefix = '__Host-ac_csrf=';
        const entry = document.cookie.split(';').map(v => v.trim()).find(v => v.startsWith(prefix));
        return entry ? entry.slice(prefix.length) : '';
    } catch (_) { return ''; }
}""")
private external fun csrfCookie(): String

private fun csrfOrFail() = csrfCookie().ifBlank {
    throw UploadFailedException("此浏览器缺少同源上传凭据。请通过 Core 的安全地址重新配对。")
}

/**
 * RFC-0004 browser channel: Core supplies the upload ID, never a URL. Use the
 * page's origin, not the base tag, reject redirects, and leave Origin, Cookie
 * and Sec-Fetch-Site to the browser. No bearer token is minted or persisted.
 */
internal object BrowserBlobChannel : BlobHttpChannel {
    private const val PATH = "/ui/blob/upload/upl_[0-9a-z]{26}"
    private val part = Regex("$PATH[?]offset=[0-9]+")
    private val complete = Regex("$PATH/complete")
    private val abort = Regex(PATH)

    override suspend fun exchange(request: BlobHttpRequest): BlobHttpResponse {
        val valid = when (request.method) {
            "POST" -> (request.path == "/ui/blob" || complete.matches(request.path)) && request.jsonBody != null
            "PUT" -> part.matches(request.path) && request.bytesBody != null
            "DELETE" -> abort.matches(request.path)
            else -> false
        }
        if (!valid) throw UploadFailedException("附件上传地址无效。")
        val body = when (request.method) {
            "POST" -> request.jsonBody.toString().encodeToByteArray()
            "PUT" -> request.bytesBody
            else -> null
        }
        return withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine<BlobHttpResponse> { wait ->
                val cleanup = exchangeBlob(request.method, request.path, csrfOrFail(), body?.toInt8Array(), { status, buffer ->
                    if (wait.isActive) wait.resume(BlobHttpResponse(status, Int8Array(buffer).toByteArray()))
                }, {
                    if (wait.isActive) wait.resumeWithException(UploadFailedException("未能连接到同源附件服务，请稍后重试。"))
                })
                wait.invokeOnCancellation { cancelBrowserOperation(cleanup) }
            }
        } ?: throw UploadFailedException("附件上传超时，请重试。")
    }
}

@JsFun("""(method, path, csrf, body, done, fail) => {
    const controller = new AbortController();
    fetch(location.origin + path, {
        method, body, signal: controller.signal,
        mode: 'same-origin', credentials: 'same-origin', redirect: 'error', cache: 'no-store',
        headers: {
            'accept': 'application/json', 'x-vade-csrf': csrf,
            'content-type': method === 'PUT' ? 'application/octet-stream' : 'application/json'
        }
    }).then(async response => done(response.status, await response.arrayBuffer())).catch(() => fail());
    return () => controller.abort();
}""")
private external fun exchangeBlob(
    method: String, path: String, csrf: String, body: Int8Array?,
    done: (Int, ArrayBuffer) -> Unit, fail: () -> Unit,
): JsAny
