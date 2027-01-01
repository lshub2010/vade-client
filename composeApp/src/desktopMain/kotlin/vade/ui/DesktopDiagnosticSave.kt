package vade.ui

import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vade.ui.app.DIAGNOSTIC_NAME
import vade.ui.app.DiagnosticArchive
import vade.ui.app.DiagnosticSave
import vade.ui.app.SaveOutcome

// This runtime does not bundle a Swing Main dispatcher. Queue the native dialog
// on the AWT event thread after the click handler returns; never do file I/O there.
private object DiagnosticPickerDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
}

internal class DesktopDiagnosticSave(private val window: Frame) : DiagnosticSave {
    override suspend fun save(archive: DiagnosticArchive): SaveOutcome {
        val target = withContext(DiagnosticPickerDispatcher) {
            val dialog = FileDialog(window, "保存本机诊断包", FileDialog.SAVE)
            try {
                dialog.file = DIAGNOSTIC_NAME
                dialog.isVisible = true
                dialog.files.singleOrNull()?.toPath()
            } finally {
                dialog.dispose()
            }
        } ?: return SaveOutcome.Cancelled
        return withContext(Dispatchers.IO) { writeDiagnosticFile(target, archive) }
    }
}

/** CREATE_NEW never truncates a previous export or follows a final directory-entry symlink. */
internal fun writeDiagnosticFile(target: Path, archive: DiagnosticArchive): SaveOutcome {
    val name = target.fileName?.toString().orEmpty()
    if (name.length <= 4 || !name.endsWith(".zip", ignoreCase = true)) return SaveOutcome.InvalidName
    val options = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    return try {
        val bytes = ByteBuffer.wrap(archive.copyBytes())
        val channel = if ("posix" in target.fileSystem.supportedFileAttributeViews()) {
            val onlyOwner = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            Files.newByteChannel(target, options, onlyOwner)
        } else Files.newByteChannel(target, options)
        channel.use {
            while (bytes.hasRemaining()) it.write(bytes)
        }
        SaveOutcome.Saved
    } catch (_: FileAlreadyExistsException) {
        SaveOutcome.Exists
    } catch (_: Exception) {
        SaveOutcome.Failed
    }
}
