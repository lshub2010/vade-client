package vade.ui.admin

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties as Keys
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * Isolated Android adapter, never auto-created on startup. The caller must first obtain
 * consent in native UI and must pin both identities. Use on a dedicated IO dispatcher.
 * No interaction with the data-plane X25519 key, browser cookies or appearance preferences.
 */
internal object AndroidAdminVault {
    private const val PROVIDER = "AndroidKeyStore"
    private const val V1 = "vade.admin.device.v1."
    private val owners = mutableMapOf<AdminPeer, NativeAdminGrant>()

    @Synchronized
    fun restore(context: Context, peer: AdminPeer): NativeAdminGrant? =
        owners[peer] ?: open(context, peer, create = false)?.also { owners[peer] = it }

    /** Only for a fresh, explicitly confirmed enrollment, never a recovery fallback. */
    @Synchronized
    fun createAfterNativeConfirmation(context: Context, peer: AdminPeer): NativeAdminGrant {
        check(!owners.containsKey(peer))
        return checkNotNull(open(context, peer, create = true)).also { owners[peer] = it }
    }

    @Synchronized
    fun retire(peer: AdminPeer) { owners.remove(peer)?.retire() }

    private fun open(context: Context, peer: AdminPeer, create: Boolean): NativeAdminGrant? {
        val suffix = peer.scope
        val signingAlias = V1 + "sign." + suffix
        val sealAlias = V1 + "seal." + suffix
        val file = AndroidRefreshJournal(File(context.noBackupFilesDir, V1 + suffix))
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val hasSigner = ks.containsAlias(signingAlias)
        val hasSeal = ks.containsAlias(sealAlias)
        if (create) {
            check(!hasSigner && !hasSeal && file.read() == null)
            // TEE or StrongBox required. Partial generation is never auto-repaired or erased.
            KeyPairGenerator.getInstance(Keys.KEY_ALGORITHM_EC, PROVIDER).apply {
                initialize(KeyGenParameterSpec.Builder(signingAlias, Keys.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(Keys.DIGEST_SHA256).build())
                generateKeyPair()
            }
            KeyGenerator.getInstance(Keys.KEY_ALGORITHM_AES, PROVIDER).apply {
                init(KeyGenParameterSpec.Builder(sealAlias, Keys.PURPOSE_ENCRYPT or Keys.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(Keys.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(Keys.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
                generateKey()
            }
        } else if (!hasSigner && !hasSeal && file.read() == null) {
            return null
        } else {
            check(hasSigner && hasSeal) { "incomplete hardware binding" }
        }
        val signing = checkNotNull(ks.getKey(signingAlias, null) as? PrivateKey)
        val seal = checkNotNull(ks.getKey(sealAlias, null) as? SecretKey)
        val signingInfo = KeyFactory.getInstance(Keys.KEY_ALGORITHM_EC, PROVIDER)
            .getKeySpec(signing, KeyInfo::class.java)
        val sealInfo = SecretKeyFactory.getInstance(Keys.KEY_ALGORITHM_AES, PROVIDER)
            .getKeySpec(seal, KeyInfo::class.java) as KeyInfo
        check(signing.encoded == null && seal.encoded == null)
        check(hardware(signingInfo) && hardware(sealInfo))
        check(signingInfo.keystoreAlias == signingAlias && signingInfo.keySize == 256 &&
            signingInfo.purposes == Keys.PURPOSE_SIGN && signingInfo.digests.toSet() == setOf(Keys.DIGEST_SHA256))
        check(sealInfo.keystoreAlias == sealAlias && sealInfo.keySize == 256 &&
            sealInfo.purposes == (Keys.PURPOSE_ENCRYPT or Keys.PURPOSE_DECRYPT) &&
            sealInfo.blockModes.toSet() == setOf(Keys.BLOCK_MODE_GCM) &&
            sealInfo.encryptionPaddings.toSet() == setOf(Keys.ENCRYPTION_PADDING_NONE))
        val pair = KeyPair(checkNotNull(ks.getCertificate(signingAlias)).publicKey, signing)
        return NativeAdminGrant(peer, pair, seal, file, PinnedAdminChannel(peer), hardware = true)
    }

    @Suppress("DEPRECATION")
    internal fun hardware(info: KeyInfo): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        info.securityLevel == Keys.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
            info.securityLevel == Keys.SECURITY_LEVEL_STRONGBOX
    } else info.isInsideSecureHardware
}

internal class AndroidRefreshJournal(private val path: File, private val maxBytes: Int = 4096) : SealedJournal {
    private val record = AtomicFile(path)

    override fun read(): ByteArray? {
        val input = try { record.openRead() } catch (e: FileNotFoundException) {
            if (path.exists() || File(path.path + ".bak").exists() || File(path.path + ".new").exists()) throw e
            return null
        }
        return input.use {
            val bytes = ByteArray(maxBytes + 1)
            var count = 0
            while (count < bytes.size) {
                val n = it.read(bytes, count, bytes.size - count)
                if (n == -1) break
                check(n > 0)
                count += n
            }
            check(count in 30..maxBytes)
            bytes.copyOf(count)
        }
    }

    override fun replace(sealed: ByteArray) {
        check(sealed.size in 30..maxBytes)
        val output = record.startWrite()
        try {
            output.write(sealed)
            output.fd.sync()
            record.finishWrite(output)
        } catch (e: Exception) {
            record.failWrite(output)
            throw e
        }
        check(read()?.contentEquals(sealed) == true)
    }
}
