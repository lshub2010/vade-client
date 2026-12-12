package vade.ui.pages.capabilities

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 能力页：`capabilityGroups` 的分组规则 + 四态迁移。
 *
 * 分组顺序固定按 `CapabilityKind.entries`，空组不画标题 —— 否则每刷新一次分组就
 * 换一个位置，用户找不到东西。
 */
class CapabilitiesSourceTest {

    private fun module(id: String, kind: CapabilityKind) =
        CapabilityModule(id = id, title = id, kind = kind)

    @Test
    fun groupsFollowTheKindOrderNotTheInputOrder() {
        val modules = listOf(
            module("i", CapabilityKind.Integration),
            module("s", CapabilityKind.Skill),
            module("t", CapabilityKind.Tool),
            module("m", CapabilityKind.Model),
        )
        val groups = capabilityGroups(modules)
        assertEquals(
            listOf(CapabilityKind.Tool, CapabilityKind.Model, CapabilityKind.Skill, CapabilityKind.Integration),
            groups.map { it.kind },
        )
        assertEquals(groups.size, groups.map { it.kind }.toSet().size, "每种 kind 只出一组")
    }

    @Test
    fun emptyKindsProduceNoEmptyHeading() {
        val groups = capabilityGroups(listOf(module("t", CapabilityKind.Tool)))
        assertEquals(1, groups.size)
        assertEquals(CapabilityKind.Tool, groups.single().kind)
    }

    @Test
    fun noModulesMeansNoGroups() {
        assertTrue(capabilityGroups(emptyList()).isEmpty())
    }

    @Test
    fun modulesKeepTheirRelativeOrderInsideAGroup() {
        val groups = capabilityGroups(
            listOf(module("t1", CapabilityKind.Tool), module("t2", CapabilityKind.Tool), module("t3", CapabilityKind.Tool)),
        )
        assertEquals(listOf("t1", "t2", "t3"), groups.single().modules.map { it.id })
    }

    @Test
    fun fakeFixturesLoadSevenModulesAcrossFourKinds() {
        val source = FakeCapabilitiesSource()
        assertEquals(CapabilitiesState.Loading, source.capabilities.value)
        runBlocking { source.refresh() }
        val state = assertIs<CapabilitiesState.Loaded>(source.capabilities.value)
        assertEquals(7, state.modules.size)
        assertEquals(4, capabilityGroups(state.modules).size)
        assertTrue(source.isFake)
    }

    @Test
    fun fakeEmptyScenario() {
        val source = FakeCapabilitiesSource(FakeCapabilitiesScenario.Empty)
        runBlocking { source.refresh() }
        assertEquals(CapabilitiesState.Empty, source.capabilities.value)
    }

    @Test
    fun fakeRetryableFailure() {
        val source = FakeCapabilitiesSource(FakeCapabilitiesScenario.FailedRetryable)
        runBlocking { source.refresh() }
        val state = assertIs<CapabilitiesState.Failed>(source.capabilities.value)
        assertTrue(state.retryable)
        assertFalse(state.unsupported)
    }

    @Test
    fun fakeUnsupportedFailureIsNotRetryable() {
        val source = FakeCapabilitiesSource(FakeCapabilitiesScenario.Unsupported)
        runBlocking { source.refresh() }
        val state = assertIs<CapabilitiesState.Failed>(source.capabilities.value)
        assertFalse(state.retryable, "core 没有 ui/modules：重试永远不会好")
        assertTrue(state.unsupported)
    }

    @Test
    fun fixturesCarryUnavailableModulesWithReasons() {
        val source = FakeCapabilitiesSource()
        runBlocking { source.refresh() }
        val modules = assertIs<CapabilitiesState.Loaded>(source.capabilities.value).modules
        val unavailable = modules.filter { !it.available }
        assertEquals(2, unavailable.size)
        assertTrue(unavailable.all { it.unavailableReason.isNotBlank() }, "不可用必须给原因")
    }
}
