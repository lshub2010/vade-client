package vade.android.features.secondary

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import vade.ui.admin.AdminResult
import vade.ui.protocol.*
import vade.ui.data.RealSessionState
import vade.ui.pages.profile.InMemoryPreferenceBackend
import vade.ui.pages.profile.NotificationKind

class SecondaryTest {
    private val args = buildJsonObject { put("format", "plain") }
    private val params = ToolCallParams("module", "instance", "page", "read", args, "client",
        callId = "call", approvalId = "request")
    private val offer = ApprovalOffer("request", "read", args, "low", 5000L, null)

    @Test fun secondStageRequiresExactUnexpiredOffer() {
        assertTrue(approvalMatches(params, offer, 4999L))
        assertFalse(approvalMatches(params, offer, 5000L))
        assertFalse(approvalMatches(params, offer.copy(expiresAt = null), 0L))
        assertFalse(approvalMatches(params.copy(callId = null), offer, 0L))
        assertFalse(approvalMatches(params.copy(approvalId = "other"), offer, 0L))
        assertFalse(approvalMatches(params.copy(tool = "write"), offer, 0L))
        assertFalse(approvalMatches(params.copy(args = buildJsonObject {}), offer, 0L))
    }

    @Test fun onlyStagingRowsCanBePromoted() {
        assertTrue(mayPromote("staging"))
        for (status in listOf("active", "archived", "superseded", "", "future"))
            assertFalse(mayPromote(status))
    }

    @Test fun adminErrorsAreNotEmptyResultsOrLeakedExceptions() {
        fun error(result: AdminResult<Unit>) =
            runCatching { result.valueOrThrow() }.exceptionOrNull() as UserIssue
        assertTrue(error(AdminResult.Unauthorized).auth)
        assertTrue(error(AdminResult.Forbidden).readOnly)
        assertFalse(error(AdminResult.NotImplemented).retry)
        assertFalse(error(AdminResult.Failure("MEMORY_FULL", "secret")).summary.contains("secret"))
        assertFalse(issue(IllegalStateException("secret")).summary.contains("secret"))
    }

    @Test fun unknownTaskStatesNeverImplySuccess() {
        assertEquals("已完成", taskLabel("completed"))
        assertEquals("未知状态", taskLabel(null))
        assertEquals("未知状态", taskLabel("future"))
    }
    @Test fun taskHistoryContainsTerminalRowsOnly() {
        assertEquals(setOf("completed", "failed", "cancelled"), TaskFilter.History.states.toSet())
        assertTrue(TaskFilter.Live.states.none { it in TaskFilter.History.states })
        assertEquals(listOf("failed"), TaskFilter.Failed.states)
        assertEquals("1 分 1 秒", elapsedLabel(61_300))
        assertEquals("0 毫秒", elapsedLabel(-1))
    }

    @Test fun connectionStatusDoesNotMistakeReconnectForFirstPairing() {
        assertEquals("尚未连接到内核", connectionTitle(false, false, RealSessionState.Disconnected, false))
        assertEquals("连接已断开", connectionTitle(false, false, RealSessionState.Disconnected, true))
        assertTrue(connectionTitle(false, false, RealSessionState.Reconnecting(2, 200), true).contains("第 2 次"))
        assertEquals("正在连接", connectionTitle(false, false, RealSessionState.Connecting, false))
    }

    @Test fun approvalRequiresLiveMatchingRequestAndWaitsForResolved() {
        val backend = InMemoryPreferenceBackend()
        val inbox = SecondaryInbox(backend)
        val now = System.currentTimeMillis()
        val request = TurnApprovalRequiredPayload("turn", "req", "read", args, "low",
            now + 60_000, "s", null, null, null)
        inbox.receive(TurnApprovalRequired(1, false, request))
        assertEquals(1, inbox.activityCount)
        assertTrue(inbox.awaiting(request, now))
        assertFalse(inbox.awaiting(request.copy(tool = "changed"), now))
        assertFalse(inbox.awaiting(request, request.expiresAt))
        inbox.submitted["req"] = ApprovalDecision.APPROVE
        assertFalse(inbox.awaiting(request, now))
        assertTrue(inbox.approvals.containsKey("req"))
        inbox.receive(TurnApprovalResolved(2, false, TurnApprovalResolvedPayload("other", "req",
            "deny", "admin", "once", "failed", null, null, null, null)))
        assertTrue(inbox.approvals.isEmpty())
        assertTrue(inbox.submitted.isEmpty())
        assertEquals(0, inbox.activityCount)
    }

    @Test fun mutingABadgeNeverRemovesTheUnderlyingRequest() {
        val backend = InMemoryPreferenceBackend()
        val inbox = SecondaryInbox(backend)
        val deadline = System.currentTimeMillis() + 60_000
        val request = TurnApprovalRequiredPayload("turn", "req", "read", args, "low", deadline, null, null, null, null)
        inbox.receive(TurnApprovalRequired(1, false, request, "event-session"))
        assertEquals("event-session", inbox.approvals["req"]?.sessionId)
        inbox.setNotification(NotificationKind.Approval, false)
        assertEquals(0, inbox.activityCount)
        assertFalse(SecondaryInbox(backend).notificationEnabled(NotificationKind.Approval))
        assertEquals(1, inbox.approvals.size)
        inbox.setNotification(NotificationKind.Approval, true)
        assertEquals(1, inbox.activityCount)
        inbox.expire(deadline)
        assertEquals(0, inbox.activityCount)
        assertEquals(0L, remainingSeconds(deadline, deadline))
        assertEquals(1L, remainingSeconds(deadline, deadline - 1L))
        assertEquals(60L, remainingSeconds(deadline, deadline - 60_000L))
    }

    @Test fun proposalDeduplicationAndPreferenceAreIndependentOfReadState() {
        val inbox = SecondaryInbox(InMemoryPreferenceBackend())
        val proposal = SkillProposedPayload("digest", "proposal", 3, 2, "pending")
        inbox.receive(SkillProposed(1, false, proposal))
        inbox.receive(SkillProposed(2, false, proposal))
        assertEquals(1, inbox.proposalCount)
        inbox.setNotification(NotificationKind.SkillProposal, false)
        assertEquals(0, inbox.proposalCount)
        inbox.setNotification(NotificationKind.SkillProposal, true)
        assertEquals(1, inbox.proposalCount)
        inbox.readProposals()
        assertEquals(0, inbox.proposalCount)
    }

    @Test fun runHierarchyIsStableAcrossPageOrderDuplicatesAndCycles() {
        fun run(id: String, parent: String, child: String?) = SubagentRunView(
            id, parent, null, child, id, "running", 1L, null, null, null, null, 0L, null)
        val leaf = run("leaf", "child", null)
        val parent = run("parent", "session", "child")
        val tree = runTree(listOf(leaf, parent, leaf, run("x", "y", "x"), run("y", "x", "y")))
        assertEquals(listOf("parent", "leaf", "x", "y"), tree.map { it.run.runId })
        assertEquals(listOf(0, 1, 0, 1), tree.map { it.depth })
    }

    @Test fun unsupportedSchemaDoesNotExposeAnEntry() {
        val page = UiModulePage("id", "page", "none", "auto", 1, emptyList(), 0)
        assertTrue(page.supported())
        assertFalse(page.copy(version = 0).supported())
        assertFalse(page.copy(version = Int.MAX_VALUE).supported())
    }

    @Test fun missingModelCapabilitiesAreNotInterpretedAsFalse() {
        val model = ModelEntry.fromJson(buildJsonObject { put("id", "m") })
        assertEquals("", model.capabilityText())
        assertTrue(model.copy(supportsTools = false).capabilityText().contains("不支持工具"))
        assertTrue(model.copy(maxImagesPerTurn = 2).capabilityText().contains("2 张图"))
    }
}
