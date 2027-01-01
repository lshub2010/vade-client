package vade.ui.admin

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * B1 · 管理面 API 的窄口。页面只认这个接口，不认 [AdminClient]，于是测试可以注入一个
 * 行为固定的假实现（`SkillsScreenStateTest` 就是这么做的），不需要起 socket。
 *
 * 旧 previewSkill 仍只预检文本。只有固定签名设备的 skillInstall 可接受明确确认的待审提交。
 *
 * 所有方法都返回 [AdminResult]：401/403/501 是**状态**，不是异常；页面必须能分别渲染。
 */
interface AdminApi {

    /** 当前有没有可写凭据。`false` = 只读/未授权，页面必须在组合期就不渲染写按钮。 */
    val writable: Boolean

    /** Do not forward via dynamic routes. Invite actions bind to a single native owner. */
    val moduleInvites: ModuleInviteAccess? get() = null
    val localModules: LocalModuleAccess? get() = null
    val nodeAccess: NodeAccess? get() = null
    val skillInstall: SkillInstallAccess? get() = null
    val managementDevices: ManagementDeviceAccess? get() = null
    val memoryInspection: MemoryInspection? get() = null
    val policyAccess: PolicyAccess? get() = null

    // ---- 技能 ----

    /** `GET /admin/api/skills` — 列表（含 `pending`，见 `skills.py:206-208`）。 */
    suspend fun listSkills(): AdminResult<SkillList>

    /** Only a specific bound owner, never a dynamically routed chat adapter, can accept a document. */
    val skillPreviewTarget: String? get() = null

    /** Core POSTs require write authorization even for this non-installing preview. */
    suspend fun previewSkill(content: String): AdminResult<SkillPreview> = AdminResult.NotImplemented

    /** `GET /admin/api/skills/{name}` — 详情（含后端算好的 pending diff 与 history）。 */
    suspend fun getSkill(name: String): AdminResult<SkillDetail>

    /** `PATCH /admin/api/skills/{name}`，body `{"status": "active"|"disabled"}`。 */
    suspend fun setSkillStatus(name: String, status: String): AdminResult<SkillSummary>

    /** `POST /admin/api/skills/{name}/approve`，body `{"revision": <pending revision>}`。 */
    suspend fun approveSkill(name: String, revision: Int): AdminResult<SkillSummary>

    /** `POST /admin/api/skills/{name}/reject`，body `{"revision", "reason"}`。 */
    suspend fun rejectSkill(name: String, revision: Int, reason: String): AdminResult<AdminAck>

    /** `POST /admin/api/skills/{name}/rollback`，body `{"to_revision": <history revision>}`。 */
    suspend fun rollbackSkill(name: String, toRevision: Int): AdminResult<SkillSummary>

    // ---- 记忆（core `memory.py:277-286`；本棒只接线，不做页面） ----

    /** `GET /admin/api/memory`，返回 `{"items", "next_cursor"}`。 */
    suspend fun listMemory(query: MemoryQuery = MemoryQuery()): AdminResult<MemoryList>

    /** `POST /admin/api/memory/{id}/promote`。 */
    suspend fun promoteMemory(id: String): AdminResult<AdminAck>

    /** `POST /admin/api/memory/{id}/archive`，body `{"reason"}`（core 限 300 字符）。 */
    suspend fun archiveMemory(id: String, reason: String): AdminResult<AdminAck>

    /** `POST /admin/api/memory/{id}/restore`。 */
    suspend fun restoreMemory(id: String): AdminResult<AdminAck>
}

/**
 * [AdminApi] 的 HTTP 实现：每条方法只是「路径 + 哪个 DTO serializer」的映射，不解析
 * 业务语义。字段名与 core 的对齐证据在 `AdminModels.kt` 的 KDoc 里（逐条给了行号）。
 */
class HttpAdminApi(private val client: AdminClient) : AdminApi {

    override val writable: Boolean get() = client.hasToken
    override val moduleInvites: ModuleInviteAccess? get() = client.moduleInvites
    override val localModules: LocalModuleAccess? get() = client.localModules
    override val nodeAccess: NodeAccess? get() = client.nodeAccess
    override val skillInstall: SkillInstallAccess? get() = client.skillInstall
    override val managementDevices: ManagementDeviceAccess? get() = client.managementDevices
    override val memoryInspection: MemoryInspection? get() = client.memoryInspection
    override val policyAccess: PolicyAccess? get() = client.policyAccess

    override suspend fun listSkills(): AdminResult<SkillList> =
        client.get("/admin/api/skills", SkillList.wireSerializer)

    override val skillPreviewTarget: String? get() = client.previewTarget()

    override suspend fun previewSkill(content: String): AdminResult<SkillPreview> =
        client.previewSkillText(content)

    override suspend fun getSkill(name: String): AdminResult<SkillDetail> =
        client.get("/admin/api/skills/${name.pathPart()}", SkillDetail.wireSerializer)

    override suspend fun setSkillStatus(name: String, status: String): AdminResult<SkillSummary> =
        client.send(
            HttpMethod.Patch,
            "/admin/api/skills/${name.pathPart()}",
            SkillSummary.wireSerializer,
            buildJsonObject { put("status", status) },
        )

    override suspend fun approveSkill(name: String, revision: Int): AdminResult<SkillSummary> =
        client.send(
            HttpMethod.Post,
            "/admin/api/skills/${name.pathPart()}/approve",
            SkillSummary.wireSerializer,
            buildJsonObject { put("revision", revision) },
        )

    override suspend fun rejectSkill(
        name: String,
        revision: Int,
        reason: String,
    ): AdminResult<AdminAck> = client.send(
        HttpMethod.Post,
        "/admin/api/skills/${name.pathPart()}/reject",
        AdminAck.wireSerializer,
        buildJsonObject {
            put("revision", revision)
            put("reason", reason)
        },
    )

    override suspend fun rollbackSkill(name: String, toRevision: Int): AdminResult<SkillSummary> =
        client.send(
            HttpMethod.Post,
            "/admin/api/skills/${name.pathPart()}/rollback",
            SkillSummary.wireSerializer,
            buildJsonObject { put("to_revision", toRevision) },
        )

    override suspend fun listMemory(query: MemoryQuery): AdminResult<MemoryList> =
        client.get("/admin/api/memory", MemoryList.wireSerializer, query.toPairs())

    override suspend fun promoteMemory(id: String): AdminResult<AdminAck> =
        client.send(HttpMethod.Post, "/admin/api/memory/${id.pathPart()}/promote", AdminAck.wireSerializer)

    override suspend fun archiveMemory(id: String, reason: String): AdminResult<AdminAck> =
        client.send(
            HttpMethod.Post,
            "/admin/api/memory/${id.pathPart()}/archive",
            AdminAck.wireSerializer,
            buildJsonObject { put("reason", reason) },
        )

    override suspend fun restoreMemory(id: String): AdminResult<AdminAck> =
        client.send(HttpMethod.Post, "/admin/api/memory/${id.pathPart()}/restore", AdminAck.wireSerializer)
}

/** 名字可能是任意 UTF-8；只编码单个 path segment，不碰 `/`。 */
private fun String.pathPart(): String = encodeURLPathPart()

/** 只带**真实设置过**的筛选键：`null` ≠ 空字符串（`memory.py:216-223`）。 */
private fun MemoryQuery.toPairs(): List<Pair<String, String>> = buildList {
    layer?.let { add("layer" to it) }
    namespace?.let { add("namespace" to it) }
    status?.let { add("status" to it) }
    from?.let { add("from" to it.toString()) }
    to?.let { add("to" to it.toString()) }
    q?.let { add("q" to it) }
    limit?.let { add("limit" to it.toString()) }
    cursor?.let { add("cursor" to it) }
}
