package vade.android.features.sessions

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import vade.android.design.components.stackMetadata
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.android.design.components.VadeAction
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.android.integration.VadeConnection
import vade.android.features.chat.ConversationMemory
import vade.android.shell.LocalShellPadding
import vade.ui.data.RealSessionState
import vade.ui.data.epochNowMs
import vade.ui.data.relativeLabel
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcons
import vade.ui.meta.MetaColors
import vade.ui.pages.sessions.*
import vade.ui.protocol.*

private val LocalConversations = staticCompositionLocalOf<ConversationMemory> { error("No pairing") }

@Composable
fun AndroidSessions(
    connection: VadeConnection,
    selected: String?,
    onSelect: (String, String) -> Unit,
    onNew: () -> Unit,
    onPair: () -> Unit,
    modifier: Modifier = Modifier,
    onDeleted: (String) -> Unit = {},
) {
    val source = connection.sources?.sessions
    val client = connection.client
    val insets = LocalShellPadding.current
    if (source == null || client == null) {
        val waiting = connection.busy || connection.connectionState == RealSessionState.Connecting ||
            connection.connectionState is RealSessionState.Reconnecting
        val known = connection.canRetryStored || source != null
        SessionStatePanel(
            when {
                waiting -> "正在连接"
                known -> "连接已断开"
                else -> "连接你的 Vade"
            },
            when {
                waiting -> "正在恢复会话列表。"
                known -> "会话仍保存在服务端，重新连接后可以继续。"
                else -> "使用电脑上的配对码，在这里继续对话。"
            },
            when {
                waiting -> null
                known -> "重新连接"
                else -> "配对"
            },
            if (known) connection::retry else onPair,
            modifier.padding(insets), if (waiting) VadeIcons.Waiting else VadeIcons.Chat,
        )
        return
    }
    // The entire interaction scope (dialogs, pending writes and page caches) belongs to one client.
    key(client, source) {
        val memory = connection.conversations
        val state by source.sessions.collectAsState()
        val scope = rememberCoroutineScope()
        val gap = VadeDesign.spacing
        val refresh = { scope.launch { source.refresh() }; Unit }
        val workspace = connection.workspace
        val archived = workspace.tab == 2
        var prompt by remember { mutableStateOf<SessionPrompt?>(null) }
        var revision by remember { mutableIntStateOf(0) }
        val activeState = workspace.lists[workspace.tab]
        val collapsed = workspace.collapsed
        val customGroups = remember(state) { activeGroups((state as? SessionsState.Loaded)?.groups.orEmpty()) }
        // Refresh day boundaries after midnight without touching Core or losing the scroll position.
        val day by produceState(epochNowMs()) {
            while (true) {
                val midnight = java.util.Calendar.getInstance().apply {
                    add(java.util.Calendar.DATE, 1)
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                kotlinx.coroutines.delay((midnight.timeInMillis - epochNowMs()).coerceAtLeast(1_000L))
                value = epochNowMs()
            }
        }
        val groups = remember(customGroups, workspace.tab, day) {
            if (workspace.tab == 0) chronologicalGroups(customGroups, day) else customGroups
        }
        val actions = source as? SessionGroupActions

        LaunchedEffect(source) { source.refresh() }
        CompositionLocalProvider(LocalConversations provides memory) {
        SessionListFrame(modifier.fillMaxSize().padding(top = insets.calculateTopPadding())) { stackTime ->
            Row(Modifier.fillMaxWidth().padding(horizontal = gap.space16, vertical = gap.space4),
                verticalAlignment = Alignment.CenterVertically) {
                val t = VadeDesign.tokens
                TabRowWithContour(
                    tabs = listOf("最近", "分组", "归档"),
                    selectedTabIndex = workspace.tab,
                    onTabSelected = { workspace.tab = it },
                    modifier = Modifier.weight(1f), height = t.metrics.touchTargetMin,
                    itemSpacing = t.spacing.space4, contentAlignment = Alignment.CenterStart,
                    colors = TabRowDefaults.tabRowColors(
                        backgroundColor = t.colors.surface, contentColor = t.colors.textSecondary,
                        selectedBackgroundColor = t.colors.background, selectedContentColor = t.colors.accent,
                    ),
                )
                if (workspace.tab == 1 && (state is SessionsState.Loaded || state == SessionsState.Empty)) VadeAction(VadeIcons.FolderPlus, "新建分组") { prompt = SessionPrompt.CreateGroup }
            }
            val bottom = insets.calculateBottomPadding() + gap.space16
            val panel = Modifier.fillMaxSize().padding(bottom = bottom)
            val padding = PaddingValues(start = gap.space16, end = gap.space16, bottom = bottom)
            val open = { row: SessionItem -> onSelect(row.id, row.title) }
            val manage = { row: SessionItem -> prompt = SessionPrompt.Row(row) }
            if (archived) {
                ArchiveList(client, revision, selected, activeState, padding, stackTime, open, manage)
            } else when (val content = state) {
                SessionsState.Loading -> SessionStatePanel("正在读取会话", "", modifier = panel, icon = VadeIcons.Waiting)
                SessionsState.Empty -> EmptySessions(panel, onNew)
                is SessionsState.Unpaired -> SessionStatePanel(
                    if (content.lostRealData) "连接已失效" else "尚未配对",
                    if (content.lostRealData) "会话仍在服务端。重新配对后可继续。" else "配对后即可读取会话。",
                    "配对", onPair, panel,
                )
                is SessionsState.Failed -> FailurePanel(content, "无法读取会话", panel, refresh)
                is SessionsState.Loaded -> if (groups.isEmpty()) EmptySessions(panel, onNew) else {
                    // Restore the selected row in the drawer once. Do not snap back during refresh.
                    LaunchedEffect(selected) {
                        if (selected != null && activeState.firstVisibleItemIndex == 0) {
                            var index = 0
                            for (group in groups) {
                                index++
                                if (group.id in collapsed) continue
                                val match = group.sessions.indexOfFirst { it.id == selected }
                                if (match >= 0) {
                                    if (activeState.layoutInfo.visibleItemsInfo.none { it.index == index + match }) {
                                        activeState.scrollToItem(index + match)
                                    }
                                    break
                                }
                                index += group.sessions.size
                            }
                        }
                    }
                    LazyColumn(state = activeState, contentPadding = padding) {
                        groups.forEach { group ->
                            val folded = group.id in collapsed
                            item(key = "group:" + group.id, contentType = "header") {
                                GroupHeader(group, folded, {
                                    workspace.collapsed = if (folded) collapsed - group.id else collapsed + group.id
                                }) { prompt = SessionPrompt.Group(group) }
                            }
                            if (!folded) {
                                itemsIndexed(group.sessions, key = { _, row -> "row:" + row.id }, contentType = { _, _ -> "row" }) { i, row ->
                                    SessionEntry(row, selected == row.id, i == 0, i == group.sessions.lastIndex, stackTime, open, manage)
                                }
                            }
                        }
                        if (groups.all { it.sessions.isEmpty() }) item {
                            VadeLiquidButton(onClick = onNew, modifier = Modifier.fillMaxWidth()) { Text("新建会话", color = VadeDesign.colors.textPrimary) }
                        }
                    }
                }
            }
        }
        }
        prompt?.let { current ->
            SessionDialogs(current, customGroups, client, actions, { prompt = it }, { id ->
                workspace.index.forget(id)
                memory.forget(id)
                onDeleted(id)
            }, memory) {
                revision++
                refresh()
            }
        }
    }
}

/** Measure the actual list pane once, including when it lives inside a tablet or a drawer. */
@Composable
private fun SessionListFrame(modifier: Modifier, content: @Composable (Boolean) -> Unit) {
    BoxWithConstraints(modifier) {
        val rowWidth = maxWidth - VadeDesign.spacing.space16 * 2
        val stackTime = VadeDesign.metrics.stackMetadata(rowWidth, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxSize()) { content(stackTime) }
    }
}

@Composable
private fun ArchiveList(
    client: VadeClient, revision: Int, selected: String?, list: LazyListState,
    padding: PaddingValues, stackTime: Boolean, open: (SessionItem) -> Unit, manage: (SessionItem) -> Unit,
) {
    var rows by remember { mutableStateOf<List<SessionItem>?>(null) }
    var cursor by remember { mutableStateOf<Int?>(null) }
    var next by remember { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<SessionsState.Failed?>(null) }
    var loading by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var loadedRevision by remember { mutableIntStateOf(-1) }
    LaunchedEffect(revision, request) {
        if (revision != loadedRevision) {
            cursor = null
            loadedRevision = revision
        }
        loading = true
        failure = null
        try {
            val result = client.sessionList(SessionListParams(limit = 50, cursor = cursor, archived = true))
            val now = epochNowMs()
            val page = result.sessions.filter { it.sessionId.isNotBlank() && it.archivedAt != null }.map {
                SessionItem(it.sessionId, it.title?.ifBlank { null } ?: "未命名会话",
                    updatedLabel = if (it.updatedAt > 0) relativeLabel(it.updatedAt, now) else "",
                    updatedAt = it.updatedAt, unreadCount = it.unread, pinned = it.pinnedAt != null,
                    archived = true, groupId = it.groupId)
            }
            rows = (if (cursor == null) page else rows.orEmpty() + page).distinctBy { it.id }
            next = advancingSessionCursor(cursor, result.nextCursor)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failure = sessionFailure(error, "无法读取归档")
        } finally {
            loading = false
        }
    }
    val error = failure
    val panel = Modifier.padding(padding)
    val data = rows.orEmpty()
    when {
        error != null && cursor == null -> FailurePanel(error, "无法读取归档", panel) { request++ }
        rows == null -> SessionStatePanel("正在读取归档", "", modifier = panel, icon = VadeIcons.Waiting)
        data.isEmpty() && next == null -> SessionStatePanel("没有归档", "归档的会话会保留在这里。", modifier = panel, icon = VadeIcons.Archive)
        else -> LazyColumn(state = list, contentPadding = padding) {
            itemsIndexed(data, key = { _, row -> row.id }) { i, row ->
                SessionEntry(row, selected == row.id, i == 0, i == data.lastIndex, stackTime, open, manage)
            }
            item {
                if (error != null) Text(error.message, color = VadeDesign.colors.danger)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (next != null && error?.retryable != false) {
                    VadeLiquidButton(onClick = { cursor = next; request++ }, modifier = Modifier.fillMaxWidth()) { Text(if (error == null) "加载更多" else "重试", color = VadeDesign.colors.textPrimary) }
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(group: SessionGroup, folded: Boolean, toggle: () -> Unit, manage: () -> Unit) {
    val t = VadeDesign.tokens
    val longClick = manage.takeUnless { group.isDefault }
    Row(Modifier.fillMaxWidth().heightIn(min = t.metrics.touchTargetMin).clip(RoundedCornerShape(t.radii.md))
        .combinedClickable(onClick = toggle, onLongClick = longClick, onLongClickLabel = "管理分组")
        .semantics { heading(); stateDescription = if (folded) "已折叠" else "已展开" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        Icon(if (folded) VadeIcons.ChevronRight else VadeIcons.ChevronDown, null, Modifier.size(t.metrics.iconSm), tint = t.colors.textSecondary)
        if (!group.isDefault) {
            group.colorHex?.let(MetaColors::normalize)?.let {
                Spacer(Modifier.size(t.metrics.statusDot).background(MetaColors.parse(it), CircleShape))
            }
            Icon(group.iconName?.let { MetaIcons[it] } ?: VadeIcons.Folder, null, Modifier.size(t.metrics.iconMd), tint = t.colors.textSecondary)
        }
        Text(group.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = t.colors.textSecondary, style = t.typography.body, fontWeight = FontWeight.Medium)
        Text(group.sessions.size.toString(), color = t.colors.textSecondary, style = t.typography.caption)
        if (!group.isDefault) VadeAction(VadeIcons.More, "管理分组：${group.title}", onClick = manage)
    }
}

@Composable
private fun SessionEntry(
    item: SessionItem, active: Boolean, first: Boolean, last: Boolean, stackTime: Boolean,
    open: (SessionItem) -> Unit, manage: (SessionItem) -> Unit,
) {
    val t = VadeDesign.tokens
    val top = if (first) t.radii.lg else t.metrics.zero
    val bottom = if (last) t.radii.lg else t.metrics.zero
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val locallyUnread = LocalConversations.current.marked(item.id)
    val title = item.title.ifBlank { "未命名会话" }
    Column(Modifier.fillMaxWidth().clip(shape).background(t.colors.surface)
        .background(if (active) t.colors.accent.copy(alpha = .09f) else Color.Transparent)
        .combinedClickable(onClick = { open(item) }, onLongClick = { manage(item) }, onLongClickLabel = "会话操作")
        .semantics { selected = active }) {
        Row(Modifier.padding(start = t.spacing.space16).heightIn(min = t.metrics.touchTargetMin + t.spacing.space12),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            Column(Modifier.weight(1f).padding(vertical = t.spacing.space12),
                verticalArrangement = Arrangement.spacedBy(t.spacing.space4)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.spacing.space4)) {
                    if (item.pinned) Icon(VadeIcons.Pin, "已置顶", Modifier.size(t.metrics.iconSm), tint = t.colors.textSecondary)
                    if (item.archived) Icon(VadeIcons.Archive, "已归档", Modifier.size(t.metrics.iconSm), tint = t.colors.textSecondary)
                    Text(title, Modifier.weight(1f), maxLines = if (stackTime) 2 else 1, overflow = TextOverflow.Ellipsis,
                        style = t.typography.body, color = t.colors.textPrimary,
                        fontWeight = if (active || locallyUnread || item.unreadCount > 0) FontWeight.SemiBold else FontWeight.Medium)
                    if (!stackTime && item.updatedLabel.isNotBlank()) {
                        Text(item.updatedLabel, style = t.typography.caption, color = t.colors.textSecondary)
                    }
                }
                if (item.isDraft || item.preview.isNotBlank()) Text(
                    if (item.isDraft) "正在同步" else item.preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = t.typography.caption, color = t.colors.textSecondary,
                )
                if (stackTime && item.updatedLabel.isNotBlank()) {
                    Text(item.updatedLabel, style = t.typography.caption, color = t.colors.textSecondary)
                }
            }
            if (locallyUnread && item.unreadCount == 0) {
                Spacer(Modifier.size(t.metrics.statusDot).background(t.colors.accent, CircleShape)
                    .semantics { contentDescription = "本机标记未读" })
            }
            if (item.unreadCount > 0) Badge(
                containerColor = t.colors.accent, contentColor = t.colors.onAccent,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "${item.unreadCount} 条未读消息" },
            ) {
                Text(if (item.unreadCount > 99) "99+" else item.unreadCount.toString(), style = t.typography.caption)
            }
            VadeAction(VadeIcons.More, "会话操作：$title") { manage(item) }
        }
        if (!last) HorizontalDivider(Modifier.padding(start = t.spacing.space16), color = t.colors.border, thickness = t.metrics.strokeHairline)
    }
}

@Composable
private fun FailurePanel(failure: SessionsState.Failed, title: String, modifier: Modifier, retry: () -> Unit) {
    val missing = failure.kind == FailureKind.Unsupported
    SessionStatePanel(
        if (missing) "当前服务不支持此功能" else title,
        if (missing) "请联系服务管理员确认版本。" else failure.message,
        if (!missing && failure.retryable) "重试" else null,
        retry, modifier, if (missing) VadeIcons.Pending else VadeIcons.Failed,
    )
}

@Composable
private fun EmptySessions(modifier: Modifier, onNew: () -> Unit) =
    SessionStatePanel("还没有会话", "发送第一条消息，开始对话。", "新建会话", onNew, modifier, VadeIcons.Compose)

@Composable
fun SessionStatePanel(
    title: String, detail: String, action: String? = null, run: () -> Unit = {}, modifier: Modifier = Modifier,
    icon: ImageVector = VadeIcons.Chat,
) {
    val t = VadeDesign.tokens
    Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(t.spacing.space24), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(t.spacing.space12)) {
            Box(Modifier.size(t.metrics.touchTargetMin + t.spacing.space12).background(t.colors.surface, CircleShape),
                contentAlignment = Alignment.Center) {
                if (icon == VadeIcons.Waiting) CircularProgressIndicator(size = t.metrics.iconLg)
                else Icon(icon, null, Modifier.size(t.metrics.iconLg), tint = t.colors.textSecondary)
            }
            Text(title, style = t.typography.title, textAlign = TextAlign.Center, color = t.colors.textPrimary)
            if (detail.isNotBlank()) Text(detail, style = t.typography.body, color = t.colors.textSecondary, textAlign = TextAlign.Center)
            if (action != null) VadeLiquidButton(onClick = run, primary = true) {
                Text(action, color = t.colors.onAccent, style = t.typography.body)
            }
        }
    }
}
