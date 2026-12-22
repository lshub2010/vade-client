package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import vade.ui.pages.sessions.SessionsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import vade.ui.icon.VadeIcon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.chat.ChatState
import vade.ui.icon.VadeIcons
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.SessionsPage
import vade.ui.pages.sessions.SessionsSource

/** Only mounted for the shared catalog. A workspace page must never fall back to this list. */
@Composable
internal fun MiuixSharedSessions(
    source: SessionsSource, selected: String?, create: () -> Unit, open: (SessionItem) -> Unit,
) {
    var organize by remember(source) { mutableStateOf(false) }
    val live = source as? vade.ui.pages.real.RealSessionsSource
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (organize) "分组与归档" else "最近会话", modifier = Modifier.weight(1f),
                style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            TextButton(text = if (organize) "完成" else "管理", onClick = {
                if (organize && live != null) live.view = vade.ui.pages.real.RealSessionsSource.View.Recent
                organize = !organize
            },
                minHeight = 36.dp, cornerRadius = 18.dp)
        }
        Box(Modifier.weight(1f)) {
            if (organize) SessionsPage(
                source = source, selectedId = selected, twoPane = true, showHeader = false,
                modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(0.dp), onOpen = open,
                onNewSession = create,
            ) else MiuixSessionList(source, selected, open)
        }
    }
}

internal enum class ChatTool(val title: String) {
    Overview("详情"), Calls("任务"), Files("附件"), Output("终端"),
}

/** Keep the live runtime in the parent. Resizing only changes the presentation. */
@Composable
internal fun MiuixChatDesk(
    tool: ChatTool?, select: (ChatTool?) -> Unit, chat: ChatState?, width: PanelWidth,
    context: @Composable () -> Unit, automatic: Boolean = false, conversation: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val stop = LocalCloseDesktopConsole.current
    val desktop = LocalWorkspaceMode.current == WorkspaceMode.Desktop
    val latestStop by rememberUpdatedState(stop)
    DisposableEffect(tool, chat) {
        onDispose { if (tool == ChatTool.Output) latestStop?.invoke() }
    }
    BackLayer(enabled = tool != null && !automatic, onBack = { select(null) })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = width.widthDp.dp
        val showCounts = maxHeight >= 420.dp
        val split = maxWidth >= side + 496.dp && showCounts
        Row(Modifier.fillMaxSize()) {
            if (tool == null || split) Box(Modifier.weight(1f).fillMaxHeight()) { conversation() }
            if (tool != null) {
                Surface(
                    modifier = (if (split) Modifier.width(side) else Modifier.weight(1f))
                        .fillMaxHeight().padding(8.dp).testTag("session-tools"),
                    color = colors.surface, shape = RoundedCornerShape(18.dp),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("会话工具", style = MiuixTheme.textStyles.title4, modifier = Modifier.weight(1f))
                            CapsuleAction(VadeIcons.Close, "关闭会话工具") { select(null) }
                        }
                        top.yukonga.miuix.kmp.basic.TabRow(
                            tabs = ChatTool.entries.map { if (!desktop && it == ChatTool.Output) "输出" else it.title },
                            selectedTabIndex = tool.ordinal, onTabSelected = { select(ChatTool.entries[it]) },
                            modifier = Modifier.padding(horizontal = 10.dp), height = 38.dp, minWidth = 60.dp, itemSpacing = 3.dp,
                        )
                        if (chat != null && tool != ChatTool.Output && showCounts) {
                            val files by remember(chat) { derivedStateOf { projectDockArtifacts(chat.items).size } }
                            val calls by remember(chat) { derivedStateOf { projectDockToolCalls(chat.items, false).size } }
                            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(ChatTool.Files to files, ChatTool.Calls to calls).forEach { (target, count) ->
                                    Card(modifier = Modifier.weight(1f), insideMargin = PaddingValues(12.dp),
                                        colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
                                            color = colors.background, contentColor = colors.onBackground),
                                        onClick = { select(target) }) {
                                        Text(if (target == ChatTool.Files) "会话附件" else "工具调用",
                                            color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
                                        Text(if (count == 200) "200+" else count.toString(),
                                            color = colors.primary, style = MiuixTheme.textStyles.title3)
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp)) {
                            when (tool) {
                                ChatTool.Overview -> context()
                                ChatTool.Files -> DesktopArtifactPane(chat) { select(null) }
                                ChatTool.Calls -> DesktopTaskPane(chat, terminal = false)
                                ChatTool.Output -> DesktopTerminalPane(chat)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Shared illustration for onboarding and the current workspace. */
@Composable
internal fun VadeHorizon(modifier: Modifier) {
    val blue = MiuixTheme.colorScheme.primary
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(blue.copy(alpha = .065f))
        drawCircle(blue.copy(alpha = .16f), h * .24f, Offset(.78f*w, .38f*h))
        drawCircle(blue.copy(alpha = .75f), h * .15f, Offset(.78f*w, .38f*h))
        repeat(28) { i ->
            val t = i / 27f
            val path = Path().apply {
                moveTo(.18f*w, 1.2f*h)
                cubicTo(.45f*w, (.30f+t)*h, .50f*w, (1.20f-t*.7f)*h, .72f*w, (.64f+t*.35f)*h)
                cubicTo(.88f*w, (.21f+t)*h, .9f*w, (.67f+t*.3f)*h, 1.04f*w, (.08f+t*.55f)*h)
            }
            drawPath(path, blue.copy(alpha = .18f+.42f*t), style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
internal fun MiuixWorkspaceHome(
    title: String?, onNew: (() -> Unit)?, onShared: (() -> Unit)?,
    onSearch: () -> Unit, onNavigate: (Int) -> Unit, sessions: SessionsState, open: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val tile = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(color = colors.surface, contentColor = colors.onSurface)
    val rows = (sessions as? SessionsState.Loaded)?.groups.orEmpty().flatMap { it.sessions }
    val recent = rows.firstOrNull { !it.closed && !it.archived }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 660.dp
        Column(Modifier.widthIn(max = 1024.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(if (wide) 32.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))) {
                VadeHorizon(Modifier.matchParentSize())
                Column(Modifier.padding(if (wide) 32.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("VADE   /   WORKSPACE", color = colors.primary,
                        style = MiuixTheme.textStyles.footnote1.copy(letterSpacing = 1.sp))
                    Text(title ?: "共享会话", modifier = Modifier.fillMaxWidth(.65f),
                        style = MiuixTheme.textStyles.title2.copy(fontSize = if (wide) 34.sp else 24.sp, lineHeight = 42.sp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (onShared != null) Text("从共享列表新建会话，再将它加入此工作区。", modifier = Modifier.fillMaxWidth(.65f),
                        style = MiuixTheme.textStyles.body2)
                    val primary = onNew ?: onShared
                    if (primary != null) TextButton(text = if (onNew != null) "新建会话" else "前往共享会话",
                        onClick = primary, colors = ButtonDefaults.textButtonColors(color = colors.primary, textColor = colors.onPrimary))
                }
            }
            if (recent != null) {
                Text("继续对话", style = MiuixTheme.textStyles.title4)
                Card(modifier = Modifier.fillMaxWidth(), colors = tile) {
                    BasicComponent(title = "继续 · ${recent.title}", summary = recent.updatedLabel.ifBlank { title ?: "共享会话" },
                        startAction = { VadeIcon(VadeIcons.Chat, null, size = 24.dp, tint = colors.primary) },
                        endActions = { VadeIcon(VadeIcons.ChevronRight, null, size = 18.dp, tint = colors.primary) },
                        onClick = { open(recent.id) })
                }
            }
            Text("常用操作", style = MiuixTheme.textStyles.title4)
            val titles = listOf("查找会话", "任务进度", "模块与工具", "偏好与服务")
            val icons = listOf(VadeIcons.Search, VadeIcons.Activity, VadeIcons.Grid, VadeIcons.PageSettings)
            val summaries = listOf("搜索会话记录", "查看日志与子代理", "浏览可用能力", "管理技能与记忆")
            titles.indices.chunked(if (wide) 4 else 2).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    group.forEach { i ->
                        Card(modifier = Modifier.weight(1f), colors = tile, insideMargin = PaddingValues(if (wide) 18.dp else 12.dp),
                            onClick = { if (i == 0) onSearch() else onNavigate(i) }) {
                            VadeIcon(icons[i], null, size = 24.dp, tint = colors.primary)
                            Spacer(Modifier.height(18.dp))
                            Text(titles[i], style = MiuixTheme.textStyles.title4)
                            Text(summaries[i], style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
                        }
                    }
                }
            }
        }
    }
}
