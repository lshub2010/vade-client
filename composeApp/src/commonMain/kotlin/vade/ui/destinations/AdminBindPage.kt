package vade.ui.destinations

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.ui.UiText
import vade.ui.admin.AdminBindFlow
import vade.ui.admin.AdminBindForm
import vade.ui.admin.AdminBindInterruptReceipt
import vade.ui.admin.AdminBindPersist
import vade.ui.admin.AdminBindPlan
import vade.ui.admin.AdminBindUnknownReason
import vade.ui.admin.BindError
import vade.ui.admin.BindResult
import vade.ui.admin.BindSession
import vade.ui.admin.adminBindErrorDetail
import vade.ui.admin.adminBindErrorHeadline
import vade.ui.admin.adminBindErrorNextStep
import vade.ui.admin.adminBindErrorSectionLabel
import vade.ui.admin.adminBindInterruptDetail
import vade.ui.admin.adminBindInterruptHeadline
import vade.ui.admin.adminBindInterruptNextStep
import vade.ui.admin.adminBindNotSavedDetail
import vade.ui.admin.adminBindNotSavedText
import vade.ui.admin.adminBindReadyToSubmit
import vade.ui.admin.adminBindSuccessDetail
import vade.ui.admin.adminBindSuccessTitle
import vade.ui.admin.adminBindUnknownDetail
import vade.ui.admin.adminBindUnknownDismissNote
import vade.ui.admin.adminBindUnknownHeadline
import vade.ui.admin.adminBindUnknownNextStep
import vade.ui.admin.bindWithFreshFlow
import vade.ui.admin.persistAdminBinding
import vade.ui.admin.planAdminBind
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.skin.LocalSkin

/**
 * B9 · 「绑定管理面」全屏子页（D91：设置项打开为全屏子页，不做弹层）。
 *
 * ## 这一页只做三件事
 *
 * 1. 三个输入框（链接/26 位码、管理面地址、管理员密码）→ [AdminBindForm]；
 * 2. 「开始绑定」→ [planAdminBind]（本地校验，失败一个请求都不发）→ [AdminBindFlow.bind]；
 * 3. 成功 → [persistAdminBinding]（token + 端点落盘）→ 通知宿主 [onBound]。
 *
 * ## 薄壳的分界
 *
 * 校验、错误文案、落盘顺序全在 `admin/AdminBindForm.kt`（不依赖 Compose，能在 JVM 上真跑
 * 测试）。本文件**只**做组合：把 state 喂给输入框、把返回值画成文字。所以这里没有第二份
 * 「哪种错误说什么」的 `when` —— 加一种 [BindError] 只改那一处。
 *
 * ## 密码不显示
 *
 * [Skin][vade.ui.skin.Skin] 的 `TextField` 是 C-09 冻结组件，没有 `visualTransformation`
 * 形参，而管理面密码是**管理员密码**（core 侧就是这一串），不该以明文停在屏幕上。所以密码框
 * 直接用 `BasicTextField` + [PasswordVisualTransformation]，样式取自同一批公开 token
 * （`surfaceVariant` / `hairline` / `onSurface`），不引入 material3，也不动 Skin 的签名。
 *
 * ## 中途离开 ≠ 什么都没发生
 *
 * 请求挂在 `rememberCoroutineScope()` 上（组合生命周期）：提交途中切走 / 系统返回，作用域取消，
 * 在途握手被掐断。此时 core 可能已经消费掉 ticket、登记了设备，而本机没有 token —— 「成没成」
 * 无从判断。所以 `finally` 里不是只把提交态改回可点，而是留一条**结果未知**的回执：页面上直接
 * 显示三段话（[adminBindInterruptHeadline] 起），页面已经离开组合的话写进
 * [AdminBindInterruptReceipt]，回来再读出来。文案明确要求「不要直接重试，先去管理面确认」。
 *
 * 回执卡自带一个「我已确认」出口（[ADMIN_BIND_INTERRUPT_DISMISS]）：回执不会自动过期，而重新进
 * 页面时表单是空的（新组合）、[adminBindReadyToSubmit] 为 false、「开始绑定」是灰的 —— 只靠
 * 「重新提交」清除的话，用户根本点不到那个按钮，提示会一直挂到进程重启。
 *
 * ## 不做的
 *
 * - **相机扫码**：本仓零相机依赖（B8 已定），输入是文本；
 * - **token 刷新**：后续批次；这里的凭据过期后就是重新绑定（页面顶部会说明）。
 */
@Composable
internal fun AdminBindPage(
    onBack: () -> Unit,
    /**
     * 绑定成功且凭据**真的写下去了**之后调用。宿主（[ProfileScreen]）据此重读
     * `AdminEndpointPrefs` / `AdminTokenStore` 并重建 `AdminApi` —— 技能页 / 记忆页从此
     * 才真的有 token。
     */
    onBound: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /** 地址框初值：上次保存的管理面地址（没有就空着，提示语会说明手输时要填）。 */
    initialHost: String = "",
    /**
     * 一次绑定的执行体。默认 = 真流程（[AdminBindFlow.bind]）；注入缝只给测试 / 预览。
     *
     * 形状与 [AdminBindFlow.bind] 的「计划」部分一致：只收 [AdminBindPlan.Ready]。
     */
    bind: suspend (AdminBindPlan.Ready) -> BindResult = { plan -> bindWithFreshFlow(plan) },
    /** 落盘动作。默认 = [persistAdminBinding]（先端点后 token，见其 KDoc）。 */
    persist: (BindSession, AdminBindPlan.Ready) -> AdminBindPersist = { session, plan ->
        persistAdminBinding(session, plan)
    },
) {
    val skin = LocalSkin.current
    val scope = rememberCoroutineScope()

    // 三个输入框的真源。只活在组合内存里；不写盘、不进日志（`AdminBindForm.toString` 已脱敏）。
    var form by remember { mutableStateOf(AdminBindForm(host = initialHost)) }
    var submitting by remember { mutableStateOf(false) }
    /** 本地校验失败的那一句（`planAdminBind` 的原话）。 */
    var rejected by remember { mutableStateOf<String?>(null) }
    /** 上一次绑定的结局；成功时用 [boundSession]，失败时用 [failure]。 */
    var boundSession by remember { mutableStateOf<BindSession?>(null) }
    var failure by remember { mutableStateOf<BindError?>(null) }
    /** 「core 侧已绑定，但本机没保存」。与 [failure] 互斥：这不是一次绑定失败。 */
    var notSaved by remember { mutableStateOf<AdminBindPersist.NotSaved?>(null) }
    /**
     * 「上一次尝试没拿到结局，结果未知」——**哪一种**未知（取消 / 第二跳丢了回复 / 2xx 但读不懂
     * 回复）。
     *
     * 初值从进程级回执读，而不是 `null`：中断通常**发生在页面离开组合的那一刻**，写在本页
     * `remember` 里的东西跟着组合一起消失，用户回来看到的会是「什么都没发生」（就是审查报的
     * 那个空洞）。[AdminBindInterruptReceipt] 活在页面之外，所以重新进组合时能把这条回执接上，
     * 并且用 `pendingReason()` 选对标题（取消说「被中断」，第二跳丢响应说「没收到回复」，
     * 2xx 但读不懂回复说「已在 core 上登记、本机没拿到凭据」）。
     */
    var unknown by remember { mutableStateOf(AdminBindInterruptReceipt.pendingReason()) }
    /**
     * 上面那条回执对应的尝试是不是**首绑**（`setup_required = true`）。
     *
     * 只对 [AdminBindUnknownReason.UnreadableReply] 有意义：首绑时 core 在设备入册之前就写下了
     * `admin.json`，用户刚设的密码已经生效 —— 这条回执是他关页再回来时唯一还能看到的地方，
     * 所以它必须跟着 [unknown] 一起从进程级回执里接上。
     */
    var unknownSetupRequired by remember {
        mutableStateOf(AdminBindInterruptReceipt.pendingSetupRequired())
    }

    fun submit() {
        if (submitting) return
        val plan = planAdminBind(form)
        if (plan is AdminBindPlan.Invalid) {
            rejected = plan.message
            failure = null
            notSaved = null
            return
        }
        // 本地校验通过：清掉旧结局，发请求。
        rejected = null
        failure = null
        notSaved = null
        boundSession = null
        // 重新提交 = 用户已经处理过上一次中断（去过管理面、换了新码）。清掉那条回执：这次
        // 无论成败都会给出新的回执，旧的那条留着只会误导。
        AdminBindInterruptReceipt.clear()
        unknown = null
        unknownSetupRequired = false
        submitting = true
        scope.launch {
            // 「这次尝试有没有拿到结局」。拿不到只有一种可能：协程被取消（作用域随组合一起
            // 没了），此时 core 那边可能已经登记了设备，而本机什么都没有 —— 见 finally。
            var settled = false
            try {
                val result = try {
                    bind(plan as AdminBindPlan.Ready)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    // 注入缝 / 客户端构造失败也不该把页面掀掉：当成传输层失败报出去。
                    //
                    // 这个 catch 只知道「抛了一个异常」，**不知道**它抛在两跳的哪一步（可能是
                    // 发请求之前，也可能是解析 `POST /admin/bind` 的 200 响应时）。知道得少就
                    // 不能往「重试安全」那边猜 —— 猜错的代价是让用户拿一个可能已被 core 消费
                    // 的码去撞「码已用过」。所以按 `AfterBindSent`（结果未知）处理。能确定在
                    // 发请求之前就失败的（HTTP 客户端建不起来、设备密钥生不出来）由
                    // `bindWithFreshFlow` 自己标 `BeforeBind`，不走这里。
                    BindResult.Failure(
                        BindError.Network(
                            t.message ?: "绑定过程中出现异常",
                            BindError.Network.Stage.AfterBindSent,
                        ),
                    )
                }
                // 到这里为止结果都是已知的（成功 or 一次真失败）：没有歧义，也就没有中断回执。
                settled = true
                when (result) {
                    is BindResult.Success -> {
                        boundSession = result.session
                        // ticket 是一次性的（已被 core 消费），密码也不该继续留在组合内存里：
                        // 绑定成功之后这两个字段没有任何用途，清掉它们，屏幕上也就不再摆着密码。
                        form = form.copy(invite = "", password = "")
                        when (val written = persist(result.session, plan as AdminBindPlan.Ready)) {
                            is AdminBindPersist.Saved -> onBound()
                            is AdminBindPersist.NotSaved -> notSaved = written
                        }
                    }
                    is BindResult.Failure -> {
                        failure = result.error
                        // 第二跳的传输失败 = **结果未知**：请求已经发出去了，core 可能已经建了
                        // 设备、占掉了 5 台上限之一，只是回复在回程丢了。这一条必须留进程级回执
                        // —— 当次组合里的 `failure` 会随页面一起消失，用户关页再回来就只看到
                        // 「什么都没发生」，然后用一个可能已用掉的码重试，得到「码已用过」这种
                        // 误导报错（B9 P1-1 要消灭的正是它）。
                        //
                        // 当次**不**再画一张「结果未知」卡：下面那张失败卡已经用 stage 选对了小
                        // 标题（「结果未知」）、标题与下一步（adminBindError*），同一屏摆两遍只会
                        // 让人以为出了两次事。回执在下次进组合时自己冒出来（带「我已确认」出口）。
                        //
                        // 2xx 但读不懂回复（BoundButUnreadable）同理、而且更该记：core 已经确认
                        // 绑上了，设备与被消费的邀请码都留在 core 上，用户往往过一会儿才去管理面
                        // 删设备 —— 等他关页再回来，当次那张卡早没了，页面又会像「什么都没发生」。
                        // 首绑时密码也已经生效（core 先写 admin.json 再入册设备），所以
                        // `setupRequired` 要一起记进回执：重绑时换密码就会撞「密码不对」。
                        when (val error = result.error) {
                            is BindError.Network -> if (
                                error.stage == BindError.Network.Stage.AfterBindSent
                            ) {
                                AdminBindInterruptReceipt.markAfterSendLost()
                            }
                            is BindError.BoundButUnreadable ->
                                AdminBindInterruptReceipt.markUnreadableReply(error.setupRequired)
                            else -> Unit
                        }
                    }
                }
            } finally {
                submitting = false
                if (!settled) {
                    // 被取消（或非正常退出）：请求可能已经到过 core —— 消费了 ticket、登记了
                    // 设备 —— 而客户端什么都没拿到。只把 submitting 改回 false 等于**静默**：
                    // 用户回来看到按钮可点、表单还在，会以为那次什么都没发生，然后用一个可能
                    // 已用掉的码重试，得到「密码不对 / 码已用过」的误导报错。
                    //
                    // 所以两条路都要留回执：
                    //  · 页面还在组合里 → unknown 立刻把三段话画出来；
                    //  · 页面已经随取消一起没了（中断的常态）→ 写进程级回执，下次进来读到。
                    // 取消本身仍然照结构化并发重抛（上面 `throw cancelled`），不吞掉。
                    AdminBindInterruptReceipt.mark()
                    unknown = AdminBindUnknownReason.Interrupted
                    unknownSetupRequired = false
                }
            }
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(skin.colors.canvas)
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp)
            .testTag(ADMIN_BIND_PAGE_TAG),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    // c2-nav：返回热区 ≥44dp（v2 §3 触摸目标），图标仍 20dp 居中。
                    .size(44.dp)
                    .then(
                        // 提交中不挂 clickable：绑定是两跳网络往返，中途离开会让用户停在
                        // 「core 可能已经建了记录、本机什么都没存」的中间态且没有回执。
                        if (submitting) Modifier else Modifier.clickable(onClickLabel = "返回") { onBack() },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                VadeIcon(
                    VadeIcons.Back,
                    contentDescription = "返回",
                    size = 20.dp,
                    tint = if (submitting) skin.colors.onSurfaceVariant else skin.colors.onSurface,
                )
            }
            UiText("绑定管理面", size = 17, weight = FontWeight.SemiBold)
        }

        UiText(
            text = ADMIN_BIND_WHERE,
            size = 11,
            color = skin.colors.onSurfaceVariant,
        )

        SectionLabel("凭据")
        GroupCard {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth().testTag(ADMIN_BIND_INVITE_FIELD_TAG)) {
                    skin.TextField(
                        value = form.invite,
                        onValueChange = { value ->
                            form = form.copy(invite = value)
                            rejected = null
                            failure = null
                            notSaved = null
                        },
                        placeholder = "粘贴邀请链接，或输入 26 位码",
                        enabled = !submitting,
                        label = "邀请链接 / 26 位码",
                    )
                }
                Box(Modifier.fillMaxWidth().testTag(ADMIN_BIND_HOST_FIELD_TAG)) {
                    skin.TextField(
                        value = form.host,
                        onValueChange = { value ->
                            form = form.copy(host = value)
                            rejected = null
                            failure = null
                            notSaved = null
                        },
                        placeholder = "手输 26 位码时填，例如 192.168.1.10:8444",
                        enabled = !submitting,
                        label = "管理面地址",
                    )
                }
                SecretField(
                    value = form.password,
                    onValueChange = { value ->
                        form = form.copy(password = value)
                        rejected = null
                        failure = null
                        notSaved = null
                    },
                    label = "管理员密码",
                    placeholder = "首次绑定是新密码，之后是当前密码",
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth().testTag(ADMIN_BIND_PASSWORD_FIELD_TAG),
                )
                UiText(
                    text = ADMIN_BIND_SCHEME_NOTE,
                    size = 11,
                    color = skin.colors.onSurfaceVariant,
                )
                Box(Modifier.testTag(ADMIN_BIND_SUBMIT_TAG)) {
                    skin.Button(
                        text = if (submitting) ADMIN_BIND_SUBMITTING else ADMIN_BIND_SUBMIT,
                        onClick = { submit() },
                        // 灰按钮解释不了自己：真正的校验在 planAdminBind，提示比禁用更有用。
                        // 所以只在「明显还没填完」时置灰，其余情况让用户点出一个具体提示。
                        enabled = !submitting && adminBindReadyToSubmit(form),
                    )
                }
                if (submitting) {
                    UiText(
                        text = ADMIN_BIND_SUBMITTING_HINT,
                        size = 11,
                        color = skin.colors.onSurfaceVariant,
                    )
                }
            }
        }

        // ---- 结局 ----------------------------------------------------------
        rejected?.let { message ->
            SectionLabel("还差一步")
            GroupCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    UiText(message, size = 12, weight = FontWeight.SemiBold, color = skin.colors.warning)
                    UiText(
                        text = "这些检查在本地完成，一个请求都没有发出去。",
                        size = 11,
                        color = skin.colors.onSurfaceVariant,
                    )
                }
            }
        }

        boundSession?.let { session ->
            // setup_required 的两句话由 adminBindSuccessTitle 给出：设定密码 ≠ 验证密码。
            SectionLabel(adminBindSuccessTitle(session.setupRequired))
            GroupCard {
                Column(
                    Modifier.padding(14.dp).testTag(ADMIN_BIND_RESULT_TAG),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 两种结局的第二行不是同一句话，**不能共用** `adminBindSuccessDetail`：
                    // 它写「凭据 15 分钟后过期」，而 NotSaved 的整个意思就是本机没有凭据 ——
                    // 没落下来的东西没有「过期」这回事。同一个 `boundSession` 下（`load()` 恒
                    // null，persist 永远 NotSaved）两块都画出去，用户同一屏读到两句互相否证的话
                    // （P2-1）。所以这里按 `notSaved` 二选一：存住了才谈过期，没存住只说事实。
                    val outcome = notSaved
                    if (outcome == null) {
                        UiText(adminBindSuccessDetail(session), size = 12, weight = FontWeight.Medium)
                        UiText(
                            text = "凭据已保存在本机偏好里（未加密，见页面底部说明）；技能页 / 记忆页现在可以用了。",
                            size = 11,
                            color = skin.colors.onSurfaceVariant,
                        )
                        skin.Button(
                            text = "完成",
                            onClick = onBack,
                            style = vade.ui.skin.BtnStyle.Secondary,
                        )
                    } else {
                        // 设备确实在 core 上登记了（这次绑定真的成功），只是本机没有它的凭据。
                        UiText(adminBindNotSavedDetail(session), size = 12, weight = FontWeight.Medium)
                        // 正文只有中文一句话（`adminBindNotSavedText` 按原因选）。存储的英文原话
                        // （字段名、endpoint）留在 `outcome.detail` 里，折叠在「查看详情」下面 ——
                        // 那是排障信息（本仓没有日志设施，这里是它唯一的出口），拼进正文就成了
                        // 一条中英混杂、看不出下一步的长句。
                        UiText(
                            text = adminBindNotSavedText(outcome.reason),
                            size = 11,
                            color = skin.colors.error,
                        )
                        if (outcome.detail.isNotBlank()) {
                            var showDetail by remember(outcome) { mutableStateOf(false) }
                            UiText(
                                text = if (showDetail) {
                                    ADMIN_BIND_DETAIL_EXPANDED_PREFIX + outcome.detail
                                } else {
                                    ADMIN_BIND_DETAIL_COLLAPSED
                                },
                                modifier = Modifier.clickable { showDetail = !showDetail },
                                size = 10,
                                color = skin.colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        failure?.let { error ->
            // 一条 BindError 一句人话 + 一步可执行动作；三种「看起来都像失败」的错误分开。
            //
            // 小标题也要分：`AfterBindSent` 的传输失败不是「没有成功」，而是「结果未知」（core
            // 可能已经绑上了，只是没回话）；`BoundButUnreadable` 则更干脆 —— core 用 2xx 确认
            // 绑上了，只是本机没拿到凭据。把它摆到「绑定没有成功」底下就是同一句误导换位置重犯，
            // 所以 `adminBindErrorSectionLabel` 单独给这两种各一句，颜色也从 error 换成 warning
            // （它们都不是一个已确定的坏结局）。
            val notAPlainFailure = (error is BindError.Network &&
                error.stage == BindError.Network.Stage.AfterBindSent) ||
                error is BindError.BoundButUnreadable
            SectionLabel(adminBindErrorSectionLabel(error))
            GroupCard {
                Column(
                    Modifier.padding(14.dp).testTag(ADMIN_BIND_RESULT_TAG),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    UiText(
                        text = adminBindErrorHeadline(error),
                        size = 12,
                        weight = FontWeight.SemiBold,
                        color = if (notAPlainFailure) skin.colors.warning else skin.colors.error,
                    )
                    adminBindErrorDetail(error)?.let { detail ->
                        UiText(detail, size = 10, color = skin.colors.onSurfaceVariant)
                    }
                    UiText(
                        text = adminBindErrorNextStep(error),
                        size = 11,
                        color = skin.colors.onSurfaceVariant,
                    )
                }
            }
        }

        // 结果未知回执：不是失败、也不是成功。刻意不接进 BindError 的文案表 —— 取消不是 core
        // 给的错误码，而是我们自己把请求掐断了；套进去只会把它说成一次普通失败。（第二跳丢响应
        // 那种虽然有 BindError，但当次已经由上面那张卡说清；这里负责**跨组合**的那一份，也就是
        // 用户关页再回来时看到的。）
        unknown?.let { reason ->
            SectionLabel(adminBindUnknownHeadline(reason))
            GroupCard {
                Column(
                    Modifier.padding(14.dp).testTag(ADMIN_BIND_RESULT_TAG),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    UiText(
                        text = adminBindUnknownDetail(reason),
                        size = 12,
                        weight = FontWeight.SemiBold,
                        color = skin.colors.warning,
                    )
                    UiText(
                        text = adminBindUnknownNextStep(reason, unknownSetupRequired),
                        size = 11,
                        color = skin.colors.onSurfaceVariant,
                    )
                    UiText(
                        text = adminBindUnknownDismissNote(),
                        size = 11,
                        color = skin.colors.onSurfaceVariant,
                    )
                    // 出口。回执是进程级的、不会自己过期，而重新进页面时表单是空的、
                    // `adminBindReadyToSubmit` 为 false → 「开始绑定」是灰的。没有这个按钮，用户
                    // 既清不掉回执、也点不了重新提交，卡片就只能挂到进程重启（用户可见的真实缺陷）。
                    // 动作 = 回执 clear + 本地 unknown 置 null（两处必须一起动：一个是下一
                    // 次进组合的初值，一个是这一次组合的显示条件）。
                    // Text 样式：这不是一次行动（不绑定、不请求），只是「我看过了」的确认，不该
                    // 拿到与「开始绑定」同等的主按钮分量；Touch target 仍由 skin 保证 44dp。
                    Box(Modifier.testTag(ADMIN_BIND_INTERRUPT_DISMISS_TAG)) {
                        skin.Button(
                            text = ADMIN_BIND_INTERRUPT_DISMISS,
                            onClick = {
                                AdminBindInterruptReceipt.clear()
                                unknown = null
                                unknownSetupRequired = false
                            },
                            style = vade.ui.skin.BtnStyle.Text,
                        )
                    }
                }
            }
        }

        UiText(
            text = ADMIN_BIND_STORAGE_NOTE,
            size = 11,
            color = skin.colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * 管理面密码输入框：文字按 [PasswordVisualTransformation] 显示成圆点。
 *
 * 为什么不用 `skin.TextField`：C-09 的十一个组件里它没有 `visualTransformation`，为一次
 * 加参数要动 Skin 接口 + 三端实现（material / miuix / glass）—— 远超本棒的改动面。这里用
 * `BasicTextField` 自己画一层壳，颜色 / 圆角 / 描边全部取自公开 token，所以三个皮肤下都不会
 * 出现第三种视觉语言。
 *
 * `singleLine = true`：密码里不该有换行；否则回车会变成「输入了一个看不见的字符」，绑定
 * 失败又查不出原因。
 *
 * `keyboardOptions`：`PasswordVisualTransformation` 只改**显示**，管不到**键盘**。缺了它，
 * Android 会弹普通文本键盘（联想栏照常猜、输入法照常自动纠正），桌面 / Web 也会按自由文本
 * 处理 —— 密码被「顺手纠正」一个字符，表现就是 core 说密码不对。所以这里同时钉住输入类型
 * （[KeyboardType.Password]）、关掉自动纠正（`autoCorrectEnabled = false`）、回车 = 完成
 * （[ImeAction.Done]）。
 */
@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val skin = LocalSkin.current
    val shape = RoundedCornerShape(skin.shapes.sm)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        UiText(label, size = 11, color = skin.colors.onSurfaceVariant)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(skin.colors.surfaceVariant)
                .border(1.dp, skin.colors.hairline, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = skin.typography.body.copy(
                    fontSize = 13.sp,
                    color = if (enabled) skin.colors.onSurface else skin.colors.onSurfaceVariant,
                ),
                cursorBrush = SolidColor(skin.colors.primary),
                visualTransformation = PasswordVisualTransformation(),
                // 光有 PasswordVisualTransformation 只管「显示成圆点」，管不住**键盘**：
                // 不给 keyboardOptions 时弹的是普通文本键盘 —— Android 上不隐藏联想栏、
                // 输入法会把这一串当普通词记住 / 自动纠正（改掉一个字符 = 绑定失败，还查不出
                // 原因）。KeyboardType.Password 让系统按密码输入处理（Android 关掉联想与建议，
                // 桌面 / Web 端也只是输入类型提示）；autoCorrectEnabled = false 把「别动我
                // 输入的内容」写死，不依赖各端默认值。
                //
                // imeAction = Done：单行密码框里回车只有一个合理含义 —— 输完了。default（Next）
                // 会让焦点跳到下一个控件，而这一页密码框就是最后一个输入框。
                //
                // 用 `autoCorrectEnabled`（Compose 1.7+ 的形参；旧的 `autoCorrect` 已废弃）——
                // 本仓是 Compose Multiplatform 1.12，跟新形参走。
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        UiText(placeholder, size = 13, color = skin.colors.onSurfaceVariant)
                    }
                    inner()
                },
            )
        }
    }
}

/** 子页的测试 tag（入口可点 → 子页真的打开）。 */
internal const val ADMIN_BIND_PAGE_TAG = "admin-bind-page"

/** 三个输入框 + 提交按钮的 tag（组合测试靠它定位；`skin.TextField` 没有 modifier 形参）。 */
internal const val ADMIN_BIND_INVITE_FIELD_TAG = "admin-bind-invite-field"
internal const val ADMIN_BIND_HOST_FIELD_TAG = "admin-bind-host-field"
internal const val ADMIN_BIND_PASSWORD_FIELD_TAG = "admin-bind-password-field"
internal const val ADMIN_BIND_SUBMIT_TAG = "admin-bind-submit"

/** 结果块（成功与失败共用；正文不同由 `adminBindErrorHeadline` / `adminBindSuccessTitle` 决定）。 */
internal const val ADMIN_BIND_RESULT_TAG = "admin-bind-result"

/** 中断回执卡上的「我已确认」按钮（用户唯一的、不依赖重新提交的清除出口）。 */
internal const val ADMIN_BIND_INTERRUPT_DISMISS_TAG = "admin-bind-interrupt-dismiss"

/**
 * 「我已确认」的文案。
 *
 * 不是裸的「我已确认」：那读起来像一个待勾选的复选框（勾了之后还得点别的），而这里一按就
 * 真的把卡片清掉。写成完整一句话，按钮自身就说清了自己的效果。
 */
internal const val ADMIN_BIND_INTERRUPT_DISMISS = "我已确认，清除这条提示"

/**
 * 「本机没存住」那张卡上折叠排障详情的那一行。
 *
 * 折叠态只有四个字，展开态是前缀 + 存储的英文原话。两段都做成常量，是因为组合测试要**按文案
 * 定位**那个可点节点、并用它区分「展开前 / 展开后」（detail 一个字符都不该在展开前上屏）。
 */
internal const val ADMIN_BIND_DETAIL_COLLAPSED = "查看详情"
internal const val ADMIN_BIND_DETAIL_EXPANDED_PREFIX = "详情（排障用）："

/** 子页标题（设置页那一行的标题与它同一句话）。 */
internal const val ADMIN_BIND_TITLE = "绑定管理面"

/** 提交按钮文案。 */
internal const val ADMIN_BIND_SUBMIT = "开始绑定"

/** 提交中：同一个按钮换一句话，并解释为什么返回被拦住。 */
internal const val ADMIN_BIND_SUBMITTING = "正在绑定…"

internal const val ADMIN_BIND_SUBMITTING_HINT =
    "正在与 core 完成两跳握手（info → bind）。这段时间返回被禁用，避免停在「core 已记录、本机未保存」。"

/** 「邀请链接 / 26 位码从哪来」。 */
internal const val ADMIN_BIND_WHERE =
    "邀请链接 / 26 位码由 core 在首次初始化时给出（形如 vade://bind?h=…&fp=…&t=…&v=1，" +
        "或 26 位字母数字码，10 分钟内有效、只能用一次）。粘链接时地址与指纹都从链接里取；" +
        "只输码时要自己填管理面地址。本仓客户端没有相机，不做扫码。"

/** scheme 的默认值说清，免得用户以为「连不上」是 bug。 */
internal const val ADMIN_BIND_SCHEME_NOTE =
    "邀请链接默认按 https 连接（core 对非回环管理面强制 TLS）。要连本机的明文管理面，请只输 " +
        "26 位码，并在地址框里显式写 http://127.0.0.1:8444 —— 明文只放行回环地址。"

/** 存储的诚实说明（与 `AdminTokenStore` 的 KDoc 同一条口径）。 */
internal const val ADMIN_BIND_STORAGE_NOTE =
    "凭据保存在本机偏好存储里（桌面 = 用户级偏好、Android = 应用私有 SharedPreferences、Web = " +
        "localStorage），**未加密**：同机同用户的其它程序能读到它。加密落盘属于后续批次。"
