package vade.android.features.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import android.widget.Toast
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.*
import vade.android.design.components.stackMetadata
import vade.android.design.tokens.VadeDesign
import vade.android.features.sessions.SessionStatePanel
import vade.android.integration.VadeConnection
import vade.ui.chat.*
import vade.ui.icon.VadeIcons
import vade.ui.navigation.GuardInboundRoute
import vade.ui.pages.real.RealChatTurnGateway
import vade.ui.pages.sessions.FailureKind
import vade.ui.platform.Preferences

@Composable
fun AndroidChat(
    sessionId: String, connection: VadeConnection, sessionIsCurrent: () -> Boolean,
    modifier: Modifier = Modifier, onOpenAgents: (() -> Unit)? = null,
) {
    val source = connection.sources?.session
    if (source == null) {
        SessionStatePanel("连接后可查看会话", "会话记录仍保存在服务端。", modifier = modifier)
        return
    }
    val drafts = connection.drafts
    var prepared by remember(sessionId, drafts) { mutableStateOf(false) }
    LaunchedEffect(sessionId, drafts) { prepared = drafts.prepare(sessionId) }
    GuardInboundRoute { !prepared }
    if (!prepared) {
        SessionStatePanel("正在打开会话", "正在读取本机草稿。", modifier = modifier)
        return
    }
    key(sessionId, source, drafts) {
        val turns = remember { RealChatTurnGateway(source) }
        val history = remember { HistoryPresentation(turns.transcript()) }
        val chat = remember {
            ChatState(
                sessionId = sessionId,
                turns = turns,
                transcript = history,
                drafts = drafts.store,
                uploader = connection.uploader ?: AttachmentUploader { _, _, _ ->
                    throw UploadFailedException("当前连接无法上传附件")
                },
                wireDispatcher = Dispatchers.Main.immediate,
            )
        }
        val outbox = remember { connection.conversations.outbox(sessionId) }
        val workspace = connection.workspace
        LaunchedEffect(chat) {
            snapshotFlow {
                if (chat.phase == ChatPhase.Ready && !chat.streamingTickerKey) chat.items.toList() else null
            }.collect { items ->
                if (items != null) workspace.index.index(sessionId, items)
                else if (chat.phase == ChatPhase.Failed) workspace.index.forget(sessionId)
            }
        }
        LaunchedEffect(chat) { connection.conversations.mark(sessionId, false) }
        GuardInboundRoute { chat.blocksIncomingRoute || outbox.draining || outbox.entries.isNotEmpty() }
        DisposableEffect(chat) {
            onDispose {
                chat.staged.mapNotNull { it.pending }.forEach(connection.attachments::release)
                chat.flushDraft()
                chat.dispose()
            }
        }
        // Reattach first. Never flush into a different pairing or a different conversation.
        // A fresh snapshot is also the receipt for any ambiguous send it positively identifies.
        LaunchedEffect(chat, connection.connected) {
            if (!connection.connected) return@LaunchedEffect
            launch { history.frames.collect(chat) }
            chat.loadHistory()
            snapshotFlow {
                if (chat.allowsChanges && chat.phase == ChatPhase.Ready && chat.quoteCheckNotice == null &&
                    !outbox.draining) outbox.entries.firstOrNull() else null
            }.collect { next ->
                if (next == null) return@collect
                val current = { connection.connected && connection.sources?.session === source &&
                    chat.allowsChanges && chat.phase == ChatPhase.Ready && chat.quoteCheckNotice == null }
                if (!current()) return@collect
                outbox.reconcile(chat::hasAcceptedText)
                outbox.drain(current, chat::hasAcceptedText) { row ->
                    chat.submitPendingText(row.clientId, row.text)
                }
            }
        }
        AttachmentDestination(connection, source, chat, sessionIsCurrent) {
            ChatSurface(chat, history, connection, modifier, outbox, onOpenAgents)
        }
    }
}

internal suspend fun <T> attempt(block: suspend () -> T): T? = try {
    block()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    null
}

@Composable
internal fun preference(name: String, fallback: Boolean) = remember(name) {
    Preferences.read("android.$name").let { when (it) { "on" -> true; "off" -> false; else -> fallback } }
}

@Composable
private fun ChatSurface(
    chat: ChatState, history: HistoryPresentation, connection: VadeConnection, modifier: Modifier,
    outbox: TextOutbox, onOpenAgents: (() -> Unit)?,
) {
    val t = VadeDesign.tokens
    val gap = t.spacing
    val list = rememberLazyListState()
    val context = LocalContext.current
    val workspace = connection.workspace
    var highlighted by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val auto = preference("AutoFollowStream", true)
    val collapse = preference("CollapseToolOutput", true)
    val density = LocalDensity.current
    var inset by remember { mutableStateOf(t.metrics.touchTargetMin * 2 + gap.space24) }
    val followDistance = with(density) { (gap.space48 + gap.space32).roundToPx() }
    val away by remember(auto, followDistance) {
        derivedStateOf {
            if (!auto) list.canScrollForward
            else list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset >= followDistance
        }
    }
    val rows by remember(chat) { history.frames.render({ chat.items.toList() }, ::transcriptRows) }
    var finding by remember { mutableStateOf(false) }
    val actions = ConversationActions(outbox, { finding = true }, onOpenAgents)
    val pending = outbox.entries.isNotEmpty()
    val ready = connection.connected && chat.phase == ChatPhase.Ready && chat.allowsChanges
    var unseen by remember { mutableStateOf(false) }
    val input = chat.currentInput.takeIf { chat.allowsChanges }
    var answering by remember(input?.inputId) { mutableStateOf(input != null) }

    fun jump() {
        scope.launch {
            withFrameNanos { }
            list.scrollToItem(if (auto) 0 else rows.size + if (outbox.entries.isEmpty()) 0 else 1)
        }
    }
    suspend fun reveal(key: String) {
        val at = rows.indexOfFirst { it.key == key }
        if (at < 0) {
            Toast.makeText(context, "该条消息不在当前会话快照中，可能已修改或删除。", Toast.LENGTH_LONG).show()
            return
        }
        list.scrollToItem(if (!auto) rows.lastIndex - at else at + if (pending) 1 else 0)
        highlighted = key
    }
    LaunchedEffect(highlighted) {
        if (highlighted != null) {
            delay(1_500)
            highlighted = null
        }
    }
    val match = workspace.match?.takeIf { it.sessionId == chat.sessionId }
    LaunchedEffect(chat.phase, match) {
        if (chat.phase != ChatPhase.Ready) return@LaunchedEffect
        if (match != null) {
            val originalKey = "m:${match.messageId}"
            // A changed message may retain its row key while the true server id advances.
            val direct = rows.filterIsInstance<TranscriptRow.Bubble>().firstOrNull {
                it.key == originalKey || (match.messageId != null && it.message.quoteSource?.messageId == match.messageId)
            }
            val target = direct?.key ?: findMessages(rows, workspace.search.query).firstOrNull()?.key ?: originalKey
            reveal(target)
            workspace.match = null
        } else if (!auto && !workspace.returnToSearch && rows.isNotEmpty()) list.scrollToItem(rows.size)
    }
    // Reverse layout anchors the latest message at the composer by construction. Do not send
    // repeated scroll commands on stream deltas: they'd fight a drag or snap a reader back.
    LaunchedEffect(away) {
        if (!away) unseen = false
        else snapshotFlow { chat.items.lastOrNull() }.drop(1).collect {
            if (it != null) unseen = true
        }
    }
    VadeBackdropHost(
        backdrop = rememberVadeBackdrop(),
        modifier = modifier.fillMaxSize().imePadding(),
        background = {
            val panel = Modifier.padding(bottom = inset)
            when {
                chat.phase == ChatPhase.Loading -> SessionStatePanel(
                    if (connection.connected) "正在读取会话" else "正在等待连接", "",
                    modifier = panel, icon = VadeIcons.Waiting,
                )
                chat.phase == ChatPhase.Failed -> {
                    val failure = history.failure
                    val missing = failure?.kind == FailureKind.Unsupported
                    SessionStatePanel(
                        if (missing) "当前服务不支持读取会话" else "无法读取会话",
                        if (missing) "请联系服务管理员确认版本。" else chat.loadError.orEmpty(),
                        if (connection.connected && failure?.retryable != false) "重新加载" else null,
                        { scope.launch { chat.retryHistory() } }, panel,
                        if (missing) VadeIcons.Pending else VadeIcons.Failed,
                    )
                }
                rows.isEmpty() && !pending -> SessionStatePanel("从一个问题开始", "在下方输入消息，或添加附件。",
                    modifier = panel, icon = VadeIcons.Compose)
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(), state = list, reverseLayout = auto,
                    verticalArrangement = Arrangement.spacedBy(gap.space16, Alignment.Top),
                    contentPadding = PaddingValues(
                        start = gap.space16, end = gap.space16, top = gap.space16, bottom = inset + gap.space12,
                    ),
                ) {
                    if (auto && pending) item("outbox") { PendingTexts(outbox, ready) }
                    items(if (auto) rows else rows.asReversed(), key = { it.key },
                        contentType = { if (it is TranscriptRow.Bubble) it.message.role else "tools" }) { row ->
                        when (row) {
                            is TranscriptRow.Bubble -> Box(
                                if (highlighted == row.key) Modifier.background(t.colors.accent.copy(alpha = .11f)) else Modifier,
                            ) {
                                MessageRow(chat, row.message, ready, !pending && !outbox.draining) { sourceId ->
                                    val item = chat.items.getOrNull(chat.quoteTargetIndex(sourceId))
                                    val target = (item as? ChatItem.Message)?.message?.id
                                    if (target == null) Toast.makeText(context, "原消息不在当前记录中", Toast.LENGTH_SHORT).show()
                                    else scope.launch { reveal("m:$target") }
                                }
                            }
                            is TranscriptRow.Tools -> ToolGroup(chat, row.calls, collapse, ready && connection.canApproveSession(chat.sessionId))
                        }
                    }
                    if (!auto && pending) item("outbox") { PendingTexts(outbox, ready) }
                    if (!auto) item(key = "end") { Spacer(Modifier.height(gap.space4)) }
                }
            }
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            StreamAnnouncement(chat)
            // Reserve transcript space even when the keyboard, staged files and queue are all visible.
            val limit = t.composerLimit(maxHeight, with(density) { t.typography.body.lineHeight.toDp() })
            val shortLabel = t.metrics.stackMetadata(maxWidth, density.fontScale)
            val roomForJump = maxHeight >= maxOf(inset, limit) + t.metrics.touchTargetMin + gap.space4
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (away && rows.isNotEmpty() && roomForJump) {
                    VadeLiquidButton(onClick = ::jump) {
                        Icon(VadeIcons.ChevronDown, null, Modifier.size(t.metrics.iconMd), tint = t.colors.textPrimary)
                        Text(if (unseen) "有新内容" else "回到最新", color = t.colors.textPrimary, style = t.typography.caption)
                    }
                }
                Column(Modifier.widthIn(max = t.metrics.navMaxWidth * 2).fillMaxWidth()
                    .onSizeChanged { inset = with(density) { it.height.toDp() } }
                    .heightIn(max = limit).padding(horizontal = gap.space12, vertical = gap.space8)) {
                    ChatComposer(
                        chat, connection, ready, Modifier.fillMaxWidth(),
                        answer = if (input != null && !answering) ({
                            VadeLiquidButton(onClick = { answering = true }, primary = true) {
                                Icon(VadeIcons.Pending, if (shortLabel) "继续回答" else null,
                                    Modifier.size(t.metrics.iconMd), tint = t.colors.onAccent)
                                if (!shortLabel) Text("继续回答", color = t.colors.onAccent, style = t.typography.body)
                            }
                        }) else null,
                        onSent = ::jump, actions = actions,
                    )
                }
            }
        }
    }
    if (finding) FindInConversation(rows, { finding = false }) { target ->
        finding = false
        scope.launch { reveal(target) }
    }
    input?.let {
        key(it.inputId) {
            InputRequest(chat, it, ready, answering) { answering = false }
        }
    }
}


/** A separate, labelled node: never mark the message or every incoming token as live. */
@Composable
private fun StreamAnnouncement(chat: ChatState) {
    var label by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(chat) {
        val ticker = StreamTicker()
        snapshotFlow {
            (chat.items.lastOrNull { it is ChatItem.Message && it.message.role == ChatRole.Assistant }
                as? ChatItem.Message)?.message
        }.collect { message ->
            if (message != null) ticker.observe(message, android.os.SystemClock.elapsedRealtime())?.let { label = it }
        }
    }
    val announcement = label.orEmpty()
    Spacer(Modifier.size(VadeDesign.tokens.metrics.strokeHairline).clearAndSetSemantics {
        liveRegion = LiveRegionMode.Polite
        if (announcement.isNotEmpty()) contentDescription = announcement
    })
}
