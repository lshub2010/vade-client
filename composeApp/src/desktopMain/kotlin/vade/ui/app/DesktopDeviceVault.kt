package vade.ui.app

import java.awt.EventQueue
import java.util.concurrent.Executor
import java.nio.file.Path
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import vade.noise.DraftCipher
import vade.noise.PairingDrafts
import vade.ui.data.PairingRuntime
import vade.noise.DeviceFactory
import vade.noise.DeviceTarget
import vade.noise.NativeBackend
import vade.noise.deviceFp
import vade.noise.nativeBackend
import vade.noise.parsePublicKey
import vade.ui.platform.DesktopSecretFile
import vade.ui.protocol.VadeTransportFactory

// Compose Desktop runs on AWT. The JVM distribution need not install a global Main dispatcher.
private val draftUi = Executor { EventQueue.invokeLater(it) }.asCoroutineDispatcher()

internal fun desktopDeviceVault(): WorkspaceDeviceVault? = nativeBackend?.let {
    DesktopDeviceVault(it, DesktopSecretFile.forPurpose("noise-device"))
}

internal class DesktopDeviceVault(
    private val backend: NativeBackend, private val file: DesktopSecretFile,
) : WorkspaceDeviceVault {
    override val exists get() = file.exists

    override suspend fun open(password: CharArray, create: Boolean): WorkspaceDeviceIdentity {
        var opened: Identity? = null
        try {
            return withContext(Dispatchers.IO) {
                // Independent random index and body keys: never reuse X25519 as a storage key.
                val secret = if (create) {
                    val seed = backend.generateSeed()
                    try {
                        check(seed.size == 32)
                        ByteArray(96).also { SecureRandom().nextBytes(it); seed.copyInto(it) }
                    } finally { seed.fill(0) }
                } else file.read(password)
                try {
                    check(secret.size == 96 || secret.size == 32)
                    val seed = secret.copyOfRange(0, 32)
                    val key = try { backend.publicKey(seed) } finally { seed.fill(0) }
                    if (create) file.create(password, secret)
                    Identity(backend, key, secret.copyOf(), file.draftDirectory()).also { opened = it }
                } finally { secret.fill(0) }
            }
        } catch (t: Throwable) {
            opened?.close()
            if (t is LinkageError) throw NoiseLibraryUnavailable()
            throw t
        }
    }

    private class Identity(
        private val backend: NativeBackend, override val publicKey: String, private val secret: ByteArray,
        private val directory: Path,
    ) : WorkspaceDeviceIdentity {
        override val fingerprint = deviceFp(publicKey)
        override fun close() = secret.fill(0)
        override fun factory(target: EntryEndpoint, coreKey: String): WorkspaceNoiseFactory {
            require(parseEntryEndpoint(target.address) == target)
            val pin = requireNotNull(parsePublicKey(coreKey))
            require(pin.toHexString() != publicKey && secret.any { it != 0.toByte() })
            val retained = secret.copyOf()
            try {
                val bound = DeviceTarget(target.host, target.port, target.tls, pin)
                val delegate = backend.factory(bound) {
                    synchronized(retained) {
                        check(retained.any { it != 0.toByte() })
                        retained.copyOfRange(0, 32)
                    }
                } as DeviceFactory
                return object : WorkspaceNoiseFactory, VadeTransportFactory by delegate {
                    override val verifiedNoise get() = delegate.isUsable && delegate.verifiedDraftPeers != null
                    override fun sealedDrafts(): WorkspaceSealedDrafts? {
                        if (retained.size != 96 || !verifiedNoise) return null
                        val owner = PairingDrafts.forFactory(
                            main = draftUi,
                            activeFactory = { PairingRuntime.pairedFactory === this && verifiedNoise },
                            verifiedProof = { delegate.verifiedDraftPeers },
                            open = { proof ->
                                synchronized(retained) {
                                    check(retained.any { it != 0.toByte() })
                                    DraftCipher(
                                        SecretKeySpec(retained, 32, 32, "HmacSHA256"),
                                        SecretKeySpec(retained, 64, 32, "AES"),
                                        proof, bound.host, bound.port, bound.tls, DesktopDraftRows(directory),
                                    )
                                }
                            },
                        )
                        return object : WorkspaceSealedDrafts {
                            override val store = owner.store
                            override suspend fun prepare(sessionId: String) = owner.prepare(sessionId)
                            override fun finish() = owner.finish()
                        }
                    }
                    override suspend fun dispose() {
                        synchronized(retained) { retained.fill(0) }
                        delegate.dispose()
                    }
                }
            } catch (t: Throwable) {
                retained.fill(0)
                throw t
            }
        }
    }
}
