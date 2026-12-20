package vade.ui.pages.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.app.LocalComposerImeGuard
import vade.ui.app.LocalRequestComposerFocus
import vade.ui.app.TrackTextInputFocus
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatMessage
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.chat.MessageState

/** Real chat state, intentionally plain and text-only: no tools, image reads or approval decisions. */
@Composable
internal fun MiuixWorkspaceChat(state: ChatState, connected: Boolean, modifier: Modifier = Modifier) {
    ChatRuntime(state)
    val outbox = rememberWorkspaceOutbox(state)
    val coroutine = rememberCoroutineScope()
    val list = rememberLazyListState()
    val rows = state.items.filterIsInstance<ChatItem.Message>()
    val pending = outbox?.rows.orEmpty()
    val total = rows.size + pending.size
    val nearEnd = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let {
        it >= list.layoutInfo.totalItemsCount - 2
    } ?: true
    LaunchedEffect(state, total, state.isStreaming) {
        if (total > 0 && nearEnd) list.scrollToItem(total - 1)
    }
    val colors = MiuixTheme.colorScheme
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 744.dp).fillMaxSize()) {
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(rows, key = { "row-${it.message.id}" }) { MiuixTranscriptMessage(it.message) }
                items(pending, key = { "pending-${it.id}" }) { row ->
                    Card(insideMargin = PaddingValues(12.dp)) {
                        SelectionContainer { Text(row.text) }
                        Text(row.status.label, style = MiuixTheme.textStyles.footnote1)
                        if (outbox?.canRetry(state, row) == true) {
                            TextButton(text = "重试", onClick = { outbox.retry(state, row) })
                        }
                    }
                }
                when (state.phase) {
                    ChatPhase.Loading -> item("status") {
                        CircularProgressIndicator()
                        Text("正在读取对话", modifier = Modifier.padding(top = 8.dp))
                    }
                    ChatPhase.Failed -> item("status") {
                        Text("无法读取对话")
                        if (connected) TextButton(text = "重试", onClick = { coroutine.launch { state.retryHistory() } })
                    }
                    ChatPhase.Ready -> if (total == 0) item("status") { Text("还没有消息") }
                }
                if (state.isStreaming) item("streaming") {
                    Text("Core 正在处理", color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
                }
            }
            if (state.sessionClosed || state.closeNeedsReload) {
                Text(if (state.sessionClosed) "会话已结束 · 仅查看" else "会话状态待确认",
                    modifier = Modifier.padding(16.dp), style = MiuixTheme.textStyles.body2)
            } else MiuixTextComposer(state, connected, outbox)
        }
    }
}

@Composable
private fun MiuixTranscriptMessage(message: ChatMessage) {
    Card(insideMargin = PaddingValues(12.dp), modifier = Modifier.fillMaxWidth()) {
        Text(when (message.role) {
            ChatRole.User -> "你"
            ChatRole.Assistant -> "助理"
            ChatRole.System -> "系统"
        }, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Column(modifier = Modifier.padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            message.parts.forEach { part ->
                when (part) {
                    is ContentPart.Text -> SelectionContainer { Text(part.text) }
                    is ContentPart.Image -> Text("图片：${part.name.take(255)}", style = MiuixTheme.textStyles.footnote1)
                    is ContentPart.File -> Text("附件：${part.name.take(255)}", style = MiuixTheme.textStyles.footnote1)
                }
            }
        }
        val state = when (message.state) {
            MessageState.Queued -> "排队中"
            MessageState.Failed -> "未完成"
            MessageState.Interrupted -> "已中断"
            MessageState.Cancelled -> "已取消"
            else -> null
        }
        if (state != null) Text(state, style = MiuixTheme.textStyles.footnote1)
    }
}

@Composable
private fun MiuixTextComposer(state: ChatState, connected: Boolean, outbox: WorkspaceTextOutbox?) {
    val focus = remember(state) { FocusRequester() }
    var focused by remember(state) { mutableStateOf(false) }
    TrackTextInputFocus(focused)
    if (focused) LocalComposerImeGuard.current?.invoke()
    val request = LocalRequestComposerFocus.current
    LaunchedEffect(state, request) {
        if (request?.invoke(state.sessionId) == true) focus.requestFocus()
    }
    var editor by remember(state) { mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length))) }
    val field = if (editor.text == state.draft) editor else TextFieldValue(state.draft, TextRange(state.draft.length))
    LaunchedEffect(field.text) { if (editor.text != state.draft) editor = field }
    var expanded by remember(state) { mutableStateOf(false) }
    // Observe the first writable attach even when active was absent during the prior render.
    val displayedPermission = outbox?.observed?.writable

    fun maySend() = state.phase == ChatPhase.Ready && connected && state.canSend &&
        state.draft.isNotBlank() && state.staged.isEmpty() && state.draftQuote == null &&
        state.currentInput == null && editor.composition == null &&
        (!state.isRealSource || (outbox?.observed?.writable == true && outbox.active?.writable == true &&
            outbox.maySubmit(state)))

    Column(Modifier.fillMaxWidth().imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val stateNotice = when {
            state.staged.isNotEmpty() -> "此草稿有旧版附件；请在原客户端处理。"
            state.currentInput != null -> "当前回合需要在原客户端处理。"
            state.draftBudget?.overLimit == true -> "消息超过允许长度。"
            !connected -> "Core 已断开。"
            displayedPermission == false -> "此会话仅供查看。"
            else -> state.lastNotice
        }
        if (stateNotice != null) Text(stateNotice, style = MiuixTheme.textStyles.footnote1)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()) {
            // A one-row viewport, rather than singleLine, preserves composed/pasted line breaks.
            TextField(
                value = field, onValueChange = { editor = it; state.updateDraft(it.text) },
                modifier = Modifier.weight(1f).focusRequester(focus)
                    .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = "消息" },
                insideMargin = DpSize(14.dp, 11.dp), cornerRadius = 26.dp, maxLines = if (expanded) 5 else 1,
            )
            Button(onClick = {
                if (maySend()) {
                    if (state.isRealSource) outbox?.submit(state) else state.submit()
                }
            }, enabled = maySend(), colors = ButtonDefaults.buttonColorsPrimary()) { Text("发送") }
        }
        if (field.text.contains('\n') || expanded) {
            TextButton(text = if (expanded) "收起输入框" else "展开输入框", onClick = { expanded = !expanded })
        }
    }
}
