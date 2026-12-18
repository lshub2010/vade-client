package vade.android.features.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.abs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.components.VadeAction
import vade.android.design.tokens.VadeDesign
import vade.android.integration.BlobDownloadSpec
import vade.android.integration.VadeConnection
import vade.android.integration.UploadedThumbnail
import vade.android.integration.FreshUploadThumbnail
import vade.android.integration.requireThumbnailBounds
import vade.ui.data.RealSessionSource
import vade.ui.chat.*
import vade.ui.navigation.GuardInboundRoute
import vade.ui.icon.VadeIcons

private suspend fun Context.transfer(block: suspend () -> Unit) {
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val reason = (error as? UploadFailedException)?.message ?: "附件操作失败，请检查连接或文件权限"
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun AttachmentMenu(
    chat: ChatState, connection: VadeConnection, enabled: Boolean, checking: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    GuardInboundRoute { menu || busy || picking }
    fun stage(request: PendingAttachment) {
        if (chat.isDisposed || chat.staged.size >= 4 || chat.stageUpload(request) == null)
            connection.attachments.release(request)
    }
    fun select(uris: List<Uri>) {
        scope.launch {
            try {
                if (uris.size > 4 - chat.staged.size) {
                    Toast.makeText(context, "每条消息最多 4 个附件，请重新选择", Toast.LENGTH_LONG).show()
                    return@launch
                }
                uris.forEachIndexed { index, uri ->
                    checking(uris.size - index)
                    context.transfer { stage(connection.attachments.register(uri)) }
                }
            } finally { picking = false; checking(0) }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::select)
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4), ::select)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap == null) picking = false
        else scope.launch {
            checking(1)
            try { context.transfer {
                val jpeg = withContext(Dispatchers.IO) {
                    ByteArrayOutputStream().use { buffer ->
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, buffer))
                        buffer.toByteArray()
                    }
                }
                stage(connection.attachments.registerPhoto(jpeg))
            } } finally { picking = false; checking(0) }
        }
    }
    val hasCamera = remember(context) {
        Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null
    }
    Box {
        VadeAction(VadeIcons.Attach, "添加附件", selected = menu, enabled = enabled && !busy && chat.canStageFiles && chat.staged.size < 4) {
            busy = true
            scope.launch {
                try {
                    context.transfer {
                        connection.requireAttachmentAccess()
                        menu = true
                    }
                } finally { busy = false }
            }
        }
        ChatMenu(menu, { menu = false }) {
            fun launchPicker(pick: () -> Unit) {
                menu = false
                picking = true
                scope.launch {
                    var launched = false
                    try { context.transfer { pick(); launched = true } }
                    finally { if (!launched) picking = false }
                }
            }
            ChatMenuAction("从相册选择", onClick = {
                launchPicker { images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            })
            if (hasCamera) ChatMenuAction("拍摄照片（预览尺寸）", onClick = {
                launchPicker { camera.launch(null) }
            })
            ChatMenuAction("选择文件", onClick = {
                launchPicker { files.launch(arrayOf("*/*")) }
            })
        }
    }
}

private class PendingThumbnailContext(val source: RealSessionSource, val current: () -> Boolean)
private val LocalPendingThumbnailContext = staticCompositionLocalOf<PendingThumbnailContext?> { null }

private sealed interface StripThumbnail {
    data class Ready(val bitmap: android.graphics.Bitmap) : StripThumbnail
    data class Unavailable(val text: String) : StripThumbnail
}

private data class BoundStripThumbnail(
    val route: VadeConnection.AttachmentRoute, val receipt: FreshUploadThumbnail, val result: StripThumbnail,
)

@Composable
private fun UploadedStripThumbnail(chat: ChatState, connection: VadeConnection, staged: StagedAttachment): StripThumbnail? {
    if (!chat.isRealSource) return null
    val context = LocalPendingThumbnailContext.current ?: return null
    val selection = remember(staged, PendingThumbnailPickKey(staged.pending)) {
        freshThumbnailSelection(staged)
    } ?: return null
    val client = connection.client ?: return null
    val owner by client.catalogOwner.collectAsState()
    val route = remember(connection, context.source, client, owner, selection) {
        connection.uploadedThumbnailRoute(context.source)
    } ?: return null
    val receipt = remember(route, selection) {
        route.freshThumbnail(selection.id, selection.pick, selection.image.fileId)
    } ?: return null
    fun displayed() = context.current() && !chat.isDisposed && chat.staged.any(selection::matches)
    val result by produceState<BoundStripThumbnail?>(null, route, receipt, chat) {
        value = null
        if (!route.isCurrent() || !displayed()) return@produceState
        val outcome = try {
            when (val reply = route.uploadedThumbnail(receipt, ::displayed)) {
                UploadedThumbnail.Missing -> StripThumbnail.Unavailable("服务器无缩略图")
                UploadedThumbnail.Unsupported -> StripThumbnail.Unavailable("Core 不支持缩略图")
                is UploadedThumbnail.Bytes -> try {
                    withContext(Dispatchers.Main.immediate) {
                        currentCoroutineContext().ensureActive()
                        if (!route.isCurrent() || !receipt.isCurrent() || !displayed())
                            throw UploadFailedException("原缩略图请求已失效。")
                    }
                    val bitmap = withContext(Dispatchers.IO) {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        val bytes = reply.value
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        requireThumbnailBounds(opts.outMimeType, opts.outWidth, opts.outHeight)
                        val width = opts.outWidth
                        val height = opts.outHeight
                        if (width > selection.image.width || height > selection.image.height)
                            throw UploadFailedException("缩略图尺寸无效。")
                        currentCoroutineContext().ensureActive()
                        opts.inJustDecodeBounds = false
                        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                            ?: throw UploadFailedException("无法解码缩略图。")
                        requireThumbnailBounds(opts.outMimeType, decoded.width, decoded.height)
                        if (decoded.width != width || decoded.height != height)
                            throw UploadFailedException("缩略图尺寸无效。")
                        decoded
                    }
                    StripThumbnail.Ready(bitmap)
                } finally { reply.value.fill(0) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { StripThumbnail.Unavailable("服务器缩略图不可用") }
        withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (route.isCurrent() && receipt.isCurrent() && displayed())
                value = BoundStripThumbnail(route, receipt, outcome)
        }
    }
    return result?.takeIf {
        it.route === route && it.receipt === receipt && route.isCurrent(owner) && receipt.isCurrent() && displayed()
    }?.result
}

@Composable
internal fun UploadStrip(chat: ChatState, connection: VadeConnection) {
    val t = VadeDesign.tokens
    if (chat.staged.isEmpty()) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        chat.staged.forEachIndexed { index, staged ->
            val attachment = staged.attachment
            val id = staged.uploadId
            key(id ?: attachment.fileId) {
                if (id != null && attachment.state == AttachmentState.Uploading) {
                    LaunchedEffect(id) { chat.runUpload(id) }
                }
                Card(cornerRadius = t.radii.md, colors = CardDefaults.defaultColors(color = t.colors.surface)) {
                    Row(Modifier.semantics { stateDescription = "附件第 ${index + 1} 项，长按拖动可排序" }
                        .pointerInput(id ?: attachment.fileId, rtl) {
                            val step = t.metrics.touchTargetMin.toPx()
                            var distance = 0f
                            detectDragGesturesAfterLongPress(onDragStart = { distance = 0f }) { change, amount ->
                                change.consume()
                                distance += if (rtl) -amount.x else amount.x
                                while (abs(distance) >= step) {
                                    val from = chat.staged.indexOfFirst { (it.uploadId ?: it.attachment.fileId) == (id ?: attachment.fileId) }
                                    val direction = if (distance > 0) 1 else -1
                                    if (!chat.moveStaged(from, from + direction)) { distance = 0f; break }
                                    distance -= step * direction
                                }
                            }
                        }.padding(start = t.spacing.space8), verticalAlignment = Alignment.CenterVertically) {
                        val thumbnail = UploadedStripThumbnail(chat, connection, staged)
                        if (attachment.mime.startsWith("image/")) {
                            when (thumbnail) {
                                is StripThumbnail.Ready -> Image(thumbnail.bitmap.asImageBitmap(), "服务器缩略图",
                                    Modifier.size(t.metrics.touchTargetMin + t.spacing.space8).clip(RoundedCornerShape(t.radii.sm)),
                                    contentScale = ContentScale.Crop)
                                is StripThumbnail.Unavailable -> Icon(VadeIcons.PageFile, thumbnail.text,
                                    Modifier.size(t.metrics.touchTargetMin))
                                null -> {
                                    val bytes = if (allowsLocalImageThumbnail(staged))
                                        staged.pending?.let(connection.attachments::previewFor) else null
                                    if (bytes != null) LocalThumbnail(bytes)
                                    else Icon(VadeIcons.PageFile, "图片附件", Modifier.size(t.metrics.touchTargetMin))
                                }
                            }
                        }
                        Column(Modifier.width(t.metrics.touchTargetMin * 3).padding(horizontal = t.spacing.space8)) {
                            Text(attachment.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
                            when (attachment.state) {
                                AttachmentState.Uploading -> LinearProgressIndicator(progress = { attachment.progress })
                                AttachmentState.Failed -> Text(attachment.detail ?: "上传失败", color = t.colors.danger,
                                    style = t.typography.micro)
                                AttachmentState.Validating -> Text(
                                    if (staged.awaitingVision) "等待选择 · 尚未上传" else "检查中", style = t.typography.micro)
                                AttachmentState.Uploaded -> Text(when {
                                    staged.asFile -> "已上传 · 作为文件"
                                    attachment.mime.startsWith("image/") -> "已上传 · 已压缩，原图未保留"
                                    else -> "已上传"
                                },
                                    style = t.typography.micro, color = t.colors.success)
                            }
                            if (thumbnail is StripThumbnail.Unavailable)
                                Text(thumbnail.text, style = t.typography.micro, color = t.colors.textSecondary)
                        }
                        if (index > 0) VadeAction(VadeIcons.Back, "左移附件") {
                            val current = chat.staged.indexOfFirst { it.attachment.fileId == attachment.fileId }
                            chat.moveStaged(current, current - 1)
                        }
                        if (id != null && attachment.state == AttachmentState.Failed) {
                            VadeAction(VadeIcons.Refresh, "重试上传") { chat.retryUpload(id) }
                        }
                        VadeAction(VadeIcons.Close, "移除附件") {
                            if (id == null) chat.removeStaged(attachment.fileId) else chat.cancelUpload(id)
                            staged.pending?.let(connection.attachments::release)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalThumbnail(bytes: ByteArray) {
    val t = VadeDesign.tokens
    val preview by produceState<android.graphics.Bitmap?>(null, bytes) {
        value = attempt {
            withContext(Dispatchers.IO) {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = sampleSize(options.outWidth, options.outHeight, 192)
                options.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        }
    }
    preview?.let {
        Image(it.asImageBitmap(), "附件缩略图", Modifier.size(t.metrics.touchTargetMin + t.spacing.space8).clip(RoundedCornerShape(t.radii.sm)),
            contentScale = ContentScale.Crop)
    }
}

internal fun sampleSize(width: Int, height: Int, limit: Int): Int {
    require(width > 0 && height > 0 && limit > 0)
    var factor = 1
    while (maxOf(width, height) / factor > limit && factor < (1 shl 30)) factor *= 2
    return factor
}

/** Actual row and position; neither a matching filename nor a matching blob grants reuse. */
internal data class AttachmentSelection(val messageId: String, val index: Int, val part: ContentPart) {
    fun matches(message: ChatMessage): Boolean = message.id == messageId && !message.incompleteProjection &&
        message.parts.getOrNull(index) == part && part !is ContentPart.Text

    val spec: BlobDownloadSpec get() = when (part) {
        is ContentPart.File -> BlobDownloadSpec(part.fileId, part.size, part.mime)
        is ContentPart.Image -> BlobDownloadSpec(part.fileId, part.size, part.mime, part.sha256.takeIf { it.isNotEmpty() })
        is ContentPart.Text -> error("No attachment")
    }
}

private class AttachmentSaveRequest(
    val selection: AttachmentSelection,
    val sessionId: String,
    val route: VadeConnection.AttachmentRoute,
) {
    val nonce: String = UUID.randomUUID().toString()
}

// Each opening has its own identity (even if the next opening is for the same part).
private class AttachmentPreviewRequest(
    val selection: AttachmentSelection,
    val sessionId: String,
    val route: VadeConnection.AttachmentRoute?,
)

private data class SaveDocument(val name: String, val mime: String)
private data class SaveDocumentResult(val uri: Uri, val writeGranted: Boolean)
private class CreateAttachmentDocument : ActivityResultContract<SaveDocument, SaveDocumentResult?>() {
    override fun createIntent(context: Context, input: SaveDocument): Intent =
        ActivityResultContracts.CreateDocument(input.mime).createIntent(context, input.name)
            .addCategory(Intent.CATEGORY_OPENABLE)

    override fun parseResult(resultCode: Int, intent: Intent?): SaveDocumentResult? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        val uri = intent.data ?: return null
        return SaveDocumentResult(uri, (intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
    }
}

private val LocalSaveAttachment = staticCompositionLocalOf<(AttachmentSelection) -> Unit> { error("No attachment destination") }
private val LocalPreviewAttachment = staticCompositionLocalOf<(AttachmentSelection) -> Unit> { error("No attachment preview") }

@Composable
internal fun AttachmentDestination(
    connection: VadeConnection, source: RealSessionSource, chat: ChatState, sessionIsCurrent: () -> Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var pending by remember(chat, source) { mutableStateOf<AttachmentSaveRequest?>(null) }
    var preview by remember(chat, source) { mutableStateOf<AttachmentPreviewRequest?>(null) }
    val currentSession by rememberUpdatedState(sessionIsCurrent)
    fun displayed(selection: AttachmentSelection) = currentSession() && !chat.isDisposed && chat.items.any {
        it is ChatItem.Message && selection.matches(it.message)
    }
    fun pendingIsCurrent(request: AttachmentSaveRequest) =
        pending === request && chat.sessionId == request.sessionId && displayed(request.selection)
    fun previewIsCurrent(request: AttachmentPreviewRequest) =
        preview === request && chat.sessionId == request.sessionId && displayed(request.selection)
    GuardInboundRoute { pending != null }

    pending?.let { request ->
        key(request.nonce) {
            // Not Saveable: process/screen recreation invalidates this grant. A later
            // request registers another launcher key and cannot consume the old result.
            val result = remember { CompletableDeferred<SaveDocumentResult?>() }
            val launcher = rememberLauncherForActivityResult(remember { CreateAttachmentDocument() }) { outcome ->
                result.complete(outcome)
            }
            LaunchedEffect(request) {
                try {
                    context.transfer {
                        val saved = request.route.save(
                            context, request.selection.spec,
                            partIsCurrent = { pendingIsCurrent(request) },
                        ) { mime ->
                            withContext(Dispatchers.Main.immediate) {
                                val name = when (val part = request.selection.part) {
                                    is ContentPart.Image -> part.name
                                    is ContentPart.File -> part.name
                                    is ContentPart.Text -> error("No attachment")
                                }
                                val document = SaveDocument(
                                    name.substringAfterLast('/').substringAfterLast('\\')
                                        .filterNot { it.isISOControl() }.trim().take(180).ifBlank { "附件" },
                                    mime,
                                )
                                // Recheck once more here, on Main, immediately before external UI.
                                // The earlier check in the I/O coroutine may already be stale.
                                currentCoroutineContext().ensureActive()
                                if (!request.route.isCurrent() || !pendingIsCurrent(request)) {
                                    throw UploadFailedException("会话、附件或连接已变更，未打开保存选择器。")
                                }
                                launcher.launch(document)
                                result.await()?.let { destination ->
                                    if (!destination.writeGranted) throw UploadFailedException("系统没有授予本次保存的写入权限。")
                                    destination.uri
                                }
                            }
                        }
                        if (saved) Toast.makeText(context, "附件已保存", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    result.cancel()
                    if (pending === request) pending = null
                }
            }
        }
    }

    fun beginSave(selection: AttachmentSelection, route: VadeConnection.AttachmentRoute?) {
        if (pending == null && displayed(selection)) {
            if (route == null || !route.isCurrent()) {
                Toast.makeText(context, "连接已变更或未连接，请重试。", Toast.LENGTH_SHORT).show()
            } else {
                pending = AttachmentSaveRequest(selection, chat.sessionId, route)
                Toast.makeText(context, "正在校验附件…", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val save: (AttachmentSelection) -> Unit = { selection -> beginSave(selection, connection.attachmentRoute(source)) }
    val openPreview: (AttachmentSelection) -> Unit = { selection ->
        val image = selection.part as? ContentPart.Image
        if (image != null && displayed(selection)) {
            preview = AttachmentPreviewRequest(selection, chat.sessionId, connection.attachmentRoute(source))
            chat.openPreview(image)
        }
    }
    val pendingThumbnailContext = remember(chat, source) { PendingThumbnailContext(source) { currentSession() } }
    CompositionLocalProvider(
        LocalSaveAttachment provides save, LocalPreviewAttachment provides openPreview,
        LocalPendingThumbnailContext provides pendingThumbnailContext,
    ) {
        content()
        preview?.let { request ->
            key(request) {
                RemoteImagePreview(
                    request, currentRequest = { previewIsCurrent(request) },
                    save = {
                        if (previewIsCurrent(request)) beginSave(request.selection, request.route)
                    },
                    close = {
                        if (preview === request) {
                            preview = null
                            chat.closePreview()
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun AttachmentPart(messageId: String, index: Int, part: ContentPart) {
    val t = VadeDesign.tokens
    val save = LocalSaveAttachment.current
    val openPreview = LocalPreviewAttachment.current
    val info = when (part) {
        is ContentPart.Text -> return
        is ContentPart.Image -> part.name to part.size
        is ContentPart.File -> part.name to part.size
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier
        .heightIn(min = t.metrics.touchTargetMin).clickable {
            val selection = AttachmentSelection(messageId, index, part)
            if (part is ContentPart.Image) openPreview(selection) else save(selection)
        }) {
        Icon(VadeIcons.Attach, null, Modifier.size(t.metrics.iconSm))
        Text(info.first, Modifier.weight(1f, false).padding(horizontal = t.spacing.space8),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
        Text(formatBytes(info.second), style = t.typography.micro)
    }
}

@Composable
private fun RemoteImagePreview(
    request: AttachmentPreviewRequest, currentRequest: () -> Boolean, save: () -> Unit, close: () -> Unit,
) {
    val image = request.selection.part as ContentPart.Image
    val route = request.route
    val socket = route?.socketGeneration?.collectAsState()?.value
    var discarded by remember(request) { mutableStateOf(false) }
    fun displayIsCurrent() = !discarded && currentRequest()
    val live = route?.isCurrent(socket) == true && displayIsCurrent()
    // Keep the dialog dismissible, but never restart/repopulate a stale opening.
    LaunchedEffect(live) { if (!live) discarded = true }
    var failure by remember(request) { mutableStateOf<String?>(null) }
    val preview by produceState<android.graphics.Bitmap?>(null, request, live) {
        value = null
        if (route == null || !live) return@produceState
        suspend fun requireOpenPreview() = withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (!route.isCurrent() || !displayIsCurrent()) throw UploadFailedException("原预览已失效。")
        }
        try {
            val bytes = route.thumbnail(image.fileId, ::displayIsCurrent)
            val bitmap = try {
                withContext(Dispatchers.IO) {
                    requireOpenPreview()
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    requireThumbnailBounds(options.outMimeType, options.outWidth, options.outHeight)
                    requireOpenPreview()
                    options.inJustDecodeBounds = false
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        ?: throw UploadFailedException("无法解码缩略图。")
                    requireThumbnailBounds(options.outMimeType, decoded.width, decoded.height)
                    decoded
                }
            } finally {
                bytes.fill(0)
            }
            // Compose's dispatcher may differ from Main.immediate even on the same Looper.
            withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                if (!route.isCurrent() || !displayIsCurrent()) throw UploadFailedException("原预览已失效。")
                value = bitmap
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failure = (error as? UploadFailedException)?.message ?: "无法加载预览"
        }
    }
    ChatDialog(
        title = "图片预览",
        dismiss = close,
        body = {
            Text(image.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("服务器缩略图", style = VadeDesign.typography.caption)
            val bitmap = preview
            when {
                !live -> Text("原预览已失效或未连接，请返回原消息重试。")
                failure != null -> Text(failure.orEmpty())
                bitmap == null -> CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                else -> Image(bitmap.asImageBitmap(), image.name, Modifier.fillMaxWidth())
            }
        },
        actions = {
            ChatButton("关闭", onClick = close)
            ChatButton("保存图片", enabled = live, primary = true) {
                if (route?.isCurrent() == true && displayIsCurrent()) save()
            }
        },
    )
}
