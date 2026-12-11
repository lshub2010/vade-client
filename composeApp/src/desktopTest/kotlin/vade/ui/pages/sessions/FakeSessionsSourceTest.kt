package vade.ui.pages.sessions

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `FakeSessionsSource`：五态迁移 + 长按菜单的整条写链。
 *
 * 假源不是「测试替身」那么简单 —— 第 3A/4A 棒起它就是会话页唯一能跑的数据源，
 * 所以它的行为就是产品行为：失败 ≠ 空 ≠ 未配对、删组不删会话、新建不伪造。
 */
class FakeSessionsSourceTest {

    private fun loaded(source: FakeSessionsSource): SessionsState.Loaded {
        runBlocking { source.refresh() }
        return assertIs(source.sessions.value)
    }

    private fun SessionGroup.ids() = sessions.map { it.id }

    // --- 状态迁移 ---------------------------------------------------------------

    @Test
    fun startsInLoading() {
        assertEquals(SessionsState.Loading, FakeSessionsSource().sessions.value)
    }

    @Test
    fun fixturesLoadIntoThreeGroupsWithNineSessions() {
        val source = FakeSessionsSource()
        val loaded = loaded(source)
        assertEquals(listOf("g-work", "g-research", DEFAULT_GROUP_ID), loaded.groups.map { it.id })
        assertEquals(listOf(4, 3, 2), loaded.groups.map { it.sessions.size })
        assertEquals(9, loaded.groups.sumOf { it.sessions.size })
        assertTrue(source.isFake)
    }

    @Test
    fun emptyScenarioIsCurrentlyIndistinguishableFromFixtures() {
        // 已知缺陷（写进 batch-results/r6-tests.md，不在本棒修生产代码）：
        // `FakeScenario.Empty` 与 `Fixtures` 共用同一分支，只看 `rows.isEmpty()`，
        // 而 `rows` 永远装着 9 条夹具 —— 所以 Empty 这档现在根本到不了 Empty。
        // 这里先钉住「它不是 Failed、也不是 Unpaired」，等修好后再改成
        // `assertEquals(SessionsState.Empty, ...)`。
        val source = FakeSessionsSource(FakeScenario.Empty)
        runBlocking { source.refresh() }
        assertIs<SessionsState.Loaded>(source.sessions.value)
    }

    @Test
    fun failedRetryableCarriesATimeoutMessage() {
        val source = FakeSessionsSource(FakeScenario.FailedRetryable)
        runBlocking { source.refresh() }
        val failed = assertIs<SessionsState.Failed>(source.sessions.value)
        assertTrue(failed.retryable)
        assertEquals(FailureKind.Read, failed.kind)
        assertTrue(failed.message.contains("TIMEOUT"))
    }

    @Test
    fun failedUnsupportedIsNotRetryable() {
        val source = FakeSessionsSource(FakeScenario.FailedUnsupported)
        runBlocking { source.refresh() }
        val failed = assertIs<SessionsState.Failed>(source.sessions.value)
        assertFalse(failed.retryable, "core 没有 session/list，重试没有意义")
        assertEquals(FailureKind.Unsupported, failed.kind)
    }

    @Test
    fun firstRunAndLostDataAreDifferentUnpairedStates() {
        val firstRun = FakeSessionsSource(FakeScenario.FirstRun)
        runBlocking { firstRun.refresh() }
        assertEquals(SessionsState.Unpaired(lostRealData = false), firstRun.sessions.value)

        val lost = FakeSessionsSource(FakeScenario.LostRealData)
        runBlocking { lost.refresh() }
        assertEquals(SessionsState.Unpaired(lostRealData = true), lost.sessions.value)
    }

    // --- 新建 -------------------------------------------------------------------

    @Test
    fun newSessionAddsADraftWithoutTouchingTheExistingRows() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.newSession() }
        val state = assertIs<SessionsState.Loaded>(source.sessions.value)

        assertEquals(10, state.groups.sumOf { it.sessions.size })
        val draft = state.groups.flatMap { it.sessions }.single { it.isDraft }
        assertEquals("local-new-1", draft.id)
        assertEquals("新会话", draft.title)
        assertEquals(DEFAULT_GROUP_ID, state.groups.last().id)
        assertEquals("local-new-1", state.groups.last().sessions.first().id, "最新行排组内最前")
    }

    @Test
    fun secondNewSessionGetsASuffixedTitle() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking {
            source.newSession()
            source.newSession()
        }
        val drafts = assertIs<SessionsState.Loaded>(source.sessions.value)
            .groups.flatMap { it.sessions }.filter { it.isDraft }
        assertEquals(listOf("新会话 2", "新会话"), drafts.map { it.title }, "组内按 updatedAt 降序，后建的在前")
    }

    @Test
    fun newSessionOnAnUnpairedSourceDoesNothingAtAll() {
        val source = FakeSessionsSource(FakeScenario.FirstRun)
        runBlocking { source.refresh() }
        runBlocking { source.newSession() }
        assertEquals(
            SessionsState.Unpaired(lostRealData = false),
            source.sessions.value,
            "没有数据源时不伪造本地会话，状态也不许被改成 Loaded",
        )
    }

    // --- 分组写动作 -------------------------------------------------------------

    @Test
    fun moveSessionReparentsExactlyOneRow() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.moveSession("s-note", "g-work") }
        val groups = assertIs<SessionsState.Loaded>(source.sessions.value).groups
        assertEquals(5, groups.first { it.id == "g-work" }.sessions.size)
        assertEquals(1, groups.first { it.isDefault }.sessions.size)
        assertEquals(9, groups.sumOf { it.sessions.size }, "移动不许复制或丢行")
    }

    @Test
    fun movingToNullReturnsTheRowToTheDefaultBucket() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.moveSession("s-audit", null) }
        val groups = assertIs<SessionsState.Loaded>(source.sessions.value).groups
        assertTrue(groups.first { it.isDefault }.ids().contains("s-audit"))
    }

    @Test
    fun movingAnUnknownSessionIsANoOp() {
        val source = FakeSessionsSource()
        loaded(source)
        val before = source.sessions.value
        runBlocking { source.moveSession("does-not-exist", "g-work") }
        assertEquals(before, source.sessions.value)
    }

    @Test
    fun renameGroupTrimsTheTitle() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.renameGroup("g-work", "  工作流  ") }
        assertEquals(
            "工作流",
            assertIs<SessionsState.Loaded>(source.sessions.value).groups[0].title,
        )
    }

    @Test
    fun renamingToBlankKeepsThePreviousTitle() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.renameGroup("g-work", "   ") }
        assertEquals("工作", assertIs<SessionsState.Loaded>(source.sessions.value).groups[0].title)
    }

    @Test
    fun iconAndColorCanBeSetAndCleared() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.setGroupIcon("g-work", "star") }
        assertEquals("star", assertIs<SessionsState.Loaded>(source.sessions.value).groups[0].iconName)

        runBlocking { source.setGroupColor("g-work", "#FF0000") }
        assertEquals("#FF0000", assertIs<SessionsState.Loaded>(source.sessions.value).groups[0].colorHex)

        runBlocking {
            source.setGroupIcon("g-work", null)
            source.setGroupColor("g-work", null)
        }
        val cleared = assertIs<SessionsState.Loaded>(source.sessions.value).groups[0]
        assertNull(cleared.iconName)
        assertNull(cleared.colorHex)
    }

    @Test
    fun unknownGroupWritesAreNoOps() {
        val source = FakeSessionsSource()
        loaded(source)
        val before = source.sessions.value
        runBlocking {
            source.renameGroup("g-gone", "x")
            source.setGroupIcon("g-gone", "x")
            source.setGroupColor("g-gone", "#000000")
        }
        assertEquals(before, source.sessions.value)
    }

    // --- 删组：只删组，不删会话 ------------------------------------------------

    @Test
    fun deletingAGroupKeepsEverySessionAndReparentsThemToUngrouped() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking { source.deleteGroup("g-work") }

        val state = assertIs<SessionsState.Loaded>(source.sessions.value)
        assertFalse(state.groups.any { it.id == "g-work" }, "组记录必须消失")
        assertEquals(9, state.groups.sumOf { it.sessions.size }, "删组不删会话：一行都不许少")
        val ungrouped = state.groups.first { it.isDefault }
        assertEquals(6, ungrouped.sessions.size, "原工作组的 4 条 + 原有 2 条")
        assertTrue(
            state.groups.flatMap { it.sessions }.all { it.groupId != "g-work" },
            "残留的 groupId 会让行指向一个不存在的组",
        )
    }

    @Test
    fun deletingTheLastNamedGroupLeavesOnlyTheDefaultBucket() {
        val source = FakeSessionsSource()
        loaded(source)
        runBlocking {
            source.deleteGroup("g-work")
            source.deleteGroup("g-research")
        }
        val state = assertIs<SessionsState.Loaded>(source.sessions.value)
        assertEquals(listOf(DEFAULT_GROUP_ID), state.groups.map { it.id })
        assertEquals(9, state.groups.single().sessions.size)
    }
}
