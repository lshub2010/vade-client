package vade.ui.admin

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.skin.InMemoryPreferenceStore
import vade.ui.skin.Preferences

/**
 * B6 · 管理面地址的「解析 + 持久化」验收项。
 *
 * 全部是**行为**断言，不碰网络、不碰窗口、不碰真机偏好：`Preferences.store` 在每个用例前
 * 换成一份新的 [InMemoryPreferenceStore]（`internal set` 同模块可见，与 `IsolatedPreferencesTest`
 * 同一种注入方式），断言只落在内存表里。
 *
 * 覆盖八件事：
 *  ① 四种输入形态都解析成同一个规范地址；② 缺省值（无 scheme → http、无端口 → 8444）；
 *  ③ 拒绝清单逐条（空 / 空白 / 端口非数字 / 端口越界 / host 空 / 路径 / 查询串 / 片段 /
 *  非 http(s) scheme）；④ 往返持久化；⑤ 存了非法值 → 当没存过（不猜）；
 *  ⑥ [AdminEndpointPrefs.clear] 之后为 null；⑦ [AdminEndpoint.baseUrl] 不带尾斜杠；
 *  ⑧ 直接构造非法 [AdminEndpoint] 会被 `require` 拦住（构造即校验）。
 */
class AdminEndpointPrefsTest {

    @BeforeTest
    fun setUp() {
        Preferences.store = InMemoryPreferenceStore()
    }

    @AfterTest
    fun tearDown() {
        Preferences.store = InMemoryPreferenceStore()
    }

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

    @Test
    fun bracketedIpv6LiteralIsAcceptedWithItsBracketsIntact() {
        val endpoint = parsed("[::1]:8444")
        assertEquals("[::1]", endpoint.host, "方括号必须留着，否则拼出来的 URL 无法解析")
        assertEquals("http://[::1]:8444", endpoint.baseUrl)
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
    fun baseUrlComposedWithAnAdminPathHasExactlyOneSlash() {
        val endpoint = AdminEndpoint("http", "core.local", 8444)

        assertEquals("http://core.local:8444/admin/api/skills", endpoint.baseUrl + "/admin/api/skills")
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
}
