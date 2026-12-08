package vade.ui.destinations

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import vade.ui.admin.AdminBindInterruptReceipt
import vade.ui.admin.AdminBindPersist
import vade.ui.admin.AdminBindPlan
import vade.ui.admin.AdminBindUnknownReason
import vade.ui.admin.BindError
import vade.ui.admin.BindResult
import vade.ui.admin.BindSession
import vade.ui.admin.NotSavedReason
import vade.ui.admin.adminBindNotSavedDetail
import vade.ui.admin.adminBindNotSavedText
import vade.ui.admin.adminBindUnknownHeadline
import vade.ui.skin.LocalSkin
import vade.ui.skin.material.MaterialSkin

/**
 * B20 · [AdminBindPage] 的**组合层**测试：钉住「结果未知 / 回执」那条接线。
 *
 * ## 为什么这个文件必须存在
 *
 * B9~B19 把「结果未知」从一个布尔位做成了三种来源（[AdminBindUnknownReason]）+ 一行进程级回执
 * （[AdminBindInterruptReceipt]），文案与决策函数全在 `admin/AdminBindForm.kt` 里、也全被
 * `AdminBindFormTest` 钉着 —— 但**页面那一层的接线一条测试都没有**：
 *
 * - 失败卡的小标题到底由 `adminBindErrorSectionLabel(error)` 决定（有没有真的接到
 *   `SectionLabel` 上）；
 * - `BindError.Network.stage == AfterBindSent` 时有没有真的调 `markAfterSendLost()`；
 * - `BindError.BoundButUnreadable` 有没有真的调 `markUnreadableReply(setupRequired)`；
 * - `unknown` 的**初值**有没有从 `AdminBindInterruptReceipt.pendingReason()` 读（而不是 `null`）；
 * - `unknownSetupRequired` 的初值有没有一起读；
 * - `unknown?.let { … }` 那张回执卡（含「我已确认」出口）有没有真的画出来。
 *
 * B21 又加了一条同类的：**「core 绑上了、本机没存住」那张卡的正文**（`AdminBindPage.kt` 的
 * `notSaved != null` 分支）。B15 把英文 `detail` 从正文挪进「查看详情」时只测了纯函数
 * `adminBindNotSavedText`；把页面那一行换回 `text = outcome.detail` 全部测试照样绿。T7 钉的是
 * 屏幕节点：正文那句中文、折叠态下 `detail` 一个字符都不上屏、点开才出现，外加 P2-1 那句
 * 「凭据 … 后过期」必须已经不在卡上。
 *
 * 审查的原话是「把 `AdminBindPage.kt:226-230` 整段删掉，86 条照样全绿」—— 因为上面每一项都是
 * `AdminBindPage` 里的**一行调用**，删了没有任何东西会红。这个文件就是那根销子。
 *
 * ## 怎么做到不碰网络
 *
 * [AdminBindPage] 的 `bind` / `persist` 是两个注入缝（`AdminBindPage.kt:126-134`）。这里注入的
 * `bind` 直接返回构造好的 [BindResult]，`persist` 只记一次调用 —— 一个请求都不发、一个字节都
 * 不落盘，也就没有偏好存储、没有 core、没有 `IsolatedPreferencesTest`。
 *
 * ## 表单怎么填
 *
 * 三个输入框的 tag 在 `AdminBindPage.kt` 底部（`ADMIN_BIND_*_FIELD_TAG`），但 tag 挂在**外层
 * Box** 上（`skin.TextField` 没有 modifier 形参），真正的可输入节点是里面的 `BasicTextField`。
 * 所以定位用 `hasSetTextAction() and hasAnyAncestor(hasTestTag(...))` —— 与 `PairingTlsUiTest`
 * 同一条做法。按钮同理：文案在可点节点的语义里，但 `onNodeWithText(...).performClick()` 在
 * 桌面上是**鼠标点击**，必须点在一个同时有 click action 的节点上。
 *
 * 本机没有 Compose 依赖，编译不了；这组用例由 CI 真跑（`client` job 的 desktopTest）。
 */
@OptIn(ExperimentalTestApi::class)
class AdminBindPageTest {

    // ------------------------------------------------------------------ 夹具

    /** 26 字符，全部取自 core 的 ticket 字母表（排除了 0 / O / 1 / I）。 */
    private val ticket = "ABCDEFGHJKLMNPQRSTUVWXYZ23"

    /** 手输 26 位码时必填的管理面地址。 */
    private val host = "192.168.1.10:8444"

    private val password = "correct-horse-battery-staple"

    /**
     * 一次**成功**绑定的响应形态（字段名与 `BindSession` 一致；三个凭据字段只在测试内存里活着）。
     *
     * `deviceId` / `label` 刻意用 core 那种机器串：NotSaved 卡要把它们念给用户听，也正是
     * [adminBindNotSavedDetail] 的输入。
     */
    private val boundSession = BindSession(
        deviceId = "dev_01",
        label = "device",
        accessToken = "acc_live_secret",
        refreshToken = "ref_live_secret",
        expiresIn = 900,
        csrfToken = "csrf_live_secret",
        setupRequired = true,
    )

    /**
     * 一次绑定的**观察点**：注入的 `bind` 收到了什么、`persist` 被调了几次。
     *
     * `binds.size == 1` 本身就是一条断言：它证明「开始绑定」真的走到了 `bind(plan)`，而不是在
     * `planAdminBind` 的本地校验里就被拒掉（那种情况屏上会出现「还差一步」，一次请求都不发）。
     *
     * 页面协程跑在组合的作用域上（`rememberCoroutineScope()`），与断言同一个测试线程；这里仍用
     * 普通 list，配合 `waitUntil` 读，不依赖「launch 一定是同步的」这个假设。
     */
    private class Wire {
        val binds = mutableListOf<AdminBindPlan.Ready>()
        var persists: Int = 0
        /** 宿主被通知「可以重读凭据了」的次数；NotSaved 时**必须**是 0。 */
        var bound: Int = 0
    }

    /**
     * 回执是**进程级单例**（这正是它存在的理由：跨组合活着）。测试之间必须清，否则上一条用例的
     * 回执会成为下一条的初值 —— 那种互相污染的红/绿都读不出结论。
     */
    @BeforeTest
    fun clearReceiptBefore() = AdminBindInterruptReceipt.clear()

    /** 用例结束后同样清掉，不要漏给同 JVM 里的 `AdminBindFormTest`（它也读这一个单例）。 */
    @AfterTest
    fun clearReceiptAfter() = AdminBindInterruptReceipt.clear()

    // ------------------------------------------------------- T1 · 第二跳丢回复

    /**
     * T1 · `AfterBindSent` 的传输失败上屏的必须是「结果未知」，**不是**「绑定没有成功」。
     *
     * 这条钉的是 `adminBindErrorSectionLabel(error)` 在页面上的接线（`AdminBindPage.kt:462`）：
     * 那一行如果被删成 `SectionLabel("绑定没有成功")`，B9 P1-1 那条「结果未知被说成确定失败」
     * 就原地复活，而用户会拿一个可能已被消费的码去重试。
     *
     * 同时断言标题用的是 [adminBindUnknownHeadline] 的 `LostAfterSent` 那一句（`没收到回复`），
     * 而不是 `Interrupted` 的那句（`被中断`）—— 两者都在「未知」骨架里，选错一个字就把
     * 「core 没回话」说成「你走了」。
     */
    @Test
    fun afterBindSentFailureShowsUnknownNotFailure() = runComposeUiTest {
        val wire = Wire()
        setBindPage(
            wire,
            BindResult.Failure(
                BindError.Network(
                    "connection reset while reading the POST /admin/bind reply",
                    BindError.Network.Stage.AfterBindSent,
                ),
            ),
        )
        fillForm()
        submitExpectingOneRequest(wire)

        assertShows("结果未知")
        assertDoesNotShow("绑定没有成功")
        assertShows(adminBindUnknownHeadline(AdminBindUnknownReason.LostAfterSent))
        // 当次不该**再**画一张回执卡：同一屏两张卡会让人以为出了两次事（见 AdminBindPage 的注释）。
        assertDoesNotShow(adminBindUnknownHeadline(AdminBindUnknownReason.Interrupted))
    }

    // --------------------------------------------------------- T2 · 第一跳失败

    /**
     * T2 · `BeforeBind` 的失败是**确定的失败**：小标题「绑定没有成功」、标题「没能和 core 完成
     * 这次请求」、下一步里明说「重试是安全的」。
     *
     * 与 T1 成对：同一张卡、同一段代码，只有 `stage` 不同，文案与结论必须相反。这一条还顺手
     * 证明 `BeforeBind` **不**留下「结果未知」回执（`when` 的 `else -> Unit` 那一支）。
     */
    @Test
    fun beforeBindFailureSaysRetryable() = runComposeUiTest {
        val wire = Wire()
        setBindPage(
            wire,
            BindResult.Failure(
                BindError.Network("Connection refused", BindError.Network.Stage.BeforeBind),
            ),
        )
        fillForm()
        submitExpectingOneRequest(wire)

        assertShows("绑定没有成功")
        assertShows("没能和 core 完成这次请求")
        assertShowsPart("重试是安全的")
        assertDoesNotShow("结果未知")
        assertNull(
            AdminBindInterruptReceipt.pendingReason(),
            "第一跳失败是确定的结局（ticket 一定没被消费），不许留「结果未知」回执：" +
                "那会让下次进页面白挂一张「不要直接重试」。",
        )
    }

    // ---------------------------------------------- T3 · 回执接线（最关键的一条）

    /**
     * T3 · `AfterBindSent` 的失败必须留下**进程级**回执（`markAfterSendLost()`）。
     *
     * 这是审查点名的接线：`AdminBindPage.kt:246-255` 那个 `when` 里的
     * `AdminBindInterruptReceipt.markAfterSendLost()`。整段删掉之后，当次那张失败卡还在屏上
     * （T1 仍然绿），但用户一关页、下次回来 `failure` 是 `null`、页面看起来像「什么都没发生」，
     * 他于是拿同一个码再点一次，得到「码已用过」—— B9 P1-1 的原形。所以**只有**这条用例
     * 会红：它断言的是组合之外还留着东西。
     */
    @Test
    fun afterBindSentFailureLeavesAReceiptForTheNextVisit() = runComposeUiTest {
        val wire = Wire()
        setBindPage(
            wire,
            BindResult.Failure(
                BindError.Network("socket reset", BindError.Network.Stage.AfterBindSent),
            ),
        )
        fillForm()
        submitExpectingOneRequest(wire)

        // 协程通常已经跑完；没跑完时给它 5s。不用 `waitUntil` 当唯一判据：超时异常会盖掉
        // 下面那句带上下文的消息。
        if (AdminBindInterruptReceipt.pendingReason() != AdminBindUnknownReason.LostAfterSent) {
            runCatching {
                waitUntil(timeoutMillis = 5_000) {
                    AdminBindInterruptReceipt.pendingReason() == AdminBindUnknownReason.LostAfterSent
                }
            }
        }
        assertEquals(
            AdminBindUnknownReason.LostAfterSent,
            AdminBindInterruptReceipt.pendingReason(),
            "第二跳丢响应必须记一条 LostAfterSent 回执（删掉 markAfterSendLost() 就会红）；" +
                "实际是 ${AdminBindInterruptReceipt.pendingReason()}",
        )
        assertTrue(
            AdminBindInterruptReceipt.isPending(),
            "回执要能被下一次进组合读到（isPending 必须为 true）",
        )
        assertFalse(
            AdminBindInterruptReceipt.pendingSetupRequired(),
            "丢响应那一种连 bind/info 都没拿到，无从判断是不是首绑 —— 不许猜 true",
        )
    }

    // ------------------------------------- T4 · 2xx 但读不懂回复：另一种回执

    /**
     * T4 · `BoundButUnreadable` 记的是**另一种**回执（`markUnreadableReply`），不是 LostAfterSent。
     *
     * 两者都是「本机没凭据」，但 core 那边的结局相反：这一种 core 已经用 2xx 确认绑上了，
     * 用户要做的确定动作是「去管理面删掉那台设备」。记错种类，下次进来就会看到「没收到回复，
     * 先去确认」—— 而其实不用确认，设备一定在。
     *
     * 同时钉住小标题的第二条分支（`adminBindErrorSectionLabel` 的 `BoundButUnreadable`）：
     * 「已绑定，缺凭据」而不是「绑定没有成功」。
     */
    @Test
    fun unreadableReplyLeavesAReceiptOfItsOwnKind() = runComposeUiTest {
        val wire = Wire()
        setBindPage(
            wire,
            BindResult.Failure(
                BindError.BoundButUnreadable(
                    "POST /admin/bind returned 2xx but the body had no access_token",
                    setupRequired = false,
                ),
            ),
        )
        fillForm()
        submitExpectingOneRequest(wire)

        assertShows("已绑定，缺凭据")
        assertDoesNotShow("绑定没有成功")
        assertShows(adminBindUnknownHeadline(AdminBindUnknownReason.UnreadableReply))

        if (AdminBindInterruptReceipt.pendingReason() != AdminBindUnknownReason.UnreadableReply) {
            runCatching {
                waitUntil(timeoutMillis = 5_000) {
                    AdminBindInterruptReceipt.pendingReason() == AdminBindUnknownReason.UnreadableReply
                }
            }
        }
        assertEquals(
            AdminBindUnknownReason.UnreadableReply,
            AdminBindInterruptReceipt.pendingReason(),
            "2xx 解析失败要记成 UnreadableReply（删掉 markUnreadableReply 那一支就会红）；" +
                "实际是 ${AdminBindInterruptReceipt.pendingReason()}",
        )
        assertFalse(
            AdminBindInterruptReceipt.pendingSetupRequired(),
            "step-up（setupRequired = false）那次的回执不许说「密码已生效」",
        )
    }

    // ------------------------------ T5 · 初值：上一次留下的回执要能被重新画出来

    /**
     * T5 · 回执卡的**初值接线**：`unknown = remember { pendingReason() }` 与
     * `unknownSetupRequired = remember { pendingSetupRequired() }`。
     *
     * 这两行是「跨组合」这件事的全部实现 —— 初值写成 `null`（或忘了读 `pendingSetupRequired`），
     * 回执就会永远只有「写进去」没有「读出来」，而任何一条提交路径都不会红。
     *
     * 这里**先**种一条回执再组合（模拟「上次关页 → 这次重新进来」），一次都不提交，屏上就
     * 应该有三段话；`setupRequired = true` 还要额外带出「你刚才设置的密码已经生效」那半句
     * —— 那是首绑读不懂回复时，用户唯一还能看到它的地方。
     */
    @Test
    fun aReceiptFromAPreviousVisitIsDrawnFromTheInitialValue() = runComposeUiTest {
        AdminBindInterruptReceipt.markUnreadableReply(setupRequired = true)

        val wire = Wire()
        setBindPage(wire, BindResult.Failure(BindError.Unauthorized))
        waitForIdle()

        assertEquals(
            0,
            wire.binds.size,
            "这条用例一次都不提交：回执卡必须靠初值自己冒出来",
        )
        assertShows(adminBindUnknownHeadline(AdminBindUnknownReason.UnreadableReply))
        assertShowsPart("你刚才在这一步设置的密码已经生效")
        onNodeWithTag(ADMIN_BIND_INTERRUPT_DISMISS_TAG).performScrollTo().assertExists()
    }

    // ------------------------------------- T6 · 「我已确认」：不重新提交也能清掉

    /**
     * T6 · 回执卡上的「我已确认」出口（`AdminBindPage.kt:520-530`）。
     *
     * 重新进页面时表单是空的、`adminBindReadyToSubmit` 为 false、「开始绑定」是灰的 —— 只靠
     * 「重新提交」清除的话，用户根本点不到那个按钮，提示会一直挂到进程重启。所以这个按钮是
     * 唯一不依赖重新提交的出口，它必须**同时**清掉两处（进程级回执 + 本次组合的 `unknown`）：
     * 少清一处，卡片要么不消失、要么下次进来又出现。
     */
    @Test
    fun theReceiptCardCanBeDismissedWithoutResubmitting() = runComposeUiTest {
        AdminBindInterruptReceipt.mark()

        setBindPage(Wire(), BindResult.Failure(BindError.Unauthorized))
        waitForIdle()

        val interrupted = adminBindUnknownHeadline(AdminBindUnknownReason.Interrupted)
        assertShows(interrupted)
        onNodeWithTag(ADMIN_BIND_INTERRUPT_DISMISS_TAG).performScrollTo().assertExists()

        onNode(hasText(ADMIN_BIND_INTERRUPT_DISMISS) and hasClickAction())
            .performScrollTo()
            .performClick()
        waitForIdle()

        assertFalse(
            AdminBindInterruptReceipt.isPending(),
            "点「我已确认」必须清掉进程级回执，否则下次进页面又冒出来",
        )
        assertDoesNotShow(interrupted)
    }

    // ------------------------- T7 · NotSaved 卡：正文中文、detail 折叠、不说「过期」

    /**
     * T7 · 「core 绑上了、本机没存住」那张卡（B21 P2-4 / P2-1）。
     *
     * 这条补的是一个**主修目标零 UI 断言**的洞：B15 的修法是「`detail` 只折叠在『查看详情』，
     * 正文只有中文」，但当时只测了纯函数 [adminBindNotSavedText]；把页面那一行的
     * `text = adminBindNotSavedText(outcome.reason)` 换回 `text = outcome.detail`（即 bug 原状），
     * 全部测试依旧通过。这里断言的是**屏幕上的节点**：
     *
     * 1. 正文 = [adminBindNotSavedText] 那一句（整句相等）；
     * 2. 折叠态下 `accessToken`（detail 里的英文原话）在语义树上**一个节点都没有** ——
     *    `outcome.detail` 直接当正文画时这一条立刻红；
     * 3. 点开「查看详情」之后它才出现 —— 证明 detail 只是被折叠、没有丢；
     * 4. 卡片上不出现「…后过期」：真机上 `load()` 恒 null、persist 永远 NotSaved，同一张卡曾经
     *    同时写着「凭据 15 分钟后过期」和「凭据没能写进本机存储」（P2-1 的自相矛盾），
     *    现在只留「设备 … 已在 core 登记，本机没有凭据」这一句确定的事实；
     * 5. NotSaved 不通知宿主（`onBound` 0 次）—— 本机没有可用凭据，宿主重读也只会读到 null。
     */
    @Test
    fun aNotSavedCardShowsChineseBodyNotTheRawDetail() = runComposeUiTest {
        val wire = Wire()
        val detail = "storage did not keep accessToken"
        setSuccessfulBindPage(
            wire,
            session = boundSession,
            persisted = AdminBindPersist.NotSaved(
                reason = NotSavedReason.StorageRejected,
                detail = detail,
            ),
        )
        fillForm()
        submitExpectingAPersist(wire)

        // 1 · 正文就是那一句中文，一字不差。
        assertShows(adminBindNotSavedText(NotSavedReason.StorageRejected))
        // 4 · 第二行说的是确定的事实，不是「凭据 … 后过期」。
        assertShows(adminBindNotSavedDetail(boundSession))
        assertDoesNotShowPart("后过期")

        // 2 · 折叠态：detail 的英文原话不在屏上（换回 `text = outcome.detail` 就红）。
        assertEquals(
            0,
            onAllNodesWithText("accessToken", substring = true).fetchSemanticsNodes().size,
            "detail 只该折叠在「查看详情」里，正文不许出现它的英文原话。当前屏上的文字：${texts()}",
        )

        // 3 · 点开「查看详情」：英文原话才出现（排障出口还在，没被顺手删掉）。
        onNode(hasText(ADMIN_BIND_DETAIL_COLLAPSED) and hasClickAction())
            .performScrollTo()
            .performClick()
        waitForIdle()
        assertTrue(
            onAllNodesWithText("accessToken", substring = true).fetchSemanticsNodes().isNotEmpty(),
            "点开「查看详情」后应看到存储的原话（这是本仓唯一的排障出口）。当前屏上的文字：${texts()}",
        )

        // 5 · 没存住 ≠ 绑好了：不许通知宿主去重读凭据。
        assertEquals(
            0,
            wire.bound,
            "NotSaved 时 onBound 一次都不该调：本机没有可用凭据，宿主重读只会读到 null",
        )
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 组合被测页面。`bind` 注入固定结局（不挂起、不建连接），`persist` 只记次数 ——
     * 这两处就是 `AdminBindPage` 的全部外部世界。
     */
    private fun ComposeUiTest.setBindPage(wire: Wire, result: BindResult) {
        setContent {
            CompositionLocalProvider(LocalSkin provides MaterialSkin()) {
                AdminBindPage(
                    onBack = {},
                    onBound = {},
                    bind = { plan ->
                        wire.binds += plan
                        result
                    },
                    persist = { _, _ ->
                        wire.persists += 1
                        AdminBindPersist.NotSaved(
                            reason = NotSavedReason.StorageRejected,
                            detail = "测试桩：失败路径不该走到落盘",
                        )
                    },
                )
            }
        }
        waitForIdle()
    }

    /**
     * 组合一个**成功**的绑定页面：`bind` 回 [BindResult.Success]，`persist` 回注入的那个结局。
     *
     * 与 [setBindPage] 分开、而不是给它加参数：失败路径那几条共用一句断言「`persist` 一次都不许
     * 被调用」，让它们共用一个可注入落盘结局的夹具，等于把那条断言的意义稀释掉。成功路径反过来
     * ——它**必须**走到 persist（否则 NotSaved 那张卡根本不会出现）。
     *
     * `onBound` 只记次数：NotSaved 时它必须是 0（本机没有可用凭据，宿主重读只会读到 null）。
     */
    private fun ComposeUiTest.setSuccessfulBindPage(
        wire: Wire,
        session: BindSession,
        persisted: AdminBindPersist,
    ) {
        setContent {
            CompositionLocalProvider(LocalSkin provides MaterialSkin()) {
                AdminBindPage(
                    onBack = {},
                    onBound = { wire.bound += 1 },
                    bind = { plan ->
                        wire.binds += plan
                        BindResult.Success(session)
                    },
                    persist = { _, _ ->
                        wire.persists += 1
                        persisted
                    },
                )
            }
        }
        waitForIdle()
    }

    /** 输入框的真节点：tag 在**外层 Box** 上，可输入的是里面的 `BasicTextField`。 */
    private fun fieldIn(tag: String) = hasSetTextAction() and hasAnyAncestor(hasTestTag(tag))

    /** 三个框按字段顺序填满（链接/码 → 地址 → 密码）。填完 `adminBindReadyToSubmit` 才为 true。 */
    private fun ComposeUiTest.fillForm() {
        onNode(fieldIn(ADMIN_BIND_INVITE_FIELD_TAG)).performTextInput(ticket)
        onNode(fieldIn(ADMIN_BIND_HOST_FIELD_TAG)).performTextInput(host)
        onNode(fieldIn(ADMIN_BIND_PASSWORD_FIELD_TAG)).performTextInput(password)
        waitForIdle()
    }

    /**
     * 点「开始绑定」，并断言这一次点击**真的**调到了注入的 `bind`。
     *
     * 不用 `onNodeWithText(…).performClick()`：桌面端 `performClick` 是鼠标点击，落点是 node
     * 中心；这里要求节点自身带 click action（`skin.Button` 的 `clickable` 会 merge 子节点的
     * 文案，所以文案与动作在同一个节点上）。
     */
    private fun ComposeUiTest.submitExpectingOneRequest(wire: Wire) {
        onNode(hasText(ADMIN_BIND_SUBMIT) and hasClickAction())
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForIdle()
        // 页面协程挂在组合作用域上，测试调度器上通常是同步跑完的；万一没有，这里再给它 5s。
        // 不用 `waitUntil` 当唯一判据：它在 0 次的时候只会抛一个 timeout，消息里就带不上
        // 屏上到底显示了什么（CI 日志里没有 stdout 可查）。
        if (wire.binds.isEmpty()) {
            runCatching { waitUntil(timeoutMillis = 5_000) { wire.binds.isNotEmpty() } }
        }

        assertEquals(
            1,
            wire.binds.size,
            "点「开始绑定」必须真的调用注入的 bind；0 次说明表单被本地校验拒了" +
                "（屏上会有「还差一步」）——当前屏上的文字：${texts()}",
        )
        assertEquals(
            ticket,
            wire.binds.single().ticket,
            "送进 bind 的 ticket 必须就是输入框里那一串（表单 → 计划这条线断了）",
        )
        assertEquals(
            0,
            wire.persists,
            "失败路径不许落盘：persist 只该在一次**成功**的绑定之后被调用",
        )
    }

    /**
     * 点「开始绑定」，等这一次提交真的走到**落盘**（成功路径的入口）。
     *
     * 与 [submitExpectingOneRequest] 只差最后一条断言：那条钉的是「失败 → persist 0 次」，这条钉
     * 的是「成功 → persist 恰好 1 次」。少了这一条，NotSaved 那张卡的用例会在「页面根本没保存」
     * 的情况下也绿 —— 它测的东西就完全不是它声称测的东西了。
     */
    private fun ComposeUiTest.submitExpectingAPersist(wire: Wire) {
        onNode(hasText(ADMIN_BIND_SUBMIT) and hasClickAction())
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForIdle()
        // 页面协程挂在组合作用域上，测试调度器上通常是同步跑完的；万一没有，这里再给它 5s。
        if (wire.persists == 0) {
            runCatching { waitUntil(timeoutMillis = 5_000) { wire.persists > 0 } }
        }

        assertEquals(
            1,
            wire.binds.size,
            "点「开始绑定」必须真的调用注入的 bind；0 次说明表单被本地校验拒了" +
                "（屏上会有「还差一步」）——当前屏上的文字：${texts()}",
        )
        assertEquals(
            1,
            wire.persists,
            "成功路径必须落盘一次（NotSaved 的卡片就是它的返回值画出来的）；" +
                "0 次说明 persist 的接线断了。当前屏上的文字：${texts()}",
        )
    }

    /** 屏上**有**这句（整句相等），并且真的滚到它、确认它可见。 */
    private fun ComposeUiTest.assertShows(text: String) {
        assertTrue(
            onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty(),
            "屏上应有「$text」。当前屏上的文字：${texts()}",
        )
        onAllNodesWithText(text).onFirst().performScrollTo().assertIsDisplayed()
    }

    /** 屏上**有**包含这句话的那一段（长文案按子串找）。 */
    private fun ComposeUiTest.assertShowsPart(part: String) {
        val matches = onAllNodesWithText(part, substring = true).fetchSemanticsNodes()
        assertTrue(matches.isNotEmpty(), "屏上应有包含「$part」的那句话。当前屏上的文字：${texts()}")
        onAllNodesWithText(part, substring = true).onFirst().performScrollTo().assertIsDisplayed()
    }

    /** 屏上**没有**这句（整句相等）。删错接线时最典型的表现是多出一句本该消失的话。 */
    private fun ComposeUiTest.assertDoesNotShow(text: String) {
        assertEquals(
            0,
            onAllNodesWithText(text).fetchSemanticsNodes().size,
            "屏上不该出现「$text」。当前屏上的文字：${texts()}",
        )
    }

    /**
     * 屏上**没有**任何一段包含这句话的文字（长文案按子串查）。
     *
     * [assertDoesNotShow] 只比整句，而「凭据 15 分钟后过期」那种矛盾句是长串的一部分（带设备
     * id、label，每个用例都不一样）—— 只能按子串查。
     */
    private fun ComposeUiTest.assertDoesNotShowPart(part: String) {
        assertEquals(
            0,
            onAllNodesWithText(part, substring = true).fetchSemanticsNodes().size,
            "屏上不该出现包含「$part」的那句话。当前屏上的文字：${texts()}",
        )
    }

    /**
     * 失败现场：把语义树上所有文本拼出来塞进断言消息。
     *
     * 桌面测试不转发 stdout，CI 日志里只看得到 `AssertionError: …`，所以「哪个节点没找到」必须
     * 自带上下文 —— 否则多跑一轮才知道屏上到底是什么。
     */
    private fun ComposeUiTest.texts(): List<String> =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
            .distinct()
}
