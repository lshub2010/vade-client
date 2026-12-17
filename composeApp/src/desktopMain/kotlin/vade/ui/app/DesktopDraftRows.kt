package vade.ui.app

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import vade.noise.SealedRows

/** HMAC row names, bounded AES-GCM envelopes only. Called on PairingDrafts' serial IO lane. */
internal class DesktopDraftRows(private val directory: Path) : SealedRows {
    private fun path(id: String): Path {
        require(id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' })
        return directory.resolve(id)
    }

    override fun load(id: String): String? {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return null
        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val file = path(id)
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null
        return FileChannel.open(file, READ, NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            require(size in 58L..(58L + 512L * 1024L))
            val buffer = ByteBuffer.allocate(size.toInt())
            while (buffer.hasRemaining()) check(channel.read(buffer) > 0)
            buffer.array().decodeToString(throwOnInvalidSequence = true)
        }
    }

    override fun save(id: String, payload: String?) {
        val file = path(id)
        Files.createDirectories(directory)
        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        if (payload == null) {
            Files.deleteIfExists(file)
            return
        }
        val temporary = Files.createTempFile(directory, ".pending-", null)
        try {
            FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(payload.encodeToByteArray())
                while (buffer.hasRemaining()) check(channel.write(buffer) > 0)
                channel.force(true)
            }
            try {
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
