package vade.ui.admin

import java.nio.file.Path
import java.security.cert.CertificateExpiredException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.*
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import vade.ui.platform.DesktopSecretFile

class InvitationTrustTest {
    @Test fun ambiguousInvitationsNeverLoseThePin() {
        val invite = "vade://bind?h=localhost:8444&fp=1234567890abcdef&t=ABCD2345EFGH6789JKLM2345PQ&v=1"
        val pin = "0123456789abcdef"
        for (field in listOf("TLS=$pin", "%74ls=$pin", "p=8444", "tls=$pin&tls=$pin", "tls=${pin.uppercase()}")) {
            assertNull(parseBindUri("$invite&$field"))
        }
        assertEquals(pin, parseBindUri("$invite&tls=$pin")?.tlsPin)
    }

    @Test fun legacyRecordsStaySystemOnlyAndMalformedTrustDoesNotDowngrade() {
        val peer = AdminPeer("https://localhost:8444", "ab".repeat(32), "cd".repeat(32))
        val scope = adminSha256("vade-admin-v1\n${peer.address}\n${peer.identity}\n${peer.leaf}\ninitial".encodeToByteArray())
        assertEquals(scope, peer.scope)
        fun restore(trust: String) = AdminPeer.fromRecord(peer.address, peer.identity, trust, peer.epoch)
        assertEquals(peer, restore(peer.leaf))
        for (bad in listOf("", "??", "self-v1:${peer.leaf}", "self-v1:${peer.leaf}:", "self-v1:${peer.leaf}:AQ==",
            "self-v1:${peer.leaf}:" + "A".repeat(4097), "other:${peer.leaf}:AQ==")) {
            assertFails { restore(bad) }
        }
    }

    @org.junit.Test(timeout = 135_000)
    fun explicitInvitationWithoutAnyPreinstalledCA() =
        SignedAdminFixture.start(InvitationTrustLoop::class.java, withSdk = false, selfSigned = true)
}

object InvitationTrustLoop {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val expired = readln()
        val other = checkNotNull(parseBindUri(readln()))
        check(other.host == invitation.host && other.tlsPin == invitation.tlsPin &&
            other.fp8 == invitation.fp8 && other.ticket != invitation.ticket)
        val pin = checkNotNull(invitation.tlsPin)
        val wrong = pin.dropLast(1) + if (pin.last() == '0') "1" else "0"
        val file = DesktopSecretFile(Path.of(args.single(), "identity"), "fixture")
        val owner = DesktopAdminOwner { file }
        val password = "correct-horse-battery" // isolated conftest account
        val local = "fixture local password".toCharArray()
        try {
            assertFailsWith<SSLHandshakeException> { owner.inspectCertificate(invitation.copy(tlsPin = null)) }
            assertFailsWith<IllegalStateException> { owner.inspectCertificate(invitation.copy(tlsPin = wrong)) }
            // The child JVM maps localhost to the same IPv4 listener, not ::1.
            assertFailsWith<SSLPeerUnverifiedException> {
                owner.inspectCertificate(invitation.copy(host = "localhost:" + invitation.host.substringAfter(':')))
            }
            val cert = owner.inspectCertificate(invitation)
            assertTrue(cert.selfSigned && cert.hasInvitationPin && cert.leaf.take(16) == pin)
            assertFalse(file.exists)
            val review = owner.inspectIdentity(cert)
            val peer = review.hello.peer
            // Exercise both native entry points against a GET-only C-17 fixture.
            // A separate disposable ticket cannot replace the reviewed challenge.
            val started = TimeSource.Monotonic.markNow()
            val info = PinnedAdminChannel(peer).bindInfo(other.ticket)
            NativeHello.verify(peer, other.ticket, started, info, epochNowSeconds())
            // An expired prior leaf with the same key may be identified for
            // recovery, but can never authorize a channel (even before HTTP).
            val old = AdminPeer.fromRecord(peer.address, peer.identity, "self-v1:${peer.leaf}:$expired", peer.epoch)
            assertNotEquals(old.scope, peer.scope)
            assertFailsWith<CertificateExpiredException> { PinnedAdminChannel(old) }
            assertNotEquals(peer.copy(anchor = null).scope, peer.scope)
            assertFails { peer.copy(leaf = "00".repeat(32)) }
            val result = owner.enroll(review, password, local)
            val first = checkNotNull(owner.state.value) { result }
            check(first.api.listSkills() is AdminResult.Ok)
            withTimeout(12_000) { while (first.api.writable) delay(100) }
            check(first.api.listSkills() is AdminResult.Ok && first.api.writable)
            check(owner.logout())
            val reopened = DesktopAdminKey.read(file, local)
            assertEquals(peer, reopened.peer)
            val resumed = DesktopAdminOwner { file }
            try {
                val status = resumed.signIn(first.address, password, local)
                val next = checkNotNull(resumed.state.value) { status }
                check(next.deviceId == first.deviceId && next.api.listSkills() is AdminResult.Ok)
                check(resumed.logout())
            } finally { resumed.close() }
            // Successful enrollment must not have changed any global trust settings.
            assertFailsWith<SSLHandshakeException> { owner.inspectCertificate(invitation.copy(tlsPin = null)) }
            Unit
        } finally { owner.close() }
    }
}
