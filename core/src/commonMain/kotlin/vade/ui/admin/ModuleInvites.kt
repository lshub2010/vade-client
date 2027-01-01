package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val modulePattern = Regex("[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9_-]*)+")
private val instanceIdPattern = Regex("[a-z0-9][a-z0-9-]{0,31}")
private val invitePattern = Regex("[A-Za-z0-9_-]{16}")
private val codePattern = Regex("[一-鿿]{2}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}")
private const val MODULE_TTL = 180

internal fun validInviteModuleId(id: String) = id.length in 3..128 && modulePattern.matches(id)

/** An ephemeral C-08 module invitation. Never serialize or put the one-time code in a URI. */
class ModuleInvite internal constructor(
    internal val id: String,
    val module: String,
    internal val code: String,
    internal val expiresAt: Long,
) {
    override fun toString() = "ModuleInvite(<redacted>)"
}

internal suspend fun AdminClient.issueModuleInvite(
    module: String, instance: String? = null,
): AdminResult<ModuleInvite> {
    if (!validInviteModuleId(module) || (instance != null && !instanceIdPattern.matches(instance)))
        return AdminResult.Failure("INVALID_ARGUMENT", "请检查模块与实例 ID。")
    if (parseAdminEndpoint(baseUrl)?.isSecure != true) return AdminResult.Forbidden
    val body = buildJsonObject {
        put("purpose", "module")
        put("module_id", module)
        if (instance != null) put("instance_id", instance)
        put("ttl", MODULE_TTL)
    }
    return when (val result = send(HttpMethod.Post, "/admin/api/invites", JsonObject.serializer(), body)) {
        is AdminResult.Ok -> {
            val raw = result.value
            fun text(name: String) = (raw[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = text("invite_id")
            val code = text("pair_code")
            val expiry = (raw["expires_at"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            if (id == null || !invitePattern.matches(id) || code == null || !codePattern.matches(code) ||
                expiry == null || expiry <= 0 || text("purpose") != "module" ||
                text("node_id") != "$module#${instance ?: "pending"}" ||
                ("qr_payload" in raw && text("qr_payload") != "vade://pair?c=$code&p=module")
            ) AdminResult.Failure("PROTOCOL_MISMATCH", "邀请回执无法核验。")
            else AdminResult.Ok(ModuleInvite(id, module, code, expiry))
        }
        is AdminResult.Failure -> AdminResult.Failure(result.code, "未能确认邀请。")
        AdminResult.Unauthorized -> AdminResult.Unauthorized
        AdminResult.Forbidden -> AdminResult.Forbidden
        AdminResult.NotImplemented -> AdminResult.NotImplemented
    }
}

internal suspend fun AdminClient.cancelModuleInvite(id: String): AdminResult<Unit> {
    if (!invitePattern.matches(id)) return AdminResult.Failure("INVALID_ARGUMENT", "邀请标识无效。")
    if (parseAdminEndpoint(baseUrl)?.isSecure != true) return AdminResult.Forbidden
    return when (val result = send(HttpMethod.Delete, "/admin/api/invites/$id", JsonObject.serializer())) {
        is AdminResult.Ok -> if (result.value["ok"] == JsonPrimitive(true)) AdminResult.Ok(Unit)
            else AdminResult.Failure("PROTOCOL_MISMATCH", "撤销回执无法核验。")
        is AdminResult.Failure -> AdminResult.Failure(result.code, "未能确认撤销。")
        AdminResult.Unauthorized -> AdminResult.Unauthorized
        AdminResult.Forbidden -> AdminResult.Forbidden
        AdminResult.NotImplemented -> AdminResult.NotImplemented
    }
}

/** Only a pinned native admin with a live challenge/refresh resolver exposes this capability. */
class ModuleInviteAccess internal constructor(internal val client: AdminClient)

/**
 * A screen-scoped handoff to one signed-in, pinned native admin. Never hand this to
 * CurrentAdmin: navigation or a rebind must not retarget a previously confirmed action.
 */
class ModuleInviteForm(
    private val access: ModuleInviteAccess,
    private val nowSeconds: () -> Long = ::epochNowSeconds,
    private val current: () -> Boolean,
) {
    var module by mutableStateOf("")
        private set
    var instance by mutableStateOf("")
        private set
    var remaining by mutableStateOf(0L)
        private set
    private var invitation by mutableStateOf<ModuleInvite?>(null)
    private var issued: TimeMark? = null
    private var disposed = false
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var confirmation by mutableStateOf<String?>(null)
        private set
    private var revocation: ModuleInvite? = null
    val canIssue get() = !disposed && !busy && invitation == null && validInviteModuleId(module) &&
        (instance.isEmpty() || instanceIdPattern.matches(instance))
    private val targetLabel get() = if (instance.isEmpty()) "$module（未限定实例）" else "$module#$instance"
    val pending get() = invitation != null
    val code get() = invitation?.code?.takeIf { !disposed && remaining > 0 && current() }

    fun update(value: String) {
        if (disposed || busy || pending) return
        cancel()
        module = value.trim().take(129)
        notice = null
    }

    fun updateInstance(value: String) {
        if (disposed || busy || pending) return
        cancel()
        instance = value.trim().take(33)
        notice = null
    }

    private fun clear() {
        cancel()
        invitation = null
        issued = null
        remaining = 0
    }

    fun dispose() {
        disposed = true
        clear()
    }

    fun tick() {
        val item = invitation ?: return
        if (disposed || !current()) {
            clear()
            notice = "管理登录已更换，配对码已隐藏。"
            return
        }
        // Wall-clock rollback must never extend the originally granted lifetime.
        val elapsed = issued?.elapsedNow()?.inWholeSeconds ?: MODULE_TTL.toLong()
        remaining = minOf(remaining, item.expiresAt - nowSeconds(), MODULE_TTL - elapsed).coerceAtLeast(0L)
        if (remaining == 0L) {
            clear()
            notice = "显示时限已到，配对码已清除。"
        }
    }

    fun cancel() {
        confirmation = null
        revocation = null
    }

    fun proposeIssue() {
        if (!canIssue || !current()) return
        revocation = null
        confirmation = "为 $targetLabel 签发一次性配对码？持码模块可登记该身份，请只交给目标模块。"
    }

    fun proposeRevoke() {
        tick()
        if (busy || disposed || !current()) return
        revocation = invitation ?: return
        confirmation = "撤销 $targetLabel 的配对码？未使用的邀请将失效，已完成配对的设备不受影响。"
    }

    suspend fun confirm() {
        if (confirmation == null || busy || disposed || !current()) return
        val expected = revocation
        cancel()
        if (expected == null) issue()
        else if (invitation === expected) revoke()
    }

    private suspend fun issue() {
        if (!canIssue || !current()) return
        val target = module
        val started = TimeSource.Monotonic.markNow()
        request(revoking = false) {
            val reply = access.client.issueModuleInvite(target, instance.ifEmpty { null })
            if (reply is AdminResult.Ok && !disposed && current() &&
                target == reply.value.module
            ) {
                issued = started
                invitation = reply.value
                remaining = MODULE_TTL.toLong()
                tick()
            }
            reply
        }
    }

    private suspend fun revoke() {
        tick()
        val item = invitation ?: return
        if (busy || disposed || !current()) return
        request(revoking = true) {
            val reply = access.client.cancelModuleInvite(item.id)
            if (!disposed && current() && invitation === item &&
                (reply is AdminResult.Ok || (reply is AdminResult.Failure && reply.code == "NOT_FOUND"))
            ) {
                clear()
                notice = if (reply is AdminResult.Ok) "已撤销邀请。已配对的设备不受影响。"
                    else "管理面没有此邀请，无法确认它是否已被使用。"
            }
            reply
        }
    }

    private suspend fun request(revoking: Boolean, call: suspend () -> AdminResult<*>) {
        busy = true
        notice = null
        val uncertain = if (revoking) "未确认撤销，请核对管理面；配对码可能仍然有效。"
            else "未确认签发结果。请核对管理面，或等待 3 分钟后再试。"
        try {
            val response = call()
            if (disposed || !current() || notice != null) return
            notice = when (response) {
                is AdminResult.Ok -> null
                AdminResult.Unauthorized -> "请重新登录管理面。"
                AdminResult.Forbidden -> "当前管理登录没有签发或撤销权限。"
                AdminResult.NotImplemented -> "当前管理面不支持此操作。"
                is AdminResult.Failure -> when (response.code) {
                    "BUDGET_EXCEEDED" -> "邀请数量已达上限，请等待旧邀请过期。"
                    "INVALID_ARGUMENT" -> "请检查模块、实例 ID 或等待已有邀请过期。"
                    "UNSUPPORTED" -> "当前管理面不支持模块配对。"
                    else -> uncertain
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (!disposed && current()) notice = uncertain
        } finally {
            busy = false
        }
    }
}
