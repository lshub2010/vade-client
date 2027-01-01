package vade.ui

import java.awt.FileDialog
import java.awt.Component
import java.awt.Container
import java.awt.Frame
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants.ACTION_COPY
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import vade.ui.admin.SkillImport
import vade.ui.pages.skills.NativeArchivePage
import vade.ui.pages.skills.SkillDocumentPicker
import vade.ui.app.PickedAttachment
import vade.ui.app.WorkspacePicker
import vade.ui.app.WorkspaceSelection
import vade.ui.app.checkWorkspaceFile
import vade.ui.app.checkWorkspaceContent
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.SamplingMode
import vade.ui.chat.UploadFailedException

internal class DesktopWorkspacePicker(private val window: Frame) : WorkspacePicker, SkillDocumentPicker,
    NativeArchivePage by DesktopZipPage({ pickSkillZip(window) }) {
    override suspend fun chooseSkill(): SkillImport? {
        val path = withContext(Dispatchers.Main) {
            val dialog = FileDialog(window, "选择要预检的 SKILL.md", FileDialog.LOAD)
            try {
                dialog.isMultipleMode = false
                dialog.isVisible = true
                dialog.files.singleOrNull()?.toPath()
            } finally { dialog.dispose() }
        } ?: return null
        return withContext(Dispatchers.IO) { readSkillDocument(path) }
    }

    override suspend fun pick(): WorkspaceSelection? {
        val files = withContext(Dispatchers.Main) {
            val dialog = FileDialog(window, "选择要上传到当前会话的附件", FileDialog.LOAD)
            try {
                dialog.isMultipleMode = true
                dialog.isVisible = true
                dialog.files.toList()
            } finally {
                dialog.dispose()
            }
        }
        return desktopSelection(files)
    }

    override fun pastedImage(): WorkspaceSelection? = runCatching {
        clipboardImageSelection(Toolkit.getDefaultToolkit().systemClipboard.getContents(null))
    }.getOrNull()

    override fun observe(onDrop: (WorkspaceSelection) -> Unit, onHover: (Boolean) -> Unit): () -> Unit {
        // Compose may install its own twin drop targets on the window and rendering layer.
        // Restore every original target when the active draft changes or a modal opens.
        val listener = object : DropTargetAdapter() {
            override fun dragEnter(event: DropTargetDragEvent) = dragOver(event)
            override fun dragOver(event: DropTargetDragEvent) {
                val files = event.isDataFlavorSupported(DataFlavor.javaFileListFlavor) &&
                    event.sourceActions and ACTION_COPY != 0
                if (files) event.acceptDrag(ACTION_COPY) else event.rejectDrag()
                onHover(files)
            }
            override fun dragExit(event: DropTargetEvent) = onHover(false)
            override fun drop(event: DropTargetDropEvent) {
                onHover(false)
                if (!event.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ||
                    event.sourceActions and ACTION_COPY == 0
                ) {
                    event.rejectDrop()
                    return
                }
                event.acceptDrop(ACTION_COPY)
                val selection = runCatching {
                    val files = event.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>
                    desktopSelection(files.orEmpty().filterIsInstance<File>())
                }.getOrNull()
                event.dropComplete(selection != null)
                if (selection != null) onDrop(selection)
            }
        }
        val installed = mutableListOf<Triple<Component, DropTarget?, DropTarget>>()
        fun install(c: Component) {
            val previous = c.dropTarget
            if (c === window || previous != null || !c.isLightweight) {
                val target = DropTarget(c, ACTION_COPY, listener, true)
                installed += Triple(c, previous, target)
            }
            if (c is Container) c.components.forEach { install(it) }
        }
        install(window)
        return {
            installed.forEach { (component, previous, target) ->
                if (component.dropTarget === target) component.dropTarget = previous
            }
        }
    }
}

internal fun desktopSelection(files: List<File>): WorkspaceSelection? =
    if (files.isEmpty()) null else WorkspaceSelection(files.size) { index ->
        withContext(Dispatchers.IO) { readSelectedFile(files[index].toPath()) }
    }

/** Only inspect the clipboard on Ctrl/Cmd+V. Text paste stays in the native editor. */
internal fun clipboardImageSelection(data: Transferable?): WorkspaceSelection? {
    if (data?.isDataFlavorSupported(DataFlavor.imageFlavor) != true) return null
    return WorkspaceSelection(1) {
        withContext(Dispatchers.IO) {
            val image = data.getTransferData(DataFlavor.imageFlavor) as? Image
                ?: throw UploadFailedException("无法读取剪贴板中的图片。")
            val w = image.getWidth(null)
            val h = image.getHeight(null)
            checkImageDimensions(w, h)
            fitImage("clipboard.png", w, h, jpeg = false) { width, height ->
                val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
                val graphics = result.createGraphics()
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                    if (!graphics.drawImage(image, 0, 0, width, height, null)) {
                        throw UploadFailedException("剪贴板图片尚未就绪，请重新粘贴。")
                    }
                } finally {
                    graphics.dispose()
                }
                ByteArrayOutputStream().use { out ->
                    javax.imageio.stream.MemoryCacheImageOutputStream(out).use { stream ->
                        if (!ImageIO.write(result, "png", stream)) throw UploadFailedException("无法转换图片。")
                    }
                    out.toByteArray()
                }
            }
        }
    }
}

private fun checkImageDimensions(width: Int, height: Int) {
    if (width !in 1..8000 || height !in 1..8000) {
        throw UploadFailedException("图片长边不能超过 8000 像素。")
    }
}

private inline fun fitImage(
    name: String, w: Int, h: Int, jpeg: Boolean,
    encode: (Int, Int) -> ByteArray,
): PickedAttachment {
    var limit = 2048
    while (limit >= 640) {
        val ratio = minOf(1.0, limit.toDouble() / maxOf(w, h))
        val width = (w * ratio).roundToInt().coerceAtLeast(1)
        val height = (h * ratio).roundToInt().coerceAtLeast(1)
        val encoded = encode(width, height)
        if (encoded.size in 1..5 * 1024 * 1024) {
            val outputName = if (jpeg || name.endsWith(".png", true)) name else name.substringBeforeLast('.') + ".png"
            return PickedAttachment(outputName, if (jpeg) "image/jpeg" else "image/png", encoded, width, height)
        }
        limit = limit * 3 / 4
    }
    throw UploadFailedException("图片压缩后仍超过 5 MiB，请换一张图片。")
}

internal suspend fun readSelectedFile(path: Path): PickedAttachment {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        throw UploadFailedException("请选择一个普通文件。")
    }
    val name = path.fileName.toString()
    val mime = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "txt" -> "text/plain"
        "md" -> "text/markdown"
        "csv" -> "text/csv"
        else -> Files.probeContentType(path)?.lowercase().orEmpty()
    }
    val count = Files.size(path)
    checkWorkspaceFile(name, mime, count)
    val runtime = Runtime.getRuntime()
    if (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) < 3L * count + 8L * 1024 * 1024) {
        throw UploadFailedException("可用内存不足，请选择较小的文件。")
    }
    val bytes = ByteArray(count.toInt())
    Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
        var offset = 0
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            val n = input.read(bytes, offset, minOf(65_536, bytes.size - offset))
            if (n <= 0) throw UploadFailedException("文件已更改，请重新选择。")
            offset += n
        }
        if (input.read() != -1) throw UploadFailedException("文件已更改，请重新选择。")
    }
    if (!mime.startsWith("image/")) return PickedAttachment(name, mime, bytes)
    // Reject an oversized header or disguised binary *before* decoding any pixels.
    checkWorkspaceContent(mime, bytes)
    return Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            val actual = when (codec.encodedImageFormat) {
                EncodedImageFormat.JPEG -> "image/jpeg"
                EncodedImageFormat.PNG -> "image/png"
                EncodedImageFormat.WEBP -> "image/webp"
                else -> null
            }
            if (actual != mime) throw UploadFailedException("图片实际格式与扩展名不符。")
            checkImageDimensions(codec.width, codec.height)
            if (codec.frameCount > 1) throw UploadFailedException("请使用静态图片。")
            val jpeg = actual == "image/jpeg"
            // Always draw through a fresh raster: do not retain the source or its EXIF.
            org.jetbrains.skia.Image.makeFromEncoded(bytes).use { original ->
                fitImage(name, original.width, original.height, jpeg) { width, height ->
                    Surface.makeRasterN32Premul(width, height).use { surface ->
                        surface.canvas.drawImageRect(
                            original, Rect.makeWH(original.width.toFloat(), original.height.toFloat()),
                            Rect.makeWH(width.toFloat(), height.toFloat()), SamplingMode.LINEAR, null, true,
                        )
                        surface.makeImageSnapshot().use { image ->
                            val format = if (jpeg) EncodedImageFormat.JPEG else EncodedImageFormat.PNG
                            image.encodeToData(format, 90)?.use { it.bytes }
                                ?: throw UploadFailedException("无法转换图片。")
                        }
                    }
                }
            }
        }
    }
}


/** A separate picker route, not a staged chat attachment. Never infer permission to upload. */
internal fun readSkillDocument(path: Path): SkillImport {
    require(path.fileName.toString().endsWith(".md", ignoreCase = true))
    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
    val bytes = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use {
        it.readNBytes(SkillImport.MAX_TEXT + 1)
    }
    return checkNotNull(SkillImport.markdown(bytes))
}
