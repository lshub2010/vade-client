/*
 * B9 · 绑定表单的**纯逻辑**：草稿 → 一次绑定的计划、结果 → 用户文案、成功 → 凭据落盘。
 *
 * ## 为什么这些逻辑不在 Composable 里
 *
 * 表单校验、错误文案、落盘顺序都是**可以被判对错**的规则，而 Composable 在本机
 * （没有 Android SDK / Compose 依赖）编译不了，也就测不了。所以它们全部住在这里：
 * 不 import 任何 `androidx.compose.*`，只用 commonMain 的纯 Kotlin + 三个 B8 的既有类型。
 * `destinations/AdminBindPage.kt` 只是一层薄壳：把 `skin.TextField` 的 `value` 写进
 * [AdminBindForm]，调 [planAdminBind] / [persistAdminBinding]，再把 [adminBindErrorHeadline]
 * 之类的字符串画出来。
 *
 * ## 三层各管一件事
 *
 * 1. [planAdminBind] —— **本地校验**（输入形态、地址、密码）。不合法的输入一个请求都不发；
 *    它返回的 [AdminBindPlan.Invalid] 带一句可以直接显示的人话。
 * 2. [AdminBindFlow.bind] —— 网络与协议（B8，本棒不改）。它的 [BindError] 是**下一步动作**
 *    的依据，见 [adminBindErrorHeadline] / [adminBindErrorNextStep]。
 * 3. [persistAdminBinding] —— 成功之后的落盘（token + 端点）。顺序与失败处理见其 KDoc。
 *
 * ## 本棒不做
 *
 * - **地址的策略推断**：URI 路径固定 `https`（B8 的默认：core 对非回环管理面强制 TLS，
 *   邀请链接通常就是给另一台设备用的）。想连本机上的明文管理面，走「只输 26 位码」那条路
 *   并在地址框里显式写 `http://127.0.0.1:8444` —— 明文的回环白名单在 [AdminBindFlow.bind]
 *   里，这里不复制第二份。
 * - token 刷新 / 撤销 / 换设备：后续批次。
 */
package vade.ui.admin

/**
 * 绑定表单的草稿（组合内存里的三个输入框）。
 *
 * ## 全部字段都脱敏
 *
 * 邀请链接里含 ticket（单次凭据）、地址里可能带内网主机名、密码是密码 —— 三者都不该出现在
 * 日志 / 崩溃上报里。`data class` 默认 `toString()` 会把它们原样打出来，所以这里显式覆盖。
 * 字段本身仍是 `val`（`copy()` 是唯一的修改方式，正好适合表单）。
 */
data class AdminBindForm(
    /** 粘贴的 `vade://bind?…` 邀请链接，或手输的 26 位码。 */
    val invite: String = "",
    /** 手输 26 位码时的管理面地址（`host[:port]` 或带 scheme 的 `http://host:port`）。 */
    val host: String = "",
    /** 管理员密码（首次设置 = 新密码；已有绑定 = 当前密码）。 */
    val password: String = "",
) {
    override fun toString(): String =
        "AdminBindForm(invite=<redacted>, host=$host, password=<redacted>)"
}

/**
 * 一次绑定尝试的**本地计划**：要么可以发请求，要么在本地就被拒掉。
 *
 * 名字是 Plan 而不是 Request：它只是「这次要用哪些参数去调 [AdminBindFlow.bind]」，
 * 一个字节都还没发出去。
 */
sealed interface AdminBindPlan {

    /**
     * 可以提交。[host] 与 [scheme] 是分开的两个字段，因为 [AdminBindFlow.bind] 的签名就是
     * 分开的（`host` 不带 scheme）；[endpoint] 把它们拼回 `AdminClient` 用的根地址。
     */
    data class Ready(
        /** `host:port`（IPv6 带方括号；缺端口补 8444，已由 [parseAdminEndpoint] 规范化）。 */
        val host: String,
        /** 26 字符 ticket（已归一化）。 */
        val ticket: String,
        val password: String,
        /**
         * 只来自邀请链接的指纹。手输 26 位码时为 `null` —— 没有可钉的值，不能假装有
         * （见 [BindError.FingerprintMismatch] 与 B8 的「只剩 TLS」说明）。
         */
        val expectedFp8: String?,
        /** 只能是 `http` / `https`。 */
        val scheme: String,
    ) : AdminBindPlan {

        /**
         * 这次绑定对应的管理面根地址（`scheme://host:port`，无尾斜杠）。
         *
         * 与 [AdminBindFlow.bind] 内部算 `baseUrl` 的表达式同构（`parseAdminEndpoint(host)
         * .copy(scheme = …).baseUrl`）—— 这是 token 落盘与 `AdminClient` 之间唯一的对账点，
         * 两边必须逐字相同，[AdminTokenStore.accessTokenFor] 才认得出来。
         *
         * `null` 只可能在 [host] 被外部改坏时出现（[planAdminBind] 只会产出合法 host）。
         */
        val endpoint: AdminEndpoint? get() = parseAdminEndpoint(host)?.copy(scheme = scheme)

        override fun toString(): String =
            "Ready(host=$host, scheme=$scheme, expectedFp8=$expectedFp8, " +
                "ticket=<redacted>, password=<redacted>)"
    }

    /** 本地校验失败；[message] 是可以直接显示的那一句（不含任何凭据）。 */
    data class Invalid(val message: String) : AdminBindPlan
}

/**
 * 表单 → [AdminBindPlan]。
 *
 * 分流只有一处：邀请链接走 URI 路径（host / 指纹都来自链接），裸 26 位码走手输路径
 * （host 来自地址框）。两条路的输入都在这里被 [parseBindInput] / [parseAdminEndpoint]
 * 重新校验 —— UI 的 `enabled` 只是提前把按钮置灰，**不是**安全边界。
 *
 * 校验顺序 = 字段顺序（链接 → 地址 → 密码），这样用户一次只看到一条提示，改完再看下一条。
 *
 * @return [AdminBindPlan.Invalid] 且**一个请求都不会发**；合法则 [AdminBindPlan.Ready]。
 */
fun planAdminBind(form: AdminBindForm): AdminBindPlan {
    val invite = form.invite.trim()
    if (invite.isEmpty()) {
        return AdminBindPlan.Invalid("先粘贴邀请链接，或输入 26 位码")
    }
    val parsed = parseBindInput(invite) ?: return AdminBindPlan.Invalid(
        "这串内容既不是 vade://bind 邀请链接，也不是 26 位码（字母表里没有 0 / O / 1 / I）",
    )

    val host: String
    val ticket: String
    val expectedFp8: String?
    val scheme: String
    when (parsed) {
        is BindInput.FromUri -> {
            if (parsed.uri.tlsPin != null)
                return AdminBindPlan.Invalid("请在原生管理入口核验邀请中的证书指纹。")
            // 链接不带 scheme；管理面默认 TLS（core 对非回环管理面强制 https）。
            host = parsed.uri.host
            ticket = parsed.uri.ticket
            expectedFp8 = parsed.uri.fp8
            scheme = AdminEndpoint.SCHEME_HTTPS
        }
        is BindInput.TicketOnly -> {
            val rawHost = form.host.trim()
            if (rawHost.isEmpty()) {
                return AdminBindPlan.Invalid("手输 26 位码时，还要填管理面地址（例如 192.168.1.10:8444）")
            }
            // explainAdminEndpoint 与解析器同一份规则 —— 提示不可能与真实校验漂移。
            val endpoint = parseAdminEndpoint(rawHost) ?: return AdminBindPlan.Invalid(
                explainAdminEndpoint(rawHost) ?: "管理面地址不合法",
            )
            host = endpoint.baseUrl.substringAfter("://")
            ticket = parsed.ticket
            expectedFp8 = null
            scheme = endpoint.scheme
        }
    }

    if (form.password.isEmpty()) {
        return AdminBindPlan.Invalid(
            if (expectedFp8 == null) "请输入管理员密码" else "请输入管理员密码（邀请链接里的码只是凭据，不是密码）",
        )
    }
    return AdminBindPlan.Ready(
        host = host,
        ticket = ticket,
        password = form.password,
        expectedFp8 = expectedFp8,
        scheme = scheme,
    )
}

/**
 * 「开始绑定」按钮是否可点（纯 UI 提示，不是安全边界 —— 真正的校验在 [planAdminBind]）。
 *
 * 只看两个必填项：链接/码非空、密码非空。地址框在 URI 路径下可以空着，所以不参与。
 */
fun adminBindReadyToSubmit(form: AdminBindForm): Boolean =
    form.invite.isNotBlank() && form.password.isNotEmpty()

// ------------------------------------------------------------------ 失败文案
/**
 * 失败标题：一句人话，说明**发生了什么**。
 *
 * 一条 [BindError] 一句，互不可替换 —— 合成一句「绑定失败」等于把「改系统时间」「去删设备」
 * 「换版本」三种完全不同的下一步抹平（B8 的 KDoc 逐条写了原因）。三种必须分开的是
 * [BindError.InvalidArgument]（我们发的请求被拒）、[BindError.Protocol]（对方响应不符契约）、
 * [BindError.Network]（传输层失败）。
 *
 * [BindError.Network] 又按 `stage` 分成两句，因为两跳的含义不同（见 [BindError.Network]）：
 * 第一跳只说「这次请求没能完成」（连不上、超时、首跳应答读到一半断掉、设备密钥生不出来都在
 * 这一跳，core 到底收没收到不能一概而论）；第二跳只能说「没收到回复」—— 说成「失败」等于替
 * core 编一个它没说过的结论，用户就会拿着一个可能已被消费的码去重试。
 *
 * [BindError.BoundButUnreadable] 也不能读成失败：core 已经用 2xx 确认绑定成功，缺的只是本机的
 * 凭据。所以它走 [AdminBindUnknownReason.UnreadableReply] 的那一句。
 */
fun adminBindErrorHeadline(error: BindError): String = when (error) {
    BindError.Unauthorized -> "密码不对，或者这个码已经用过 / 过期了"
    BindError.ClockSkew -> "本机时间与 core 相差太多"
    BindError.DeviceLimit -> "这台 core 上已经绑满了 5 台设备"
    BindError.SetupLocked -> "另一台设备正在同时完成首次设置"
    BindError.KeyUnsupported -> "这台 core 不接受本机的设备密钥算法"
    BindError.Overloaded -> "core 正忙，暂时拒绝了这次请求"
    BindError.AuthFailed -> "密码尝试次数太多，core 暂时拒绝登录"
    BindError.OriginMismatch -> "core 拒绝了这次请求的来源地址（Host 不匹配）"
    BindError.FingerprintMismatch -> "这台 core 的指纹与邀请链接里的不一致"
    BindError.InvalidArgument -> "core 说请求格式不对（客户端侧问题）"
    is BindError.Network -> when (error.stage) {
        // 第一跳：这一跳不消费 ticket，所以能说「可以重试」；但**不能**说「没连上 core」——
        // 超时、首跳应答读到一半断掉、设备密钥生不出来都在这一跳，其中前两种 core 明明在。
        BindError.Network.Stage.BeforeBind -> "没能和 core 完成这次请求"
        // 第二跳：请求已经发出去了，唯一站得住的说法是「没收到回复」。
        BindError.Network.Stage.AfterBindSent ->
            adminBindUnknownHeadline(AdminBindUnknownReason.LostAfterSent)
    }
    // core 用 2xx 说了「成了」，但本机读不懂回复、没有凭据 —— 与取消 / 丢响应共用「未知」骨架，
    // 但这一种**确定** core 已绑上，所以标题要说「已登记」而不是「没收到回复」。
    is BindError.BoundButUnreadable ->
        adminBindUnknownHeadline(AdminBindUnknownReason.UnreadableReply)
    is BindError.Protocol -> "core 的响应不符合预期"
}

/**
 * 失败卡片顶上那一行小标题。
 *
 * 默认是「绑定没有成功」；但有两种**不是**「没有成功」：
 *
 * - `AfterBindSent` 的传输失败 —— core 可能已经把设备绑上了，只是我们没看到回复；
 * - [BindError.BoundButUnreadable] —— core 已经用 2xx 确认绑上了，只是本机没拿到凭据。
 *
 * 把它摆在这句话底下，就是 B9 P1-1 那条「结果未知被说成确定失败」换了个位置重犯。前者用
 * 「结果未知」（真的不知道），后者用「已绑定，缺凭据」（知道成了一半，缺的是本机凭据）——
 * 两句话不一样，用户要做的动作也不一样：前者先去确认，后者直接去删设备。
 *
 * 后者刻意压成一句短话：卡片标题（[adminBindUnknownHeadline] 的
 * 「设备已在 core 上登记，但本机没拿到凭据」）已经把同一件事说全了，小标题再把旧的
 * 「core 侧已绑定，本机没有凭据」写一遍，同一张卡上下两句同义 —— 用户读到的是重复，不是信息。
 */
fun adminBindErrorSectionLabel(error: BindError): String = when {
    error is BindError.Network && error.stage == BindError.Network.Stage.AfterBindSent -> "结果未知"
    error is BindError.BoundButUnreadable -> "已绑定，缺凭据"
    else -> "绑定没有成功"
}

/**
 * 下一步动作：每种失败都必须有**可执行**的那一步（[BindError.Overloaded] 除外 —— 它唯一
 * 正确的动作就是等，写「稍后重试」比编一个「联系管理员」诚实）。
 */
fun adminBindErrorNextStep(error: BindError): String = when (error) {
    BindError.Unauthorized ->
        "下一步：回 core 重新取一个邀请链接（或 26 位码），并确认管理员密码没抄错。"
    BindError.ClockSkew ->
        "下一步：把本机时间调准（与 core 相差要在 120 秒以内），然后重试。"
    BindError.DeviceLimit ->
        "下一步：先在 core 的管理面吊销一台不再使用的设备，再回来绑定。"
    BindError.SetupLocked ->
        "下一步：等另一台设备把首次设置做完（通常十几秒），再点一次「开始绑定」。"
    BindError.KeyUnsupported ->
        "下一步：确认客户端与 core 都是最新版本；这通常是两端版本不匹配。"
    BindError.Overloaded ->
        "下一步：等一会儿（限流窗口过去）再点「开始绑定」。"
    BindError.AuthFailed ->
        "下一步：等几分钟再试；如果一直失败，先在 core 的管理面用密码登录一次。"
    BindError.OriginMismatch ->
        "下一步：核对填的地址与 core 配置里的 core.admin_host 是否一致（含端口）。"
    BindError.FingerprintMismatch ->
        "下一步：链接可能被改过、或者连到了另一台机器 —— 从 core 重新取一个邀请链接。"
    BindError.InvalidArgument ->
        "下一步：重试没用，把客户端升到最新版本；仍失败请带上错误码反馈。"
    is BindError.Network -> when (error.stage) {
        // 第一跳：请求根本没到会消费 ticket 的那一跳，重试是安全的 —— 所以这里真的写「重试」。
        //
        // 但**不写**「core 是否在运行」：这一跳的失败可能是超时（连上了、只是没回）或首跳
        // 应答读到一半断掉 —— 两种情况下 core 都在跑，把用户送去查它只是白折腾。「地址是否
        // 对」才是四种原因共同的、真的该先查的一项。
        BindError.Network.Stage.BeforeBind ->
            "下一步：先核对地址 / 端口与防火墙是否放行；地址没错的话，稍等一会儿再点一次" +
                "「开始绑定」（超时、或者应答读到一半断掉，也属于这一类）。" +
                "这一步不消费邀请码，重试是安全的。"
        // 第二跳：**不能**写「重试」。见 [adminBindUnknownNextStep]。
        BindError.Network.Stage.AfterBindSent -> adminBindUnknownNextStep()
    }
    // core 已经绑上了，只是本机没有凭据：唯一有效的动作是去管理面吊销那台已登记的设备，再用
    // **新的**邀请码重绑。这个码已经确定被消费，所以连「确认没登记再用同一个码」都不该写。
    //
    // `setupRequired` 决定要不要补「密码已生效」那半句：首绑时 core 在设备入册之前就写下了
    // admin.json，用户刚输入的密码已经生效（见 [adminBindUnreadableNextStep]）。
    is BindError.BoundButUnreadable -> adminBindUnreadableNextStep(error.setupRequired)
    is BindError.Protocol ->
        "下一步：确认这个地址上跑的是 Vade core（不是别的服务），必要时升级 core。"
}

/**
 * 失败的技术细节（给排障用，永远在标题下面以小字显示）。
 *
 * 只对 [BindError.Network] / [BindError.Protocol] / [BindError.BoundButUnreadable] 有值：前者带
 * 传输层原话，中间带 core 的原始错误码（可能为 null）与文案，后者带解析失败的本地原因。其余
 * 错误码的 `message` 都是给不同场景写的，硬塞一句 core 的英文原文只会把「改系统时间」这类动作
 * 盖掉。
 *
 * 三个来源都已在 B8 截到 300 字符以内、且不含凭据（[AdminBindFlow.bind] 的
 * `errorOf` / `HttpOutcome.Transport` / `BoundButUnreadable`）。
 */
fun adminBindErrorDetail(error: BindError): String? = when (error) {
    is BindError.Network -> error.message.takeIf { it.isNotBlank() }
    is BindError.BoundButUnreadable -> error.detail.takeIf { it.isNotBlank() }
    is BindError.Protocol -> buildString {
        error.code?.takeIf { it.isNotBlank() }?.let { append(it).append(" · ") }
        append(error.message)
    }.takeIf { it.isNotBlank() }
    else -> null
}

// ------------------------------------------------------ 中断 / 结果未知回执
/**
 * 「这次尝试拿不到结局」的三种来源。
 *
 * 共同点（也正是这一节存在的理由）：请求可能已经到过 core，客户端**无从得知** core 有没有
 * 消费掉那个 ticket、有没有把这台设备登记上。区别只在**为什么**没拿到回复 —— 而页面上那句话
 * 必须说准，否则「结果未知」会被读成「确定失败」，诱导用户用一个可能已用掉的码重试。
 *
 * 前两种是「不知道 core 成没成」；[UnreadableReply] 更进一步：core **明确说了成**，只是本机
 * 没接住凭据。三者都要单独一句话，因为用户下一步做的事不同。
 */
enum class AdminBindUnknownReason {

    /**
     * 协程被取消（用户离开 / 系统返回）：请求还在路上时连接被我们自己掐断。
     *
     * `destinations/AdminBindPage.kt` 用 `rememberCoroutineScope()` 发请求，那个作用域绑在组合
     * 生命周期上：用户点「开始绑定」之后切走、系统返回、宿主换页，作用域就被取消，在途的两跳
     * 握手被 `AdminBindFlow.close()` 掐断（那一页「每次尝试一个新 flow」的写法决定了一取消就
     * 真的断）。取消本身是对的（结构化并发），缺的是**回执**。
     */
    Interrupted,

    /**
     * `/admin/bind` **已经发出**，响应在回程丢了（连接重置 / socket reset / `bodyAsText()`
     * 失败）—— [BindError.Network] 的 `stage = AfterBindSent`。
     *
     * 与 [Interrupted] 分开是因为**用户的动作**不同：中断是「你走了」，这个是「core 没回话」。
     * 后者更该去管理面看一眼 —— core 那边成事的概率更高。
     */
    LostAfterSent,

    /**
     * `/admin/bind` 返回了 **2xx**，但响应体解析不出会话 —— [BindError.BoundButUnreadable]。
     *
     * 与 [LostAfterSent] 不同：core 的回复**到了**，而且明确表示成功（ticket 已消费、设备已
     * 登记、token 已签发）。缺的只是本机的凭据。所以文案不能停在「结果未知 / 先去确认」——
     * 用户要做的确定动作是**去管理面吊销那台刚登记的设备**（它占了一个名额且本机用不了），
     * 再用新的邀请码重绑。
     */
    UnreadableReply,
}

/**
 * 一次绑定尝试**拿不到结局**时给用户看的那三句话（三种来源见 [AdminBindUnknownReason]）。
 *
 * ## 为什么它不是一次「失败」
 *
 * 请求已经发出去了，响应没回来 —— 客户端**无从得知** core 有没有消费掉那个 ticket、有没有把这
 * 台设备登记上。把它写成「绑定失败」会诱导用户直接重试，而那个 ticket 可能已经用掉：core 回
 * [BindError.Unauthorized]，页面就会说「密码不对，或者这个码已经用过 / 过期了」—— 用户拿着
 * 完全正确的密码和码，被告知二者之一有问题，这是最糟的一种误导。
 *
 * 所以这几段话只做一件事：**结果未知 → 先确认 → 再决定要不要重试**。
 *
 * 三种来源共用同一套骨架，只有「为什么不知道」那半句不同（[adminBindUnknownDetail]）；
 * [UnreadableReply] 连「为什么」都是确定的（core 说成了），所以它的下一步与另外两种也不同
 * （[adminBindUnknownNextStep]）。
 */
fun adminBindUnknownHeadline(reason: AdminBindUnknownReason): String = when (reason) {
    AdminBindUnknownReason.Interrupted -> "绑定被中断，结果未知"
    // 只说「没收到回复」。说成「绑定失败」就是替 core 编一个它没说过的结论。
    AdminBindUnknownReason.LostAfterSent -> "绑定请求已发出，但没收到回复"
    // core 用 2xx 确认了；缺的是本机凭据 —— 这句话在失败卡与回执卡上都要说得准。
    AdminBindUnknownReason.UnreadableReply -> "设备已在 core 上登记，但本机没拿到凭据"
}

/** 「未知」到底指什么：core 那边可能已经成事，而本机什么都没有。 */
fun adminBindUnknownDetail(reason: AdminBindUnknownReason): String = when (reason) {
    AdminBindUnknownReason.Interrupted ->
        "你离开这一页时请求还在路上：core 可能已经用掉了这次邀请码、并把这台设备登记上，" +
            "但本机没有拿到 token —— 所以这次到底成没成，现在无法判断。"
    AdminBindUnknownReason.LostAfterSent ->
        "请求已经发到 core，但回复在回程丢了（连接被重置 / 超时）：core 可能已经用掉了这次" +
            "邀请码、并把这台设备登记上，而本机没有拿到 token —— 所以这次到底成没成，现在无法判断。"
    AdminBindUnknownReason.UnreadableReply ->
        "core 返回了成功状态（2xx）：这次邀请码已经被消费、这台设备也已经登记进 core 的设备列表" +
            "（占了 5 个设备名额之一），token 在 core 侧已经签发；但本机读不懂这份回复（字段缺失、" +
            "类型不对或版本不一致），所以没有存下凭据 —— 这台设备现在在本机用不了。"
}

/**
 * 下一步。前两种共用一个动作：**不要直接重试**，先去管理面看设备列表 —— 对用户来说「走了」和
 * 「core 没回话」的处置是同一个，都得先确认。写成「（可能已经用掉的）码可以重试」的变体会被
 * 读成许可，所以条件句里刻意用「再试一次」而不是「重试」：这个词只允许出现在「不要直接重试」里
 * （`AdminBindFormTest` 钉着这一点）。
 *
 * [AdminBindUnknownReason.UnreadableReply] 是唯一例外：core 已经确定绑上了，这个码**确定**被
 * 消费，所以连「确认没登记再用同一个码」都不成立 —— 它走 [adminBindUnreadableNextStep]。
 *
 * ## 为什么 `when` 里没有 `else`（b19）
 *
 * 这个函数原来用 `else` 接住剩下的成员。PR 自己用「编译器点名每一处」论证为什么要新增
 * [AdminBindUnknownReason] 而不是加一个布尔标志，可这个 `else` 正好把那份保障抵消掉了：
 * 以后加第四种来源，编译器一句话都不会说，它会静默落进「不要直接重试」这半句 —— 而那句话
 * 对「确定已经绑上」是**错的**（[UnreadableReply] 就是反例）。现在每个成员都要单独列出来。
 *
 * @param reason `null` 等同于「只有一次中断，没有更具体的原因」（[adminBindInterruptNextStep]）。
 * @param setupRequired 只在 [AdminBindUnknownReason.UnreadableReply] 时有意义：那次是不是首绑，
 *   决定要不要说「密码已生效」。其余来源传什么都忽略。
 */
fun adminBindUnknownNextStep(
    reason: AdminBindUnknownReason? = null,
    setupRequired: Boolean = false,
): String = when (reason) {
    AdminBindUnknownReason.UnreadableReply -> adminBindUnreadableNextStep(setupRequired)
    // 三种「可能成、可能没成」共用一句：对用户来说处置相同（先确认再决定）。逐个列出来，
    // 不写 `else` —— 新增成员时必须由人回答它该走哪一句。
    null, AdminBindUnknownReason.Interrupted, AdminBindUnknownReason.LostAfterSent ->
        "下一步：不要直接重试（这个码可能已经用掉，再点只会得到「码已用过」这种误导人的报错）。" +
            "先到 core 管理面确认设备列表：已登记就吊销那台设备、回 core 取一个新的邀请链接；" +
            "确认没有登记，才可以用同一个码再试一次。"
}

/**
 * 「core 已经绑上，本机没有凭据」的下一步：**吊销刚登记的那台设备**，再用**新码**重绑。
 *
 * 三件事都要说：设备已登记（占名额）、那个码已经确定用掉（别再拿它试）、吊销完怎么回来。
 * 升级客户端放在最后：解析失败常常就是客户端版本旧，但它是「反复出现时」的修法，不是用户
 * 现在必须做的第一步。
 *
 * ## 为什么必须给出 CLI 路径（b23）
 *
 * 管理面有两种形态：Vade App 里（device 会话）设备行有「吊销」按钮；浏览器里是**只读会话** ——
 * `DevicesCard` 的按钮按 `readOnly` 不渲染，`app.py` 的 `guard()` 对浏览器的非 GET 一律
 * `403 READ_ONLY_SESSION`（吊销不在豁免表里）。所以「到设备列表吊销」对只有浏览器的用户是一条
 * 死路：看不到按钮，也调不动接口。CLI 是那种情况下唯一能走通的出口，但它要求 core 已停服
 * （`cli.py` 的 `_require_not_running`）—— 不写清这一点，用户会以为命令坏了。
 *
 * 设备 id 就从设备列表拿：列表里显示的 fp8 与 `device_id` 是同一个值（都是
 * `sha256(pubkey)[:16]`，见 `devices.py` 的 `add()`），去掉分组空格即可。
 *
 * ## [setupRequired] 决定要不要说「密码已经生效」
 *
 * 首绑（`setup_required = true`）时 core 在设备入册**之前**就写下了 `admin.json`
 * （`core/vade/admin/bind.py:279-283`：先 `begin_initialize_bound`，再 `devices.add`）。
 * 2xx 说明整笔事务跑完了，不存在「入册失败 → 回滚密码」那条路 —— 用户刚输入的密码此刻已经是
 * 这台 core 的管理员密码。而用户的认知是「没绑上」，最自然的动作就是换一个密码重来；下一次
 * 绑定是 step-up（`setup_required` 已经是 false），core 拿旧密码比，页面报「密码不对」——
 * 一个完全正确的密码被告知错了，和 B9 P1-1 同一类误导。
 *
 * step-up（`setup_required = false`）时用户输的是**已有**密码，这次只是验证、密码没变 ——
 * 说「密码已生效」既是假消息，又会让人以为密码被改了。两版必须是两句话，不能合成一句
 * 「注意密码」。
 */
private fun adminBindUnreadableNextStep(setupRequired: Boolean): String = buildString {
    append(
        "下一步：到 core 管理面的设备列表，找到刚登记的那台设备并吊销它（它已经占了 5 个名额之一，" +
            "留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 刚才那个码已经确定用掉了。",
    )
    append(
        "如果手里只有浏览器（只读会话的设备列表里没有吊销按钮），就在 core 那台机器上停掉 core 服务，" +
            "再跑 `vade admin revoke-device --id <设备 id>`，最后重新启动 —— 服务还在跑时这条命令会直接" +
            "报错。设备 id 就是设备列表里显示的 fp8，去掉空格。",
    )
    if (setupRequired) {
        append(
            "另外：你刚才在这一步设置的密码已经生效，成了这台 core 的管理员密码 —— " +
                "重绑时要用它验证，别换一个。",
        )
    }
    append("如果反复出现，把客户端升到最新版本。")
}

/**
 * 回执卡上那句「这条提示怎么消失」。
 *
 * 只有**画着「我已确认」按钮**的卡片才该带它：写在别的卡片里，等于指向一个屏幕上不存在的
 * 按钮。所以它从 [adminBindUnknownNextStep] 里单独拆出来。
 */
fun adminBindUnknownDismissNote(): String =
    "这条提示在三种时机消失：点下面的「我已确认」、重新点「开始绑定」、或任意一次绑定成功。"

// -------------------------------------------------- 中断回执（B9 原三个入口）
/**
 * 一次绑定尝试**被取消**时给用户看的那三句话。
 *
 * 名字从 B9 沿用（[AdminBindInterruptReceipt] / 三句 `adminBindInterrupt*`）：这一段先落地的是
 * 「取消」这一种来源，文案与清除点都被测试钉住了；b12 把「第二跳响应丢了」接进同一套骨架时，
 * 只加了 [AdminBindUnknownReason.LostAfterSent] 与 [adminBindUnknownHeadline] 这条更通用的
 * 入口 —— 不另起一套几乎同名的函数，免得两份文案各自漂移。
 */
fun adminBindInterruptHeadline(): String = adminBindUnknownHeadline(AdminBindUnknownReason.Interrupted)

/** 「未知」到底指什么：core 那边可能已经成事，而本机什么都没有。 */
fun adminBindInterruptDetail(): String = adminBindUnknownDetail(AdminBindUnknownReason.Interrupted)

/**
 * 唯一安全的下一步：**不要直接重试**，先去管理面看设备列表；并告诉用户这条提示怎么消失
 * （卡片上有「我已确认」按钮 —— 重新进页面时表单是空的，用户点不到「开始绑定」）。
 */
fun adminBindInterruptNextStep(): String =
    adminBindUnknownNextStep() + adminBindUnknownDismissNote()

/**
 * 「结果未知」的**进程级**回执。
 *
 * ## 为什么不是组合状态
 *
 * 拿不到结局的时机往往**就是页面离开组合的那一刻** —— 写进 `remember { mutableStateOf(...) }`
 * 的回执会跟着组合一起被丢掉，用户回到这一页看到的仍是「什么都没发生」，缺陷原样复现。所以标记
 * 必须活在页面之外：本对象与那一页同进程，页面重新进组合时读 [isPending] / [pendingReason] 就
 * 能把那几句话与正确的标题重新画出来。
 *
 * ## 为什么 `AfterBindSent` 也要 mark（b12 的判断）
 *
 * 第二跳的传输失败是**一次已经结束的调用**（协程正常返回），页面当次会立刻画出「结果未知」卡片
 * —— 看起来不需要回执。但那张卡片住在组合内存里：用户看完就去关页 / 切走，下次进来 `failure`
 * 是 `null`，页面又变成「什么都没发生」，而 core 那边设备可能已经登记上了。所以必须记一条进程级
 * 回执（[markAfterSendLost]），下次进组合时把「不要直接重试」重新摆出来。它与 [mark] 的区别只是
 * 标题 / 细节用哪一句（[AdminBindUnknownReason]）。
 *
 * ## 为什么 `BoundButUnreadable` 也要 mark（b13 的判断）
 *
 * 这一种比 `AfterBindSent` 更该留回执：core 已经用 2xx 确认绑上了，设备和被消费的邀请码都在
 * core 上留下了痕迹，而本机什么都没有。用户要做的动作（去管理面删设备、取新码重绑）是**过一会儿
 * 才做**的事：他很可能先关页、回头再进来 —— 那张当次的失败卡早就随组合消失了，页面看起来像
 * 「什么都没发生」，他于是拿同一个码再点一次，得到「码已用过」。回执带上
 * [AdminBindUnknownReason.UnreadableReply] 的文案，把「已登记、去吊销」重新摆出来。
 *
 * ## 边界（不要高估它）
 *
 * - 只在主线程读写（组合与页面协程都在主线程）；不做跨线程同步。
 * - **不落盘**：进程被杀 / app 重启之后这条回执就丢了。要在重启后还记得，得在偏好里记一条
 *   「上次绑定没拿到结局」并在启动时回收 —— 那是独立的一件事，本棒没做，也不假装做了。
 * - 它只记「有过一次结果未知」，不记 ticket / 地址 / 时间 / 传输层原话：前几者都可能含凭据
 *   （传输层原话里常常带 host），而且用户真正需要的是「去管理面确认」这一个动作，不是事后取证。
 *
 * ## 三个清除点（缺一个就清不掉）
 *
 * 回执没有自动过期。所以它必须有用户可触发的出口，否则会一直挂到重启：
 *
 * 1. 用户点回执卡上的「我已确认」（[clear]）—— 重新进页面时表单是空的、提交按钮置灰，
 *    用户点不了「开始绑定」，这条是唯一不依赖重新提交的出口；
 * 2. 用户重新提交（`submit()` 通过本地校验时 [clear]）—— 这次无论成败都会给出新回执；
 * 3. 一次绑定成功 —— 不需要额外再清：它已经在第 2 条那一刻清掉了，而成功路径不会再 [mark]。
 */
object AdminBindInterruptReceipt {
    private var pending: AdminBindUnknownReason? = null

    /**
     * 那条回执对应的尝试是不是**首绑**（`setup_required = true`）。
     *
     * 只在 [pending] 是 [AdminBindUnknownReason.UnreadableReply] 时有意义，其余来源恒为 `false`
     * —— 取消 / 丢响应的那两种根本没拿到 core 的 `bind/info`，无从判断是不是首绑，也不该猜。
     */
    private var pendingWasFirstBind: Boolean = false

    /** 记下「有一次绑定尝试被取消，结果未知」。重复调用无副作用。 */
    fun mark() {
        pending = AdminBindUnknownReason.Interrupted
        pendingWasFirstBind = false
    }

    /**
     * 记下「`/admin/bind` 已发出、回复丢了，结果未知」（[AdminBindUnknownReason.LostAfterSent]）。
     *
     * 与 [mark] 同一个位：同一时刻只可能有一次未处理的尝试，两者的出口（[clear] / 用户点
     * 「我已确认」）完全一样，只是标题与细节要用不同的一句。
     */
    fun markAfterSendLost() {
        pending = AdminBindUnknownReason.LostAfterSent
        pendingWasFirstBind = false
    }

    /**
     * 记下「core 用 2xx 确认绑上了，但本机读不懂回复、没有凭据」
     * （[AdminBindUnknownReason.UnreadableReply]）。
     *
     * 与 [mark] / [markAfterSendLost] 同一个位：同一时刻只可能有一次未处理的尝试，出口也完全
     * 一样；不同的是下次进组合时标题、细节与下一步要选这一种。见 [AdminBindUnknownReason]。
     *
     * [setupRequired] 必须一起记：用户往往**过一会儿**才回来看这条回执（去管理面删设备是稍后
     * 才做的事），那时当次那张失败卡早没了 —— 如果那次是首绑，「你刚设的密码已经生效」这句话
     * 就只剩这里能说。丢了它，用户会在重绑时换一个密码，然后得到「密码不对」。
     */
    fun markUnreadableReply(setupRequired: Boolean) {
        pending = AdminBindUnknownReason.UnreadableReply
        pendingWasFirstBind = setupRequired
    }

    /** 有没有一条还没被处理掉的结果未知回执（页面重新进组合时读它）。 */
    fun isPending(): Boolean = pending != null

    /**
     * 那条回执属于哪一种来源；没有回执时为 `null`。
     *
     * 页面用它选文案：取消 → 「绑定被中断」；第二跳丢响应 → 「绑定请求已发出，但没收到回复」；
     * 2xx 但读不懂回复 → 「设备已在 core 上登记，但本机没拿到凭据」。
     */
    fun pendingReason(): AdminBindUnknownReason? = pending

    /**
     * 那次尝试是不是首绑；只对 [AdminBindUnknownReason.UnreadableReply] 有意义，其余来源恒为
     * `false`。页面把它传给 [adminBindUnknownNextStep]，决定要不要说「密码已生效」。
     */
    fun pendingSetupRequired(): Boolean = pendingWasFirstBind

    /**
     * 清除回执。三个调用点：[mark] 的反面 —— 用户点「我已确认」、用户重新提交、一次绑定成功。
     *
     * 三处共用一个入口而不是各写一个 `dismiss()` / `reset()`：状态只有一位，多一个名字就多
     * 一条会漂移的语义。幂等（本来就是 null 时再清一次无副作用）。
     */
    fun clear() {
        pending = null
        pendingWasFirstBind = false
    }
}

// ------------------------------------------------------------------ 成功文案
/**
 * 成功标题。**两种成功不是同一件事**：
 *
 * - `setupRequired = true` —— 这次绑定顺带**设定**了管理员密码（core 的首次初始化）；
 * - `setupRequired = false` —— 用的是**已有**密码，只做了一次 step-up 验证。
 *
 * 把两者合成一句「绑定成功」，用户就不知道自己的密码到底被改没被改（首次设置时输错一个
 * 字符 = 一个谁都不知道的管理员密码）。
 */
fun adminBindSuccessTitle(setupRequired: Boolean): String =
    if (setupRequired) {
        "已设置管理员密码，并绑定这台设备"
    } else {
        "已验证管理员密码，并绑定这台设备"
    }

/** 成功副标题：设备 id + 凭据有效期。token 本身一个字符都不显示。 */
fun adminBindSuccessDetail(session: BindSession): String =
    "设备 ${session.deviceId}（${session.label}）· 凭据 ${adminBindExpiryText(session.expiresIn)} 后过期"

/**
 * 「core 已登记这台设备、本机没存下凭据」那张卡的第一行事实。
 *
 * 为什么不能复用 [adminBindSuccessDetail]：它写「凭据 … 后过期」，而这个结局的**全部内容**就是
 * 本机没有凭据 —— 没落下来的东西没有「过期」这回事。同一张卡上先写「15 分钟后过期」、下一行
 * 再写「凭据没能写进本机存储」，用户读到的是两句互相否证的话（P2-1）。这里只留下确定的事：
 * 设备在 core 上登记了（这次绑定真的成功了）、本机没有它的凭据。
 */
fun adminBindNotSavedDetail(session: BindSession): String =
    "设备 ${session.deviceId}（${session.label}）已在 core 登记，本机没有凭据。"

/**
 * 「core 侧已绑上、本机没存住」给用户的正文——**只有中文，只有用户要做的决定**。
 *
 * 三件事按顺序说：凭据没留在本机 → 重启要重绑 → 重试需要新码（旧码已被 core 消费）。
 * 存储点名的字段、endpoint、异常原话全在 [AdminBindPersist.NotSaved.detail] 里，属于排障
 * 信息，**不在正文**，折叠在「查看详情」下面（本仓没有日志设施，那是唯一的出口）：以前把英文
 * 原话拼在这句后面，用户看到的是一条中英混杂、还带内部字段名
 * 的长句，真正要做的动作被挤到末尾看不出来。
 *
 * [NotSavedReason.AddressInvalid] 单独一句：这次连「写」都没发生，说「写不进去」是假话。
 */
fun adminBindNotSavedText(reason: NotSavedReason): String = when (reason) {
    NotSavedReason.AddressInvalid ->
        "管理面地址没能识别，凭据没有保存。core 那边已经绑好了，重启后需要重新绑定；" +
            "如果重试请先用新邀请码。"
    NotSavedReason.StorageRejected, NotSavedReason.StorageUnavailable ->
        "凭据没能写进本机存储，重启后需要重新绑定。core 那边已经绑好了，如果重试请先用新邀请码。"
}

/**
 * `expires_in`（秒）→ 人话。整分 / 整点才换单位，其它情况原样报秒数 —— 四舍五入成
 * 「15 分钟」而实际是 780 秒，就是一条假信息。
 */
fun adminBindExpiryText(expiresIn: Long): String = when {
    expiresIn <= 0L -> "有效期未知"
    expiresIn % 3600L == 0L -> "${expiresIn / 3600} 小时"
    expiresIn % 60L == 0L -> "${expiresIn / 60} 分钟"
    else -> "$expiresIn 秒"
}

// ---------------------------------------------------------------- 落盘与接线
/** [persistAdminBinding] 的结局。写盘失败不该掀掉一次**已经成功**的绑定。 */
sealed interface AdminBindPersist {

    /**
     * 凭据与端点都写下去了，且 [AdminTokenStore.store] 已**回读确认**过——[tokens] 是能从
     * 存储里读回来的那一份，不是「写完就假定成功」的返回值。验证失败不会走到这里。
     */
    data class Saved(val tokens: AdminTokens) : AdminBindPersist

    /**
     * 写盘失败（含 [AdminTokenStore.store] 的 `require` 拒绝与回读发现存储丢弃了写入）。
     * 绑定本身已经成功（core 侧已建记录），但本机这次没有留下可用的**新**凭据。
     * 盘面结局分两种，不能混写：
     *
     * - **`require` 拒绝**（参数契约不符）：`store` 在 `clear()` 之前就抛，存储**一个键都
     *   没动** —— 旧记录（若有）原封不动，`load()` 仍读得出，只是它属于旧 endpoint。对当前
     *   地址的零请求靠 P1-6 的地址绑定（endpoint 不匹配），不靠清空。
     * - **回读不一致 / 清空失败**：半写记录（或换绑前的旧记录）被 `clear()` 清掉；清不干净
     *   时 [detail] 会明说「could not be cleared」并点名残留字段，不会谎报已清空。
     *
     * [reason] 决定 UI 那一句中文（[adminBindNotSavedText]）；[detail] 是存储/校验的英文原话
     * （字段名、endpoint），**不在正文**，折叠在「查看详情」下面供排障（本仓没有日志设施，所以
     * 那里是它唯一的出口）。两者刻意分开：把 [detail] 拼进正文，中文页面
     * 里就会冒出「storage did not keep accessToken」这种中英混杂、还带内部字段名的句子。
     */
    data class NotSaved(
        val reason: NotSavedReason,
        val detail: String,
    ) : AdminBindPersist
}

/**
 * [AdminBindPersist.NotSaved] 的原因。UI 据此**选**一句中文，而不是从英文消息里猜。
 *
 * 取值只影响用户看到的那一句话；英文细节一律走 [AdminBindPersist.NotSaved.detail]。
 */
enum class NotSavedReason {

    /**
     * [AdminTokenStore.store] 拒了这次写入，三种情形盘面不同：
     * - `require` 契约不符（参数非法）：校验在清空之前，**盘面未动**，旧记录原封不动；
     * - 回读发现存储吞掉了某一格、且是**换址**：半写/旧记录会被 `clear()` 清掉（清不干净时由
     *   detail 报告）；
     * - 回读发现存储吞掉了某一格、且是**同址续绑**：旧记录**留在原地**（清掉它就是把还能用的
     *   凭据弄成不可读），detail 说明「previous credential … was left in place」。
     *
     * 这是最常见的一种，也是本机存储「说过要写、其实没写」。
     */
    StorageRejected,

    /** 地址无法规范化成 `scheme://host:port`：凭据一个字节都没写下去。 */
    AddressInvalid,

    /** 存储实现自己抛了（偏好不可用、IO 失败……），除了异常原话没有更多信息。 */
    StorageUnavailable,
}

/**
 * 绑定成功后落盘：**先**记端点，**再**记 token。
 *
 * ## 顺序的理由
 *
 * [AdminTokenStore.store] 自己也是先写 endpoint（endpoint 是「这份 token 属于谁」的判断
 * 依据）。这里在其前面再加 [AdminEndpointPrefs.storeEndpoint]，让「地址」先于「凭据」可见：
 * 凭据只认存下来的那个地址，地址绝不从凭据反推。
 *
 * ## 中断点的真实状态（别再写成「每一格都是零请求」）
 *
 * 只有**首次**绑定才「写失败 = 这次启动不记得」。已有一份 A 的记录、用户换绑 B 时，
 * `Preferences.write` 会吞掉单格失败：endpoint 写成 B、accessToken 没覆盖，`load()` 就能
 * 读出「endpoint=B + accessToken=A」，把 A 的 bearer 发给 B。所以 [AdminTokenStore.store]
 * 会回读比对：**换址**时 `clear()` 整条凭据再抛，**同址续绑**（重绑同一台 core，token 过期
 * 后的常态路径）则把旧记录留在原地再抛 —— 同址时旧记录自洽，清掉它只会把「还能用（只是
 * 过期）」的凭据变成零请求。
 *
 * | 中断点 | 结果 |
 * |---|---|
 * | `storeEndpoint` 就失败 | 地址偏好保持旧值（或没有）→ 凭据至多是旧的、与旧地址配对 → 零请求 |
 * | 地址写成新的、`store` 的 `require` 拒绝 | 凭据记录**原封不动**（若有，属于旧地址）→ `accessTokenFor(B)` = `null` → 对 B 零请求；旧绑定只对旧地址有效 |
 * | 地址写成新的、**换址**的 `store` 发现半写 | 凭据五个键被 `clear()` → `load()` = `null` → 零请求；本函数返回 [AdminBindPersist.NotSaved] |
 * | 地址没变（同址续绑）、`store` 发现半写 | 旧记录**留在原地**（五格 old/new 混着，但都属于同一台 core）→ `accessTokenFor(A)` 非 `null`，最坏拿旧 token 得 401；本函数仍返回 [AdminBindPersist.NotSaved] |
 * | 凭据写到一半进程被杀（换址） | `store` 写前已 `clear()` 整条旧记录 → 盘上是「部分键」→ `load()` = `null` → 零请求（代价：这次绑定不记得，重启重绑） |
 * | 凭据写到一半进程被杀（同址） | 不清空 → 盘上仍是同一条记录（可能混着旧 token）→ 最多 401，不是跨端泄漏 |
 * | 地址、凭据都写了且回读一致 | `accessTokenFor(endpoint.baseUrl)` 拿到 token |
 *
 * 「地址是新的、凭据被清空」只出现在换址发现半写那一行；同址那一行是「地址没变、旧凭据
 * 还在」。两者都不会出现「拿 A 的 token 发给 B」：前者记录读不出来，后者的 endpoint 本来就
 * 是 A（[AdminTokenStore.accessTokenFor] 对 B 返回 `null`，[AdminTokens.endpoint] 的 P1-6
 * 契约）。
 *
 * ## 不吞掉失败
 *
 * 写盘失败（[AdminTokenStore.store] 的 `require`、三端 `Preferences` 的实现、或 **回读校验**
 * 抛出的异常）统一返回 [AdminBindPersist.NotSaved]，并把异常原话留在
 * [AdminBindPersist.NotSaved.detail]（点名字段、不带 token）。UI 只画
 * [adminBindNotSavedText] 选出的那句中文。**不要**把它变回「绑定失败」：core 那边设备已经
 * 建好了，用户需要知道的是「这次启动不记得，重启要重来」，而不是「再点一次」。
 */
fun persistAdminBinding(
    session: BindSession,
    plan: AdminBindPlan.Ready,
    nowSeconds: Long = epochNowSeconds(),
): AdminBindPersist {
    val endpoint = plan.endpoint
        ?: return AdminBindPersist.NotSaved(
            reason = NotSavedReason.AddressInvalid,
            detail = "admin binding was not persisted: endpoint could not be normalized " +
                "from host '${plan.host}'",
        )
    return try {
        AdminEndpointPrefs.storeEndpoint(endpoint)
        AdminBindPersist.Saved(AdminTokenStore.store(session, endpoint.baseUrl, nowSeconds))
    } catch (t: Throwable) {
        // `store` 的 require / 回读校验抛的是 IllegalStateException / IllegalArgumentException
        // （契约没守住 = 写不进去）；其余 Throwable 是存储实现自己抛的（不可用）。
        val reason = when (t) {
            is IllegalStateException, is IllegalArgumentException -> NotSavedReason.StorageRejected
            else -> NotSavedReason.StorageUnavailable
        }
        // detail 只进「查看详情」（排障），所以不截断结论：clear 成没成写在消息开头（见
        // AdminTokenStore.store），300 的上限只防超长堆栈串，不会把「有没有清干净」那半句切掉。
        AdminBindPersist.NotSaved(
            reason = reason,
            detail = (t.message ?: t.toString()).take(300),
        )
    }
}

/**
 * `AdminClient` 该用的 `tokenProvider`。
 *
 * 这是 [AdminTokens.endpoint] 的 P1-6 契约在 UI 侧的**唯一**落点：
 *  - [endpoint] 为 `null`（没存过地址）→ 恒 `null` → `AdminClient` 对空 token **一个请求都
 *    不发**，技能页 / 记忆页保持诚实的未授权态（这条契约不能被接线破坏）；
 *  - 地址不符（用户把地址改成了另一台 core）→ [AdminTokenStore.accessTokenFor] 返回 `null`，
 *    旧凭据不会被发给新地址。
 *
 * 每次调用都重读偏好、**不缓存**：`clear()` / 换端点之后不需要额外的失效通知。
 */
fun adminTokenProvider(endpoint: AdminEndpoint?): () -> String? = {
    endpoint?.let { AdminTokenStore.accessTokenFor(it.baseUrl) }
}

/**
 * 有没有一份**可用**的绑定：地址存了，且凭据属于这个地址。
 *
 * 只用来决定文案（「已绑定 / 未绑定」）与技能页 / 记忆页入口的副标题，**不**代替
 * [adminTokenProvider] —— 后者才是发请求时的判断。
 */
fun isAdminBound(endpoint: AdminEndpoint?): Boolean =
    endpoint != null && AdminTokenStore.accessTokenFor(endpoint.baseUrl) != null
