package vade.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.pages.sessions.FailureKind
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.SessionsSource
import vade.ui.pages.sessions.SessionsState

internal fun miuixDestinationAllowed(index: Int): Boolean = index in VadeAppTabs.indices

@Composable
internal fun MiuixSessionList(
    source: SessionsSource,
    selectedId: String?,
    onOpen: (SessionItem) -> Unit,
) {
    val sessions by source.sessions.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(source) { source.refresh() }
    when (val current = sessions) {
        is SessionsState.Loaded -> {
            val groups = current.groups.filter { it.sessions.isNotEmpty() }
            if (groups.isEmpty()) {
                Text("没有会话", modifier = Modifier.padding(16.dp))
                return
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (group in groups) {
                    item(key = "group-${group.id}") {
                        Text(group.title, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    items(group.sessions, key = { "session-${it.id}" }) { session ->
                        MiuixSessionRow(session, session.id == selectedId, onOpen)
                    }
                }
            }
        }
        else -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (current) {
                SessionsState.Loading -> {
                    CircularProgressIndicator()
                    Text("正在读取会话")
                }
                SessionsState.Empty -> Text("没有会话")
                is SessionsState.Unpaired -> Text(if (current.lostRealData) "连接失效，暂时无法读取会话" else "还没有配对")
                is SessionsState.Failed -> {
                    Text(if (current.kind == FailureKind.Unsupported) "当前 Core 不支持读取会话" else "无法读取会话")
                    if (current.retryable) TextButton(text = "重试", onClick = { scope.launch { source.refresh() } })
                }
                is SessionsState.Loaded -> Unit
            }
        }
    }
}

internal fun sessionRowColor(primary: Color, current: Boolean): Color =
    if (current) primary.copy(alpha = .12f) else Color.Transparent

@Composable
internal fun MiuixSessionRow(session: SessionItem, current: Boolean, onOpen: (SessionItem) -> Unit) {
    val palette = MiuixTheme.colorScheme
    // Unlike Card's nested clickable Column, Surface keeps focus, click and the outer hit target together.
    Surface(
        onClick = { onOpen(session) },
        shape = RoundedCornerShape(14.dp),
        color = sessionRowColor(palette.primary, current),
        contentColor = palette.onBackground,
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).miuixKeyboardFocusRing().semantics { selected = current },
    ) {
        Row(Modifier.heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val ink = if (current) palette.primary else palette.onBackground
            VadeIcon(if (session.pinned) VadeIcons.Pin else if (session.archived) VadeIcons.Archive else VadeIcons.Chat,
                null, size = 18.dp, tint = if (current) ink else palette.onSurfaceVariantSummary)
            // Center the visible CJK glyphs with the icon, accounting for the font's lower baseline.
            Column(Modifier.weight(1f).offset(y = (-2).dp)) {
                Text(session.title, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body1)
                val summary = buildList {
                    if (session.closed) add("已结束")
                    if (session.pinned) add("已置顶")
                    if (session.unreadCount > 0) add("${session.unreadCount} 条未读")
                    if (session.updatedLabel.isNotBlank()) add(session.updatedLabel)
                }
                if (summary.isNotEmpty()) Text(summary.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MiuixTheme.textStyles.footnote1, color = palette.onSurfaceVariantSummary)
            }
        }
    }
}

@Composable
internal fun MiuixSessionSearch(
    state: SessionsState,
    onOpen: (SessionItem) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val requester = remember { FocusRequester() }
    OverlayDialog(show = true, title = "搜索已加载的会话", onDismissRequest = onDismiss, renderInRootScaffold = false) {
        LaunchedEffect(requester) { requester.requestFocus() }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().focusRequester(requester)
                    .semantics { contentDescription = "搜索已加载的会话" },
                insideMargin = DpSize(14.dp, 10.dp), cornerRadius = 26.dp, singleLine = true)
            val token = query.trim()
            if (token.isNotEmpty()) {
                val rows = (state as? SessionsState.Loaded)?.groups.orEmpty()
                    .asSequence().flatMap { it.sessions.asSequence() }
                    .filter { it.title.contains(token, ignoreCase = true) }.take(100).toList()
                if (rows.isEmpty()) Text(if (state is SessionsState.Loaded || state == SessionsState.Empty)
                    "没有匹配的已加载会话" else "没有可搜索的已加载会话")
                else LazyColumn(Modifier.heightIn(max = 264.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(rows, key = { it.id }) { MiuixSessionRow(it, false, onOpen) }
                }
            }
            TextButton(text = "关闭", onClick = onDismiss)
        }
    }
}
