package vade.ui.admin

import java.util.concurrent.atomic.AtomicBoolean

class AdminCertificateReview internal constructor(
    internal val invite: BindUri, spki: ByteArray, internal val anchor: InvitationAnchor? = null,
) {
    val selfSigned = anchor != null
    val address = "https://${invite.host}"
    val identityShort = invite.fp8
    val hasInvitationPin = invite.tlsPin != null
    private val verifiedKey = spki.copyOf()
    internal val spki get() = verifiedKey.copyOf()
    val leaf = adminSha256(verifiedKey)
}

class AdminIdentityReview internal constructor(internal val hello: NativeHello) {
    val address = hello.peer.address
    val identity = hello.peer.identity
    val leaf = hello.peer.leaf
    val firstSetup = hello.firstSetup
    fun problem(password: String): String? = passwordProblem(password, firstSetup)
    internal val consumed = AtomicBoolean()
}
