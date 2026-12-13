package vade.ui.pages.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton

/** Only mounted by an explicitly opened, visible row in the active workspace. */
@Composable
internal fun ActivityLog(source: ActivitySource, entry: ActivityEntry, visible: Boolean) {
    var opened by remember(source, entry.grant, entry.id) { mutableStateOf(false) }
    val logToggle = remember(source, entry.grant, entry.id) { FocusRequester() }
    PageTextButton(if (opened) "收起日志" else "查看日志", onClick = { opened = !opened },
        modifier = Modifier.focusRequester(logToggle))
    if (!opened || !visible) return
    key(source, entry.id, entry.grant) { OpenActivityLog(source, entry, logToggle) }
}

@Composable
private fun OpenActivityLog(source: ActivitySource, entry: ActivityEntry, logToggle: FocusRequester) {
    var window by remember { mutableStateOf(LogWindow()) }
    var following by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf(true) }
    val scroll = rememberLazyListState()
    val colors = VadeDesign.colors
    val type = VadeDesign.typography
    LaunchedEffect(attempt) {
        error = false
        try {
            error = !followActivityTail(source, entry, paused = { !following }) {
                window = it
                pending = false
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = true
        } finally {
            pending = false
        }
    }
    LaunchedEffect(window.cursor, following, window.rows) {
        if (following && window.rows.isNotEmpty()) scroll.scrollToItem(window.rows.lastIndex)
    }
    fun latest() {
        // The one-shot jump/retry action is about to disappear. Move focus synchronously
        // to the same row's persistent toggle only on this explicit user action, never
        // on incoming log data, scroll, refresh completion, or an unrelated editor event.
        logToggle.requestFocus()
        pending = true
        following = true
        attempt++
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        PageTextButton(
            if (following) "暂停跟随" else "恢复跟随",
            onClick = { if (window.unseen || error) latest() else following = !following },
            enabled = !pending && !window.eof && !error && window.cursor != null,
        )
        if (window.unseen) PageTextButton("有新日志，跳到最新", ::latest, enabled = !pending)
        else if (error || window.cursor == null && !pending && !window.eof) PageTextButton("重新读取", ::latest)
    }
    val note = when {
        error -> "无法继续读取，请检查连接和访问权限。"
        pending -> "正在读取最近的日志"
        window.unseen -> "已暂停，当前内容和阅读位置保持不变。"
        window.eof -> "已读到日志末尾"
        window.cursor == null -> "未提供续读位置"
        window.rows.isEmpty() -> "暂时没有输出"
        else -> "仅保留最近 200 行，最多 64 KiB"
    }
    PageText(note, style = type.micro, color = if (error) colors.danger else colors.textSecondary)
    if (window.lost) PageText("部分日志已丢失", style = type.micro, color = colors.danger)
    if (window.clipped) PageText("已截断，当前只显示日志尾部", style = type.micro, color = colors.textSecondary)
    if (window.rows.isNotEmpty()) {
        LazyColumn(
            state = scroll,
            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(184.dp).background(colors.background),
            contentPadding = PaddingValues(8.dp),
        ) {
            items(window.rows) { row ->
                PageText(row, style = type.caption.copy(fontFamily = FontFamily.Monospace))
            }
        }
    }
}

/** A suspended read is cancelled when the row/tab leaves composition, including while following.
 * No history backlog is fetched on resume. The first request always asks for the latest bounded tail. */
internal suspend fun followActivityTail(
    source: ActivitySource,
    entry: ActivityEntry,
    paused: () -> Boolean,
    render: (LogWindow) -> Unit,
): Boolean {
    var window = LogWindow()
    var initial = true
    while (true) {
        val result = withTimeoutOrNull(8_000) { source.logTail(entry, window.cursor) } ?: return false
        if (!initial && result.lines.isNotEmpty() && result.cursor == window.cursor) return false
        window = window.append(result, paused = !initial && paused())
        render(window)
        initial = false
        if (window.eof || window.unseen || window.cursor == null) return true
        delay(500)
    }
}
