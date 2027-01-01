package vade.ui.app

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.data.Sha256
import kotlinx.coroutines.CancellationException
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.ChatState
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.BlobByteSource
import vade.ui.data.BlobHttpChannel
import vade.ui.data.BlobUploaderReal
import vade.ui.chat.AttachmentState
import vade.ui.pages.real.RealSources
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/** Hosts supply bytes only after the user has actively chosen a local file. */
internal fun interface WorkspacePicker {
    suspend fun pick(): WorkspaceSelection?
    fun observe(onDrop: (WorkspaceSelection) -> Unit, onHover: (Boolean) -> Unit): () -> Unit = {}
    /** Desktop only. Browser paste events carry their own user-authorized FileList. */
    fun pastedImage(): WorkspaceSelection? = null
}

/** Keep native File handles lazy: not a single byte is read before authority and count checks. */
internal class WorkspaceSelection(val count: Int, val read: suspend (Int) -> PickedAttachment)

internal class PickedAttachment(
    val name: String, val mime: String, val bytes: ByteArray,
    val width: Int? = null, val height: Int? = null,
)

internal val LocalWorkspacePicker = staticCompositionLocalOf<WorkspacePicker?> { null }
internal val LocalBrowserUploads = staticCompositionLocalOf<BlobHttpChannel?> { null }
internal val LocalWorkspaceIntake = compositionLocalOf<WorkspaceIntake?> { null }
internal val LocalWorkspaceImages = compositionLocalOf<WorkspaceImages?> { null }

/** Only normalized bytes of this draft. Never compute a path or fetch a URL from message content. */
internal class WorkspaceImages {
    private val drafts = mutableStateMapOf<String, ByteArray>()
    private val recent = mutableStateMapOf<String, ByteArray>()
    private val order = mutableListOf<String>()
    operator fun get(key: String): ByteArray? = drafts[key] ?: recent[key]
    fun stage(id: String, data: ByteArray) { drafts[id] = data }
    fun sync(owner: ChatState) {
        for (chip in owner.staged) {
            val id = chip.uploadId ?: continue
            if (chip.attachment.state != AttachmentState.Uploaded) continue
            val bytes = drafts.remove(id) ?: continue
            val fileId = chip.attachment.fileId
            recent[fileId] = bytes
            order.remove(fileId)
            order.add(fileId)
        }
        drafts.keys.retainAll(owner.staged.mapNotNull { it.uploadId }.toSet())
        // Bound retained memory separately from the active byte store. Files are never cached.
        while (order.size > 10 || recent.values.sumOf { it.size.toLong() } > 12L * 1024 * 1024) {
            recent.remove(order.removeAt(0))
        }
    }
}

private const val MAX_FILE_BYTES = 100 * 1024 * 1024
private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
internal const val MAX_IMAGE_INPUT = 20 * 1024 * 1024
private const val MAX_DOCUMENT_BYTES = 50 * 1024 * 1024
private const val MAX_TEXT_BYTES = 10 * 1024 * 1024

internal fun workspaceAttachmentLimit(mime: String): Int = when (mime) {
    "image/jpeg", "image/png", "image/webp" -> MAX_IMAGE_BYTES
    "application/zip" -> MAX_FILE_BYTES
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> MAX_DOCUMENT_BYTES
    else -> if (mime.matches(Regex("text/[a-z0-9.+_-]{1,80}"))) MAX_TEXT_BYTES
        else throw UploadFailedException("请选择 JPEG、PNG、WebP、PDF、Office、ZIP 或文本文件。")
}

internal fun checkWorkspaceFile(name: String, mime: String, size: Long, input: Boolean = true) {
    if (name.isBlank() || name.length > 255 || name.any { it.isISOControl() || it == '/' || it == '\\' }) {
        throw UploadFailedException("文件名无效，请重新选择。")
    }
    if (name.trimEnd(' ', '.').substringAfterLast('.', "").lowercase() in
        setOf("exe", "dll", "bat", "cmd", "msi", "com", "scr")) rejectExecutable()
    val limit = workspaceAttachmentLimit(mime).let {
        if (input && mime.startsWith("image/")) MAX_IMAGE_INPUT else it
    }
    if (size < 1) throw UploadFailedException("不能添加空文件。")
    if (size > limit) throw UploadFailedException("此类文件上限为 ${limit / 1024 / 1024} MiB。")
}

private fun rejectExecutable(): Nothing =
    throw UploadFailedException("出于安全考虑，不接收可执行文件。")

/** Match Core's v1 containers. Do not accept a renamed binary as a document or text. */
internal fun checkWorkspaceContent(mime: String, bytes: ByteArray) {
    fun has(vararg prefix: Int, offset: Int = 0): Boolean =
        bytes.size >= prefix.size + offset && prefix.indices.all { bytes[it + offset].toInt() and 255 == prefix[it] }
    if (has(0x4d, 0x5a) || has(0x7f, 0x45, 0x4c, 0x46) || has(0x23, 0x21) ||
        has(0xcf, 0xfa, 0xed, 0xfe) || has(0xce, 0xfa, 0xed, 0xfe) || has(0xca, 0xfe, 0xba, 0xbe)
    ) rejectExecutable()
    val matches = when {
        has(0xff, 0xd8, 0xff) -> mime == "image/jpeg"
        has(0x89, 0x50, 0x4e, 0x47, 13, 10, 26, 10) -> mime == "image/png"
        has(82, 73, 70, 70) && has(87, 69, 66, 80, offset = 8) -> mime == "image/webp"
        has(37, 80, 68, 70, 45) -> mime == "application/pdf"
        has(80, 75, 3, 4) || has(80, 75, 5, 6) -> mime == "application/zip" ||
            mime.startsWith("application/vnd.openxmlformats-officedocument.")
        mime.startsWith("text/") -> {
            if (0.toByte() in bytes || runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.isFailure)
                throw UploadFailedException("文本文件必须是有效的 UTF-8 编码。")
            true
        }
        else -> false
    }
    if (!matches) throw UploadFailedException("文件内容与声明的格式不符，请换一个文件。")
}

internal fun PickedAttachment.asPending(): PendingAttachment {
    checkWorkspaceFile(name, mime, bytes.size.toLong(), input = false)
    checkWorkspaceContent(mime, bytes)
    if (mime.startsWith("image/")) {
        if (width == null || height == null || width !in 1..2048 || height !in 1..2048) {
            throw UploadFailedException("请使用长宽均不超过 2048 像素的图片。")
        }
    } else if (width != null || height != null) {
        throw UploadFailedException("文件格式不匹配，请重新选择。")
    }
    return PendingAttachment(name, mime, bytes.size.toLong(), width, height)
}

/**
 * Reference identity is deliberate: matching metadata doesn't grant access to another
 * picked file. The UI coroutine owns this store; release bytes on completion/cancel/exit.
 */
internal class SelectedBytes : BlobByteSource {
    private class Entry(val owner: ChatState, val request: PendingAttachment, val bytes: ByteArray)
    private val entries = mutableListOf<Entry>()
    private val previews = mutableMapOf<ChatState, WorkspaceImages>()
    fun images(owner: ChatState) = previews.getOrPut(owner) { WorkspaceImages() }
    // Keep only fingerprints after upload; remove them as soon as a chip leaves the draft.
    private val digests = mutableMapOf<ChatState, MutableMap<String, String>>()

    fun stage(owner: ChatState, picked: PickedAttachment): String? {
        if (owner.isDisposed) return null
        val candidate = picked.asPending()
        if (entries.sumOf { it.bytes.size.toLong() } + candidate.sizeBytes > MAX_FILE_BYTES) {
            throw UploadFailedException("正在上传的文件合计超过 100 MiB。请先等待现有上传完成。")
        }
        prune(owner)
        val digest = Sha256.hex(Sha256.digest(picked.bytes))
        if (digests[owner]?.containsValue(digest) == true) return null
        // Hash the already-normalized picker bytes; client upload independently
        // checks these same bytes before a request. Never reopen the original.
        val request = if (candidate.width != null) candidate.copy(imageSha256 = digest) else candidate
        val id = owner.stageUpload(request) ?: return null
        digests.getOrPut(owner) { mutableMapOf() }[id] = digest
        if (picked.width != null) images(owner).stage(id, picked.bytes)
        entries += Entry(owner, request, picked.bytes)
        return id
    }

    override suspend fun bytes(request: PendingAttachment): ByteArray =
        entries.firstOrNull { it.request === request }?.bytes
            ?: throw UploadFailedException("附件已释放，请重新选择。")

    fun prune(owner: ChatState) {
        previews[owner]?.sync(owner)
        digests[owner]?.keys?.retainAll(owner.staged.mapNotNull { it.uploadId }.toSet())
        entries.removeAll { entry ->
            entry.owner === owner && owner.staged.none {
                it.pending === entry.request && it.attachment.state != AttachmentState.Uploaded
            }
        }
    }

    fun release(owner: ChatState) {
        previews.remove(owner)
        digests.remove(owner)
        entries.removeAll { it.owner === owner }
    }
}

internal class WorkspaceAttachments(
    val picker: WorkspacePicker?,
    private val mode: WorkspaceMode,
    private val sources: RealSources,
    private val browserUploads: BlobHttpChannel?,
) {
    val bytes = SelectedBytes()
    val available = picker != null && (mode == WorkspaceMode.Desktop || browserUploads != null)
    val uploader: AttachmentUploader by lazy {
        if (mode == WorkspaceMode.Browser && browserUploads != null) {
            // Cookie mode uses the standard chunk protocol, not native bearer or HEAD probes.
            BlobUploaderReal(browserUploads, bytes)
        } else if (mode == WorkspaceMode.Desktop) {
            sources.uploaderFor(bytes)
        } else {
            AttachmentUploader { _, _, _ -> throw UploadFailedException("当前站点无法授权附件上传。") }
        }
    }

    suspend fun verifyAuthority() {
        if (mode == WorkspaceMode.Desktop) {
            // Native credentials are minted by Core for device sessions only. A pairing
            // cookie must not be promoted to a device identity or replayed as browser UI.
            try {
                sources.session.blobToken()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: VadeException) {
                val reason = when (error.code) {
                    VadeErrorCodes.PERMISSION_DENIED -> "当前连接没有设备上传权限，请使用设备配对或同源网页版。"
                    VadeErrorCodes.UNSUPPORTED -> "当前 Core 不支持设备附件上传。"
                    else -> "无法确认上传权限，请检查连接后重试。"
                }
                throw UploadFailedException(reason)
            }
        }
    }
}

/** Read at most the available slots, continue past bad inputs and explain every rejection. */
internal suspend fun stageSelection(
    owner: ChatState, bytes: SelectedBytes, batch: WorkspaceSelection,
    onProgress: (Int, Int) -> Unit = { _, _ -> },
): String? {
    val slots = (ChatState.MAX_PER_TURN - owner.staged.size).coerceAtLeast(0)
    val count = minOf(slots, batch.count)
    val failures = mutableListOf<String>()
    if (batch.count > count) failures += "一次最多 ${ChatState.MAX_PER_TURN} 个附件，${batch.count - count} 个未添加。"
    repeat(count) { index ->
        if (owner.isDisposed) return null
        onProgress(index + 1, count)
        val failure = try {
            val file = batch.read(index)
            if (owner.isDisposed) return null
            if (bytes.stage(owner, file) == null) "文件已在草稿中，或本轮附件已满。" else null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: UploadFailedException) {
            e.message ?: "无法添加此附件。"
        } catch (_: Exception) {
            "无法读取，请检查格式和读取权限。"
        }
        if (failure != null) failures += "第 ${index + 1} 个：$failure"
    }
    return failures.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** Scoped to one visible, connected draft. A late picker result cannot jump sessions. */
internal class WorkspaceIntake(
    val owner: ChatState, private val scope: CoroutineScope, private val attachments: WorkspaceAttachments,
) {
    var preparing by mutableStateOf<String?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    var hovering by mutableStateOf(false)
    fun dismissFailure() { failure = null }

    fun select(selection: WorkspaceSelection? = null) {
        if (!owner.allowsChanges) return
        if (!owner.canStageFiles) {
            failure = "请等待本次附件发送完成后再添加。"
            return
        }
        if (preparing != null) {
            failure = "请等待现有选择处理完成，再添加新附件。"
            return
        }
        val picker = attachments.picker ?: return
        failure = null
        preparing = "正在准备附件…"
        // The browser requires showPicker() in the *same* activation task as the click.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                attachments.verifyAuthority()
                if (owner.isDisposed) return@launch
                val batch = selection ?: picker.pick() ?: return@launch
                val result = stageSelection(owner, attachments.bytes, batch) { current, total ->
                    preparing = "正在准备附件 $current / $total"
                }
                if (result != null) failure = result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: UploadFailedException) {
                failure = e.message ?: "无法使用此附件。"
            } catch (_: Exception) {
                failure = "无法读取附件，请检查文件和连接后重试。"
            } finally {
                preparing = null
            }
        }
    }

    fun pasteImage(): Boolean {
        val image = attachments.picker?.pastedImage() ?: return false
        select(image)
        return true
    }
}

@Composable
internal fun rememberWorkspaceIntake(
    owner: ChatState?, attachments: WorkspaceAttachments?, active: Boolean,
    listenToWindowDrop: Boolean = true,
): WorkspaceIntake? {
    if (owner == null || attachments?.available != true || !active) return null
    return key(owner, attachments) {
        val scope = rememberCoroutineScope()
        val intake = remember { WorkspaceIntake(owner, scope, attachments) }
        var over by remember { mutableStateOf(false) }
        LaunchedEffect(over) {
            if (over) delay(200)
            intake.hovering = over
        }
        DisposableEffect(intake, listenToWindowDrop) {
            val unsubscribe = if (listenToWindowDrop) attachments.picker?.observe({ intake.select(it) }, { over = it }) else null
            onDispose { unsubscribe?.invoke(); over = false; intake.hovering = false }
        }
        intake
    }
}
