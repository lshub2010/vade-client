package vade.ui.pages.real

import vade.ui.chat.ChatTranscriptSource
import vade.ui.chat.ChatTurnGateway
import vade.ui.chat.ContentPart
import vade.ui.chat.EditResubmitReceipt
import vade.ui.chat.RegenerateReceipt
import vade.ui.chat.SubmitReceipt
import vade.ui.data.RealSessionSource
import vade.ui.data.TurnGatewayReal
import vade.ui.protocol.ApprovalDecision
import vade.ui.protocol.ApprovalScope
import vade.ui.protocol.InputValue
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/**
 * 第 9 棒 · 聊天页的**真写通道**：把它交给 `ChatState(turns = …)`，发送 / 编辑重发 /
 * 重新生成 / 停止 / 取消排队 / 审批 / 问答就都落到真 RPC 上；读侧由 [transcript] 提供
 * （见 [RealChatTranscriptSource]）。
 *
 * `synthetic` **不覆写** —— 接口默认 `false` 就是「真通道」，于是 `ChatState.isRealSource`
 * 为 true：一条夹具消息都不播种（B2 的验收线）。
 *
 * ```kotlin
 * // VadeApp.rememberSessionChat：真源路径
 * ChatState(id, turns = RealChatTurnGateway(realSources.session))
 * ```
 *
 * ## 为什么持有「源」而不是 `VadeClient`
 * [RealSessionSource] 才是这条连接的持有者（transport、重连退避、事件流都在它身上）。
 * 协议客户端在同一个源里会被重连复用，但 `disconnect()` 之后不可复活、下一次
 * `connect()` 换新对象 —— 缓存 client 的实现会在换连接之后让每个动作都以 `UNAVAILABLE`
 * 失败（`RealAdapters` 的同一条纪律）。所以每个动作都向源要**当前** client。
 *
 * ## 连接只有一条
 * 本类不建 client、不建 transport：读 `snapshot` 走 `RealSessionSource.chatSnapshot`，
 * 写走同一个源上那个 client 的类型化 RPC。整个 App 对同一个 core 仍然只有一条 WebSocket。
 *
 * ## 方法 → 线上方法（全部是 RFC-0004 / 0006 / 0008 的既有动词）
 * | 本类 | 线上 | 备注 |
 * |---|---|---|
 * | [submit] | `ui/submit` | `content` 按显示顺序；`client_msg_id` 原样（幂等键） |
 * | [interrupt] | `ui/interrupt` | 「停止」= 中断**正在运行**的回合 |
 * | [cancelQueued] | `ui/queue.cancel` | 只取消排队中的回合，`turn_id` 来自回包 |
 * | [editResubmit] | `message/edit_resubmit` | `message_id` 是**原始**用户消息 id，逐字上帧 |
 * | [regenerate] | `turn/regenerate` | 最近一条 assistant 回合；旧回合被取代、不删除 |
 * | [decideApproval] | `approval/decide` | 经 [RealSessionSource.decideApproval]（全仓唯一出网点） |
 * | [answerInput] | `turn/input` | `input_id` 来自 `turn.input_required`，逐字上帧 |
 * | [cancelInput] | `turn/input.cancel` | 只关这一张问答卡，回合继续 |
 * | [transcript] 的 `snapshot` | `ui/attach` | `force_snapshot = true`、`resume = false` |
 * | [transcript] 的 `events` | `VadeClient.events` | 原始协议流（不是有损的 `observeEvents`） |
 *
 * 写动作的参数校验与字段映射**不在这里重写**：本类把当前 client 交给
 * [TurnGatewayReal]（`vade.ui.data` 里那唯一的真实现），审批通道再接回源 —— 于是
 * 线上形状只有一份，不会在本层漂移出第二套。
 *
 * ## 本棒没有接的东西
 * 附件上传（`ChatState(uploader = …)`）不在本类：它走 `/ui/blob*` 的字节通道（另开一条
 * HTTP 通道 + 令牌），需要 core 侧的上传端点。本棒不接，`ChatState` 继续用它的默认
 * 内存上传器 —— 发出的消息只带文本 part。
 */
class RealChatTurnGateway(
    private val session: RealSessionSource,
    private val textOutbox: Boolean = session.config.tls && !session.config.allowInsecureTls &&
        vade.ui.data.PairingRuntime.pairedFactory?.let(session::usesFactory) == true,
    private val workspaceId: String? = null,
    private val workspaceOrigin: Boolean = false,
) : ChatTurnGateway, vade.ui.chat.ReviewBoundApprovals by session {

    private val link = RealCoreLink(session)

    /** 与写通道同一条连接上的读通道（快照 + 原始事件流）。 */
    private val chatTranscript: ChatTranscriptSource by lazy { RealChatTranscriptSource(link, textOutbox, workspaceId, workspaceOrigin) }

    override fun transcript(): ChatTranscriptSource = chatTranscript

    override val supportsClose: Boolean get() = true

    override fun sessionModels(sessionId: String) =
        vade.ui.chat.SessionModels(sessionId, session.observeEvents()) { session.client }

    override suspend fun closeSession(sessionId: String) {
        val client = session.client ?: throw VadeException(VadeErrorCodes.UNAVAILABLE, "当前连接不可用")
        client.sessionClose(vade.ui.protocol.SessionCloseParams(sessionId))
    }

    override suspend fun editResubmit(
        sessionId: String,
        messageId: String,
        content: List<ContentPart>,
        clientMsgId: String,
    ): EditResubmitReceipt = wire().editResubmit(sessionId, messageId, content, clientMsgId)

    override suspend fun regenerate(
        sessionId: String,
        turnId: String,
        clientMsgId: String,
    ): RegenerateReceipt = wire().regenerate(sessionId, turnId, clientMsgId)

    override suspend fun submit(
        sessionId: String,
        parts: List<ContentPart>,
        clientMsgId: String,
    ): SubmitReceipt = wire().submit(sessionId, parts, clientMsgId)

    override suspend fun interrupt(sessionId: String, turnId: String) {
        wire().interrupt(sessionId, turnId)
    }

    override suspend fun cancelQueued(sessionId: String, turnId: String) {
        wire().cancelQueued(sessionId, turnId)
    }

    override suspend fun decideApproval(
        requestId: String,
        decision: ApprovalDecision,
        scope: ApprovalScope,
    ) {
        wire().decideApproval(requestId, decision, scope)
    }

    override suspend fun answerInput(sessionId: String, inputId: String, value: InputValue) {
        wire().answerInput(sessionId, inputId, value)
    }

    override suspend fun cancelInput(sessionId: String, inputId: String, reason: String) {
        wire().cancelInput(sessionId, inputId, reason)
    }

    /**
     * 当前连接上的写通道。
     *
     * 回包需要 `client_msg_id` / `turn_id` 的关联（`ChatState` 的本地气泡与排队条目都按
     * 这两个键对齐），所以不能走 `RealSessionSource.submit`（它自己铸幂等键、只收纯文本），
     * 必须把 caller 的键原样带进 `SubmitParams`。
     *
     * **连接归源，写动作只借**：`session.client` 为 `null`（还没连过 / 已被 `disconnect()`）
     * 就直接以 `UNAVAILABLE` 响亮失败，绝不自己 `connect()` —— 否则一次发送会在这里
     * 静默拉起第二条连接（重连参数、凭据、退避策略都可能与源漂移），或在 15 秒退避里
     * 干等。ChatPage 的 `loadHistory` 会先走 `ui/attach` 把连接建立起来。
     */
    private fun wire(): TurnGatewayReal = TurnGatewayReal(
        client = session.client ?: throw VadeException(
            VadeErrorCodes.UNAVAILABLE,
            "chat turn gateway has no live client: the source is not connected " +
                "(ChatPage.loadHistory → ui/attach opens it through RealSessionSource.connect)",
        ),
        // B6 · 审批出网通道：全仓 `client.approvalDecide` 的唯一出网点。
        approvalDecide = session::decideApproval,
    )
}
