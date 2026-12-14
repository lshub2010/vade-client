package vade.android.integration

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import vade.ui.protocol.VadeTransportFactory

internal class DeviceTarget(
    val host: String,
    val port: Int,
    val tls: Boolean,
    val corePublicKey: ByteArray,
)

internal interface NativeBackend {
    fun generateSeed(): ByteArray
    fun publicKey(seed: ByteArray): String
    fun factory(target: DeviceTarget, seed: () -> ByteArray): VadeTransportFactory
}

internal fun deviceAddressAllowed(host: String, tls: Boolean): Boolean =
    tls || host in setOf("127.0.0.1", "localhost", "10.0.2.2", "10.0.3.2")

internal fun parsePublicKey(value: String): ByteArray? {
    val hex = value.trim()
    if (!Regex("[0-9A-Fa-f]{64}").matches(hex)) return null
    return hex.hexToByteArray().takeUnless { bytes -> bytes.all { it == 0.toByte() } }
}

// The running Core whitelist uses SHA256[:8], NOT Rust's BLAKE2s PSK digest.
internal fun deviceFp(publicKey: String): String =
    MessageDigest.getInstance("SHA-256").digest(requireNotNull(parsePublicKey(publicKey)))
        .copyOf(8).toHexString()

internal class DeviceNotVerified : Exception()

/**
 * Rust needs an exportable X25519 seed. It is only ever persisted encrypted
 * with an app-specific, non-exportable AES-GCM key in Android Keystore.
 * Exclusive create on user request: do not silently replace a damaged key.
 */
internal class DeviceVault(context: Context) {
    private val prefs = context.getSharedPreferences("vade.ik.v1", Context.MODE_PRIVATE)

    fun read(allowCreate: Boolean = false): ByteArray = synchronized(lock) {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val wrapped = prefs.getString("wrapped", null)
        val existing = keyStore.getKey(ALIAS, null) as? SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (wrapped != null) {
            val raw = wrapped.hexToByteArray()
            check(raw.size == 12 + 32 + 16 && existing != null)
            cipher.init(Cipher.DECRYPT_MODE, existing, GCMParameterSpec(128, raw, 0, 12))
            return@synchronized cipher.doFinal(raw, 12, raw.size - 12)
        }
        check(allowCreate)
        val key = existing ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
        val seed = checkNotNull(nativeBackend).generateSeed()
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == 12)
            val blob = cipher.iv + cipher.doFinal(seed)
            check(prefs.edit().putString("wrapped", blob.toHexString()).commit())
            seed
        } catch (t: Throwable) {
            seed.fill(0)
            throw t
        }
    }

    companion object {
        private const val ALIAS = "vade.android.ik.wrap.v1"
        private val lock = Any()
    }
}

internal interface DeviceFactory : VadeTransportFactory {
    val verifiedDraftPeers: DraftProof? get() = null
}
