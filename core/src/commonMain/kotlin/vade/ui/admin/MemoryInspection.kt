package vade.ui.admin

import io.ktor.http.encodeURLPathPart
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Only the documented counters. No provider metadata, prompts, allowance guesses or module secrets. */
class MemoryCapacity internal constructor(
    val global: Long,
    val limit: Long,
    val staging: Long,
    val archived: Long,
) {
    val full: Boolean get() = limit > 0 && global >= limit
    val label: String get() = "全局 $global / ${if (limit > 0) limit else "未报告"} · 暂存 $staging · 归档 $archived"
}

/** Chain identifiers and status only: no transcript, second document, arbitrary links or raw metadata. */
class MemoryReference internal constructor(val id: String, val status: String, val createdAt: Long)
class MemoryInspectionResult internal constructor(
    val item: MemoryItem,
    val chain: List<MemoryReference>,
) {
    /** Hits may change while the operator is reading. Do not follow a different source or chain. */
    fun matches(row: MemoryItem): Boolean = row.copy(hit_count = item.hit_count) == item
}

private val memoryId = Regex("[A-Za-z0-9_-]{1,128}")
private val lifecycle = setOf("staging", "active", "archived", "superseded")

private fun JsonObject.checkedNumber(key: String): Long = checkNotNull(
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0L },
)
private fun JsonObject.checkedString(key: String): String = checkNotNull(
    (get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content,
)

internal fun validMemoryId(id: String) = memoryId.matches(id) && id != "stats"

/** The date controls deliberately say UTC; the inclusive upper bound covers the last second of the day. */
class MemoryDateRange private constructor(val start: Long?, val end: Long?) {
    companion object {
        private val shape = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        fun parse(start: String, end: String): MemoryDateRange? {
            fun firstSecond(raw: String): Long? {
                if (!shape.matches(raw)) return null
                return try {
                    Instant.parse("${raw}T00:00:00Z").epochSeconds.takeIf { it >= 0 }
                } catch (_: IllegalArgumentException) { null }
            }
            if (start.isBlank() && end.isBlank()) return null
            val since = if (start.isBlank()) null else firstSecond(start.trim()) ?: return null
            val until = if (end.isBlank()) null else (firstSecond(end.trim()) ?: return null) + 86_399L
            if (since != null && until != null && since > until) return null
            return MemoryDateRange(since, until)
        }
    }
}

const val MEMORY_PAGE_SIZE = 25
internal fun validMemoryCursor(cursor: String) =
    cursor.length in 1..1024 && cursor.none { it.isISOControl() || it.isWhitespace() }

/** One bounded page. Reject ambiguous row keys and repeated server cursors, not just an endless Next button. */
fun MemoryList.isValidMemoryPage(previous: Collection<String>): Boolean {
    val cursor = next_cursor
    return items.size <= MEMORY_PAGE_SIZE && items.all { validMemoryId(it.id) } &&
        items.distinctBy { it.id }.size == items.size &&
        (cursor == null || validMemoryCursor(cursor) && cursor !in previous)
}

/** C-08 read methods, pinned to the same owner as the visible list; no mutation or automatic follow. */
class MemoryInspection internal constructor(private val client: AdminClient) {
    suspend fun capacity(): AdminResult<MemoryCapacity> = read("/admin/api/memory/stats") { raw ->
        MemoryCapacity(raw.checkedNumber("global_count"), raw.checkedNumber("global_limit"),
            raw.checkedNumber("staging_count"), raw.checkedNumber("archived_count"))
    }

    suspend fun detail(id: String): AdminResult<MemoryInspectionResult> {
        if (!validMemoryId(id)) return AdminResult.Failure("INVALID_ARGUMENT", "无法识别所选记忆。")
        return read("/admin/api/memory/${id.encodeURLPathPart()}") { raw ->
            check(raw.checkedString("id") == id)
            val item = AdminJson.decodeFromJsonElement(MemoryItem.wireSerializer, raw)
            check(item.text == raw.checkedString("text") && item.namespace == raw.checkedString("namespace"))
            check(item.created_at == raw.checkedNumber("created_at"))
            check(item.layer in setOf("global", "session") && item.status in lifecycle)
            check(item.hit_count >= 0 && item.created_at >= 0 && (item.expires_at ?: 0) >= 0)
            check(item.supersedes.all(::validMemoryId))
            val chain = raw["chain"] as? JsonArray ?: error("missing chain")
            check(chain.size <= 101)
            val references = chain.map { entry ->
                val row = entry.jsonObject
                val reference = row.checkedString("id")
                val state = row.checkedString("status")
                check(validMemoryId(reference) && state in lifecycle)
                MemoryReference(reference, state, row.checkedNumber("created_at"))
            }
            MemoryInspectionResult(item, references)
        }
    }

    private suspend fun <T> read(path: String, decode: (JsonObject) -> T): AdminResult<T> {
        return when (val result = client.get(path, JsonObject.serializer())) {
            is AdminResult.Ok -> try { AdminResult.Ok(decode(result.value)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { AdminResult.Failure("PROTOCOL_MISMATCH", "管理面返回的记忆信息不完整。") }
            is AdminResult.Failure -> AdminResult.Failure(result.code?.takeIf {
                it in setOf("NOT_FOUND", "UNSUPPORTED", "UNAVAILABLE", "INVALID_ARGUMENT", "PROTOCOL_MISMATCH")
            }, "暂时无法读取记忆信息。")
            AdminResult.Unauthorized -> AdminResult.Unauthorized
            AdminResult.Forbidden -> AdminResult.Forbidden
            AdminResult.NotImplemented -> AdminResult.NotImplemented
        }
    }
}
