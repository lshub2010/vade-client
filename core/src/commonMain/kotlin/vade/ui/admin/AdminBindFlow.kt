/*
 * B8 · `/admin/bind` 的 HTTP 流程：绑定 URI / 手输 ticket → hello → 信封 → 设备凭据。
 *
 * 这一层只做**协议编排**，不碰 UI、不碰相机、不落盘（token 存取在 `AdminTokenStore.kt`）。
 * 加解密全部委托给 B7 的 [AdminBindCrypto]，本文件不出现任何密钥字节运算。
 *
 * ## 两跳（core 的契约，逐行对照）
 *
 * ```
 * ① POST /admin/bind/info
 *      header  x-bind-ticket: <26 字符 ticket>      （ticket 不在 body！）
 *      body    {}                                   （preauth_gate 要求 POST 是 application/json）
 *    → { core_pub, fp8, kex_pub, challenge, setup_required, expires_at, hello_sig }
 *
 * ② POST /admin/bind
 *      body    { ticket, eph_pub, nonce, ct }       （外层明文，`buildBindPayload` 已封好）
 *    → { device_id, label, access_token, refresh_token, refresh_jti, expires_in, mode, csrf_token }
 * ```
 *
 * `core/vade/admin/app.py:1176-1195`（info）、`:1197-1226`（bind），信封格式见
 * `core/vade/admin/bind.py:167-310`。
 *
 * ## 三条容易踩的线
 *
 * 1. **`Host` 与 `Content-Type` 是 `preauth_gate` 的硬要求**（`app.py:1010-1040`）：Host 必须等于
 *    core 配置的 `core.admin_host`（我们直接用 URI 里的 `h` 拼 base URL，不替换 host）；
 *    所有 POST 必须是 `application/json`；**不要加 `Origin`** —— 非 loopback 的 Origin 会被
 *    `ORIGIN_MISMATCH` 拒掉，而裸 HTTP 客户端本来也不需要它（preauth 只校验“如果带了”）。
 * 2. **AAD 里的 fp8 / challenge / kex_pub 必须来自 info 响应**，不是 URI。core 用
 *    `ctx.identity.fp8` 和本次 hello 的 `session["kex_public"]` 算 AAD（`bind.py:315-334`）。
 *    URI 里的 `fp` 只用来**比对**：不一致就是 `BIND_FINGERPRINT_MISMATCH`（schema/device-bind.json
 *    把它定义为客户端侧错误），此时一个字节都不该再发。
 * 3. **错误码不互相折叠**：`BIND_CLOCK_SKEW`（改系统时间）、`BIND_DEVICE_LIMIT`（去删设备）、
 *    `BIND_SETUP_LOCKED`（重试）、`BIND_KEY_UNSUPPORTED`（换 alg）的下一步完全不同，
 *    映射见 [BindError]。
 *
 * ## 本棒不做的
 *
 * - **相机 / 二维码解码**：本仓零相机依赖，三端实现也完全不同。输入是**文本**（粘贴 URI，
 *   或手输 26 字符 ticket —— core 的字母表 `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` 排除了
 *   0/O/1/I，本来就是为手输设计的）。
 * - **`hello_sig` 验签**：它需要 Ed25519 验签原语，B7 只做了 P-256 签名。当前的信任锚是
 *   URI 里 `fp` 与 info 响应的比对（仅 URI 路径）；手输 ticket 路径没有 fp 可钉，只剩 TLS。
 *   这是一个已知缺口，见报告，不要假装已经验过。
 * - **token 刷新 / 撤销**：`/admin/api/token/refresh` 需要设备签名，属于后续批次。
 */
package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EdDSA
import dev.whyoleg.cryptography.algorithms.SHA256
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import vade.ui.protocol.platformHttpClient

// ------------------------------------------------------------------ 常量（契约）
/** URI 前缀；core 只会发这一种（`core/vade/admin/setup.py:301`）。 */
private const val BIND_URI_PREFIX = "vade://bind?"

/** `fp8 = SHA-256(core_pub)[:16]`（`identity.py:92`）：16 个 hex 字符，不是 8 个。 */
private const val FP8_LENGTH = 16

/** ticket 长度（`bind.py:71` 的 `TICKET_LEN`；与 [AdminBindCrypto.TICKET_LEN] 同一个值）。 */
private const val TICKET_LENGTH = AdminBindCrypto.TICKET_LEN

/** `core_pub` 是 Ed25519 raw 公钥（`identity.py:50-56`），32 字节。 */
private const val ED25519_PUBLIC_KEY_LEN = 32

/** `hello_sig` 是 Ed25519 签名，64 字节。 */
private const val ED25519_SIGNATURE_LEN = 64

/**
 * `hello_sig` 消息的第一段（`core/vade/admin/identity.py:24` 的 `HELLO_PREFIX`）。
 * 逐字复制 —— 多一个空格签名就验不过。
 */
private const val HELLO_PREFIX = "vade-bind-hello-v1"

/**
 * core 的 ticket 字母表（`bind.py:95`）：大写字母去掉 `I` / `O`，数字去掉 `0` / `1`。
 * 手输时最容易混淆的四个字符被排除，所以手动输入是**一等路径**，不是降级方案。
 */
private const val TICKET_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** `POST /admin/bind/info`（`app.py:1176`）。 */
private const val PATH_BIND_INFO = "/admin/bind/info"

/** `POST /admin/bind`（`app.py:1197`）。 */
private const val PATH_BIND = "/admin/bind"

/** ticket 走 header，**不在 body**（`app.py:1178` 的 `request.headers.get("x-bind-ticket")`）。 */
private const val HEADER_BIND_TICKET = "x-bind-ticket"

/** 默认设备标签，与 core 的 `payload.get("label") or "device"` 一致（`bind.py:219`）。 */
private const val DEFAULT_DEVICE_LABEL = "device"

// ---------------------------------------------------------------- 输入：URI / ticket
/**
 * 一条 `vade://bind` URI 的三个有效载荷字段（`setup.py:301`）：
 *
 * ```
 * vade://bind?h=<admin_host>&fp=<fp8>&t=<ticket>&v=1
 * ```
 *
 * [host] 是**规范化后的** `host:port`：`h` 允许省略端口（补 core 的默认 8444）、允许
 * `[::1]` 形式的 IPv6、host 字母统一小写；[fp8] 统一小写（hex 大小写不敏感）。URI 里的
 * `h` 是明文 host，不带 scheme —— 管理面默认 TLS，所以连接默认 `https`（见
 * [AdminBindFlow.bind] 的 `scheme` 参数）。
 *
 * tls 是独立于身份指纹的传输 pin。保留它直到校验；不支持 pin 的客户端不能静默忽略。
 */
data class BindUri(
    /** `host:port`（端口永远显式；IPv6 保留方括号）。 */
    val host: String,
    /** 16 位小写 hex = `SHA-256(core_pub)[:16]`。 */
    val fp8: String,
    /** 26 字符 ticket（已过 [normalizeTicket]）。 */
    val ticket: String,
    /** 只能是 [BIND_URI_VERSION]。 */
    val version: Int,
    val tlsPin: String? = null,
) {
    /**
     * ticket 是单次凭据（10 分钟、用后即废），但仍不该进日志/崩溃上报。
     * `data class` 的默认 `toString()` 会原样打出来，所以这里显式覆盖。
     */
    override fun toString(): String =
        "BindUri(host=$host, fp8=$fp8, ticket=<redacted>, version=$version)"
}

/** 当前唯一支持的 URI 版本（`v=1`）。 */
const val BIND_URI_VERSION: Int = 1

/**
 * 用户粘贴的内容的两种合法形态。
 *
 * 为什么不是一个“host 可空”的 [BindUri]：手输 ticket 时**根本不知道 host**，它的 host 来自
 * 用户另外填写的管理面地址；把 `host = null` 塞进 [BindUri] 会让每个调用点都多一次空判断，
 * 而且 `BindUri(host = null)` 这种东西本身就不该存在。用 sealed 类型把两条路分开，
 * [AdminBindFlow.bind] 的两条入口也就不会互相污染。
 */
sealed interface BindInput {

    /** 完整的 `vade://bind?...`：host / fp8 / ticket 都来自同一个二维码。 */
    data class FromUri(val uri: BindUri) : BindInput

    /** 只有一个 ticket：host 与 scheme 由调用方另行提供（手动输入路径）。 */
    data class TicketOnly(val ticket: String) : BindInput {
        /** 同 [BindUri.toString]：ticket 不进日志。 */
        override fun toString(): String = "TicketOnly(ticket=<redacted>)"
    }
}

/**
 * 解析 `vade://bind?h=…&fp=…&t=…&v=1`（`core/vade/admin/setup.py:301`）。
 *
 * 合法时返回**规范化后**的 [BindUri]，任何一处不合法都返回 `null`（不猜、不修补）：
 *  - scheme / authority 不是 `vade://bind`（大小写不敏感），或没有 `?`；
 *  - 缺 `h` / `fp` / `t` / `v` 任意一项，或同一参数出现两次；
 *  - `v` 不是字面量 `1`（`v=01` 也拒绝 —— schema 是 `const: "1"`）；
 *  - `h` 不是合法的 `host[:port]`（复用 [parseAdminEndpoint]：缺端口补 8444，IPv6 必须
 *    带方括号，纯数字 host 拒绝）；
 *  - `fp` 不是 16 个 hex 字符（大写会规范成小写）；
 *  - `t` 不是 26 个 ticket 字母表字符（大小写、空格、连字符的宽容处理见 [normalizeTicket]）。
 *
 * **只接受 URI**。直接粘贴的 26 字符 ticket 请走 [parseBindInput] —— 或者先把用户输入交给
 * [parseBindInput] 让它分流。
 */
fun parseBindUri(text: String): BindUri? {
    val trimmed = text.trim()
    if (!trimmed.startsWith(BIND_URI_PREFIX, ignoreCase = true)) return null
    val query = trimmed.substring(BIND_URI_PREFIX.length)
    if (query.isEmpty()) return null

    // 不做 percent-decode：core 拼 URI 时不做 encode（h/fp/t 都是 URI 安全字符），
    // 手工输入也不需要。多一层解码只会让 `%26` 这类输入产生意外的参数切分。
    val params = LinkedHashMap<String, String>()
    for (part in query.split('&')) {
        if (part.isEmpty()) return null
        val separator = part.indexOf('=')
        if (separator <= 0) return null
        val key = part.substring(0, separator)
        if (params.containsKey(key)) return null
        params[key] = part.substring(separator + 1)
    }

    if (params["v"] != BIND_URI_VERSION.toString()) return null
    val host = params["h"]?.let(::canonicalHost) ?: return null
    val fp8 = params["fp"]?.let(::canonicalFp8) ?: return null
    val ticket = params["t"]?.let(::normalizeTicket) ?: return null
    val pin = params["tls"]
    if (pin != null && !Regex("[0-9a-f]{16}").matches(pin)) return null
    return BindUri(host = host, fp8 = fp8, ticket = ticket, version = BIND_URI_VERSION, tlsPin = pin)
}

/**
 * 用户输入的统一入口：先按 URI 解析，失败再按 ticket 解析。
 *
 * UI 只有一个输入框（“粘贴邀请链接或输入 26 位码”），所以分流必须在一处发生：URI 的成功
 * 路径拥有 host + fp8，ticket 路径只有 ticket，host 由管理面地址输入框提供。
 * 两者都不匹配 → `null`。
 */
fun parseBindInput(text: String): BindInput? {
    parseBindUri(text)?.let { return BindInput.FromUri(it) }
    val ticket = normalizeTicket(text) ?: return null
    return BindInput.TicketOnly(ticket)
}

/**
 * 把用户输入的 ticket 归一化：**去掉所有空白与 `-`，转大写**，再按 core 的字母表与长度校验。
 *
 * ```
 * "abcd 2345-efgh-6789-jklm-2345-pq" → "ABCD2345EFGH6789JKLM2345PQ"
 * ```
 *
 * 非法字符（包括被 core 排除的 `0` / `O` / `1` / `I`，以及任何标点）返回 `null`；长度不是
 * 26 也返回 `null`。只做“形式”归一化，不猜用户想输的是哪个字符 —— `0` 到底是 `O` 还是零，
 * 猜错就是一次无谓的失败绑定（还会消耗一次密码尝试的限流额度）。
 */
fun normalizeTicket(input: String): String? {
    // 先按 **ASCII** 校验，再转大写 —— 顺序不能反。
    //
    // `String.uppercase()` 不是逐字符等长映射：`ß`（U+00DF）会变成 `SS`（1→2），
    // `ﬁ` 会变成 `FI`，土耳其无点 `ı` 会变成 `I`。先 uppercase 再查长度/字母表，等于让
    // 这些字符**扩展成合法 ticket**：24 个合法字符 + 一个 `ß` 是 25 字符，转大写后凑满
    // 26 位并通过字母表检查（已用 kotlinc 实跑确认：`ABCD…2345ß` → `ABCD…2345SS`）。
    // 那会让用户粘进一个非法输入却静默绑定到另一个 ticket 上。
    //
    // 所以：只接受 `[A-Za-z0-9]`，转大写后再验长度与字母表。小写 `a-z` 是唯一允许的
    // 非字母表字符（手工输入常打小写），由 `uppercase()` 收敛。
    val compact = buildString(input.length) {
        for (ch in input) {
            if (ch.isWhitespace() || ch == '-') continue
            if (ch !in 'A'..'Z' && ch !in 'a'..'z' && ch !in '0'..'9') return null
            append(ch)
        }
    }.uppercase()
    if (compact.length != TICKET_LENGTH) return null
    if (compact.any { it !in TICKET_ALPHABET }) return null
    return compact
}

// ---------------------------------------------------------------- 结果与错误
/**
 * 绑定失败的**原因**，一个 core 错误码一条（外加本层补的两种）。
 *
 * 不合成一个 `message` 字符串的理由和 [AdminResult] 一样：下一步动作不同。
 *  - [Unauthorized] — 密码错 / ticket 未知过期已用 / 信封或签名验不过。core **故意**不区分
 *    原因（`bind.py:408-411`），所以这里也不能假装能区分；重试前先检查 ticket 与密码。
 *  - [ClockSkew] — `ts` 偏离 core 超过 ±120s（`bind.py:210-215`）。改系统时间，不要重试。
 *  - [DeviceLimit] — 已有 5 台设备（`bind.py:254`）。先去管理面删设备。
 *  - [SetupLocked] — 首次初始化时另一会话正在提交（`bind.py:264`，423 可重试）。
 *  - [KeyUnsupported] — 公钥形状 / alg 不对（`bind.py:347-362`）。是本端的 bug。
 *  - [Overloaded] / [AuthFailed] — 限流（429 / 登录限流）。
 *  - [OriginMismatch] — Host / Origin 被 `preauth_gate` 拒绝（`app.py:1010-1040`）；
 *    通常意味着 `h` 与 core 的 `core.admin_host` 不一致。
 *  - [FingerprintMismatch] — URI 里的 `fp` 与 `/admin/bind/info` 返回的 `fp8` 不一致。
 *    这是**客户端侧**判定（schema/device-bind.json 的 `BIND_FINGERPRINT_MISMATCH`），
 *    发现时不会发出第二个请求。
 *  - [Network] — 传输层失败（连不上 / 超时 / 连接被重置）。**能不能重试看它的 `stage`**：
 *    `BeforeBind`（`/admin/bind` 从未发出：连不上、`bind/info` 超时或首跳应答读到一半断掉、
 *    设备密钥生不出来）可以重试 —— ticket 一定没被消费。但这一跳**不等于**「core 没看到」，
 *    所以文案不许说「没连上」，见 [Network.Stage]；
 *    `AfterBindSent`（`/admin/bind` 已发出、响应丢了）是**结果未知**，不能直接重试 —— 那个码
 *    可能已经被 core 消费掉，再点一次只会得到「码已用过」这种误导报错。见 [Network]。
 *  - [BoundButUnreadable] — core 用 **2xx** 回答了 `/admin/bind`（ticket 已消费、设备已登记、
 *    token 已签发），但响应体读不出会话，本机没存下凭据。**这不是一次失败的绑定**，用户该做
 *    的是去管理面删掉那台已登记的设备，而不是去查地址 / 换服务。首绑（`setupRequired`）时
 *    密码也已经在 core 侧生效 —— 见该类型的 KDoc。
 *  - [Protocol] — 服务端响应不符合契约（且**没有**发生绑定，例如 `bind/info` 那一跳），或本层的
 *    本地前置条件不满足（ticket / host / key 形状）。`code` 是 core 返回的原始码（如果有），
 *    便于排障。
 */
sealed interface BindError {

    data object Unauthorized : BindError

    data object ClockSkew : BindError

    data object DeviceLimit : BindError

    data object SetupLocked : BindError

    data object KeyUnsupported : BindError

    data object Overloaded : BindError

    data object AuthFailed : BindError

    data object OriginMismatch : BindError

    data object FingerprintMismatch : BindError

    /**
     * `INVALID_ARGUMENT`（`schema/errors.json:12`，HTTP 400）—— 请求体形状/内容不合法。
     *
     * core 会在这个码下面抛的具体场景：`bind.py:370` 解不开信封、`app.py:789-796` body 不是
     * JSON object、`app.py:1533` 有未知字段。**都是「客户端发错了」，重试没用**，得先修
     * 请求或升级版本。
     *
     * 单独一条而不是并进 [Protocol]：`Protocol` 表示「响应不符合契约」（可能是对方的问题），
     * 而这个是「我们发的东西被明确拒绝」（大概率是我们自己的问题），排查方向相反。
     */
    data object InvalidArgument : BindError

    /**
     * 传输层失败；[message] 已截断到 core 的错误文案上限（300），不含任何凭据。
     *
     * [stage] 是**这个错误签名里最重要的一个字**：它决定用户能不能直接重试。
     *
     * 两跳的含义完全不同，而传输层失败本身长得一模一样（`connection reset` / 超时 / 读 body
     * 失败）：
     *
     * - [Stage.BeforeBind] —— `POST /admin/bind` **从未发出**，所以 ticket 一定没被消费，重试是
     *   安全的。但这一跳**不等于**「core 什么都没看到」：它同时装得下四种情况 —— 连不上、
     *   `bind/info` 超时（连上了但没回）、首跳的状态行收到了而 body 读到一半断了、设备密钥压根
     *   没生成出来。后三种里 core 都明确应答过，或者与网络无关，所以文案只说「这次请求没能
     *   完成」，不替 core 下「没连上」的结论（见 `adminBindErrorHeadline`）。
     * - [Stage.AfterBindSent] —— `POST /admin/bind` **已经发出**，响应在回程丢了。core 可能已经
     *   消费掉 ticket、把这台设备登记进 5 台上限里。此时「重试」会拿一个已用掉的码去撞
     *   `BIND_UNAUTHORIZED`，页面就会说「密码不对，或者这个码已经用过 / 过期了」—— 用户拿着
     *   完全正确的密码和码被告知二者之一有问题。这是 B9 那轮 P1-1 要消灭的那种误导（「结果
     *   未知」被说成「确定失败」），所以这一跳必须单独一个阶段。
     *
     * 没有默认值：每个构造点都被迫回答「这一跳发出去了没有」。默认成 [Stage.BeforeBind] 会让
     * 以后新加的一处静默地说「重试安全」，而错的那一侧正好是最贵的一侧。
     */
    data class Network(val message: String, val stage: Stage) : BindError {

        /** 失败发生在哪一跳。见 [Network] 的 KDoc。 */
        enum class Stage {
            /**
             * `/admin/bind` 从未发出：这一跳**不消费 ticket**，所以重试是安全的。
             *
             * **不表示**「没连上」：超时、首跳应答读到一半断掉、设备密钥生成失败都在这一类里，
             * 其中前两种 core 明明在（甚至还应答过）。见 [Network] 的 KDoc。
             */
            BeforeBind,

            /** `/admin/bind` 已发出：core 可能已经建了设备，重试会撞「码已用过」。 */
            AfterBindSent,
        }
    }

    /**
     * **core 说绑定成功了（2xx），但本机读不懂它的回复**：token 在 core 侧已经签发，本机却
     * 没有拿到 —— 所以这台设备现在在本机用不了。
     *
     * ## 为什么必须与 [Protocol] 分开
     *
     * 两者的「谁成功了」正好相反：
     *
     * - [Protocol] —— 响应不符合契约，且**绑定没有发生**（`bind/info` 那一跳，或服务端返回了
     *   错误码）。用户该查地址 / 版本，重来一次不会撞上「码已用过」。
     * - [BoundButUnreadable] —— `/admin/bind` 返回了 **2xx**。按 core 的契约，这表示 ticket 已
     *   被消费、这台设备已登记进 5 台上限里、token 已签发；只是客户端这一段（字段缺失 / 类型
     *   不对 / 客户端版本旧）解析不出会话。**绑定本身成功了**。
     *
     * 把它塞进 [Protocol] 会让页面上出现「绑定没有成功 / 确认这个地址上跑的是 Vade core」——
     * 两句都是假的：设备已经绑上了，用户会去查一个根本没问题的地址；下次他拿同一个码重试，
     * 只会得到「码已用过」。与 B12 修掉的 `AfterBindSent` 是同一类误导，只是这一次 core 的
     * 回复**到了**，只是读不懂。
     *
     * [detail] 是解析失败的本地原因（已被截到 300 字符，不含任何凭据），给排障用。刻意不复用
     * [Protocol] 加一个 `boundAtCore: Boolean` 之类的标志位：那个标志在每个 `when` 里都有一个
     * 「忘记检查」的默认值，而漏掉一处的代价正好是把「已绑定」说成「没有成功」。新增一个类型
     * 会让编译器点名每一处必须回答的分支。
     *
     * ## [setupRequired]：首绑时密码**已经生效**
     *
     * `setup_required = true` 的那一次绑定，core 在设备入册**之前**就把密码写进了 `admin.json`
     * —— `bind.py:279-283` 先 `begin_initialize_bound`（第 281 行）再 `devices.add`（第 284
     * 行），否则设备会指向一个还不存在的管理员。回滚只覆盖入册 / 发 token 抛异常的那条路
     * （`bind.py:292-296` 的 `_rollback`），而 2xx 说明整笔事务已经跑完、根本没回滚。
     *
     * 所以本机读不懂 2xx 回复时，用户**刚输入的密码已经是这台 core 的管理员密码**：他以为
     * 「没绑上，换个密码再试」，下一个密码却会被 core 按 step-up 与旧密码比对，得到
     * 「密码不对」。这个事实不能由文案自己猜 —— `setup_required = false`（step-up）时用户输的是
     * 已有密码，密码**没变**，说「密码已生效」就是假消息。所以它和 [detail] 一样是构造时必须
     * 回答的字段，**没有默认值**。
     */
    data class BoundButUnreadable(
        val detail: String,
        /** `bind/info` 报的 `setup_required`：`true` = 这次绑定额外设定了管理员密码。 */
        val setupRequired: Boolean,
    ) : BindError

    /** 契约不符 / 本地前置条件不满足。`code` 只在服务端给过错误码时非空。 */
    data class Protocol(val code: String?, val message: String) : BindError
}

/** [AdminBindFlow.bind] 的结局。 */
sealed interface BindResult {

    /** 绑定成功；[session] 里的 token 可以交给 `AdminTokenStore` 保存。 */
    data class Success(val session: BindSession) : BindResult

    /** 失败；[error] 是下一步动作的依据。 */
    data class Failure(val error: BindError) : BindResult
}

/**
 * `POST /admin/bind` 成功响应的客户端形态（`app.py:1219-1226` + `auth.SessionStore.issue`）。
 *
 * ## token 永远不进 [toString]
 *
 * 这是个 `data class`，默认 `toString()` 会把三个凭据字段原样打出来 —— 只要有人
 * `println(session)` 或把它塞进日志/崩溃上报，token 就泄漏了。所以这里**显式覆盖**
 * [toString]，只保留 `deviceId` / `label` / `expiresIn` 这些非秘密字段。
 * 字段本身仍是 `val`：调用方要发给 [AdminTokenStore] 或 `AdminClient`。
 */
data class BindSession(
    val deviceId: String,
    val label: String,
    /** `acc_…`，Bearer token（`auth.py:463`）。 */
    val accessToken: String,
    /** `ref_…`，刷新用（本棒不刷新，只存）。 */
    val refreshToken: String,
    /** access token 的有效期（秒），core 默认 900。 */
    val expiresIn: Long,
    /** CSRF token；浏览器模式才用得上，device 模式先存着。 */
    val csrfToken: String,
    /**
     * 这次绑定是不是**首次初始化**（`bind.py:231-257` 的 `setup_required`）。
     *
     * `true` = 刚设定了管理员密码；`false` = 用已有密码做了一次 step-up。UI 据此决定
     * 提示语，别把「设密码」和「验证密码」混成一句。
     */
    val setupRequired: Boolean = false,
) {
    override fun toString(): String =
        "BindSession(deviceId=$deviceId, label=$label, expiresIn=${expiresIn}s, " +
            "accessToken=<redacted>, refreshToken=<redacted>, csrfToken=<redacted>)"
}

// ---------------------------------------------------------------- 流程
/**
 * B8 · `/admin/bind` 的两跳 HTTP 流程。
 *
 * ```kotlin
 * val flow = AdminBindFlow()                       // 生产：platformHttpClient()
 * when (val input = parseBindInput(pasted)) {
 *     is BindInput.FromUri -> flow.bind(input.uri, password, keys)
 *     is BindInput.TicketOnly -> flow.bind(
 *         host = AdminEndpointPrefs.endpoint()?.baseUrl?.substringAfter("://") ?: "127.0.0.1:8444",
 *         ticket = input.ticket,
 *         password = password,
 *         deviceKeyPair = keys,
 *     )
 * }
 * ```
 *
 * ## 依赖注入
 *
 * [http] 与 [AdminClient] 同一个形状：默认 [platformHttpClient]（桌面 CIO/OkHttp、Android
 * OkHttp、Wasm fetch），测试注入 `MockEngine`。[nowSeconds] 是 `ts` 的来源，测试钉死它
 * 以断言内层 JSON；生产用 `kotlin.time.Clock`。
 *
 * [close] 会关闭 [http]；注入的 client 如需复用，不要调。
 *
 * ## 不缓存任何东西
 *
 * 临时 X25519 私钥在 [AdminBindCrypto.buildBindPayload] 内部生成即丢；本类只持有注入的
 * HTTP client 与时钟。绑定成功后 token 的持久化是调用方（[AdminTokenStore]）的决定。
 */
class AdminBindFlow(
    private val http: HttpClient = platformHttpClient(),
    private val json: Json = AdminJson,
    private val nowSeconds: () -> Long = ::epochNowSeconds,
) {

    /**
     * URI 路径：host / fp8 / ticket 都来自同一个二维码。
     *
     * 等价于 [bind] 的主重载，`expectedFp8 = uri.fp8` —— 响应里的 `fp8` 必须与二维码里的一致，
     * 否则 [BindError.FingerprintMismatch]，且不会再发 `POST /admin/bind`。
     */
    suspend fun bind(
        uri: BindUri,
        password: String,
        deviceKeyPair: AdminBindCrypto.DeviceKeyPair,
        scheme: String = AdminEndpoint.SCHEME_HTTPS,
        label: String = DEFAULT_DEVICE_LABEL,
        hardwareBacked: Boolean = false,
    ): BindResult = if (uri.tlsPin != null) protocol("带证书指纹的邀请需在原生管理入口核验") else bind(
        host = uri.host,
        ticket = uri.ticket,
        password = password,
        deviceKeyPair = deviceKeyPair,
        expectedFp8 = uri.fp8,
        scheme = scheme,
        label = label,
        hardwareBacked = hardwareBacked,
    )

    /**
     * 手输 ticket 路径（也接受 URI 路径拆开后的字段）。
     *
     * @param host URI 里的 `h` 或用户填的管理面 `host[:port]`；缺端口补 8444。
     * @param ticket 26 字符 ticket；这里会再跑一次 [normalizeTicket]，所以带空格/连字符/
     *   小写也能用（UI 不必先归一化）。
     * @param expectedFp8 URI 里的 `fp`；手输 ticket 时为 `null`（没有可钉的指纹，只剩 TLS）。
     * @param scheme 管理面协议，只能是 `http` / `https`。默认 `https`：core 对非 loopback
     *   的 admin 面**强制 TLS**（`admin/server.py:70-86`），二维码通常就是给另一台设备用的。
     *
     * 步骤与失败点：
     *  1. 本地校验（ticket / scheme / fp8 / password / 设备密钥形状）→ [BindError.Protocol]；
     *  2. `POST /admin/bind/info` → 传输失败 [BindError.Network]（stage = `BeforeBind`），非 2xx 按错误码映射；
     *  3. [BindError.FingerprintMismatch]（仅在给了 `expectedFp8` 时）；
     *  4. [AdminBindCrypto.buildBindPayload] 封包（本地失败 → [BindError.Protocol]）；
     *  5. `POST /admin/bind` → 同样的错误映射；2xx 解析成 [BindSession]。传输失败是
     *     `Stage.AfterBindSent`（**结果未知**，ticket 可能已被消费）；2xx 但解析失败是
     *     [BindError.BoundButUnreadable]（core **已经**绑上了，只是本机没拿到凭据；首绑时
     *     密码也已经在 core 侧生效，见该类型的 `setupRequired`）。
     */
    suspend fun bind(
        host: String,
        ticket: String,
        password: String,
        deviceKeyPair: AdminBindCrypto.DeviceKeyPair,
        expectedFp8: String? = null,
        scheme: String = AdminEndpoint.SCHEME_HTTPS,
        label: String = DEFAULT_DEVICE_LABEL,
        hardwareBacked: Boolean = false,
    ): BindResult {
        // ---- 1. 本地前置条件：在发第一个请求之前全部拒掉 -------------------------
        val normalizedTicket = normalizeTicket(ticket)
            ?: return protocol("ticket 必须是 $TICKET_LENGTH 个字符（字母表 $TICKET_ALPHABET）")
        val normalizedScheme = scheme.trim().lowercase()
        if (normalizedScheme != AdminEndpoint.SCHEME_HTTP &&
            normalizedScheme != AdminEndpoint.SCHEME_HTTPS
        ) {
            return protocol("scheme 只支持 http / https，收到 '$scheme'")
        }
        // `http` 只允许回环。
        //
        // 信封用的是 X25519 + AES-GCM，**本身不提供身份认证** —— 靠的是 `hello_sig` 钉住
        // kex_pub。但明文信道上攻击者可以整段替换响应（包括自洽伪造的 core_pub + fp8 +
        // hello_sig），此时客户端没有任何先验能识破；ticket-only 路径更是连 fp 都没有。
        // core 自己也拒绝在非回环地址上跑明文管理面（`server.py:70-86` 的 require_tls），
        // 所以这里和它对齐：远程必须是 https。
        //
        // 回环放行是因为「本机调试」是 core 官方支持的用法（`admin_host` 默认
        // `127.0.0.1`），且明文不出网卡。
        if (normalizedScheme == AdminEndpoint.SCHEME_HTTP && !isLoopbackHost(host)) {
            return protocol(
                "明文 http 只允许回环地址（127.0.0.1 / ::1 / localhost），'$host' 必须用 https",
            )
        }
        val rawPinnedFp8 = expectedFp8?.trim()?.takeIf { it.isNotEmpty() }
        val pinnedFp8 = if (rawPinnedFp8 == null) {
            null
        } else {
            canonicalFp8(rawPinnedFp8)
                ?: return protocol("fp8 必须是 $FP8_LENGTH 个 hex 字符")
        }
        if (password.isEmpty()) return protocol("password 不能为空")
        if (deviceKeyPair.publicKeyRaw.size != AdminBindCrypto.P256_PUB_KEY_LEN ||
            deviceKeyPair.publicKeyRaw[0] != AdminBindCrypto.UNCOMPRESSED_POINT_TAG ||
            deviceKeyPair.privateKeyRaw.size != AdminBindCrypto.P256_COORD_LEN
        ) {
            return protocol("设备密钥形状不对（需要 65B 未压缩点 + 32B 私钥标量）")
        }
        val endpoint = parseAdminEndpoint(host)
            ?: return protocol("admin host 不合法：'$host'")
        val baseUrl = endpoint.copy(scheme = normalizedScheme).baseUrl

        // ---- 2. POST /admin/bind/info ------------------------------------------
        // 这一跳失败 = core **没看到 ticket**（ticket 只在 header 里，且这一跳不消费它）：
        // 什么都没发生，标 BeforeBind，用户可以直接重试。
        val info = when (val outcome = post(baseUrl, PATH_BIND_INFO, normalizedTicket, "{}")) {
            is HttpOutcome.Transport -> return BindResult.Failure(
                BindError.Network(outcome.message, BindError.Network.Stage.BeforeBind),
            )
            is HttpOutcome.Ok -> {
                if (outcome.status !in 200..299) {
                    return BindResult.Failure(errorOf(outcome.status, outcome.text))
                }
                try {
                    parseInfo(outcome.text, normalizedTicket, host)
                } catch (failure: ProtocolFailure) {
                    return protocol(failure.detail)
                }
            }
        }

        // ---- 3. 指纹钉：URI 的 fp 必须等于 core 报的 fp8 -------------------------
        if (pinnedFp8 != null && pinnedFp8 != info.fp8) {
            return BindResult.Failure(BindError.FingerprintMismatch)
        }

        // ---- 4. 封包（AAD 用 info 的 fp8 / challenge / kex_pub） -----------------
        val payload = try {
            AdminBindCrypto.buildBindPayload(
                fp8 = info.fp8,
                ticket = normalizedTicket,
                password = password,
                deviceKeyPair = deviceKeyPair,
                challenge = info.challenge,
                kexPub = info.kexPub,
                ts = nowSeconds(),
                label = label,
                hardwareBacked = hardwareBacked,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return protocol("无法生成绑定信封：${t.message ?: t.toString()}")
        }
        val body = buildJsonObject {
            for ((key, value) in payload.toJsonObject()) put(key, value)
        }.toString()

        // ---- 5. POST /admin/bind ----------------------------------------------
        // 这一跳失败和上一跳**不是一回事**：请求已经发出去了，core 可能已经消费掉 ticket、
        // 登记了设备，只是响应在回程丢了（连接重置 / `bodyAsText()` 失败 / socket reset）。
        // 标 AfterBindSent：结果未知，不能对用户说「重试」—— 见 [BindError.Network] 的 KDoc。
        return when (val outcome = post(baseUrl, PATH_BIND, ticketHeader = null, body = body)) {
            is HttpOutcome.Transport -> BindResult.Failure(
                BindError.Network(outcome.message, BindError.Network.Stage.AfterBindSent),
            )
            is HttpOutcome.Ok -> {
                if (outcome.status !in 200..299) {
                    BindResult.Failure(errorOf(outcome.status, outcome.text))
                } else {
                    try {
                        BindResult.Success(parseSession(outcome.text, info.setupRequired))
                    } catch (failure: ProtocolFailure) {
                        // 走到这里时 core **已经绑成功了**：2xx 意味着 ticket 已消费、设备已登记
                        // （占掉 5 台上限之一）、token 已签发。只是客户端读不懂响应体（字段缺失 /
                        // 类型不对 / 版本旧），所以本机没有凭据。报成 Protocol 会让页面说「绑定
                        // 没有成功 / 确认是不是 Vade core」—— 两句都是假的，且用户下次拿同一个
                        // 码重试只会得到「码已用过」。见 [BindError.BoundButUnreadable]。
                        //
                        // `info.setupRequired` 必须一起带下去：首绑时 core 在设备入册**之前**
                        // 就写下了 admin.json（`bind.py:279-283`），用户刚输入的密码已经生效；
                        // step-up 时密码没变。两版文案不能互相顶替。
                        BindResult.Failure(
                            BindError.BoundButUnreadable(
                                detail = failure.detail.take(300),
                                setupRequired = info.setupRequired,
                            ),
                        )
                    }
                }
            }
        }
    }

    /** 关闭底层 [http]。注入的 client 如需复用，不要调用。 */
    fun close() {
        http.close()
    }

    override fun toString(): String = "AdminBindFlow"

    // ------------------------------------------------------------- info 解析
    /**
     * `POST /admin/bind/info` 的 200 响应（`app.py:1189-1195`）。
     *
     * 七个必需字段全部校验（schema/device-bind.json 的 `required`）。`core_pub` 用于两件事：
     * ① 自证 `fp8`（`fp8 = SHA-256(core_pub)[:16]`）；② 验 `hello_sig`，从而钉住
     * `kex_pub` / `challenge`。**`hello_sig` 是真验的**，不是只验形状。
     */
    private data class BindInfo(
        val fp8: String,
        val kexPub: ByteArray,
        val challenge: ByteArray,
        /**
         * `setup_required`（`bind.py:231-257`）：`true` = 首次初始化，密码是**新密码**；
         * `false` = 已有绑定，密码是**当前密码**（step-up）。两者的密码策略与 UI 文案完全不同，
         * 折叠成一个「成功」会让用户把一次笔误变成管理员密码。
         */
        val setupRequired: Boolean,
    )

    private suspend fun parseInfo(
        text: String,
        ticket: String,
        adminHost: String,
    ): BindInfo {
        val obj = text.asJsonObject("bind/info")
        // core_pub 必须解出来**并且**参与校验：`fp8 = SHA-256(core_pub)[:16]`
        // （`identity.py:92`）。只比 URI 的 fp 与响应里的 fp8 是**假指纹钉** —— 两个都是
        // 服务端可控字符串，攻击者同时伪造 fp8 和 kex_pub 就能过。真正的锚是 core_pub。
        val corePub = decodeBase64Field(obj, "core_pub", ED25519_PUBLIC_KEY_LEN)
        val fp8 = canonicalFp8(requireString(obj, "fp8"))
            ?: throw ProtocolFailure("bind/info 的 fp8 不是 $FP8_LENGTH 位 hex")
        // 自证：响应里的 fp8 必须真的是 core_pub 的哈希。不符说明响应被篡改（或不是 core）。
        val derivedFp8 = deriveFp8(corePub)
        if (derivedFp8 != fp8) {
            throw ProtocolFailure(
                "bind/info 的 fp8 与 core_pub 不符（core_pub 算出 $derivedFp8，响应声称 $fp8）—— " +
                    "响应可能被篡改",
            )
        }
        val kexPub = decodeBase64Field(obj, "kex_pub", AdminBindCrypto.X25519_KEY_LEN)
        val challenge = decodeBase64Field(obj, "challenge", AdminBindCrypto.CHALLENGE_LEN)
        val setupRequired = obj.requiredBoolean("setup_required")
        obj.requiredLong("expires_at")
        // ---- hello_sig：钉住 kex_pub / challenge 的那把锁 -------------------------
        //
        // `fp8` 只绑定 `core_pub`，**管不到 `kex_pub` 与 `challenge`**。没有这一步，
        // 能终止 TLS 的攻击者可以：转发真 core_pub / 真 fp8（指纹校验照样过）→ 只把
        // `kex_pub` 换成自己的 → 客户端把密码用攻击者的密钥加密 → 攻击者解出明文再
        // 用真 core 的 kex_pub 重封转发 → core 验签（签名是对 challenge 的，明文未变）
        // 通过并发放 token。已用探针实测这条链能解出密码。
        //
        // 签名消息严格按 `identity.py:50-56`：
        //   "vade-bind-hello-v1" / kex_pub_b64 / challenge_b64 / SHA256(ticket).hexdigest() / admin_host
        //   （段与段之间是一个 "\n"）
        // 注意三处易错点：
        //   · `kex_pub` / `challenge` 用**响应里的 base64 原文**，不是解码后的字节；
        //   · `ticket` 这里是 **hexdigest**（AAD 里用的才是 raw digest）；
        //   · `admin_host` 必须与 core 配置逐字一致 —— 所以 `BindUri.h` 不能小写化。
        val helloSignature = decodeBase64Field(obj, "hello_sig", ED25519_SIGNATURE_LEN)
        if (!verifyHelloSignature(corePub, helloSignature, ticket, adminHost, obj)) {
            throw ProtocolFailure(
                "bind/info 的 hello_sig 验不过 —— kex_pub / challenge / ticket / admin_host 中" +
                    "至少有一项不是那台 core 签的（疑似中间人）",
            )
        }
        return BindInfo(
            fp8 = fp8,
            kexPub = kexPub,
            challenge = challenge,
            setupRequired = setupRequired,
        )
    }

    // ----------------------------------------------------------- session 解析
    /**
     * `POST /admin/bind` 的 200 响应（`app.py:1219-1226`）。
     *
     * `refresh_jti` / `mode` 是给别的层用的（刷新、浏览器 CSRF），本层不读，缺了也不算错 ——
     * 客户端只要求自己真正会用的六个字段，未知字段一律忽略（[AdminJson] 的
     * `ignoreUnknownKeys` 纪律）。
     */
    private fun parseSession(text: String, setupRequired: Boolean): BindSession {
        val obj = text.asJsonObject("bind")
        return BindSession(
            deviceId = requireString(obj, "device_id"),
            label = requireString(obj, "label"),
            accessToken = requireString(obj, "access_token"),
            refreshToken = requireString(obj, "refresh_token"),
            expiresIn = obj.requiredLong("expires_in").also {
                if (it <= 0) throw ProtocolFailure("bind 的 expires_in 必须是正数，收到 $it")
            },
            csrfToken = requireString(obj, "csrf_token"),
            setupRequired = setupRequired,
        )
    }

    // ---------------------------------------------------------------- HTTP
    /** 一次 POST 的原始结果；传输失败与 HTTP 响应分开，避免把网络问题映射成协议问题。 */
    private sealed interface HttpOutcome {

        data class Ok(val status: Int, val text: String) : HttpOutcome

        data class Transport(val message: String) : HttpOutcome
    }

    /**
     * 发一个 JSON POST。
     *
     * [ticketHeader] 只有 `bind/info` 传（ticket 在 header）；`bind` 的 ticket 在 body 里，
     * 这里传 `null`，**不会**多带一个 header —— core 不收，带了也只是噪声。
     *
     * 不设 `Origin`：`preauth_gate` 只拒绝“带了但不匹配”的 Origin，本机裸客户端不该伪造
     * 一个浏览器头。`Host` 由 Ktor 从 URL 自动填，正好等于 URI 里的 `h`。
     */
    private suspend fun post(
        baseUrl: String,
        path: String,
        ticketHeader: String?,
        body: String,
    ): HttpOutcome {
        val response = try {
            http.request(baseUrl + path) {
                method = HttpMethod.Post
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                if (ticketHeader != null) header(HEADER_BIND_TICKET, ticketHeader)
                // Content-Type 只设 `contentType(...)` 这一处，**不要再写 `header(...)`**。
                //
                // core 的 `preauth_gate` 读的是 HTTP header（`app.py:1045`），而 Ktor 3.6.1
                // 的做法是：`contentType()` 把值放到 `body.contentType`，并在序列化时由引擎
                // 写成真正的请求头；**同时**默认 transform 会从 builder headers 里
                // `remove("Content-Type")`。所以再写一遍 `header(...)` 是死代码（实测
                // `headers keys = [Accept]`，`header=null body=application/json`）。
                // 线上能过是因为引擎把 `body.contentType` 发出去了，不是因为有那行 header。
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return HttpOutcome.Transport(t.message ?: t.toString())
        }

        return try {
            HttpOutcome.Ok(status = response.status.value, text = response.bodyAsText())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            HttpOutcome.Transport(t.message ?: "could not read response body")
        }
    }

    /**
     * core 的错误码 → [BindError]（schema/errors.json 的 http 列）。
     *
     * 先看 body 里的 `code`，再看 HTTP 状态兜底：core 的任何错误都带 body，但反向代理
     * / 网关可能只回一个状态码。**不做“模糊匹配”**：不认识的码就是 [BindError.Protocol]，
     * 并原样保留 code 供排障。
     */
    private fun errorOf(status: Int, text: String): BindError {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val code = obj?.stringField("code")
        val message = obj?.stringField("message")?.take(300)
        return when (code) {
            "BIND_UNAUTHORIZED" -> BindError.Unauthorized
            "BIND_CLOCK_SKEW" -> BindError.ClockSkew
            "BIND_DEVICE_LIMIT" -> BindError.DeviceLimit
            "BIND_SETUP_LOCKED" -> BindError.SetupLocked
            "BIND_KEY_UNSUPPORTED" -> BindError.KeyUnsupported
            "BIND_FINGERPRINT_MISMATCH" -> BindError.FingerprintMismatch
            "OVERLOADED" -> BindError.Overloaded
            "AUTH_FAILED" -> BindError.AuthFailed
            "ORIGIN_MISMATCH" -> BindError.OriginMismatch
            "INVALID_ARGUMENT" -> BindError.InvalidArgument
            // 未知码要原样保留（排障用），所以 400 兜底只在**没有 code** 时生效。
            null -> when (status) {
                400 -> BindError.InvalidArgument
                401 -> BindError.Unauthorized
                423 -> BindError.SetupLocked
                429 -> BindError.Overloaded
                else -> BindError.Protocol(code, message ?: "管理面返回 HTTP $status")
            }
            else -> BindError.Protocol(code, message ?: "管理面返回 HTTP $status")
        }
    }

    // ------------------------------------------------------------- internals
    /** 本地前置条件失败（不是服务端错误码）。 */
    private fun protocol(detail: String): BindResult.Failure =
        BindResult.Failure(BindError.Protocol(code = null, message = detail.take(300)))
}

// ---------------------------------------------------------------- 文本工具
/**
 * 解析阶段发现契约不符时抛它；在 [AdminBindFlow.bind] 里统一转换：`bind/info` 那一跳 →
 * [BindError.Protocol]（什么都没绑定），`bind` 的 2xx 响应 → [BindError.BoundButUnreadable]
 * （core 已经绑上了，本机没拿到凭据）。两者的区别见 [BindError.BoundButUnreadable]。
 */
private class ProtocolFailure(val detail: String) : Exception(detail)

/**
 * `host` 是不是回环（可带端口、IPv6 可带方括号）。
 *
 * 只认 `127.0.0.0/8`、`::1`、`localhost`。刻意**不**做 DNS 解析 —— 一个指向 127.0.0.1 的
 * 域名在解析前后可能被改，判断必须基于字面量。
 */
private fun isLoopbackHost(host: String): Boolean {
    val bare = host.trim().lowercase()
    val withoutBrackets = bare.removePrefix("[").substringBefore(']')
    val hostPart = if (bare.startsWith("[")) withoutBrackets else bare.substringBeforeLast(':', bare)
    return hostPart == "localhost" ||
        hostPart == "::1" ||
        hostPart == "0:0:0:0:0:0:0:1" ||
        (hostPart.startsWith("127.") && hostPart.removePrefix("127.").all { it.isDigit() || it == '.' })
}

/** 响应体必须是一个 JSON object；否则是 [ProtocolFailure]。 */
private fun String.asJsonObject(what: String): JsonObject = try {
    AdminJson.parseToJsonElement(this).jsonObject
} catch (t: Throwable) {
    throw ProtocolFailure("$what 的响应不是 JSON object")
}

/** 一个非空字符串字段。数字/布尔不算字符串（JSON 里 `"900"` 与 `900` 是两种契约）。 */
private fun JsonObject.stringField(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private fun requireString(obj: JsonObject, name: String): String =
    obj.stringField(name) ?: throw ProtocolFailure("响应缺字段 '$name'")

private fun JsonObject.requiredLong(name: String): Long =
    (this[name] as? JsonPrimitive)?.longOrNull ?: throw ProtocolFailure("响应缺数字字段 '$name'")

private fun JsonObject.requiredBoolean(name: String): Boolean =
    (this[name] as? JsonPrimitive)?.booleanOrNull ?: throw ProtocolFailure("响应缺布尔字段 '$name'")

/**
 * 标准 base64 → bytes，并校验长度。
 *
 * 用 `Base64.Default`（不是 URL-safe）：core 的 `_b64()` 是
 * `base64.b64decode(..., validate=True)`（`bind.py:419`），只认 `+/=`。响应侧 core 用
 * `base64.b64encode`，所以默认字母表就是唯一正确的那一个。
 */
private fun decodeBase64Field(obj: JsonObject, name: String, expectedSize: Int): ByteArray {
    val text = requireString(obj, name)
    val raw = try {
        Base64.Default.decode(text)
    } catch (t: Throwable) {
        throw ProtocolFailure("字段 '$name' 不是标准 base64")
    }
    if (raw.size != expectedSize) {
        throw ProtocolFailure("字段 '$name' 必须是 $expectedSize 字节，实际 ${raw.size}B")
    }
    return raw
}

/**
 * 用 `core_pub` 验 `hello_sig`，钉住 `kex_pub` / `challenge` / `ticket` / `admin_host`。
 *
 * ## 为什么这一步不可省
 *
 * `fp8` 是 `SHA-256(core_pub)`，只回答「对面是不是那台 core」；它**不覆盖信封公钥**。
 * 攻击者保留真 `core_pub` + 真 `fp8`（指纹校验照样通过），只把 `kex_pub` 换成自己的，
 * 就能解出密码 —— 这条链已用 MockEngine 探针实测跑通。
 *
 * ## 消息格式（`identity.py:50-56`，一个字节都不能漂）
 *
 * ```
 * "vade-bind-hello-v1" ‖ "\n" ‖ kex_pub_b64 ‖ "\n" ‖ challenge_b64 ‖ "\n"
 *                     ‖ SHA256(ticket).hexdigest() ‖ "\n" ‖ admin_host
 * ```
 *
 * 三处易错：
 *  - `kex_pub` / `challenge` 用**响应里的 base64 原文**，不是解码后的字节；
 *  - `ticket` 这里是 **hexdigest**（AAD 里用的是 raw digest，两者不同）；
 *  - `admin_host` 必须与 core 配置逐字一致。
 *
 * 用 B7 同一个 provider（桌面 JDK / Android BC / 浏览器 WebCrypto，三者都支持 Ed25519）。
 */
private suspend fun verifyHelloSignature(
    corePubRaw: ByteArray,
    signature: ByteArray,
    ticket: String,
    adminHost: String,
    info: JsonObject,
): Boolean {
    // 原文必须从 JSON 里取 base64 字符串，不能拿解码后的字节再编回去（编码不一定等价）。
    val kexPubB64 = requireString(info, "kex_pub")
    val challengeB64 = requireString(info, "challenge")
    val ticketHashHex = sha256Hex(ticket.encodeToByteArray())
    val message = listOf(HELLO_PREFIX, kexPubB64, challengeB64, ticketHashHex, adminHost)
        .joinToString("\n")
        .encodeToByteArray()
    return try {
        CryptographyProvider.Default.get(EdDSA)
            .publicKeyDecoder(EdDSA.Curve.Ed25519)
            .decodeFromByteArray(EdDSA.PublicKey.Format.RAW, corePubRaw)
            .signatureVerifier()
            .tryVerifySignature(message, signature)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        // provider 不可用 / 公钥不是合法 Ed25519 点 —— 一律当验签失败（fail closed）。
        false
    }
}

/** `SHA-256` 的十六进制小写形式；`hello_sig` 消息里的 ticket 用这个。 */
private suspend fun sha256Hex(input: ByteArray): String {
    val digest = CryptographyProvider.Default.get(SHA256).hasher().hash(input)
    return digest.toHexString()
}

/**
 * `fp8 = SHA-256(core_pub)[:16]`（`core/vade/admin/identity.py:92`）—— **客户端自己算**。
 *
 * 这是整个绑定流程唯一的身份锚：URI 里的 `fp` 来自二维码（用户信任的通道），而响应里的
 * `fp8` 是服务端自己写的。**只比这两个字符串等于没验** —— 中间人可以同时返回伪造的
 * `fp8` 与 `kex_pub`。必须拿响应里的 `core_pub` 重算一次，才能把「我连的是二维码里那台
 * core」这件事钉死。
 *
 * 用 B7 同一个 provider（桌面/Android = JDK 后端，浏览器 = WebCrypto），不引入新依赖。
 */
private suspend fun deriveFp8(corePubRaw: ByteArray): String {
    val digest = CryptographyProvider.Default.get(SHA256).hasher().hash(corePubRaw)
    return digest.toHexString().take(FP8_LENGTH)
}

/** 小写 hex；只给 [deriveFp8] 用，避免为一行转十六进制再引一个依赖。 */
private fun ByteArray.toHexString(): String {
    val digits = "0123456789abcdef"
    return buildString(size * 2) {
        for (byte in this@toHexString) {
            val value = byte.toInt() and 0xFF
            append(digits[value ushr 4])
            append(digits[value and 0x0F])
        }
    }
}

/** `fp8` 规范化：16 个 hex，大小写不敏感（hex 本身不区分），统一小写。 */
private fun canonicalFp8(text: String): String? {
    val value = text.trim().lowercase()
    if (value.length != FP8_LENGTH) return null
    if (value.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    return value
}

/**
 * URI 里的 `h` → 规范 `host:port`。
 *
 * 复用 [parseAdminEndpoint]（B6 的唯一地址解析器）：它已经处理了缺省端口 8444、IPv6
 * 方括号、非法 host、纯数字 host 等所有边界。`baseUrl` 的 `scheme://` 前缀直接剥掉，
 * 连接协议由 [AdminBindFlow.bind] 的 `scheme` 参数决定 —— URI 本身不带 scheme。
 */
private fun canonicalHost(text: String): String? {
    val endpoint = parseAdminEndpoint(text) ?: return null
    return endpoint.baseUrl.substringAfter("://")
}

/**
 * 当前 Unix 秒。
 *
 * `internal` 而不是 `private`：`AdminTokenStore` 也要用（算 token 过期），而 Kotlin 的
 * 文件级 `private` 只对本文件可见。同模块内可见即可，不对外暴露。
 *
 * 与 `SessionRowMapping.epochNowMs` 同一个 `kotlin.time.Clock`。
 */
@OptIn(ExperimentalTime::class)
internal fun epochNowSeconds(): Long = Clock.System.now().toEpochMilliseconds() / 1000

// ---------------------------------------------------------------------------
// 一次绑定的执行体（「每次尝试一个新 flow」）
// ---------------------------------------------------------------------------

/**
 * 生产用的绑定执行体：**每次尝试**新建一个 [AdminBindFlow]，用完关掉。
 *
 * 不在组合里 `remember` 一个长生命周期的 flow：那会顺手 remember 一个 HTTP client，页面离开
 * 组合时如果还在请求中，`close()` 与在途连接的先后顺序就取决于协程调度 —— 绑定是低频动作，
 * 一次尝试一个 client 更省心（[AdminBindFlow.close] 会把底层 client 关掉）。
 *
 * 放在这个文件（而不是 `destinations/AdminBindPage.kt`）是因为它**不依赖 Compose**：只有这样
 * 才能在 JVM 上真跑，证明「密钥生成失败时一个请求都没发」这种断言。页面那边只留一句
 * `bind = { plan -> bindWithFreshFlow(plan) }`。
 *
 * ## 两个必须标 `BeforeBind` 的失败
 *
 * 1. **客户端建不起来** —— 那一刻一个请求都没发出去，重试是安全的；把这种「确定没发」的失败
 *    留给页面的泛用 `catch (Throwable)`，它会按「结果未知」报 —— 对一个根本没联网的失败说
 *    「别重试、先去管理面确认」，同样是不诚实的。
 * 2. **设备密钥生成失败**（[AdminBindCrypto.generateDeviceKeyPair]）—— 它在 `flow.bind` 的
 *    参数求值阶段执行，**早于任何请求**。以前它写在 `flow.bind(...)` 的实参里，抛出的异常从
 *    本函数穿出去，落到页面那个泛用 `catch`，被标成 [BindError.Network.Stage.AfterBindSent]
 *    —— 用户被告知「请求已经发到 core，但回复在回程丢了」并拿到「结果未知」的回执，而实际上
 *    一个字节都没发。所以它必须**自己**捕获、自己标 `BeforeBind`。
 */
suspend fun bindWithFreshFlow(
    plan: AdminBindPlan.Ready,
    /**
     * 设备密钥生成。注入缝只给测试：要能证明「它失败时一个请求都不发」。默认值就是生产路径。
     */
    generateDeviceKeyPair: suspend () -> AdminBindCrypto.DeviceKeyPair = {
        AdminBindCrypto.generateDeviceKeyPair()
    },
    /** flow 构造。同上，注入缝只给测试。 */
    openFlow: suspend () -> AdminBindFlow = { AdminBindFlow() },
): BindResult {
    // 密钥在**第一个请求之前**就要就位（它曾经是 `flow.bind` 的第一个实参求值点）。
    val keyPair = try {
        generateDeviceKeyPair()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        return BindResult.Failure(
            BindError.Network(
                deviceKeyFailureMessage(t),
                BindError.Network.Stage.BeforeBind,
            ),
        )
    }

    val flow = try {
        openFlow()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        return BindResult.Failure(
            BindError.Network(
                t.message ?: "无法创建 HTTP 客户端",
                BindError.Network.Stage.BeforeBind,
            ),
        )
    }
    return try {
        flow.bind(
            host = plan.host,
            ticket = plan.ticket,
            password = plan.password,
            deviceKeyPair = keyPair,
            expectedFp8 = plan.expectedFp8,
            scheme = plan.scheme,
        )
    } finally {
        flow.close()
    }
}

/**
 * 「生不成本机密钥」那一条错误文案。
 *
 * 前缀用中文说清**是本机**的事（与网络、与 core 都无关）；后面接底层原因 ——
 * [AdminBindCrypto.generateDeviceKeyPair] 里的 `require(...)` 抛的是
 * `IllegalArgumentException`，消息是英文（`P-256 public key must be a 65-byte uncompressed
 * point, got 42B`），直接甩给用户看不懂，但丢掉它排障就只能靠猜。两个都留着，用全角冒号隔开。
 *
 * 截到 300 字符，与 [BindError.Network.message] 的约定一致（不含任何凭据）。
 */
fun deviceKeyFailureMessage(t: Throwable): String {
    val reason = t.message?.trim()?.takeIf { it.isNotEmpty() }?.take(300)
    return if (reason == null) "无法生成本机密钥" else "无法生成本机密钥：$reason"
}
