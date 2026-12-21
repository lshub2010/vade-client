package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.MessageState
import vade.ui.protocol.VadeClient
import vade.ui.pages.sessions.SessionItem

@Composable
internal fun MiuixWorkspaceSessions(
    directory: WorkspaceDirectory, active: String, selected: String?, onOpen: (String) -> Unit,
) {
    val listing by directory.members.collectAsState()
    val failed by directory.membersFailed.collectAsState()
    val scope = rememberCoroutineScope()
    val page = listing?.takeIf { it.scope == active }
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (page == null) {
            Text(if (failed) "当前无法读取工作区会话" else "正在读取工作区会话…")
            if (failed) TextButton(text = "重试", onClick = { scope.launch { directory.loadMembers(active) } })
        } else {
            if (page.rows.isEmpty()) {
                Text("还没有加入会话")
                TextButton(text = "查看共享会话", onClick = { directory.setShared(true) })
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(page.rows, key = { it.id }) { row ->
                    MiuixSessionRow(SessionItem(row.id, row.title), current = row.id == selected) { onOpen(row.id) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (page.offset > 0) TextButton(text = "上一页",
                    onClick = { scope.launch { directory.loadMembers(active, page.offset - WorkspaceDirectory.PAGE_SIZE) } })
                if (page.more && page.offset < 10000) TextButton(text = "下一页",
                    onClick = { scope.launch { directory.loadMembers(active, page.offset + WorkspaceDirectory.PAGE_SIZE) } })
            }
        }
    }
}

@Composable
internal fun MiuixWorkspaceChatActions(
    chat: ChatState,
    directory: WorkspaceDirectory,
    client: VadeClient?,
    active: String?,
    shared: Boolean,
    current: () -> Boolean,
) {
    if (client == null || active == null) return
    val grant by client.textAttachment.collectAsState()
    val origin by client.workspaceOrigin.collectAsState()
    val scope = rememberCoroutineScope()
    val valid by rememberUpdatedState(current)
    var notice by remember(chat, active, shared) { mutableStateOf<String?>(null) }
    var busy by remember(chat, active, shared) { mutableStateOf(false) }
    val proof = grant?.takeIf { it.writable == true && it.sessionId == chat.sessionId } ?: return
    val canAdd = shared && proof === origin
    val last = if (shared) null else chat.messages.lastOrNull { message ->
        message.role == ChatRole.Assistant && message.state == MessageState.Completed && !message.incompleteProjection &&
            !message.superseded && message.bodyText.isNotBlank() && message.attachments.isEmpty() &&
            message.bodyText.encodeToByteArray().size <= 16384
    }
    if (!canAdd && last == null) return
    Column {
        TextButton(text = if (canAdd) "加入工作区" else "保存回答为产物", enabled = !busy && directory.mayChoose,
            minHeight = 44.dp, onClick = {
                busy = true
                scope.launch {
                    try {
                        val ok = if (canAdd) directory.addChat(active, proof) { valid() } else {
                            checkNotNull(last)
                            val title = last.bodyText.lineSequence().firstOrNull { it.isNotBlank() }
                                ?.trim()?.trimStart('#', ' ')?.take(45)?.takeIf(::validWorkspaceName) ?: "会话回答"
                            val canonical = chat.resolveWorkspaceDocument(last) { valid() }
                            val attached = client.textAttachment.value?.takeIf { it.writable == true && it.sessionId == chat.sessionId }
                            canonical != null && attached != null && directory.saveDocument(active, attached, canonical, title) { valid() }
                        }
                        if (valid()) notice = if (ok) (if (canAdd) "已加入；原会话仍为共享" else "已保存到工作区")
                            else "尚未确认，请核对工作区"
                    } finally { busy = false }
                }
            })
        notice?.let { Text(it, style = MiuixTheme.textStyles.footnote1) }
    }
}
