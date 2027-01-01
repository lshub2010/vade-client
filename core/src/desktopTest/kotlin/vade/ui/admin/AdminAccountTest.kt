package vade.ui.admin

import java.io.IOException
import java.nio.file.Path
import java.security.KeyPairGenerator
import javax.crypto.KeyGenerator
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import vade.ui.platform.DesktopSecretFile

/** Synthetic native owner + sealed in-memory journal. No preferences, keys or network from the user. */
class AdminAccountTest {
    private class Fixture : NativeAdminChannel, SealedJournal {
        override var peer = AdminPeer("https://127.0.0.1:8444", "ad".repeat(32), "bc".repeat(32))
        var now = 1000L
        var stored: ByteArray? = null
        var failReplacement = false
        override fun read() = stored?.copyOf()
        override fun replace(sealed: ByteArray) {
            if (failReplacement) { failReplacement = false; throw IOException() }
            stored = sealed.copyOf()
        }
        val grant = NativeAdminGrant(peer, KeyPairGenerator.getInstance("Ed25519").generateKeyPair(),
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey(), this, this, false) { now }
        val lease = Any()
        var active = true
        val form = AdminAccountForm { grant.review(lease, it) }
        var ended: String? = null
        var sends = 0
        var rotations = 0
        var body: ByteArray? = null
        var before: () -> Unit = {}
        var after: () -> JsonObject = { pair("b") }
        override suspend fun bindInfo(ticket: String): JsonObject = error("no enrollment")
        override suspend fun bind(envelope: JsonObject): JsonObject = error("no enrollment")
        override suspend fun challenge() = buildJsonObject {
            put("challenge_id", "e".repeat(24)); put("challenge", Base64.Default.encode(ByteArray(32)))
            put("expires_at", now + 30)
        }
        fun pair(mark: String) = buildJsonObject {
            put("ok", true); put("mode", "device"); put("expires_in", 900)
            put("access_token", "acc_" + mark.repeat(43)); put("refresh_token", "ref_" + mark.repeat(43))
            put("refresh_jti", mark.repeat(16)); put("csrf_token", mark.repeat(32))
        }
        override suspend fun login(request: JsonObject) = pair("a")
        override suspend fun rotate(request: JsonObject, beforeSend: () -> Unit): JsonObject {
            beforeSend()
            rotations++
            check(request["refresh_token"] == pair("b")["refresh_token"])
            return pair("c")
        }
        override suspend fun account(request: AdminAccountRequest, access: String, beforeSend: () -> Unit): JsonObject {
            body = request.body
            before()
            beforeSend()
            sends++
            assertNull(grant.bearerFor(peer))
            val fields = AdminJson.parseToJsonElement(request.body.decodeToString()).jsonObject
            if (request.review.action == AdminAccountAction.Password) {
                assertTrue(fields.keys == setOf("old_password", "new_password"))
                assertTrue(fields["new_password"] == JsonPrimitive("new example \"密碼\""))
            } else assertTrue(fields.isEmpty())
            return after()
        }
        suspend fun start() { assertEquals(GrantOutcome.Ready, grant.signIn { "old fixture credential" }) }
        fun stagePassword(): AdminAccountReview {
            form.edit()
            form.updateOld("old fixture credential")
            form.updateNext("new example \"密碼\"")
            form.updateRepeat(form.next)
            form.propose(AdminAccountAction.Password)
            return assertNotNull(form.pending)
        }
        fun stageLogout(): AdminAccountReview {
            form.propose(AdminAccountAction.LogoutAll)
            return assertNotNull(form.pending)
        }
        suspend fun confirm(review: AdminAccountReview, owner: Any = lease): String =
            form.confirm(review) { request ->
                assertTrue(form.old.isEmpty() && form.next.isEmpty() && form.repeat.isEmpty())
                grant.account(owner, request, { active }) { ended = it }.message
            }
        fun wiped() {
            assertTrue(form.old.isEmpty() && form.next.isEmpty() && form.repeat.isEmpty())
            assertNull(form.pending)
            assertTrue(body?.all { it == 0.toByte() } != false)
        }
    }

    @Test fun validationAndCancelCannotIssueRequestsOrKeepDrafts() = runBlocking {
        val f = Fixture()
        f.form.propose(AdminAccountAction.LogoutAll)
        assertNull(f.form.pending)
        f.start()
        f.form.edit()
        f.form.updateOld("old")
        f.form.updateNext("password1234")
        f.form.updateRepeat("other")
        assertFalse(f.form.canReview)
        f.form.updateNext("a".repeat(15))
        f.form.updateRepeat(f.form.next)
        assertFalse(f.form.canReview)
        val review = f.stagePassword()
        assertTrue(f.peer.address in review.summary && f.peer.leaf in review.summary && f.grant.device in review.summary)
        assertFalse(f.form.old in review.summary || f.form.next in review.summary)
        f.form.cancel()
        assertEquals(AccountResult.Stale.message, f.confirm(review))
        f.wiped()
        val logout = f.stageLogout()
        f.form.cancel()
        assertEquals(AccountResult.Stale.message, f.confirm(logout))
        assertEquals(0, f.sends)
    }

    @Test fun passwordRotatesBothGrantsAndOldConfirmOrLate401DoesNotWin() = runBlocking {
        val f = Fixture()
        f.start()
        val former = assertNotNull(f.grant.bearerFor(f.peer))
        val review = f.stagePassword()
        assertEquals(AccountResult.Changed.message, f.confirm(review))
        f.wiped()
        assertFalse(f.grant.reject(former))
        assertTrue(f.grant.bearerFor(f.peer) != former)
        assertEquals(AccountResult.Stale.message, f.confirm(review))
        assertEquals(1, f.sends)
        f.grant.dropAccess()
        assertEquals(GrantOutcome.Ready, f.grant.resume())
        assertEquals(1, f.rotations)
        assertNull(f.ended)
    }

    @Test fun explicitDenialRestoresOnlyTheOriginalGrantAndDoesNotReplay() = runBlocking {
        for (denial in listOf(AccountResult.AuthFailed, AccountResult.Throttled, AccountResult.Weak)) {
            val f = Fixture()
            f.start()
            val original = f.stored?.copyOf()
            val old = f.grant.bearerFor(f.peer)
            f.after = { throw AccountRejected(denial) }
            assertEquals(denial.message, f.confirm(f.stagePassword()))
            f.wiped()
            assertTrue(f.stored?.contentEquals(original) == true && old == f.grant.bearerFor(f.peer))
            assertNull(f.ended)
            assertEquals(1, f.sends)
        }
    }

    @Test fun readOnlyOrConfirmedLogoutEndsOnlyManagementAndPreservesSignIn() = runBlocking {
        for (result in listOf(AccountResult.ReadOnly, AccountResult.LoggedOut)) {
            val f = Fixture()
            f.start()
            val device = f.grant.device
            f.after = {
                if (result == AccountResult.ReadOnly) throw AccountRejected(result)
                buildJsonObject { put("ok", true); put("revoked", 2) }
            }
            assertEquals(result.message, f.confirm(f.stageLogout()))
            f.wiped()
            assertEquals(result.message, f.ended)
            assertNull(f.grant.bearerFor(f.peer))
            assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
            assertEquals(0, f.rotations)
            f.start()
            assertEquals(device, f.grant.device)
        }
    }

    @Test fun lostReplyMalformedPairStaleJtiAndLocalWriteFailureAllFailClosed() = runBlocking {
        val cases = listOf<(Fixture) -> JsonObject>(
            { throw IOException("must not be shown") },
            { JsonObject(it.pair("b") - "refresh_jti") },
            { JsonObject(it.pair("b") + ("refresh_jti" to it.pair("a").getValue("refresh_jti"))) },
            { JsonObject(it.pair("b") + ("access_token" to it.pair("a").getValue("access_token"))) },
            { JsonObject(it.pair("b") + ("refresh_token" to it.pair("a").getValue("refresh_token"))) },
            { JsonObject(it.pair("b") + ("device_id" to JsonPrimitive("wrong"))) },
            { JsonObject(it.pair("b") + ("mode" to JsonPrimitive("browser"))) },
            { JsonObject(it.pair("b") + ("ok" to JsonPrimitive("true"))) },
            { it.failReplacement = true; it.pair("b") },
        )
        for (response in cases) {
            val f = Fixture()
            f.start()
            f.after = { response(f) }
            assertEquals(AccountResult.Unknown.message, f.confirm(f.stagePassword()))
            f.wiped()
            assertEquals(AccountResult.Unknown.message, f.ended)
            assertNull(f.grant.metadata())
            assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
            assertEquals(0, f.rotations)
            assertEquals(1, f.sends)
        }
    }

    @Test fun logoutCurrentIsOneShotPreservesIdentityAndRequiresANewSignIn() = runBlocking {
        val f = Fixture()
        f.start()
        val device = f.grant.device
        fun review(): AdminAccountReview {
            f.form.propose(AdminAccountAction.LogoutCurrent)
            return assertNotNull(f.form.pending)
        }
        val cancelled = review()
        assertEquals("/admin/api/logout", cancelled.action.path)
        assertTrue(cancelled.summary.contains("只退出这次管理登录"))
        f.form.cancel()
        assertEquals(AccountResult.Stale.message, f.confirm(cancelled))
        assertEquals(AccountResult.Stale.message, f.confirm(review(), Any()))
        val expired = review()
        f.start()
        assertEquals(AccountResult.Stale.message, f.confirm(expired))
        assertEquals(0, f.sends)
        val ready = review()
        f.after = { buildJsonObject { put("ok", true) } }
        assertEquals(AccountResult.LoggedOutCurrent.message, f.confirm(ready))
        assertEquals(AccountResult.Stale.message, f.confirm(ready))
        assertEquals(AccountResult.LoggedOutCurrent.message, f.ended)
        f.wiped()
        assertEquals(1, f.sends)
        assertNull(f.grant.metadata())
        assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
        assertEquals(0, f.rotations)
        f.start()
        assertEquals(device, f.grant.device)
    }

    @Test fun currentLogoutNeverAcceptsGlobalAcknowledgementOrRestoresAfterLostReply() = runBlocking {
        val replies = listOf<() -> JsonObject>(
            { buildJsonObject { put("ok", true); put("revoked", 2) } },
            { buildJsonObject { put("ok", "true") } },
            { throw IOException() },
        )
        for (reply in replies) {
            val f = Fixture()
            f.start()
            f.after = reply
            f.form.propose(AdminAccountAction.LogoutCurrent)
            assertEquals(AccountResult.Unknown.message, f.confirm(assertNotNull(f.form.pending)))
            assertEquals(AccountResult.Unknown.message, f.ended)
            assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
            assertEquals(0, f.rotations)
            assertEquals(1, f.sends)
            f.wiped()
        }
    }

    @Test fun logoutMustHaveAValidAcknowledgementEvenWhenTransportSucceeded() = runBlocking {
        val f = Fixture()
        f.start()
        f.after = { buildJsonObject { put("ok", true) } }
        assertEquals(AccountResult.Unknown.message, f.confirm(f.stageLogout()))
        assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
        assertEquals(1, f.sends)
    }

    @Test fun oldReviewCannotAuthorizeNewLeaseRenewalOrPeer() = runBlocking {
        val f = Fixture()
        f.start()
        assertEquals(AccountResult.Stale.message, f.confirm(f.stageLogout(), Any()))
        val stale = f.stagePassword()
        f.start() // same address and device, different generation, even if fixture bearer text repeats
        assertEquals(AccountResult.Stale.message, f.confirm(stale))
        val switched = f.stageLogout()
        f.peer = f.peer.copy(leaf = "99".repeat(32))
        assertEquals(AccountResult.Stale.message, f.confirm(switched))
        f.wiped()
        assertEquals(0, f.sends)
    }

    @Test fun preflightFailureDoesNotConsumeRefreshOrSendAndLateSwitchCannotPublish() = runBlocking {
        val f = Fixture()
        f.start()
        val original = f.stored?.copyOf()
        f.before = { throw IOException() }
        assertEquals(AccountResult.Unsent.message, f.confirm(f.stagePassword()))
        assertTrue(f.stored?.contentEquals(original) == true)
        assertNotNull(f.grant.metadata())
        assertEquals(0, f.sends)
        f.before = {}
        f.after = { f.active = false; f.pair("b") }
        assertEquals(AccountResult.Unknown.message, f.confirm(f.stagePassword()))
        assertNull(f.ended) // never sign out a replacement owner
        assertNull(f.grant.metadata())
        assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
        f.wiped()
    }

    @Test fun cancellationAfterSendWipesTheRequestAndRequiresSignIn() = runBlocking {
        val f = Fixture()
        f.start()
        f.after = { throw CancellationException() }
        assertFailsWith<CancellationException> { f.confirm(f.stagePassword()) }
        f.wiped()
        assertEquals(AccountResult.Unknown.message, f.ended)
        assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
        assertEquals(1, f.sends)
    }

    @Test fun aDeniedRequestCannotRestoreAnExpiredGeneration() = runBlocking {
        val f = Fixture()
        f.start()
        f.after = { f.now += 901; throw AccountRejected(AccountResult.AuthFailed) }
        assertEquals(AccountResult.Unknown.message, f.confirm(f.stagePassword()))
        assertEquals(GrantOutcome.SignInRequired, f.grant.resume())
        assertNull(f.grant.metadata())
        f.wiped()
    }

    @Test fun onlyExactDenialShapesAreRecognized() {
        fun error(code: String) = buildJsonObject { put("code", code); put("message", "not for display") }
        val password = AdminAccountAction.Password
        val auth = error("AUTH_FAILED")
        assertEquals(AccountResult.AuthFailed, PinnedAdminChannel.accountRejection(password, 401, auth))
        assertEquals(AccountResult.SignIn, PinnedAdminChannel.accountRejection(AdminAccountAction.LogoutAll, 401, auth))
        assertEquals(AccountResult.ReadOnly, PinnedAdminChannel.accountRejection(password, 403, error("READ_ONLY_SESSION")))
        assertNull(PinnedAdminChannel.accountRejection(password, 500, auth))
        assertNull(PinnedAdminChannel.accountRejection(password, 401, JsonObject(auth + ("ok" to JsonPrimitive(true)))))
    }

    @org.junit.Test(timeout = 135_000)
    fun disposablePinnedCoreAccountFlow() =
        SignedAdminFixture.start(AdminAccountLoop::class.java, withSdk = false)
}

/** Disposable loopback fixture only. No password, invitation, token or error text in output. */
object AdminAccountLoop {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        val invitation = checkNotNull(parseBindUri(readln()))
        check(invitation.host.startsWith("127.0.0.1:"))
        val file = DesktopSecretFile(Path.of(args.single(), "identity"), "fixture")
        val local = "fixture local password".toCharArray()
        val first = "correct-horse-battery"
        val next = "fixture second credential"
        val owner = DesktopAdminOwner { file }
        try {
            owner.enroll(owner.inspectIdentity(owner.inspectCertificate(invitation)), first, local)
            val access = checkNotNull(owner.state.value)
            val form = AdminAccountForm { owner.reviewAccount(access, it) }
            suspend fun change(previous: String): String {
                form.edit(); form.updateOld(previous); form.updateNext(next); form.updateRepeat(next)
                form.propose(AdminAccountAction.Password)
                return form.confirm(checkNotNull(form.pending)) { owner.confirmAccount(access, it) }
            }
            check(change("wrong fixture credential") == AccountResult.AuthFailed.message)
            check(access.api.listSkills() is AdminResult.Ok)
            check(change(first) == AccountResult.Changed.message)
            check(access.api.listSkills() is AdminResult.Ok)
            form.propose(AdminAccountAction.LogoutAll)
            val result = form.confirm(checkNotNull(form.pending)) { owner.confirmAccount(access, it) }
            check(result == AccountResult.LoggedOut.message && owner.state.value == null)
            check(access.api.listSkills() is AdminResult.Unauthorized)
            owner.signIn(access.address, next, local)
            val restored = checkNotNull(owner.state.value)
            check(restored.deviceId == access.deviceId && restored.api.listSkills() is AdminResult.Ok)
            val current = AdminAccountForm { owner.reviewAccount(restored, it) }
            current.propose(AdminAccountAction.LogoutCurrent)
            val left = current.confirm(checkNotNull(current.pending)) { owner.confirmAccount(restored, it) }
            check(left == AccountResult.LoggedOutCurrent.message && owner.state.value == null)
            check(restored.api.listSkills() is AdminResult.Unauthorized)
            owner.signIn(restored.address, next, local)
            val reopened = checkNotNull(owner.state.value)
            check(reopened.deviceId == access.deviceId)
            check(!owner.logout(restored)) // a stale, same-device UI event cannot log out the replacement
            check(owner.state.value === reopened && reopened.api.listSkills() is AdminResult.Ok)
            check(owner.logout(reopened))
        } finally {
            owner.close()
            local.fill('\u0000')
        }
    }
}
