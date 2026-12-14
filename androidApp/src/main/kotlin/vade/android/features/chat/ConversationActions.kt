package vade.android.features.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.tokens.VadeDesign
import vade.ui.chat.*

internal class ConversationActions(
    val outbox: TextOutbox,
    val find: () -> Unit,
    val onOpenAgents: (() -> Unit)?,
)

@Composable
internal fun PendingTexts(outbox: TextOutbox, ready: Boolean) {
    val t = VadeDesign.tokens
    val entries = outbox.entries
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(t.spacing.space12)) {
        Text("本次连接的待发消息 · 退出应用或切换配对后清除", style = t.typography.caption,
            color = t.colors.textSecondary)
        entries.forEachIndexed { index, row ->
            key(row.clientId) {
                Column(Modifier.padding(start = t.spacing.space24).widthIn(max = t.metrics.navMaxWidth)
                    .background(t.colors.surfaceElevated, RoundedCornerShape(t.radii.lg))
                    .padding(t.spacing.space12)) {
                    SelectionContainer { Text(row.text, style = t.typography.body, maxLines = 6, overflow = TextOverflow.Ellipsis) }
                    Text(when {
                        index > 0 && entries.first().state !in listOf(Delivery.Sending, Delivery.Waiting) -> "等待前一条处理"
                        else -> row.state.label
                    }, style = t.typography.caption, color = t.colors.textSecondary)
                    Row {
                        if (row.state.retryable) ChatButton("原消息重试", ready && !outbox.draining) {
                            outbox.retry(row.clientId)
                        }
                        if (row.state != Delivery.Sending) {
                            ChatButton(if (row.state == Delivery.Waiting) "取消待发" else "移除本地记录") {
                                outbox.discard(row.clientId)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class ConversationMatch(val key: String, val excerpt: String)

internal fun findMessages(rows: List<TranscriptRow>, query: String): List<ConversationMatch> {
    val term = query.trim()
    if (term.isBlank()) return emptyList()
    return rows.mapNotNull { row ->
        val text = (row as? TranscriptRow.Bubble)?.message?.projection ?: return@mapNotNull null
        val offset = text.indexOf(term, ignoreCase = true)
        if (offset < 0) return@mapNotNull null
        val start = text.offsetByCodePoints(offset, -minOf(32, text.codePointCount(0, offset)))
        val after = offset + term.length
        val end = text.offsetByCodePoints(after, minOf(64, text.codePointCount(after, text.length)))
        ConversationMatch(row.key, (if (start == 0) "" else "…") +
            text.substring(start, end).trim() + if (end == text.length) "" else "…")
    }
}

@Composable
internal fun FindInConversation(rows: List<TranscriptRow>, dismiss: () -> Unit, go: (String) -> Unit) {
    val t = VadeDesign.tokens
    var term by remember { mutableStateOf("") }
    val matches = remember(rows, term) { findMessages(rows, term) }
    var index by remember(term) { mutableIntStateOf(0) }
    val current = index.coerceAtMost(matches.lastIndex)
    ChatDialog(
        title = "在会话中查找",
        dismiss = dismiss,
        body = {
            ChatField(term, "搜索已加载的消息", { if (it.codePointCount(0, it.length) <= 200) term = it })
            if (current < 0) Text(if (term.isBlank()) "范围：当前会话已加载的消息" else "没有匹配的消息",
                style = t.typography.caption, color = t.colors.textSecondary)
            else {
                Text("第 ${current + 1} 条，共 ${matches.size} 条", style = t.typography.caption, color = t.colors.textSecondary)
                Text(matches[current].excerpt, style = t.typography.body)
                Row {
                    ChatButton("上一条", current > 0) { index = current - 1 }
                    ChatButton("下一条", current < matches.lastIndex) { index = current + 1 }
                }
            }
        },
        actions = {
            ChatButton("关闭", onClick = dismiss)
            ChatButton("定位", current >= 0, primary = true) { matches.getOrNull(current)?.let { go(it.key) } }
        },
    )
}
