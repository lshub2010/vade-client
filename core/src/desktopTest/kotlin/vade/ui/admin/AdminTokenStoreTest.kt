package vade.ui.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.platform.InMemoryPreferenceStore
import vade.ui.platform.PreferenceStore
import vade.ui.platform.Preferences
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
 *
 * ## P1 复发的第二个窗口：五次写之间进程被杀
 *
 * `store` 曾经是「五次写 → 回读」。桌面 actual 每键一次 `flush()`，所以写 endpoint 那一刻
 * 磁盘上就已经是「endpoint=B + token=A」，而进程若死在那里，回读根本不会跑 —— 半写记录
 * 永久留在盘上，和修复前一样。修复是**写前先 `clear()`**（[AdminTokenStore.store]），
 * 让每个中间态都变成「部分键」= `load()` 返回 null。[DiesOnWrite] 就是那个「死在一半」的
 * 存储，下面两条测试钉住的是**磁盘状态**，不是「抛没抛异常」。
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

    /**
     * 写到第 [dieOn] 次（非删除的）`write` 时「进程死掉」的存储 —— 复现 P1 的那个窗口。
     *
     * 桌面 actual 每键一次 `flush()`：写 endpoint 那一刻磁盘上就已经是「新地址 + 旧 token」，
     * 而回读校验在五次写之后才跑。进程死在那儿，回读永远不会执行，只有写前的 `clear()` 能救。
     *
     * 死法：先置 `dead` 再抛 [OutOfMemoryError]。`Preferences.write` 的 `runCatching` 捕的是
     * `Throwable`，这次异常会被吞掉 —— 这正是真实存储的形状（调用方看不到写失败）；`dead`
     * 保证此后的写入一律不落盘（死进程不再写），而 `read` 仍返回**磁盘上**已经写下去的东西
     * （磁盘活得比进程久）。删除（`null`）不计入次数：写前的 `clear()` 会把配额吃光。
     *
     * [silentlyDropped] 里的键写/删都不生效且不计次 —— 模拟 `clear()` 里某次删除被
     * `runCatching` 吞掉、那一格永远清不掉。
     */
    private class DiesOnWrite(
        private val backing: InMemoryPreferenceStore,
        private val dieOn: Int,
        private val silentlyDropped: Set<String> = emptySet(),
    ) : PreferenceStore {

        private var persisted = 0
        private var dead = false

        override fun read(key: String): String? = backing.read(key)

        override fun write(key: String, value: String?) {
            if (dead || key in silentlyDropped) return
            if (value == null) {
                backing.write(key, value)
                return
            }
            if (persisted + 1 >= dieOn) {
                dead = true
                throw OutOfMemoryError("simulated process death on write #${persisted + 1}")
            }
            backing.write(key, value)
            persisted++
        }
    }

    /**
     * 前 [allowDeletes] 次删除放行、之后按 [deletesToDrop] 吞掉删除；[writesToDrop] 里的键写入
     * 一并吞掉 —— 「半写之后的清空也失败」的那个存储。
     *
     * `store` 写前会 `clear()` 五个键，正好是前 5 次删除：放行它才能走到写入 + 回读。
     * [writesToDrop] 让回读比对出不一致（触发「清掉半写记录」这一步），而这一步的删除被吞掉，
     * 于是那一格旧/半写凭据留在盘上 —— 真实存储里 `Preferences.write(key, null)` 同样不回报
     * 失败，调用方只能靠回读发现。
     */
    private class DropDeletesAfter(
        private val backing: InMemoryPreferenceStore,
        private val allowDeletes: Int,
        private val deletesToDrop: Set<String>,
        private val writesToDrop: Set<String> = emptySet(),
    ) : PreferenceStore {

        private var deletes = 0

        override fun read(key: String): String? = backing.read(key)

        override fun write(key: String, value: String?) {
            if (value == null) {
                deletes++
                if (deletes > allowDeletes && key in deletesToDrop) return
                backing.write(key, value)
                return
            }
            if (key in writesToDrop) return
            backing.write(key, value)
        }
    }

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

    // ============================================================ ③b require 拒绝不动盘面

    /**
     * P2-7 · `require` 拒绝发生在 `clear()` **之前**：旧记录必须原封不动。
     *
     * 其它测试要么用全新盘面，要么只盯着「半写之后」；看不到「旧记录有没有被动过」。
     * 这里先存一份完整的 A，再用 `expiresIn = 0` 命中最后一个 `require`：若把校验挪到
     * `clear()` 之后（或删掉），A 会被清掉 / 被 B 覆盖，这条测试就会红。
     */
    @Test
    fun aRequireRejectionLeavesTheOldRecordUntouched() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing

        // 1) 先完整绑定到 A。
        AdminTokenStore.store(session("acc_A"), endpointA, now)
        val before = AdminTokenStore.load()
        assertEquals("acc_A", before?.accessToken, "前置：A 已完整落盘")

        // 2) 非法 session：expiresIn = 0 命中最后一个 require，异常类型必须是 IllegalArgumentException。
        val failure = assertFailsWith<IllegalArgumentException> {
            AdminTokenStore.store(session("acc_B", expiresIn = 0), endpointB, now)
        }
        assertTrue(failure.message.orEmpty().contains("expiresIn"), failure.message.orEmpty())

        // 3) 盘面一格都没动：旧记录仍读得出来，且仍然是 A 的。
        assertEquals(before, AdminTokenStore.load(), "require 拒绝不能清空/改写旧记录")
        assertEquals(endpointA, AdminTokenStore.load()?.endpoint)
        assertEquals("acc_A", AdminTokenStore.load()?.accessToken)
        assertEquals("acc_A", AdminTokenStore.accessTokenFor(endpointA), "旧绑定对旧地址仍有效")
        // P1-6 在这个分支同样成立：A 的 bearer 不会因为一次被拒绝的 store 被归到 B。
        assertNull(AdminTokenStore.accessTokenFor(endpointB), "require 分支也必须守住地址绑定")
        // 五个键逐一对照，防止未来只改其中一格。
        assertEquals(endpointA, backing.read(AdminTokenStore.KEY_ENDPOINT))
        assertEquals("dev_acc_A", backing.read(AdminTokenStore.KEY_DEVICE_ID))
        assertEquals("acc_A", backing.read(AdminTokenStore.KEY_ACCESS_TOKEN))
        assertEquals("ref_acc_A", backing.read(AdminTokenStore.KEY_REFRESH_TOKEN))
        assertEquals("${now + 900}", backing.read(AdminTokenStore.KEY_EXPIRES_AT))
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
        assertEquals(NotSavedReason.StorageRejected, notSaved.reason)
        assertTrue(
            notSaved.detail.contains("accessToken"),
            "detail 要带 store 的细节：${notSaved.detail}",
        )
        assertFalse(notSaved.detail.contains("acc_B"), notSaved.detail)
        // 用户正文是中文一句话，字段名只留在 detail 里（P2-6）。
        assertFalse(
            adminBindNotSavedText(notSaved.reason).contains("accessToken"),
            adminBindNotSavedText(notSaved.reason),
        )

        // 地址偏好写成了 B（用户填的那台），但凭据一个都没留下 → 零请求的未授权态。
        assertEquals(endpointB, AdminEndpointPrefs.endpoint()?.baseUrl)
        assertEquals(emptyList(), storedBindingKeys(backing), "凭据不能残留：${backing.snapshot()}")
        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }

    // ============================================================ ④b 清空也失败

    /**
     * P2-3 · 回读发现半写之后，**清空自己也失败**：那一格凭据留在盘上。
     *
     * 这条分支**没有**专属的 UI「安全提示」：所有 [AdminBindPersist.NotSaved] 共用
     * [adminBindNotSavedText] 按 `reason` 选出的同一句中文，残留信息只出现在折叠的
     * 「详情（排障用）」里（[AdminBindPersist.NotSaved.detail]）。写前清空失败那条分支
     * （[aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint]）同样会留一格旧凭据、
     * 同样把「could not be cleared」放进 detail —— 所以「唯一」无论指 UI 还是指盘面都不成立。
     * 它的独特之处只在异常消息的结论：说 `could not be cleared` 而不是 `was cleared`，
     * 以前零测试覆盖。断言三件事：
     *  1. `store` 抛 [IllegalStateException]；
     *  2. 消息说「could not be cleared」，**不谎报**「was cleared」；
     *  3. 点得出留在盘上的那个键。
     *
     * 盘面同时钉住：那格确实还在（否则这条测试测的是别的分支）。
     */
    @Test
    fun aFailedClearAfterAHalfWriteIsReportedAndNeverClaimsTheRecordWasCleared() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)

        Preferences.store = DropDeletesAfter(
            backing = backing,
            allowDeletes = 5, // 写前 clearAndVerify() 正好 5 次删除：放行，才能走到回读那一步
            deletesToDrop = setOf(AdminTokenStore.KEY_ACCESS_TOKEN), // 写后的清空删不掉这一格
            writesToDrop = setOf(AdminTokenStore.KEY_DEVICE_ID), // 制造回读不一致
        )
        val failure = assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }
        val message = failure.message.orEmpty()

        // ② 说的是「清不掉」；「was cleared」这半句绝不能出现。
        assertTrue(message.contains("could not be cleared"), "要报告清空失败：$message")
        assertFalse(message.contains("was cleared"), "不能谎报已清空：$message")
        // ③ 残留的键被点名，而且就在结论里（第一个分号之前）。
        assertTrue(
            message.substringBefore(";").contains("accessToken"),
            "结论里要点名删不掉的键：$message",
        )
        // 结论在消息开头：300 字符的 detail 上限再切也切不到它（P2-5）。
        assertTrue(
            message.startsWith(
                "admin binding was not persisted: the half-written record could not be cleared",
            ),
            "清空结论必须在开头：$message",
        )
        // 异常消息不能带 token 值。
        assertFalse(message.contains("acc_"), message)

        // 盘面：半写的 accessToken=B 真的还在 —— 报「清不掉」的事实依据。
        assertEquals("acc_B", backing.read(AdminTokenStore.KEY_ACCESS_TOKEN))
        assertNull(backing.read(AdminTokenStore.KEY_DEVICE_ID), "被丢的写入不能落盘")
        // 零请求：孤立的一格读不成记录。
        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }

    // ============================================================ ⑤ P1：写到一半进程被杀

    /**
     * T2 · `clear()` 里某一格删除被吞掉 → `store` 必须在写新记录**之前**停下。
     *
     * 存储在这里同时具备两种毛病：`KEY_ACCESS_TOKEN` 那格永远删不掉、写不进（旧值 `acc_A`
     * 留在盘上），并且第 2 次写入时进程就死。缺了写前的逐键校验，`store` 会先写 endpoint=B
     * —— 那一刻盘上就是「endpoint=B + token=A」，正是 P1；有了校验，它在写之前就抛。
     *
     * 停下时盘上只剩那一格孤立的值（`load()` 返回 null，不是一条记录），已经没有安全恢复
     * 手段 —— 只能报告，不能静默继续。
     */
    @Test
    fun aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)

        Preferences.store = DiesOnWrite(
            backing,
            dieOn = 2,
            silentlyDropped = setOf(AdminTokenStore.KEY_ACCESS_TOKEN),
        )
        val failure = assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("accessToken"), "消息要点名删不掉的那一格：$message")
        assertFalse(message.contains("acc_A"), "异常消息不能带 token：$message")

        // 关键：新 endpoint 一个字节都没写下去 —— 盘上不是「B + A」。
        assertNull(
            backing.read(AdminTokenStore.KEY_ENDPOINT),
            "旧记录没清干净就不许写新地址：写下去就是 endpoint=B + token=A",
        )
        assertEquals("acc_A", backing.read(AdminTokenStore.KEY_ACCESS_TOKEN), "那一格确实清不掉")
        assertNull(AdminTokenStore.load(), "孤立的那一格读不成记录")
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }

    /**
     * P1 · 第 3 格（`accessToken`）写下去时进程死掉。
     *
     * 死之前磁盘上已经有「endpoint=B + deviceId=B」，而且 A 的三格在修复前仍然在盘上 ——
     * 也就是一条**读得出来**的「endpoint=B + token=A」。写前 `clear()` 把 A 整条先删了，
     * 于是死时盘上只剩「部分键」，`load()` 返回 null。
     *
     * 这里断言的是**死那一刻之后磁盘上留下什么**：死进程不再写（[DiesOnWrite] 的 `dead`），
     * 而 `store` 后续的回读/清空都跑在死掉的存储上（写不落盘、只能读），所以最终状态就是
     * 死时的状态 —— 不是「回读校验救了它」。
     */
    @Test
    fun aFailedStoreLeavesNoTraceEvenIfTheProcessDiesMidWrite() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)
        assertEquals("acc_A", AdminTokenStore.accessTokenFor(endpointA), "前置：A 已完整落盘")

        // endpoint（第 1 格）、deviceId（第 2 格）落盘；第 3 格当场死。
        Preferences.store = DiesOnWrite(backing, dieOn = 3)
        assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }

        // 真的写到了第 3 格：新 endpoint 已在盘上 —— 否则这条测试什么也没验。
        assertEquals(endpointB, backing.read(AdminTokenStore.KEY_ENDPOINT))
        assertEquals("dev_acc_B", backing.read(AdminTokenStore.KEY_DEVICE_ID))

        // 而旧 token 必须已经被写前的 clear() 删掉：否则这就是「endpoint=B + token=A」。
        assertNull(
            backing.read(AdminTokenStore.KEY_ACCESS_TOKEN),
            "写前没 clear：磁盘上留下 endpoint=B + token=A，正是 P1",
        )

        // 中间态不可读：零请求，而不是把 A 的 bearer 发给 B。
        assertNull(AdminTokenStore.load(), "半写记录必须读不出来")
        assertNull(AdminTokenStore.accessTokenFor(endpointB), "B 地址不能配上 A 的 bearer")
        assertNull(AdminTokenStore.accessTokenFor(endpointA), "A 的记录也不该还在")
    }

    /**
     * P1 · 同一件事从「中间态」那一侧钉：换绑 A→B，写到第 2 格（`deviceId`）就停。
     *
     * 修复前此刻 `load()` 会给出「endpoint=B + accessToken=A」—— A 的 bearer 配上了 B 的
     * 地址，只差下一次启动去读它。写前 `clear()` 之后，这一刻 `load()` 已经是 null。
     */
    @Test
    fun clearBeforeWriteMakesTheIntermediateStateUnreadable() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)
        assertEquals("acc_A", AdminTokenStore.accessTokenFor(endpointA), "前置：A 已完整落盘")

        Preferences.store = DiesOnWrite(backing, dieOn = 2)
        assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_B"), endpointB, now)
        }

        // 「写到第二格停下」的真实盘面：新地址可见，凭据一个都不在。这正是 P1 要消灭的形状。
        assertEquals(endpointB, backing.read(AdminTokenStore.KEY_ENDPOINT), "断言的前提：新地址已落盘")
        assertNull(backing.read(AdminTokenStore.KEY_ACCESS_TOKEN), "旧 token 不能活到这一格之后")
        assertNull(backing.read(AdminTokenStore.KEY_REFRESH_TOKEN))
        assertNull(AdminTokenStore.load(), "中间态必须已经是 null，不能等回读才发现")
        assertNull(AdminTokenStore.accessTokenFor(endpointB))
    }

    // ============================================================ ⑥ 的工具：记录调用顺序的存储

    /**
     * 记录每次 `write`（含删除，值记作 `delete:<key>`）的存储；可选地吞掉指定键的删除 / 写入。
     *
     * 「删某一格被吞」是三端真实形状：`Preferences.write(key, null)` 里的失败同样被
     * `runCatching` 吃掉，调用方什么也看不到 —— 只有下一次 `read` 才能发现那一格还在。
     */
    private class RecordingStore(
        private val backing: InMemoryPreferenceStore,
        private val dropDeletes: Set<String> = emptySet(),
        private val dropWrites: Set<String> = emptySet(),
    ) : PreferenceStore {

        val ops: MutableList<String> = mutableListOf()

        override fun read(key: String): String? = backing.read(key)

        override fun write(key: String, value: String?) {
            if (value == null) {
                ops += "delete:$key"
                if (key in dropDeletes) return
                backing.write(key, null)
                return
            }
            ops += "write:$key"
            if (key in dropWrites) return
            backing.write(key, value)
        }
    }

    // ============================================================ ⑥ 同址续绑

    /**
     * B17 · **同址续绑**（token 过期后重绑同一台 core）：存储吞掉删除时，旧凭据必须仍然可读。
     *
     * 修复前 `store` 无条件先 `clear()`：删掉 `KEY_ENDPOINT` 成功、删 `KEY_ACCESS_TOKEN` 被吞，
     * `load()` 立刻返回 `null`（缺 endpoint/token），`clearAndVerify` 报残留 → `store` 在写之前
     * 抛错 → 用户从「有 token（只是过期）」掉到「零请求」。同址时旧记录本来就和 endpoint 自洽，
     * 先清空没有任何安全收益，只有这个代价。
     *
     * 断言的是**盘面**：`accessTokenFor(endpointA)` 不是 `null`（写成功就是 `acc_A2`），
     * 并且这次续绑一次删除都没做过。
     */
    @Test
    fun aSameEndpointRebindKeepsTheOldCredentialReadableWhenAWriteIsDropped() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing

        AdminTokenStore.store(session("acc_A"), endpointA, now)
        assertEquals("acc_A", AdminTokenStore.accessTokenFor(endpointA), "前置：A 已完整落盘")

        // token 过期后重绑同一台 core；这个存储删不掉 KEY_ACCESS_TOKEN 那一格。
        val recording = RecordingStore(backing, dropDeletes = setOf(AdminTokenStore.KEY_ACCESS_TOKEN))
        Preferences.store = recording

        val tokens = AdminTokenStore.store(session("acc_A2"), endpointA, now)

        // 同址不清空：一次删除都不该发生（换址路径有三条测试钉着）。
        assertEquals(
            emptyList(),
            recording.ops.filter { it.startsWith("delete:") },
            "同址续绑不该先清空：${recording.ops}",
        )
        // 关键：可用凭据没有被弄成不可读。
        assertNotNull(
            AdminTokenStore.accessTokenFor(endpointA),
            "同址续绑把可用凭据弄成不可读了：${backing.snapshot()}",
        )
        assertEquals(endpointA, AdminTokenStore.load()?.endpoint)
        assertEquals("acc_A2", tokens.accessToken, "写入没被丢时，新凭据应当生效")
        assertEquals("acc_A2", AdminTokenStore.accessTokenFor(endpointA))
        assertEquals("dev_acc_A2", backing.read(AdminTokenStore.KEY_DEVICE_ID))

        // 前提校验：这个存储确实删不掉那一格（否则上面「没发生删除」就只是空转）。
        Preferences.write(AdminTokenStore.KEY_ACCESS_TOKEN, null)
        assertEquals(
            "acc_A2",
            backing.read(AdminTokenStore.KEY_ACCESS_TOKEN),
            "前提：这个存储对该键的删除会被吞掉",
        )
    }

    /**
     * 同址续绑里**新 token 没被写进去**（比删除失败更常见的形态）：回读一定不一致。
     *
     * 这里钉住 T1 的判断：同址混搭（旧 token + 新 deviceId）**不算**问题 —— 五个值都出自同一台
     * core，拼不出「A 的 token 配 B 地址」。所以 `store` 只抛异常、**不清空**：清空就正好把
     * 「还能用（只是过期）」的旧凭据弄成不可读，也就是这个 bug 本身。
     */
    @Test
    fun aSameEndpointRebindThatDropsTheNewTokenLeavesTheOldOneReadable() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)

        val recording = RecordingStore(backing, dropWrites = setOf(AdminTokenStore.KEY_ACCESS_TOKEN))
        Preferences.store = recording

        val failure = assertFailsWith<IllegalStateException> {
            AdminTokenStore.store(session("acc_A2"), endpointA, now)
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("accessToken"), "消息要点名没落住的那一格：$message")
        assertTrue(message.contains("left in place"), "要说清旧记录留在原地：$message")
        assertFalse(message.contains("could not be cleared"), "同址不清空，不该出现清空结论：$message")
        assertFalse(message.contains("acc_"), "异常消息不能带 token：$message")

        // 盘面：旧 token 还在，endpoint 仍是 A，且一次删除都没发生。
        assertEquals(
            "acc_A",
            AdminTokenStore.accessTokenFor(endpointA),
            "同址写失败把可用凭据弄成不可读了：${backing.snapshot()}",
        )
        assertEquals(endpointA, backing.read(AdminTokenStore.KEY_ENDPOINT))
        assertEquals(emptyList(), recording.ops.filter { it.startsWith("delete:") }, "${recording.ops}")
        // 混搭确实存在（deviceId 已是新的），但 endpoint 没变 → 仍属于同一台 core。
        assertEquals("dev_acc_A2", backing.read(AdminTokenStore.KEY_DEVICE_ID))
    }

    /**
     * 防回归：**换址**仍然先清空（remove 全部发生在 put 之前）。
     *
     * 「同址不清空」不能顺手把换址也放过 —— 跨端混搭（endpoint=B + token=A）只靠写前清空挡。
     */
    @Test
    fun aCrossEndpointRebindStillClearsFirst() {
        val backing = InMemoryPreferenceStore()
        Preferences.store = backing
        AdminTokenStore.store(session("acc_A"), endpointA, now)

        val recording = RecordingStore(backing)
        Preferences.store = recording
        AdminTokenStore.store(session("acc_B"), endpointB, now)

        val firstDelete = recording.ops.indexOfFirst { it.startsWith("delete:") }
        val firstWrite = recording.ops.indexOfFirst { it.startsWith("write:") }
        assertTrue(firstDelete >= 0, "换址必须先清空：${recording.ops}")
        assertTrue(firstWrite > firstDelete, "remove 必须全部发生在 put 之前：${recording.ops}")
        assertEquals(
            5,
            recording.ops.count { it.startsWith("delete:") },
            "五个键逐一点名清空：${recording.ops}",
        )
        assertEquals(
            listOf(
                "delete:${AdminTokenStore.KEY_ENDPOINT}",
                "delete:${AdminTokenStore.KEY_DEVICE_ID}",
                "delete:${AdminTokenStore.KEY_ACCESS_TOKEN}",
                "delete:${AdminTokenStore.KEY_REFRESH_TOKEN}",
                "delete:${AdminTokenStore.KEY_EXPIRES_AT}",
            ),
            recording.ops.take(5),
            "清空顺序按 BINDING_KEYS：${recording.ops}",
        )

        // 换址后：B 可用、A 不可用（P1-6 不变）。
        assertEquals("acc_B", AdminTokenStore.accessTokenFor(endpointB))
        assertNull(AdminTokenStore.accessTokenFor(endpointA))
        assertEquals(endpointB, AdminTokenStore.load()?.endpoint)
    }
}
