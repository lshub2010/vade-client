package vade.ui.admin

import vade.ui.platform.Preferences

/**
 * B6 · 管理面（`/admin/api`）地址的**唯一表示**。
 *
 * 管理面地址不由数据面协议告知：`schema/rpc.json` 明确写着 `/admin* is deliberately 404
 * here`，而管理面默认只听 `127.0.0.1:8444` —— 手机 / 另一台机器上的客户端连不到那个回环
 * 地址。所以地址只能**由人输入**，本类就是那个输入被规范化之后的样子，也是
 * [AdminClient] 的 `baseUrl` 的来源。
 *
 * ## 为什么是「规范化」而不是「原样字符串」
 *
 * 只留 `{scheme, host, port}` 三件，其余一律在解析阶段丢掉或拒绝（[parseAdminEndpoint]）：
 *  - [baseUrl] 由这三件重新拼出，**不带尾斜杠** —— `AdminClient.buildUrl` 自己拼
 *    `/admin/api/...`，多一个斜杠就成了 `//admin/api`（core 的路由不认）；
 *  - 存进偏好的也只有 [baseUrl] 这一个规范形态，所以「存进去的」与「读回来的」永远是同一个
 *    写法，不存在用户写 `HTTP://Host:8444/` 结果来回变这种事。
 *
 * ## 构造即校验
 *
 * 三个字段的取值域是硬约束（`init` 里的 `require`）：外部直接 `copy()` 也造不出
 * `ftp://` / 空 host / 端口 0 这种对象。输入侧的失败一律是 [parseAdminEndpoint] 返回
 * `null`（不抛异常、不返回「尽力而为」的近似对象）；这里的 `require` 只拦**程序错误**，
 * 两者分工明确。
 */
data class AdminEndpoint(
    /** 只允许 [SCHEME_HTTP] / [SCHEME_HTTPS]（小写）。 */
    val scheme: String,
    /** 主机名或 IP 字面量；IPv6 字面量**带方括号**（`[::1]`），这样 [baseUrl] 可以直接拼。 */
    val host: String,
    /** 1..65535。 */
    val port: Int,
) {

    init {
        require(scheme == SCHEME_HTTP || scheme == SCHEME_HTTPS) {
            "admin endpoint scheme must be '$SCHEME_HTTP' or '$SCHEME_HTTPS', was '$scheme'"
        }
        // host 必须真像一个 host：要么是 `[...]` 的 IPv6 字面量，要么是一个合法主机名。
        // 只查 `isNotEmpty()` 会让 `copy(host = "a b")` 造出 `http://a b:8444`——
        // KDoc 说的是「构造即校验」，那就得真校验，不能只挡空串。
        require(isBracketedIpv6(host) || isHostLike(host)) {
            "admin endpoint host is not a hostname or a bracketed IPv6 literal: '$host'"
        }
        require(port in MIN_PORT..MAX_PORT) {
            "admin endpoint port must be in $MIN_PORT..$MAX_PORT, was $port"
        }
    }

    /**
     * 交给 [AdminClient] 的根地址：`scheme://host:port`，**没有尾斜杠**。
     *
     * 端口永远显式写出（即使正好是 8444）：规范形态只有一种，偏好里的字符串才能逐字比对。
     */
    val baseUrl: String get() = "$scheme://$host:$port"

    /** `https` 才为真。证书信不信任是另一件事（见 `TlsTrustMode`），本类不表态。 */
    val isSecure: Boolean get() = scheme == SCHEME_HTTPS

    companion object {
        const val SCHEME_HTTP: String = "http"
        const val SCHEME_HTTPS: String = "https"

        /** 用户没写 scheme 时的默认值：管理面默认明文，自签 HTTPS 由用户显式选。 */
        const val DEFAULT_SCHEME: String = SCHEME_HTTP

        /** 管理面的默认端口（与 core 的 `admin.listen` 默认值一致）。 */
        const val DEFAULT_PORT: Int = 8444

        const val MIN_PORT: Int = 1
        const val MAX_PORT: Int = 65535
    }
}

/**
 * 地址不合法的**原因**（不是一句拼出来的字符串）。
 *
 * 分成枚举而不是「解析器返回 null、UI 自己猜」的理由与 `SourceConfig` 同一条：判定只有
 * 一处，文案从枚举派生，表单提示不可能与解析器的实际规则漂移。[message] 是可以直接显示
 * 给用户的那一句。
 */
enum class AdminEndpointError(val message: String) {
    /** 空串 / 纯空白。 */
    Blank("请输入管理面地址，例如 192.168.1.10:8444"),

    /** 中间带空白（粘贴进来的空格 / 软换行）。 */
    Whitespace("地址里不能有空格"),

    /** `ftp://`、`ws://` 之类。scheme 大小写不敏感，但只认 http/https。 */
    UnsupportedScheme("协议只支持 http 或 https"),

    /** `/admin`、`?x=1`、`#frag`：这是页面地址，不是管理面根。单个尾斜杠不算。 */
    PathNotAllowed("只填主机和端口，不要带路径、查询串或片段"),

    /** `http://:8444` / `:8444`。 */
    MissingHost("主机不能为空，例如 192.168.1.10:8444"),

    /** 主机名里有不允许的字符 / 纯数字 / 未加方括号的 IPv6。 */
    InvalidHost("主机名不合法（IPv6 请写成 [::1]:8444）"),

    /** `host:` —— 写了冒号却没写端口。**不**补默认值。 */
    MissingPort("冒号后面要写端口，例如 192.168.1.10:8444"),

    /** `host:abc` / `host:0` / `host:70000`。 */
    InvalidPort("端口必须是 1-65535 之间的整数"),
}

/** 一次解析的结局。给需要区分「成功」与「具体原因」的调用方用（表单提示）。 */
sealed interface AdminEndpointParse {

    /** 合法：规范化后的地址。 */
    data class Valid(val endpoint: AdminEndpoint) : AdminEndpointParse

    /** 不合法：原因见 [reason]，它的 [AdminEndpointError.message] 可以直接显示。 */
    data class Invalid(val reason: AdminEndpointError) : AdminEndpointParse
}

/** `scheme://` 这一段的分隔符；出现在输入里就必须是 scheme 的结尾。 */
private const val SCHEME_SEPARATOR = "://"

/** DNS 名的最长长度（RFC 1035 的 255 八位组，去掉长度字节后 253）。 */
private const val MAX_HOST_LENGTH = 253

/**
 * B6 · 把用户输入解析成 [AdminEndpoint]；**无效就返回 `null`**。
 *
 * 接受的输入（先 `trim()`；内部的空白一律拒绝 —— 那几乎必然是复制粘贴带进来的错）：
 *
 * ```
 * 192.168.1.10:8444            → http://192.168.1.10:8444
 * http://192.168.1.10:8444     → http://192.168.1.10:8444
 * https://core.example:8444/   → https://core.example:8444     （单个尾斜杠可以）
 * core.local:8444              → http://core.local:8444
 * core.local                   → http://core.local:8444        （缺端口 → DEFAULT_PORT）
 * [::1]:8444                   → http://[::1]:8444             （IPv6 必须带方括号）
 * ```
 *
 * **拒绝**（返回 `null`，绝不「猜一个接近的」）：
 *  - 空串 / 纯空白；
 *  - 端口不是 ASCII 十进制数字（`host:abc`、`host:8444x`）、端口为空（`host:`）、端口越界
 *    （`host:0`、`host:70000`）；
 *  - host 为空（`http://:8444`）、host 只有数字（`8444` 是端口写忘了 host；拼成
 *    `http://8444:8444` 就是一个凭空捏出来的地址）；
 *  - 带路径（`/admin`）、查询串（`?x=1`）、片段（`#frag`）；单个尾斜杠是唯一的例外；
 *  - scheme 不是 `http` / `https`（大小写不敏感）；
 *  - 未加方括号的多冒号 host（无法区分 IPv6 与 `host:port:port` 的手误）。
 *
 * 返回 `null` 而不是抛异常：这是**用户输入**，调用方要把它变成表单上的一行提示，而不是
 * 一次崩溃。要具体原因时用 [evaluateAdminEndpoint]（或 [explainAdminEndpoint]）。
 */
fun parseAdminEndpoint(raw: String): AdminEndpoint? =
    (evaluateAdminEndpoint(raw) as? AdminEndpointParse.Valid)?.endpoint

/**
 * 与 [parseAdminEndpoint] 同一套规则（它就是唯一实现），但保留**原因**。
 *
 * 表单直接 `when` 这个结果：`Valid` 就地保存，`Invalid` 显示
 * `reason.message`。解析规则只在这里写一次 —— 没有第二份「大概也能过」的校验。
 */
fun evaluateAdminEndpoint(raw: String): AdminEndpointParse {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return AdminEndpointParse.Invalid(AdminEndpointError.Blank)
    // 内部空白：`core .local` / `host : 8444` 都不接受（制表符、软换行也在这里拦住）。
    if (trimmed.any { it.isWhitespace() }) {
        return AdminEndpointParse.Invalid(AdminEndpointError.Whitespace)
    }

    val separatorAt = trimmed.indexOf(SCHEME_SEPARATOR)
    val scheme: String = if (separatorAt >= 0) {
        trimmed.substring(0, separatorAt).lowercase()
    } else {
        // 没有 scheme（也没有 `://`）：默认明文。`http:/host` 这种半个分隔符会落到这里，
        // 随后被路径检查拒绝 —— 不会被当成一个叫 `http:` 的 host。
        AdminEndpoint.DEFAULT_SCHEME
    }
    if (scheme != AdminEndpoint.SCHEME_HTTP && scheme != AdminEndpoint.SCHEME_HTTPS) {
        return AdminEndpointParse.Invalid(AdminEndpointError.UnsupportedScheme)
    }

    var rest = if (separatorAt >= 0) {
        trimmed.substring(separatorAt + SCHEME_SEPARATOR.length)
    } else {
        trimmed
    }
    // 单个尾斜杠是 URL 习惯（从浏览器地址栏复制出来的样子），容忍它；其余 `/`、`?`、`#`
    // 都意味着这是某个页面地址，不是管理面根。
    if (rest.endsWith("/")) rest = rest.dropLast(1)
    if (rest.isEmpty()) return AdminEndpointParse.Invalid(AdminEndpointError.MissingHost)
    if (rest.any { it == '/' || it == '?' || it == '#' }) {
        return AdminEndpointParse.Invalid(AdminEndpointError.PathNotAllowed)
    }

    val authority = splitAuthority(rest)
        ?: return AdminEndpointParse.Invalid(
            if (rest.startsWith(":")) AdminEndpointError.MissingHost else AdminEndpointError.InvalidHost,
        )

    // 先落到局部变量：`portText == null` 之后的分支要能用智能转换的非空 String。
    val portText = authority.portText
    val port: Int
    if (portText == null) {
        port = AdminEndpoint.DEFAULT_PORT
    } else if (portText.isEmpty()) {
        // `host:` 与「没写端口」是两件事：前者是漏填，补默认值就是替用户改地址。
        return AdminEndpointParse.Invalid(AdminEndpointError.MissingPort)
    } else {
        port = portOf(portText) ?: return AdminEndpointParse.Invalid(AdminEndpointError.InvalidPort)
    }
    // host 归一化到小写：DNS 名大小写不敏感，而 KDoc 承诺「存进去的与读回来的永远是同一个
    // 写法」——不归一化的话 `HTTP://Host:8444` 与 `http://host:8444` 会存成两个不同的字符串。
    // IPv6 字面量的十六进制字母同样不敏感，小写是 RFC 5952 的推荐写法；方括号不受影响。
    return AdminEndpointParse.Valid(AdminEndpoint(scheme, authority.host.lowercase(), port))
}

/** [evaluateAdminEndpoint] 的一行提示；合法时为 `null`。 */
fun explainAdminEndpoint(raw: String): String? =
    (evaluateAdminEndpoint(raw) as? AdminEndpointParse.Invalid)?.reason?.message

/** host + 可选的端口文本；`portText == null` 表示「用户根本没写端口」。 */
private class Authority(val host: String, val portText: String?)

/**
 * 拆 `host[:port]`（或 `[v6][:port]`）。
 *
 * `portText == null` 与 `portText == ""` 必须区分：前者是「没写端口 → 默认 8444」，后者是
 * 「写了冒号却没写端口」→ 无效。把两者混起来正是「静默补默认值」那类谎。
 */
private fun splitAuthority(rest: String): Authority? {
    if (rest.startsWith("[")) {
        val close = rest.indexOf(']')
        // `[` / `[]` 都无效：`close <= 1` 同时挡住「没有右括号」与「空方括号」。
        if (close <= 1) return null
        val host = rest.substring(0, close + 1)
        if (!isBracketedIpv6(host)) return null
        val tail = rest.substring(close + 1)
        return when {
            tail.isEmpty() -> Authority(host, null)
            tail.startsWith(":") -> Authority(host, tail.substring(1))
            // `[::1]8444`：字面量后面跟了没有冒号的东西，不是 host:port。
            else -> null
        }
    }

    val colonAt = rest.indexOf(':')
    if (colonAt < 0) {
        return if (isHostLike(rest)) Authority(rest, null) else null
    }
    // 两个以上冒号 = 未加方括号的 IPv6（或 `host:port:port` 手误）。两种都不可能正确，
    // 拒绝而不是从里面挑一段当 host。
    if (rest.indexOf(':', colonAt + 1) >= 0) return null
    val host = rest.substring(0, colonAt)
    if (!isHostLike(host)) return null
    return Authority(host, rest.substring(colonAt + 1))
}

/**
 * 一个可以交给 URL 的 host（不含端口）。
 *
 * 允许：字母（含 IDN 的非 ASCII 字母 —— 不做 punycode 转换，转错了比报错更糟）、数字、
 * `.`、`-`、`_`（Docker 服务名、以及用户可能用下划线起的主机名）。
 *
 * 拒绝：空、超过 253 字符、含任何其它字符（`@` 在这里被拒 —— [AdminEndpoint] 没有凭据
 * 字段，静默丢掉 `user@` 是猜）、以及**纯数字**（`8444` 是端口写忘了 host）。`127.0.0.1`
 * 含点，不受纯数字那条影响。
 */
private fun isHostLike(host: String): Boolean {
    if (host.isEmpty() || host.length > MAX_HOST_LENGTH) return false
    if (host.all { it in '0'..'9' }) return false
    if (!host.any { it.isLetterOrDigit() }) return false
    return host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
}

/**
 * `[...]` 形式的 IPv6 字面量（RFC 4291 §2.2），**真的按语法验**，不是查字符集。
 *
 * 为什么不能只查字符集：`[:::]`、`[1:2:3]`、`[g:h]`、`[1:2:3:4:5:6:7:8:9]` 的字符
 * 全在 `[0-9a-fA-F:.]` 里，查字符集全部放行，而它们都不是合法地址——放过去就会
 * 存成 `http://[:::]:8444` 这种连 URL 解析器都读不了的 baseUrl。
 *
 * 规则（只用 commonMain 能用的纯字符串运算，不依赖 `java.net.InetAddress`——那是
 * JVM-only，三端里 Wasm 没有）：
 *  - 可带一个区域 id（`%eth0` / `%25eth0`），它在**最后一个 `%`** 之后，不参与段数；
 *  - `::` 最多出现一次，且它代表「零个或多个」16 位组；
 *  - 没有 `::` 时必须恰好 8 组；有 `::` 时两侧组数之和必须 < 8（`::` 至少压掉一组）；
 *  - 每组 1–4 个十六进制字符；允许末尾内嵌 IPv4（`::ffff:192.0.2.1`）。
 */
private fun isBracketedIpv6(host: String): Boolean {
    if (!host.startsWith("[") || !host.endsWith("]")) return false
    val inner = host.substring(1, host.length - 1)
    if (inner.isEmpty()) return false

    // 区域 id：`fe80::1%eth0`。只认一个 `%`，且后面非空、只含常见字符。
    val zoneAt = inner.lastIndexOf('%')
    val address = if (zoneAt >= 0) {
        val zone = inner.substring(zoneAt + 1)
        if (zone.isEmpty() || !zone.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) {
            return false
        }
        inner.substring(0, zoneAt)
    } else {
        inner
    }
    if (address.isEmpty()) return false

    val compressionAt = address.indexOf("::")
    if (compressionAt >= 0 && address.indexOf("::", compressionAt + 1) >= 0) return false

    val left = if (compressionAt >= 0) address.substring(0, compressionAt) else address
    val right = if (compressionAt >= 0) address.substring(compressionAt + 2) else ""

    val leftGroups = if (left.isEmpty()) emptyList() else left.split(':')
    val rightGroups = if (right.isEmpty()) emptyList() else right.split(':')

    // 空组只可能来自 `::`（已被摘掉）或 `::: `（左侧末尾/右侧开头有空段）——后者非法。
    if (leftGroups.any { it.isEmpty() } || rightGroups.any { it.isEmpty() }) return false

    val groups = leftGroups + rightGroups
    // `[::]` 是合法的（全部 8 组为零）：只有「没有 `::` 且没有组」才非法。
    if (groups.isEmpty()) return compressionAt >= 0

    // 末尾内嵌 IPv4：最多一个，且只能在最后一组的位置。
    val last = groups.last()
    val hasEmbeddedIpv4 = last.contains('.')
    val headGroups = if (hasEmbeddedIpv4) groups.dropLast(1) else groups

    if (!headGroups.all { isHexGroup(it) }) return false
    if (hasEmbeddedIpv4 && !isIpv4Dotted(last)) return false

    // 内嵌 IPv4 占两个 16 位组的位置。
    val used = headGroups.size + if (hasEmbeddedIpv4) 2 else 0
    return if (compressionAt >= 0) used < 8 else used == 8
}

/** 一个 16 位组：1–4 个十六进制字符。 */
private fun isHexGroup(group: String): Boolean =
    group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

/** 点分十进制 IPv4（内嵌在 IPv6 尾部时用）：4 段，每段 0–255，不允许前导零之外的花样。 */
private fun isIpv4Dotted(text: String): Boolean {
    val parts = text.split('.')
    if (parts.size != 4) return false
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return false
        if (!part.all { ch -> ch in '0'..'9' }) return false
        // 前导零（`01`）不接受：`::ffff:01.2.3.4` 这类写法在不同解析器里行为不一致。
        if (part.length > 1 && part[0] == '0') return false
        val value = part.toIntOrNull() ?: return false
        if (value !in 0..255) return false
    }
    return true
}

/**
 * 端口文本 → 端口值。只用 ASCII 数字（`Char.isDigit()` 会接受阿拉伯-印度数字这类 Unicode
 * 数字，那不该被一个网络地址接受）。空串、越界、超长都返回 `null`。
 */
private fun portOf(text: String): Int? {
    if (text.isEmpty()) return null
    if (!text.all { it in '0'..'9' }) return null
    val value = text.toIntOrNull() ?: return null
    return value.takeIf { it in AdminEndpoint.MIN_PORT..AdminEndpoint.MAX_PORT }
}

/**
 * B6 · 管理面地址的持久化（唯一一处键与编解码）。
 *
 * 走既有的 [Preferences]（三端 `platformPreferenceStore()` 的窄口），与 `AppearancePrefs`
 * 同一种写法：键常量 + 读时解码 + 写时编码。**没有新建存储层、没有碰三端 actual**。
 *
 * 存的是 [AdminEndpoint.baseUrl]（规范形态：带 scheme、带端口、不带尾斜杠）。读的时候**重新
 * 解析**，解析失败就当「没存过」：偏好文件可以被手改、旧版本也可能写过别的形状，遇到不认识
 * 的值猜一个近似地址，等于替用户连一台他从来没填过的管理面。
 */
object AdminEndpointPrefs {

    /** 唯一的键。改它等于让所有已保存的地址失效 —— 不为了「可读性」重命名。 */
    const val KEY_ADMIN_ENDPOINT: String = "vade.admin.endpoint"

    /** 上次保存的管理面地址；没存过 / 存的东西现在不合法 → `null`（不猜）。 */
    fun endpoint(): AdminEndpoint? = Preferences.read(KEY_ADMIN_ENDPOINT)?.let(::parseAdminEndpoint)

    /** 保存一个**已经校验过**的地址（只写规范形态 [AdminEndpoint.baseUrl]）。 */
    fun storeEndpoint(endpoint: AdminEndpoint) {
        Preferences.write(KEY_ADMIN_ENDPOINT, endpoint.baseUrl)
    }

    /** 删掉这个键（用户改成「不连管理面」/ 换设备时）。 */
    fun clear() {
        Preferences.write(KEY_ADMIN_ENDPOINT, null)
    }
}
