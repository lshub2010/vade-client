package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vade.ui.destinations.MEMORY_ARCHIVE_REASON_REQUIRED_TEXT
import vade.ui.destinations.MEMORY_LAYER_GLOBAL
import vade.ui.destinations.MEMORY_LAYER_SESSION
import vade.ui.destinations.MEMORY_STATUS_ACTIVE
import vade.ui.destinations.MEMORY_STATUS_ARCHIVED
import vade.ui.destinations.MEMORY_STATUS_STAGING
import vade.ui.destinations.MEMORY_STATUS_SUPERSEDED
import vade.ui.destinations.MemoryController
import vade.ui.destinations.MemoryFailure
import vade.ui.destinations.MemoryPhase
import vade.ui.destinations.canArchiveMemory
import vade.ui.destinations.canPromoteMemory
import vade.ui.destinations.canRestoreMemory
import vade.ui.destinations.memoryTimeLabel

/**
 * B3 · 记忆页状态机的行为测试。
 *
 * 断言的是**状态转移与副作用**（哪些请求真的发了、发了什么 body），不是「类存在」：
 *  - 空列表 → `Empty`，不是 `Content(emptyList())`；
 *  - 筛选真的进 `MemoryQuery`（layer/status）；
 *  - archive 的 reason 进请求体；空白 reason **零请求**（core 对空 reason 一律 400）；
 *  - 4 种 status × 3 种操作 = 12 条可用性矩阵；
 *  - 只读（没有 token / 403）→ 三个写操作零请求；
 *  - 加载 401 / 403 / 501 是三个不同的失败面。
 *
 * 最后一组用 `MockEngine` 直接看线缆：`POST …/archive` 的 JSON body 必须含 `reason`。
 */
class MemoryScreenStateTest {

    private fun item(
        id: String,
        layer: String = MEMORY_LAYER_SESSION,
        status: String = MEMORY_STATUS_ACTIVE,
        text: String = "memory $id",
    ): MemoryItem = MemoryItem(
        id = id,
        text = text,
        layer = layer,
        namespace = "default",
        status = status,
        created_at = 1_700_000_000L,
        tags = listOf("tag-a"),
    )

    private class FakeAdminApi(
        override val writable: Boolean = true,
        var listResult: AdminResult<MemoryList> = AdminResult.Ok(MemoryList()),
        var promoteResult: AdminResult<AdminAck> = AdminResult.Ok(AdminAck(ok = true)),
        var archiveResult: AdminResult<AdminAck> = AdminResult.Ok(AdminAck(ok = true)),
        var restoreResult: AdminResult<AdminAck> = AdminResult.Ok(AdminAck(ok = true)),
    ) : AdminApi {
        var listCalls = 0
        var promoteCalls = 0
        var archiveCalls = 0
        var restoreCalls = 0
        var lastQuery: MemoryQuery? = null
        var lastArchiveId: String? = null
        var lastArchiveReason: String? = null

        override suspend fun listSkills(): AdminResult<SkillList> = AdminResult.Ok(SkillList())
        override suspend fun getSkill(name: String): AdminResult<SkillDetail> =
            AdminResult.Ok(SkillDetail(name = name))
        override suspend fun setSkillStatus(name: String, status: String): AdminResult<SkillSummary> =
            AdminResult.Ok(SkillSummary(name = name))
        override suspend fun approveSkill(name: String, revision: Int): AdminResult<SkillSummary> =
            AdminResult.Ok(SkillSummary(name = name))
        override suspend fun rejectSkill(name: String, revision: Int, reason: String): AdminResult<AdminAck> =
            AdminResult.Ok(AdminAck(ok = true))
        override suspend fun rollbackSkill(name: String, toRevision: Int): AdminResult<SkillSummary> =
            AdminResult.Ok(SkillSummary(name = name))

        override suspend fun listMemory(query: MemoryQuery): AdminResult<MemoryList> {
            listCalls += 1
            lastQuery = query
            return listResult
        }

        override suspend fun promoteMemory(id: String): AdminResult<AdminAck> {
            promoteCalls += 1
            return promoteResult
        }

        override suspend fun archiveMemory(id: String, reason: String): AdminResult<AdminAck> {
            archiveCalls += 1
            lastArchiveId = id
            lastArchiveReason = reason
            return archiveResult
        }

        override suspend fun restoreMemory(id: String): AdminResult<AdminAck> {
            restoreCalls += 1
            return restoreResult
        }
    }

    @Test
    fun anEmptyListIsTheEmptyStateNotAFakeContentState() = runBlocking {
        val controller = MemoryController(FakeAdminApi(listResult = AdminResult.Ok(MemoryList())))

        controller.load()

        assertIs<MemoryPhase.Empty>(controller.state.phase)
        assertTrue(controller.state.items.isEmpty())
        assertFalse(controller.state.readOnly, "有可写 token 时不是只读")
    }

    @Test
    fun aNonEmptyListRendersAsContentWithTheParsedItems() = runBlocking {
        val a = item("mem-a", status = MEMORY_STATUS_ACTIVE)
        val b = item("mem-b", layer = MEMORY_LAYER_GLOBAL, status = MEMORY_STATUS_STAGING)
        val controller = MemoryController(
            FakeAdminApi(listResult = AdminResult.Ok(MemoryList(items = listOf(a, b)))),
        )

        controller.load()

        val content = assertIs<MemoryPhase.Content>(controller.state.phase)
        assertEquals(listOf(a, b), content.items)
        assertEquals(2, controller.state.items.size)
        assertTrue(controller.state.canWrite)
    }

    @Test
    fun theArchiveReasonReachesTheApiNotAnEmptyBody() = runBlocking {
        val target = item("mem-1", status = MEMORY_STATUS_ACTIVE)
        val api = FakeAdminApi(listResult = AdminResult.Ok(MemoryList(items = listOf(target))))
        val controller = MemoryController(api)
        controller.load()

        controller.archive(target, "  过期会话摘要  ")

        assertEquals(1, api.archiveCalls)
        assertEquals("mem-1", api.lastArchiveId)
        assertEquals("过期会话摘要", api.lastArchiveReason, "reason 必须 trim 后进 body")
        assertNull(controller.state.archiveTargetId, "成功后关闭理由输入框")
    }

    @Test
    fun anArchiveWithoutAReasonSendsNothingAtAll() = runBlocking {
        val target = item("mem-2", status = MEMORY_STATUS_ACTIVE)
        val api = FakeAdminApi(listResult = AdminResult.Ok(MemoryList(items = listOf(target))))
        val controller = MemoryController(api)
        controller.load()

        controller.archive(target, "   ")
        assertEquals(0, api.archiveCalls, "空白 reason 不许发请求（core 会 400，绝不发 {}）")
        assertEquals(MEMORY_ARCHIVE_REASON_REQUIRED_TEXT, controller.state.actionError)

        controller.beginArchive(target)
        assertEquals("mem-2", controller.state.archiveTargetId)
        controller.updateArchiveReason("   ")
        controller.confirmArchive()
        assertEquals(0, api.archiveCalls, "确认归档时空白的输入框同样零请求")
    }

    /**
     * 操作可用性矩阵：4 种 status × 3 种操作（以 layer=session 为准），
     * 另外补 global 两行证明 promote 的 layer 限制。
     */
    @Test
    fun theOperationMatrixIsExactlyTheContract() {
        val staging = item("s", status = MEMORY_STATUS_STAGING)
        val active = item("a", status = MEMORY_STATUS_ACTIVE)
        val archived = item("x", status = MEMORY_STATUS_ARCHIVED)
        val superseded = item("p", status = MEMORY_STATUS_SUPERSEDED)

        // staging
        assertTrue(canPromoteMemory(staging), "staging + session 可晋升")
        assertTrue(canArchiveMemory(staging), "staging 可归档")
        assertFalse(canRestoreMemory(staging), "staging 不可恢复")

        // active
        assertTrue(canPromoteMemory(active), "active + session 可晋升")
        assertTrue(canArchiveMemory(active), "active 可归档")
        assertFalse(canRestoreMemory(active), "active 不可恢复")

        // archived
        assertFalse(canPromoteMemory(archived), "archived 不可晋升")
        assertFalse(canArchiveMemory(archived), "archived 不可再归档")
        assertTrue(canRestoreMemory(archived), "archived 可恢复")

        // superseded
        assertFalse(canPromoteMemory(superseded), "superseded 不可晋升")
        assertFalse(canArchiveMemory(superseded), "superseded 不可归档")
        assertFalse(canRestoreMemory(superseded), "superseded 不可恢复")

        // promote 的 layer 限制：global 已全局，不画「晋升」。
        assertFalse(canPromoteMemory(item("g1", MEMORY_LAYER_GLOBAL, MEMORY_STATUS_STAGING)))
        assertFalse(canPromoteMemory(item("g2", MEMORY_LAYER_GLOBAL, MEMORY_STATUS_ACTIVE)))
        assertTrue(canArchiveMemory(item("g3", MEMORY_LAYER_GLOBAL, MEMORY_STATUS_ACTIVE)))
    }

    @Test
    fun disallowedOperationsDoNotEvenCallTheApi() = runBlocking {
        val api = FakeAdminApi(
            listResult = AdminResult.Ok(
                MemoryList(
                    listOf(
                        item("st", MEMORY_LAYER_SESSION, MEMORY_STATUS_STAGING),
                        item("ac", MEMORY_LAYER_SESSION, MEMORY_STATUS_ACTIVE),
                        item("ar", MEMORY_LAYER_SESSION, MEMORY_STATUS_ARCHIVED),
                        item("su", MEMORY_LAYER_SESSION, MEMORY_STATUS_SUPERSEDED),
                    ),
                ),
            ),
        )
        val controller = MemoryController(api)
        controller.load()

        // archived / superseded 的 promote 与 archive 一个请求都不发。
        controller.promote(item("ar", status = MEMORY_STATUS_ARCHIVED))
        controller.archive(item("ar", status = MEMORY_STATUS_ARCHIVED), "try")
        controller.promote(item("su", status = MEMORY_STATUS_SUPERSEDED))
        controller.archive(item("su", status = MEMORY_STATUS_SUPERSEDED), "try")
        controller.restore(item("ac", status = MEMORY_STATUS_ACTIVE))
        // global 层不可晋升。
        controller.promote(item("gl", MEMORY_LAYER_GLOBAL, MEMORY_STATUS_ACTIVE))

        assertEquals(0, api.promoteCalls)
        assertEquals(0, api.archiveCalls)
        assertEquals(0, api.restoreCalls)
    }

    @Test
    fun aMissingTokenIsReadOnlyAndAllWritesSendNothing() = runBlocking {
        val active = item("mem-a", status = MEMORY_STATUS_ACTIVE)
        val archived = item("mem-b", status = MEMORY_STATUS_ARCHIVED)
        val api = FakeAdminApi(
            writable = false,
            listResult = AdminResult.Ok(MemoryList(items = listOf(active, archived))),
        )
        val controller = MemoryController(api)

        controller.load()
        controller.promote(active)
        controller.archive(active, "理由")
        controller.beginArchive(active)
        controller.confirmArchive()
        controller.restore(archived)

        assertTrue(controller.state.readOnly, "没有 token = 只读态（写按钮在组合期就不该出现）")
        assertEquals(MemoryFailure.Unauthorized, controller.state.readOnlyReason)
        assertFalse(controller.state.canWrite)
        assertEquals(1, api.listCalls, "只允许那次列表读取")
        assertEquals(0, api.promoteCalls, "只读时 promote 零请求")
        assertEquals(0, api.archiveCalls, "只读时 archive 零请求")
        assertEquals(0, api.restoreCalls, "只读时 restore 零请求")
    }

    @Test
    fun filtersReallyGoIntoTheQuery() = runBlocking {
        val api = FakeAdminApi(listResult = AdminResult.Ok(MemoryList()))
        val controller = MemoryController(api)
        controller.load()
        assertEquals(MemoryQuery(layer = null, status = null), api.lastQuery)

        controller.setLayerFilter(MEMORY_LAYER_GLOBAL)
        assertEquals(MEMORY_LAYER_GLOBAL, api.lastQuery?.layer)
        assertNull(api.lastQuery?.status, "没设置过的筛选项必须是 null，不是空串")

        controller.setStatusFilter(MEMORY_STATUS_ARCHIVED)
        assertEquals(MEMORY_LAYER_GLOBAL, api.lastQuery?.layer)
        assertEquals(MEMORY_STATUS_ARCHIVED, api.lastQuery?.status)

        controller.setLayerFilter(null)
        assertNull(api.lastQuery?.layer, "「全部」= 真正不带这个参数")
    }

    @Test
    fun loadFailuresKeep401And403And501AsDistinctFaces() = runBlocking {
        val unauthorized = MemoryController(FakeAdminApi(listResult = AdminResult.Unauthorized))
        unauthorized.load()
        val uPhase = assertIs<MemoryPhase.Failure>(unauthorized.state.phase)
        assertEquals(MemoryFailure.Unauthorized, uPhase.reason)
        assertEquals(MemoryFailure.Unauthorized, unauthorized.state.readOnlyReason)
        assertTrue(unauthorized.state.readOnly)

        val forbidden = MemoryController(FakeAdminApi(listResult = AdminResult.Forbidden))
        forbidden.load()
        val fPhase = assertIs<MemoryPhase.Failure>(forbidden.state.phase)
        assertEquals(MemoryFailure.Forbidden, fPhase.reason)
        assertTrue(forbidden.state.readOnly)
        assertEquals(MemoryFailure.Forbidden, forbidden.state.readOnlyReason)

        val notImplemented = MemoryController(FakeAdminApi(listResult = AdminResult.NotImplemented))
        notImplemented.load()
        val nPhase = assertIs<MemoryPhase.Failure>(notImplemented.state.phase)
        assertEquals(MemoryFailure.NotImplemented, nPhase.reason)
        assertFalse(notImplemented.state.readOnly, "501 不是权限结论，不该锁成只读")

        assertEquals(3, setOf(uPhase.reason, fPhase.reason, nPhase.reason).size, "三种失败必须是三个分支")
    }

    @Test
    fun a403DuringAnActionKeepsTheListAndTurnsButtonsOff() = runBlocking {
        val active = item("mem-a", status = MEMORY_STATUS_ACTIVE)
        val api = FakeAdminApi(
            listResult = AdminResult.Ok(MemoryList(items = listOf(active))),
            promoteResult = AdminResult.Forbidden,
        )
        val controller = MemoryController(api)
        controller.load()
        assertTrue(controller.state.canWrite)

        controller.promote(active)

        assertEquals(1, api.promoteCalls)
        assertTrue(controller.state.readOnly, "一次 403 就是权限结论：切只读，不回落")
        assertEquals(MemoryFailure.Forbidden, controller.state.readOnlyReason)
        assertIs<MemoryPhase.Content>(controller.state.phase, "403 不应清空已加载的列表")
        // `assertIs` 返回 T（不是 Unit），会让 `runBlocking` 推断出非 void 返回值，
        // JUnit4 会以 "should be void" 拒绝整个测试类。显式收尾成 Unit。
        Unit
    }

    @Test
    fun theArchiveWireBodyCarriesTheReasonAsJson() = runBlocking {
        val seenPaths = mutableListOf<String>()
        var seenBody = ""
        val engine = MockEngine { request ->
            seenPaths += request.url.encodedPath
            seenBody = (request.body as? TextContent)?.text.orEmpty()
            respond(
                content = """{"ok":true}""",
                status = HttpStatusCode.OK,
                headers = io.ktor.http.Headers.build {
                    append(HttpHeaders.ContentType, "application/json")
                },
            )
        }
        val client = AdminClient(
            baseUrl = "https://127.0.0.1:8444",
            tokenProvider = { "acc_test_memory" },
            http = HttpClient(engine),
        )
        val api = HttpAdminApi(client)

        val result = api.archiveMemory("mem-1", "过期摘要")

        assertIs<AdminResult.Ok<AdminAck>>(result)
        assertEquals(listOf("/admin/api/memory/mem-1/archive"), seenPaths)
        val obj = AdminJson.parseToJsonElement(seenBody).jsonObject
        assertNotNull(obj["reason"], "archive 必须带 reason，不能发 {}")
        assertEquals("过期摘要", obj["reason"]?.jsonPrimitive?.content)
    }

    @Test
    fun memoryTimeLabelNeverInvents1970ForMissingTimestamps() {
        assertEquals("时间未知", memoryTimeLabel(0))
        assertEquals("2023-11-14 22:13", memoryTimeLabel(1_700_000_000L))
        assertEquals("2023-11-14 22:13", memoryTimeLabel(1_700_000_000_000L), "毫秒级也认")
    }
}
