package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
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
    context: @Composable () -> Unit, conversation: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val stop = LocalCloseDesktopConsole.current
    val desktop = LocalWorkspaceMode.current == WorkspaceMode.Desktop
    val latestStop by rememberUpdatedState(stop)
    DisposableEffect(tool, chat) {
        onDispose { if (tool == ChatTool.Output) latestStop?.invoke() }
    }
    BackLayer(enabled = tool != null, onBack = { select(null) })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val side = width.widthDp.dp
        val split = maxWidth >= side + 496.dp && maxHeight >= 420.dp
        Row(Modifier.fillMaxSize()) {
            if (tool == null || split) Box(Modifier.weight(1f).fillMaxHeight()) { conversation() }
            if (tool != null) {
                Surface(
                    modifier = (if (split) Modifier.width(side) else Modifier.weight(1f))
                        .fillMaxHeight().padding(8.dp).testTag("session-tools"),
                    color = colors.surface, shape = RoundedCornerShape(22.dp),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            top.yukonga.miuix.kmp.basic.TabRow(
                                tabs = ChatTool.entries.map { if (!desktop && it == ChatTool.Output) "输出" else it.title },
                                selectedTabIndex = tool.ordinal, onTabSelected = { select(ChatTool.entries[it]) },
                                modifier = Modifier.weight(1f), height = 40.dp, minWidth = 58.dp, itemSpacing = 2.dp,
                            )
                            CapsuleAction(VadeIcons.Close, "关闭会话工具") { select(null) }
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

@Composable
internal fun MiuixWorkspaceHome(
    title: String?, onNew: (() -> Unit)?, onShared: (() -> Unit)?,
    onSearch: () -> Unit, onNavigate: (Int) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            WorkspaceMark(48.dp)
            Text(title ?: "偕行 · Vade", style = MiuixTheme.textStyles.title2, maxLines = 2)
            if (onShared != null) Text(
                "新会话从共享列表创建。打开后，选择「加入工作区」即可在这里继续。",
                style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val primary = onNew ?: onShared
                if (primary != null) TextButton(
                    text = if (onNew != null) "新建会话" else "前往共享会话", onClick = primary,
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColors(
                        color = colors.primary, textColor = colors.onPrimary,
                    ),
                )
                TextButton(text = "搜索会话", onClick = onSearch, modifier = Modifier.weight(1f))
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                val summaries = listOf("查看任务进度、日志和子代理运行", "浏览模块、工具与可用页面", "管理连接、通知与外观")
                summaries.forEachIndexed { index, summary ->
                    val tab = VadeAppTabs[index + 1]
                    if (index != 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp))
                    BasicComponent(
                        title = tab.title, summary = summary, onClick = { onNavigate(index + 1) },
                        startAction = { VadeIcon(tab.icon, null, size = 22.dp, tint = colors.primary) },
                        endActions = { VadeIcon(VadeIcons.ChevronRight, null, size = 16.dp, tint = colors.onSurfaceSecondary) },
                    )
                }
            }
        }
    }
}
