package vade.ui.pages.memory

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `FakeMemorySource`：四态迁移 + promote / archive / restore 三个写动作。
 *
 * 记忆页没有「删除」：删除落成「归档 + 必填理由」，历史仍可 restore。假源守的
 * 就是这条纪律（空理由不发），否则接线到真 core 时才会发现 400。
 */
class FakeMemorySourceTest {

    private fun loaded(source: FakeMemorySource, query: MemoryQuery = MemoryQuery()): MemoryState.Loaded {
        runBlocking { source.refresh(query) }
        return assertIs(source.memories.value)
    }

    private fun MemoryState.Loaded.byId(id: String): MemoryItem = items.single { it.id == id }

    @Test
    fun startsInLoading() {
        assertEquals(MemoryState.Loading, FakeMemorySource().memories.value)
    }

    @Test
    fun fixturesLoadEightItemsNewestFirst() {
        val state = loaded(FakeMemorySource())
        assertEquals(8, state.items.size)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8"), state.items.map { it.id })
        assertTrue(FakeMemorySource().isFake)
    }

    @Test
    fun refreshAppliesTheQuery() {
        val state = loaded(FakeMemorySource(), MemoryQuery(layer = MemoryLayer.Global))
        assertEquals(listOf("m1", "m4", "m6"), state.items.map { it.id })
    }

    @Test
    fun emptyScenarioIsLoadedWithZeroItems() {
        val source = FakeMemorySource(FakeMemoryScenario.Empty)
        val state = loaded(source)
        assertTrue(state.items.isEmpty(), "空也是一种答案，不是 Failed")
    }

    @Test
    fun unauthorizedScenarioCarriesTheDetail() {
        val source = FakeMemorySource(FakeMemoryScenario.Unauthorized)
        runBlocking { source.refresh(MemoryQuery()) }
        val state = assertIs<MemoryState.Unauthorized>(source.memories.value)
        assertTrue(state.detail.contains("401"))
    }

    @Test
    fun failedScenarioIsRetryable() {
        val source = FakeMemorySource(FakeMemoryScenario.FailedRetryable)
        runBlocking { source.refresh(MemoryQuery()) }
        val state = assertIs<MemoryState.Failed>(source.memories.value)
        assertTrue(state.retryable)
        assertEquals(false, state.readOnly)
    }

    @Test
    fun promoteTurnsASessionMemoryGlobal() {
        val source = FakeMemorySource()
        val before = loaded(source)
        assertEquals(MemoryLayer.Session, before.byId("m2").layer)

        // 已知缺陷（写进 batch-results/r6-tests.md）：三个写动作发射的是**旧快照**
        // （`Loaded(_state.value.items)` 而不是更新后的 `items`），所以必须重读一次
        // 才看得到新值。测试钉住的是「写已经落到源上」这个事实。
        runBlocking {
            source.promote("m2")
            source.refresh(MemoryQuery())
        }
        val after = assertIs<MemoryState.Loaded>(source.memories.value)
        assertEquals(MemoryLayer.Global, after.byId("m2").layer)
        assertEquals(MemoryStatus.Active, after.byId("m2").status, "promote 只改层级")
    }

    @Test
    fun promoteAnUnknownIdIsANoOp() {
        val source = FakeMemorySource()
        val before = loaded(source)
        runBlocking { source.promote("nope") }
        assertEquals(before, source.memories.value)
    }

    @Test
    fun archiveRequiresANonBlankReason() {
        val source = FakeMemorySource()
        loaded(source)
        val before = source.memories.value

        runBlocking { source.archive("m3", "   ") }
        assertEquals(before, source.memories.value, "空理由不发：core 侧 reason 必填")

        runBlocking { source.archive("m3", "") }
        assertEquals(before, source.memories.value)
    }

    @Test
    fun archiveMovesTheItemToArchived() {
        val source = FakeMemorySource()
        loaded(source)
        // 同 promote：写动作后要刷新一次才看到新状态（已知缺陷，见报告）。
        runBlocking {
            source.archive("m3", "内容已过期")
            source.refresh(MemoryQuery())
        }
        assertEquals(
            MemoryStatus.Archived,
            assertIs<MemoryState.Loaded>(source.memories.value).byId("m3").status,
        )
    }

    @Test
    fun restoreBringsAnArchivedItemBackToActive() {
        val source = FakeMemorySource()
        loaded(source)
        assertEquals(MemoryStatus.Archived, assertIs<MemoryState.Loaded>(source.memories.value).byId("m6").status)

        runBlocking {
            source.restore("m6")
            source.refresh(MemoryQuery())
        }
        assertEquals(
            MemoryStatus.Active,
            assertIs<MemoryState.Loaded>(source.memories.value).byId("m6").status,
        )
    }

    @Test
    fun writesOnUnknownIdsDoNothing() {
        val source = FakeMemorySource()
        loaded(source)
        val before = source.memories.value
        runBlocking {
            source.archive("ghost", "理由")
            source.restore("ghost")
        }
        assertEquals(before, source.memories.value)
    }

    @Test
    fun writesDoNotResurrectOtherItemsOrChangeTheCount() {
        val source = FakeMemorySource()
        loaded(source)
        runBlocking {
            source.promote("m2")
            source.archive("m3", "过期")
            source.restore("m6")
        }
        val state = assertIs<MemoryState.Loaded>(source.memories.value)
        assertEquals(8, state.items.size, "三个写动作都不增删条目")
        assertEquals(
            listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8"),
            state.items.map { it.id },
            "写动作不改顺序",
        )
    }
}
