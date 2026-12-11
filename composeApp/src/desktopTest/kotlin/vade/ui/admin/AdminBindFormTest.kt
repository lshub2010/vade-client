package vade.ui.admin

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EdDSA
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.XDH
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vade.ui.platform.Preferences
import vade.ui.testutil.IsolatedPreferencesTest

/**
 * B9 · 绑定表单的**纯逻辑**（[AdminBindForm] → [AdminBindPlan] → 文案 → 落盘 → token 供给）
 * 逐条验收。
 *
 * ## 为什么这些能真跑
 *
 * 被测对象（`admin/AdminBindForm.kt`）不 import 任何 `androidx.compose.*`，所以它能和 B8 的
 * 四个文件一起用 kotlinc 编出来、在 JVM 上跑真断言。Composable 薄壳（`AdminBindPage.kt`）
 * 不在本文件的覆盖范围内 —— 那条线上的「没编译过」写在交付报告里，不在这里假装。
 *
 * ## 最后一条是端到端的
 *
 * [aRealBindThroughTheFlowLandsTheTokenOnDisk] 不构造假的 `BindSession` 塞进去，而是让
 * [AdminBindFlow] 真的走两跳 HTTP（`MockEngine` 扮演 core，含真 Ed25519 `hello_sig`），
 * 再用 [persistAdminBinding] 落盘，最后用 [AdminTokenStore.accessTokenFor] 取回。
 * 这是「表单计划里的 baseUrl」与「token 落盘时的 endpoint」之间唯一的对账点：两边差一个
 * 字符，取回就是 null。
 */
class AdminBindFormTest : IsolatedPreferencesTest() {

    // ------------------------------------------------------------------ 夹具

    /** 26 字符，全部取自 core 的 ticket 字母表（排除了 0/O/1/I）。 */
    private val ticket = "ABCD2345EFGH6789JKLM2345PQ"

    private val password = "correct-horse-battery-staple"

    /** `vade://bind` 里 `h=` 的形态：`host:port`，无 scheme。 */
    private val uriHost = "192.168.1.10:8444"

    /** `fp8` 的合法形态：16 个 hex。 */
    private val fp8 = "9f2c4b7e1a3d5c60"

    private val invite = "vade://bind?h=$uriHost&fp=$fp8&t=$ticket&v=1"

    private fun uriForm(
        invite: String = this.invite,
        password: String = this.password,
    ) = AdminBindForm(invite = invite, password = password)

    // ============================================================ ① 输入 → 计划

    @Test
    fun anInviteLinkBecomesAnHttpsPlanCarryingTheLinksFingerprint() {
        val plan = assertIs<AdminBindPlan.Ready>(planAdminBind(uriForm()))

        assertEquals(uriHost, plan.host, "host 必须原样来自链接（不含 scheme）")
        assertEquals(ticket, plan.ticket)
        assertEquals(password, plan.password)
        assertEquals(fp8, plan.expectedFp8, "URI 路径必须带上 fp —— 否则指纹钉形同虚设")
        // 链接不带 scheme；管理面默认 TLS（core 对非回环管理面强制 https）。
        assertEquals(AdminEndpoint.SCHEME_HTTPS, plan.scheme)
        assertEquals("https://$uriHost", plan.endpoint?.baseUrl)
    }

    @Test
    fun aBareCodeUsesTheAddressFieldAndItsOwnScheme() {
        // 小写 + 连字符 + 空格：归一化交给 normalizeTicket（B8 已测），这里只确认能进计划。
        val plan = assertIs<AdminBindPlan.Ready>(
            planAdminBind(
                AdminBindForm(
                    invite = "abcd 2345-efgh-6789-jklm-2345-pq",
                    host = "http://127.0.0.1:8444",
                    password = password,
                ),
            ),
        )

        assertEquals(ticket, plan.ticket)
        assertEquals("127.0.0.1:8444", plan.host)
        assertEquals(AdminEndpoint.SCHEME_HTTP, plan.scheme, "地址框里写了 http，就用 http")
        assertNull(plan.expectedFp8, "手输码没有指纹可钉 —— 不许假装有")
        assertEquals("http://127.0.0.1:8444", plan.endpoint?.baseUrl)
    }

    @Test
    fun anAddressWithoutPortFallsBackToTheContractDefault() {
        val plan = assertIs<AdminBindPlan.Ready>(
            planAdminBind(AdminBindForm(invite = ticket, host = "core.local", password = password)),
        )
        // 缺端口 → 8444（AdminEndpoint.DEFAULT_PORT），不是「原样透传」。
        assertEquals("core.local:8444", plan.host)
        assertEquals("http://core.local:8444", plan.endpoint?.baseUrl)
    }

    @Test
    fun anEmptyOrUnrecognisableInviteIsRejectedBeforeAnyRequestExists() {
        val empty = assertIs<AdminBindPlan.Invalid>(planAdminBind(uriForm(invite = "   ")))
        assertTrue(empty.message.isNotBlank())

        val garbage = assertIs<AdminBindPlan.Invalid>(planAdminBind(uriForm(invite = "hello world")))
        assertTrue(garbage.message.isNotBlank())
        assertTrue(
            garbage.message != empty.message,
            "「没填」与「填错了」是两件事，文案不能一样（实际：$garbage / $empty）",
        )
        // 25 位码：长度不对，既不是 URI 也不是合法 ticket。
        assertIs<AdminBindPlan.Invalid>(planAdminBind(uriForm(invite = ticket.dropLast(1))))
    }

    @Test
    fun aBareCodeWithoutAnAddressIsRejectedNamingTheAddressField() {
        val plan = assertIs<AdminBindPlan.Invalid>(
            planAdminBind(AdminBindForm(invite = ticket, host = "  ", password = password)),
        )
        assertTrue(plan.message.contains("管理面地址"), "提示必须点名地址框，实际：${plan.message}")
    }

    @Test
    fun anIllegalAddressIsRejectedWithTheParsersOwnSentence() {
        // 提示与解析器同一份规则：[explainAdminEndpoint] 的原话，不是这里另写一句。
        val badScheme = assertIs<AdminBindPlan.Invalid>(
            planAdminBind(AdminBindForm(invite = ticket, host = "ftp://core.local:8444", password = password)),
        )
        assertEquals(AdminEndpointError.UnsupportedScheme.message, badScheme.message)

        val missingPort = assertIs<AdminBindPlan.Invalid>(
            planAdminBind(AdminBindForm(invite = ticket, host = "core.local:", password = password)),
        )
        assertEquals(AdminEndpointError.MissingPort.message, missingPort.message)
    }

    @Test
    fun anEmptyPasswordIsRejectedOnBothPathsAndSaysWhichPathItIs() {
        val uriPath = assertIs<AdminBindPlan.Invalid>(planAdminBind(uriForm(password = "")))
        val codePath = assertIs<AdminBindPlan.Invalid>(
            planAdminBind(AdminBindForm(invite = ticket, host = uriHost, password = "")),
        )
        assertTrue(uriPath.message.isNotBlank())
        assertTrue(codePath.message.isNotBlank())
        assertTrue(
            uriPath.message != codePath.message,
            "链接路径要提醒「链接里的码不是密码」，两条路的文案因此不同",
        )
    }

    @Test
    fun submitReadinessOnlyDependsOnInviteAndPassword() {
        assertFalse(adminBindReadyToSubmit(AdminBindForm()), "空表单当然不可提交")
        assertFalse(adminBindReadyToSubmit(AdminBindForm(invite = invite)), "缺密码不可提交")
        assertFalse(
            adminBindReadyToSubmit(AdminBindForm(invite = "   ", password = password)),
            "只有空白不算填了",
        )
        // URI 路径不需要地址框。
        assertTrue(adminBindReadyToSubmit(uriForm()))
        // 手输码路径：这里也放行，因为地址缺失由 planAdminBind 给出具体提示，
        // 按钮不该在用户还没看到提示前就灰着（灰按钮解释不了自己）。
        assertTrue(adminBindReadyToSubmit(AdminBindForm(invite = ticket, password = password)))
    }

    @Test
    fun neitherTheFormNorThePlanPrintsItsCredentials() {
        val formText = uriForm().toString()
        assertFalse(formText.contains(ticket), "表单 toString 不许带 ticket：$formText")
        assertFalse(formText.contains(password), "表单 toString 不许带密码：$formText")

        val plan = assertIs<AdminBindPlan.Ready>(planAdminBind(uriForm()))
        val planText = plan.toString()
        assertFalse(planText.contains(ticket), "计划 toString 不许带 ticket：$planText")
        assertFalse(planText.contains(password), "计划 toString 不许带密码：$planText")
        assertTrue(planText.contains("<redacted>"))
    }

    // ============================================================ ② 失败文案

    /**
     * 全部错误（十二个 object + 三个 data class 实例 —— `Network` 按两跳各算一条）。
     *
     * `Network` 必须两条都在列表里：两跳的标题 / 下一步**不一样**，只放一条就会把「第二跳也该
     * 分开说」这件事从测试里漏掉。
     */
    private val allErrors: List<BindError> = listOf(
        BindError.Unauthorized,
        BindError.ClockSkew,
        BindError.DeviceLimit,
        BindError.SetupLocked,
        BindError.KeyUnsupported,
        BindError.Overloaded,
        BindError.AuthFailed,
        BindError.OriginMismatch,
        BindError.FingerprintMismatch,
        BindError.InvalidArgument,
        BindError.Network("connection refused", BindError.Network.Stage.BeforeBind),
        BindError.Network("connection reset by peer", BindError.Network.Stage.AfterBindSent),
        BindError.Protocol("BIND_UNKNOWN", "core said no"),
        BindError.BoundButUnreadable("响应缺字段 'access_token'", setupRequired = false),
    )

    @Test
    fun everyBindErrorGetsItsOwnHeadline() {
        val headlines = allErrors.map(::adminBindErrorHeadline)
        headlines.forEach { assertTrue(it.isNotBlank(), "标题不能是空句") }
        assertEquals(
            headlines.size,
            headlines.toSet().size,
            "每种错误的标题必须两两不同，否则等于把下一步动作抹平：$headlines",
        )
        // 三种「看起来都像失败」的错误必须分开（任务书点名要求），第一跳与第二跳也要分开。
        val invalid = adminBindErrorHeadline(BindError.InvalidArgument)
        val protocol = adminBindErrorHeadline(BindError.Protocol(null, "x"))
        val network = adminBindErrorHeadline(
            BindError.Network("x", BindError.Network.Stage.BeforeBind),
        )
        val lost = adminBindErrorHeadline(
            BindError.Network("x", BindError.Network.Stage.AfterBindSent),
        )
        assertEquals(4, setOf(invalid, protocol, network, lost).size)
    }

    /**
     * 第一跳的文案**不许替 core 下结论**：它不覆盖「连不上」这一种情况。
     *
     * `BeforeBind` 里装着四种失败 —— 连不上、`bind/info` 超时（连上了但没回）、首跳的状态行收到
     * 了而 body 读到一半断了、设备密钥压根没生成出来。后三种里 core 明明在（甚至还应答过），
     * 所以旧文案「网络不通：没连上 core / 检查 core 是否在运行」是把用户送去查一台正在跑的机器。
     *
     * 这一跳唯一站得住的断言是**不消费 ticket、重试安全**，文案必须说这一句，而不是那一句。
     */
    @Test
    fun theBeforeBindCopyNeverClaimsTheCoreIsUnreachable() {
        // 超时的真实形态：连上了，只是对面没在时限内回话。
        val timedOut = BindError.Network(
            "SocketTimeoutException: connect timed out",
            BindError.Network.Stage.BeforeBind,
        )

        val headline = adminBindErrorHeadline(timedOut)
        assertFalse(headline.contains("没连上"), "超时时 core 是连得上的：$headline")
        assertFalse(headline.contains("网络不通"), "超时 / 应答异常不等于网络不通：$headline")

        val nextStep = adminBindErrorNextStep(timedOut)
        assertTrue(nextStep.contains("地址"), "四种原因里唯一共通的先查项是地址 / 端口：$nextStep")
        assertFalse(
            nextStep.contains("core 是否在运行"),
            "超时的时候 core 明明在跑，别把用户送去查它：$nextStep",
        )
        // 但「重试安全」必须留着 —— 这是这一跳唯一有价值的断言。
        assertTrue(nextStep.contains("重试"), "这一跳重试是安全的，必须直接说：$nextStep")
        assertTrue(nextStep.contains("邀请码"), "要说清为什么安全（这一跳不消费邀请码）：$nextStep")
    }

    @Test
    fun everyBindErrorGetsAnExecutableNextStep() {
        val steps = allErrors.map(::adminBindErrorNextStep)
        steps.forEach { assertTrue(it.isNotBlank(), "每种失败都要有下一步") }
        assertEquals(steps.size, steps.toSet().size, "下一步不能互相顶替：$steps")
    }

    /**
     * 技术细节只给「真的有原始信息」的那几种：传输层原话、core 的原始码、解析失败的原因。
     *
     * b13 起 [BindError.BoundButUnreadable] 也带上解析失败的本地原因（core 侧已经绑成功，
     * 细节是「为什么本机没接住凭据」的唯一线索），所以它和 Network / Protocol 一起带 detail。
     */
    @Test
    fun rawDetailOnlyForErrorsThatHaveOne() {
        assertEquals(
            "connection refused",
            adminBindErrorDetail(
                BindError.Network("connection refused", BindError.Network.Stage.BeforeBind),
            ),
        )

        val protocol = adminBindErrorDetail(BindError.Protocol("BIND_UNKNOWN", "core said no"))
        assertNotNull(protocol)
        assertTrue(protocol.contains("BIND_UNKNOWN"), "原始码要留着排障：$protocol")
        assertTrue(protocol.contains("core said no"))

        // core 没给 code 时不能拼出一个「 · 」开头的怪字符串。
        assertEquals("no code", adminBindErrorDetail(BindError.Protocol(null, "no code")))

        // 2xx 但读不懂：细节是解析失败的本地原因（不含凭据）。
        val unreadable = BindError.BoundButUnreadable(
            "响应缺字段 'access_token'",
            setupRequired = false,
        )
        val unreadableDetail = adminBindErrorDetail(unreadable)
        assertNotNull(unreadableDetail)
        assertTrue(unreadableDetail.contains("access_token"), unreadableDetail)
        assertNull(
            adminBindErrorDetail(BindError.BoundButUnreadable("  ", setupRequired = false)),
            "空白细节没有信息量",
        )

        for (error in allErrors.filterNot {
            it is BindError.Network || it is BindError.Protocol || it is BindError.BoundButUnreadable
        }) {
            assertNull(adminBindErrorDetail(error), "$error 不该硬塞技术细节")
        }
        assertNull(
            adminBindErrorDetail(
                BindError.Network("  ", BindError.Network.Stage.AfterBindSent),
            ),
            "空白消息没有信息量",
        )
    }

    /**
     * T4-2：2xx 但读不懂回复时，文案必须给出**可执行**的三件事：
     *
     * 1. core 那边已经绑成功（设备已登记、占了一个名额）；
     * 2. 本机没有 token / 凭据（所以现在用不了）；
     * 3. 下一步：去管理面**设备列表**找到刚登记的那台、**吊销**它，再用**新的邀请码**重绑。
     *    浏览器形态的管理面没有吊销按钮（只读会话，接口也会 403），所以文案还必须给出
     *    「停掉 core → `vade admin revoke-device --id <设备 id>` → 重新启动」这条唯一能走通的路。
     *
     * 同时钉住两句**不能**出现的话：「绑定没有成功」（假的，core 已经绑上了）与
     * 「确认是不是 Vade core」（用户会去查一个根本没问题的地址）。
     *
     * 这里把失败卡的文案（label / headline / nextStep）与回执卡的 detail 一起检查 —— 两条线
     * 都会在用户面前出现，任何一条说错都是同一个缺陷。
     */
    @Test
    fun anUnreadableReplyTellsTheUserToDeleteTheDeviceAtTheCore() {
        val error = BindError.BoundButUnreadable(
            "响应缺字段 'access_token'",
            setupRequired = false,
        )
        val label = adminBindErrorSectionLabel(error)
        val headline = adminBindErrorHeadline(error)
        val receiptDetail = adminBindUnknownDetail(AdminBindUnknownReason.UnreadableReply)
        val nextStep = adminBindErrorNextStep(error)
        val all = "$label $headline $receiptDetail $nextStep"

        // ① core 已经绑成功，设备已登记、占了名额。
        assertTrue(all.contains("已绑定") || all.contains("已登记"), "要说清 core 侧已经绑上：$all")
        assertTrue(all.contains("设备列表"), "要点名 core 的管理面设备列表：$all")
        assertTrue(all.contains("名额"), "要说清这台设备占了一个名额：$all")
        // ② 本机没有凭据。
        assertTrue(all.contains("凭据"), "要说清本机没拿到凭据：$all")
        // ③ 下一步可执行：吊销设备 + 用新邀请码重绑。
        assertTrue(nextStep.contains("吊销"), "下一步必须让用户去吊销设备：$nextStep")
        assertTrue(nextStep.contains("设备列表"), nextStep)
        assertTrue(nextStep.contains("新的邀请码"), "吊销完要回 core 取新码重绑：$nextStep")
        assertFalse(
            nextStep.contains("同一个码") || all.contains("同一个码"),
            "这个码已经确定用掉，不许再让用户试同一个码：$all",
        )

        // ④ 浏览器形态的管理面没有吊销按钮（只读会话 + 接口 403）：必须给出真能走通的 CLI 路径，
        //    并说清它要求先停服 —— 否则用户会以为命令坏了。
        assertTrue(nextStep.contains("浏览器"), "要覆盖「只有浏览器」的用户：$nextStep")
        assertTrue(nextStep.contains("revoke-device"), "必须写出真正可执行的命令：$nextStep")
        assertTrue(nextStep.contains("--id"), "命令必须带设备 id：$nextStep")
        assertTrue(nextStep.contains("停"), "必须先停掉 core，否则 CLI 会报错：$nextStep")
        assertTrue(nextStep.contains("fp8"), "要说清设备 id 从哪里拿：$nextStep")
        assertFalse(nextStep.contains("删掉"), "统一用「吊销」（与管理面按钮一致）：$nextStep")

        // 不能出现的话。
        assertFalse(all.contains("绑定没有成功"), "core 已经绑上了，不许说「绑定没有成功」：$all")
        assertFalse(all.contains("不是别的服务"), "这不是「连错了服务」，不许让用户去查地址：$all")

        // 小标题不许和卡片标题同义（b19 P2-5）：「core 侧已绑定，本机没有凭据」与
        // 「设备已在 core 上登记，但本机没拿到凭据」是同一句话，上下摆两遍只会稀释信息。
        assertEquals("已绑定，缺凭据", label, "小标题要压成一句短话：$label")
        assertNotEquals(headline, label)
    }

    /**
     * P2-6：首绑（`setup_required = true`）时 core 在设备入册**之前**就写下了 `admin.json`
     * （`core/vade/admin/bind.py:279-283`：先 `begin_initialize_bound`，再 `devices.add`），
     * 用户刚输入的密码已经生效；2xx 说明整笔事务跑完、没有回滚。
     *
     * 卡片不说的后果：用户以为「没绑上」，换个密码重来 —— 下一次是 step-up，core 拿**旧**密码
     * 比，页面报「密码不对」，一个完全正确的密码被告知错了。
     *
     * step-up（`setup_required = false`）时用户输的是已有密码，密码没变：一个字都不许提，
     * 否则就是假消息，还会让人以为密码被改了。两版必须是两句话。
     */
    @Test
    fun aFirstBindThatCouldNotBeReadSaysThePasswordIsAlreadyInEffect() {
        val firstBind = BindError.BoundButUnreadable(
            "响应缺字段 'access_token'",
            setupRequired = true,
        )
        val stepUp = BindError.BoundButUnreadable(
            "响应缺字段 'access_token'",
            setupRequired = false,
        )

        val firstCopy = adminBindErrorNextStep(firstBind)
        val stepUpCopy = adminBindErrorNextStep(stepUp)

        // 首绑：必须点名「密码已生效」，并说清下次重绑要用它验证。
        assertTrue(firstCopy.contains("密码"), "首绑必须说清密码的去向：$firstCopy")
        assertTrue(firstCopy.contains("密码已经生效"), "首绑必须说密码已经生效：$firstCopy")
        assertTrue(firstCopy.contains("重绑"), "要说清下次重绑用它验证：$firstCopy")
        assertFalse(
            firstCopy.replace("别换一个", "").contains("换一个密码"),
            "不能把「换一个」写成建议：$firstCopy",
        )

        // step-up：密码没变，不许提密码。
        assertFalse(stepUpCopy.contains("密码"), "step-up 没改密码，提它就是假消息：$stepUpCopy")
        assertNotEquals(firstCopy, stepUpCopy, "两版文案不能是同一句")

        // 两版共同的部分：仍然是「吊销设备 + 取新码重绑」，且破折号后指的是**刚才**那个码
        // （「这次这个码」紧跟「新的邀请码」，读起来像在说新码 —— b19 P2-5）。
        for (copy in listOf(firstCopy, stepUpCopy)) {
            assertTrue(copy.contains("吊销"), copy)
            assertTrue(copy.contains("新的邀请码"), copy)
            assertTrue(copy.contains("刚才那个码"), "要说「刚才那个码」：$copy")
            assertFalse(copy.contains("这次这个码"), "这个码已经用掉，指代必须明确：$copy")
            // 浏览器形态唯一能走通的路：CLI 吊销，且必须先停服。
            assertTrue(copy.contains("revoke-device"), "两版都要给出 CLI 命令：$copy")
            assertTrue(copy.contains("停"), "两版都要说明先停服：$copy")
        }
    }

    // ============================================================ ②b 中断回执

    /**
     * 中断不是失败：三段话必须说清「结果未知 + 不要直接重试 + 先去管理面确认」。
     *
     * 这一条钉的是审查报的那个空洞的一半 —— 文案不能缺项；另一半（`finally` 真的写回执）
     * 在 Composable 里，只能靠 CI 编译 + 人工走查，见交付报告。
     */
    @Test
    fun anInterruptedAttemptNeverReadsLikeAPlainFailure() {
        val headline = adminBindInterruptHeadline()
        val detail = adminBindInterruptDetail()
        val nextStep = adminBindInterruptNextStep()

        listOf(headline, detail, nextStep).forEach { assertTrue(it.isNotBlank(), "中断回执不能是空句") }
        assertEquals(3, setOf(headline, detail, nextStep).size, "三段话不能互相顶替")
        assertTrue(headline.contains("中断"), headline)
        assertTrue(headline.contains("未知"), "标题必须点明「结果未知」：$headline")

        // 不能写成「绑定失败」：那会诱导用户直接重试一个可能已用掉的 ticket。
        val all = "$headline $detail $nextStep"
        assertFalse(all.contains("绑定失败"), "中断不是失败：$headline / $detail")
        assertFalse(
            allErrors.map(::adminBindErrorHeadline).contains(headline),
            "中断的标题不能与任何一条真失败的标题撞句：$headline",
        )

        // 必须点名 ticket 可能已被消费，并给出唯一安全的下一步。
        assertTrue(all.contains("邀请码"), "要说清「码可能已经用掉」：$detail")
        assertTrue(nextStep.contains("不要直接重试"), nextStep)
        assertTrue(nextStep.contains("管理面"), "下一步是先去管理面确认：$nextStep")
        assertTrue(nextStep.contains("确认"), nextStep)
    }

    /** 回执不带任何凭据：它会在页面上显示，而且可能一直停在那里（进程级）。 */
    @Test
    fun theInterruptCopyCarriesNoCredentials() {
        val plan = assertIs<AdminBindPlan.Ready>(planAdminBind(uriForm()))
        val copy = adminBindInterruptHeadline() + adminBindInterruptDetail() + adminBindInterruptNextStep()
        assertFalse(copy.contains(plan.ticket), "回执不许带 ticket：$copy")
        assertFalse(copy.contains(plan.password), "回执不许带密码：$copy")
        assertFalse(copy.contains(plan.host), "回执不许带管理面地址：$copy")
    }

    /**
     * 第二跳丢响应也是「结果未知」，但它和「取消」不是同一种：回执要记下**哪一种**。
     *
     * 页面重新进组合时读 `pendingReason()` 选标题 —— 取消说「被中断」，第二跳丢响应说「已发出、
     * 没收到回复」。只记一个布尔值的话，用户关页再来会被告知「你离开这一页时请求还在路上」，
     * 而那次他根本没走（是 core 没回话），又是一句不准确的话。
     */
    @Test
    fun aLostResponseAfterTheBindWasSentIsItsOwnKindOfUnknown() {
        AdminBindInterruptReceipt.clear()

        AdminBindInterruptReceipt.markAfterSendLost()
        assertTrue(AdminBindInterruptReceipt.isPending(), "关页再回来必须还看得见")
        assertEquals(
            AdminBindUnknownReason.LostAfterSent,
            AdminBindInterruptReceipt.pendingReason(),
            "第二跳丢响应要记成 LostAfterSent，而不是 Interrupted",
        )

        // 同一位：一次新的中断覆盖它（同一时刻只可能有一次未处理的尝试）。
        AdminBindInterruptReceipt.mark()
        assertEquals(AdminBindUnknownReason.Interrupted, AdminBindInterruptReceipt.pendingReason())

        // 2xx 但读不懂回复是第三种来源：core 已经确认绑上，处置是「去删设备」。
        // 首绑与否必须一起记：关页再回来时当次那张失败卡已经没了，「密码已生效」只剩这条回执能说。
        AdminBindInterruptReceipt.markUnreadableReply(setupRequired = true)
        assertEquals(
            AdminBindUnknownReason.UnreadableReply,
            AdminBindInterruptReceipt.pendingReason(),
            "2xx 解析失败要记成 UnreadableReply，而不是笼统的 Interrupted / LostAfterSent",
        )
        assertTrue(
            AdminBindInterruptReceipt.pendingSetupRequired(),
            "首绑读不懂回复的那次，回执必须记住密码已经生效",
        )

        // 其余来源一律不带这个属性：取消 / 丢响应连 bind/info 都没拿到，无从判断是不是首绑。
        AdminBindInterruptReceipt.mark()
        assertFalse(AdminBindInterruptReceipt.pendingSetupRequired(), "取消不是首绑的证据")

        AdminBindInterruptReceipt.clear()
        assertNull(AdminBindInterruptReceipt.pendingReason(), "清掉之后没有哪一种")
    }

    /**
     * 三种「结果未知」共用骨架，但「为什么不知道」那半句必须不同，且都不能读成一次普通失败。
     * 第三种（2xx 但读不懂回复）更进一步：它连结局都是确定的（core 已绑上），所以下一步也不同。
     */
    @Test
    fun theThreeKindsOfUnknownEachSayWhyTheyDoNotKnow() {
        val interruptedHeadline = adminBindUnknownHeadline(AdminBindUnknownReason.Interrupted)
        val lostHeadline = adminBindUnknownHeadline(AdminBindUnknownReason.LostAfterSent)
        val unreadableHeadline = adminBindUnknownHeadline(AdminBindUnknownReason.UnreadableReply)
        assertEquals(
            adminBindInterruptHeadline(),
            interruptedHeadline,
            "B9 的旧入口必须是同一句话（不另起一套会漂移的文案）",
        )
        assertEquals(
            adminBindInterruptDetail(),
            adminBindUnknownDetail(AdminBindUnknownReason.Interrupted),
        )
        assertNotEquals(interruptedHeadline, lostHeadline, "两种未知的标题不能互相顶替")
        assertTrue(lostHeadline.contains("没收到回复"), lostHeadline)

        val lostDetail = adminBindUnknownDetail(AdminBindUnknownReason.LostAfterSent)
        assertFalse(
            lostDetail.contains("你离开这一页"),
            "第二跳丢响应时用户没离开，不能说「你离开这一页」：$lostDetail",
        )
        assertTrue(lostDetail.contains("邀请码"), "要说清码可能已经用掉：$lostDetail")
        assertTrue(lostDetail.contains("无法判断"), lostDetail)

        // 第三种不是「不知道」：core 用 2xx 明确说了成功，缺的是本机凭据。所以标题与细节都不能
        // 再写「无法判断」，否则用户会以为还得先去管理面确认 core 到底成没成。
        assertEquals(
            3,
            setOf(interruptedHeadline, lostHeadline, unreadableHeadline).size,
            "三种未知的标题必须两两不同：$interruptedHeadline / $lostHeadline / $unreadableHeadline",
        )
        assertTrue(unreadableHeadline.contains("凭据"), unreadableHeadline)
        val unreadableDetail = adminBindUnknownDetail(AdminBindUnknownReason.UnreadableReply)
        assertTrue(unreadableDetail.contains("2xx"), "要说清 core 返回的是成功状态：$unreadableDetail")
        assertTrue(unreadableDetail.contains("名额"), "要说清设备占了名额：$unreadableDetail")
        assertFalse(unreadableDetail.contains("无法判断"), "这一种是确定的，不能说无法判断：$unreadableDetail")

        // 下一步：前两种共用（处置相同：先确认），但绝不能出现裸露的「重试」许可。
        val nextStep = adminBindUnknownNextStep()
        assertTrue(nextStep.contains("不要直接重试"), nextStep)
        assertFalse(
            nextStep.replace("不要直接重试", "").contains("重试"),
            "「重试」只允许出现在否定句里：$nextStep",
        )
        // 第三种是例外：core 已确定绑上、这个码已确定用掉 —— 不再「确认没登记再试」。
        val unreadableNextStep = adminBindUnknownNextStep(AdminBindUnknownReason.UnreadableReply)
        assertNotEquals(nextStep, unreadableNextStep, "确定绑上的处置不能与「可能没成」共用一句")
        assertTrue(unreadableNextStep.contains("吊销"), unreadableNextStep)
        assertTrue(unreadableNextStep.contains("revoke-device"), "回执卡也要给出 CLI 出口")
        assertFalse(unreadableNextStep.contains("同一个码"), unreadableNextStep)
        // 回执卡走同一个入口，所以「首绑 → 密码已生效」这条也要能从它拿到（页面把回执里记的
        // pendingSetupRequired() 传进来）。
        val firstBindNextStep = adminBindUnknownNextStep(
            AdminBindUnknownReason.UnreadableReply,
            setupRequired = true,
        )
        assertTrue(firstBindNextStep.contains("密码"), "回执卡也要能说密码已经生效：$firstBindNextStep")
        assertNotEquals(unreadableNextStep, firstBindNextStep, "首绑与 step-up 的下一步不能是同一句")
        // 回执卡上的「怎么消失」是单独一句：只有画着「我已确认」按钮的卡片才带它。
        assertTrue(adminBindUnknownDismissNote().contains("我已确认"))
        assertEquals(
            adminBindInterruptNextStep(),
            nextStep + adminBindUnknownDismissNote(),
            "B9 的旧入口 = 共用下一步 + 消失说明",
        )
    }

    /**
     * 进程级回执：中断发生在页面**离开组合**的那一刻，所以标记必须活过组合 ——
     * 页面重新打开（新的 `remember`）时 `isPending()` 仍然要是 true。
     */
    @Test
    fun theInterruptReceiptOutlivesThePageThatRecordedIt() {
        AdminBindInterruptReceipt.clear()
        assertFalse(AdminBindInterruptReceipt.isPending(), "默认没有未处理的回执")

        AdminBindInterruptReceipt.mark()
        assertTrue(AdminBindInterruptReceipt.isPending(), "记下之后必须读得回来（新组合同样读它）")
        AdminBindInterruptReceipt.mark()
        assertTrue(AdminBindInterruptReceipt.isPending(), "重复 mark 不该把它推回未记录态")

        AdminBindInterruptReceipt.clear()
        assertFalse(AdminBindInterruptReceipt.isPending(), "用户重新提交 / 绑定成功之后要能清掉")
    }

    /**
     * 回执必须能被用户**在不重新提交的情况下**清掉。
     *
     * 这是审查报的那条 P2 的根：重新进页面时表单是空的（新组合），`adminBindReadyToSubmit`
     * 为 false → 「开始绑定」置灰。于是「重新提交时清掉」这条路径用户走不到，回执只能挂到进程
     * 重启。修复是回执卡上的「我已确认」按钮 —— 它做的事就是 `clear()`；这里钉住这个状态迁移，
     * 同时钉住文案真的写下了这个出口（否则按钮和文案会各自漂移）。
     */
    @Test
    fun theReceiptCanBeClearedWithoutResubmitting() {
        AdminBindInterruptReceipt.mark()
        assertTrue(AdminBindInterruptReceipt.isPending(), "前置：记下一条中断回执")

        // 「我已确认」按下的那一步：没有任何表单输入、没有 submit()，也能清掉。
        AdminBindInterruptReceipt.clear()
        assertFalse(AdminBindInterruptReceipt.isPending(), "用户已确认之后回执必须消失")

        // 幂等：按钮重复点、或 clear() 与「重新提交」的清除撞在一起都不该出错。
        AdminBindInterruptReceipt.clear()
        assertFalse(AdminBindInterruptReceipt.isPending(), "重复清除无副作用")

        // 不是一次性锁：清掉之后下一次中断仍然记得住。
        AdminBindInterruptReceipt.mark()
        assertTrue(AdminBindInterruptReceipt.isPending(), "清除只针对当前这一条，不关闭后续记录")
        AdminBindInterruptReceipt.clear()

        // 文案必须点名这个出口 —— 只写「下次点开始绑定会消失」就是那句话在用户点不到按钮时骗人。
        val nextStep = adminBindInterruptNextStep()
        assertTrue(nextStep.contains("我已确认"), "要告诉用户这里能清掉：$nextStep")
        // 提交按钮置灰的判断依据本身没有变化（回执不该顺手改动可提交性）。
        assertFalse(
            adminBindReadyToSubmit(AdminBindForm()),
            "空表单本来就不可提交 —— 正因如此才需要「我已确认」这个出口",
        )
    }

    // ============================================================ ③ 成功文案

    @Test
    fun settingThePasswordAndVerifyingItAreTwoDifferentSentences() {
        val first = adminBindSuccessTitle(setupRequired = true)
        val stepUp = adminBindSuccessTitle(setupRequired = false)
        assertTrue(first != stepUp)
        assertTrue(first.contains("设置"), "setup_required=true 是「设定了密码」：$first")
        assertTrue(stepUp.contains("验证"), "setup_required=false 是「验证了密码」：$stepUp")
    }

    @Test
    fun expiryTextOnlyConvertsExactMinutesAndHours() {
        assertEquals("15 分钟", adminBindExpiryText(900))
        assertEquals("2 小时", adminBindExpiryText(7200))
        assertEquals("45 秒", adminBindExpiryText(45), "780 秒不许四舍五入成「13 分钟」")
        assertEquals("有效期未知", adminBindExpiryText(0))
    }

    @Test
    fun theSuccessDetailShowsTheDeviceAndExpiryButNoToken() {
        val session = BindSession(
            deviceId = "dev_01",
            label = "device",
            accessToken = "acc_live_secret",
            refreshToken = "ref_live_secret",
            expiresIn = 900,
            csrfToken = "csrf_live_secret",
            setupRequired = true,
        )
        val detail = adminBindSuccessDetail(session)
        assertTrue(detail.contains("dev_01"), detail)
        assertTrue(detail.contains("15 分钟"), detail)
        assertFalse(detail.contains("acc_live_secret"), "token 一个字符都不许进 UI：$detail")
        assertFalse(detail.contains("ref_live_secret"), detail)
        assertFalse(detail.contains("csrf_live_secret"), detail)
    }

    /**
     * P2-6 · 「core 绑上了、本机没存住」的正文只能是中文一句话。
     *
     * 以前它把 `store` 的英文异常原话拼在后面（`storage did not keep accessToken …`），用户在
     * 中文页面里看到的是一条中英混杂、还带着内部字段名的长句。现在英文原话只走
     * `detail`（日志/「详情」），正文按 [NotSavedReason] 选一句中文。
     */
    @Test
    fun notSavedCopyIsChineseOnlyAndKeepsTheStoresEnglishOutOfTheBody() {
        for (reason in NotSavedReason.entries) {
            val text = adminBindNotSavedText(reason)
            assertTrue(text.isNotBlank(), "$reason 的正文不能是空串")
            // 真·语言判定，不是黑名单：正文里不许出现任何两个字母以上的拉丁词。黑名单只挡它
            // 列举过的那几个词（`accessToken` / `endpoint` / …），detail 里换一条别的英文原话
            // 照样溜过去。产品名 core 是唯一白名单 —— 它的「中文名」就是 core，页面别处也这么写。
            val latin = Regex("[A-Za-z]{2,}").findAll(text)
                .map { it.value }
                .filter { it != "core" }
                .toList()
            assertEquals(
                emptyList<String>(),
                latin,
                "$reason 的正文里不该有英文（命中 $latin）：$text",
            )
            // 用户要做的两个决定：重启要重绑、重试要新码（旧码已被 core 消费）。
            assertTrue(text.contains("重启后需要重新绑定"), "$reason：$text")
            assertTrue(text.contains("新邀请码"), "$reason：$text")
        }
        // AddressInvalid 连「写」都没发生，不能和「存储写不进去」共用一句假话。
        assertNotEquals(
            adminBindNotSavedText(NotSavedReason.AddressInvalid),
            adminBindNotSavedText(NotSavedReason.StorageRejected),
        )
    }

    /**
     * P2-1 · NotSaved 那张卡的**第二行**不能是「凭据 … 后过期」。
     *
     * 真机上 `AdminTokenStore.load()` 恒 null、`persistAdminBinding` 永远回
     * [AdminBindPersist.NotSaved]，所以同一张卡上曾经同时画着「凭据 15 分钟后过期」与「凭据没能
     * 写进本机存储」—— 没存下来的凭据没有「过期」这回事，前一句是假的，用户读到的是两句互相
     * 否证的话。这里钉住替身：只说设备已在 core 登记、本机没有凭据。
     *
     * 设备 id / label 是 core 给的机器串（`dev_…`），不参与「正文不许有英文」那条判定。
     */
    @Test
    fun theNotSavedCardSaysTheDeviceIsRegisteredAndNeverMentionsAnExpiry() {
        val session = session()
        val text = adminBindNotSavedDetail(session)

        assertTrue(text.contains(session.deviceId), "要点名是哪台设备：$text")
        assertTrue(text.contains(session.label), "要带上 core 给的设备名：$text")
        assertTrue(text.contains("已在 core 登记"), "core 侧确实绑上了，这句不能省：$text")
        assertTrue(text.contains("本机没有凭据"), "本机状态是这一行存在的理由：$text")
        assertFalse(text.contains("过期"), "没存下来的凭据不会过期，这里不许出现「过期」：$text")
        assertFalse(text.contains("accessToken"), "token 字段名一个字符都不许上屏：$text")
        assertNotEquals(
            adminBindSuccessDetail(session),
            text,
            "NotSaved 的第二行必须与成功那一行不同 —— 共用就是 P2-1 那个自相矛盾",
        )
    }

    // ============================================================ ④ 落盘 + 接线

    private fun session(
        accessToken: String = "acc_live_secret",
        expiresIn: Long = 900,
        deviceId: String = "dev_01",
        setupRequired: Boolean = true,
    ) = BindSession(
        deviceId = deviceId,
        label = "device",
        accessToken = accessToken,
        refreshToken = "ref_live_secret",
        expiresIn = expiresIn,
        csrfToken = "csrf_live_secret",
        setupRequired = setupRequired,
    )

    private fun httpsPlan(scheme: String = AdminEndpoint.SCHEME_HTTPS) = AdminBindPlan.Ready(
        host = uriHost,
        ticket = ticket,
        password = password,
        expectedFp8 = fp8,
        scheme = scheme,
    )

    @Test
    fun persistingASuccessKeysTheTokenToExactlyThatEndpoint() {
        val now = 1_765_000_000L
        val outcome = persistAdminBinding(session(), httpsPlan(), nowSeconds = now)

        val saved = assertIs<AdminBindPersist.Saved>(outcome)
        assertEquals("https://$uriHost", saved.tokens.endpoint)
        assertEquals(now + 900, saved.tokens.expiresAtEpochSeconds, "存的是绝对过期时间，不是剩余秒数")

        // 与 AdminClient 的取 token 入口对账：同址拿得到、异址拿不到。
        assertEquals("acc_live_secret", AdminTokenStore.accessTokenFor("https://$uriHost"))
        assertNull(AdminTokenStore.accessTokenFor("https://192.168.1.11:8444"), "异址绝不能拿到凭据")

        // 地址偏好也写了（技能页 / 记忆页的 baseUrl 来自它）。
        assertEquals("https://$uriHost", AdminEndpointPrefs.endpoint()?.baseUrl)

        // 三个键确实落到存储里（不是只活在返回值里）。
        val snapshot = (Preferences.store as vade.ui.platform.InMemoryPreferenceStore).snapshot()
        assertEquals("acc_live_secret", snapshot[AdminTokenStore.KEY_ACCESS_TOKEN])
        assertEquals("https://$uriHost", snapshot[AdminTokenStore.KEY_ENDPOINT])
        assertEquals("https://$uriHost", snapshot[AdminEndpointPrefs.KEY_ADMIN_ENDPOINT])
    }

    @Test
    fun aBrokenContractIsReportedAsNotSavedAndLeavesNoUsableToken() {
        // `expires_in = 0` 会被 AdminTokenStore.store 的 require 拒掉（它先于任何写入）。
        // 绑定本身已经成功（core 侧有记录），所以这里不能崩、不能报「绑定失败」，
        // 只能降级成「本机没保存」—— 而且落盘表里那一格必须真的是「拿到 null」。
        val outcome = persistAdminBinding(session(expiresIn = 0), httpsPlan())
        val notSaved = assertIs<AdminBindPersist.NotSaved>(outcome)
        // `require(expiresIn > 0)` 抛 IllegalArgumentException —— 契约没守住，算「写不进去」。
        assertEquals(NotSavedReason.StorageRejected, notSaved.reason)
        assertTrue(
            notSaved.detail.contains("expiresIn"),
            "detail 要点名被 require 拒掉的字段：${notSaved.detail}",
        )
        // 正文只画中文那一句：内部字段名只在 detail 里，不上屏（P2-6）。
        val userText = adminBindNotSavedText(notSaved.reason)
        assertTrue(userText.isNotBlank())
        assertFalse(userText.contains("expiresIn"), "正文混进了内部字段名：$userText")

        // 中途态：端点写下去了，token 没写 → load() 返回 null（不是半份可用凭据）。
        assertEquals("https://$uriHost", AdminEndpointPrefs.endpoint()?.baseUrl)
        assertNull(AdminTokenStore.load())
        assertNull(AdminTokenStore.accessTokenFor("https://$uriHost"))
    }

    @Test
    fun theProviderIsHonestWhenNothingIsBoundAndScopedWhenSomethingIs() {
        // 没有地址 → 恒 null（AdminClient 对空 token 一个请求都不发 = 诚实的未授权态）。
        assertNull(adminTokenProvider(null).invoke())
        assertFalse(isAdminBound(null))

        // 有地址但没绑定 → 依然 null。
        val endpoint = assertNotNull(parseAdminEndpoint("https://$uriHost"))
        assertNull(adminTokenProvider(endpoint).invoke())
        assertFalse(isAdminBound(endpoint))

        // 绑定之后 → 同一个 provider 立刻拿得到（不缓存，所以不需要失效通知）。
        persistAdminBinding(session(), httpsPlan())
        assertEquals("acc_live_secret", adminTokenProvider(endpoint).invoke())
        assertTrue(isAdminBound(endpoint))

        // 换了一台 core：地址不符，provider 必须闭嘴。
        val other = assertNotNull(parseAdminEndpoint("https://192.168.1.11:8444"))
        assertNull(adminTokenProvider(other).invoke())
        assertFalse(isAdminBound(other))

        // clear() 之后同样立刻失效。
        AdminTokenStore.clear()
        assertNull(adminTokenProvider(endpoint).invoke())
    }

    // ============================================================ ⑤ 端到端

    /** core 那一侧的 Ed25519 身份（`identity.py:47-56`）：`hello_sig` 要真签、客户端要真验。 */
    private val coreKeyPair = runBlocking {
        CryptographyProvider.Default.get(EdDSA).keyPairGenerator(EdDSA.Curve.Ed25519).generateKey()
    }

    private val corePub: ByteArray = runBlocking {
        coreKeyPair.publicKey.encodeToByteArray(EdDSA.PublicKey.Format.RAW)
    }

    /** `fp8 = SHA-256(core_pub)[:16]` —— 用生产同一个 provider 算，不是写死的字面量。 */
    private val derivedFp8: String = runBlocking {
        val digest = CryptographyProvider.Default.get(SHA256).hasher().hash(corePub)
        digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }.take(16)
    }

    private val challenge = ByteArray(32) { (it * 7 + 3).toByte() }

    private val fixedNow = 1_765_000_000L

    private val sessionJson = """
        {"device_id":"dev_e2e","label":"device",
         "access_token":"acc_e2e_secret","refresh_token":"ref_e2e_secret",
         "refresh_jti":"jti_1","expires_in":900,"mode":"device",
         "csrf_token":"csrf_e2e_secret"}
    """.trimIndent()

    private val serverKexPub: ByteArray = runBlocking {
        CryptographyProvider.Default.get(XDH).keyPairGenerator(XDH.Curve.X25519)
            .generateKey().publicKey.encodeToByteArray(XDH.PublicKey.Format.RAW)
    }

    private suspend fun signHello(kexPub: ByteArray, adminHost: String): String {
        val ticketHash = CryptographyProvider.Default.get(SHA256).hasher()
            .hash(ticket.encodeToByteArray())
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        val message = listOf(
            "vade-bind-hello-v1",
            Base64.Default.encode(kexPub),
            Base64.Default.encode(challenge),
            ticketHash,
            adminHost,
        ).joinToString("\n").encodeToByteArray()
        val signature = coreKeyPair.privateKey.signatureGenerator().generateSignature(message)
        return Base64.Default.encode(signature)
    }

    private suspend fun infoJson(adminHost: String): String = buildJsonObject {
        put("core_pub", Base64.Default.encode(corePub))
        put("fp8", derivedFp8)
        put("kex_pub", Base64.Default.encode(serverKexPub))
        put("challenge", Base64.Default.encode(challenge))
        put("setup_required", true)
        put("expires_at", fixedNow + 600)
        put("hello_sig", signHello(serverKexPub, adminHost))
    }.toString()

    /**
     * 真跑一遍：表单 → 计划 → [AdminBindFlow]（两跳 HTTP，`MockEngine` 扮演 core）→
     * [persistAdminBinding] → [AdminTokenStore.accessTokenFor]。
     *
     * 断言的核心不是「成功了」，而是**地址对账**：`plan.endpoint.baseUrl` 必须与 B8 在请求里
     * 实际用的 baseUrl 逐字相同，否则 token 存下去之后取不出来（技能页 / 记忆页永远未授权）。
     */
    @Test
    fun aRealBindThroughTheFlowLandsTheTokenOnDisk() = runBlocking {
        val recorded = mutableListOf<String>()
        val engine = MockEngine { request ->
            recorded += "${request.method.value} ${request.url}"
            val body = when (request.url.encodedPath) {
                "/admin/bind/info" -> infoJson(adminHost = uriHost)
                "/admin/bind" -> sessionJson
                else -> throw AssertionError("unexpected path: ${request.url.encodedPath}")
            }
            respond(
                content = body,
                status = HttpStatusCode.OK,
                headers = Headers.build { append(HttpHeaders.ContentType, "application/json") },
            )
        }
        val flow = AdminBindFlow(http = HttpClient(engine), nowSeconds = { fixedNow })

        // 邀请链接里的 fp 与 core 自报的 fp8 一致（夹具里 derivedFp8 就是真 core_pub 的哈希）。
        val plan = assertIs<AdminBindPlan.Ready>(
            planAdminBind(uriForm(invite = "vade://bind?h=$uriHost&fp=$derivedFp8&t=$ticket&v=1")),
        )

        val result = flow.bind(
            host = plan.host,
            ticket = plan.ticket,
            password = plan.password,
            deviceKeyPair = AdminBindCrypto.generateDeviceKeyPair(),
            expectedFp8 = plan.expectedFp8,
            scheme = plan.scheme,
        )
        val success = assertIs<BindResult.Success>(result)
        assertEquals("dev_e2e", success.session.deviceId)
        assertTrue(success.session.setupRequired, "setup_required=true 要一路带进 BindSession")
        assertEquals(
            listOf(
                "POST https://$uriHost/admin/bind/info",
                "POST https://$uriHost/admin/bind",
            ),
            recorded,
            "两跳的地址与方法必须与计划里的 baseUrl 逐字一致",
        )

        val saved = assertIs<AdminBindPersist.Saved>(
            persistAdminBinding(success.session, plan, nowSeconds = fixedNow),
        )
        assertEquals("https://$uriHost", saved.tokens.endpoint, "落盘 endpoint = 计划里的 baseUrl")
        assertEquals(
            "acc_e2e_secret",
            AdminTokenStore.accessTokenFor(plan.endpoint?.baseUrl ?: ""),
            "用计划自己的 baseUrl 必须取得到 token —— 这就是 ProfileScreen 接线要做的那一步",
        )
        assertEquals(fixedNow + 900, saved.tokens.expiresAtEpochSeconds)
        Unit
    }
}
