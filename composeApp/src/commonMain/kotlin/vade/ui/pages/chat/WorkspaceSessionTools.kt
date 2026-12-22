package vade.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vade.ui.app.LocalWorkspaceSession
import vade.ui.chat.ChatPhase
import vade.ui.chat.ChatState
import vade.ui.ds.components.GlassButton
import vade.ui.ds.tokens.VadeDesign
import vade.ui.chat.SessionModelFilter

@Composable
internal fun TerminalTranscriptFooter(
    chat: ChatState, enabled: Boolean, modifier: Modifier, onHeightChanged: ((Int) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val colors = VadeDesign.colors
    var usage by remember(chat) { mutableStateOf(false) }
    val session = LocalWorkspaceSession.current
    Column(
        modifier.fillMaxWidth().onSizeChanged { onHeightChanged?.invoke(it.height) }
            .background(colors.surfaceElevated).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DsText(if (chat.sessionClosed) "会话已结束 · 仅可查看" else "结束结果未确认，请重新载入。",
                Modifier.weight(1f))
            if (chat.sessionClosed && session?.client != null && !usage) DsText("用量与预算",
                Modifier.clickable(role = Role.Button) { usage = true }.padding(horizontal = 10.dp),
                style = VadeDesign.typography.caption, color = colors.primary)
        }
        if (usage) SessionUsagePanel(chat.sessionId) { usage = false }
        if (chat.draft.isNotBlank()) {
            SelectionContainer {
                DsText("未发送草稿：${chat.draft}", Modifier.heightIn(max = 90.dp).verticalScroll(rememberScrollState()),
                    color = colors.textSecondary, style = VadeDesign.typography.caption)
            }
        }
        if (chat.closeNeedsReload) GlassButton(
            enabled = enabled && chat.phase != ChatPhase.Loading,
            onClick = { scope.launch { chat.loadHistory() } },
        ) { DsText("重新载入", color = colors.onPrimary) }
    }
}

@Composable
private fun SessionAction(
    label: String, enabled: Boolean, danger: Boolean = false, summary: String? = null, click: () -> Unit,
) {
    val colors = VadeDesign.colors
    val color = when {
        !enabled -> colors.textDisabled
        danger -> colors.danger
        else -> colors.primary
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 42.dp).clickable(
        enabled = enabled, role = Role.Button, onClick = click,
    ).padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
        Column {
            DsText(label, color = color, style = VadeDesign.typography.caption,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (summary != null) DsText(summary, color = colors.textSecondary, style = VadeDesign.typography.micro)
        }
    }
}

/** No host-supplied model list. Failure/older servers degrade to a read-only explanation. */
@Composable
internal fun WorkspaceSessionTools(
    chat: ChatState, enabled: Boolean, choosing: Boolean, onUsage: () -> Unit, onChoosing: (Boolean) -> Unit,
) {
    val session = LocalWorkspaceSession.current ?: return
    val client = session.client.takeIf { enabled }
    val colors = VadeDesign.colors
    val scope = rememberCoroutineScope()
    var confirmClose by remember(chat, client) { mutableStateOf(false) }
    var showingRuns by remember(chat, client) { mutableStateOf(false) }
    var filter by remember(chat, client) { mutableStateOf(SessionModelFilter.All) }
    val models = chat.models
    val snapshot = models?.snapshot
    val changing = models?.changing == true
    var status by remember(chat, client) { mutableStateOf<String?>(null) }
    val active = enabled && client != null && chat.allowsChanges && chat.phase == ChatPhase.Ready
    val selectable = active && models?.canChoose == true
    LaunchedEffect(choosing, chat, client) {
        if (choosing && active) {
            showingRuns = false
            confirmClose = false
            filter = SessionModelFilter.All
            status = null
            models?.refresh()
        }
    }
    fun select(id: String?) {
        if (!selectable || session.client !== client || models == null) return
        scope.launch {
            if (models.select(id) { session.client === client && chat.allowsChanges && chat.phase == ChatPhase.Ready }) {
                chat.recheckImagesAfterModelChange()
                onChoosing(false)
                status = "已更新会话模型，下轮生效。"
            }
        }
    }
    if (showingRuns && client != null) {
        SessionRunPanel(session, chat.sessionId) { showingRuns = false }
        return
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 232.dp).verticalScroll(rememberScrollState())) {
        if (!confirmClose) {
            val selected = snapshot?.label ?: when {
                models?.loading == true -> "正在读取…"
                models?.readOnly == true -> "跟随服务端"
                else -> "查看可用模型"
            }
            Row(Modifier.fillMaxWidth()) {
                if (!vade.ui.app.LocalMiuixWorkspace.current) Box(Modifier.weight(1f)) {
                    SessionAction("会话模型 · $selected", active && !changing && models != null) {
                        onChoosing(!choosing)
                    }
                }
                Box(Modifier.widthIn(max = 78.dp)) {
                    SessionAction("用量", client != null && !changing, click = onUsage)
                }
                Box(Modifier.widthIn(max = 112.dp)) {
                    SessionAction("子代理运行", client != null && !changing) {
                        onChoosing(false)
                        showingRuns = true
                    }
                }
            }
            if (choosing && models != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SessionAction("跟随 Core 默认模型", selectable && snapshot?.canSelect(null) == true,
                            summary = snapshot?.choice?.globalDefault?.let { "全局配置 · $it" }) { select(null) }
                    }
                    Box(Modifier.widthIn(max = 90.dp)) {
                        SessionAction(if (models.loading) "读取中…" else "刷新", active && !changing && !models.loading) {
                            scope.launch { models.refresh() }
                        }
                    }
                }
                if (snapshot != null) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        SessionModelFilter.entries.forEach { item ->
                            val chosen = filter == item
                            DsText(item.label,
                                Modifier.selectable(selected = chosen, role = Role.RadioButton) { filter = item }
                                    .padding(12.dp), style = VadeDesign.typography.caption,
                                color = if (chosen) colors.primary else colors.textSecondary)
                        }
                    }
                    val visible = snapshot.entries.filter(filter::matches)
                    if (visible.isEmpty()) DsText(
                        if (snapshot.entries.isEmpty()) "暂无可切换模型。" else "没有符合条件的模型。",
                        Modifier.padding(12.dp), style = VadeDesign.typography.caption, color = colors.textSecondary,
                    )
                    visible.forEach { entry ->
                        val label = entry.displayName?.takeIf { it.isNotBlank() } ?: entry.id
                        SessionAction(label, selectable && snapshot.canSelect(entry.id),
                            summary = snapshot.describe(entry)) { select(entry.id) }
                    }
                }
            }
            (if (choosing) models?.failure else status)?.let {
                DsText(it, Modifier.padding(horizontal = 12.dp), style = VadeDesign.typography.caption,
                    color = if (choosing && models?.readOnly == false) colors.danger else colors.textSecondary)
            }
            if (chat.supportsSessionClose) SessionAction(
                if (chat.canCloseSession) "结束会话，保留记录" else "处理完任务、编辑和附件后可结束会话",
                active && chat.canCloseSession && !changing, danger = true,
            ) { confirmClose = true }
        } else {
            DsText("永久结束当前会话？记录会保留，但无法再发送、编辑、重新生成或切换模型。只想整理列表请使用归档。",
                Modifier.padding(12.dp), style = VadeDesign.typography.caption)
            if (chat.draft.isNotBlank()) DsText("当前草稿不会发送。", Modifier.padding(horizontal = 12.dp),
                style = VadeDesign.typography.caption, color = colors.textSecondary)
            chat.closeNotice?.let { DsText(it, Modifier.padding(12.dp), style = VadeDesign.typography.caption, color = colors.danger) }
            SessionAction("取消", !chat.closingSession) { confirmClose = false }
            GlassButton(onClick = { scope.launch { chat.confirmSessionClose() } },
                enabled = active && chat.canCloseSession, dangerous = true, modifier = Modifier.fillMaxWidth()) {
                DsText(if (chat.closingSession) "正在结束…" else "确认永久结束", color = colors.onDanger)
            }
        }
    }
}
