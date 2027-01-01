package vade.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.chat.ChatItem
import vade.ui.chat.ChatRole
import vade.ui.chat.ChatState
import vade.ui.chat.ContentPart
import vade.ui.chat.ToolCall
import vade.ui.chat.ToolRunState
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.chat.FileAttachmentCard
import vade.ui.pages.chat.ImageAttachmentCard

internal val LocalDesktopConsolePane = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }
internal val LocalCloseDesktopConsole = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun DesktopTerminalPane(chat: ChatState?) {
    val local = LocalDesktopConsolePane.current
    if (local == null) {
        DesktopTaskPane(chat, terminal = true)
        return
    }
    val colors = VadeDesign.colors
    var localSelected by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(31.dp).background(colors.surface),
            verticalAlignment = Alignment.CenterVertically) {
            listOf(false to "会话工具输出", true to "本机 Shell").forEach { (isLocal, label) ->
                Text(label, modifier = Modifier.selectable(
                    selected = localSelected == isLocal, role = Role.Tab, onClick = { localSelected = isLocal },
                ).padding(horizontal = 9.dp, vertical = 5.dp), style = VadeDesign.typography.caption,
                    color = if (localSelected == isLocal) colors.primary else colors.textSecondary)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (localSelected) local() else DesktopTaskPane(chat, terminal = true)
        }
    }
}

internal fun projectDockArtifacts(items: List<ChatItem>): List<ContentPart> =
    items.asReversed().asSequence().filterIsInstance<ChatItem.Message>()
        .filter { it.message.role != ChatRole.System && !it.message.superseded }
        .flatMap { it.message.attachments.asSequence() }
        .distinctBy { part -> when (part) {
            is ContentPart.File -> part.fileId
            is ContentPart.Image -> part.fileId
            is ContentPart.Text -> error("Attachments contain only file and image parts")
        } }.take(200).toList()

internal fun projectDockToolCalls(items: List<ChatItem>, terminal: Boolean): List<ToolCall> =
    items.asReversed().asSequence().filterIsInstance<ChatItem.Tool>().map { it.call }
        .filter { !terminal || isDesktopShellTool(it.name) }
        .take(200).toList().asReversed()

internal fun isDesktopShellTool(name: String): Boolean {
    if (name in setOf("shell_exec", "shell_which", "shell.exec", "shell.which")) return true
    val prefix = name.substringBefore("__", "")
    val tool = name.substringAfter("__", "")
    return (prefix == "shell" || (prefix.startsWith("shell") &&
        prefix.removePrefix("shell").toIntOrNull()?.let { it >= 2 } == true)) &&
        (tool == "shell_exec" || tool == "shell_which")
}

@Composable
internal fun DesktopArtifactPane(chat: ChatState?, showChat: () -> Unit) {
    val files by remember(chat) { derivedStateOf { projectDockArtifacts(chat?.items.orEmpty()) } }
    if (files.isEmpty()) {
        DockPanelNotice(if (chat == null) "先选择一个会话" else "这个会话暂无文件或图片",
            "这里显示当前会话已经收到的附件和产物。")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(files, key = { if (it is ContentPart.Image) it.fileId else (it as ContentPart.File).fileId }) { part ->
            when (part) {
                is ContentPart.Image -> ImageAttachmentCard(part, onOpen = { showChat(); chat?.openPreview(it) })
                is ContentPart.File -> FileAttachmentCard(part)
                is ContentPart.Text -> Unit
            }
        }
    }
}

@Composable
internal fun DesktopTaskPane(chat: ChatState?, terminal: Boolean) {
    val colors = VadeDesign.colors
    val calls by remember(chat, terminal) { derivedStateOf { projectDockToolCalls(chat?.items.orEmpty(), terminal) } }
    if (calls.isEmpty()) {
        DockPanelNotice(
            if (chat == null) "先选择一个会话" else if (terminal) "尚未收到终端输出" else "尚未收到工具调用",
            if (terminal) "只显示本次连接收到的 Shell 工具结果。重开历史会话不一定包含旧输出。"
            else "只列出本次连接收到的调用，按回合排列。审批仍在对话中进行。",
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(if (terminal) "Shell 工具结果 · 只读" else "最近 ${calls.size} 项 · 按调用顺序",
                color = colors.textSecondary, style = VadeDesign.typography.caption)
        }
        val byTurn = if (terminal) listOf(calls) else calls.groupBy { it.turnId }.values.toList()
        byTurn.forEachIndexed { turn, chain ->
            if (!terminal) item(key = "chain:${chain.first().id}") {
                Text("调用链 ${turn + 1} · ${chain.size} 步",
                    color = colors.primary, style = VadeDesign.typography.caption)
            }
            items(chain, key = { it.id }) { call ->
                val state = when (call.state) {
                    ToolRunState.Running -> "运行中"
                    ToolRunState.Succeeded -> "已完成"
                    ToolRunState.Failed -> "失败"
                    ToolRunState.PendingApproval -> "待审批 · 去对话"
                    ToolRunState.Unknown -> "状态未知"
                }
                val tint = when (call.state) {
                    ToolRunState.Failed -> colors.danger
                    ToolRunState.Succeeded -> colors.success
                    else -> colors.textSecondary
                }
                Column(
                    Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(8.dp)).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(call.name, color = colors.onSurface, style = VadeDesign.typography.caption,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state + (call.result?.durationMs?.let { " · ${it}ms" } ?: ""), color = tint,
                        style = VadeDesign.typography.micro)
                    if (!terminal && !call.argsPreview.isNullOrBlank()) Text(call.argsPreview.orEmpty(),
                        color = colors.textSecondary, style = VadeDesign.typography.micro,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    call.result?.let { result ->
                        if (result.summary.isNotBlank()) {
                            SelectionContainer {
                                Text(result.summary.take(if (terminal) 3600 else 400), color = colors.onSurface,
                                    style = if (terminal) VadeDesign.typography.caption.copy(fontFamily = FontFamily.Monospace)
                                    else VadeDesign.typography.caption,
                                    maxLines = if (terminal) 35 else 4, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (terminal) {
                            Text("服务端没有返回可显示的输出。", color = colors.textSecondary,
                                style = VadeDesign.typography.micro)
                        }
                        if (result.truncated) Text("服务端已截断结果", color = colors.textSecondary,
                            style = VadeDesign.typography.micro)
                    }
                }
            }
        }
    }
}

@Composable
private fun DockPanelNotice(title: String, description: String) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = colors.onSurface, style = VadeDesign.typography.body)
        Text(description, color = colors.textSecondary, style = VadeDesign.typography.caption)
    }
}
