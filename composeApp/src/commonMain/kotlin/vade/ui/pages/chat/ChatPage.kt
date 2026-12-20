package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt
import vade.ui.chat.ChatItem
import vade.ui.ds.motion.rememberReducedMotion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.app.BackLayer
import vade.ui.chat.ChatState
import vade.ui.chat.FollowThreshold
import vade.ui.chat.isApprovalCard
import vade.ui.chat.rememberChatViewport
import vade.ui.ds.tokens.VadeDesign

/**
 * 聊天页容器（第 3B 棒）。
 *
 * 与旧 `ChatThread` 的结构逐条对应，但只碰设计系统：
 *  - 消息列是 `verticalScroll(reverseScrolling = true)`：offset 0 = 内容末端，最新一行从
 *    **第一帧**起就在屏上（不依赖后续帧的「滚到底」effect）；
 *  - composer 是**独立浮层**：贴底、左右 16/24dp、距底 16dp，消息列尾部按它的实测高度
 *    + 24dp 让位；
 *  - 跟随滚动的决策与胶囊在 [ScrollAnchor]；本文件只把读点接起来；
 *  - 预览（图片）与问答卡是本页层叠的最后一层，不遮宿主的顶栏（顶栏是兄弟层）。
 *
 * 状态全部复用 `ChatState`：本页不持有消息、队列、草稿或上传进度，只投影。
 *
 * @param animate false = 冻结流式/上传 ticker（截图与测试取确定性帧）；内容仍然是真的。
 * @param connected 会话连接可用性：false 时 composer 整体禁用（「未连接」）。
 * @param advancedContent composer 高级参数面板的页面级内容（模型 chip 等）；null 用内置提示。
 */
@Composable
fun ChatPage(
    state: ChatState,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    connected: Boolean = true,
    advancedContent: (@Composable () -> Unit)? = null,
    externalRuntime: Boolean = false,
) {
    val colors = VadeDesign.colors
    val density = LocalDensity.current
    val nearBottomPx = with(density) { FollowThreshold.roundToPx() }
    val viewport = rememberChatViewport(state.sessionId, nearBottomPx, state)

    // Reference immutable Core ids; group folding makes a raw list index insufficient.
    val rowOffsets = remember(state) { mutableMapOf<String, Int>() }
    var highlighted by remember(state) { mutableStateOf<String?>(null) }
    var scrollJob by remember(state) { mutableStateOf<Job?>(null) }
    val reduced = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val jump: (String) -> Unit = { sourceId ->
        val row = state.items.getOrNull(state.quoteTargetIndex(sourceId)) as? ChatItem.Message
        val target = row?.message?.id
        val top = target?.let(rowOffsets::get)
        if (target != null && top != null) {
            scrollJob?.cancel()
            scrollJob = scope.launch {
                highlighted = target
                try {
                    val offset = quoteScrollOffset(viewport.scroll.maxValue, top)
                    if (reduced) viewport.scroll.scrollTo(offset) else viewport.scroll.animateScrollTo(offset)
                    delay(1500)
                } finally {
                    if (highlighted == target) highlighted = null
                }
            }
        }
    }
    DisposableEffect(state) { onDispose { scrollJob?.cancel() } }

    if (!externalRuntime) ChatRuntime(state, animate)
    val box = rememberWorkspaceOutbox(state)

    ChatFollowScrollEffects(viewport = viewport, state = state, animate = animate)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && state.preview != null) {
                    state.closePreview()
                    true
                } else {
                    false
                }
            },
    ) {
        val gutter = if (maxWidth >= 600.dp) VadeDesign.spacing.space24 else VadeDesign.spacing.space16
        val columnMax = ChatColumnMaxWidth

        // 消息列：整页高、反向滚动。它是页面里唯一的滚动容器。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(viewport.scroll, reverseScrolling = true)
                .padding(start = gutter, end = gutter, top = VadeDesign.spacing.space16),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = columnMax)
                    .fillMaxWidth()
                    .onSizeChanged { viewport.messagesHeightPx = it.height },
                verticalArrangement = Arrangement.spacedBy(ChatRowGap),
            ) {
                ChatPhaseRow(state)
                if (box != null && state.textResynced) {
                    ChatPill(text = "内容可能不完整，已重新同步", color = colors.textSecondary)
                }
                // FR-8.52 · 连续工具卡先在**渲染层**折成组（`items` 一行不动）。
                val nodes = buildChatRowNodes(state.items) { call ->
                    isApprovalCard(call, state.approvalOutcome(call.id))
                }
                nodes.forEach { node ->
                    key(node.key) {
                        when (node) {
                            is ChatRowNode.Item -> {
                                val message = (node.item as? ChatItem.Message)?.message
                                if (message == null) {
                                    ChatItemRow(state = state, item = node.item, onOpenImage = state::openMessagePreview)
                                } else {
                                    val id = message.id
                                    DisposableEffect(id) { onDispose { rowOffsets.remove(id) } }
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .onGloballyPositioned { rowOffsets[id] = it.positionInParent().y.roundToInt() }
                                            .then(if (highlighted == id) Modifier.background(
                                                colors.primary.copy(alpha = .14f), RoundedCornerShape(12.dp),
                                            ) else Modifier),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        message.quote?.let { quote ->
                                            val available = state.quoteTargetIndex(quote.messageId) >= 0
                                            Column(
                                                Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                                    .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
                                                    .workspaceFocusRing()
                                                    .clickable(enabled = available, role = Role.Button,
                                                        onClickLabel = "回到原消息") { jump(quote.messageId) }
                                                    .padding(12.dp),
                                            ) {
                                                DsText(
                                                    quoteLabel(quote.changed, available),
                                                    style = VadeDesign.typography.caption, color = colors.primary,
                                                )
                                                // Never parse quoted Markdown, links or tags as live controls.
                                                DsText(quote.text, color = colors.onSurface, maxLines = 5,
                                                    overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                        ChatItemRow(
                                            state = state, item = node.item, onOpenImage = state::openMessagePreview,
                                            onQuote = { state.quote(id) },
                                        )
                                    }
                                }
                            }

                            is ChatRowNode.ToolGroup -> ToolGroupRow(state = state, group = node)
                        }
                    }
                }
                if (box != null) WorkspacePendingRows(state, box)
                state.lastNotice?.let { notice ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        ChatPill(text = notice, color = colors.textSecondary)
                    }
                }
                if (connected) DesktopSpeechHint(state, viewport)
                ChatComposerTailSpacer(viewport)
            }
        }

        // composer 浮层：高度在 padding 外侧量（含 16dp 底距），列表尾部才让得干净。
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { viewport.composerHeightPx = it.height }
                .imePadding()
                .padding(
                    start = gutter,
                    end = gutter,
                    bottom = VadeDesign.spacing.space16,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CompositionLocalProvider(LocalChatOutbox provides box) {
                ChatComposer(
                    state = state,
                    enabled = connected,
                    advancedContent = advancedContent,
                    modifier = Modifier.widthIn(max = columnMax),
                )
            }
        }

        ChatNewContentCapsule(viewport = viewport, follower = viewport.follower)

        // 图片查看：页面级覆盖层（不是平台窗口）。
        state.preview?.let { image ->
            // Bind the overlay to the exact row the user opened, not whichever
            // of several messages happened to reuse this stored blob.
            val thumbnail = state.previewOriginMessageId?.let { storedImageThumbnail(state, it, image) }
            ChatImagePreview(image = image, onClose = state::closePreview, serverThumbnail = thumbnail)
        }

        // 问答卡：本页层叠的最后一层（预览之上）。
        AskUserCardHost(state)

        // 返回栈（第 4A 棒接缝）：两处页面级覆盖层各自登记一层，系统返回 / 根节点 Esc
        // 先关它们，再退会话 —— 组合序 = 栈序，后组成的在栈顶。
        PreviewBackLayer(state)
        AskUserBackLayer(state)
    }
}

/**
 * 图片预览的返回层：预览开着时接管返回（关预览而不是退出会话）。
 * 预览是页面级覆盖层（不是平台窗口），所以它的返回也必须落在同一只返回栈上。
 */
@Composable
private fun PreviewBackLayer(state: ChatState) {
    BackLayer(enabled = state.preview != null, onBack = state::closePreview)
}

/**
 * 问答卡的返回层：栈顶（本节最后组成）。Esc / 系统返回先取消在屏上的那张卡，
 * 会话本身不动 —— 这正是旧 `ChatThread` 的 `AskUserBackLayer` 口径。
 */
@Composable
private fun AskUserBackLayer(state: ChatState) {
    BackLayer(
        enabled = state.currentInput != null,
        onBack = { state.currentInput?.let { input -> state.cancelInput(input.inputId) } },
    )
}

// --- ticker / 上传跑批 ---------------------------------------------------------

/**
 * 流式 ticker：键是 `ChatState.streamingTickerKey`（派生标量）—— 每条 delta 写 `items`
 * 只让派生记录失效，布尔不翻转就不重启协程、不重组页面。
 */
/** Chat effects survive dock remounts when a platform root owns this one composition. */
@Composable
internal fun ChatRuntime(state: ChatState, animate: Boolean = true) = key(state) {
    ChatStreamTicker(state, animate)
    if (!vade.ui.app.LocalMiuixWorkspace.current) {
        ChatUploadTicker(state, animate)
        ChatUploadRunner(state, animate)
    }

    LaunchedEffect(state) {
        if (!state.isRealSource) return@LaunchedEffect
        launch { state.collectLiveEvents() }
        state.loadHistory()
    }
}

@Composable
private fun ChatStreamTicker(state: ChatState, animate: Boolean) {
    val streaming = state.streamingTickerKey
    LaunchedEffect(animate, streaming) {
        if (!animate || !streaming) return@LaunchedEffect
        while (state.isStreaming) {
            delay(45)
            if (!state.tick(chunk = 5)) break
        }
    }
}

/** 演示路径的上传进度 ticker（键 = 芯片数量，进度写入不让整页失效）。 */
@Composable
private fun ChatUploadTicker(state: ChatState, animate: Boolean) {
    val chips = state.uploadTickerKey
    LaunchedEffect(animate, chips) {
        if (!animate) return@LaunchedEffect
        while (state.tickUploads()) delay(160)
    }
}

/**
 * 真上传通道的跑批：每个「上传中」芯片恰好一个 job（`runUpload`）；芯片消失即回收。
 * 与旧 `ComposerOverlay` 的 `snapshotFlow` 同一条逻辑，只是读的是枚举名而不是皮肤类型。
 */
@Composable
private fun ChatUploadRunner(state: ChatState, animate: Boolean) {
    val scope = rememberCoroutineScope()
    val jobs = remember { mutableMapOf<String, Job>() }
    LaunchedEffect(state, animate) {
        if (!animate) return@LaunchedEffect
        snapshotFlow { state.staged.map { it.uploadId to it.attachment.state.name } }
            .collect { chips ->
                chips.forEach { (id, name) ->
                    if (id != null && name == "Uploading" && jobs[id]?.isActive != true) {
                        jobs[id] = scope.launch { state.runUpload(id) }
                    }
                }
                val live = chips.mapNotNull { it.first }.toSet()
                jobs.keys.toList().forEach { id -> if (id !in live) jobs.remove(id)?.cancel() }
            }
    }
}

/** Reverse scroll: zero is newest; place the original at the top, below the gutter. */
internal fun quoteScrollOffset(maxValue: Int, rowTop: Int): Int =
    maxValue - rowTop.coerceIn(0, maxValue)

internal fun quoteLabel(changed: Boolean, available: Boolean): String = buildString {
    append("引用")
    if (changed) append(" · 原消息已变更")
    append(if (available) " · 回到原消息" else " · 原消息不在当前记录中")
}

@Composable
private fun WorkspacePendingRows(chat: ChatState, box: WorkspaceTextOutbox) {
    val colors = VadeDesign.colors
    box.rows.forEachIndexed { index, row ->
        // A snapshot or a late event can win the race with an in-flight RPC.
        if (!chat.hasAcceptedText(row.id)) key(row.id) {
            var confirm by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().background(colors.primary.copy(alpha = .07f), RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp)) {
                SelectionContainer { DsText(row.text) }
                DsText("待发 ${index + 1} · ${row.status.label}", style = VadeDesign.typography.caption,
                    color = colors.textSecondary)
                if (row.status != TextStatus.Sending) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (box.canRetry(chat, row)) DsText("按原编号继续",
                            Modifier.clickable(role = Role.Button) { box.retry(chat, row) }.padding(vertical = 10.dp),
                            color = colors.primary, style = VadeDesign.typography.caption)
                        DsText(if (confirm) "确认移除本机待发" else "移除待发",
                            Modifier.clickable(role = Role.Button) {
                                if (confirm) box.remove(row) else confirm = true
                            }.padding(vertical = 10.dp),
                            color = colors.textSecondary, style = VadeDesign.typography.caption)
                        if (confirm) DsText("取消", Modifier.clickable(role = Role.Button) { confirm = false }
                            .padding(vertical = 10.dp), style = VadeDesign.typography.caption)
                    }
                    if (confirm) DsText("此操作不会撤回 Core 已收到的消息。", color = colors.textSecondary,
                        style = VadeDesign.typography.caption)
                }
            }
        }
    }
}
