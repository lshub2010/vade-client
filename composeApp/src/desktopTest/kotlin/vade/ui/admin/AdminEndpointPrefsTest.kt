package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.skin.InMemoryPreferenceStore
import vade.ui.skin.Preferences
import vade.ui.testutil.IsolatedPreferencesTest

/**
 * B6 · 管理面地址的「解析 + 持久化」验收项。
 *
 * 全部是**行为**断言，不碰网络、不碰窗口、不碰真机偏好：`Preferences.store` 由
 * [IsolatedPreferencesTest] 在每个用例前换成新的 [InMemoryPreferenceStore]、**跑完原样放回**
 * （不是再塞一个新的——那会把同一 JVM 里后续测试类的 store 永久换掉），断言只落在内存表里。
 *
 * 覆盖八件事：
 *  ① 四种输入形态都解析成同一个规范地址；② 缺省值（无 scheme → http、无端口 → 8444）；
 *  ③ 拒绝清单逐条（空 / 空白 / 端口非数字 / 端口越界 / host 空 / 路径 / 查询串 / 片段 /
 *  非 http(s) scheme）；④ 往返持久化；⑤ 存了非法值 → 当没存过（不猜）；
 *  ⑥ [AdminEndpointPrefs.clear] 之后为 null；⑦ [AdminEndpoint.baseUrl] 不带尾斜杠；
 *  ⑧ 直接构造非法 [AdminEndpoint] 会被 `require` 拦住（构造即校验）。
 */
class AdminEndpointPrefsTest : IsolatedPreferencesTest() {

    /** 当前注入的存储（断言「真的写了什么」用，不读回真机）。 */
    private fun snapshot(): Map<String, String> =
        (Preferences.store as InMemoryPreferenceStore).snapshot()

    private fun reasonOf(raw: String): AdminEndpointError? =
        (evaluateAdminEndpoint(raw) as? AdminEndpointParse.Invalid)?.reason

    private fun parsed(raw: String): AdminEndpoint =
        assertNotNull(parseAdminEndpoint(raw), "'$raw' 应该是一个合法的管理面地址")

    // --- ① 四种输入形态 -------------------------------------------------------

    @Test
    fun bareHostAndPortParsesAsPlainHttp() {
        assertEquals(AdminEndpoint("http", "192.168.1.10", 8444), parsed("192.168.1.10:8444"))
    }

    @Test
    fun explicitHttpSchemeIsAccepted() {
        assertEquals(AdminEndpoint("http", "192.168.1.10", 8444), parsed("http://192.168.1.10:8444"))
    }

    @Test
    fun httpsSchemeIsKept() {
        val endpoint = parsed("https://core.example:8444/")
        assertEquals("https", endpoint.scheme)
        assertEquals("core.example", endpoint.host)
        assertEquals(8444, endpoint.port)
        assertTrue(endpoint.isSecure, "https 必须被记住，不能被规整成 http")
    }

    @Test
    fun singleLabelHostIsAccepted() {
        assertEquals(AdminEndpoint("http", "core.local", 8444), parsed("core.local:8444"))
    }

    @Test
    fun surroundingWhitespaceIsTrimmedButNotGuessed() {
        assertEquals(AdminEndpoint("http", "core.local", 8444), parsed("  core.local:8444  "))
    }

    @Test
    fun schemeCaseIsNormalised() {
        assertEquals(AdminEndpoint("https", "core.local", 8444), parsed("HTTPS://core.local:8444"))
    }

    /**
     * host 也要归一化：DNS 名大小写不敏感，KDoc 承诺「存进去的与读回来的永远是同一个写法」。
     *
     * 不归一化的话 `HTTP://Host:8444` 与 `http://host:8444` 会存成两个不同的字符串，
     * 用户今天写大写、明天写小写，偏好里就是两个值。
     */
    @Test
    fun hostCaseIsNormalised() {
        assertEquals("http://host:8444", parsed("HTTP://Host:8444").baseUrl)
        assertEquals("http://host:8444", parsed("http://HOST:8444").baseUrl)
        // 两种写法必须落到同一个规范形态（否则「规范」这个词就是假的）。
        assertEquals(parsed("HTTP://Host:8444"), parsed("http://host:8444"))
        // IPv6 的十六进制字母同样不敏感，方括号保留。
        assertEquals("[::ffff:1]", parsed("[::FFFF:1]:8444").host)
    }

    @Test
    fun bracketedIpv6LiteralIsAcceptedWithItsBracketsIntact() {
        val endpoint = parsed("[::1]:8444")
        assertEquals("[::1]", endpoint.host, "方括号必须留着，否则拼出来的 URL 无法解析")
        assertEquals("http://[::1]:8444", endpoint.baseUrl)
    }

    /**
     * 审查 P1 的回归钉子：方括号里的内容**必须按 IPv6 语法验**，不能只查字符集。
     *
     * 旧实现只要求「含冒号 + 字符都在 `[0-9a-zA-Z:.]` 里」，于是下面这些全部放行，
     * 会存成 `http://[:::]:8444` 这种连 URL 解析器都读不了的 baseUrl。
     */
    @Test
    fun malformedBracketedIpv6IsRejected() {
        val malformed = listOf(
            "[:::]:8444",                  // 三个连续冒号
            "[1:2:3]:8444",                // 只有 3 组
            "[:::::]:8444",                // 全冒号
            "[g:h]:8444",                  // g/h 不是十六进制
            "[1:2:3:4:5:6:7:8:9]:8444",    // 9 组
            "[1::2::3]:8444",              // 两个 ::
            "[%:%]:8444",                  // 只有区域分隔符
            "[]:8444",                     // 空方括号
            "[:]:8444",                    // 只有冒号
            "[::1]8444",                   // 方括号后没冒号
        )
        for (raw in malformed) {
            assertNull(parseAdminEndpoint(raw), "必须拒绝：$raw")
        }
    }

    /** 合法 IPv6 不能被上面的收紧误伤（尤其 `[::]` 全零地址）。 */
    @Test
    fun wellFormedBracketedIpv6IsStillAccepted() {
        val wellFormed = listOf(
            "[::]:8444",
            "[2001:db8::1]:8444",
            "[fe80::1%eth0]:8444",
            "[::ffff:192.0.2.1]:8444",
            "[2001:0db8:0000:0000:0000:0000:0000:0001]:8444",
            "[1:2:3:4:5:6:7:8]:8444",
            "[64:ff9b::192.0.2.33]:8444",
        )
        for (raw in wellFormed) {
            assertNotNull(parseAdminEndpoint(raw), "必须接受：$raw")
        }
    }

    // --- ② 默认值 -------------------------------------------------------------

    @Test
    fun missingSchemeDefaultsToPlainHttp() {
        assertEquals("http", parsed("core.local:8444").scheme)
        assertEquals("http", parsed("192.168.1.10").scheme)
    }

    @Test
    fun missingPortDefaultsTo8444() {
        assertEquals(8444, parsed("core.local").port)
        assertEquals(8444, parsed("https://core.example").port)
        assertEquals(8444, parsed("core.local/").port, "单个尾斜杠不该把「没写端口」变成非法")
    }

    // --- ③ 拒绝清单 -----------------------------------------------------------

    @Test
    fun emptyInputIsRejected() {
        assertNull(parseAdminEndpoint(""))
        assertNull(parseAdminEndpoint("   "))
        assertNull(parseAdminEndpoint("\t\n"))
        assertEquals(AdminEndpointError.Blank, reasonOf("   "))
    }

    @Test
    fun nonNumericPortIsRejected() {
        assertNull(parseAdminEndpoint("host:abc"))
        assertNull(parseAdminEndpoint("host:8444x"))
        assertNull(parseAdminEndpoint("host:+8444"), "带符号的数字不是端口")
        assertEquals(AdminEndpointError.InvalidPort, reasonOf("host:abc"))
    }

    @Test
    fun portOutOfRangeIsRejected() {
        assertNull(parseAdminEndpoint("host:0"), "端口 0 不是可拨的端口")
        assertNull(parseAdminEndpoint("host:70000"), "超过 65535 一律拒绝")
        assertNull(parseAdminEndpoint("host:99999999999999999999"), "超长数字不许靠溢出蒙混过关")
        assertEquals(AdminEndpointError.InvalidPort, reasonOf("host:0"))
        assertEquals(AdminEndpointError.InvalidPort, reasonOf("host:70000"))
    }

    @Test
    fun emptyPortAfterTheColonIsRejectedInsteadOfDefaulted() {
        assertNull(parseAdminEndpoint("host:"), "写了冒号却没写端口 = 漏填，不许悄悄补 8444")
        assertEquals(AdminEndpointError.MissingPort, reasonOf("core.local:"))
    }

    @Test
    fun emptyHostIsRejected() {
        assertNull(parseAdminEndpoint("http://:8444"))
        assertNull(parseAdminEndpoint(":8444"))
        assertEquals(AdminEndpointError.MissingHost, reasonOf("http://:8444"))
    }

    @Test
    fun aBarePortNumberIsNotTreatedAsAHost() {
        assertNull(parseAdminEndpoint("8444"), "`8444` 是端口写忘了 host —— 拼成 http://8444:8444 就是凭空捏地址")
        assertEquals(AdminEndpointError.InvalidHost, reasonOf("8444"))
    }

    @Test
    fun pathsQueriesAndFragmentsAreRejected() {
        assertNull(parseAdminEndpoint("http://h:8444/admin"))
        assertNull(parseAdminEndpoint("http://h:8444/admin/"))
        assertNull(parseAdminEndpoint("http://h:8444?x=1"))
        assertNull(parseAdminEndpoint("http://h:8444#frag"))
        assertNull(parseAdminEndpoint("core.local/admin"))
        assertEquals(AdminEndpointError.PathNotAllowed, reasonOf("http://h:8444/admin"))
        assertEquals(AdminEndpointError.PathNotAllowed, reasonOf("http://h:8444?x=1"))
        assertEquals(AdminEndpointError.PathNotAllowed, reasonOf("http://h:8444#frag"))
    }

    @Test
    fun nonHttpSchemesAreRejected() {
        assertNull(parseAdminEndpoint("ftp://h:8444"))
        assertNull(parseAdminEndpoint("ws://h:8444"))
        assertNull(parseAdminEndpoint("wss://h:8444"))
        assertNull(parseAdminEndpoint("file://h:8444"))
        assertEquals(AdminEndpointError.UnsupportedScheme, reasonOf("ftp://h:8444"))
    }

    @Test
    fun internalWhitespaceIsRejected() {
        assertNull(parseAdminEndpoint("h ost:8444"))
        assertNull(parseAdminEndpoint("host : 8444"))
        assertEquals(AdminEndpointError.Whitespace, reasonOf("core .local:8444"))
    }

    @Test
    fun halfASchemeSeparatorIsNotSilentlyRepaired() {
        // `http:/h:8444` 少了第二个斜杠：既不是合法 scheme（没有 `://`），也不是合法 host:port。
        assertNull(parseAdminEndpoint("http:/h:8444"))
        assertNull(parseAdminEndpoint("http://"))
    }

    @Test
    fun userInfoAndUnbracketedIpv6AreRejected() {
        assertNull(parseAdminEndpoint("user:pass@host:8444"), "本类没有凭据字段，@ 前面的东西不许静默丢掉")
        assertNull(parseAdminEndpoint("::1:8444"), "未加方括号的 IPv6 与 host:port:port 无法区分")
        assertNull(parseAdminEndpoint("["))
    }

    @Test
    fun explainTurnsTheReasonIntoOneDisplayableLine() {
        // 表单直接用这条：合法 → null，不合法 → 一句可以直接显示的中文。
        assertNull(explainAdminEndpoint("https://core.example:8444"))
        assertEquals(AdminEndpointError.MissingPort.message, explainAdminEndpoint("core.local:"))
        assertEquals(AdminEndpointError.Blank.message, explainAdminEndpoint("   "))
        assertEquals(AdminEndpointError.UnsupportedScheme.message, explainAdminEndpoint("ftp://h:8444"))
    }

    @Test
    fun everyReasonHasItsOwnNonEmptyMessage() {
        val messages = AdminEndpointError.entries.map { it.message }

        assertEquals(messages.size, messages.count { it.isNotBlank() }, "每条提示都要能直接显示给用户")
        assertEquals(messages.size, messages.toSet().size, "不同原因不许共用一句话，否则用户不知道该改哪里")
    }

    // --- ④ 持久化往返 ---------------------------------------------------------

    @Test
    fun storedEndpointReadsBackEqual() {
        val endpoint = AdminEndpoint("https", "core.example", 8444)

        AdminEndpointPrefs.storeEndpoint(endpoint)

        assertEquals(endpoint, AdminEndpointPrefs.endpoint())
    }

    @Test
    fun onlyTheCanonicalBaseUrlIsPersisted() {
        AdminEndpointPrefs.storeEndpoint(AdminEndpoint("https", "core.example", 8444))

        assertEquals(
            mapOf(AdminEndpointPrefs.KEY_ADMIN_ENDPOINT to "https://core.example:8444"),
            snapshot(),
            "偏好里只放规范的 baseUrl（带 scheme、带端口、无尾斜杠）",
        )
        assertEquals("vade.admin.endpoint", AdminEndpointPrefs.KEY_ADMIN_ENDPOINT, "键名是已发布的契约，不许顺手改名")
    }

    @Test
    fun aStoredNonCanonicalFormStillReadsBackBecauseItIsReparsed() {
        // 旧版本 / 手改写进去的短形态：读的时候重新解析，等价就接受。
        Preferences.store = InMemoryPreferenceStore(
            mapOf(AdminEndpointPrefs.KEY_ADMIN_ENDPOINT to "core.local:8444/"),
        )

        assertEquals(AdminEndpoint("http", "core.local", 8444), AdminEndpointPrefs.endpoint())
    }

    // --- ⑤ 存了非法值 → 当没存过（不猜） ----------------------------------------

    @Test
    fun garbageInTheStoreReadsAsNothing() {
        Preferences.store = InMemoryPreferenceStore(
            mapOf(AdminEndpointPrefs.KEY_ADMIN_ENDPOINT to "not an endpoint at all"),
        )

        assertNull(AdminEndpointPrefs.endpoint(), "存的东西不合现在的规则 = 没存过，绝不猜近似值")
    }

    @Test
    fun aStoredValueThatWouldNowBeRejectedReadsAsNothing() {
        val rejectedStoredValues = listOf(
            "ftp://core.local:8444",
            "http://core.local:70000",
            "http://core.local:0",
            "http://:8444",
            "http://core.local:8444/admin",
            "",
        )

        for (stored in rejectedStoredValues) {
            Preferences.store = InMemoryPreferenceStore(
                mapOf(AdminEndpointPrefs.KEY_ADMIN_ENDPOINT to stored),
            )
            assertNull(AdminEndpointPrefs.endpoint(), "存着 '$stored' 时 endpoint() 必须是 null")
        }
    }

    @Test
    fun readingGarbageDoesNotRewriteTheStore() {
        val garbage = "core.local:8444?legacy=1"
        Preferences.store = InMemoryPreferenceStore(
            mapOf(AdminEndpointPrefs.KEY_ADMIN_ENDPOINT to garbage),
        )

        assertNull(AdminEndpointPrefs.endpoint())

        assertEquals(garbage, snapshot()[AdminEndpointPrefs.KEY_ADMIN_ENDPOINT], "读失败不许顺手改用户的数据")
    }

    // --- ⑥ clear --------------------------------------------------------------

    @Test
    fun clearRemovesTheKey() {
        AdminEndpointPrefs.storeEndpoint(AdminEndpoint("http", "core.local", 8444))
        assertNotNull(AdminEndpointPrefs.endpoint())

        AdminEndpointPrefs.clear()

        assertNull(AdminEndpointPrefs.endpoint())
        assertNull(snapshot()[AdminEndpointPrefs.KEY_ADMIN_ENDPOINT], "clear 要真的删键，不是写空串")
        assertTrue(snapshot().isEmpty())
    }

    @Test
    fun clearOnAnEmptyStoreIsHarmless() {
        AdminEndpointPrefs.clear()

        assertNull(AdminEndpointPrefs.endpoint())
    }

    // --- ⑦ baseUrl 形状 -------------------------------------------------------

    @Test
    fun baseUrlIsSchemeHostPortAndNeverEndsWithASlash() {
        val cases = listOf(
            "192.168.1.10:8444" to "http://192.168.1.10:8444",
            "http://192.168.1.10:8444" to "http://192.168.1.10:8444",
            "https://core.example:8444/" to "https://core.example:8444",
            "core.local:8444" to "http://core.local:8444",
            "core.local" to "http://core.local:8444",
        )

        for ((raw, expected) in cases) {
            val endpoint = parsed(raw)
            assertEquals(expected, endpoint.baseUrl, "输入 '$raw' 的规范形态")
            assertFalse(endpoint.baseUrl.endsWith("/"), "baseUrl 不许带尾斜杠（AdminClient 会自己拼 /admin/api）")
        }
    }

    @Test
    /**
     * 真防重斜杠的是 `AdminClient.buildUrl` 的 `trimEnd('/')`，不是「两个字符串相加」。
     *
     * 旧写法 `assertEquals("...", endpoint.baseUrl + "/admin/api/skills")` 是恒真的
     * ——左边就是右边那个表达式的求值结果，证明不了任何事。这里用 MockEngine 走一遍
     * **真实的** [AdminClient]，断言它实际发出的 URL 只有一个斜杠。
     */
    @Test
    fun theRealClientBuildsExactlyOneSlashBeforeTheAdminPath() = runBlocking {
        var seenUrl: String? = null
        val engine = MockEngine { request ->
            seenUrl = request.url.toString()
            respond(
                content = "{}",
                status = HttpStatusCode.OK,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        val client = AdminClient(
            baseUrl = AdminEndpoint("http", "core.local", 8444).baseUrl,
            tokenProvider = { "t" },
            http = HttpClient(engine),
        )

        client.get("/admin/api/skills", SkillList.wireSerializer)

        assertEquals(
            "http://core.local:8444/admin/api/skills",
            seenUrl,
            "baseUrl 与 path 之间只能有一个斜杠",
        )
    }

    // --- ⑧ 构造即校验 ---------------------------------------------------------

    @Test
    fun anEndpointCannotBeConstructedWithAnUnsupportedScheme() {
        assertFailsWith<IllegalArgumentException> { AdminEndpoint("ftp", "core.local", 8444) }
        assertFailsWith<IllegalArgumentException> { AdminEndpoint("", "core.local", 8444) }
    }

    @Test
    fun anEndpointCannotBeConstructedWithAnEmptyHostOrABadPort() {
        assertFailsWith<IllegalArgumentException> { AdminEndpoint("http", "", 8444) }
        assertFailsWith<IllegalArgumentException> { AdminEndpoint("http", "core.local", 0) }
        assertFailsWith<IllegalArgumentException> { AdminEndpoint("http", "core.local", 65536) }
    }

    /**
     * 「构造即校验」要真的成立：`copy()` 会重跑 `init`，所以带空格的 host 也进不来。
     *
     * 旧实现只 `require(host.isNotEmpty())`，于是 `copy(host = "a b")` 能造出
     * `http://a b:8444` —— 一个 Ktor 解析不了的地址，而 KDoc 说的是「构造即校验」。
     */
    @Test
    fun copyCannotSmuggleInAnInvalidHost() {
        val good = AdminEndpoint("http", "core.local", 8444)
        assertFailsWith<IllegalArgumentException> { good.copy(host = "a b") }
        assertFailsWith<IllegalArgumentException> { good.copy(host = "") }
        assertFailsWith<IllegalArgumentException> { good.copy(host = "[:::]") }
        // 合法值仍能 copy 过去（收紧不能误伤）。
        assertEquals("http://[::1]:8444", good.copy(host = "[::1]").baseUrl)
    }
}
