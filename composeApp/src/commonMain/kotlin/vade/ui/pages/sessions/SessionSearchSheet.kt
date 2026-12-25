package vade.ui.pages.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.app.commandKeyLabel
import vade.ui.data.SessionSummary
import vade.ui.data.VadeErrorCategory
import vade.ui.data.bucketFor
import vade.ui.data.epochNowMs
import vade.ui.ds.components.GlassSheet
import vade.ui.ds.tokens.VadeDesign
import vade.ui.protocol.VadeException
import vade.ui.protocol.isMethodMissing
import vade.ui.search.*

internal data class SessionMatches(
    val hits: List<SearchHit>,
    val scope: String,
    val retry: Boolean = false,
)

/** Only rows in the currently loaded catalogue have a valid detail route. */
internal suspend fun sessionMatches(
    query: String,
    rows: Map<String, SessionItem>,
    remote: RemoteSearch?,
    localLabel: String,
): SessionMatches {
    require(query.trim().length >= SEARCH_MIN_CHARS && query.length <= SEARCH_MAX_CHARS)
    var reason: String? = null
    var retry = false
    if (remote != null) {
        try {
            val page = remote.search(query.trim(), SEARCH_RESULT_LIMIT, 0)
            val hits = page.hits.filter { it.session.id in rows }.distinctBy { it.session.id }
            val notLoaded = page.hits.size - hits.size
            val extra = if (notLoaded > 0) " · $notLoaded 条不在当前列表" else ""
            return SessionMatches(hits, "跨会话搜索 · 可打开 ${hits.size} / ${page.total} 条$extra")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: RemoteSearchException) {
            val missing = (failure.cause as? VadeException)?.isMethodMissing() == true ||
                failure.code == "-32601" || failure.code == "UNSUPPORTED"
            retry = !missing && failure.category == VadeErrorCategory.Retryable
            reason = when {
                missing -> "内核不支持跨会话搜索"
                failure.category == VadeErrorCategory.NeedsReconnect -> "请重新连接内核"
                else -> "跨会话搜索失败"
            }
        }
    }
    val now = epochNowMs()
    val local = LocalSessionIndex(rows.values.map {
        SessionSummary(
            id = it.id, title = it.title, preview = it.preview,
            bucket = bucketFor(it.updatedAt, it.pinned, now), updatedAt = it.updatedAt,
            updatedLabel = it.updatedLabel, pinned = it.pinned, archived = it.archived,
        )
    }).search(query)
    val label = listOfNotNull(reason, localLabel, "匹配 ${local.hits.size} 条").joinToString(" · ")
    return SessionMatches(local.hits, label, retry)
}

@Composable
internal fun SearchEntrySheet(
    visible: Boolean,
    state: SessionsState,
    isDemo: Boolean,
    remote: RemoteSearch? = null,
    disconnected: Boolean = false,
    onOpen: (SessionItem) -> Unit,
    onNewSession: (() -> Unit)? = null,
    onDestination: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val rows = remember(state) {
        (state as? SessionsState.Loaded)?.groups.orEmpty().flatMap { it.sessions }.associateBy { it.id }
    }
    val localLabel = when {
        isDemo -> "范围：演示会话"
        disconnected -> "已断开 · 仅搜索已载入的标题和摘要"
        else -> "范围：已载入的标题和摘要"
    }
    val prompt = when {
        state is SessionsState.Unpaired -> "请先配对，再搜索会话"
        state is SessionsState.Failed -> if (state.kind == FailureKind.Unsupported)
            "内核不支持读取会话列表" else "会话列表无法读取，请返回列表检查连接"
        state is SessionsState.Loading -> "正在读取会话列表"
        rows.isEmpty() -> "当前列表没有可打开的会话"
        query.length > SEARCH_MAX_CHARS -> "最多输入 $SEARCH_MAX_CHARS 个字符"
        query.trim().length < SEARCH_MIN_CHARS -> "至少输入 $SEARCH_MIN_CHARS 个字符 · " +
            if (remote == null) localLabel else "跨会话搜索"
        else -> null
    }
    var matches by remember(query, state, remote, localLabel, attempt) { mutableStateOf<SessionMatches?>(null) }
    LaunchedEffect(visible, query, state, remote, localLabel, attempt) {
        if (!visible || prompt != null) return@LaunchedEffect
        delay(SEARCH_DEBOUNCE_MS)
        matches = sessionMatches(query, rows, remote, localLabel)
    }
    GlassSheet(visible = visible, onDismissRequest = onDismiss, title = SEARCH_LABEL) {
        val colors = VadeDesign.colors
        val focus = remember { FocusRequester() }
        LaunchedEffect(visible) { if (visible) focus.requestFocus() }
        if (vade.ui.app.LocalMiuixWorkspace.current) {
            top.yukonga.miuix.kmp.basic.InputField(
                query = query, onQueryChange = { query = it.take(SEARCH_MAX_CHARS + 1) },
                expanded = true, onExpandedChange = { if (!it) onDismiss() },
                onSearch = {
                    matches?.hits?.firstOrNull()?.session?.id?.let(rows::get)?.let { first ->
                        onDismiss()
                        onOpen(first)
                    }
                },
                label = "搜索标题或消息内容",
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .semantics { contentDescription = "输入会话标题或消息内容" },
            )
        } else BasicTextField(
            value = query, singleLine = true, onValueChange = { query = it.take(SEARCH_MAX_CHARS + 1) },
            textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.fillMaxWidth().focusRequester(focus)
                .onPreviewKeyEvent { event ->
                    val first = matches?.hits?.firstOrNull()?.session?.id?.let(rows::get)
                    if (visible && first != null && event.type == KeyEventType.KeyDown &&
                        (event.key == Key.Enter || event.key == Key.NumPadEnter)
                    ) {
                        onDismiss()
                        onOpen(first)
                        true
                    } else false
                }
                .semantics { contentDescription = "输入会话标题或消息内容" }
                .background(colors.surfaceElevated, RoundedCornerShape(VadeDesign.radii.md))
                .padding(VadeDesign.spacing.space12),
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) Text("搜索标题或消息内容", color = colors.textSecondary)
                    inner()
                }
            },
        )
        val result = matches
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(prompt ?: result?.scope ?: "正在搜索…", color = colors.textSecondary,
                style = VadeDesign.typography.caption, modifier = Modifier.weight(1f))
            if (result?.retry == true) Text("重试", color = colors.primary,
                modifier = Modifier.clickable { attempt++ }.padding(12.dp))
            Text("关闭", color = colors.primary, modifier = Modifier.clickable(onClick = onDismiss).padding(12.dp))
        }
        if (query.isBlank() && onDestination != null) {
            Column(Modifier.fillMaxWidth().heightIn(max = 300.dp)
                .verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                if (onNewSession != null) CommandRow("新建会话", "Ctrl/${commandKeyLabel()} N") { onDismiss(); onNewSession() }
                listOf("会话", "活动", "能力", "我的与设置").forEachIndexed { index, label ->
                    CommandRow(label, "Ctrl/${commandKeyLabel()} ${index + 1}") { onDismiss(); onDestination(index) }
                }
            }
        }
        if (result != null && result.hits.isEmpty()) {
            Text("当前范围没有可打开的匹配会话", color = colors.textSecondary)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), state = list) {
            items(result?.hits.orEmpty(), key = { it.session.id }) { hit ->
                val item = rows[hit.session.id] ?: return@items
                Column(Modifier.fillMaxWidth().clickable(enabled = visible) {
                    onDismiss()
                    onOpen(item)
                }.padding(vertical = 12.dp)) {
                    val title = buildAnnotatedString {
                        append(hit.session.title.ifBlank { "未命名会话" })
                        hit.titleRanges.forEach { range ->
                            addStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.SemiBold),
                                range.first, range.last + 1)
                        }
                    }
                    BasicText(title, style = VadeDesign.typography.body.copy(color = colors.onSurface),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val preview = listOfNotNull(
                        "已归档".takeIf { item.archived || hit.archived },
                        hit.snippet ?: item.preview.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (preview.isNotBlank()) Text(preview, color = colors.textSecondary,
                        style = VadeDesign.typography.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}


@Composable
private fun CommandRow(title: String, shortcut: String, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = action).padding(horizontal = 12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = VadeDesign.colors.onSurface)
        Text(shortcut, color = VadeDesign.colors.textSecondary, style = VadeDesign.typography.caption)
    }
}
