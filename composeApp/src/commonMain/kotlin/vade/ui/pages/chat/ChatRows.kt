package vade.ui.pages.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.DpOffset
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.app.TrackTextInputFocus
import vade.ui.app.commandKeyLabel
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
import vade.ui.ds.motion.pressScale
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
    onOpenImage: (String, ContentPart.Image) -> Unit,
    onQuote: (String) -> Unit = {},
) {
    when (item) {
        is ChatItem.Message -> MessageRow(state, item.message, onOpenImage, onQuote)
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
    onOpenImage: (String, ContentPart.Image) -> Unit,
    onQuote: (String) -> Unit = {},
) {
    when {
        message.role == ChatRole.System -> SystemMessageRow(message)
        message.role == ChatRole.User && state.editingId == message.id -> EditMessageRow(state)
        message.role == ChatRole.User -> UserMessageRow(state, message, onOpenImage, onQuote)
        message.state == MessageState.Failed -> ErrorMessageRow(state, message)
        message.isStreaming && message.bodyText.isBlank() -> ThinkingRow()
        message.isStreaming -> StreamingMessageRow(message)
        else -> AssistantMessageRow(state, message, onQuote)
    }
}

/**
 * 行形态 1 · 用户消息：右对齐气泡（正文 + 附件在上方）。
 *
 * 长按气泡 = 复制 / 引用（FR-8.29 / FR-8.30）：菜单就在气泡下方展开，不做浮层弹窗
 * （浮层要自己算避让与关闭手势，还会盖住下一条消息）。
 */
@Composable
internal fun UserMessageRow(
    state: ChatState,
    message: ChatMessage,
    onOpenImage: (String, ContentPart.Image) -> Unit,
    onQuote: (String) -> Unit = {},
) {
    val colors = VadeDesign.colors
    val position = state.queuePosition(message.id)
    val menu = remember(message.id) { MessageMenuState() }
    val interaction = remember { MutableInteractionSource() }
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
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                attachments.forEach { part ->
                    Column(Modifier.width(196.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when (part) {
                            is ContentPart.Image -> ImageAttachmentCard(
                                part, { image -> onOpenImage(message.id, image) },
                                serverThumbnail = storedImageThumbnail(state, message.id, part),
                            )
                            is ContentPart.File -> FileAttachmentCard(part)
                            is ContentPart.Text -> Unit
                        }
                        StoredImageDownloadButton(state, message.id, part)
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
            if (vade.ui.app.LocalMiuixWorkspace.current) {
                top.yukonga.miuix.kmp.basic.Card(
                    onClick = { menu.open = !menu.open },
                    modifier = Modifier.widthIn(max = ChatColumnMaxWidth * .82f)
                        .alpha(if (message.superseded) .55f else 1f),
                    colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
                        color = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary.copy(alpha = .12f),
                        contentColor = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSecondaryVariant,
                    ),
                    insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) { WorkspaceDocument(message.bodyText) }
            } else Box(
                modifier = Modifier
                    .widthIn(max = ChatColumnMaxWidth * 0.82f)
                    .alpha(if (message.superseded) 0.55f else 1f)
                    .clip(RoundedCornerShape(VadeDesign.radii.lg))
                    .background(colors.primary.copy(alpha = 0.12f))
                    .border(1.dp, colors.primary.copy(alpha = 0.18f), RoundedCornerShape(VadeDesign.radii.lg))
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        onLongClick = { menu.open = !menu.open },
                        onClickLabel = "消息操作",
                        onClick = { menu.open = !menu.open },
                    )
                    .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
            ) {
                MarkdownBlock(source = message.bodyText, color = colors.onSurface)
            }
        }
        if (menu.open) {
            MessageActionsRow(
                text = message.bodyText, menu = menu,
                onQuote = if (state.canQuote(message.id)) ({ onQuote(message.id) }) else null,
            )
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

/**
 * 行形态 2 · 助手消息：左对齐、无气泡、Markdown（旧页面唯一带富文本的地方）。
 *
 * FR-8.45 · 长消息折叠：正文超过 [LongMessageChars] 字或 [CollapsedLines] 行时先折到
 * 24 行 + 底部渐隐 + 「展开全文」；展开后同一条路径可收起。折叠的**高度**用
 * `heightIn(max)` 夹住（Markdown 是一列 `BasicText`，没有「maxLines」可以直接设），
 * 渐隐遮罩盖在被裁掉的最后一段上，告诉读者「下面还有」。
 *
 * 展开 / 收起是 200ms 的 `animateContentSize`（强 ease-out）；减少动态效果时 0ms，
 * 内容直接换高度。不做「高度插值 + 位移」双动画：位移只会让下面几行一起抖。
 *
 * 长按 = 复制 / 引用（FR-8.29 / FR-8.30）；代码块右上角另有自己的复制按钮。
 */
@Composable
internal fun AssistantMessageRow(
    state: ChatState,
    message: ChatMessage,
    onQuote: (String) -> Unit = {},
) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val reduced = rememberReducedMotion()
    val menu = remember(message.id) { MessageMenuState() }
    val interaction = remember { MutableInteractionSource() }
    val long = remember(message.bodyText) { isLongMessage(message.bodyText) }
    var expanded by remember(message.id) { mutableStateOf(false) }
    // 24 行 × 15sp × 1.55 行高 —— 与 MarkdownBlocks 的 baseSize 行高同一算式。
    val collapsedMax = with(LocalDensity.current) { (CollapsedLines * BodyLineHeightSp).sp.toDp() }
    val fill = if (message.superseded) colors.textSecondary else colors.onSurface

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (message.superseded) 0.55f else 1f),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(
                        animationSpec = tween(
                            durationMillis = if (reduced) 0 else VadeMotion.StandardMs,
                            easing = VadeMotion.Enter,
                        ),
                    )
                    .then(
                        if (long && !expanded) {
                            Modifier.heightIn(max = collapsedMax).clipToBounds()
                        } else {
                            Modifier
                        },
                    )
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        onLongClick = { menu.open = !menu.open },
                        onClickLabel = "消息操作",
                        onClick = { menu.open = !menu.open },
                    ),
            ) {
                if (LocalWorkspaceDocument.current != null) WorkspaceDocument(message.bodyText)
                else MarkdownBlock(
                    source = message.bodyText,
                    color = fill,
                    onCopyCode = { code -> clipboard.setText(AnnotatedString(code)) },
                )
            }
            if (long && !expanded) {
                // 渐隐遮罩：从透明到页面底色，宽度与消息列一致（助手行没有气泡）。
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(CollapseFadeHeight)
                        .background(
                            Brush.verticalGradient(
                                listOf(colors.background.copy(alpha = 0f), colors.background),
                            ),
                        ),
                )
            }
        }
        if (long) {
            CollapseToggle(
                expanded = expanded,
                onClick = { expanded = !expanded },
            )
        }
        if (menu.open) {
            MessageActionsRow(
                text = message.bodyText, menu = menu,
                onQuote = if (state.canQuote(message.id)) ({ onQuote(message.id) }) else null,
            )
        }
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

/** 折叠判据：超过 4000 字或 24 行（FR-8.45）。 */
internal fun isLongMessage(body: String): Boolean =
    body.length > LongMessageChars || body.count { it == '\n' } + 1 > CollapsedLines

/** 折叠阈值（字数）。 */
internal const val LongMessageChars: Int = 4000

/** 折叠阈值（行数），也是折叠态展示的行数。 */
internal const val CollapsedLines: Int = 24

/** 正文行高（15sp × 1.55，与 `MarkdownBlocks` 的 `baseSize * 1.55f` 同一算式）。 */
private const val BodyLineHeightSp: Float = 15f * 1.55f

/** 底部渐隐遮罩的高度。 */
private val CollapseFadeHeight = 56.dp

/**
 * FR-8.73: leave the animation branch when the preference changes, even mid-turn.
 * Read the returned state only in graphicsLayer so frames don't recompose the row.
 */
@Composable
internal fun rememberExpansionAngle(
    expanded: Boolean,
    durationMs: Int,
    label: String,
    reducedMotion: Boolean = rememberReducedMotion(),
): State<Float> {
    val target = if (expanded) 180f else 0f
    return if (reducedMotion) rememberUpdatedState(target)
    else animateFloatAsState(target, animationSpec = VadeMotion.tween(durationMs), label = label)
}

/** 「展开全文 / 收起」：文字 + 一枚 120ms 旋转的箭头，不做按钮底色（它不是主操作）。 */
@Composable
private fun CollapseToggle(expanded: Boolean, onClick: () -> Unit) {
    val colors = VadeDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val angle by rememberExpansionAngle(expanded, VadeMotion.FastMs, "collapseChevron")
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .pressScale(interaction)
            .padding(horizontal = VadeDesign.spacing.space8, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DsText(
            text = if (expanded) "收起" else "展开全文",
            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
            color = colors.primary,
        )
        Spacer(Modifier.width(4.dp))
        VadeIcon(
            vector = VadeIcons.ChevronDown,
            contentDescription = null,
            size = 14.dp,
            tint = colors.primary,
            modifier = Modifier.graphicsLayer { rotationZ = angle },
        )
    }
}

/**
 * 消息长按菜单的本地状态：`open` 控制展开，`copied` 驱动 1.5s 的「已复制」反馈。
 *
 * 用 `@Stable` 类而不是两个 `remember { mutableStateOf(..) }`：两个布尔在同一行里
 * 分别 remember 会在 `message.id` 变化时各自失效，语义容易漂。
 */
@Stable
private class MessageMenuState {
    var open by mutableStateOf(false)
    var copied by mutableStateOf(false)
}

/** 「已复制」反馈驻留时长（FR-8.29：1.5s）。 */
private const val CopyToastMs: Long = 1500L

/**
 * 复制 / 引用两枚动作（长按后出现在消息下方）。
 *
 * 复制走 `LocalClipboardManager`（Compose 自带，三端都有实现），成功后本行文字换成
 * 「已复制」1.5s —— 用文字而不是 toast：桌面端没有系统 toast，Web 上也不该弹窗。
 */
@Composable
private fun MessageActionsRow(
    text: String,
    menu: MessageMenuState,
    onQuote: (() -> Unit)?,
) {
    val colors = VadeDesign.colors
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(menu.copied) {
        if (menu.copied) {
            delay(CopyToastMs)
            menu.copied = false
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8)) {
        MessageMenuAction(
            vector = if (menu.copied) VadeIcons.Check else VadeIcons.Copy,
            label = if (menu.copied) "已复制" else "复制",
            tint = if (menu.copied) colors.success else colors.textSecondary,
            onClick = {
                clipboard.setText(AnnotatedString(text))
                menu.copied = true
            },
        )
        if (onQuote != null) MessageMenuAction(
            vector = VadeIcons.Quote,
            label = "引用",
            tint = colors.textSecondary,
            onClick = {
                onQuote()
                menu.open = false
            },
        )
    }
}

/** 一枚菜单动作：32dp 高、胶囊底、无 ripple、按压 0.97。 */
@Composable
private fun MessageMenuAction(
    vector: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp).workspaceFocusRing()
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(VadeDesign.colors.surfaceElevated.copy(alpha = 0.7f))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .pressScale(interaction)
            .padding(horizontal = VadeDesign.spacing.space12, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(vector = vector, contentDescription = null, size = 14.dp, tint = tint)
        Spacer(Modifier.width(VadeDesign.spacing.space4))
        DsText(
            text = label,
            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.Medium),
            color = tint,
        )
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
    // D94: a new failure opens once. Further detail updates respect the reader's choice.
    var opened by remember(call.id, call.isError) { mutableStateOf(call.isError) }
    val collapsible = toolCardCollapsible(call)
    val expanded = !collapsible || opened
    val chevron by rememberExpansionAngle(expanded, VadeMotion.StandardMs, "toolChevron")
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
    val recorded = state.approvalOutcome(call.id)
    // FR-8.53 · 倒计时读**服务端**的 expires_at；夹具 / 回放卡片没有这个字段，就起一个
    // 本地 60s 窗口（只影响显示，不写任何状态、不发任何帧）。
    val localDeadline = remember(call.id) { state.nowMs() + ApprovalWindowMs }
    val expiresAt = state.approvalDeadlineMs(call.id) ?: localDeadline
    var now by remember(call.id) { mutableStateOf(state.nowMs()) }
    LaunchedEffect(call.id, recorded, expiresAt) {
        if (recorded != ApprovalOutcome.Pending) return@LaunchedEffect
        while (true) {
            now = state.nowMs()
            if (now >= expiresAt) {
                state.forgetExpiredReview(call.id)
                break
            }
            delay(ApprovalTickMs)
        }
    }
    val remaining = (expiresAt - now).coerceAtLeast(0L)
    // 到点 = 超时（与 `ChatState.approvalOutcome` 的 fail-closed 读时投影同一条真相）：
    // 真源卡片本来就会读成 TimedOut；本地窗口到点时这里补上同一个显示结论。
    val outcome = if (recorded == ApprovalOutcome.Pending && remaining == 0L) {
        ApprovalOutcome.TimedOut
    } else {
        recorded
    }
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
    val miuix = vade.ui.app.LocalMiuixWorkspace.current
    ApprovalFrame(miuix, outcome, animatedColor) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (miuix) {
                VadeIcon(VadeIcons.Pending, null, size = 18.dp, tint = colors.onSurface)
                Spacer(Modifier.width(6.dp))
            }
            DsText(
                text = if (miuix) "操作审批" else "需要批准",
                style = (if (miuix) VadeDesign.typography.body else VadeDesign.typography.caption)
                    .copy(fontWeight = FontWeight.SemiBold),
                color = if (miuix) colors.onSurface else animatedColor,
            )
            Spacer(Modifier.width(8.dp))
            RiskBadge(call.risk)
            Spacer(Modifier.weight(1f))
            if (outcome == ApprovalOutcome.Pending) {
                if (miuix) {
                    ApprovalCountdownBar(remainingMs = remaining, totalMs = ApprovalWindowMs, circular = true)
                    Spacer(Modifier.width(6.dp))
                }
                DsText(
                    text = approvalCountdownLabel(remaining),
                    style = VadeDesign.typography.micro,
                    color = if (remaining <= ApprovalWarnMs) colors.warning else colors.textSecondary,
                    maxLines = 1,
                )
                if (!miuix) {
                    Spacer(Modifier.width(VadeDesign.spacing.space8))
                    DsText(text = call.name, style = VadeDesign.typography.micro,
                        color = colors.textSecondary, maxLines = 1)
                }
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    DsText(
                        text = if (outcome != ApprovalOutcome.TimedOut) outcome.label
                        else if (state.isRealSource && state.approvalDecidedLabel(call.id) == null)
                            "已过期，等待服务端确认" else "已自动拒绝",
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
        if (!miuix && outcome == ApprovalOutcome.Pending) {
            ApprovalCountdownBar(remainingMs = remaining, totalMs = ApprovalWindowMs)
        }
        Column(
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(if (miuix) 12.dp else VadeDesign.radii.sm))
                .background(if (miuix) MiuixTheme.colorScheme.surface else colors.background)
                .padding(if (miuix) 12.dp else VadeDesign.spacing.space8),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (miuix) DsText(text = call.name, style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface)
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
            val review = state.approvalReview(call.id)
            val canDecide = state.canDecideApproval(call.id)
            if (review != null) {
                DsText(
                    text = "请求工具：" + review.tool + "\n风险：" + review.risk +
                        "\n截止（UTC）：" + review.deadlineUtc + "\n完整参数：" + review.args,
                    style = VadeDesign.typography.micro,
                    color = colors.onSurface,
                )
            }
            if (!canDecide && state.isRealSource) {
                DsText(
                    text = if (state.approvalInFlight(call.id)) "已提交，等待服务端确认"
                    else "当前连接不能审批，请在已授权的设备上查看完整请求。",
                    style = VadeDesign.typography.micro,
                    color = colors.textSecondary,
                )
            }
            if (miuix) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val expanded = state.approvalDetailOpen(call.id)
                    top.yukonga.miuix.kmp.basic.Button(
                        onClick = { state.toggleApprovalDetail(call.id) },
                        colors = ButtonDefaults.buttonColors(color = Color.Transparent),
                        minHeight = 44.dp, minWidth = 44.dp, insideMargin = PaddingValues(horizontal = 4.dp),
                    ) {
                        DsText(if (expanded) "收起" else "详情", style = VadeDesign.typography.caption,
                            color = colors.textSecondary)
                        VadeIcon(VadeIcons.ChevronDown, if (expanded) "收起详情" else "展开详情",
                            modifier = Modifier.graphicsLayer { rotationZ = if (expanded) 180f else 0f },
                            size = 16.dp, tint = colors.textSecondary)
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.widthIn(max = 200.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(text = "拒绝", enabled = canDecide, modifier = Modifier.weight(1f),
                            minHeight = 44.dp, insideMargin = PaddingValues(4.dp), cornerRadius = 14.dp,
                            textStyle = MiuixTheme.textStyles.body2,
                            onClick = { state.denyCall(call.id, review) })
                        TextButton(text = "允许一次", enabled = canDecide, modifier = Modifier.weight(1f),
                            minHeight = 44.dp, insideMargin = PaddingValues(4.dp), cornerRadius = 14.dp,
                            textStyle = MiuixTheme.textStyles.body2,
                            colors = ButtonDefaults.textButtonColors(color = colors.primary, textColor = colors.onPrimary),
                            onClick = { state.approveCall(call.id, review) })
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ChatIconAction(
                        vector = VadeIcons.Check,
                        contentDescription = "允许 ${call.name}",
                        onClick = { state.approveCall(call.id, review) },
                        enabled = canDecide,
                        tint = colors.success,
                        iconSize = 18.dp,
                    )
                    ChatIconAction(
                        vector = VadeIcons.Close,
                        contentDescription = "拒绝 ${call.name}",
                        onClick = { state.denyCall(call.id, review) },
                        enabled = canDecide,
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
private fun ApprovalFrame(
    miuix: Boolean, outcome: ApprovalOutcome, status: Color, content: @Composable ColumnScope.() -> Unit,
) {
    val base = Modifier.fillMaxWidth().alpha(if (outcome == ApprovalOutcome.TimedOut) .55f else 1f)
    if (miuix) {
        val palette = MiuixTheme.colorScheme
        val dark = palette.background.luminance() < .5f
        val radius = 20.dp
        Card(
            modifier = base.padding(horizontal = 6.dp, vertical = 10.dp)
                .dropShadow(RoundedCornerShape(radius), Shadow(
                    radius = 14.dp, offset = DpOffset(0.dp, 3.dp),
                    color = Color.Black.copy(alpha = if (dark) .42f else .13f),
                )),
            cornerRadius = radius, insideMargin = PaddingValues(14.dp),
            colors = CardDefaults.defaultColors(
                color = if (dark) palette.surfaceContainerHighest else palette.background,
                contentColor = palette.onBackground),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
        return
    }
    val shape = RoundedCornerShape(VadeDesign.radii.md)
    val colors = VadeDesign.colors
    Row(base.height(IntrinsicSize.Min).clip(shape).background(colors.surface).border(1.dp, colors.divider, shape)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(status))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** 审批窗口 60s（FR-8.53）：夹具卡片的本地窗口，也是进度条的分母。 */
private const val ApprovalWindowMs: Long = 60_000L

/** 剩余不足 10s 时进度条转 warning。 */
private const val ApprovalWarnMs: Long = 10_000L

/** 倒计时读数刷新间隔（只影响读数，不驱动任何状态迁移）。 */
private const val ApprovalTickMs: Long = 250L

/** 「剩余 Ns」——向上取整，最后一秒显示 1s 而不是 0s。 */
internal fun approvalCountdownLabel(remainingMs: Long): String {
    val seconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
    return "剩余 ${seconds}s"
}

/**
 * 审批倒计时进度条：一条 3dp 的底槽 + 按时长收缩的实心条。
 *
 * 条宽从 1 线性收到 0（`LinearEasing`，250ms 追上 250ms 的读数）——倒计时不是「缓动」，
 * 它必须匀速，否则用户读到的剩余时间与条长不一致。颜色在剩余 10s 时转 warning
 * （200ms 标准过渡，与卡片状态色同一条曲线）。reduced-motion 下不做宽度插值，
 * 直接跳到下一次读数（颜色仍切换：**颜色不是运动**）。
 */
@Composable
private fun ApprovalCountdownBar(remainingMs: Long, totalMs: Long, circular: Boolean = false) {
    val colors = VadeDesign.colors
    val reduced = rememberReducedMotion()
    val warning = remainingMs <= ApprovalWarnMs
    val fraction = (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(
            durationMillis = if (reduced) 0 else ApprovalTickMs.toInt(),
            easing = LinearEasing,
        ),
        label = "approvalCountdown",
    )
    val barColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (warning) colors.warning else colors.primary,
        animationSpec = tween(VadeMotion.StandardMs, easing = VadeMotion.Enter),
        label = "approvalCountdownColor",
    )
    if (circular) {
        CircularProgressIndicator(progress = { animatedFraction }, size = 14.dp, strokeWidth = 2.dp,
            colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = barColor))
        return
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(colors.divider),
    ) {
        Box(
            Modifier
                .fillMaxWidth(animatedFraction)
                .height(3.dp)
                .background(barColor),
        )
    }
}

@Composable
private fun RiskBadge(risk: String) {
    val color = when (risk) {
        "high" -> VadeDesign.colors.danger
        "medium" -> VadeDesign.colors.warning
        else -> VadeDesign.colors.textSecondary
    }
    val miuix = vade.ui.app.LocalMiuixWorkspace.current
    val label = if (miuix) when (risk) {
        "high" -> "高风险"
        "medium" -> "中风险"
        "low" -> "低风险"
        else -> "risk=$risk"
    } else "risk=$risk"
    // Give small risk labels enough contrast on the elevated card in either palette.
    val ink = if (miuix && risk == "high") {
        val dark = MiuixTheme.colorScheme.background.luminance() < .5f
        androidx.compose.ui.graphics.lerp(color, if (dark) Color.White else Color.Black, if (dark) .42f else .27f)
    } else color
    ChatPill(text = label, color = ink)
}

// --- 内联编辑（旧页面的 InlineEditCard；不在 14 形态里但行为必须保住） ------------

@Composable
internal fun EditMessageRow(state: ChatState) {
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    TrackTextInputFocus(inputFocused)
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
                .onFocusChanged { inputFocused = it.isFocused }
                .focusRequester(focusRequester),
        )
        ComposerBudgetHint(state.editBudget)
        Row(verticalAlignment = Alignment.CenterVertically) {
            DsText(
                text = "${commandKeyLabel()}/Ctrl+Enter 重发 · Esc 取消",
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
