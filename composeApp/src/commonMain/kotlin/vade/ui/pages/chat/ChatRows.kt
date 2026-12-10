package vade.ui.pages.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.chat.ApprovalOutcome
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.chat.MessageState
import vade.ui.chat.QueuedTurn
import vade.ui.chat.StagedAttachment
import vade.ui.chat.ToolCall
import vade.ui.chat.ToolMeta
import vade.ui.chat.ToolResult
import vade.ui.chat.ToolRunState
import vade.ui.chat.formatDuration
import vade.ui.chat.isApprovalCard
import vade.ui.chat.label
import vade.ui.chat.toolCardCollapsible
import vade.ui.chat.toolMetaRows
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/**
 * 时间线一行的分派器 —— 旧 `ChatThread` 里 `when (item)` 的那一段，只做路由。
 *
 * 工具卡：`PendingApproval`（或决定之后留在屏上的那张）画**审批卡**，其余画工具调用卡。
 * 「工具结果卡」不是新行：`call.result` 就地更新在同一条 `ChatItem.Tool` 上（状态由
 * `ChatState` 按 `call_id` upsert），卡内 `ToolResultSection` 随之重画。
 */
@Composable
internal fun ChatItemRow(
    state: ChatState,
    item: ChatItem,
    onOpenImage: (ContentPart.Image) -> Unit,
) {
    when (item) {
        is ChatItem.Message -> MessageRow(state, item.message, onOpenImage)
        is ChatItem.Tool -> {
            val call = item.call
            if (isApprovalCard(call, state.approvalOutcome(call.id))) {
                ApprovalCardRow(state, call)
            } else {
                ToolCallRow(state, call)
            }
        }
    }
}

// --- 行形态 1 / 2 / 3 / 10 / 13 · 消息 ---------------------------------------

@Composable
internal fun MessageRow(
    state: ChatState,
    message: ChatMessage,
    onOpenImage: (ContentPart.Image) -> Unit,
) {
    when {
        message.role == ChatRole.System -> SystemMessageRow(message)
        message.role == ChatRole.User && state.editingId == message.id -> EditMessageRow(state)
        message.role == ChatRole.User -> UserMessageRow(state, message, onOpenImage)
        message.state == MessageState.Failed -> ErrorMessageRow(state, message)
        message.isStreaming && message.bodyText.isBlank() -> ThinkingRow()
        message.isStreaming -> StreamingMessageRow(message)
        else -> AssistantMessageRow(state, message)
    }
}

/** 行形态 1 · 用户消息：右对齐气泡（正文 + 附件在上方）。 */
@Composable
internal fun UserMessageRow(
    state: ChatState,
    message: ChatMessage,
    onOpenImage: (ContentPart.Image) -> Unit,
) {
    val colors = VadeDesign.colors
    val position = state.queuePosition(message.id)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (position > 0) {
            QueuedBadgeRow(state, message, position)
        }
        val attachments = message.attachments
        if (attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                attachments.forEach { part ->
                    when (part) {
                        is ContentPart.Image -> ImageAttachmentCard(part, onOpenImage)
                        is ContentPart.File -> FileAttachmentCard(part)
                        is ContentPart.Text -> Unit
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.canEditMessage(message.id)) {
                ChatIconAction(
                    vector = VadeIcons.Compose,
                    contentDescription = "编辑这条消息并重发",
                    onClick = { state.startEdit(message.id) },
                    tint = colors.textSecondary,
                    size = 36.dp,
                    iconSize = 16.dp,
                )
                Spacer(Modifier.width(4.dp))
            }
            Box(
                modifier = Modifier
                    .widthIn(max = ChatColumnMaxWidth * 0.82f)
                    .alpha(if (message.superseded) 0.55f else 1f)
                    .clip(RoundedCornerShape(VadeDesign.radii.lg))
                    .background(colors.primary.copy(alpha = 0.12f))
                    .border(1.dp, colors.primary.copy(alpha = 0.18f), RoundedCornerShape(VadeDesign.radii.lg))
                    .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
            ) {
                MarkdownBlock(source = message.bodyText, color = colors.onSurface)
            }
        }
        MessageBadgesRow(message)
        if (message.isStreaming) {
            DsText(
                text = "正在生成 · 已 ${message.bodyText.length} 字",
                style = VadeDesign.typography.micro,
                color = colors.primary,
            )
        }
    }
}

/** 行形态 2 · 助手消息：左对齐、无气泡、Markdown（旧页面唯一带富文本的地方）。 */
@Composable
internal fun AssistantMessageRow(state: ChatState, message: ChatMessage) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (message.superseded) 0.55f else 1f),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MarkdownBlock(
            source = message.bodyText,
            color = if (message.superseded) colors.textSecondary else colors.onSurface,
        )
        MessageBadgesRow(message)
        if (state.canRegenerate(message.id)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChatIconAction(
                    vector = VadeIcons.Refresh,
                    contentDescription = "重新生成这条回复",
                    onClick = { scope.launch { state.regenerate(message.id) } },
                    tint = colors.textSecondary,
                    iconSize = 18.dp,
                )
                DsText(
                    text = "重新生成",
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

/**
 * 行形态 3 · 流式增量：逐帧合帧上屏（16ms 一窗）+ 呼吸光标。
 *
 * 合帧与旧 `rememberCoalescedStreamText` 同一策略：窗口到点取最新值，延迟上界恒定；
 * 正文的 `Markdown.parse` 由复用渲染器按 `source` 缓存，一帧最多解析一次。
 */
@Composable
internal fun StreamingMessageRow(message: ChatMessage) {
    val colors = VadeDesign.colors
    val text = rememberCoalescedText(message.bodyText)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MarkdownBlock(source = text, color = colors.onSurface)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(color = colors.primary)
            Spacer(Modifier.width(6.dp))
            DsText(
                text = "正在生成 · 已 ${text.length} 字",
                style = VadeDesign.typography.micro,
                color = colors.primary,
            )
        }
    }
}

/**
 * 行形态 13 · 思考中：回合已开始、正文还没有第一个字符。
 *
 * 三个点只做透明度脉冲（**不做缩放**），reduced-motion 下退化为静态点阵。
 */
@Composable
internal fun ThinkingRow() {
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha = if (reduced) 1f else staggeredPulse(index)
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .size(6.dp)
                    .clip(RoundedCornerShape(VadeDesign.radii.full))
                    .background(colors.primary.copy(alpha = alpha)),
            )
        }
        Spacer(Modifier.width(8.dp))
        DsText(
            text = "思考中…",
            style = VadeDesign.typography.caption,
            color = colors.textSecondary,
        )
    }
}

/** 行形态 10 · 错误气泡：失败态 + 重试入口（与旧页面同一「重试 = turn/regenerate」）。 */
@Composable
internal fun ErrorMessageRow(state: ChatState, message: ChatMessage) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(VadeDesign.radii.lg),
        tint = colors.danger.copy(alpha = 0.10f),
        borderColor = colors.danger.copy(alpha = 0.35f),
        contentPadding = PaddingValues(VadeDesign.spacing.space12),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            VadeIcon(
                vector = VadeIcons.Failed,
                contentDescription = null,
                size = 18.dp,
                tint = colors.danger,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DsText(
                    text = "这条回复失败了",
                    style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.danger,
                )
                val body = message.bodyText
                if (body.isNotBlank()) {
                    DsText(text = body, style = VadeDesign.typography.caption, color = colors.onSurface)
                }
                if (message.badges.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        message.badges.forEach { ChatPill(it, colors.danger) }
                    }
                }
                if (state.canRegenerate(message.id)) {
                    GlassButton(onClick = { scope.launch { state.regenerate(message.id) } }, dangerous = true) {
                        VadeIcon(
                            vector = VadeIcons.Refresh,
                            contentDescription = null,
                            size = 14.dp,
                            tint = colors.onDanger,
                        )
                        Spacer(Modifier.width(6.dp))
                        DsText(text = "重试", style = VadeDesign.typography.caption, color = colors.onDanger)
                    }
                }
            }
        }
    }
}

/** 系统提示：居中的一条弱化文字，不冒充气泡。 */
@Composable
internal fun SystemMessageRow(message: ChatMessage) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        ChatPill(text = message.bodyText, color = VadeDesign.colors.textSecondary)
    }
}

/** 编辑过的行「已编辑」、被重生成取代的「旧版本」、中断行的「已停止 · 已生成 N 字」。 */
@Composable
private fun MessageBadgesRow(message: ChatMessage) {
    val colors = VadeDesign.colors
    val badges = buildList {
        addAll(message.badges)
        if (message.edited) add("已编辑")
        if (message.superseded) add("旧版本")
        if (message.isPartial) add(message.interruptedBadge())
    }
    if (badges.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        badges.forEach { badge ->
            ChatPill(text = badge, color = if (message.superseded) colors.textSecondary else colors.primary)
        }
    }
}

/**
 * 行形态 11 · 排队回合：气泡上的「排队中 #N」+ 就地取消。
 *
 * 取消只认核心回包的 `client_msg_id`（`ChatState.cancelQueued`），不用行数派生任何 id。
 */
@Composable
private fun QueuedBadgeRow(state: ChatState, message: ChatMessage, position: Int) {
    val colors = VadeDesign.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        ChatPill(text = "排队中 #$position", color = colors.primary)
        ChatIconAction(
            vector = VadeIcons.Close,
            contentDescription = "取消这条排队",
            onClick = {
                state.queue.firstOrNull { it.messageId == message.id }?.let {
                    state.cancelQueued(it.clientMsgId)
                }
            },
            size = 32.dp,
            iconSize = 14.dp,
            tint = colors.textSecondary,
        )
    }
}

/** 队列条：一条排队回合的完整行（序号 + 摘要 + 取消），供 composer 上方的队列条使用。 */
@Composable
internal fun QueuedTurnRow(
    state: ChatState,
    turn: QueuedTurn,
    position: Int,
    modifier: Modifier = Modifier,
) {
    val colors = VadeDesign.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatPill(text = "排队中 #$position", color = colors.primary)
        Spacer(Modifier.width(8.dp))
        DsText(
            text = turn.text.replace('\n', ' ').take(40),
            style = VadeDesign.typography.micro,
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ChatIconAction(
            vector = VadeIcons.Close,
            contentDescription = "取消这条排队",
            onClick = { state.cancelQueued(turn.clientMsgId) },
            size = 32.dp,
            iconSize = 14.dp,
            tint = colors.textSecondary,
        )
    }
}

// --- 三态 ---------------------------------------------------------------------

/**
 * 加载中 / 空 / 加载失败（可重试）。与旧 `ThreadPhaseRow` 同一条判据，就绪且有消息时
 * 不画任何东西。
 */
@Composable
internal fun ChatPhaseRow(state: ChatState) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    when {
        state.phase == vade.ui.chat.ChatPhase.Loading -> PhaseMessage(
            title = ChatState.LOADING_TEXT,
            detail = null,
            color = colors.textSecondary,
        )

        state.phase == vade.ui.chat.ChatPhase.Failed -> PhaseMessage(
            title = ChatState.FAILED_TEXT,
            detail = state.loadError,
            color = colors.danger,
            onRetry = { scope.launch { state.retryHistory() } },
        )

        state.items.isEmpty() -> PhaseMessage(
            title = ChatState.EMPTY_TEXT,
            detail = ChatState.EMPTY_HINT,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun PhaseMessage(
    title: String,
    detail: String?,
    color: Color,
    onRetry: (() -> Unit)? = null,
) {
    val colors = VadeDesign.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = VadeDesign.spacing.space8, bottom = VadeDesign.spacing.space4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DsText(text = title, style = VadeDesign.typography.caption, color = color)
        if (detail != null) {
            DsText(text = detail, style = VadeDesign.typography.micro, color = colors.textSecondary)
        }
        if (onRetry != null) {
            GlassButton(onClick = onRetry) {
                DsText(
                    text = ChatState.RETRY_TEXT,
                    style = VadeDesign.typography.caption,
                    color = colors.onPrimary,
                )
            }
        }
    }
}

// --- 行形态 4 / 5 · 工具调用卡 / 结果卡 ----------------------------------------

@Composable
internal fun ToolCallRow(state: ChatState, call: ToolCall) {
    val colors = VadeDesign.colors
    var opened by remember(call.id) { mutableStateOf(false) }
    val collapsible = toolCardCollapsible(call)
    val expanded = !collapsible || call.isError || call.state == ToolRunState.Failed || opened
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(VadeMotion.StandardMs, easing = VadeMotion.Enter),
        label = "toolChevron",
    )
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(VadeDesign.radii.lg),
        tint = colors.surfaceElevated.copy(alpha = 0.55f),
        borderColor = if (call.isError) colors.danger.copy(alpha = 0.35f) else colors.divider,
        contentPadding = PaddingValues(VadeDesign.spacing.space12),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VadeIcon(
                    vector = toolIcon(call),
                    contentDescription = null,
                    size = 18.dp,
                    tint = toolColor(call),
                )
                Spacer(Modifier.width(VadeDesign.spacing.space8))
                DsText(
                    text = call.name,
                    style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ChatPill(text = toolStateLabel(call), color = toolColor(call))
                if (collapsible) {
                    ChatIconAction(
                        vector = VadeIcons.ChevronDown,
                        contentDescription = if (expanded) "收起工具卡" else "展开工具卡",
                        onClick = { opened = !opened },
                        modifier = Modifier.graphicsLayer { rotationZ = chevron },
                        size = 32.dp,
                        iconSize = 16.dp,
                        tint = colors.textSecondary,
                    )
                }
            }
            if (expanded) {
                call.argsPreview?.let { preview ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(VadeDesign.radii.sm))
                            .background(colors.background)
                            .padding(VadeDesign.spacing.space8),
                    ) {
                        DsText(
                            text = preview,
                            style = VadeDesign.typography.micro,
                            color = colors.textSecondary,
                        )
                    }
                    DsText(
                        text = argsHint(call),
                        style = VadeDesign.typography.micro,
                        color = colors.textSecondary,
                    )
                }
                if (call.result != null) {
                    ToolResultSection(call, meta = toolMetaRows(call, state.batchSize(call.batchId)))
                }
                if (!collapsible) {
                    DsText(
                        text = "risk=high · 高风险卡永远展开（D94）",
                        style = VadeDesign.typography.micro,
                        color = colors.warning,
                    )
                }
            }
        }
    }
}

/**
 * 行形态 5 · 工具结果卡：按 `call_id` 就地更新在所属工具卡内。
 *
 * 缺字段**直接省略**（FR-8.51）：`duration_ms == null` 不画耗时行，绝不补「—ms」。
 */
@Composable
internal fun ToolResultSection(call: ToolCall, meta: List<ToolMeta>) {
    val colors = VadeDesign.colors
    val result = call.result ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VadeIcon(
                vector = if (result.ok) VadeIcons.Check else VadeIcons.Failed,
                contentDescription = null,
                size = 14.dp,
                tint = if (result.ok) colors.success else colors.danger,
            )
            Spacer(Modifier.width(6.dp))
            DsText(
                text = if (result.ok) "结果" else "失败",
                style = VadeDesign.typography.micro,
                color = if (result.ok) colors.success else colors.danger,
            )
            result.durationMs?.let { ms ->
                Spacer(Modifier.weight(1f))
                DsText(
                    text = formatDuration(ms),
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                )
            }
        }
        DsText(text = result.summary, style = VadeDesign.typography.caption, color = colors.onSurface)
        if (result.truncated) {
            DsText(
                text = "…已截断，完整结果见 result_ref",
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
            )
        }
        meta.filter { it.label != "参数预览" && it.label != "执行耗时" }.forEach { row ->
            DsText(
                text = "${row.label} · ${row.value}",
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
            )
        }
    }
}

private fun toolIcon(call: ToolCall) = when (call.state) {
    ToolRunState.Succeeded -> VadeIcons.Check
    ToolRunState.Failed -> VadeIcons.Failed
    ToolRunState.PendingApproval -> VadeIcons.Pending
    ToolRunState.Running -> VadeIcons.Running
    ToolRunState.Unknown -> VadeIcons.Waiting
}

@Composable
private fun toolColor(call: ToolCall): Color = when {
    call.isError -> VadeDesign.colors.danger
    call.state == ToolRunState.PendingApproval -> VadeDesign.colors.warning
    call.state == ToolRunState.Running -> VadeDesign.colors.primary
    else -> VadeDesign.colors.success
}

private fun toolStateLabel(call: ToolCall): String = when (call.state) {
    ToolRunState.Succeeded -> "成功"
    ToolRunState.Failed -> "失败"
    ToolRunState.PendingApproval -> "待批准"
    ToolRunState.Running -> "运行中"
    ToolRunState.Unknown -> "未知"
}

private fun argsHint(call: ToolCall): String = buildString {
    append(if (call.argsPreviewMode == "typed") "typed" else "redacted")
    if (call.argsPreviewRedacted.isNotEmpty()) append(" · ${call.argsPreviewRedacted.size} 处脱敏")
    if (call.argsPreviewTruncated) append(" · 已截断")
}

// --- 行形态 6 · 审批卡（就地演进） --------------------------------------------

/**
 * 审批卡：卡头「需要批准」+ 风险徽标、卡体脱敏 args、卡尾 ✓ / ✕ / ⏷。
 *
 * 结果在**同一张卡**上演进（待批准 → 已允许 / 已拒绝 / 已超时）：状态色用 200ms
 * 颜色过渡，位置一像素不动；决定之后不再出现任何按钮（不新增消息行）。
 */
@Composable
internal fun ApprovalCardRow(state: ChatState, call: ToolCall) {
    val colors = VadeDesign.colors
    val outcome = state.approvalOutcome(call.id)
    val statusColor = when (outcome) {
        ApprovalOutcome.Pending -> colors.warning
        ApprovalOutcome.Allowed -> colors.success
        ApprovalOutcome.Denied -> colors.danger
        ApprovalOutcome.TimedOut -> colors.textSecondary
    }
    val animatedColor by androidx.compose.animation.animateColorAsState(
        targetValue = statusColor,
        animationSpec = tween(VadeMotion.StandardMs, easing = VadeMotion.Enter),
        label = "approvalStatus",
    )
    val shape = RoundedCornerShape(VadeDesign.radii.md)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.divider, shape),
    ) {
        // 3dp 状态条：resolved 时颜色过渡，宽度/位置不变。
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(animatedColor),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DsText(
                    text = "需要批准",
                    style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = animatedColor,
                )
                Spacer(Modifier.width(8.dp))
                RiskBadge(call.risk)
                Spacer(Modifier.weight(1f))
                if (outcome == ApprovalOutcome.Pending) {
                    DsText(
                        text = call.name,
                        style = VadeDesign.typography.micro,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                } else {
                    Column(horizontalAlignment = Alignment.End) {
                        DsText(
                            text = outcome.label,
                            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.SemiBold),
                            color = animatedColor,
                        )
                        state.approvalDecidedLabel(call.id)?.let { stamp ->
                            DsText(
                                text = stamp,
                                style = VadeDesign.typography.micro,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(VadeDesign.radii.sm))
                    .background(colors.background)
                    .padding(VadeDesign.spacing.space8),
            ) {
                DsText(
                    text = call.argsPreview ?: "（本轮事件无 args_preview）",
                    style = VadeDesign.typography.micro,
                    color = colors.onSurface,
                )
            }
            if (state.approvalDetailOpen(call.id)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    toolMetaRows(call, state.batchSize(call.batchId)).forEach { row ->
                        DsText(
                            text = "${row.label} · ${row.value}",
                            style = VadeDesign.typography.micro,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
            if (outcome == ApprovalOutcome.Pending) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ChatIconAction(
                        vector = VadeIcons.Check,
                        contentDescription = "允许 ${call.name}",
                        onClick = { state.approveCall(call.id) },
                        tint = colors.success,
                        iconSize = 18.dp,
                    )
                    ChatIconAction(
                        vector = VadeIcons.Close,
                        contentDescription = "拒绝 ${call.name}",
                        onClick = { state.denyCall(call.id) },
                        tint = colors.danger,
                        iconSize = 18.dp,
                    )
                    ChatIconAction(
                        vector = VadeIcons.ChevronDown,
                        contentDescription = if (state.approvalDetailOpen(call.id)) "收起详情" else "展开详情",
                        onClick = { state.toggleApprovalDetail(call.id) },
                        modifier = Modifier.graphicsLayer {
                            rotationZ = if (state.approvalDetailOpen(call.id)) 180f else 0f
                        },
                        tint = colors.textSecondary,
                        iconSize = 18.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RiskBadge(risk: String) {
    val color = when (risk) {
        "high" -> VadeDesign.colors.danger
        "medium" -> VadeDesign.colors.warning
        else -> VadeDesign.colors.textSecondary
    }
    ChatPill(text = "risk=$risk", color = color)
}

// --- 内联编辑（旧页面的 InlineEditCard；不在 14 形态里但行为必须保住） ------------

@Composable
internal fun EditMessageRow(state: ChatState) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(state.editingId) { runCatching { focusRequester.requestFocus() } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(VadeDesign.radii.lg))
            .background(colors.surface)
            .border(1.dp, colors.divider, RoundedCornerShape(VadeDesign.radii.lg))
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else if (event.key == Key.Escape) {
                    state.cancelEdit()
                    true
                } else {
                    val primary = event.isMetaPressed || event.isCtrlPressed
                    val enter = event.key == Key.Enter
                    if (primary && enter) {
                        scope.launch { state.confirmEdit() }
                        true
                    } else {
                        false
                    }
                }
            }
            .padding(VadeDesign.spacing.space12),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicTextField(
            value = state.editDraft,
            onValueChange = state::updateEditDraft,
            textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            maxLines = 8,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .focusRequester(focusRequester),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            DsText(
                text = "⌘/Ctrl+Enter 重发 · Esc 取消",
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
            ChatIconAction(
                vector = VadeIcons.Check,
                contentDescription = "确认重发",
                enabled = state.canConfirmEdit,
                onClick = { scope.launch { state.confirmEdit() } },
                tint = colors.success,
                size = 36.dp,
                iconSize = 18.dp,
            )
            ChatIconAction(
                vector = VadeIcons.Close,
                contentDescription = "取消编辑",
                onClick = { state.cancelEdit() },
                tint = colors.textSecondary,
                size = 36.dp,
                iconSize = 18.dp,
            )
        }
    }
}

// --- 动效小件 ----------------------------------------------------------------

/** 呼吸点：透明度脉冲（reduced-motion 下静止为 1.0）。 */
@Composable
private fun PulseDot(color: Color) {
    val reduced = rememberReducedMotion()
    val alpha = if (reduced) 1f else staggeredPulse(0)
    Box(
        Modifier
            .size(7.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(color.copy(alpha = alpha)),
    )
}

/**
 * 720ms 一个来回的透明度脉冲（只动 alpha，不动尺寸 —— emil：减少动效保留透明度变化）。
 * 三个点用 140ms 的相位差形成「跳动」而不是整排齐闪。
 */
@Composable
private fun staggeredPulse(index: Int): Float {
    val transition = rememberInfiniteTransition(label = "chatPulse")
    val alpha by transition.animateFloat(
        initialValue = 0.30f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = 720,
                delayMillis = index * 140,
                easing = VadeMotion.Enter,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "chatPulseAlpha",
    )
    return alpha
}

/**
 * 合帧窗口 16ms：窗口到点取一次最新值（不是 debounce —— debounce 在持续流式下永远不
 * 输出）。与旧 `StreamCoalesceMs` 同一常量与同一理由。
 */
private const val CoalesceMs = 16L

@Composable
private fun rememberCoalescedText(raw: String): String {
    val latest by rememberUpdatedState(raw)
    var framed by remember { mutableStateOf(raw) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(CoalesceMs)
            if (framed !== latest) framed = latest
        }
    }
    return framed
}
