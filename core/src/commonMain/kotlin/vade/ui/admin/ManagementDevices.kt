package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** Only available on the pinned, challenge-signed native owner. This is not a data-plane key. */
class ManagementDeviceAccess internal constructor(internal val client: AdminClient)

class ManagementDevice internal constructor(
    val id: String,
    val label: String,
    val algorithm: String,
    val hardwareClaim: Boolean,
    internal val enrolledAt: Double,
    val lastUsedAt: Double?,
    val self: Boolean,
) {
    val protection = (if (algorithm == "p256") "P-256" else "Ed25519") +
        if (hardwareClaim) " · 设备自述硬件保护，未核验" else " · 软件密钥，无硬件保护"
    val times: String get() = "登记：${timestamp(enrolledAt)} · 上次使用：${lastUsedAt?.let(::timestamp) ?: "未报告"}"
    private fun timestamp(value: Double) = Instant.fromEpochSeconds(value.toLong()).toString()
        .removeSuffix("Z").replace('T', ' ') + " UTC"

    /** A successful signed read can change last_used_at. No other displayed identity change is acceptable. */
    internal fun sameRegistration(other: ManagementDevice) = other.id == id && other.label == label &&
        other.enrolledAt == enrolledAt && other.hardwareClaim == hardwareClaim &&
        other.algorithm == algorithm && other.self == self

    override fun toString() = "ManagementDevice(<registered>)"
}

/**
 * C-17 administrative grants. Never interpret a device label as a verified app/platform or
 * hardware status, expose its IP, request its public key, or infer another user's chat identity.
 */
class ManagementDevices(
    private val access: ManagementDeviceAccess,
    private val self: String,
    private val allowSelf: Boolean = false,
    private val current: () -> Boolean,
) {
    private val client = access.client
    private var disposed = false
    var busy by mutableStateOf(false)
        private set
    var rows by mutableStateOf<List<ManagementDevice>>(emptyList())
        private set
    var maximum by mutableStateOf(0)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var pending by mutableStateOf<ManagementDevice?>(null)
        private set
    private fun live() = !disposed && current()
    val question: String? get() = pending?.let {
        "撤销「${it.label}」的管理授权？\n设备 ID：${it.id}\n服务：${client.baseUrl}\n" +
            "此设备的管理会话会失效，原密钥不能再登记。再次使用需以新密钥重新绑定。" +
            (if (it.self) "本机也会退出管理登录。" else "") +
            "不会撤销独立的聊天或模块配对。"
    }
    fun dispose() {
        disposed = true
        pending = null
        rows = emptyList()
        maximum = 0
        notice = null
    }
    fun cancel() { if (!busy) pending = null }

    fun canPropose(row: ManagementDevice): Boolean = live() && !busy && pending == null &&
        (!row.self || allowSelf) && rows.any { it === row } && rows.count { it.self } == 1

    fun propose(row: ManagementDevice) {
        if (canPropose(row)) {
            notice = null
            pending = row
        }
    }

    suspend fun refresh() {
        if (!live() || busy) return
        busy = true
        pending = null
        notice = null
        rows = emptyList()
        maximum = 0
        try {
            val response = read()
            if (!live()) return
            if (response != null) publish(response) else notice = "未能核对当前设备目录，请检查管理绑定后刷新。"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { notice = "未能读取设备目录。" }
        finally { busy = false; if (!live()) dispose() }
    }

    /** True only for the local row and a strict acknowledgement, so Android can retire its own key. */
    suspend fun confirm(): Boolean {
        val row = pending ?: return false
        if (!live() || busy || (row.self && !allowSelf) || rows.none { it === row }) return false
        pending = null
        busy = true
        notice = null
        rows = emptyList()
        maximum = 0
        var sent = false
        try {
            val checked = read()
            if (!live()) return false
            if (checked == null || checked.items.singleOrNull { it.id == row.id }?.sameRegistration(row) != true) {
                notice = "登记信息已变化或不可读取，未提交。请刷新后重新选择。"
                return false
            }
            sent = true
            val result = client.send(HttpMethod.Post, "/admin/api/devices/${row.id}/revoke",
                JsonObject.serializer(), JsonObject(emptyMap()))
            if (!live()) return false
            if ((result as? AdminResult.Ok)?.value?.get("ok") != JsonPrimitive(true)) {
                notice = UNKNOWN
                return false
            }
            if (row.self) {
                notice = "已撤销本机管理授权。"
                return true
            }
            val after = read()
            if (!live()) return false
            if (after != null) publish(after)
            notice = if (after != null && after.items.none { it.id == row.id })
                "已撤销该设备的管理授权，并重新核对了设备列表。"
            else "管理面已确认撤销，目录尚未核实。请刷新，不要重复提交。"
            return false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            notice = if (sent) UNKNOWN else "未能核对登记信息，未提交。"
            return false
        } finally {
            busy = false
            if (!live()) dispose()
        }
    }

    private class Directory(val items: List<ManagementDevice>, val max: Int)
    private fun publish(value: Directory) { rows = value.items; maximum = value.max }

    private suspend fun read(): Directory? {
        val response = client.get("/admin/api/devices", JsonObject.serializer())
        val obj = (response as? AdminResult.Ok)?.value ?: return null
        val max = (obj["max"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        val items = obj["items"] as? JsonArray ?: return null
        if (max !in 1..100 || items.size !in 1..max) return null
        val records = items.map { row ->
            val data = row as? JsonObject ?: return null
            fun text(k: String) = (data[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun seconds(k: String) = (data[k] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                ?.takeIf { it.isFinite() && it in 0.0..253_402_300_799.0 }
            val id = text("device_id")?.takeIf { ID.matches(it) } ?: return null
            val label = text("label")?.takeIf { it.isNotBlank() && it.length <= 128 &&
                it.none { c -> c.isISOControl() || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' }
            } ?: "未命名设备"
            val algorithm = text("alg")?.takeIf { it == "p256" || it == "ed25519" } ?: return null
            val hardware = (data["hardware_backed"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: return null
            if (text("fp8") != id || data["attested"] != JsonPrimitive(false)) return null
            val lastUse = if (data["last_used_at"] == null || data["last_used_at"] == JsonNull)
                null else seconds("last_used_at") ?: return null
            ManagementDevice(id, label, algorithm, hardware, seconds("added_at") ?: return null, lastUse, id == self)
        }
        if (records.distinctBy { it.id }.size != records.size || records.count { it.self } != 1) return null
        return Directory(records.sortedByDescending { it.self }, max)
    }

    private companion object {
        val ID = Regex("[0-9a-f]{16}")
        const val UNKNOWN = "撤销结果未确认。请刷新设备目录，不要重复提交。"
    }
}
