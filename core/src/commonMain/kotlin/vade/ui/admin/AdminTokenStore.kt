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
 * ## 半写防护：闭合了什么，还剩什么
 *
 * 五个键分五次写，而 [Preferences.write] **吞掉所有写失败、不回报成功** —— 写完的变量
 * 不等于存进去的东西。只靠读时的「缺键就返回 `null`」是不够的：从 A 换绑到 B 时，若
 * `endpoint` 写成功、`accessToken` 写失败，`load()` 会读出「endpoint=B + accessToken=A」，
 * A 的 bearer 就被发给了 B（正好绕过 P1-6 的地址绑定）。
 *
 * 桌面 actual 是**每键一次 `flush()`**，所以「五次写」不是一个原子动作：第一格 endpoint
 * 落盘之后，磁盘上就已经是「新 endpoint + 旧 token」。回读校验再准也发生在**五次写之后**
 * —— 进程在那之前被杀 / 断电，回读根本不会跑。所以 [store] 的顺序是
 * **先校验参数（五个 `require`），再按「换址 / 同址」分支处理盘面，再逐键写，最后回读比对**。
 * 两个分支的盘面纪律不同（[store] 的 KDoc 有对照表）：换址写前 `clear()`，同址续绑不清空
 * —— 同址时旧记录自洽，先清空只会在「删除被吞」时把还能用的旧凭据弄成不可读。别把下面
 * 这段读成「已经原子了」：
 *
 * - **已闭合**：同一次 `store` 里某一格写入被吞掉（`runCatching`）。写完回读 [load] 逐字段
 *   比对，不符就抛 [IllegalStateException]：换址时顺带整条清空（清空本身也失败时，异常消息
 *   如实报告残留，不谎报已清空），同址时**保留**旧记录（清掉就是把可用凭据弄成不可读）。
 * - **已缩小**：进程在五次写中间被杀。**换址**时 `clear()` 先删掉整条记录，于是任何中间时刻
 *   磁盘上都是「部分键」= `load()` 返回 `null` = **零请求态**（`adminTokenProvider` → `null`，
 *   `AdminClient` 一个请求都不发）。宁可丢一次绑定让用户重绑，也不能把旧凭据发给新地址。
 *   **同址**时不清空，中间时刻盘上仍是同一条记录（五格可能 old/new 混着，但都出自同一台
 *   core）—— 最坏是拿旧 token 得到 401，不是跨端泄漏。
 * - **仍未闭合**：`clear()` 自己被打断。那时记录是「部分键」，`load()` 仍返回 `null`，仍然
 *   安全；但 `clear()` 里某一格删除若被吞掉而其余成功，[store] 会在**换址**的写之前逐键校验
 *   发现残留并抛错，不带着旧 token 去写新 endpoint。
 * - **不在「清空」叙事里**：五个 `require` 在 [clear] **之前**。参数契约不符时 `store` 抛
 *   [IllegalArgumentException]，**盘面一个键都没动** —— 旧记录原封不动（`load()` 仍读得
 *   出、仍属于旧 endpoint）。这不是「已清空」，更不能把「store 失败」一律读成「零请求态」：
 *   对另一台 core 零请求成立是因为 endpoint 不匹配（P1-6），不是因为记录被清掉。正常路径
 *   下 core 不会返回空 token / 非正 `expiresIn`，这条分支是防御性的，但注释必须如实描述。
 *
 * 不改 [Preferences.write] 的吞异常行为：那是全局契约，改它会影响外观偏好等所有调用方；
 * 这里只需要「store 自己不信 write 的返回值」。
 */
package vade.ui.admin

import vade.ui.platform.Preferences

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

    //: 五个键是一个整体。改名 = 让所有已绑定设备失效，不为了“可读性”动它们。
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
     * 五个键的**写入顺序**：endpoint 在前 —— 它是「这份 token 属于谁」的判断依据。
     * [clearAndVerify] 用同一份名单逐键点名。
     */
    private val BINDING_KEYS: List<String> = listOf(
        KEY_ENDPOINT,
        KEY_DEVICE_ID,
        KEY_ACCESS_TOKEN,
        KEY_REFRESH_TOKEN,
        KEY_EXPIRES_AT,
    )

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
     * 顺序：**先校验参数（五个 `require`），再按「换址 / 同址」分支处理盘面，逐键写，最后回读**
     * （[load]）**逐字段比对**。
     *
     * ## 两条路径
     *
     * | 情形 | 写前动作 | 任何中断点的盘面 |
     * |---|---|---|
     * | 换址（A→B，或原来没有记录） | `clearAndVerify()` 整条清空 | 「部分键」→ `load()` = `null` → 零请求；A 的 bearer 永远配不上 B 的地址 |
     * | **同址续绑**（token 过期后重绑同一台 core） | **不清空** | 仍是同一条记录（old/new 五格混着，但都出自同一台 core）→ `accessTokenFor(endpoint)` 不会突然变 `null` |
     *
     * 同址不清空的理由是**旧记录本来自洽**：跨端混搭只在「endpoint 变了、token 没跟上」时
     * 才可能（P1-6）；endpoint 没变时拼不出「A 的 token 配 B 地址」。而先删再写恰恰会在
     * 「删掉 endpoint、下一格删除被吞」时把一份可用（哪怕只是过期）的凭据弄成零请求态 ——
     * token 过期后重绑同一台 core 是本批的**常态**路径（还没有 refresh），所以这条不能省。
     *
     * 换址路径必须先清空，是唯一能挡住「写到一半进程被杀」的办法：桌面
     * `Preferences.write` 每键一次 `flush()`，写 endpoint 那一刻磁盘上就已经是「新地址 +
     * 旧 token」，而回读在五次写之后 —— 进程等不到那一步。清空之后每个中间态都是「部分键」
     * = `load()` 返回 `null` = 零请求，代价只是丢一次绑定。
     *
     * 回读比对负责另一头：存储吞掉某一格写入（[Preferences.write] 不回报成功）时，
     * **换址**路径会整条清空再抛 [IllegalStateException]（清空本身也失败时，异常消息明说
     * 「could not be cleared」并点名残留字段）；**同址**路径**不清空**（清掉就是把还能用的
     * 旧凭据弄成不可读，即本函数要修的那个 bug），只抛异常、把旧记录留在原地。两条路径都
     * 不会把「读不回来 / 读回来的是旧凭据」当成写成功返回给调用方。
     *
     * `require` 拒绝发生在任何盘面动作之前：此时存储**一个键都没动**，旧记录原封不动
     * （`load()` 仍读得出来、仍属于旧 endpoint）。别把它和下面「半写后清空」的分支混为
     * 一谈 —— 那条会清盘面，这条不会；对另一台 core 的零请求来自 endpoint 不匹配（P1-6），
     * 不是来自「记录被清掉」。
     *
     * @param nowSeconds 绑定的时刻（Unix 秒）；测试注入，生产用 [epochNowSeconds]。
     *   绝对过期时间 = `nowSeconds + session.expiresIn`。
     * @return **回读确认过**的那一份记录（调用方可以立刻用它判断过期）。
     * @throws IllegalArgumentException 参数契约不符（任一 token / deviceId 空白，或
     *   `expiresIn <= 0`）。校验在写之前，所以**盘面未动**：已有记录（若有）原封不动。
     * @throws IllegalStateException 存储没把这次写入落住，或（仅换址时）旧记录清不掉。
     *   换址：不写新记录且清空半写记录；同址：不写成功、但**保留**旧记录。异常消息只点名字段，
     *   不带 token。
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
        // ── 两条路径，盘面纪律不同 ──────────────────────────────────────────────
        // 换址（原来是别的 endpoint / 根本没有记录）：写前整条清空。桌面 actual 每键一次
        // `flush()`，所以下面五次写不是一个原子动作：先写 endpoint 会让磁盘短暂处于「新地址 +
        // 旧 token」，而回读校验要到五次写之后才跑 —— 进程在此之前被杀就永远跑不到。清空后
        // 每个中间态都是「部分键」= load() 返回 null = 零请求态。
        // 同址续绑（token 过期后重绑同一台 core —— 本批没有 refresh，这是**常态**路径）：不能
        // 清空。旧记录本来就是自洽的（endpoint 与五个字段都由同一台 core 发出），先删再写只会
        // 在「删掉 endpoint、下一格删除被吞」时把一份可用（哪怕过期）的凭据变成零请求态 ——
        // 那正是「续绑把还能用的凭据弄成不可读」这个 bug。不清空时，任何中断点盘上都还是一条
        // **属于同一台 core** 的记录；跨端混搭只在「endpoint 变了、token 没跟上」时才可能，
        // 同址时 endpoint 没变，拼不出「A 的 token 配 B 地址」。
        val existing = load()
        val sameEndpoint = existing?.endpoint == endpoint
        if (!sameEndpoint) {
            // 清空后逐键确认：某一格删除被 runCatching 吞掉时，不能带着那格旧 token 继续写新
            // endpoint（那正是本函数要消灭的组合）—— 此时没有安全的恢复手段，只能报告。
            val unclean = clearAndVerify()
            if (unclean.isNotEmpty()) {
                throw IllegalStateException(
                    "admin binding was not persisted: the previous record could not be cleared " +
                        "(${unclean.joinToString(", ") { fieldName(it) }} still present); " +
                        "refusing to write a new record over it (endpoint=$endpoint)",
                )
            }
        }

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
            if (sameEndpoint) {
                // 同址：盘上那条记录（哪怕混了旧 token / 旧 deviceId / 旧 expiresAt）仍然
                // **属于同一台 core** —— 清掉它就是把「还能用（最多只是过期）」的凭据变成
                // 不可读，也就是本批要修的那个 bug 原样复发。所以这里只报告、不清空。
                //
                // 为什么同址混搭无害：跨端混搭的风险是「A 的 bearer 配 B 地址」，前提是
                // endpoint 变了。同址时 endpoint 五格里的值前后完全一致，混出来的记录仍由
                // 同一台 core 的五格构成；最坏情况是拿一个旧（多半已过期）的 token 得到一个
                // 401，用户再绑一次 —— 比零请求态更接近可用。混搭也读不出「半条记录」：
                // 旧记录的五格都还在，写入只会逐格覆盖。
                //
                // 残余风险（refresh 批次要处理）：新 accessToken 配上旧 refreshToken /
                // 旧 deviceId 时，将来「用 deviceId+refreshToken 签名刷新」会失败 —— 那是
                // 401，不是泄漏；等那一批落地时，这条路径应改成「写失败就整条回滚到旧值」。
                throw IllegalStateException(
                    "admin binding was not persisted: the previous credential for the same endpoint " +
                        "was left in place; storage did not keep " +
                        mismatched.joinToString(", ") + " (endpoint=$endpoint)",
                )
            }
            // 换址：先清空再抛。半写记录留着，下一次 `load()` 就会读出「endpoint=B +
            // accessToken=A」，A 的 bearer 发给 B —— 这正是 P1-6 要挡的那件事；抛异常
            // 只是让调用方知道，不让存储本身恢复干净就还不够。
            val residue = clearAndVerify()
            // 结论（旧记录到底清干净没有）放在消息**开头**：它虽然只进日志/排障，但正是
            // 排查时要看的那半句；字段明细排在后面，截断也只截到明细。反过来写，200/300 字符
            // 的截断会把「could not be cleared」切掉，读日志的人就会以为清空成功了（P2-5）。
            val cleared = if (residue.isEmpty()) {
                "the half-written record was cleared"
            } else {
                "the half-written record could not be cleared (" +
                    residue.joinToString(", ") { fieldName(it) } + " still present)"
            }
            throw IllegalStateException(
                "admin binding was not persisted: $cleared; " +
                    "storage did not keep " + mismatched.joinToString(", ") +
                    " (endpoint=$endpoint)",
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

    /**
     * [clear] 之后逐键确认真的删干净了，返回**还留在存储里的键名**（空列表 = 干净）。
     *
     * 只用 `load() == null` 判定不够：`clear()` 里某一格删除被 `runCatching` 吞掉时，其它
     * 键都缺了，`load()` 照样返回 `null` —— 残留的那一格（可能是旧 `accessToken`）就留在
     * 盘上，下次写新 endpoint 时未必覆盖得到（写入本身也可能被吞）。
     *
     * 这一步只负责**报告**，不重试、也不静默：调用方拿到的非空列表就是「只能抛」的状态。
     * 键名是存储契约；异常里由 [fieldName] 转成给人看的那一份。
     */
    private fun clearAndVerify(): List<String> {
        clear()
        return BINDING_KEYS.filter { Preferences.read(it) != null }
    }

    /**
     * 删掉五个键。设备已在 core 侧撤销时也要调它，否则下一次启动会拿旧 token 发 401。
     *
     * 五次 `Preferences.write(key, null)` 各自 flush；中途被打断只会留下「部分键」，
     * `load()` 因此返回 `null`，仍是安全的零请求态。需要确认真的删干净（而不是相信
     * `write` 没报错）时用 [clearAndVerify]。
     */
    fun clear() {
        Preferences.write(KEY_ENDPOINT, null)
        Preferences.write(KEY_DEVICE_ID, null)
        Preferences.write(KEY_ACCESS_TOKEN, null)
        Preferences.write(KEY_REFRESH_TOKEN, null)
        Preferences.write(KEY_EXPIRES_AT, null)
    }
}
