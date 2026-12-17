package vade.ui.platform

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Desktop software key, not a hardware-backed credential. Only a user-confirmed
 * create can allocate an identity. A bad password, damaged file or second process
 * must never replace it. Contains no refresh token, admin password or pairing code.
 * Call these blocking operations off the UI thread. The caller owns cleartext.
 */
class DesktopSecretFile(private val path: Path, purpose: String) {
    private val context = "vade.desktop.secret.v1/$purpose".encodeToByteArray()

    /** Only opaque filenames and ciphertext may be written here. */
    fun draftDirectory(): Path = path.resolveSibling("${path.fileName}.drafts")

    val exists: Boolean get() = Files.exists(path, NOFOLLOW_LINKS)

    fun create(password: CharArray, plain: ByteArray) {
        require(password.size in 12..256 && password.toSet().size >= 4)
        require(plain.size in 1..MAX_PLAIN)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt))
        check(cipher.iv.size == 12)
        cipher.updateAAD(context)
        val envelope = ByteBuffer.wrap(byteArrayOf(1) + salt + cipher.iv + cipher.doFinal(plain))
        val dir = Files.createDirectories(path.toAbsolutePath().parent)
        val attributes = if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else emptyArray()
        FileChannel.open(path, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS), *attributes).use { channel ->
            while (envelope.hasRemaining()) channel.write(envelope)
            channel.force(true)
        }
    }

    fun read(password: CharArray): ByteArray {
        require(password.size in 12..256)
        val envelope = FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            check(length in 46L..(45L + MAX_PLAIN))
            val buffer = ByteBuffer.allocate(length.toInt())
            while (buffer.hasRemaining()) check(channel.read(buffer) > 0)
            buffer.array()
        }
        check(envelope[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(password, envelope.copyOfRange(1, 17)),
            GCMParameterSpec(128, envelope, 17, 12))
        cipher.updateAAD(context)
        return cipher.doFinal(envelope, 29, envelope.size - 29)
    }

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        return try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
        } finally { spec.clearPassword() }
    }

    companion object {
        private const val MAX_PLAIN = 8192
        fun forPurpose(name: String): DesktopSecretFile {
            require(Regex("[a-z0-9-]{1,48}").matches(name))
            val home = System.getenv("VADE_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
                ?: (System.getenv("XDG_CONFIG_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
                    ?: Path.of(System.getProperty("user.home"), ".config")).resolve("vade")
            return DesktopSecretFile(home.resolve("$name.v1.sealed"), name)
        }
    }
}
