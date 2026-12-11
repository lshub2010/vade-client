package vade.ui.pages.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import vade.ui.ds.tokens.VadeDesign

/**
 * 正文 Markdown 的**唯一入口**。
 *
 * 不重写解析、不另抄一份 `AnnotatedString` 构造：直接复用 `vade.ui.chat.MarkdownView`
 * 的 `MarkdownText`（它对 `source` 做了 `remember` 缓存，流式时不会每帧重新 parse 全文）。
 *
 * 颜色由调用方按语义传（正文 / 失败红 / 灰化的旧版本），默认取设计系统的 `onSurface`。
 * 代码块 / 链接的次要色仍来自旧渲染器的皮肤令牌（那是被复用组件内部的事，本页不碰皮肤）。
 *
 * @param onCopyCode 代码块右上角的复制动作（FR-8.29）。`null` = 不画按钮；调用方通常传
 *   `LocalClipboardManager.setText` 的薄封装，本层只转交。
 */
@Composable
fun MarkdownBlock(
    source: String,
    modifier: Modifier = Modifier,
    color: Color = VadeDesign.colors.onSurface,
    baseSize: Int = 15,
    onCopyCode: ((String) -> Unit)? = null,
) {
    vade.ui.chat.MarkdownText(
        source = source,
        modifier = modifier,
        color = color,
        baseSize = baseSize,
        onCopyCode = onCopyCode,
    )
}
