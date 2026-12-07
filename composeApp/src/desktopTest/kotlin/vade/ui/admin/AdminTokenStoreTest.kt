package vade.ui.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.skin.InMemoryPreferenceStore
import vade.ui.skin.PreferenceStore
import vade.ui.skin.Preferences
import vade.ui.testutil.IsolatedPreferencesTest

/**
 * B11 · [AdminTokenStore.store] 的**回读校验**，以及它替 P1-6 挡下的那个漏洞。
 *
 * ## 被复测的漏洞（父代理已用真探针实测）
 *
 * `Preferences.write` 吞掉所有写失败（`Preferences.kt:55-57`），所以「写完那行代码」不等于
 * 「存进去了」。从 A 换绑到 B 时，若 `endpoint` 写成功、`accessToken` 写失败：
 *
 * ```
 * 存的 endpoint     = https://b.example:8444      （B：写成功了）
 * 存的 accessToken  = acc_A                      （A：没被覆盖，失败被吞）
 * accessTokenFor("https://b.example:8444") → acc_A   ← A 的 bearer 发给了 B
 * ```
 *
 * 修复后 `store` 回读 `load()` 逐字段比对，不符就 `clear()` 整条凭据再抛
 * [IllegalStateException]。本文件断言的是**修复后的行为**，不是「曾经抛出过异常」。
 *
 * ## 为什么用自定义 [PreferenceStore] 而不是 MockK
 *
 * 要复现的正是「写失败**不抛**、只是没落住」这一形状。自定义 store 的 `write` 直接 `return`
 * 就是三端实现的真实表现（异常已经被 `Preferences.write` 的 `runCatching` 吃掉），
 * 而任何「写时抛异常」的替身都会让测试在错误的层变绿。
 */
class AdminTokenStoreTest : IsolatedPreferencesTest() {

    private val now = 1_765_000_000L

    private val endpointA = "https://a.example:8444"
    private val endpointB = "https://b.example:8444"

    private fun session(
        accessToken: String,
        refreshToken: String = "ref_$accessToken",
        deviceId: String = "dev_$accessToken",
        expiresIn: Long = 900,
    ) = BindSession(
        deviceId = deviceId,
        label = "device",
        accessToken = accessToken,
        refreshToken = refreshToken,
        expiresIn = expiresIn,
        csrfToken = "csrf_$accessToken",
        setupRequired = true,
    )

    /**
     * 按 key 丢弃写入的存储；读取直通同一份 backing。
     *
     * 丢弃时**不抛、不回报**：这正是 [Preferences.write] 的 `runCatching` 之后调用方能看到
     * 的全部信息（什么也看不到）。传 `null`（= 删除）永远放行，否则 `clear()` 也会被拦下、
     * 修复本身失效。
     */
    private class DropWritesOn(
        private val backing: InMemoryPreferenceStore,
        private val keys: Set<String>,
    ) : PreferenceStore {

        override fun read(key: String): String? = backing.read(key)

        override fun write(key: String, value: String?) {
            if (value != null && key in keys) return
            backing.write(key, value)
        }
    }

    /** 存储里是否还留着任何一条绑定凭据的键。 */
    private fun storedBindingKeys(backing: InMemoryPreferenceStore): List<String> =
        backing.snapshot().keys.filter { it.startsWith("vade.admin.bind.") }

    // ============================================================ ① 漏洞本体

    @Test
    fun aHalfWrittenRecordIsClearedInsteadOfLeakingTheOldToken() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing

        // 1) 先完整绑定到 A。
        AdminTokenStore.store(session("acc_A"), endpointA, now)
        assertEquals("acc_A", AdminTokenStore.accessTokenFor(endpointA), "前置：A 已完整落盘")

        // 2) 换绑 B，但 KEY_ACCESS_TOKEN 那一格被存储丢掉（endpoint / deviceId / refresh /
        //    expiresAt 都写得进）。修复前这里会返回 tokens 并留下「endpoint=B + token=A」。
        Preferences.store = DropWritesOn(backing, setOf(AdminTokenStore.KEY_ACCESS_TOKEN))
        val failure = assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }

        // 消息点名了出问题的字段，且不带任何 token 值（它一路显示到 UI）。
        val message = failure.message.orEmpty()
        assertTrue(message.contains("accessToken"), "异常消息要点名字段：$message")
        assertFalse(message.contains("acc_A"), "异常消息不能带 token：$message")
        assertFalse(message.contains("acc_B"), "异常消息不能带 token：$message")

        // 漏洞本体：B 的新地址绝不能配上 A 的 bearer。
        assertNull(
            AdminTokenStore.accessTokenFor(endpointB),
            "A 的 bearer 绝不能因为一次半写就被归到 B 地址",
        )
        // 半写记录被整条清掉 —— 不是「A 的还能继续用」。
        assertNull(AdminTokenStore.accessTokenFor(endpointA), "清空是全量的，不挑字段")
        assertNull(AdminTokenStore.load(), "存储里不能留下任何读得出来的记录")
        assertEquals(
            emptyList(),
            storedBindingKeys(backing),
            "半写记录残留：${backing.snapshot()}",
        )
    }

    // ============================================================ ② 好路径没被搞坏

    @Test
    fun aSuccessfulStoreRoundTripsEveryField() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing

        val tokens = AdminTokenStore.store(
            session("acc_ok", refreshToken = "ref_ok", deviceId = "dev_ok", expiresIn = 600),
            endpointA,
            now,
        )

        // 五个字段全部按原样读回（data class 相等 = endpoint/deviceId/accessToken/
        // refreshToken/expiresAtEpochSeconds 全对上）。
        assertEquals(tokens, AdminTokenStore.load())
        assertEquals(endpointA, tokens.endpoint)
        assertEquals("dev_ok", tokens.deviceId)
        assertEquals("acc_ok", tokens.accessToken)
        assertEquals("ref_ok", tokens.refreshToken)
        assertEquals(now + 600, tokens.expiresAtEpochSeconds, "存绝对过期时间，不是剩余秒数")

        // 真的落到存储（不是只活在返回值里），键名用的是既有常量。
        val snapshot = backing.snapshot()
        assertEquals(endpointA, snapshot[AdminTokenStore.KEY_ENDPOINT])
        assertEquals("dev_ok", snapshot[AdminTokenStore.KEY_DEVICE_ID])
        assertEquals("acc_ok", snapshot[AdminTokenStore.KEY_ACCESS_TOKEN])
        assertEquals("ref_ok", snapshot[AdminTokenStore.KEY_REFRESH_TOKEN])
        assertEquals("${now + 600}", snapshot[AdminTokenStore.KEY_EXPIRES_AT])

        // 地址绑定仍然生效：同址拿得到、异址拿不到。
        assertEquals("acc_ok", AdminTokenStore.accessTokenFor(endpointA))
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }

    // ============================================================ ③ 第一格就失败

    @Test
    fun aWriteFailureOnTheEndpointKeyAlsoLeavesNothingBehind() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = DropWritesOn(backing, setOf(AdminTokenStore.KEY_ENDPOINT))

        val failure = assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("endpoint"), "异常消息要点名字段：$message")
        assertFalse(message.contains("acc_B"), "异常消息不能带 token：$message")

        // 其余四格写进去了，但整条记录被清掉：`load()` 不能凭「endpoint 缺了但 token 在」
        // 就把 token 当有效凭据，也不能留下一份半份记录给下次。
        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
        assertEquals(emptyList(), storedBindingKeys(backing), "半写记录残留：${backing.snapshot()}")
    }

    /**
     * 反向混搭：已有 A 的记录，换绑 B 时**第一格**（endpoint）失败，`accessToken` 等写成功。
     * 不校验的话会读出「endpoint=A + accessToken=B」—— 同样是把一份凭据交给了另一台机器。
     */
    @Test
    fun aFailedEndpointWriteDoesNotBindTheNewTokenToTheOldAddress() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)

        Preferences.store = DropWritesOn(backing, setOf(AdminTokenStore.KEY_ENDPOINT))
        assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }

        assertNull(AdminTokenStore.accessTokenFor(endpointA), "端点是 A、token 是 B 也是泄漏")
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
        assertNull(AdminTokenStore.load())
    }

    // ============================================================ ④ 真的落到 NotSaved

    @Test
    fun aWriteFailureThroughPersistAdminBindingIsReportedAsNotSavedAndKeepsNoToken() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = DropWritesOn(backing, setOf(AdminTokenStore.KEY_ACCESS_TOKEN))

        val outcome = persistAdminBinding(
            session("acc_B"),
            AdminBindPlan.Ready(
                host = "b.example:8444",
                ticket = "ABCD2345EFGH6789JKLM2345PQ",
                password = "correct-horse-battery-staple",
                expectedFp8 = "9f2c4b7e1a3d5c60",
                scheme = AdminEndpoint.SCHEME_HTTPS,
            ),
            nowSeconds = now,
        )

        // T1 的 IllegalStateException 必须落在这层：不能变成崩、也不能变成 Saved。
        val notSaved = assertIs<AdminBindPersist.NotSaved>(outcome)
        assertTrue(notSaved.message.contains("accessToken"), "NotSaved 要带 store 的细节：${notSaved.message}")
        assertFalse(notSaved.message.contains("acc_B"), notSaved.message)

        // 地址偏好写成了 B（用户填的那台），但凭据一个都没留下 → 零请求的未授权态。
        assertEquals(endpointB, AdminEndpointPrefs.endpoint()?.baseUrl)
        assertEquals(emptyList(), storedBindingKeys(backing), "凭据不能残留：${backing.snapshot()}")
        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }
}
