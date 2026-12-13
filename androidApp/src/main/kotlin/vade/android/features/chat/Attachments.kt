package vade.android.features.chat

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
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
import vade.android.integration.VadeConnection
import vade.ui.chat.*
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
    fun stage(request: PendingAttachment) {
        if (chat.isDisposed || chat.staged.size >= 4 || chat.stageUpload(request) == null)
            connection.attachments.release(request)
    }
    fun select(uris: List<Uri>) {
        scope.launch {
            if (uris.size > 4 - chat.staged.size) {
                Toast.makeText(context, "每条消息最多 4 个附件，请重新选择", Toast.LENGTH_LONG).show()
                return@launch
            }
            try {
                uris.forEachIndexed { index, uri ->
                    checking(uris.size - index)
                    context.transfer { stage(connection.attachments.register(uri)) }
                }
            } finally { checking(0) }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::select)
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4), ::select)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) scope.launch {
            checking(1)
            try { context.transfer {
                val jpeg = withContext(Dispatchers.IO) {
                    ByteArrayOutputStream().use { buffer ->
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, buffer))
                        buffer.toByteArray()
                    }
                }
                stage(connection.attachments.registerPhoto(jpeg))
            } } finally { checking(0) }
        }
    }
    val hasCamera = remember(context) {
        Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null
    }
    Box {
        VadeAction(VadeIcons.Attach, "添加附件", selected = menu, enabled = enabled && !busy && chat.staged.size < 4) {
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
                scope.launch { context.transfer { pick() } }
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
                        val bytes = staged.pending?.let { connection.attachments.previewFor(it) }
                        if (bytes != null && attachment.mime.startsWith("image/")) LocalThumbnail(bytes)
                        Column(Modifier.width(t.metrics.touchTargetMin * 3).padding(horizontal = t.spacing.space8)) {
                            Text(attachment.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
                            when (attachment.state) {
                                AttachmentState.Uploading -> LinearProgressIndicator(progress = { attachment.progress })
                                AttachmentState.Failed -> Text(attachment.detail ?: "上传失败", color = t.colors.danger,
                                    style = t.typography.micro)
                                AttachmentState.Validating -> Text("检查中", style = t.typography.micro)
                                AttachmentState.Uploaded -> Text(if (attachment.mime.startsWith("image/"))
                                    "已上传 · 已压缩，原图未保留" else "已上传",
                                    style = t.typography.micro, color = t.colors.success)
                            }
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

internal val LocalSaveAttachment = staticCompositionLocalOf<(String, String) -> Unit> { error("No attachment destination") }

@Composable
internal fun AttachmentDestination(connection: VadeConnection, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fileId by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = fileId
        fileId = null
        if (uri != null && id != null) scope.launch {
            context.transfer {
                connection.download(id, uri)
                Toast.makeText(context, "附件已保存", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val callback: (String, String) -> Unit = { id, name ->
        if (fileId == null) scope.launch {
            context.transfer {
                connection.requireAttachmentAccess()
                if (fileId == null) {
                    save.launch(name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "attachment" })
                    fileId = id
                }
            }
        }
    }
    CompositionLocalProvider(LocalSaveAttachment provides callback, content = content)
}

@Composable
internal fun AttachmentPart(chat: ChatState, part: ContentPart) {
    val t = VadeDesign.tokens
    val save = LocalSaveAttachment.current
    val info = when (part) {
        is ContentPart.Text -> return
        is ContentPart.Image -> Triple(part.name, part.size, part.fileId)
        is ContentPart.File -> Triple(part.name, part.size, part.fileId)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier
        .heightIn(min = t.metrics.touchTargetMin).clickable {
            if (part is ContentPart.Image) chat.openPreview(part) else save(info.third, info.first)
        }) {
        Icon(VadeIcons.Attach, null, Modifier.size(t.metrics.iconSm))
        Text(info.first, Modifier.weight(1f, false).padding(horizontal = t.spacing.space8),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = t.typography.caption)
        Text(formatBytes(info.second), style = t.typography.micro)
    }
}

@Composable
internal fun RemoteImagePreview(connection: VadeConnection, image: ContentPart.Image, close: () -> Unit) {
    val save = LocalSaveAttachment.current
    var failure by remember(image.fileId) { mutableStateOf<String?>(null) }
    val preview by produceState<android.graphics.Bitmap?>(null, image.fileId) {
        try {
            val bytes = connection.thumbnail(image.fileId)
            value = withContext(Dispatchers.IO) {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = sampleSize(options.outWidth, options.outHeight, 1280)
                options.inJustDecodeBounds = false
                checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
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
            Text("已压缩，原图未保留", style = VadeDesign.typography.caption)
            val bitmap = preview
            when {
                failure != null -> Text(failure.orEmpty())
                bitmap == null -> CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                else -> Image(bitmap.asImageBitmap(), image.name, Modifier.fillMaxWidth())
            }
        },
        actions = {
            ChatButton("关闭", onClick = close)
            ChatButton("保存图片", primary = true) { save(image.fileId, image.name) }
        },
    )
}
