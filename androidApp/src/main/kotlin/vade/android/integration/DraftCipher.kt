package vade.android.integration

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** In memory only. Never contains the credential, the endpoint, or either X25519 key. */
internal class DraftProof private constructor(private val digest: ByteArray) {
    fun same(other: DraftProof?): Boolean = other != null && MessageDigest.isEqual(digest, other.digest)

    fun namespace(key: SecretKey, host: String, port: Int, tls: Boolean): ByteArray {
        require(host.isNotBlank() && port in 1..65535)
        return index(key, "pair", host.lowercase(Locale.ROOT).encodeToByteArray(),
            port.toString().encodeToByteArray(), byteArrayOf(if (tls) 1 else 0), digest)
    }

    companion object {
        fun cookie(value: String?): DraftProof? {
            if (value.isNullOrBlank()) return null
            val bytes = value.encodeToByteArray()
            return try {
                val hash = MessageDigest.getInstance("SHA-256")
                hash.update("vade.drafts.v2/browser/".encodeToByteArray())
                DraftProof(hash.digest(bytes))
            } finally { bytes.fill(0) }
        }

        /** Caller MUST have verified the remote static and finished IK with this local key. */
        fun peers(local: ByteArray, remote: ByteArray): DraftProof {
            require(local.size == 32 && remote.size == 32 && local.any { it != 0.toByte() } &&
                remote.any { it != 0.toByte() } && !MessageDigest.isEqual(local, remote))
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update("vade.drafts.v2/ik/".encodeToByteArray())
            hash.update(local)
            return DraftProof(hash.digest(remote))
        }
    }
}

private fun index(key: SecretKey, purpose: String, vararg fields: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(key)
    mac.update("vade.drafts.v2/$purpose/".encodeToByteArray())
    fields.forEach { part ->
        mac.update(ByteBuffer.allocate(4).putInt(part.size).array())
        mac.update(part)
    }
    return mac.doFinal()
}

internal interface SealedRows {
    fun load(id: String): String?
    fun save(id: String, payload: String?)
}

/** Only opaque names and AES-GCM envelopes cross the storage boundary. No JSON or log output. */
internal class DraftCipher(
    private val rowKey: SecretKey,
    private val contentKey: SecretKey,
    proof: DraftProof,
    host: String, port: Int, tls: Boolean,
    private val rows: SealedRows,
) {
    private val namespace = proof.namespace(rowKey, host, port, tls)
    private fun name(key: String): String =
        index(rowKey, "row", namespace, key.encodeToByteArray(throwOnInvalidSequence = true)).toHexString()

    fun read(key: String): String? {
        val id = name(key)
        val record = rows.load(id) ?: return null
        require(record.length in 58..MAX_ENVELOPE_HEX && record.length % 2 == 0)
        val bytes = record.hexToByteArray()
        require(bytes[0] == VERSION)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, contentKey, GCMParameterSpec(128, bytes, 1, IV_BYTES))
        cipher.updateAAD(id.encodeToByteArray())
        val text = cipher.doFinal(bytes, 1 + IV_BYTES, bytes.size - 1 - IV_BYTES)
        return try { text.decodeToString(throwOnInvalidSequence = true) } finally { text.fill(0) }
    }

    fun write(key: String, value: String?, stillCurrent: () -> Boolean) {
        if (!stillCurrent()) return
        val id = name(key)
        val payload = value?.let {
            val text = it.encodeToByteArray(throwOnInvalidSequence = true)
            try {
                require(text.size <= MAX_UTF8)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, contentKey) // randomized provider IV, never caller-supplied
                val iv = cipher.iv
                check(iv.size == IV_BYTES)
                cipher.updateAAD(id.encodeToByteArray())
                (byteArrayOf(VERSION) + iv + cipher.doFinal(text)).toHexString()
            } finally { text.fill(0) }
        }
        // A new pairing may have replaced us while Keystore was busy.
        if (stillCurrent()) rows.save(id, payload)
    }

    private companion object {
        const val VERSION: Byte = 2
        const val IV_BYTES = 12
        const val MAX_UTF8 = 256 * 1024
        const val MAX_ENVELOPE_HEX = 2 * (1 + IV_BYTES + 16 + MAX_UTF8)
    }
}
