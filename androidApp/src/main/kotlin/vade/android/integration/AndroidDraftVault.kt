package vade.android.integration

import vade.noise.PairingDrafts

import vade.noise.DeviceFactory
import vade.noise.DraftCipher
import vade.noise.DraftProof
import vade.noise.SealedRows
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import vade.ui.data.PairingRuntime
import vade.ui.data.PairingRuntimeState
import vade.ui.protocol.KtorTransportFactory
import vade.ui.protocol.TlsTrustMode
import vade.ui.protocol.VadeTransportFactory

/** No fallback to a host-only bucket, preferences credential cache or an old proof. */
private fun VadeTransportFactory.draftProof(): DraftProof? = when (this) {
    is DeviceFactory -> verifiedDraftPeers
    is KtorTransportFactory -> DraftProof.cookie(sessionCookie)
    else -> null
}

internal class AndroidDraftVault(context: Context) {
    private val app = context.applicationContext

    fun bind(paired: PairingRuntimeState.Paired): PairingDrafts {
        val factory = paired.factory
        return PairingDrafts.forFactory(
            activeFactory = { PairingRuntime.state === paired && factory.isUsable },
            verifiedProof = {
                if (paired.trustMode == TlsTrustMode.SystemChain) factory.draftProof() else null
            },
            open = { disk(paired, it) },
        )
    }

    /** Called only on the shared serialized draft IO lane, never on the composing thread. */
    private fun disk(paired: PairingRuntimeState.Paired, proof: DraftProof): DraftCipher {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val index = store.secret("index", KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY) {
            setDigests(KeyProperties.DIGEST_SHA256)
        }
        val content = store.secret("content", KeyProperties.KEY_ALGORITHM_AES,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT) {
            setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            setRandomizedEncryptionRequired(true)
        }
        val prefs = app.getSharedPreferences("vade.android.drafts.v2", Context.MODE_PRIVATE)
        return DraftCipher(index, content, proof, paired.host, paired.port, paired.tls, object : SealedRows {
            override fun load(id: String): String? = prefs.getString(id, null)
            override fun save(id: String, payload: String?) {
                val edit = prefs.edit()
                if (payload == null) edit.remove(id) else edit.putString(id, payload)
                check(edit.commit())
            }
        })
    }

    private fun KeyStore.secret(
        purpose: String, algorithm: String, flags: Int, configure: KeyGenParameterSpec.Builder.() -> Unit,
    ): SecretKey {
        val alias = "vade.android.drafts.v2.$purpose"
        if (containsAlias(alias)) return checkNotNull(getKey(alias, null) as? SecretKey)
        val generator = KeyGenerator.getInstance(algorithm, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(alias, flags).setKeySize(256).apply(configure).build()
        generator.init(spec)
        return generator.generateKey()
    }
}
