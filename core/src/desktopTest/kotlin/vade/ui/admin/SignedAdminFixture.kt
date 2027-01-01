package vade.ui.admin

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import kotlin.test.*
import org.junit.Assume.assumeTrue

/** TLS and enrollment material is scoped to one temporary server and one child VM. */
internal object SignedAdminFixture {
    fun start(
        entry: Class<*>, pageKind: String? = null, withSdk: Boolean = true, memory: Boolean = false, peers: Boolean = false,
        selfSigned: Boolean = false,
    ) {
        val page = pageKind != null
        require(!selfSigned || (!withSdk && !page && !peers))
        require(!memory || (withSdk && !page))
        require(!peers || (!withSdk && !page))
        if (memory) assumeTrue("Supply the packaged SDK to exercise C-16",
            !System.getenv("VADE_TEST_SDK_WHEEL").isNullOrBlank())
        val python = System.getenv("VADE_TEST_PYTHON")
        val core = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT to run the loopback admin fixture", python != null && core != null)
        val server = ProcessBuilder(python, "-B", "../tools/live-admin-fixture.py", core)
            .apply {
                environment()["VADE_TEST_PAGE_ONLY"] = if (page) "1" else "0"
                environment()["VADE_TEST_MEMORY_ONLY"] = if (memory) "1" else "0"
                environment()["VADE_TEST_INVITE_TLS"] = if (selfSigned) "1" else "0"
                environment()["VADE_TEST_ADMIN_PEERS"] = if (peers) "1" else "0"
                if (!withSdk) environment().remove("VADE_TEST_SDK_WHEEL")
            }
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val root = Files.createTempDirectory("admin-loopback")
        val trust = root.resolve("fixture.p12")
        val hosts = root.resolve("hosts")
        try {
            val pipe = server.inputStream.bufferedReader()
            val pem = Path.of(pipe.lineSequence().first { it.startsWith("READY ") }.removePrefix("READY "))
            val invitation = pipe.readLine()
            val second = if (peers) pipe.readLine() else null
            val certificate = Files.newInputStream(pem).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            val store = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                if (!selfSigned) setCertificateEntry("fixture", certificate)
            }
            if (selfSigned) Files.writeString(hosts, "127.0.0.1 localhost\n")
            val dataListener = if (page) {
                val dataPem = Path.of(pipe.readLine())
                check(dataPem.normalize() == pem.resolveSibling("data/tls/server.crt").normalize())
                val dataCert = Files.newInputStream(dataPem).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
                store.setCertificateEntry("data", dataCert)
                pipe.readLine() to pipe.readLine()
            } else null
            Files.newOutputStream(trust).use { store.store(it, "fixture".toCharArray()) }
            // The disposable TLS root exists only in this one child VM. No override of
            // validation, global trust settings, developer credentials or user directories.
            val loader = javaClass.classLoader as? URLClassLoader
            val cp = loader?.getURLs()?.joinToString(File.pathSeparator) { File(it.toURI()).path }
                ?: System.getProperty("java.class.path")
            val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
            val options = if (selfSigned) listOf("-Djdk.net.hosts.file=$hosts")
                else listOf("-Djavax.net.ssl.trustStore=$trust", "-Djavax.net.ssl.trustStorePassword=fixture")
            val process = ProcessBuilder(listOf(java) + options + listOf("-cp", cp, entry.name, root.toString()))
                .apply {
                    environment()["VADE_TEST_PAGE_ONLY"] = if (page) "1" else "0"
                    environment()["VADE_TEST_MEMORY_ONLY"] = if (memory) "1" else "0"
                    environment()["VADE_TEST_PAGE_KIND"] = pageKind.orEmpty()
                    if (withSdk && !System.getenv("VADE_TEST_SDK_WHEEL").isNullOrBlank())
                        environment()["VADE_TEST_LOCAL_MODULE"] = pem.resolveSibling("module.json").toString()
                }
                .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.INHERIT).start()
            try {
                process.outputStream.bufferedWriter().use {
                    it.write(invitation); it.newLine()
                    if (peers) { it.write(checkNotNull(second)); it.newLine() }
                    if (selfSigned) {
                        // Prior expired DER, then a separate invitation for the channel path.
                        repeat(2) { _ -> it.write(checkNotNull(pipe.readLine())); it.newLine() }
                    }
                    if (dataListener != null) {
                        it.write(dataListener.first); it.newLine()
                        it.write(dataListener.second); it.newLine()
                    }
                }
                assertTrue(process.waitFor(110, TimeUnit.SECONDS))
                assertEquals(0, process.exitValue())
                if (peers) {
                    server.outputStream.write("verify-peers\n".toByteArray())
                    server.outputStream.flush()
                    assertEquals("DEVICE-AUDIT-OK", pipe.readLine())
                }
                if (memory) {
                    server.outputStream.write("verify-memory\n".toByteArray())
                    server.outputStream.flush()
                    assertEquals("MEMORY-AUDIT-OK", pipe.readLine())
                }
            } finally { if (process.isAlive) process.destroy() }
        } finally {
            server.outputStream.close()
            if (!server.waitFor(10, TimeUnit.SECONDS)) server.destroy()
            if (peers) Files.deleteIfExists(root.resolve("identity-peer"))
            Files.deleteIfExists(root.resolve("identity"))
            Files.deleteIfExists(hosts)
            Files.deleteIfExists(trust)
            Files.deleteIfExists(root)
        }
    }
}
