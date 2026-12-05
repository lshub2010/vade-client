package vade.ui.admin

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * B1 · 管理面（`/admin/api/…`）的线上 DTO。
 *
 * ## 字段名就是 core 的返回键
 *
 * 每一个 `@SerialName` / 字段名都逐字对应 core 的返回 dict（不是猜的）：
 *
 *  - `SkillSummary` — `core/vade/admin/skills.py:89-103`（`_summary()`）；
 *  - 技能列表外壳 `{"items": [...]}` — `skills.py:208`；
 *  - `SkillDetail` — `skills.py:259-268`（summary + `when_to_use` / `triggers` /
 *    `requires_tools` / `body` / `pending_diff` / `pending_revision` / `history`）；
 *  - 历史行 `{"revision", "bytes"}` — `skills.py:139`；
 *  - 写操作的成功体：PATCH / approve / rollback 返回 summary（`skills.py:281,304,328`），
 *    reject 返回 `{"ok": true}`（`skills.py:317`）；
 *  - `MemoryItem` — `core/vade/admin/memory.py:143-156`（`_view()`）；
 *  - 记忆列表外壳 `{"items": [...], "next_cursor": ...}` — `memory.py:226-229`；
 *  - `promote` / `archive` / `restore` 都返回 `{"ok": bool}` — `memory.py:248,260,270`。
 *
 * 服务端多出的键（例如 `created_by`、`sha256`）由 `ignoreUnknownKeys` 吸收；这里只声明
 * 客户端真正会读的字段，未返回的字段带默认值，避免一个可选键缺失就把整页打成解析失败。
 *
 * ## 为什么每个 DTO 都手写一个 [KSerializer]
 *
 * 这个仓**没有**应用 `kotlin("plugin.serialization")`（`composeApp/build.gradle.kts` 的
 * plugins 块只有 multiplatform / compose / android），所以 `@Serializable` 不会生成
 * serializer，`Json.decodeFromString<T>()` 在 JVM 上会直接抛「Serializer not found」。
 * 本棒不改构建文件（约束：只新增文件），因此每个 DTO 显式带一个 `wireSerializer`：
 * 它把 JSON 对象按键名读出来，和 core 的 dict 一一对应，编译不依赖代码生成。
 *
 * 如果以后加上了序列化插件，这些手写 serializer 仍然可用（显式传入，不和生成物重名）。
 */
@Serializable
data class SkillSummary(
    val name: String,
    val description: String = "",
    val revision: Int = 0,
    /** `active | pending | disabled | stale | unavailable`（`skills.py:48`）。 */
    val status: String = "",
    val origin: String = "manual",
    val available: Boolean = true,
    val unavailable_reason: String = "",
    val last_used_at: Long? = null,
    val fail_count: Int = 0,
    val derived_from: String? = null,
    val hardware: String? = null,
) {
    companion object {
        val wireSerializer: KSerializer<SkillSummary> = SkillSummarySerializer
    }
}

/** `GET /admin/api/skills` 的 `{"items": [...]}`。 */
@Serializable
data class SkillList(val items: List<SkillSummary> = emptyList()) {
    companion object {
        val wireSerializer: KSerializer<SkillList> = SkillListSerializer
    }
}

/** `GET /admin/api/skills/{name}` 的详情体（`skills.py:259-268`）。 */
@Serializable
data class SkillDetail(
    val name: String,
    val description: String = "",
    val revision: Int = 0,
    val status: String = "",
    val origin: String = "manual",
    val available: Boolean = true,
    val unavailable_reason: String = "",
    val last_used_at: Long? = null,
    val fail_count: Int = 0,
    val derived_from: String? = null,
    val hardware: String? = null,
    val when_to_use: String = "",
    val triggers: List<String> = emptyList(),
    val requires_tools: List<String> = emptyList(),
    val body: String = "",
    /** 后端算好的 unified diff；`null` = 没有待审提案（`skills.py:265`）。 */
    val pending_diff: String? = null,
    val pending_revision: Int? = null,
    val history: List<SkillHistoryEntry> = emptyList(),
) {
    companion object {
        val wireSerializer: KSerializer<SkillDetail> = SkillDetailSerializer
    }
}

/** `.history/<name>/` 的一行：只有修订号与字节数，**不含正文**（`skills.py:139`）。 */
@Serializable
data class SkillHistoryEntry(
    val revision: Int,
    val bytes: Long = 0,
) {
    companion object {
        val wireSerializer: KSerializer<SkillHistoryEntry> = SkillHistoryEntrySerializer
    }
}

/** `{"ok": true}` 形状的成功体（reject / delete / memory 写操作）。 */
@Serializable
data class AdminAck(
    val ok: Boolean = false,
    val audit_id: String? = null,
) {
    companion object {
        val wireSerializer: KSerializer<AdminAck> = AdminAckSerializer
    }
}

/** `MemoryItem`（`memory.py:143-156`）。没有 edit 端点，也没有正文之外的字段。 */
@Serializable
data class MemoryItem(
    val id: String,
    val text: String = "",
    /** `session | global`（`memory.py:38`）。 */
    val layer: String = "",
    val namespace: String = "",
    /** `staging | active | archived | superseded`（`memory.py:39`）。 */
    val status: String = "",
    val session_id: String? = null,
    val turn_id: String? = null,
    val created_at: Long = 0,
    val expires_at: Long? = null,
    val hit_count: Int = 0,
    val tags: List<String> = emptyList(),
    val supersedes: List<String> = emptyList(),
) {
    companion object {
        val wireSerializer: KSerializer<MemoryItem> = MemoryItemSerializer
    }
}

/** `GET /admin/api/memory` 的 `{"items": [...], "next_cursor": ...}`（`memory.py:226-229`）。 */
@Serializable
data class MemoryList(
    val items: List<MemoryItem> = emptyList(),
    val next_cursor: String? = null,
) {
    companion object {
        val wireSerializer: KSerializer<MemoryList> = MemoryListSerializer
    }
}

/**
 * `GET /admin/api/memory` 的查询参数（`memory.py:212-223` 的读取表）。
 *
 * 全为 `null` = 只带默认分页；界面不会把「没筛选」写成空字符串（空串在 core 是
 * 一个真实的筛选值，`namespace=""` 与「不筛选」并不等价）。
 */
data class MemoryQuery(
    val layer: String? = null,
    val namespace: String? = null,
    val status: String? = null,
    val from: Long? = null,
    val to: Long? = null,
    val q: String? = null,
    val limit: Int? = null,
    val cursor: String? = null,
)

// ==========================================================================
// 手写 serializer（不依赖 kotlinx.serialization 编译器插件）
// ==========================================================================

/** 所有 DTO serializer 的骨架：只接受 JSON 对象，键的读取交给子类。 */
internal abstract class AdminJsonSerializer<T>(private val name: String) : KSerializer<T> {

    override val descriptor: SerialDescriptor =
        buildClassSerialDescriptor(name)

    final override fun deserialize(decoder: Decoder): T {
        val input = decoder as? JsonDecoder
            ?: throw SerializationException("$name requires a JSON decoder")
        val element = input.decodeJsonElement()
        val obj = element as? JsonObject
            ?: throw SerializationException("$name expects a JSON object, got $element")
        return fromJson(obj)
    }

    final override fun serialize(encoder: Encoder, value: T) {
        val output = encoder as? JsonEncoder
            ?: throw SerializationException("$name requires a JSON encoder")
        output.encodeJsonElement(toJson(value))
    }

    //: 这两个方法必须对同文件内的组合 serializer 可见（`SkillList` 要 map 到
    //: `SkillSummarySerializer::fromJson`），所以不能用 `protected`——那会让
    //: `SkillListSerializer` 跨类访问时编译失败。宿主 object 本身是 `internal`，
    //: 对外仍是包内可见。
    abstract fun fromJson(obj: JsonObject): T

    /** 仅用于测试与未来写入路径；读取方向才是本棒的真实用途。 */
    abstract fun toJson(value: T): JsonObject
}

internal object SkillSummarySerializer : AdminJsonSerializer<SkillSummary>("SkillSummary") {
    override fun fromJson(obj: JsonObject): SkillSummary = SkillSummary(
        name = obj.str("name").orEmpty(),
        description = obj.str("description").orEmpty(),
        revision = obj.int("revision"),
        status = obj.str("status").orEmpty(),
        origin = obj.str("origin") ?: "manual",
        available = obj.bool("available", default = true),
        unavailable_reason = obj.str("unavailable_reason").orEmpty(),
        last_used_at = obj.long("last_used_at"),
        fail_count = obj.int("fail_count"),
        derived_from = obj.str("derived_from"),
        hardware = obj.str("hardware"),
    )

    override fun toJson(value: SkillSummary): JsonObject = JsonObject(
        mapOf(
            "name" to JsonPrimitive(value.name),
            "description" to JsonPrimitive(value.description),
            "revision" to JsonPrimitive(value.revision),
            "status" to JsonPrimitive(value.status),
            "origin" to JsonPrimitive(value.origin),
            "available" to JsonPrimitive(value.available),
            "unavailable_reason" to JsonPrimitive(value.unavailable_reason),
            "last_used_at" to value.last_used_at.toJson(),
            "fail_count" to JsonPrimitive(value.fail_count),
            "derived_from" to value.derived_from.toJson(),
            "hardware" to value.hardware.toJson(),
        ),
    )
}

internal object SkillListSerializer : AdminJsonSerializer<SkillList>("SkillList") {
    override fun fromJson(obj: JsonObject): SkillList = SkillList(
        items = obj.objects("items").map(SkillSummarySerializer::fromJson),
    )

    override fun toJson(value: SkillList): JsonObject = JsonObject(
        mapOf("items" to JsonArray(value.items.map(SkillSummarySerializer::toJson))),
    )
}

internal object SkillHistoryEntrySerializer :
    AdminJsonSerializer<SkillHistoryEntry>("SkillHistoryEntry") {
    override fun fromJson(obj: JsonObject): SkillHistoryEntry = SkillHistoryEntry(
        revision = obj.int("revision"),
        bytes = obj.long("bytes") ?: 0L,
    )

    override fun toJson(value: SkillHistoryEntry): JsonObject = JsonObject(
        mapOf(
            "revision" to JsonPrimitive(value.revision),
            "bytes" to JsonPrimitive(value.bytes),
        ),
    )
}

internal object SkillDetailSerializer : AdminJsonSerializer<SkillDetail>("SkillDetail") {
    override fun fromJson(obj: JsonObject): SkillDetail = SkillDetail(
        name = obj.str("name").orEmpty(),
        description = obj.str("description").orEmpty(),
        revision = obj.int("revision"),
        status = obj.str("status").orEmpty(),
        origin = obj.str("origin") ?: "manual",
        available = obj.bool("available", default = true),
        unavailable_reason = obj.str("unavailable_reason").orEmpty(),
        last_used_at = obj.long("last_used_at"),
        fail_count = obj.int("fail_count"),
        derived_from = obj.str("derived_from"),
        hardware = obj.str("hardware"),
        when_to_use = obj.str("when_to_use").orEmpty(),
        triggers = obj.strings("triggers"),
        requires_tools = obj.strings("requires_tools"),
        body = obj.str("body").orEmpty(),
        pending_diff = obj.str("pending_diff"),
        pending_revision = obj["pending_revision"]
            ?.let { (it as? JsonPrimitive)?.intOrNull },
        history = obj.objects("history").map(SkillHistoryEntrySerializer::fromJson),
    )

    override fun toJson(value: SkillDetail): JsonObject = JsonObject(
        buildMap {
            put("name", JsonPrimitive(value.name))
            put("description", JsonPrimitive(value.description))
            put("revision", JsonPrimitive(value.revision))
            put("status", JsonPrimitive(value.status))
            put("origin", JsonPrimitive(value.origin))
            put("available", JsonPrimitive(value.available))
            put("unavailable_reason", JsonPrimitive(value.unavailable_reason))
            put("last_used_at", value.last_used_at.toJson())
            put("fail_count", JsonPrimitive(value.fail_count))
            put("derived_from", value.derived_from.toJson())
            put("hardware", value.hardware.toJson())
            put("when_to_use", JsonPrimitive(value.when_to_use))
            put("triggers", JsonArray(value.triggers.map { JsonPrimitive(it) }))
            put("requires_tools", JsonArray(value.requires_tools.map { JsonPrimitive(it) }))
            put("body", JsonPrimitive(value.body))
            put("pending_diff", value.pending_diff.toJson())
            put("pending_revision", value.pending_revision.toJson())
            put("history", JsonArray(value.history.map(SkillHistoryEntrySerializer::toJson)))
        },
    )
}

internal object AdminAckSerializer : AdminJsonSerializer<AdminAck>("AdminAck") {
    override fun fromJson(obj: JsonObject): AdminAck = AdminAck(
        ok = obj.bool("ok"),
        audit_id = obj.str("audit_id"),
    )

    override fun toJson(value: AdminAck): JsonObject = JsonObject(
        buildMap {
            put("ok", JsonPrimitive(value.ok))
            if (value.audit_id != null) put("audit_id", JsonPrimitive(value.audit_id))
        },
    )
}

internal object MemoryItemSerializer : AdminJsonSerializer<MemoryItem>("MemoryItem") {
    override fun fromJson(obj: JsonObject): MemoryItem = MemoryItem(
        id = obj.str("id").orEmpty(),
        text = obj.str("text").orEmpty(),
        layer = obj.str("layer").orEmpty(),
        namespace = obj.str("namespace").orEmpty(),
        status = obj.str("status").orEmpty(),
        session_id = obj.str("session_id"),
        turn_id = obj.str("turn_id"),
        created_at = obj.long("created_at") ?: 0L,
        expires_at = obj.long("expires_at"),
        hit_count = obj.int("hit_count"),
        tags = obj.strings("tags"),
        supersedes = obj.strings("supersedes"),
    )

    override fun toJson(value: MemoryItem): JsonObject = JsonObject(
        buildMap {
            put("id", JsonPrimitive(value.id))
            put("text", JsonPrimitive(value.text))
            put("layer", JsonPrimitive(value.layer))
            put("namespace", JsonPrimitive(value.namespace))
            put("status", JsonPrimitive(value.status))
            put("session_id", value.session_id.toJson())
            put("turn_id", value.turn_id.toJson())
            put("created_at", JsonPrimitive(value.created_at))
            put("expires_at", value.expires_at.toJson())
            put("hit_count", JsonPrimitive(value.hit_count))
            put("tags", JsonArray(value.tags.map { JsonPrimitive(it) }))
            put("supersedes", JsonArray(value.supersedes.map { JsonPrimitive(it) }))
        },
    )
}

internal object MemoryListSerializer : AdminJsonSerializer<MemoryList>("MemoryList") {
    override fun fromJson(obj: JsonObject): MemoryList = MemoryList(
        items = obj.objects("items").map(MemoryItemSerializer::fromJson),
        next_cursor = obj.str("next_cursor"),
    )

    override fun toJson(value: MemoryList): JsonObject = JsonObject(
        mapOf(
            "items" to JsonArray(value.items.map(MemoryItemSerializer::toJson)),
            "next_cursor" to value.next_cursor.toJson(),
        ),
    )
}

// ---------------------------------------------------------------- JSON helpers

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(key: String, default: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: default

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun String?.toJson(): JsonPrimitive =
    if (this == null) kotlinx.serialization.json.JsonNull else JsonPrimitive(this)

private fun Long?.toJson(): JsonPrimitive =
    if (this == null) kotlinx.serialization.json.JsonNull else JsonPrimitive(this)

private fun Int?.toJson(): JsonPrimitive =
    if (this == null) kotlinx.serialization.json.JsonNull else JsonPrimitive(this)

private fun Boolean?.toJson(): JsonPrimitive =
    if (this == null) kotlinx.serialization.json.JsonNull else JsonPrimitive(this)
