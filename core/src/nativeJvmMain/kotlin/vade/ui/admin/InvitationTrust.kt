package vade.ui.admin

import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.io.encoding.Base64
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun sameDigest(actual: String, expected: String): Boolean =
    MessageDigest.isEqual(actual.encodeToByteArray(), expected.encodeToByteArray())

private fun tlsContext(manager: X509TrustManager) = SSLContext.getInstance("TLS").apply {
    init(null, arrayOf(manager), null)
}

/**
 * C-17 has an SPKI prefix, not a DER certificate. Observe the offered leaf on a
 * separate TLS connection that **always fails**. No HTTP, client keys, ticket,
 * cookies, redirect, or retries. The next connection must independently prove
 * key possession and pass platform TLS and the normal OkHttp SAN check.
 */
internal fun probeInvitation(request: Request, pin: String): Pair<String, InvitationAnchor?> {
    require(Regex("[a-f0-9]{16}").matches(pin))
    require(request.url.isHttps && request.method == "GET" && request.url.encodedPath == "/admin/api/health")
    val observer = object : X509TrustManager {
        @Volatile var observed: X509Certificate? = null
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String): Unit =
            throw CertificateException("no client authentication")
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            observed = chain.firstOrNull()
            throw CertificateException("discovery only")
        }
    }
    val client = OkHttpClient.Builder()
        .sslSocketFactory(tlsContext(observer).socketFactory, observer)
        .cookieJar(CookieJar.NO_COOKIES)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .addNetworkInterceptor { throw IOException("no HTTP on certificate discovery") }
        .build()
    val cert = try {
        client.newCall(request).execute().use { error("unexpected successful discovery") }
    } catch (failure: IOException) {
        observer.observed ?: throw failure
    }
    val spki = adminSha256(cert.publicKey.encoded)
    check(sameDigest(spki.take(16), pin))
    // An invitation pin on a CA-issued leaf is an extra condition, not a
    // replacement for system trust. No fallback between these two modes.
    return spki to if (cert.subjectX500Principal == cert.issuerX500Principal)
        InvitationAnchor.fromLeaf(cert) else null
}

/** One exact, independently reviewed server certificate, never a general CA. */
internal class InvitationAnchor private constructor(private val certificate: X509Certificate) {
    private val der = certificate.encoded
    val encoded = Base64.Default.encode(der)
    val spki = adminSha256(certificate.publicKey.encoded)

    override fun equals(other: Any?) = other is InvitationAnchor && encoded == other.encoded
    override fun hashCode() = encoded.hashCode()

    fun install(builder: OkHttpClient.Builder) {
        certificate.checkValidity()
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("invited-leaf", certificate)
        }
        val manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(store)
        }.trustManagers.filterIsInstance<X509TrustManager>().single()
        builder.sslSocketFactory(tlsContext(manager).socketFactory, manager)
    }

    /** Check the wire leaf, not the result of a provider's chain cleaner. */
    fun matches(leaf: X509Certificate): Boolean = try {
        leaf.checkValidity()
        MessageDigest.isEqual(der, leaf.encoded)
    } catch (_: CertificateException) {
        false
    }

    companion object {
        private const val MAX_DER = 3072
        private val modernSignatures = setOf(
            "1.2.840.10045.4.3.2", "1.2.840.10045.4.3.3", "1.2.840.10045.4.3.4", // ECDSA
            "1.2.840.113549.1.1.11", "1.2.840.113549.1.1.12", "1.2.840.113549.1.1.13", // RSA
        )

        fun fromLeaf(cert: X509Certificate): InvitationAnchor {
            cert.checkValidity()
            return validatedStructure(cert)
        }

        // An expired active slot must not prevent reading a pending replacement
        // or explicit retirement. No restored anchor is used without install()
        // and a second date check on the wire leaf before HTTP.
        private fun validatedStructure(cert: X509Certificate): InvitationAnchor {
            require(cert.encoded.size in 1..MAX_DER && cert.subjectX500Principal == cert.issuerX500Principal)
            require(!cert.hasUnsupportedCriticalExtension() && cert.sigAlgOID in modernSignatures)
            require(when (val key = cert.publicKey) {
                is ECPublicKey -> key.params.curve.field.fieldSize >= 256
                is RSAPublicKey -> key.modulus.bitLength() >= 2048
                else -> false
            })
            // A leaf used as an explicit trust anchor can skip normal PKIX
            // path checks. Verify signature, server purpose and dates ourselves.
            cert.verify(cert.publicKey)
            cert.keyUsage?.let { require(it.firstOrNull() == true) }
            cert.extendedKeyUsage?.let { require("1.3.6.1.5.5.7.3.1" in it) }
            require(cert.subjectAlternativeNames?.any { it.firstOrNull() == 2 || it.firstOrNull() == 7 } == true)
            return InvitationAnchor(cert)
        }

        fun restore(encoded: String): InvitationAnchor {
            require(encoded.length in 1..(MAX_DER * 4 / 3))
            val bytes = Base64.Default.decode(encoded)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
            return validatedStructure(cert).also { require(it.encoded == encoded) }
        }
    }
}
