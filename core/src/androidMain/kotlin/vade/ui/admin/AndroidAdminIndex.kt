package vade.ui.admin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import kotlinx.coroutines.CancellationException
import android.security.keystore.KeyProperties as Keys
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

internal data class AdminSlot(val peer: AdminPeer, val device: String) {
    init { require(Regex("[a-f0-9]{16}").matches(device)) }
    fun encode() = listOf(peer.address, peer.identity, peer.trustRecord, peer.epoch, device).joinToString("\n")
}

internal data class AdminSlots(val active: AdminSlot? = null, val pending: AdminSlot? = null) {
    fun encode() = listOf(active, pending).joinToString("\u0000") { it?.encode().orEmpty() }.encodeToByteArray()
    companion object {
        fun decode(raw: ByteArray): AdminSlots {
            val rows = raw.decodeToString(throwOnInvalidSequence = true).split('\u0000')
            require(rows.size == 2)
            fun slot(row: String): AdminSlot? {
                if (row.isEmpty()) return null
                val p = row.split('\n')
                require(p.size == 5 && Regex("[a-f0-9]{32}").matches(p[3]))
                return AdminSlot(AdminPeer.fromRecord(p[0], p[1], p[2], p[3]), p[4])
            }
            return AdminSlots(slot(rows[0]), slot(rows[1]))
        }
    }
}

internal class AdminIndexUnavailable : Exception()

/** Called only under the owner's changes mutex. A failed read is never an empty slot.
 * Only an explicit restore can reopen this gate. No error text or raw metadata escapes. */
internal class AdminIndexGate(private val readVerified: () -> AdminSlots) {
    private var blocked = false

    fun read(recheck: Boolean = false): AdminSlots {
        if (blocked && !recheck) throw AdminIndexUnavailable()
        return try {
            readVerified().also { blocked = false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            blocked = true
            throw AdminIndexUnavailable()
        }
    }

    fun forInvite(state: AndroidAdminState): AdminSlots {
        check(state.canPrepareInvite)
        val slots = read()
        check(slots.pending == null && slots.active?.device == state.deviceId &&
            slots.active?.peer?.address == state.address)
        return slots
    }
}

/** The only source for a cold-start destination. Preferences never establish trust.
 * Pending and previous owners are journalled together so a failed switch can't bind an
 * old token to the new endpoint or silently enroll twice after process death. */
internal class AndroidAdminIndex(context: Context) {
    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        // Two bounded DER records (active + pending), metadata and GCM overhead.
        const val INDEX_BYTES = 12 * 1024
        const val ALIAS = "vade.admin.device.v1.index"
    }
    private val record = AndroidRefreshJournal(File(context.noBackupFilesDir, ALIAS), INDEX_BYTES)

    private var observedRecord = false

    fun read(): AdminSlots {
        val sealed = record.read()
        if (sealed == null) {
            // Losing a known file must not look like a clean installation. No key creation here.
            check(!observedRecord)
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            check(!store.containsAlias(ALIAS))
            return AdminSlots()
        }
        observedRecord = true
        check(sealed.size in 30..INDEX_BYTES && sealed[0].toInt() == 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, sealed, 1, 12))
        cipher.updateAAD(ALIAS.encodeToByteArray())
        val raw = cipher.doFinal(sealed, 13, sealed.size - 13)
        return try { AdminSlots.decode(raw) } finally { raw.fill(0) }
    }

    fun save(slots: AdminSlots, newEnrollment: Boolean = false) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(newEnrollment && record.read() == null))
        check(cipher.iv.size == 12)
        cipher.updateAAD(ALIAS.encodeToByteArray())
        val plain = slots.encode()
        try { record.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain)) }
        finally { plain.fill(0) }
        check(read() == slots)
    }

    private fun key(allowCreate: Boolean): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            check(allowCreate)
            KeyGenerator.getInstance(Keys.KEY_ALGORITHM_AES, PROVIDER).apply {
                init(KeyGenParameterSpec.Builder(ALIAS, Keys.PURPOSE_ENCRYPT or Keys.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(Keys.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(Keys.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
                generateKey()
            }
        }
        val secret = checkNotNull(ks.getKey(ALIAS, null) as? SecretKey)
        val info = SecretKeyFactory.getInstance(Keys.KEY_ALGORITHM_AES, PROVIDER)
            .getKeySpec(secret, KeyInfo::class.java) as KeyInfo
        check(secret.encoded == null && AndroidAdminVault.hardware(info) && info.keystoreAlias == ALIAS &&
            info.keySize == 256 && info.purposes == (Keys.PURPOSE_ENCRYPT or Keys.PURPOSE_DECRYPT) &&
            info.blockModes.toSet() == setOf(Keys.BLOCK_MODE_GCM))
        return secret
    }
}
