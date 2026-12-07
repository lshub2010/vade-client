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
 * 五个键分五次写，而 [Preferences.write] **吞掉所有写失败、不回报成功** —— 写完的变量
 * 不等于存进去的东西。只靠读时的「缺键就返回 `null`」是不够的：从 A 换绑到 B 时，若
 * `endpoint` 写成功、`accessToken` 写失败，`load()` 会读出「endpoint=B + accessToken=A」，
 * A 的 bearer 就被发给了 B（正好绕过 P1-6 的地址绑定）。
 *
 * 所以 [store] 写完**回读比对**：任何一格不符（或整条读不回来），先 [clear] 掉半写记录
 * 再抛 [IllegalStateException]。「写失败 = 这次启动不记得」只对**首次**绑定成立；有旧记录
 * 时，半写记录必须被清掉，不能留在存储里被下一次 `load()` 当成有效会话。
 *
 * 不改 [Preferences.write] 的吞异常行为：那是全局契约，改它会影响外观偏好等所有调用方；
 * 这里只需要「store 自己不信 write 的返回值」。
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
     * 写完会**回读**（[load]）并逐字段比对：存储吞掉了写入（[Preferences.write] 不回报
     * 成功）或写了一半，这里就 [clear] 掉整条记录并抛 [IllegalStateException] —— 绝不把
     * 「读不回来 / 读回来的是旧凭据」当成写成功返回给调用方。
     *
     * @param nowSeconds 绑定的时刻（Unix 秒）；测试注入，生产用 [epochNowSeconds]。
     *   绝对过期时间 = `nowSeconds + session.expiresIn`。
     * @return **回读确认过**的那一份记录（调用方可以立刻用它判断过期）。
     * @throws IllegalStateException 存储没把这次写入落住。异常消息只点名字段，不带 token；
     *   抛出前半写记录已被清空（除非清空本身也失败，消息里会注明）。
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

        // 回读走 [load]（而不是各写各的读）：它是读取端唯一实现，这里的「什么算写成功」
        // 必须与「什么算已绑定」逐字一致。整条记录存在旧值时（换绑 A→B），一次失败的写入
        // 会与旧值混成一条**读得出来**的记录，比对才发现得了。
        val mismatched = mismatchedFields(tokens, load())
        if (mismatched.isNotEmpty()) {
            // 先清空再抛。半写记录留着，下一次 `load()` 就会读出「endpoint=B + accessToken=A」，
            // A 的 bearer 发给 B —— 这正是 P1-6 要挡的那件事；抛异常只是让调用方知道，
            // 不让存储本身恢复干净就还不够。
            clear()
            val leaked = load() != null
            throw IllegalStateException(
                "admin binding was not persisted: storage did not keep " +
                    mismatched.joinToString(", ") +
                    " (endpoint=$endpoint); " +
                    if (leaked) {
                        "the stale record could not be cleared either"
                    } else {
                        "the half-written record was cleared"
                    },
            )
        }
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

    /**
     * 回读比对：返回与预期不符的**字段名**（按 [AdminTokens] 的字段叫，异常里能读懂），
     * 空列表 = 完全一致。
     *
     * [persisted] 为 `null` 时 [load] 只告诉我们「整条读不回来」（任一键缺失/空白即 `null`），
     * 点不出是哪一格 —— 所以逐键只读一遍补上精度。这一步**只读、无副作用**，不参与
     * 「算不算写成功」的判定；判定仍然是 `load() == null` 这一条（与读取端语义一致）。
     *
     * token 的值只在函数内比对，绝不出现在返回的字段名里 —— 异常消息会一路显示到 UI。
     */
    private fun mismatchedFields(expected: AdminTokens, persisted: AdminTokens?): List<String> {
        if (persisted == null) {
            return expectedValues(expected)
                .filter { (key, value) -> Preferences.read(key) != value }
                .map { (key, _) -> fieldName(key) }
                .ifEmpty { listOf("the record") }
        }
        return buildList {
            if (persisted.endpoint != expected.endpoint) add("endpoint")
            if (persisted.deviceId != expected.deviceId) add("deviceId")
            if (persisted.accessToken != expected.accessToken) add("accessToken")
            if (persisted.refreshToken != expected.refreshToken) add("refreshToken")
            if (persisted.expiresAtEpochSeconds != expected.expiresAtEpochSeconds) add("expiresAtEpochSeconds")
        }
    }

    /** 五个键与「这次写下去的值」的一一对应；只给 [mismatchedFields] 在 `load()` 失守时点名。 */
    private fun expectedValues(tokens: AdminTokens): List<Pair<String, String>> = listOf(
        KEY_ENDPOINT to tokens.endpoint,
        KEY_DEVICE_ID to tokens.deviceId,
        KEY_ACCESS_TOKEN to tokens.accessToken,
        KEY_REFRESH_TOKEN to tokens.refreshToken,
        KEY_EXPIRES_AT to tokens.expiresAtEpochSeconds.toString(),
    )

    /** 键名 → 字段名。键名是存储契约，字段名是给人看的那一份。 */
    private fun fieldName(key: String): String = when (key) {
        KEY_ENDPOINT -> "endpoint"
        KEY_DEVICE_ID -> "deviceId"
        KEY_ACCESS_TOKEN -> "accessToken"
        KEY_REFRESH_TOKEN -> "refreshToken"
        else -> "expiresAtEpochSeconds"
    }

    /** 删掉五个键。设备已在 core 侧撤销时也要调它，否则下一次启动会拿旧 token 发 401。 */
    fun clear() {
        Preferences.write(KEY_ENDPOINT, null)
        Preferences.write(KEY_DEVICE_ID, null)
        Preferences.write(KEY_ACCESS_TOKEN, null)
        Preferences.write(KEY_REFRESH_TOKEN, null)
        Preferences.write(KEY_EXPIRES_AT, null)
    }
}
