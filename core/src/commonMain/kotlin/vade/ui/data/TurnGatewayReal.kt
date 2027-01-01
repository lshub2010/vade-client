package vade.ui.data

import vade.ui.chat.ChatTranscriptSource
import vade.ui.chat.ApprovalDecideChannel
import vade.ui.chat.ChatTurnGateway
import vade.ui.chat.ContentPart as ChatContentPart
import vade.ui.chat.EditResubmitReceipt
import vade.ui.chat.MessageQuote
import vade.ui.chat.RegenerateReceipt
import vade.ui.chat.SubmitReceipt
import vade.ui.protocol.ContentPart as WireContentPart
import vade.ui.protocol.ApprovalDecision
import vade.ui.protocol.ApprovalScope
import vade.ui.protocol.EditResubmitParams
import vade.ui.protocol.InputStatus
import vade.ui.protocol.InputValue
import vade.ui.protocol.InterruptParams
import vade.ui.protocol.QueueCancelParams
import vade.ui.protocol.SubmitParams
import vade.ui.protocol.TurnInputCancelParams
import vade.ui.protocol.TurnInputParams
import vade.ui.protocol.TurnRegenerateParams
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/**
 * The real [ChatTurnGateway]: `message/edit_resubmit` and `turn/regenerate`
 * (RFC-0006 §6.2) as typed [VadeClient] calls. Pure adapter — the caller injects the
 * shared [VadeClient]; no connection, no state.
 *
 * Field mapping is identity-by-name: the chat-layer receipts were shaped after the RPC
 * receipts on purpose, so `newMessageId` = wire `message_id` etc. **The `messageId`
 * argument travels VERBATIM** — core appends a NEW user message and points the old id
 * at it; the adapter never rewrites or re-derives the id (see the frame assertion test).
 */
class TurnGatewayReal(
    private val client: VadeClient,
    /**
     * B2 · 读通道（历史快照 + 事件流）。`null` = 本实例只提供写能力 —— 那不是错误，
     * `ChatState` 会进失败态并明说「没有读历史的通道」，**绝不回退 fixtures**。
     *
     * 组合根（[RealAdapters]）把 `RealSessionSource::chatSnapshot` / `::observeEvents` 传进来，
     * 于是读侧是**委托**而不是适配：签名字面上就是
     * [ChatTranscriptSource.ofSnapshot] 的 `snapshot` / `events`。
     */
    private val transcriptSource: ChatTranscriptSource? = null,
    /**
     * B6 · 审批出网通道（= 组合根注入的 `RealSessionSource.decideApproval`）。`null` =
     * 未接线（测试直构）—— [decideApproval] 以 `UNAVAILABLE` 响亮失败，**绝不静默假成功**。
     */
    private val approvalDecide: ApprovalDecideChannel? = null,
) : ChatTurnGateway, vade.ui.chat.ReviewBoundApprovals {
    override fun currentApprovalLease(sessionId: String): Any? = client.currentApprovalLease(sessionId)

    override suspend fun decideReviewedApproval(
        sessionId: String, requestId: String, decision: ApprovalDecision, scope: ApprovalScope, lease: Any,
    ) {
        client.approvalDecideAuthorized(
            sessionId, vade.ui.protocol.ApprovalDecideParams(requestId, decision, scope), lease,
        )
    }


    override fun transcript(): ChatTranscriptSource? = transcriptSource

    override suspend fun editResubmit(
        sessionId: String,
        messageId: String,
        content: List<ChatContentPart>,
        clientMsgId: String,
    ): EditResubmitReceipt {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(messageId, "message_id")
        requireNonBlank(clientMsgId, "client_msg_id")
        if (content.isEmpty()) {
            throw invalidArgument("params.content requires at least one part")
        }
        val result = client.messageEditResubmit(
            EditResubmitParams(
                sessionId = sessionId,
                // The ORIGINAL message id, unchanged — rows are immutable, core derives
                // the new one and returns it in result.message_id.
                messageId = messageId,
                content = content.map { it.toWire() },
                clientMsgId = clientMsgId,
            ),
        )
        return EditResubmitReceipt(
            turnId = result.turnId,
            newMessageId = result.messageId,
            supersedesTurnId = result.supersedesTurnId,
            rootTurnId = result.rootTurnId,
            version = result.version,
            queuePos = result.queuePos,
        )
    }

    override suspend fun regenerate(sessionId: String, turnId: String, clientMsgId: String): RegenerateReceipt {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(turnId, "turn_id")
        requireNonBlank(clientMsgId, "client_msg_id")
        // "only the last assistant turn" is a UI guarantee (ChatState); the adapter
        // validates the arguments, not the turn position.
        val result = client.turnRegenerate(
            TurnRegenerateParams(sessionId = sessionId, turnId = turnId, clientMsgId = clientMsgId),
        )
        return RegenerateReceipt(
            turnId = result.turnId,
            rootTurnId = result.rootTurnId,
            version = result.version,
            supersedesTurnId = result.supersedesTurnId,
            queuePos = result.queuePos,
        )
    }

    /**
     * g-chat-send · `ui/submit` — parts 顺序透传（显示顺序，core 不许重排），幂等键
     * `client_msg_id` 原样上帧。回包逐字段落 [SubmitReceipt]（turn_id / queue_pos）。
     */
    override suspend fun submit(
        sessionId: String,
        parts: List<ChatContentPart>,
        clientMsgId: String,
    ): SubmitReceipt = submitParts(sessionId, parts, clientMsgId, null)

    internal suspend fun submitParts(
        sessionId: String,
        parts: List<ChatContentPart>,
        clientMsgId: String,
        quote: MessageQuote?,
    ): SubmitReceipt {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(clientMsgId, "client_msg_id")
        if (parts.isEmpty()) {
            throw invalidArgument("params.content requires at least one part")
        }
        val result = client.uiSubmit(
            SubmitParams(
                sessionId = sessionId,
                clientMsgId = clientMsgId,
                content = buildList {
                    if (quote != null) add(WireContentPart.QuotePart(quote.messageId, quote.text))
                    parts.forEach { add(it.toWire()) }
                },
            ),
        )
        return SubmitReceipt(turnId = result.turnId, queuePos = result.queuePos)
    }

    /** g-chat-send · `ui/interrupt` — 停掉**正在运行**的回合；参数逐字上帧。 */
    override suspend fun interrupt(sessionId: String, turnId: String) {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(turnId, "turn_id")
        client.uiInterrupt(InterruptParams(sessionId = sessionId, turnId = turnId))
    }

    /** FR-8.36 · `ui/queue.cancel` — 取消排队中的回合；`turn_id` 逐字上帧。 */
    override suspend fun cancelQueued(sessionId: String, turnId: String) {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(turnId, "turn_id")
        client.uiQueueCancel(QueueCancelParams(sessionId = sessionId, turnId = turnId))
    }

    /**
     * B6 · `approval/decide` — 校验后透传给组合根注入的通道（最终落在
     * `RealSessionSource.decideApproval`，全仓唯一出网点）。[requestId] 是服务端
     * `turn.approval_required` 的 `request_id`，**不是**本地工具卡 callId —— 那道映射
     * 是 `ChatState` 的事，本层只保证传进来的东西非空白。
     */
    override suspend fun decideApproval(
        requestId: String,
        decision: ApprovalDecision,
        scope: ApprovalScope,
    ) {
        requireNonBlank(requestId, "request_id")
        val channel = approvalDecide
            ?: throw VadeException(
                VadeErrorCodes.UNAVAILABLE,
                "approval/decide is not wired into this TurnGatewayReal: the composition root must " +
                    "supply an ApprovalDecideChannel (RealSessionSource.decideApproval) — see shots/b6-approval/RESULT.md",
            )
        channel(requestId, decision, scope)
    }

    /**
     * RFC-0008 §7.1 · `turn/input` — 幂等键 [inputId] 原样上帧，[value] 的三态
     * （string / string[] / bool）由 [InputValue] 自己的编码决定。`ok=false` 说明 core
     * 已关掉这张卡（别处作答 / 超时 / 会话关闭），**不是**客户端的错：静默返回，
     * `turn.input_resolved` 是收尾的唯一上屏者。
     */
    override suspend fun answerInput(sessionId: String, inputId: String, value: InputValue) {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(inputId, "input_id")
        val result = client.turnInput(
            TurnInputParams(sessionId = sessionId, inputId = inputId, value = value),
        )
        if (!result.ok && result.statusEnum == InputStatus.UNKNOWN) {
            throw VadeException(
                VadeErrorCodes.NOT_FOUND,
                "turn/input was rejected for input_id=$inputId (status=${result.status})",
            )
        }
    }

    /**
     * RFC-0008 §7.2 · `turn/input.cancel` — 只关这一张卡，回合继续。`ok=false` 同 [answerInput]：
     * 卡已经被 core 关掉了（超时 / 别处作答），静默即可。
     */
    override suspend fun cancelInput(sessionId: String, inputId: String, reason: String) {
        requireNonBlank(sessionId, "session_id")
        requireNonBlank(inputId, "input_id")
        val result = client.turnInputCancel(
            TurnInputCancelParams(sessionId = sessionId, inputId = inputId, reason = reason),
        )
        if (!result.ok && result.statusEnum == InputStatus.UNKNOWN) {
            throw VadeException(
                VadeErrorCodes.NOT_FOUND,
                "turn/input.cancel was rejected for input_id=$inputId (status=${result.status})",
            )
        }
    }

    /** Chat-layer part union → the wire part union (RFC-0004 §6.1), field-for-field. */
    private fun ChatContentPart.toWire(): WireContentPart = when (this) {
        is ChatContentPart.Text -> WireContentPart.TextPart(text)
        is ChatContentPart.Image -> WireContentPart.ImagePart(
            fileId = fileId,
            mime = mime,
            name = name,
            size = size,
            width = width,
            height = height,
            sha256 = sha256,
        )
        is ChatContentPart.File -> WireContentPart.FilePart(
            fileId = fileId,
            mime = mime,
            name = name,
            size = size,
        )
    }

    private companion object {
        fun requireNonBlank(value: String, name: String) {
            if (value.isBlank()) {
                throw VadeException(
                    VadeErrorCodes.INVALID_ARGUMENT,
                    "params.$name is required and must be non-blank",
                )
            }
        }

        fun invalidArgument(message: String): VadeException =
            VadeException(VadeErrorCodes.INVALID_ARGUMENT, message)
    }
}
