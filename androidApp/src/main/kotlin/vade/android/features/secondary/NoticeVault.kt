package vade.android.features.secondary

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vade.android.integration.DeviceFactory
import vade.android.integration.DraftCipher
import vade.android.integration.DraftProof
import vade.android.integration.SealedRows
import vade.ui.data.PairingRuntime
import vade.ui.data.PairingRuntimeState
import vade.ui.protocol.KtorTransportFactory
import vade.ui.protocol.TlsTrustMode

private const val DOMAIN = "vade.android.notices.v1"
private val noticeIo = Dispatchers.IO.limitedParallelism(1)

private fun PairingRuntimeState.Paired.proof(): DraftProof? {
    if (this !== PairingRuntime.state || !factory.isUsable || trustMode != TlsTrustMode.SystemChain) return null
    return when (val active = factory) {
        is KtorTransportFactory -> DraftProof.cookie(active.sessionCookie)
        is DeviceFactory -> active.verifiedDraftPeers
        else -> null
    }
}

/** Reuse only the authenticated envelope implementation, never any draft keys, rows or aliases. */
internal class NoticeVault(private val app: Context, private val paired: PairingRuntimeState.Paired?) {
    suspend fun <T> access(online: () -> Boolean, issuing: Boolean = false, block: NoticeRecovery.() -> T): T? {
        val owner = paired ?: return null
        if (!online()) return null
        val captured = owner.proof() ?: return null
        fun valid() = online() && captured.same(owner.proof())
        return try {
            val result = withContext(noticeIo) {
                if (!valid()) return@withContext null
                NoticeRecovery(open(owner, captured, issuing), ::valid).block()
            }
            result.takeIf { valid() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // No alternate account, unsigned data or plaintext fallback.
        }
    }

    private fun open(owner: PairingRuntimeState.Paired, proof: DraftProof, issuing: Boolean): DraftCipher {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun key(name: String, algorithm: String, flags: Int,
                configure: KeyGenParameterSpec.Builder.() -> Unit): SecretKey {
            val alias = "$DOMAIN.$name"
            if (store.containsAlias(alias)) return checkNotNull(store.getKey(alias, null) as? SecretKey)
            check(issuing) // Even a well-shaped external action may never provision keys.
            val generator = KeyGenerator.getInstance(algorithm, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, flags).setKeySize(256).apply(configure).build())
            return generator.generateKey()
        }
        val index = key("index", KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY) { setDigests(KeyProperties.DIGEST_SHA256) }
        val body = key("content", KeyProperties.KEY_ALGORITHM_AES,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT) {
            setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            setRandomizedEncryptionRequired(true)
        }
        val prefs = app.getSharedPreferences(DOMAIN, Context.MODE_PRIVATE)
        return DraftCipher(index, body, proof, owner.host, owner.port, owner.tls, object : SealedRows {
            override fun load(id: String): String? = prefs.getString(id, null)
            override fun save(id: String, payload: String?) {
                // This private file contains only the current task-ticket row.
                check(prefs.edit().clear().putString(id, checkNotNull(payload)).commit())
            }
        })
    }
}
