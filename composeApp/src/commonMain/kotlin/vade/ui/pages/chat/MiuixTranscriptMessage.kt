package vade.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.chat.*

/** Only the opt-in desktop and Web hosts install the richer document renderer. */
internal val LocalWorkspaceDocument = staticCompositionLocalOf<(@Composable (String) -> Unit)?> { null }

@Composable
internal fun WorkspaceDocument(source: String) {
    val render = LocalWorkspaceDocument.current
    if (render != null) render(source) else SelectionContainer { Text(source) }
}

@Composable
internal fun OwnMessageBubble(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
        // Stock Card's default surfaceContainer equals the workspace canvas in both palettes.
        // Pick a real stock contrast pair, so the bubble is visible even for a one-word send.
        val colors = MiuixTheme.colorScheme
        Card(modifier = Modifier.widthIn(max = maxWidth * .87f),
            colors = CardDefaults.defaultColors(color = colors.secondaryVariant, contentColor = colors.onSecondaryVariant),
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
        }
    }
}

@Composable
internal fun MiuixTranscriptMessage(message: ChatMessage) {
    val body: @Composable () -> Unit = {
        message.parts.forEach { part ->
            when (part) {
                is ContentPart.Text -> WorkspaceDocument(part.text)
                is ContentPart.Image -> Text("图片：${part.name.take(255)}", style = MiuixTheme.textStyles.footnote1)
                is ContentPart.File -> Text("附件：${part.name.take(255)}", style = MiuixTheme.textStyles.footnote1)
            }
        }
        val status = when (message.state) {
            MessageState.Queued -> "排队中"
            MessageState.Failed -> "未完成"
            MessageState.Interrupted -> "已中断"
            MessageState.Cancelled -> "已取消"
            else -> null
        }
        if (status != null) Text(status, style = MiuixTheme.textStyles.footnote1)
    }
    if (message.role == ChatRole.User) OwnMessageBubble(body)
    else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(if (message.role == ChatRole.Assistant) "助理" else "系统",
            style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        body()
    }
}
