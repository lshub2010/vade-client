package vade.android.features.secondary

import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import vade.android.integration.DraftCipher
import vade.android.integration.DraftProof
import vade.android.integration.SealedRows
import vade.ui.pages.profile.NotificationKind
import vade.ui.protocol.*

class NoticeRecoveryTest {
    private val route = TaskSelection("task-private", "session-private", "completed")
    private val token = "1bccd85e-9690-48a1-b897-f1f04de90d3f"
    private val owner = requireNotNull(DraftProof.cookie("private-cookie"))
    private val other = requireNotNull(DraftProof.cookie("private-cookie-2"))
    private val rows = mutableMapOf<String, String>()
    private var onRead = {}
    private var failWrite = false
    private var writes = 0
    private fun ledger(proof: DraftProof = owner, host: String = "core.private", tls: Boolean = true,
                       port: Int = 443, current: () -> Boolean = { true }): NoticeRecovery {
        val store = object : SealedRows {
            override fun load(id: String): String? = rows[id].also { onRead() }
            override fun save(id: String, payload: String?) {
                if (failWrite) error("synthetic write failure")
                writes++
                rows.clear()
                rows[id] = requireNotNull(payload)
            }
        }
        val cipher = DraftCipher(SecretKeySpec(ByteArray(32) { 1 }, "HmacSHA256"),
            SecretKeySpec(ByteArray(32) { 2 }, "AES"), proof, host, port, tls, store)
        return NoticeRecovery(cipher, current)
    }
    private fun take(c: NoticeRecovery = ledger(), at: Long = 101, id: String = token) =
        c.take(id, at) { true }

    @Test fun launcherAcceptsOnlyAnOpaqueUuidNotASessionUrlOrCommand() {
        assertEquals(LAUNCH + token, noticeActionOf(LAUNCH + token))
        for (bad in listOf(null, "", token, "android.intent.action.MAIN", LAUNCH + "session-private",
                LAUNCH + token + "?approve=yes", LAUNCH + token + "\n", LAUNCH + token.uppercase(),
                LAUNCH + "00000000-0000-0000-0000-000000000000")) assertNull(noticeActionOf(bad))
    }

    @Test fun coldStartWaitsForLoginButRejectsFailureTimeoutAndStaleIntents() {
        assertEquals(TapStage.Wait, tapStage(false, true, 0))
        assertEquals(TapStage.Resolve, tapStage(true, false, RESTORE_WINDOW - 1))
        assertEquals(TapStage.Unavailable, tapStage(false, false, 100))
        assertEquals(TapStage.Unavailable, tapStage(true, false, RESTORE_WINDOW))
        assertEquals(TapStage.Unavailable, tapStage(false, true, RESTORE_WINDOW))
        assertFalse(noticeTag(token).contains(token))
        assertNotEquals(noticeTag(token), noticeTag("other"))
    }

    @Test fun callbackCanOnlyPromptOnceOnExplicitRequest() {
        assertEquals(NoticeGrant.Request, noticeGrant(false, runtimeMissing = true, asked = false))
        assertEquals(NoticeGrant.Settings, noticeGrant(false, runtimeMissing = true, asked = true))
        assertEquals(NoticeGrant.Settings, noticeGrant(false, runtimeMissing = false, asked = false))
        assertEquals(NoticeGrant.Enable, noticeGrant(true, runtimeMissing = false, asked = true))
    }

    @Test fun coldSameOwnerCanResolveOnceAndReplayCannotNotifyTwice() {
        assertTrue(ledger().issue(token, route, 100))
        assertFalse(ledger().issue(UUID.randomUUID().toString(), route, 101))
        assertNull(take(id = UUID.randomUUID().toString()))
        val actual = take(ledger(requireNotNull(DraftProof.cookie("private-cookie"))))
        assertEquals(route, actual?.task)
        assertEquals(NotificationKind.TaskDone, actual?.kind)
        assertNull(take())
        assertFalse(ledger().issue(UUID.randomUUID().toString(), route, 102))
        assertEquals(2, writes)
        for (word in listOf("task-private", "session-private", "private-cookie", "core.private", token, "completed")) {
            assertFalse(rows.toString().contains(word))
            assertFalse(requireNotNull(actual).title.contains(word))
        }
    }

    @Test fun sameSessionAndTaskCannotMigrateToDifferentPairingOrEndpoint() {
        assertTrue(ledger().issue(token, route, 100))
        for (wrong in listOf(ledger(other), ledger(host = "other.private"), ledger(port = 8443),
            ledger(tls = false), ledger(DraftProof.peers(ByteArray(32) { 7 }, ByteArray(32) { 8 })))) {
            assertNull(take(wrong))
        }
        assertEquals(1, writes)
        assertEquals(route, take()?.task)
    }

    @Test fun invalidationDuringStorageDoesNotCommitOrNavigate() {
        var online = true
        val vault = ledger { online }
        assertTrue(vault.issue(token, route, 100))
        onRead = { online = false }
        assertNull(take(vault))
        assertEquals(1, writes)
        assertNull(take(vault))
        assertFalse(vault.issue(UUID.randomUUID().toString(), route.copy(taskId = "different"), 120))
        assertEquals(1, writes)
    }

    @Test fun transientOwnerLossBeforeWriteCannotAuthorizeAnUnspentTicket() {
        assertTrue(ledger().issue(token, route, 100))
        var reads = 0
        val vault = ledger { ++reads != 2 }
        assertNull(take(vault))
        assertEquals(1, writes)
    }

    @Test fun revokedCategoryExpiredTicketOrBackwardsClockDoesNotOpen() {
        assertTrue(ledger().issue(token, route, 100))
        assertNull(ledger().take(token, 101) { it == NotificationKind.Failure })
        assertNull(take(at = 99))
        assertNull(take(at = 100 + TAP_LIFETIME))
        assertEquals(1, writes)
    }

    @Test fun rejectedCommitAndTamperCannotProduceARoute() {
        assertTrue(ledger().issue(token, route, 100))
        failWrite = true
        assertTrue(runCatching { take() }.isFailure)
        failWrite = false
        val id = rows.keys.single()
        rows[id] = rows.getValue(id).let { it.dropLast(1) + if (it.last() == '1') "0" else "1" }
        assertTrue(runCatching { take() }.isFailure)
        assertEquals(1, writes)
    }

    @Test fun malformedOrNonTerminalEventCannotBePersisted() {
        for (bad in listOf(route.copy(taskId = ""), route.copy(sessionId = null),
                route.copy(sessionId = " \n "), route.copy(taskId = "a".repeat(129)),
                route.copy(terminal = "waiting_approval"), route.copy(terminal = null))) {
            assertFalse(ledger().issue(token, bad, 100))
        }
        assertEquals(0, writes)
        assertTrue(ledger().issue(token, route.copy(terminal = "failed"), 100))
        assertEquals(NotificationKind.Failure, take()?.kind)
        val cancelled = route.copy(taskId = "another-task", terminal = "cancelled")
        val second = UUID.randomUUID().toString()
        assertTrue(ledger().issue(second, cancelled, 110))
        assertEquals(cancelled, take(id = second, at = 111)?.task)
    }

    @Test fun readOnlyTaskQueryCannotWidenToOtherSessionsOrLiveTasks() {
        val query = route.query()
        assertEquals("session-private", query.sessionId)
        assertEquals(50, query.limit)
        assertEquals(listOf("completed", "failed", "cancelled"), query.states)
        assertTrue(runCatching { route.copy(sessionId = null).query() }.isFailure)
        assertTrue(runCatching { route.copy(terminal = "running").query() }.isFailure)
        assertNull(TaskSelection("ordinary", null).query().states)
    }

    @Test fun detailRequiresOneExactSessionTaskAndTerminalState() {
        fun row(task: String, session: String, state: String) = TaskView.fromJson(buildJsonObject {
            put("task_id", task); put("session_id", session); put("state", state)
        })
        val match = row("task-private", "session-private", "completed")
        val wrong = listOf(row("task-private", "other", "completed"),
            row("other", "session-private", "completed"), row("task-private", "session-private", "running"),
            row("task-private", "session-private", "failed"))
        assertNull(route.findDetail(wrong))
        assertSame(match, route.findDetail(wrong + match))
        assertNull(route.findDetail(listOf(match, match)))
    }
}
