package vade.ui.pages.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.admin.MemoryItem as AdminMemoryItem
import vade.ui.admin.SkillSummary
import vade.ui.data.FakeSessionSource
import vade.ui.data.ModuleCatalogState
import vade.ui.data.ModuleLoadError
import vade.ui.data.VadeErrorCategory
import vade.ui.module.ModuleDeclaration
import vade.ui.module.PageDeclaration
import vade.ui.module.PageIcon
import vade.ui.pages.capabilities.CapabilitiesState
import vade.ui.pages.capabilities.CapabilityKind
import vade.ui.pages.memory.MemoryLayer
import vade.ui.pages.memory.MemoryQuery
import vade.ui.pages.memory.MemoryStatus
import vade.ui.pages.skills.SkillStatus
import vade.ui.pages.skills.SkillsState

/**
 * 第 8 棒 · 五个真源的**映射层**（纯函数，不碰 socket / HTTP / 组合）。
 *
 * 为什么这些断言值得写：映射表是本棒唯一「看一眼觉得对、其实会错」的地方 ——
 * `available = false` 压过 `status = active`、未知状态不能画成「已生效」、清单为空不是
 * 失败、`q` 的空串不是「不筛选」……每一条都直接决定页面上显示什么。
 *
 * 真连接（connect / RPC / 管理面 HTTP）不在本文件里：那需要一条真 core 或一台
 * MockEngine，属于 E2E 那一层。
 */
class RealSourcesMappingTest {

    // ------------------------------------------------------------------ 能力页

    @Test
    fun moduleDeclarationProjectsEveryFieldAndOfflineReason() {
        val declaration = ModuleDeclaration(
            moduleId = "mod.notes",
            instanceId = "inst-7",
            moduleTitle = "笔记服务",
            online = false,
            moduleVersion = null,
            pages = listOf(page("notes.list"), page("notes.detail")),
        )
        val module = declaration.toCapabilityModule()
        assertEquals("inst-7", module.id, "有 instance_id 时用它做稳定 id（一个模块可有多个实例）")
        assertEquals("笔记服务", module.title)
        assertEquals(CapabilityKind.Integration, module.kind)
        assertEquals("", module.version, "core 没报版本 → 空串，不编一个")
        assertFalse(module.available)
        assertEquals(OFFLINE_REASON, module.unavailableReason)
        assertEquals(2, module.pageCount)
        assertEquals("", module.description, "清单里没有说明字段 → 不编说明")
        assertTrue(module.permissions.isEmpty(), "清单里没有权限字段 → 不编权限")
    }

    @Test
    fun moduleDeclarationFallsBackToModuleIdWhenInstanceIsBlank() {
        val module = ModuleDeclaration(
            moduleId = "mod.solo",
            instanceId = "  ",
            moduleTitle = "单实例",
            online = true,
            moduleVersion = "1.2.3",
            pages = emptyList(),
        ).toCapabilityModule()
        assertEquals("mod.solo", module.id)
        assertEquals("1.2.3", module.version)
        assertTrue(module.available)
        assertEquals("", module.unavailableReason)
    }

    @Test
    fun readyWithNoModulesIsEmptyNotFailed() {
        val state = ModuleCatalogState.Ready(revision = 9, declarations = emptyList()).toCapabilitiesState()
        assertEquals(CapabilitiesState.Empty, state, "core 明说 0 个模块 = 空，不是失败")
    }

    @Test
    fun readyWithModulesIsLoaded() {
        val state = ModuleCatalogState.Ready(
            revision = 2,
            declarations = listOf(declaration("mod.a", "inst-a")),
        ).toCapabilitiesState()
        val loaded = assertIs<CapabilitiesState.Loaded>(state)
        assertEquals(1, loaded.modules.size)
    }

    @Test
    fun capabilityMissingStaysUnsupportedAndNotRetryable() {
        // core 没注册 ui/modules：-32601 / NOT_FOUND + unknown method 走同一条降级。
        val error = ModuleLoadError(
            category = VadeErrorCategory.Fatal,
            code = "NOT_FOUND",
            detail = "unknown method 'ui/modules'",
            capabilityMissing = true,
        )
        val failed = assertIs<CapabilitiesState.Failed>(capabilitiesFailureOf(error))
        assertTrue(failed.unsupported, "「不支持」必须与「出错」分开画")
        assertFalse(failed.retryable, "core 升级前重试永远成功不了")
    }

    @Test
    fun retryableModuleErrorKeepsRetryableFlag() {
        val failed = assertIs<CapabilitiesState.Failed>(
            capabilitiesFailureOf(
                ModuleLoadError(
                    category = VadeErrorCategory.Retryable,
                    code = "TIMEOUT",
                    detail = "no reply",
                ),
            ),
        )
        assertTrue(failed.retryable)
        assertFalse(failed.unsupported)
    }

    // ------------------------------------------------------------------ 技能页

    @Test
    fun skillStatusFollowsCoreVocabulary() {
        assertEquals(SkillStatus.Enabled, summary(status = "active").toEntry().status)
        assertEquals(SkillStatus.Disabled, summary(status = "disabled").toEntry().status)
        assertEquals(SkillStatus.Pending, summary(status = "pending").toEntry().status)
        assertEquals(SkillStatus.Unavailable, summary(status = "stale").toEntry().status)
        assertEquals(SkillStatus.Unavailable, summary(status = "unavailable").toEntry().status)
    }

    @Test
    fun unavailableFlagBeatsActiveStatus() {
        // core 会同时给；但只要 available=false，「不可用」就比「已启用」真。
        val entry = summary(status = "active", available = false, reason = "缺 Playwright").toEntry()
        assertEquals(SkillStatus.Unavailable, entry.status)
        assertEquals("缺 Playwright", entry.unavailableReason)
    }

    @Test
    fun unknownSkillStatusIsNeverDrawnAsEnabled() {
        val entry = summary(status = "rebooting").toEntry()
        assertEquals(SkillStatus.Unavailable, entry.status, "不认识的状态绝不能画成「已启用」")
        assertTrue(
            entry.unavailableReason.contains("rebooting"),
            "原因里要保留 core 的原词，用户才能核对：${entry.unavailableReason}",
        )
    }

    @Test
    fun skillEntryUsesNameAsTitleAndKeepsRevisionAndOrigin() {
        val entry = summary(status = "active", revision = 12, origin = "derived").toEntry()
        assertEquals("pdf-extract", entry.id)
        assertEquals("pdf-extract", entry.title, "core 没有显示名字段：名称就是标题")
        assertEquals(12, entry.revision)
        assertEquals("derived", entry.origin)
    }

    // ------------------------------------------------------------------ 记忆页

    @Test
    fun memoryRowProjectsLayerStatusAndTags() {
        val item = AdminMemoryItem(
            id = "m-1",
            text = "结论先写",
            layer = "global",
            namespace = "prefs",
            status = "archived",
            created_at = 0L,
            tags = listOf("风格"),
        ).toUiItem(nowMs = 1_700_000_000_000L)
        assertEquals(MemoryLayer.Global, item.layer)
        assertEquals(MemoryStatus.Archived, item.status)
        assertEquals(0L, item.createdAt)
        assertEquals("时间未知", item.createdAtLabel, "没有时间戳就说不知道，不编 1970")
        assertEquals("prefs", item.namespace)
        assertEquals(listOf("风格"), item.tags)
    }

    @Test
    fun unknownMemoryStatusFallsBackToStaging() {
        assertEquals(MemoryStatus.Staging, memoryStatusOf("brand-new"))
        assertEquals(MemoryStatus.Active, memoryStatusOf("active"))
        assertEquals(MemoryStatus.Superseded, memoryStatusOf("superseded"))
    }

    @Test
    fun memoryQueryOnlyCarriesTheDimensionsThatAreSet() {
        val all = MemoryQuery().toAdminQuery()
        assertNull(all.q)
        assertNull(all.layer)
        assertNull(all.status)

        val filtered = MemoryQuery(text = "  游标  ", layer = MemoryLayer.Global, status = MemoryStatus.Active)
            .toAdminQuery()
        assertEquals("游标", filtered.q, "两端空白要剪掉，但空串不能变成「筛选空串」")
        assertEquals("global", filtered.layer)
        assertEquals("active", filtered.status)

        assertNull(MemoryQuery(text = "   ").toAdminQuery().q, "全空白 = 不筛文字")
    }

    // ------------------------------------------------------------------ 活动页

    @Test
    fun durationLabelFormatsAndNeverInventsZero() {
        assertEquals("", durationLabel(0L, running = false))
        assertEquals("耗时 51 秒", durationLabel(51_000L, running = false))
        assertEquals("耗时 3 分 12 秒", durationLabel(192_000L, running = false))
        assertEquals("耗时 2 分", durationLabel(120_000L, running = false))
        assertEquals("已运行 5 秒", durationLabel(5_000L, running = true))
    }

    // ------------------------------------------------------------------ 装配

    @Test
    fun fakeSourceIsNotWrappedIntoRealSources() {
        assertNull(RealSources.of(FakeSessionSource()), "夹具源不是真源：必须返回 null，页面继续走假数据路径")
    }

    @Test
    fun skillsStateUnauthorizedKeepsDetail() {
        // 401 与「空列表」是两个世界：页面按 Unauthorized 给「去绑定」，不是「重试」。
        val state = SkillsState.Unauthorized(detail = UNAUTHORIZED_DETAIL)
        assertTrue(state.detail.contains("401"))
    }

    private fun summary(
        status: String,
        available: Boolean = true,
        reason: String = "",
        revision: Int = 1,
        origin: String = "manual",
    ): SkillSummary = SkillSummary(
        name = "pdf-extract",
        description = "抽取 PDF",
        revision = revision,
        status = status,
        origin = origin,
        available = available,
        unavailable_reason = reason,
    )

    private fun declaration(moduleId: String, instanceId: String): ModuleDeclaration = ModuleDeclaration(
        moduleId = moduleId,
        instanceId = instanceId,
        moduleTitle = moduleId,
        online = true,
        moduleVersion = "1.0.0",
        pages = emptyList(),
    )

    private fun page(id: String): PageDeclaration = PageDeclaration(
        pageId = id,
        title = id,
        icon = PageIcon.List,
        version = 1,
        requiresSession = false,
    )
}
