package vade.ui.pages.activity

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 活动页的数据缝：`ActivityState.counts()` 与三态迁移。
 *
 * 汇总药丸只数「五态各几条」，空表时五个键都必须在（页面画 0 而不是缺键崩溃）。
 */
class ActivitySourceTest {

    private fun entry(id: String, status: ActivityStatus) =
        ActivityEntry(id = id, title = id, status = status)

    @Test
    fun countsCoverAllFiveStatusesEvenWhenAbsent() {
        val state = ActivityState.Loaded(listOf(entry("a", ActivityStatus.Running)))
        val counts = state.counts()
        assertEquals(ActivityStatus.entries.toSet(), counts.keys)
        assertEquals(1, counts[ActivityStatus.Running])
        assertEquals(0, counts[ActivityStatus.Queued])
        assertEquals(0, counts[ActivityStatus.Completed])
        assertEquals(0, counts[ActivityStatus.Failed])
        assertEquals(0, counts[ActivityStatus.Cancelled])
    }

    @Test
    fun countsForEveryState() {
        val entries = listOf(
            entry("r", ActivityStatus.Running),
            entry("c1", ActivityStatus.Completed),
            entry("c2", ActivityStatus.Completed),
            entry("f", ActivityStatus.Failed),
            entry("q", ActivityStatus.Queued),
            entry("x", ActivityStatus.Cancelled),
        )
        val counts = ActivityState.Loaded(entries).counts()
        assertEquals(1, counts[ActivityStatus.Running])
        assertEquals(2, counts[ActivityStatus.Completed])
        assertEquals(1, counts[ActivityStatus.Failed])
        assertEquals(1, counts[ActivityStatus.Queued])
        assertEquals(1, counts[ActivityStatus.Cancelled])
    }

    @Test
    fun nonLoadedStatesCountZeroNotCrash() {
        for (state in listOf(ActivityState.Loading, ActivityState.Empty, ActivityState.Failed("x", true))) {
            val counts = state.counts()
            assertEquals(5, counts.size)
            assertTrue(counts.values.all { it == 0 })
        }
    }

    @Test
    fun fakeFixturesLoadFiveEntries() {
        val source = FakeActivitySource()
        assertEquals(ActivityState.Loading, source.activities.value)
        runBlocking { source.refresh() }
        val state = assertIs<ActivityState.Loaded>(source.activities.value)
        assertEquals(5, state.entries.size)
        assertTrue(source.isFake)
    }

    @Test
    fun fakeEmptyAndFailureScenarios() {
        val empty = FakeActivitySource(FakeActivityScenario.Empty)
        runBlocking { empty.refresh() }
        assertEquals(ActivityState.Empty, empty.activities.value)

        val failed = FakeActivitySource(FakeActivityScenario.FailedRetryable)
        runBlocking { failed.refresh() }
        val state = assertIs<ActivityState.Failed>(failed.activities.value)
        assertTrue(state.retryable)
    }

    @Test
    fun failedMessageCarriesTheAttemptNumber() {
        val source = FakeActivitySource(FakeActivityScenario.FailedRetryable)
        runBlocking {
            source.refresh()
            source.refresh()
        }
        val state = assertIs<ActivityState.Failed>(source.activities.value)
        assertTrue(state.message.contains("第 2 次读取"), "重试次数要能让用户看见：${state.message}")
    }
}
