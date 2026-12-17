package vade.android.features.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.components.VadeAction
import vade.android.design.tokens.VadeDesign
import vade.ui.chat.*
import vade.ui.icon.VadeIcons

private fun Context.copyText(text: String) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Vade", text))
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun MessageRow(
    chat: ChatState, message: ChatMessage, ready: Boolean, canInspect: Boolean = true,
    onQuoteSource: (String) -> Unit,
) {
    val t = VadeDesign.tokens
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = remember(message) { message.toView() }
    val user = message.role == ChatRole.User
    val system = message.role == ChatRole.System
    var menu by remember { mutableStateOf(false) }
    var full by rememberSaveable(message.id) { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    val long = !message.isStreaming && (view.text.length > 4000 || view.text.count { it == '\n' } > 16)
    val position = chat.queuePosition(message.id)
    val editable = user && chat.canEditMessage(message.id)
    val canQuote = ready && (canInspect || message.quoteSource != null) &&
        chat.editingId == null && chat.canQuote(message.id)
    val allowEdit = editable && ready && chat.editingId == null && chat.uploadingCount == 0
    val labels = view.badges + listOfNotNull(
        when (message.state) {
            MessageState.Queued -> if (position > 0) "排队第 $position 位" else "排队中"
            MessageState.Failed -> if (user) "发送失败" else "生成失败"
            MessageState.Running -> "正在生成 · 已 ${view.text.codePointCount(0, view.text.length)} 字"
            MessageState.Cancelled -> "已取消"
            else -> null
        },
    )
    Column(
        Modifier.fillMaxWidth().semantics { isTraversalGroup = true },
        horizontalAlignment = if (user) Alignment.End else if (system) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Spacer(Modifier.size(t.metrics.strokeHairline).clearAndSetSemantics {
            contentDescription = if (user) "我" else if (system) "系统消息" else "助手"
        })
        val shape = RoundedCornerShape(t.radii.lg, t.radii.lg, t.radii.sm, t.radii.lg)
        val bubble = when {
            user -> Modifier.padding(start = t.spacing.space24).widthIn(max = t.metrics.navMaxWidth)
                .clip(shape).background(t.colors.surfaceElevated)
                .then(if (allowEdit || canQuote) Modifier.combinedClickable(
                    onClickLabel = "消息操作", onLongClickLabel = "消息操作",
                    onClick = { menu = true }, onLongClick = { menu = true },
                ) else Modifier)
                .padding(horizontal = t.spacing.space16, vertical = t.spacing.space12)
            system -> Modifier.padding(horizontal = t.spacing.space16, vertical = t.spacing.space4)
            else -> Modifier
        }
        Column(bubble.alpha(if (message.superseded) .8f else 1f),
            verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
            message.quote?.let { quote ->
                Column(Modifier.fillMaxWidth().heightIn(min = t.metrics.touchTargetMin)
                    .background(t.colors.accent.copy(alpha = .08f), RoundedCornerShape(t.radii.md))
                    .clickable(onClickLabel = "回到原消息") { onQuoteSource(quote.messageId) }
                    .padding(t.spacing.space12)) {
                    Text(if (quote.changed) "引用 · 原消息已变更" else "引用",
                        style = t.typography.caption, color = t.colors.accent)
                    Text(quote.text, style = t.typography.body, color = t.colors.textSecondary)
                }
            }
            if (view.text.isNotBlank()) SelectionContainer {
                if (long && !full) {
                    Text(view.text.take(1800), maxLines = 12, overflow = TextOverflow.Ellipsis,
                        style = t.typography.body, color = t.colors.textPrimary)
                } else if (user || system) {
                    Text(view.text, color = if (system) t.colors.textSecondary else t.colors.textPrimary,
                        style = if (system) t.typography.caption else t.typography.body)
                } else MarkdownBody(view.text, message.id, message.isStreaming)
            }
            if (long) ChatButton(if (full) "收起" else "展开全文", selected = full) { full = !full }
            message.parts.forEachIndexed { index, part ->
                if (part !is ContentPart.Text) AttachmentPart(message.id, index, part)
            }
        }
        if (!system || labels.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(t.spacing.space4)) {
                if (labels.isNotEmpty()) Text(labels.joinToString(" · "), Modifier.weight(1f, false)
                    .semantics { if (view.isError) liveRegion = LiveRegionMode.Assertive },
                    color = if (view.isError) t.colors.danger else t.colors.textSecondary, style = t.typography.caption)
                if (!message.isStreaming && !system) {
                    if (!user) VadeAction(VadeIcons.Copy, "复制回复", secondary = true) { context.copyText(message.projection) }
                    if (editable) VadeAction(VadeIcons.Compose, "编辑并重新发送", enabled = allowEdit, secondary = true) {
                        chat.startEdit(message.id)
                    }
                    if (chat.canRegenerate(message.id)) {
                        VadeAction(
                            VadeIcons.Refresh, if (view.isError) "重试生成" else "重新生成",
                            enabled = ready && !generating, secondary = !view.isError,
                        ) {
                            generating = true
                            scope.launch {
                                try { chat.regenerate(message.id) } finally { generating = false }
                            }
                        }
                    }
                    Box {
                        VadeAction(VadeIcons.More, "消息操作", secondary = true, selected = menu) { menu = true }
                        ChatMenu(menu, { menu = false }) {
                            ChatMenuAction("复制原文", onClick = {
                                menu = false
                                context.copyText(message.projection)
                            })
                            if (canQuote) ChatMenuAction("引用", onClick = {
                                menu = false
                                if (!chat.quote(message.id))
                                    Toast.makeText(context, "引用条件已变化，请重新选择", Toast.LENGTH_SHORT).show()
                            })
                            else if (chat.quoteCheckNotice == null && !chat.quoteSupported && message.bodyText.isNotBlank()) {
                                // A legacy Core receives only an excerpt explicitly inserted as editable text.
                                ChatMenuAction("摘录为纯文本", enabled = chat.editingId == null, onClick = {
                                    menu = false
                                    chat.updateDraft(quoteDraft(message.bodyText, chat.draft))
                                })
                            }
                            if (editable) {
                                ChatMenuAction("编辑并重新发送", enabled = allowEdit, onClick = {
                                    menu = false
                                    chat.startEdit(message.id)
                                })
                            }
                            if (position > 0) {
                                ChatMenuAction("取消排队", enabled = ready && !message.clientMsgId.isNullOrBlank() &&
                                    chat.queue.any { it.clientMsgId == message.clientMsgId && !it.turnId.isNullOrBlank() }, onClick = {
                                    menu = false
                                    message.clientMsgId?.let(chat::cancelQueued)
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownBody(text: String, messageId: String, streaming: Boolean) {
    val t = VadeDesign.tokens
    val context = LocalContext.current
    val live = remember(messageId, streaming) { if (streaming) StreamMarkdown() else null }
    val frame = remember(text, live) { live?.render(text) ?: MarkdownFrame(Markdown.parse(text)) }
    var link by remember(messageId, streaming) { mutableStateOf<String?>(null) }
    val open: ((String) -> Unit)? = if (streaming) null else { url -> link = url }
    Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        frame.blocks.forEach { block -> MarkdownBlock(block, open) }
        frame.literal?.let { Text(it, style = t.typography.body, color = t.colors.textPrimary) }
    }
    link?.let { url ->
        ChatDialog(
            title = "在浏览器中打开？",
            dismiss = { link = null },
            body = { SelectionContainer { Text(url) } },
            actions = {
                ChatButton("取消") { link = null }
                ChatButton("打开", primary = true) {
                    link = null
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    }.onFailure { Toast.makeText(context, "没有可用的浏览器", Toast.LENGTH_SHORT).show() }
                }
            },
        )
    }
}

/** Stable blocks keep the same instance as the tail grows. Live links remain inert. */
@Composable
private fun MarkdownBlock(block: MdBlock, open: ((String) -> Unit)?) {
    val t = VadeDesign.tokens
    val context = LocalContext.current
    when (block) {
        is MdBlock.Heading -> Inline(block.runs, if (block.level == 1) t.typography.title else t.typography.subtitle, open)
        is MdBlock.Paragraph -> {
            val table = remember(block) { parseTable(block.runs.joinToString("") { it.text }) }
            if (table == null) Inline(block.runs, t.typography.body, open)
            else Column(Modifier.horizontalScroll(rememberScrollState())) {
                table.forEachIndexed { row, cells ->
                    Row(Modifier.background(if (row % 2 == 0) t.colors.surface else t.colors.background)) {
                        cells.forEach { value ->
                            Text(value, Modifier.width(t.metrics.touchTargetMin * 3).padding(t.spacing.space8),
                                style = if (row == 0) t.typography.subtitle else t.typography.body)
                        }
                    }
                }
            }
        }
        is MdBlock.Bullets -> block.items.forEachIndexed { index, item ->
            Row(horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                Text(if (block.ordered) "${index + 1}." else "•", color = t.colors.textSecondary)
                Inline(item, t.typography.body, open)
            }
        }
        is MdBlock.Code -> Column(
            Modifier.fillMaxWidth().background(t.colors.surface, RoundedCornerShape(t.radii.md))
                .padding(horizontal = t.spacing.space12).padding(bottom = t.spacing.space12),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(block.lang.ifBlank { "代码" }, Modifier.weight(1f), maxLines = 1,
                    style = t.typography.caption, color = t.colors.textSecondary)
                VadeAction(VadeIcons.Copy, "复制代码", enabled = open != null, secondary = true) { context.copyText(block.code) }
            }
            Text(block.code, Modifier.horizontalScroll(rememberScrollState()),
                style = t.typography.body.copy(fontFamily = FontFamily.Monospace), color = t.colors.textPrimary)
        }
    }
}

@Composable
private fun Inline(runs: List<MdRun>, style: TextStyle, open: ((String) -> Unit)?) {
    val t = VadeDesign.tokens
    val content = buildAnnotatedString {
        runs.forEach { run ->
            val url = markdownUrl(run.link, open != null)
            val span = SpanStyle(
                color = if (url == null) t.colors.textPrimary else t.colors.accent,
                fontWeight = if (run.bold) FontWeight.Bold else null,
                fontStyle = if (run.italic) FontStyle.Italic else null,
                fontFamily = if (run.code) FontFamily.Monospace else null,
                textDecoration = if (url == null) null else TextDecoration.Underline,
            )
            withStyle(span) {
                if (url == null || open == null) append(run.text)
                else withLink(LinkAnnotation.Clickable(url) { open(url) }) { append(run.text) }
            }
        }
    }
    Text(content, style = style)
}
