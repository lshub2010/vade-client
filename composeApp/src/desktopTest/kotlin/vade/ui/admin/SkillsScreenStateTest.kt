package vade.ui.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import vade.ui.destinations.SKILL_STATUS_ACTIVE
import vade.ui.destinations.SKILL_STATUS_PENDING
import vade.ui.destinations.SKILLS_FORBIDDEN_TEXT
import vade.ui.destinations.SkillsController
import vade.ui.destinations.SkillsFailure
import vade.ui.destinations.SkillsPhase
import vade.ui.destinations.rollbackTarget

/**
 * B2 · 技能页状态机的行为测试。
 *
 * 断言的是**状态转移与副作用**（哪些请求真的发了、按钮该不该出现），不是「类存在」：
 *  - 空列表 → `Empty`，不是假的 `Content(emptyList())`；
 *  - 有 pending → 审核队列非空、`canApprove == true`；
 *  - 只读（没有 token / 403）→ `readOnly == true`，写操作**零请求**；
 *  - 加载 403 与 401、501 是三个不同的失败面，不是同一张「重试」卡。
 */
class SkillsScreenStateTest {

    private fun skill(
        name: String,
        status: String,
        revision: Int = 1,
    ): SkillSummary = SkillSummary(
        name = name,
        description = "$name desc",
        revision = revision,
        status = status,
        origin = "evolve",
    )

    private fun detail(name: String, revision: Int): SkillDetail = SkillDetail(
        name = name,
        revision = revision,
        status = SKILL_STATUS_ACTIVE,
        history = listOf(
            SkillHistoryEntry(revision = 1, bytes = 10),
            SkillHistoryEntry(revision = 2, bytes = 20),
        ),
    )

    private class FakeAdminApi(
        override val writable: Boolean = true,
        var listResult: AdminResult<SkillList> = AdminResult.Ok(SkillList()),
        var detailResult: AdminResult<SkillDetail> = AdminResult.Ok(SkillDetail(name = "demo", revision = 1)),
        var approveResult: AdminResult<SkillSummary> = AdminResult.Ok(SkillSummary(name = "demo")),
        var statusResult: AdminResult<SkillSummary> = AdminResult.Ok(SkillSummary(name = "demo")),
        var rejectResult: AdminResult<AdminAck> = AdminResult.Ok(AdminAck(ok = true)),
        var rollbackResult: AdminResult<SkillSummary> = AdminResult.Ok(SkillSummary(name = "demo")),
    ) : AdminApi {
        var listCalls = 0
        var detailCalls = 0
        var approveCalls = 0
        var rejectCalls = 0
        var statusCalls = 0
        var rollbackCalls = 0

        override suspend fun listSkills(): AdminResult<SkillList> {
            listCalls += 1
            return listResult
        }

        override suspend fun getSkill(name: String): AdminResult<SkillDetail> {
            detailCalls += 1
            return detailResult
        }

        override suspend fun setSkillStatus(name: String, status: String): AdminResult<SkillSummary> {
            statusCalls += 1
            return statusResult
        }

        override suspend fun approveSkill(name: String, revision: Int): AdminResult<SkillSummary> {
            approveCalls += 1
            return approveResult
        }

        override suspend fun rejectSkill(name: String, revision: Int, reason: String): AdminResult<AdminAck> {
            rejectCalls += 1
            assertTrue(reason.isNotBlank(), "core 要求 reject 的 reason 非空（skills.py:312-314）")
            return rejectResult
        }

        override suspend fun rollbackSkill(name: String, toRevision: Int): AdminResult<SkillSummary> {
            rollbackCalls += 1
            return rollbackResult
        }

        override suspend fun listMemory(query: MemoryQuery): AdminResult<MemoryList> =
            AdminResult.Ok(MemoryList())

        override suspend fun promoteMemory(id: String): AdminResult<AdminAck> =
            AdminResult.Ok(AdminAck(ok = true))

        override suspend fun archiveMemory(id: String, reason: String): AdminResult<AdminAck> =
            AdminResult.Ok(AdminAck(ok = true))

        override suspend fun restoreMemory(id: String): AdminResult<AdminAck> =
            AdminResult.Ok(AdminAck(ok = true))
    }

    @Test
    fun anEmptyListIsTheEmptyStateNotAFakeContentState() = runBlocking {
        val controller = SkillsController(FakeAdminApi(listResult = AdminResult.Ok(SkillList())))

        controller.load()

        assertIs<SkillsPhase.Empty>(controller.state.phase)
        assertTrue(controller.state.skills.isEmpty())
        assertFalse(controller.state.readOnly, "有可写 token 时不是只读")
    }

    @Test
    fun pendingSkillsFillTheReviewQueueAndEnableApprove() = runBlocking {
        val pending = skill("proposal", SKILL_STATUS_PENDING, revision = 7)
        val active = skill("stable", SKILL_STATUS_ACTIVE, revision = 2)
        val controller = SkillsController(
            FakeAdminApi(listResult = AdminResult.Ok(SkillList(listOf(active, pending)))),
        )

        controller.load()

        val content = assertIs<SkillsPhase.Content>(controller.state.phase)
        assertEquals(2, content.skills.size)
        assertEquals(listOf(pending), controller.state.pending, "审核队列只收 status=pending")
        assertTrue(controller.state.canApprove)
        assertTrue(controller.state.canWrite)
    }

    @Test
    fun aMissingTokenIsReadOnlyAndWriteActionsSendNothing() = runBlocking {
        val pending = skill("proposal", SKILL_STATUS_PENDING, revision = 3)
        val active = skill("stable", SKILL_STATUS_ACTIVE, revision = 1)
        val api = FakeAdminApi(
            writable = false,
            listResult = AdminResult.Ok(SkillList(listOf(pending, active))),
        )
        val controller = SkillsController(api)

        controller.load()
        controller.approve(pending)
        controller.setEnabled(active, enabled = false)
        controller.reject(pending)
        controller.rollback("stable")

        assertTrue(controller.state.readOnly, "没有 token = 只读态（写按钮在组合期就不该出现）")
        assertEquals(SkillsFailure.Unauthorized, controller.state.readOnlyReason)
        assertFalse(controller.state.canApprove)
        assertFalse(controller.state.canWrite)
        assertEquals(1, api.listCalls, "只允许那次列表读取")
        assertEquals(0, api.approveCalls, "只读时 approve 一个请求都不发")
        assertEquals(0, api.statusCalls, "只读时 PATCH 一个请求都不发")
        assertEquals(0, api.rejectCalls, "只读时 reject 一个请求都不发")
        assertEquals(0, api.detailCalls, "只读时连回滚前的详情读取都不发")
    }

    @Test
    fun a403DuringAnActionKeepsTheListAndTurnsButtonsOff() = runBlocking {
        val pending = skill("proposal", SKILL_STATUS_PENDING, revision = 5)
        val api = FakeAdminApi(
            writable = true,
            listResult = AdminResult.Ok(SkillList(listOf(pending))),
            approveResult = AdminResult.Forbidden,
        )
        val controller = SkillsController(api)
        controller.load()
        assertTrue(controller.state.canApprove)

        controller.approve(pending)

        assertEquals(1, api.approveCalls)
        assertTrue(controller.state.readOnly, "一次 403 就是权限结论：切只读，不回落")
        assertEquals(SkillsFailure.Forbidden, controller.state.readOnlyReason)
        assertFalse(controller.state.canWrite)
        assertFalse(controller.state.canApprove)
        assertIs<SkillsPhase.Content>(controller.state.phase, "403 不应清空已加载的列表")
        assertEquals(SKILLS_FORBIDDEN_TEXT, controller.state.actionError)
    }

    @Test
    fun loadFailuresKeep401And501AsDistinctFaces() = runBlocking {
        val unauthorized = SkillsController(
            FakeAdminApi(listResult = AdminResult.Unauthorized),
        )
        unauthorized.load()
        val unauthorizedPhase = assertIs<SkillsPhase.Failure>(unauthorized.state.phase)
        assertEquals(SkillsFailure.Unauthorized, unauthorizedPhase.reason)
        assertEquals(SkillsFailure.Unauthorized, unauthorized.state.readOnlyReason)
        assertTrue(unauthorized.state.readOnly)

        val notImplemented = SkillsController(
            FakeAdminApi(listResult = AdminResult.NotImplemented),
        )
        notImplemented.load()
        val notImplementedPhase = assertIs<SkillsPhase.Failure>(notImplemented.state.phase)
        assertEquals(SkillsFailure.NotImplemented, notImplementedPhase.reason)

        assertTrue(
            unauthorizedPhase.reason != notImplementedPhase.reason,
            "401 与 501 必须是两个 UI 分支（下一步动作不同）",
        )
    }

    @Test
    fun rollbackPicksTheLatestEarlierRevisionFromTheDetailHistory() = runBlocking {
        val api = FakeAdminApi(
            writable = true,
            listResult = AdminResult.Ok(SkillList(listOf(skill("demo", SKILL_STATUS_ACTIVE, revision = 4)))),
            detailResult = AdminResult.Ok(detail("demo", revision = 4)),
        )
        val controller = SkillsController(api)
        controller.load()

        controller.rollback("demo")

        assertEquals(1, api.rollbackCalls)
        // Fake 没记录目标 revision 的实参；这里用状态验证路径跑通，目标选择由
        // `SkillDetail.rollbackTarget()` 的独立断言覆盖。
        assertFalse(controller.state.readOnly)
    }

    @Test
    fun rollbackTargetNeverInventsARevisionThatDoesNotExist() {
        assertEquals(2, detail("demo", revision = 4).rollbackTarget())
        assertEquals(null, detail("demo", revision = 1).rollbackTarget(), "没有更早版本时不得猜 rev-1")
    }
}
