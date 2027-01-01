package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.ui.app.LocalWorkspaceImageSource
import vade.ui.app.StoredImageSaveResult
import vade.ui.app.WorkspaceImageDownloadRoute
import vade.ui.app.storedImage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.chat.UploadFailedException
import vade.ui.ds.components.GlassButton
import vade.ui.ds.tokens.VadeDesign

private val persistedMessageId = Regex("[0-9a-f]{32}")

@Composable
internal fun StoredImageDownloadButton(state: ChatState, messageId: String, part: ContentPart) {
    val source = LocalWorkspaceImageSource.current ?: return
    val image = part.storedImage() ?: return
    // Frozen Core returns uuid.hex for a persisted row; local echo IDs are not
    // authoritative. Never bind a draft or a picker/staging row to a download.
    if (!state.isRealSource || !persistedMessageId.matches(messageId)) return
    val scope = rememberCoroutineScope()
    var route by remember(source, state, messageId, part) { mutableStateOf<WorkspaceImageDownloadRoute?>(null) }
    var bytes by remember(source, state, messageId, part) { mutableStateOf<ByteArray?>(null) }
    val buffer = bytes
    DisposableEffect(buffer) { onDispose { buffer?.fill(0) } }
    var busy by remember(source, state, messageId, part) { mutableStateOf(false) }
    var notice by remember(source, state, messageId, part) { mutableStateOf<String?>(null) }
    fun displayed(): Boolean = !state.isDisposed && state.messages.any {
        it.id == messageId && it.role == ChatRole.User && !it.incompleteProjection && part in it.parts
    }
    GlassButton(enabled = !busy, onClick = {
        if (busy) return@GlassButton
        busy = true
        notice = null
        scope.launch {
            val wasLoaded = bytes
            try {
                if (!displayed()) throw UploadFailedException("消息已变更，请返回原会话。")
                if (wasLoaded == null) {
                    val owner = source.platform.bind(source.session)
                        ?: throw UploadFailedException("当前连接不支持读取此附件，请核对登录或 Core 版本。")
                    val data = owner.read(image, ::displayed)
                    if (!owner.isCurrent() || !displayed()) {
                        data.fill(0)
                        throw UploadFailedException("连接或消息已变更，未保存。")
                    }
                    route = owner
                    bytes = data
                } else {
                    val owner = route?.takeIf { it.isCurrent() }
                        ?: throw UploadFailedException("连接已变更，请重新核验图片。")
                    notice = when (owner.save(image, wasLoaded, ::displayed)) {
                        StoredImageSaveResult.Saved -> "已保存压缩图，原图未保留。"
                        StoredImageSaveResult.Requested -> "已请求浏览器保存压缩图。"
                        StoredImageSaveResult.Cancelled -> "已取消保存。"
                        StoredImageSaveResult.Exists -> "目标文件已存在，未覆盖。"
                        StoredImageSaveResult.Failed -> "未能保存图片。请检查保存位置和权限。"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: UploadFailedException) {
                notice = error.message ?: "附件不可用，未保存。"
                bytes = null
                route = null
            } catch (_: Exception) {
                notice = "无法下载附件。文件可能属于其他设备，或连接已变更。"
                bytes = null
                route = null
            } finally {
                if (wasLoaded != null) {
                    bytes = null
                    route = null
                }
                busy = false
            }
        }
    }) {
        DsText(if (busy) "处理中…" else if (bytes != null) "保存压缩图" else "下载存储图片",
            style = VadeDesign.typography.micro, color = VadeDesign.colors.onSurface)
    }
    notice?.let { DsText(it, style = VadeDesign.typography.micro, color = VadeDesign.colors.textSecondary) }
}
