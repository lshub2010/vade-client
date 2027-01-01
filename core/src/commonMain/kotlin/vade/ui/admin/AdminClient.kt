package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import vade.ui.protocol.platformHttpClient

/**
 * B1 · 管理面调用结果。**HTTP 状态是分类，不是错误字符串**：
 *
 *  - [Ok] — 2xx，且响应体按契约 DTO 解析成功；
 *  - [Unauthorized] — 401（`AUTH_FAILED` / 没带 token）。UI 要显示「未授权」，
 *    不能混进「加载失败」；
 *  - [Forbidden] — 403（`READ_ONLY_SESSION` 等）。UI 必须切成**只读态并隐藏写按钮**；
 *  - [NotImplemented] — 501（`UNSUPPORTED`）。契约有、实现没有：显示「未实现」，
 *    重试永远成功不了；
 *  - [Failure] — 其它状态 / 传输异常 / 响应体解析失败。`code` 可能是 core 的 C-04 码，
 *    也可能是本层补的 `PROTOCOL_MISMATCH`。
 */
sealed interface AdminResult<out T> {
    data class Ok<T>(val value: T) : AdminResult<T>
    data object Unauthorized : AdminResult<Nothing>
    data object Forbidden : AdminResult<Nothing>
    data object NotImplemented : AdminResult<Nothing>
    data class Failure(val code: String?, val message: String) : AdminResult<Nothing>
}

/**
 * B1 · `/admin/api/…` 的 Ktor 客户端。
 *
 * ## 鉴权
 *
 * 每个请求都带 `Authorization: Bearer <令牌>`（core 的 device 模式；见
 * `core/vade/admin/app.py:971-977`）。token 只从 [tokenProvider] 现取，**不保存字段、
 * 不写日志、不进 [toString]**。provider 返回 `null`/空白时**一个请求都不发**，直接
 * [AdminResult.Unauthorized] —— 这就是「没有配对凭据」的明确态，而不是网络失败。
 *
 * ## token 从哪来（本棒的边界）
 *
 * 既有配对产物是**数据面**的 `__Host-ac_ui`（`core/vade/transport/server.py:657-676`），而
 * 管理面的 guard 只认 Bearer access token 或 `__Host-ac_admin`（`core/vade/admin/app.py:66,
 * 970-977`）—— 两套 SessionStore，UI cookie **不是** admin token，拿来当 Bearer 只会稳定
 * 401。所以 [tokenProvider] 由组合根在设备绑定（`/admin/bind` 或 `/admin/api/login`）拿到
 * access token 后注入；本类不读 PairingStore，也不落盘任何新凭据。provider 为 null →
 * [AdminResult.Unauthorized]，这是 B1 要求的「无 token 明确态」。
 *
 * [baseUrl] 也由调用方给定（管理面默认 `https://127.0.0.1:8444`）；本棒不做发现。
 *
 * ## 错误映射
 *
 * 只看 HTTP 状态：401/403/501 各自映射到独立分支（[AdminResult]），其余解析 core 的
 * `{"code","message"}` 后放 [AdminResult.Failure]。**不把 401 当 Failure**，因为前者
 * 的下一步是重新绑定设备，后者才是重试。
 *
 * ## 不泄漏 token
 *
 *  - [toString] 只输出 baseUrl 与「有没有 token」，不输出值；
 *  - 传输异常的消息可能与请求相关，统一经 [redact] 把 token 替换成 `***` 再进
 *    [AdminResult.Failure]；
 *  - 本类没有日志语句（`kotlin-logging` / `println` 一个都没有）。
 *
 * ## 客户端所有权
 *
 * [http] 可注入（测试用 `MockEngine`）。默认构造走 `protocol/platformHttpClient()` ——
 * 全仓唯一的平台 HTTP 构造点，桌面/Android/wasm 各一份 actual。[close] 会关闭它；
 * 注入方如果还要复用同一个 client，不要替它调 [close]。
 *
 * 此类不持有设备密钥。原生管理入口可以在发请求前通过 [resolveForRequest] 安全续期；
 * 没有该入口时仍使用 [tokenProvider]。401 告知原持有者，不在此处重放读写请求。
 */
class AdminClient(
    val baseUrl: String,
    private val tokenProvider: () -> String?,
    private val http: HttpClient = platformHttpClient(),
    private val json: Json = AdminJson,
    /** Native owner only. Resolve before sending; never replay a request after a 401. */
    private val resolveForRequest: (suspend () -> String?)? = null,
    private val rejectedToken: ((String) -> Unit)? = null,
    private val streamHttp: HttpClient? = null,
) {

    // Separate from hasToken: an expired access grant can rotate once using the
    // same signed owner. A static token or the browser SPA confers no capability.
    private val signedNative =
        resolveForRequest != null && parseAdminEndpoint(baseUrl)?.isSecure == true
    internal val localModules: LocalModuleAccess? = if (signedNative) LocalModuleAccess(this) else null
    internal val moduleInvites: ModuleInviteAccess? = if (signedNative) ModuleInviteAccess(this) else null
    internal val nodeAccess: NodeAccess? = if (signedNative) NodeAccess(this) else null
    internal val managementDevices: ManagementDeviceAccess? = if (signedNative) ManagementDeviceAccess(this) else null
    internal val memoryInspection: MemoryInspection? = if (signedNative) MemoryInspection(this) else null
    internal val skillInstall: SkillInstallAccess? = if (signedNative && previewTarget() != null) SkillInstallAccess(this) else null
    internal val policyAccess: PolicyAccess? = if (signedNative) PolicyAccess(this) else null

    /** 现在有没有可用 token（不暴露值）。UI 用它决定进入只读态还是未授权态。 */
    val hasToken: Boolean
        get() = runCatching { tokenProvider() }.getOrNull()?.isNotBlank() == true

    /**
     * 发一个 GET。返回体用显式 [serializer] 解析（本仓没有序列化编译器插件，见
     * `AdminModels.kt` 的 KDoc，所以不依赖 `reified` 自动找 serializer）。
     */
    suspend fun <T> get(
        path: String,
        serializer: KSerializer<T>,
        query: List<Pair<String, String>> = emptyList(),
    ): AdminResult<T> = request(HttpMethod.Get, path, serializer, body = null, query = query)

    /** 发一个带 JSON body 的写请求（POST / PATCH / DELETE）。 */
    suspend fun <T> send(
        method: HttpMethod,
        path: String,
        serializer: KSerializer<T>,
        body: JsonObject? = null,
        ifMatch: String? = null,
    ): AdminResult<T> = request(method, path, serializer, body = body, ifMatch = ifMatch)

    // One owner and two fixed routes only. Do not interpret a generic 2xx or follow a
    // progress URL. Recheck the screen lease after a possible suspended token refresh.
    internal suspend fun localModuleRequest(
        active: () -> Boolean, body: JsonObject? = null, tag: String? = null,
    ): AdminResult<JsonObject> {
        require((body == null) == (tag == null))
        val read = body == null
        if (!signedNative || !active()) return AdminResult.Unauthorized
        val result = request(
            if (read) HttpMethod.Get else HttpMethod.Post,
            if (read) "/admin/api/local-modules" else "/admin/api/local-modules/install",
            JsonObject.serializer(), body, ifMatch = tag, expectedStatus = if (read) 200 else 202,
            active = active,
        )
        // A failed step-up may include a diagnostic from the transport or an upstream peer.
        // Keep only known machine codes, never return server-provided text to an installer.
        if (result !is AdminResult.Failure) return result
        val known = setOf("UNSUPPORTED", "NOT_FOUND", "TOOL_CONFLICT", "ADMIN_LOCKED", "OVERLOADED")
        return AdminResult.Failure(result.code?.takeIf { it in known }, "无法核对本机模块请求。")
    }

    private suspend fun <T> request(
        method: HttpMethod,
        path: String,
        serializer: KSerializer<T>,
        body: JsonObject?,
        query: List<Pair<String, String>> = emptyList(),
        ifMatch: String? = null,
        expectedStatus: Int? = null,
        active: (() -> Boolean)? = null,
    ): AdminResult<T> {
        // Only an exact, strong, quoted entity tag can protect a conditional update.
        // Do not silently fall back to an unconditional write (or allow a wildcard).
        if (ifMatch != null && (ifMatch.length !in 3..258 || ifMatch.first() != '"' ||
            ifMatch.last() != '"' || ifMatch.drop(1).dropLast(1).any { it.code !in 33..126 || it == '"' }))
            return AdminResult.Failure("INVALID_ARGUMENT", "Invalid If-Match entity tag")

        val token = try {
            // An installed resolver returning null must not fall back to the old provider.
            if (resolveForRequest != null) resolveForRequest.invoke() else tokenProvider()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }?.takeIf { it.isNotBlank() } ?: return AdminResult.Unauthorized

        if (active != null && !active()) return AdminResult.Unauthorized
        val response = try {
            http.request(buildUrl(path, query)) {
                this.method = method
                if (ifMatch != null) header(HttpHeaders.IfMatch, ifMatch)
                header(HttpHeaders.Authorization, "Bearer $token")
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                if (expectedStatus != null) header(HttpHeaders.CacheControl, "no-store")
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }
            }
        } catch (ce: CancellationException) {
            // 取消不是一次「管理面失败」：原样抛给调用方（组合作用域要能正常退场）。
            throw ce
        } catch (t: Throwable) {
            return AdminResult.Failure(
                code = null,
                message = redact(t.message ?: t.toString(), token),
            )
        }

        val status = response.status.value
        val text = try {
            response.bodyAsText()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return AdminResult.Failure(
                code = null,
                message = redact(t.message ?: "could not read response body", token),
            )
        }

        return when {
            status == 401 -> {
                rejectedToken?.invoke(token)
                AdminResult.Unauthorized
            }
            status == 403 -> AdminResult.Forbidden
            status == 501 -> AdminResult.NotImplemented
            expectedStatus != null && status in 200..299 && status != expectedStatus ->
                AdminResult.Failure("PROTOCOL_MISMATCH", "管理面回执状态不符")
            status in 200..299 -> parseOk(text, serializer, token)
            else -> parseError(status, text, token)
        }
    }

    private fun <T> parseOk(
        text: String,
        serializer: KSerializer<T>,
        token: String,
    ): AdminResult<T> {
        if (text.isBlank()) {
            return AdminResult.Failure("PROTOCOL_MISMATCH", "管理面返回了空响应体")
        }
        return try {
            AdminResult.Ok(json.decodeFromString(serializer, text))
        } catch (t: Throwable) {
            // 不把响应体原文放进异常文案：它可能很长，且没必要为了诊断泄漏页面内容。
            AdminResult.Failure(
                code = "PROTOCOL_MISMATCH",
                message = redact(t.message ?: "管理面响应无法按契约解析", token),
            )
        }
    }

    private fun parseError(status: Int, text: String, token: String): AdminResult.Failure {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val code = runCatching { obj?.get("code")?.jsonPrimitive?.contentOrNull }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        val message = runCatching { obj?.get("message")?.jsonPrimitive?.contentOrNull }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "管理面返回 HTTP $status"
        return AdminResult.Failure(code = code, message = redact(message, token))
    }

    private fun buildUrl(path: String, query: List<Pair<String, String>>): String {
        val base = baseUrl.trimEnd('/')
        val suffix = if (query.isEmpty()) {
            ""
        } else {
            query.joinToString("&") { (key, value) ->
                "${key.encodeURLParameter()}=${value.encodeURLParameter()}"
            }.let { "?$it" }
        }
        return base + path + suffix
    }

    /**
     * P0 · token 绝不进日志/异常/`toString`。传输异常的 message 可能是任意实现拼出来的，
     * 万一它把请求头带进来，这里兜底；同时截到 core 的错误文案上限（300）。
     */
    private fun redact(text: String, token: String): String {
        val masked = if (token.isNotEmpty()) text.replace(token, "***") else text
        return masked.take(300)
    }

    /** 关闭底层 [http]。注入的 client 如需复用，不要调用。 */
    internal suspend fun observeNodes(
        active: () -> Boolean, connected: suspend () -> Unit, invalidate: suspend () -> Unit,
    ): NodeStreamEnd {
        val stream = streamHttp?.takeIf { signedNative } ?: return NodeStreamEnd.UNAVAILABLE
        if (!active()) return NodeStreamEnd.STALE
        val token = resolveForRequest?.invoke()?.takeIf { it.isNotBlank() } ?: return NodeStreamEnd.REJECTED
        val current = { active() && tokenProvider() == token }
        if (!current()) return NodeStreamEnd.STALE
        return nodeChanges(stream, buildUrl("/admin/api/stream", emptyList()), token, current, connected, invalidate)
    }

    fun close() {
        streamHttp?.close()
        http.close()
    }

    override fun toString(): String =
        "AdminClient(baseUrl=$baseUrl, hasToken=$hasToken)"
}

/** 宽松读取：服务端新增字段不该把已发布的客户端打成解析失败。 */
val AdminJson: Json = Json {
    ignoreUnknownKeys = true
}
