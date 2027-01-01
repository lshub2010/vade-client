package vade.ui.pages.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import vade.ui.admin.AdminResult
import vade.ui.admin.MemoryCapacity
import vade.ui.admin.MemoryInspection
import vade.ui.admin.MemoryInspectionResult
import vade.ui.data.epochNowMs
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.PageFormCard
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton

@Composable
internal fun MemoryQuota(reader: MemoryInspection, version: Int, organize: () -> Unit) {
    var invoked by remember(reader) { mutableStateOf(false) }
    var refresh by remember(reader) { mutableIntStateOf(0) }
    var result by remember(reader, version, refresh) { mutableStateOf<AdminResult<MemoryCapacity>?>(null) }
    LaunchedEffect(reader, version, refresh, invoked) {
        if (invoked) result = reader.capacity()
    }
    val capacity = (result as? AdminResult.Ok)?.value
    PageFormCard {
        PageTextButton(if (invoked) "刷新容量" else "查看记忆容量", {
            if (invoked) refresh++ else invoked = true
        }, enabled = !invoked || result != null)
        if (invoked) PageText(capacity?.label ?: if (result == null) "正在查询容量…" else "当前管理面未能提供容量。",
            style = VadeDesign.typography.caption)
        if (capacity?.full == true) {
            PageText("全局容量已满。晋升或恢复记忆时，服务端可能归档其他记录。",
                color = VadeDesign.colors.warning, style = VadeDesign.typography.caption)
            PageTextButton("去整理全局记忆", organize)
        }
    }
}

@Composable
internal fun MemoryInspectionPanel(reader: MemoryInspection, row: MemoryItem) {
    var opened by remember(reader, row) { mutableStateOf(false) }
    var result by remember(reader, row) { mutableStateOf<AdminResult<MemoryInspectionResult>?>(null) }
    LaunchedEffect(reader, row, opened) {
        if (opened) result = reader.detail(row.id) else result = null
    }
    PageTextButton(if (opened) "收起详情" else "查看详情", { opened = !opened }, Modifier.padding(top = 8.dp))
    if (!opened) return
    val snapshot = (result as? AdminResult.Ok)?.value
    val item = snapshot?.item
    val caption = VadeDesign.typography.caption
    if (snapshot == null || item == null || item.text != row.text || item.namespace != row.namespace ||
        item.status != row.status.name.lowercase() || item.layer != row.layer.name.lowercase()) {
        PageText(if (result == null) "正在核对记录…" else "记录已变化或不可读取，请刷新列表。",
            style = caption, color = VadeDesign.colors.warning)
        return
    }
    // Deliberately no deep link, cross-record fetch, or Markdown/HTML execution.
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PageSectionLabel("记忆原文 · 只读")
        SelectionContainer { PageText(item.text, style = caption) }
        PageText("${item.id} · 命中 ${item.hit_count} 次", style = caption)
        val pointers = listOfNotNull(
            item.session_id?.takeIf { it.isNotBlank() }?.let { "会话 $it" },
            item.turn_id?.takeIf { it.isNotBlank() }?.let { "回合 $it" },
        )
        if (pointers.isNotEmpty()) PageText("来源：${pointers.joinToString(" · ")}", style = caption)
        if (item.supersedes.isNotEmpty()) PageText("直接替代：${item.supersedes.joinToString()}", style = caption)
        if (snapshot.chain.isNotEmpty()) {
            PageSectionLabel("关联记录 · 服务端顺序")
            val now = epochNowMs()
            snapshot.chain.forEach { reference ->
                val time = memoryTimeLabel(if (reference.createdAt in 1..9_999_999_999L)
                    reference.createdAt * 1000L else reference.createdAt, now)
                PageText("${reference.id} · ${memoryStatusText(reference.status)} · $time", style = caption)
            }
        }
    }
}

private fun memoryStatusText(value: String): String = when (value) {
    "active" -> "生效"
    "staging" -> "暂存"
    "superseded" -> "已被取代"
    "archived" -> "已归档"
    else -> "未知"
}
