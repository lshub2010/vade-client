package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// Implemented and populated by the pinned JVM owners only. No Web transport or secret API.
internal interface NativeSkillBinding

/** Only signed native owners get this capability, never a dynamic admin router or the browser. */
class SkillInstallAccess internal constructor(internal val client: AdminClient) {
    val target: String = checkNotNull(client.previewTarget())
    internal var archive: NativeSkillBinding? = null
}

/** Opaque, local-only selection. The UI does not decode archives or download URLs. */
class SkillImport private constructor(
    val kind: Kind,
    val size: Int,
    internal val value: String,
) {
    enum class Kind { Document, Https }
    override fun toString() = "SkillImport($kind, $size bytes)"

    internal fun request() = buildJsonObject {
        when (kind) {
            Kind.Document -> { put("source", "upload"); put("content", value) }
            Kind.Https -> { put("source", "url"); put("url", value) }
        }
    }

    companion object {
        const val MAX_TEXT = 65_536
        const val MAX_URL = 2048

        fun document(text: String): SkillImport? {
            if (text.length > MAX_TEXT || text.isBlank() || !text.isDocumentText()) return null
            val size = text.encodeToByteArray().size
            if (size > MAX_TEXT) return null
            return SkillImport(Kind.Document, size, text)
        }

        fun markdown(bytes: ByteArray): SkillImport? {
            if (bytes.size > MAX_TEXT) return null
            return try { document(bytes.decodeToString(throwOnInvalidSequence = true)) }
            catch (_: Exception) { null }
        }

        fun https(raw: String): SkillImport? {
            // No inline credentials, fragments or query secrets. The server still owns the
            // network policy, byte limits, redirect checks and preview-to-install digest.
            if (raw.length !in 9..MAX_URL || !raw.startsWith("https://") ||
                raw.any { it.code !in 33..126 || it in "\\?#@" } ||
                raw.substringAfter("://").substringBefore('/').isEmpty()) return null
            val parsed = try { Url(raw) } catch (_: Exception) { return null }
            if (parsed.host.isBlank() || parsed.user != null || parsed.password != null ||
                parsed.protocol.name != "https" || parsed.port !in 1..65535) return null
            return SkillImport(Kind.Https, raw.length, raw)
        }
    }
}

private const val PREVIEW_SECONDS = 60L
private val previewFormat = Regex("[0-9a-f]{64}")
internal fun validReviewName(name: String) = name.isNotBlank() && name.length <= 255 &&
    name.trim() == name && !name.startsWith('.') && ".." !in name && name.isDocumentText() &&
    name.none { it == '/' || it == '\\' || it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

/**
 * Screen-owned single-use review. No saveable state, token display, dynamic owner lookup,
 * automatic re-preview or replay. A timeout after sending is an unknown outcome, not a retry.
 */
class SkillInstallForm(
    private val access: SkillInstallAccess,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val current: () -> Boolean,
) {
    private var disposed = false
    private var generation = 0L
    private var token: String? = null
    private var start: TimeMark? = null
    val target get() = access.target
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var denied by mutableStateOf(false)
        private set
    var pending by mutableStateOf<SkillSummary?>(null)
        private set
    var preview by mutableStateOf<SkillPreview?>(null)
        private set
    var remaining by mutableStateOf(0L)
        private set
    var confirmation by mutableStateOf<String?>(null)
        private set
    private var remote = false
    val canPropose get() = !busy && !denied && remaining > 0 && token != null && confirmation == null

    private fun retire() {
        token = null
        start = null
        remaining = 0
        confirmation = null
    }

    fun clear() {
        generation++
        retire()
        pending = null
        preview = null
        notice = null
        remote = false
    }

    fun dispose() {
        disposed = true
        clear()
    }

    private fun usable() = !disposed && !denied && current()
    private fun stillActive(id: Long) = generation == id && usable()

    fun tick() {
        if (!usable()) { clearAfterOwnerChange(); return }
        val stamp = start ?: return
        remaining = (PREVIEW_SECONDS - stamp.elapsedNow().inWholeSeconds).coerceIn(0, PREVIEW_SECONDS)
        if (remaining == 0L) {
            retire()
            notice = "预检凭据已过期，请重新预检。"
        }
    }

    /** Run only on an explicit submit of the current selection to the displayed admin endpoint. */
    suspend fun inspect(source: SkillImport) {
        if (busy || !usable()) return
        clear()
        busy = true
        val id = generation
        val stamp = clock.markNow()
        remote = source.kind == SkillImport.Kind.Https
        try {
            val response = access.client.send(HttpMethod.Post, "/admin/api/skills/install/preview",
                JsonObject.serializer(), source.request())
            if (!stillActive(id)) return
            if (response !is AdminResult.Ok) { fail(response, false); return }
            val raw = response.value
            val view = try { projectPreview(raw) } catch (_: Exception) { null }
            if (view == null || (view.valid == true && !validReviewName(view.name))) {
                notice = "预检结果不完整，请核对管理面版本。"
                return
            }
            preview = view
            if (view.valid != true || view.missingSections.isNotEmpty()) return
            if (view.conflict && view.conflictWith != "active" || !view.conflict && view.conflictWith != null) {
                notice = "同名技能仍待审核或状态不明。请先处理已有提案。"
                return
            }
            val secret = (raw["preview_token"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (secret == null || !previewFormat.matches(secret)) {
                notice = "管理面没有返回可核验的一次性凭据。"
                return
            }
            token = secret
            start = stamp
            tick()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (stillActive(id)) notice = "预检未完成，未提交待审。" }
        finally {
            busy = false
            if (!usable()) clearAfterOwnerChange()
        }
    }

    fun propose() {
        tick()
        val view = preview ?: return
        if (!canPropose) return
        confirmation = buildString {
            append("将「${view.name}」提交至 $target 的待审队列？")
            if (view.conflict) append("这是已有技能的更新，批准前旧版仍保留。")
            if (remote) append("管理面会再次读取相同 HTTPS 地址，并核对内容。")
            append("提交不执行脚本，也不自动批准。")
        }
    }

    fun cancelProposal() { confirmation = null }

    suspend fun confirm() {
        if (busy || confirmation == null) return
        tick()
        val name = preview?.name ?: return
        val stamp = start ?: return
        val proof = token ?: return
        // Take before the first suspension. Losing the response must never send a second POST.
        retire()
        val id = generation
        busy = true
        try {
            // A same-name pending update can coexist with a visible active revision.
            // Refuse to replace a proposal that is already visible in the current catalogue.
            val catalogue = access.client.get("/admin/api/skills", JsonObject.serializer())
            if (!stillActive(id)) return
            if (catalogue !is AdminResult.Ok) { fail(catalogue, false); return }
            // The compatibility list decoder treats an omitted array as empty. That is
            // not sufficient evidence to replace anything in an administrative action.
            val rows = catalogue.value["items"] as? JsonArray
            val text: (JsonObject, String) -> String? = { row, key ->
                (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
            if (rows == null || rows.any { row ->
                    row !is JsonObject || text(row, "name").isNullOrBlank() || text(row, "status").isNullOrBlank()
                }) {
                notice = "无法核对已安装与待审版本，未提交。"
                return
            }
            val sameName = rows.map { it.jsonObject }.filter { text(it, "name") == name }
            if (sameName.size > 1 || sameName.any { text(it, "status") !in setOf("active", "disabled", "stale", "unavailable") } ||
                sameName.isNotEmpty() != preview?.conflict) {
                notice = "同名技能或待审版本已变化，请刷新列表后重新预检。"
                return
            }
            if (stamp.elapsedNow().inWholeSeconds >= PREVIEW_SECONDS) {
                notice = "预检凭据已过期，请重新预检。"
                return
            }
            val response = access.client.send(HttpMethod.Post, "/admin/api/skills/install",
                JsonObject.serializer(), buildJsonObject { put("preview_token", proof) })
            if (!stillActive(id)) return
            if (response !is AdminResult.Ok) { fail(response, true); return }
            // First proposals legitimately have revision zero. A missing or string field
            // must not be mistaken for that default by the compatibility serializer.
            val raw = response.value
            val revision = (raw["revision"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val receipt = AdminJson.decodeFromJsonElement(SkillSummary.wireSerializer, raw)
            if (revision == null || revision < 0 || receipt.revision != revision ||
                receipt.name != name || receipt.status != "pending" ||
                receipt.origin != "install") {
                notice = UNKNOWN
                return
            }
            pending = receipt
            notice = "已提交「$name」r${receipt.revision}，仍须人工审核。"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (stillActive(id)) notice = UNKNOWN }
        finally {
            busy = false
            if (!usable()) clearAfterOwnerChange()
        }
    }

    private fun clearAfterOwnerChange() {
        if (!denied || !current() || disposed) clear()
    }

    private fun fail(result: AdminResult<*>, write: Boolean) {
        notice = when (result) {
            AdminResult.Unauthorized, AdminResult.Forbidden -> {
                denied = true
                "当前设备没有操作权限，请重新核对管理绑定。"
            }
            AdminResult.NotImplemented -> "当前管理面不支持此安装流程。"
            is AdminResult.Failure -> when (result.code) {
                "INVALID_ARGUMENT", "TOOL_CONFLICT" ->
                    if (write) "文档、预检或版本已变化。请刷新列表，不要重复提交。" else "管理面未接受这份材料，请核对来源和格式。"
                "PAYLOAD_TOO_LARGE" -> "材料超过管理面允许的大小。"
                else -> if (write) UNKNOWN else "预检或状态核对失败，未提交待审。"
            }
            else -> if (write) UNKNOWN else "管理面未能确认预检。"
        }
    }

    private companion object { const val UNKNOWN = "提交结果未确认，请先刷新待审列表，不要重复提交。" }
}
