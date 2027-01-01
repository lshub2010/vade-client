package vade.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** FR-9.38 and FR-9.54 account actions are native-only. Neither a browser session nor a generic AdminApi owns these operations. */
enum class AdminAccountAction(internal val path: String, val title: String) {
    Password("/admin/api/password", "更改管理员密码"),
    LogoutCurrent("/admin/api/logout", "退出本机管理登录"),
    LogoutAll("/admin/api/logout-all", "登出全部设备"),
}

/** Non-secret, one-generation confirmation. It never holds the bearer or the owner's signing handle. */
class AdminAccountReview internal constructor(
    val action: AdminAccountAction, internal val lease: Any, internal val generation: Any,
    internal val scope: String, address: String, device: String, identity: String, leaf: String,
) {
    val summary = "$address\n本机设备：$device\nCore 身份：$identity\n证书 SPKI：$leaf\n" +
        when (action) {
            AdminAccountAction.Password -> "仅本次管理登录会保留，其他设备和浏览器的管理会话将全部失效。"
            AdminAccountAction.LogoutCurrent -> "只退出这次管理登录，不影响其他设备和浏览器。下次可用原设备密钥和管理员密码登录。"
            AdminAccountAction.LogoutAll -> "将结束所有设备和浏览器的管理会话，包括本机。下次管理时需要重新登录。"
        } + "不会撤销设备登记，也不影响聊天配对或消息。"
    internal val consumed = AtomicBoolean()
}

// Two validated passwords: 2 × 256 scalars × at most 6 bytes per JSON escape, plus field names.
// Don't create an additional immutable String containing the complete password payload.
@OptIn(ExperimentalSerializationApi::class)
private fun encodeBody(body: JsonObject): ByteArray = object : ByteArrayOutputStream(3200) {
    fun encode(): ByteArray = try {
        AdminJson.encodeToStream(JsonObject.serializer(), body, this)
        toByteArray()
    } finally { buf.fill(0) }
}.encode()

/** Body bytes live only for this call, never in the review, a saved state or an exception. */
class AdminAccountRequest internal constructor(
    internal val review: AdminAccountReview, internal val body: ByteArray,
) {
    internal fun clear() {
        review.consumed.set(true)
        body.fill(0)
    }
}

internal enum class AccountResult(val message: String, val endLogin: Boolean = false) {
    Changed("管理员密码已更改。本机管理登录已更新，其他管理会话已失效。"),
    LoggedOutCurrent("已退出本机管理登录，保留设备密钥和聊天配对。", true),
    LoggedOut("所有管理会话已登出。设备登记和聊天配对均已保留。", true),
    Stale("管理登录已变化或过期，未发送。请刷新管理设备或重新登录后再核对。"),
    Unsent("尚未发送请求，请检查管理地址、证书和网络。"),
    AuthFailed("旧密码或管理登录未通过验证，未修改密码。请核对密码，必要时重新登录。"),
    Weak("服务器未接受新密码，请换用更安全的密码。"),
    Throttled("服务器暂时限制了请求，请稍后再试。"),
    ReadOnly("管理会话只读，未执行操作。请使用已登记的设备密钥重新登录。", true),
    SignIn("管理凭据无法核验，请使用原设备密钥重新登录。", true),
    Unknown("未能确认服务器处理结果，未自动重试。请核对管理状态，使用原设备密钥重新登录。", true),
}

internal class AccountRejected(val result: AccountResult) : Exception()

/**
 * Remember per native owner, never rememberSaveable. Clear all field references on leaving,
 * cancelling or starting the one-shot send. Immutable Compose/JVM strings cannot be zeroised.
 */
class AdminAccountForm(private val reviewFor: (AdminAccountAction) -> AdminAccountReview?) {
    var editing by mutableStateOf(false)
        private set
    var old by mutableStateOf("")
        private set
    var next by mutableStateOf("")
        private set
    var repeat by mutableStateOf("")
        private set
    var pending by mutableStateOf<AdminAccountReview?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    val problem: String? get() = when {
        old.isEmpty() || next.isEmpty() || repeat.isEmpty() -> null
        old == next -> "新密码不能与旧密码相同。"
        next != repeat -> "两次输入的新密码不一致。"
        else -> passwordProblem(old, false) ?: passwordProblem(next, true)
    }
    val canReview get() = editing && pending == null && old.isNotEmpty() && next.isNotEmpty() &&
        repeat.isNotEmpty() && problem == null

    fun edit() { cancel(); editing = true }
    fun updateOld(value: String) { if (editing && pending == null) old = value }
    fun updateNext(value: String) { if (editing && pending == null) next = value }
    fun updateRepeat(value: String) { if (editing && pending == null) repeat = value }

    fun propose(action: AdminAccountAction) {
        if (pending != null || (if (action == AdminAccountAction.Password) !canReview else editing)) return
        val review = reviewFor(action)
        if (review == null || review.action != action) {
            cancel()
            notice = AccountResult.Stale.message
        } else pending = review
    }

    private fun clear() {
        old = ""; next = ""; repeat = ""; editing = false; pending = null; notice = null
    }

    fun cancel() {
        pending?.consumed?.set(true)
        clear()
    }

    suspend fun confirm(expected: AdminAccountReview, submit: suspend (AdminAccountRequest) -> String): String {
        if (pending !== expected || expected.consumed.get()) return AccountResult.Stale.message
        val request = try {
            val body = buildJsonObject {
                if (expected.action == AdminAccountAction.Password) {
                    put("old_password", old)
                    put("new_password", next)
                }
            }
            AdminAccountRequest(expected, encodeBody(body))
        } finally { clear() }
        return try { submit(request) } finally { request.clear() }
    }
}
