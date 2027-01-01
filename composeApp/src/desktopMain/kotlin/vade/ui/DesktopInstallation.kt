package vade.ui

import java.lang.module.ModuleFinder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.net.ssl.SSLContext
import vade.noise.nativeBackend
import vade.noise.parsePublicKey

/**
 * A non-interactive check for the actual packaged launcher, before loading AWT or a profile.
 * It does not contact a Core, authorize a peer, read any stored identity or create an app
 * configuration. No secret material, location or library loader details go to stdout.
 */
internal fun verifyDesktopInstallation() {
    // Check the installed JVM image without loading or enabling assistive technology.
    if (System.getProperty("os.name").startsWith("Windows")) {
        check(ModuleFinder.ofSystem().find("jdk.accessibility").isPresent) {
            "This Windows package lacks the Java accessibility module."
        }
        val runtimeBin = Path.of(System.getProperty("java.home"), "bin")
        for (name in listOf("javaaccessbridge.dll", "windowsaccessbridge-64.dll")) {
            val bridge = runtimeBin.resolve(name)
            check(Files.isRegularFile(bridge, LinkOption.NOFOLLOW_LINKS) && Files.size(bridge) > 0) {
                "This Windows package lacks a Java Access Bridge library."
            }
        }
    }
    val protocol = checkNotNull(nativeBackend) { "This package lacks native device support." }
    val seed = protocol.generateSeed()
    try {
        check(seed.size == 32 && parsePublicKey(protocol.publicKey(seed)) != null) {
            "The bundled native identity provider did not initialize."
        }
    } finally { seed.fill(0) }

    // jlink can silently drop providers that are only selected at runtime by name.
    val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    val signer = Signature.getInstance("Ed25519")
    val probe = "vade-installation-check-v1".encodeToByteArray()
    signer.initSign(key.private)
    signer.update(probe)
    val signature = signer.sign()
    signer.initVerify(key.public)
    signer.update(probe)
    check(signer.verify(signature)) { "The application signing provider failed its self-check." }
    check(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").provider != null)
    check(Cipher.getInstance("AES/GCM/NoPadding").provider != null)
    check("TLSv1.3" in SSLContext.getDefault().supportedSSLParameters.protocols)
}
