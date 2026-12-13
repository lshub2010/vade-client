package vade.android.features.sessions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import vade.android.design.glass.vadeLiquidField
import top.yukonga.miuix.kmp.window.WindowDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import vade.android.design.components.VadeAction
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.ui.data.epochNowMs
import vade.ui.data.relativeLabel
import vade.ui.icon.VadeIcons
import vade.ui.pages.sessions.*
import vade.ui.protocol.*

@Composable
internal fun AndroidSessionSearch(
    client: VadeClient?, workspace: SessionWorkspace, groups: List<SessionGroup>,
    dismiss: () -> Unit, open: (SessionSearchHit) -> Unit,
) {
    val t = VadeDesign.tokens
    val state = workspace.search
    val query = state.query
    val term = query.trim()
    val field = remember { FocusRequester() }
    var fieldFocused by remember { mutableStateOf(false) }
    var request by remember(query, client) { mutableIntStateOf(0) }
    var loading by remember(query, client) { mutableStateOf(false) }
    var more by remember(query, client) { mutableStateOf(false) }
    val canSearch = client != null && !loading && term.isNotEmpty()
    fun search(next: Boolean) {
        if (!canSearch) return
        if (!next) state.page = null
        more = next
        state.failure = null
        request++
    }
    // An edit cancels the debounce AND the previous RPC. Never let a late response overwrite
    // a newer term, and never interpret an auth/network failure as permission for a local read.
    LaunchedEffect(query, request, client) {
        if (client == null || term.isBlank()) return@LaunchedEffect
        if (request == 0) {
            if (state.page != null || !automaticSearch(term)) return@LaunchedEffect
            delay(SEARCH_DEBOUNCE_MS)
        }
        val previous = state.page.takeIf { more } ?: SearchPage()
        loading = true
        try {
            if (workspace.localOnly) {
                state.page = workspace.index.find(term, groups)
            } else {
                val result = client.sessionSearch(SessionSearchParams(term, limit = 25, offset = previous.offset))
                ensureActive()
                state.page = previous.append(result)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            ensureActive()
            val failure = sessionFailure(error, "搜索失败")
            if (failure.kind == FailureKind.Unsupported) {
                workspace.localOnly = true
                state.page = workspace.index.find(term, groups)
            } else state.failure = failure
        } finally {
            loading = false
        }
    }
    var visible by remember { mutableStateOf(true) }
    WindowDialog(show = visible, onDismissRequest = { visible = false }, onDismissFinished = dismiss,
        backgroundColor = t.colors.surfaceElevated, title = "搜索会话") {
        val focus = LocalFocusManager.current
        fun submit() { focus.clearFocus(); search(false) }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            TextField(query, state::change, label = "标题或消息正文", singleLine = true, enabled = client != null,
                modifier = Modifier.fillMaxWidth().focusRequester(field).onFocusChanged { fieldFocused = it.isFocused }.vadeLiquidField(fieldFocused),
                colors = TextFieldDefaults.textFieldColors(backgroundColor = Color.Transparent,
                    labelColor = t.colors.textSecondary, borderColor = Color.Transparent),
                cursorBrush = SolidColor(t.colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (canSearch) submit() }),
                trailingIcon = { VadeAction(VadeIcons.Search, "搜索", enabled = canSearch, onClick = ::submit) },
            )
            LaunchedEffect(client) { if (client != null && state.page == null) field.requestFocus() }
            if (client == null) Text("连接 Vade 后才能搜索。", style = t.typography.body)
            else {
                Text(when {
                    workspace.localOnly -> "范围：已缓存 · 当前列表标题及本次连接中最近看过的消息"
                    term.isNotEmpty() && !automaticSearch(term) && state.page == null -> "输入 3 个字自动搜索，短词可点搜索"
                    else -> "范围：服务端会话标题和消息正文"
                }, style = t.typography.caption, color = t.colors.textSecondary)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failure?.let { error ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(VadeIcons.Failed, null, Modifier.size(t.metrics.iconMd), tint = t.colors.danger)
                        Text(error.message, Modifier.weight(1f).padding(start = t.spacing.space8)
                            .semantics { liveRegion = LiveRegionMode.Assertive }, style = t.typography.body)
                        if (error.retryable) VadeLiquidTextButton(text = "重试", onClick = { search(state.page != null) })
                    }
                }
                state.page?.let { results ->
                    Text(if (results.total == 0) "没有匹配的会话" else "匹配 ${results.total} 个会话",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = t.typography.caption, color = t.colors.textSecondary)
                    LazyColumn(Modifier.weight(1f, false).heightIn(max = t.metrics.touchTargetMin * 8), state = state.list) {
                        items(results.hits, key = { it.sessionId }) { hit ->
                            val title = hit.title?.ifBlank { null } ?: "未命名会话"
                            BasicComponent(
                                insideMargin = PaddingValues(vertical = t.spacing.space12),
                                onClick = { open(hit) }, enabled = visible, role = Role.Button,
                            ) {
                                Text(highlightMatches(title, term, t.colors.accent), style = t.typography.subtitle,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, color = t.colors.textPrimary)
                                hit.snippet?.let { Text(highlightMatches(it, term, t.colors.accent), style = t.typography.body) }
                                Text(listOfNotNull(
                                    if (hit.archived) "已归档" else null,
                                    if (hit.matchedIn == "title") "标题匹配" else "正文匹配",
                                    if (hit.updatedAt > 0) relativeLabel(hit.updatedAt, epochNowMs()) else null,
                                ).joinToString(" · "), style = t.typography.caption, color = t.colors.textSecondary)
                            }
                        }
                        if (results.more && state.failure == null) item {
                            VadeLiquidTextButton(text = "加载更多", enabled = !loading,
                                onClick = { search(true) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            VadeLiquidTextButton(text = "关闭", modifier = Modifier.fillMaxWidth(), onClick = { visible = false })
        }
    }
}

internal fun highlightMatches(value: String, term: String, accent: Color) = buildAnnotatedString {
    append(value)
    if (term.isBlank()) return@buildAnnotatedString
    val highlight = SpanStyle(color = accent, fontWeight = FontWeight.Bold, background = accent.copy(alpha = .09f))
    var at = value.indexOf(term, ignoreCase = true)
    while (at >= 0) {
        addStyle(highlight, at, at + term.length)
        at = value.indexOf(term, startIndex = at + term.length, ignoreCase = true)
    }
}
