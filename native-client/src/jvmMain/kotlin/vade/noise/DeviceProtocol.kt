package vade.noise

import java.security.MessageDigest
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
    tls || host in setOf("127.0.0.1", "localhost", "[::1]") || platformDebugLoopback(host)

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

internal interface DeviceFactory : VadeTransportFactory {
    val verifiedDraftPeers: DraftProof? get() = null
}
