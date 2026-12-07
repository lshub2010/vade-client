/*
 * B8 · `/admin/bind` 拿到的设备凭据的持久化（access / refresh token + device_id + 过期时间）。
 *
 * 只做**存取**，不刷新、不撤销：`/admin/api/token/refresh` 需要设备签名，那是后续批次。
 * 刷新失败/过期后的正确动作是重新绑定（[AdminBindFlow]），不是在这里猜。
 *
 * ## 为什么复用 `Preferences` 而不是新建存储层
 *
 * `AdminEndpointPrefs` 已经证明这条路是通的：commonMain 只认 [Preferences] 这个窄口，
 * 三端 actual（桌面 `java.util.prefs`、Android `SharedPreferences`、Wasm `localStorage`）
 * 只回答「某个键的字符串值」。新建一层存储抽象只会多一份三端 actual，而这里没有任何
 * 平台差异需要表达。
 *
 * ## 已知限制：偏好存储**不是**加密存储
 *
 * 桌面是用户级 preference 节点、Android 是应用私有 SharedPreferences、Web 是 localStorage —
 * 三者都能被同机同用户的其它进程/脚本读到。本棒先把链路跑通，token 的加密落盘
 * （Keystore / DPAPI / WebCrypto 包装）属于后续批次；这里能做的是**保证 token 不出现在
 * 日志、异常与 `toString()` 里**，并且绝不把一条写了一半的记录当成有效会话。
 *
 * ## 全有或全无
 *
 * 四个键分四次写，中间失败会留下部分记录。读的时候只要有一个键缺失/为空/过期时间不是
 * 数字，就返回 `null`（= 没绑定过），而不是拿一个缺 device_id 的 token 去发请求 ——
 * 那种请求的失败信息（401）会把排障引向错误的方向。写失败由 [Preferences] 吞掉，
 * 表现就是“这次启动不记得”，不会让绑定流程本身崩掉。
 */
package vade.ui.admin

import vade.ui.skin.Preferences

/**
 * 一条已保存的绑定凭据。
 *
 * [expiresAtEpochSeconds] 是**绝对**时间（绑定时刻 + 服务端给的 `expires_in`），不是剩余秒数：
 * 存相对值会在每次冷启动后“续命”，让一个早已过期的 token 看起来还有效。
 *
 * 和 [BindSession] 一样，这是个 `data class`，默认 `toString()` 会打印两个 token ——
 * 所以这里显式覆盖。**不要**为了“调试方便”把它改回去。
 */
data class AdminTokens(
    /**
     * 这份凭据属于哪个管理面，形如 `https://127.0.0.1:8444`（`AdminEndpoint.baseUrl`）。
     *
     * **必须存**：`AdminClient` 的 `tokenProvider` 是个无参 lambda，拿不到当前 baseUrl。
     * 不记 endpoint 的话，用户把地址从 core A 改成 core B（或打错一个 IP），
     * `AdminClient(baseUrl = B, tokenProvider = AdminTokenStore::accessToken)` 会把 A 的
     * `acc_…` 原样发给 B —— 一份能用的凭据被交给了另一台机器。
     */
    val endpoint: String,
    val deviceId: String,
    /** `acc_…`，给 `AdminClient` 的 `tokenProvider` 用。 */
    val accessToken: String,
    /** `ref_…`，本棒只存不用。 */
    val refreshToken: String,
    /** access token 的绝对过期时间（Unix 秒）。 */
    val expiresAtEpochSeconds: Long,
) {
    /** 到了/过了过期时间。`nowSeconds` 由调用方注入，便于测试。 */
    fun isExpired(nowSeconds: Long): Boolean = nowSeconds >= expiresAtEpochSeconds

    override fun toString(): String =
        "AdminTokens(endpoint=$endpoint, deviceId=$deviceId, expiresAtEpochSeconds=$expiresAtEpochSeconds, " +
            "accessToken=<redacted>, refreshToken=<redacted>)"
}

/**
 * B8 · 绑定凭据的本地存取（唯一一处键名与编解码）。
 *
 * ```kotlin
 * // 绑定成功后：
 * AdminTokenStore.store(session)
 * // 组合根：
 * val client = AdminClient(baseUrl, tokenProvider = AdminTokenStore::accessToken)
 * // 移除设备 / 退出：
 * AdminTokenStore.clear()
 * ```
 */
object AdminTokenStore {

    //: 四个键是一个整体。改名 = 让所有已绑定设备失效，不为了“可读性”动它们。
    const val KEY_DEVICE_ID: String = "vade.admin.bind.deviceId"
    const val KEY_ACCESS_TOKEN: String = "vade.admin.bind.accessToken"
    const val KEY_REFRESH_TOKEN: String = "vade.admin.bind.refreshToken"
    const val KEY_EXPIRES_AT: String = "vade.admin.bind.expiresAt"

    /**
     * 这份凭据绑定的管理面（`scheme://host:port`）。
     *
     * 老版本没有这个键 —— 读不到时按「未绑定」处理（[load] 返回 null），因为无法判断那条
     * 旧 token 属于哪台 core，宁可在下次启动时重绑，也不能把它发给当前配置的地址。
     */
    const val KEY_ENDPOINT: String = "vade.admin.bind.endpoint"

    /**
     * 读出完整记录；任何一个键缺失/空白/不是数字都返回 `null`。
     *
     * 刻意**不**在读取时判断「是否过期」：过期与否是一个时间问题，调用方（UI / 重连逻辑）
     * 才持有“现在”。要看这个判断用 [AdminTokens.isExpired]。
     */
    fun load(): AdminTokens? {
        val endpoint = Preferences.read(KEY_ENDPOINT)?.takeIf { it.isNotBlank() } ?: return null
        val deviceId = Preferences.read(KEY_DEVICE_ID)?.takeIf { it.isNotBlank() } ?: return null
        val accessToken = Preferences.read(KEY_ACCESS_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
        val refreshToken = Preferences.read(KEY_REFRESH_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
        val expiresAt = Preferences.read(KEY_EXPIRES_AT)?.toLongOrNull() ?: return null
        return AdminTokens(
            endpoint = endpoint,
            deviceId = deviceId,
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochSeconds = expiresAt,
        )
    }

    /**
     * 保存一次成功的绑定。
     *
     * @param nowSeconds 绑定的时刻（Unix 秒）；测试注入，生产用 [epochNowSeconds]。
     *   绝对过期时间 = `nowSeconds + session.expiresIn`。
     * @return 实际写下去的那份记录（调用方可以立刻用它判断过期）。
     */
    fun store(
        session: BindSession,
        endpoint: String,
        nowSeconds: Long = epochNowSeconds(),
    ): AdminTokens {
        require(endpoint.isNotBlank()) { "endpoint must not be blank" }
        require(session.deviceId.isNotBlank()) { "deviceId must not be blank" }
        require(session.accessToken.isNotBlank()) { "accessToken must not be blank" }
        require(session.refreshToken.isNotBlank()) { "refreshToken must not be blank" }
        require(session.expiresIn > 0) { "expiresIn must be positive, was ${session.expiresIn}" }

        val tokens = AdminTokens(
            endpoint = endpoint,
            deviceId = session.deviceId,
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            expiresAtEpochSeconds = nowSeconds + session.expiresIn,
        )
        // 先写 endpoint：它是「这份 token 属于谁」的判断依据，必须和其它键同时可见。
        Preferences.write(KEY_ENDPOINT, tokens.endpoint)
        Preferences.write(KEY_DEVICE_ID, tokens.deviceId)
        Preferences.write(KEY_ACCESS_TOKEN, tokens.accessToken)
        Preferences.write(KEY_REFRESH_TOKEN, tokens.refreshToken)
        Preferences.write(KEY_EXPIRES_AT, tokens.expiresAtEpochSeconds.toString())
        return tokens
    }

    /**
     * 读出 access token，**不校验 endpoint**。
     *
     * 走 [load] 而不是只读 access token 键：一条缺 refresh token / device_id 的记录
     * 不是“还能凑合用”，它说明存储被改过或写了一半，应当按未绑定处理。
     *
     * ⚠️ **不要直接把它交给 `AdminClient(tokenProvider = …)`** —— 它不知道当前连的是哪台
     * core，会把旧地址的凭据发出去。用 [accessTokenFor]。保留这个入口只因为：
     * 展示「有没有绑定」、以及调用方已经自己确认过地址的场景。
     */
    fun accessToken(): String? = load()?.accessToken

    /**
     * 只在**当前管理面就是当初绑定的那台**时给出 token，否则 `null`。
     *
     * 这是 `AdminClient(tokenProvider = …)` 该用的入口。用无参的 [accessToken] 会把旧
     * core 的凭据发给新 host（见 [AdminTokens.endpoint] 的说明）。
     *
     * 比较用**规范化后的 baseUrl**（`AdminEndpoint.baseUrl` 的形状），调用方传
     * `endpoint.baseUrl` 即可；大小写、多余斜杠这类差异由调用方先归一化。
     */
    fun accessTokenFor(endpoint: String): String? {
        val tokens = load() ?: return null
        return if (tokens.endpoint == endpoint) tokens.accessToken else null
    }

    /** 删掉四个键。设备已在 core 侧撤销时也要调它，否则下一次启动会拿旧 token 发 401。 */
    fun clear() {
        Preferences.write(KEY_ENDPOINT, null)
        Preferences.write(KEY_DEVICE_ID, null)
        Preferences.write(KEY_ACCESS_TOKEN, null)
        Preferences.write(KEY_REFRESH_TOKEN, null)
        Preferences.write(KEY_EXPIRES_AT, null)
    }
}
