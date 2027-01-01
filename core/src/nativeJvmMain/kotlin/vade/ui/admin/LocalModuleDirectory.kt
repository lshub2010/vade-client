package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val instanceId = Regex("[a-z0-9][a-z0-9-]{0,31}")
private val versionLabel = Regex("[0-9][a-zA-Z0-9.+_-]{0,63}")
private val provenance = Regex("[A-Za-z0-9][a-zA-Z0-9._-]{0,63}")
private val digest = Regex("[0-9a-f]{64}")
private val validator = Regex("\"local-v1-[0-9a-f]{32}\"")
private val fields = setOf("module_id", "instance_id", "version", "sha256", "source", "state")

internal enum class LocalState(val label: String, val action: String? = null) {
    AVAILABLE("可安装", "安装…"),
    INSTALLING("安装或接入中，尚未确认连接"),
    READY("已认证连接"),
    OFFLINE("已安装，当前离线", "重新连接…"),
    FAILED("安装或接入失败", "重试…"),
    BLOCKED("已阻止，请检查主机条件、实例冲突和授权"),
}

internal data class LocalPackage(
    val module: String, val instance: String, val version: String, val source: String,
    val sha256: String, val state: LocalState, val tag: String?,
) {
    val name get() = "$module#$instance"
    val description get() = "$name\n版本 $version · 来源 $source"
    val action get() = state.action?.takeIf { tag != null }
    val progress get() = state == LocalState.INSTALLING || (state == LocalState.OFFLINE && tag == null)
    override fun toString() = "LocalPackage($name, $state)"
}

/** A single bad item invalidates the snapshot; never select a duplicate by order. */
internal fun localCatalog(raw: JsonObject): List<LocalPackage>? {
    if (raw.keys != setOf("items")) return null
    val items = raw["items"] as? JsonArray ?: return null
    if (items.size > 16) return null
    val seen = mutableSetOf<String>()
    return items.map { value ->
        val obj = value as? JsonObject ?: return null
        val hasTag = "etag" in obj
        if (obj.keys != (if (hasTag) fields + "etag" else fields)) return null
        fun field(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val module = field("module_id")?.takeIf(::validInviteModuleId)?.takeIf(seen::add) ?: return null
        val status = field("state")
        val state = LocalState.entries.singleOrNull { it.name.lowercase() == status } ?: return null
        val tag = if (!hasTag) null else {
            field("etag")?.takeIf { state.action != null && validator.matches(it) } ?: return null
        }
        LocalPackage(
            module, field("instance_id")?.takeIf(instanceId::matches) ?: return null,
            field("version")?.takeIf(versionLabel::matches) ?: return null,
            field("source")?.takeIf(provenance::matches) ?: return null,
            field("sha256")?.takeIf(digest::matches) ?: return null, state, tag,
        )
    }
}

internal class LocalReview(val item: LocalPackage, val destination: String, private val issued: TimeMark) {
    val expired get() = issued.elapsedNow().inWholeSeconds >= 90
    val warning get() = "将在 $destination 所在的 Core 主机安装或启动模块，并自动连接。\n" +
        "模块以 Core 的系统账户独立运行，可访问该账户的文件，不是安全沙箱。" +
        "获准且启用的模块可随 Core 重启。不会自动批准工具调用。" +
        // A host-provided label can warn, never authorize or prove provenance.
        if (item.source.startsWith("public-profile-")) {
            "\n此来源可能附带公开配置。启动后模块可能向指定服务发送会话内容。" +
                "请向运维核对完整清单摘要、配置和目标服务；不确定请取消。"
        } else ""
    val confirmLabel get() = if (item.state == LocalState.OFFLINE) "确认启动并连接" else "确认安装并连接"
}

/** Scope this directory to one visible native panel and one authenticated device owner.
 * No arbitrary package/URL input; no installer password, pairing code or bearer is retained here. */
internal class LocalModuleDirectory(
    access: LocalModuleAccess,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val current: () -> Boolean,
) {
    private val client = access.client
    private var disposed = false
    private fun live() = !disposed && current()
    var busy by mutableStateOf(false)
        private set
    var rows by mutableStateOf<List<LocalPackage>>(emptyList())
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var review by mutableStateOf<LocalReview?>(null)
        private set

    fun dispose() {
        disposed = true
        rows = emptyList()
        review = null
        notice = null
    }

    fun propose(row: LocalPackage) {
        if (!live() || busy || review != null || rows.none { it === row } || row.action == null) return
        notice = null
        review = LocalReview(row, client.baseUrl, clock.markNow())
    }

    fun cancel() { review = null }

    fun expire(expected: LocalReview) {
        if (review !== expected) return
        review = null
        notice = "本次确认已过期，未提交。请重新核对。"
    }

    private suspend fun read(): List<LocalPackage>? {
        val response = client.localModuleRequest(::live)
        if (!live()) return null
        return when (response) {
            is AdminResult.Ok -> localCatalog(response.value).also {
                if (it == null) notice = "无法核验本机模块清单，请检查 Core 版本。"
            }
            else -> {
                notice = when (response) {
                    AdminResult.Unauthorized -> SIGN_IN
                    AdminResult.Forbidden -> "此登录没有读取本机模块的权限。"
                    AdminResult.NotImplemented -> UNSUPPORTED
                    is AdminResult.Failure -> if (response.code in setOf("UNSUPPORTED", "NOT_FOUND"))
                        UNSUPPORTED else UNREADABLE
                    else -> UNREADABLE
                }
                null
            }
        }
    }

    suspend fun refresh() {
        if (!live() || busy || review != null) return
        busy = true
        notice = null
        try {
            val result = read()
            rows = result.orEmpty()
            if (result != null && result.isEmpty()) notice = "这台 Core 尚未配置可信的本机模块包。"
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            rows = emptyList()
            notice = UNREADABLE
        } finally {
            busy = false
            if (!live()) dispose()
        }
    }

    // GET only. Stop when the panel closes, a confirmation opens, or the observation window ends.
    suspend fun watch() {
        repeat(48) {
            if (!live() || review != null || rows.none { it.progress }) return
            delay(2500)
            if (live() && !busy && review == null && rows.any { it.progress }) refresh()
        }
        if (live() && !busy && review == null && rows.any { it.progress })
            notice = "仍未确认连接。已暂停自动刷新，请稍后手动核对。"
    }

    suspend fun confirm(expected: LocalReview, password: String) {
        if (!live() || busy || review !== expected) return
        val target = expected.item
        val tag = target.tag ?: return
        review = null
        if (expected.expired || !validPassword(password)) {
            notice = "确认已过期或密码格式不正确，未提交。"
            return
        }
        busy = true
        rows = emptyList()
        notice = null
        var submitted = false
        try {
            val checked = read() ?: return
            if (!live()) return
            if (expected.expired || checked.none { it == target }) {
                rows = checked
                notice = "清单状态已变化或确认已过期，未提交。请重新核对。"
                return
            }
            val body = buildJsonObject {
                put("module_id", target.module)
                put("instance_id", target.instance)
                put("sha256", target.sha256)
                put("password", password)
            }
            submitted = true
            val reply = client.localModuleRequest({ live() && !expected.expired }, body, tag)
            if (!live()) return
            val rejection = when (reply) {
                AdminResult.Unauthorized -> SIGN_IN
                AdminResult.Forbidden -> "操作被拒绝。请检查管理员密码与设备权限，刷新后再试。"
                AdminResult.NotImplemented -> UNSUPPORTED
                is AdminResult.Failure -> when (reply.code) {
                    "TOOL_CONFLICT" -> "清单或实例已变化，未重复提交。请重新核对。"
                    "ADMIN_LOCKED", "OVERLOADED" -> "尝试过于频繁，请稍后刷新。"
                    else -> UNKNOWN
                }
                is AdminResult.Ok -> if (reply.value == accepted) null else UNKNOWN
            }
            if (reply == AdminResult.Unauthorized || reply == AdminResult.Forbidden ||
                reply == AdminResult.NotImplemented) {
                notice = rejection
                return
            }
            // 202 is not online. A failed or ambiguous write is never replayed, including after refresh.
            val after = read()
            if (!live()) return
            rows = after.orEmpty()
            val same = after?.singleOrNull { it.module == target.module }?.let {
                it.copy(state = target.state, tag = tag) == target
            }
            notice = when {
                rejection != null -> rejection
                after == null -> "Core 已受理，暂时无法核对连接。请刷新，不要重复提交。"
                same != true -> "清单已变更，无法确认原模块的连接。请核对版本和来源。"
                else -> null
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { notice = if (submitted) UNKNOWN else UNREADABLE }
        finally {
            busy = false
            if (!live()) dispose()
        }
    }

    companion object {
        private const val SIGN_IN = "管理登录已失效，请重新登录。"
        private const val UNSUPPORTED = "此 Core 不支持本机模块安装。仍可用配对码邀请独立模块。"
        private const val UNREADABLE = "无法读取本机模块，请检查管理连接后刷新。"
        private const val UNKNOWN = "提交结果未确认。请核对当前状态，不要重复提交。"
        private val accepted = buildJsonObject { put("state", "installing") }
        fun validPassword(value: String): Boolean = passwordProblem(value, first = false) == null &&
            value.codePoints().noneMatch { it in 0xD800..0xDFFF }
    }
}
