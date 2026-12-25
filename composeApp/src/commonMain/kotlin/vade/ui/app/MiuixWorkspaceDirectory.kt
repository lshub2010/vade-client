package vade.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import vade.ui.pages.chat.WorkspaceDocument
import top.yukonga.miuix.kmp.basic.TextField
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Composed above rail layout breakpoints so resizing doesn't change the selected workspace. */
@Composable
internal fun rememberWorkspaceDirectory(port: WorkspaceDirectoryPort?): WorkspaceDirectory {
    val directory = remember(port) { WorkspaceDirectory(port) }
    LaunchedEffect(directory) { directory.refresh() }
    DisposableEffect(directory) { onDispose { directory.retire() } }
    return directory
}

@Composable
internal fun MiuixWorkspaceChooser(directory: WorkspaceDirectory) {
    val state by directory.state.collectAsState()
    val scope = rememberCoroutineScope()
    var open by remember(directory) { mutableStateOf(false) }
    val index = (state as? DirectoryView.Ready)?.index
    val active = index?.choices?.firstOrNull { it.id == index.activeId }
    var name by remember(directory) { mutableStateOf("") }
    val showShared by directory.showShared.collectAsState()
    Button(
        onClick = { open = true }, minHeight = 44.dp, cornerRadius = 14.dp, insideMargin = PaddingValues(horizontal = 10.dp),
        modifier = Modifier.fillMaxWidth().miuixKeyboardFocusRing().semantics {
            contentDescription = if (active == null) "选择工作区" else "工作区：${active.title}"
        },
    ) {
        VadeIcon(VadeIcons.Folder, null, size = 18.dp, tint = MiuixTheme.colorScheme.primary)
        Text(if (showShared) "共享会话" else active?.title ?: "工作区",
            style = MiuixTheme.textStyles.body2,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp).offset(y = (-1).dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        VadeIcon(VadeIcons.ChevronDown, null, size = 16.dp, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
    if (!open) return
    OverlayDialog(show = true, title = "工作区", onDismissRequest = { open = false }, renderInRootScaffold = false) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (index != null) {
                if (index.choices.isEmpty()) Text("没有可用的工作区")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(index.choices, key = { it.id }) { row ->
                        val current = !showShared && row.id == active?.id
                        WorkspaceButton(text = (if (current) "当前 · " else "") + row.title,
                            enabled = !current && directory.mayChoose,
                            modifier = Modifier.fillMaxWidth().semantics { selected = current },
                            onClick = {
                                if (directory.state.value === state) scope.launch {
                                    if (row.id == active?.id) directory.setShared(false)
                                    else directory.choose(row.id)
                                    val now = directory.state.value as? DirectoryView.Ready
                                    if (now?.index?.activeId == row.id) open = false
                                }
                            })
                    }
                }
                if (directory.mayChoose) {
                    TextField(value = name, onValueChange = { if (it.length <= 100) name = it },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "新工作区名称" },
                        label = "新工作区名称", singleLine = true, cornerRadius = 14.dp,
                        insideMargin = androidx.compose.ui.unit.DpSize(14.dp, 10.dp))
                    WorkspaceButton(text = "创建工作区", enabled = validWorkspaceName(name),
                        modifier = Modifier.fillMaxWidth(),
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { scope.launch { directory.create(name); if (directory.state.value is DirectoryView.Ready) name = "" } })
                }
            } else DirectoryNotice(state) { scope.launch { directory.refresh() } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (index != null) WorkspaceButton(text = "查看共享会话", modifier = Modifier.weight(1f),
                    onClick = { directory.setShared(true); open = false })
                WorkspaceButton(text = "关闭", modifier = Modifier.weight(1f), onClick = { open = false })
            }
        }
    }
}

@Composable
internal fun MiuixWorkspaceArtifacts(directory: WorkspaceDirectory) {
    val state by directory.state.collectAsState()
    val scope = rememberCoroutineScope()
    val ready = state as? DirectoryView.Ready
    val doc by directory.document.collectAsState()
    val docError by directory.documentFailed.collectAsState()
    var open by remember(directory) { mutableStateOf(false) }
    var seenScope by remember(directory) { mutableStateOf<String?>(null) }
    Button(
        minHeight = 44.dp, minWidth = 44.dp, cornerRadius = 14.dp, insideMargin = PaddingValues(4.dp),
        modifier = Modifier.miuixKeyboardFocusRing().semantics { contentDescription = "工作区产物" },
        onClick = {
            open = true
            val current = (directory.state.value as? DirectoryView.Ready)?.index?.activeId
            seenScope = current
            if (current != null) scope.launch { directory.loadPage(0) }
        },
    ) {
        Text("产物", style = MiuixTheme.textStyles.body2, modifier = Modifier.offset(y = (-1).dp))
    }
    if (!open) return
    fun dismiss() { directory.closeDocument(); open = false }
    val active = ready?.index?.choices?.firstOrNull { it.id == ready.index.activeId }
    LaunchedEffect(open, active?.id) {
        if (active != null && seenScope != active.id) {
            seenScope = active.id
            directory.loadPage(0)
        }
    }
    OverlayDialog(show = true, title = doc?.title ?: "工作区产物", maxWidth = if (doc != null) 840.dp else 560.dp, onDismissRequest = ::dismiss, renderInRootScaffold = false) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (doc != null) {
                Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState())) {
                    doc?.let { WorkspaceDocument(it.content) }
                }
                WorkspaceButton(text = "返回产物列表", onClick = directory::closeDocument)
            } else if (ready == null) DirectoryNotice(state) { scope.launch { directory.refresh() } }
            else if (active == null) Text("请先选择工作区")
            else {
                if (docError) Text("未能打开文档，请重试。")
                Text(active.title, style = MiuixTheme.textStyles.body2)
                when {
                    ready.loadingProducts -> Text("正在读取产物…")
                    ready.productError -> {
                        Text("无法读取这个工作区的产物")
                        WorkspaceButton(text = "重新读取", onClick = { scope.launch { directory.loadPage(ready.offset) } })
                    }
                    ready.entries.isEmpty() -> Text("这个工作区还没有产物")
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ready.entries, key = { it.id }) { row ->
                            BasicComponent(
                                title = row.title,
                                summary = when (row.kind) {
                                    "document" -> "文档"
                                    "image" -> "图片"
                                    "code" -> "代码"
                                    "file" -> "文件"
                                    else -> row.kind
                                },
                                startAction = { VadeIcon(VadeIcons.PageFile, null, size = 22.dp, tint = MiuixTheme.colorScheme.primary) },
                                endActions = { VadeIcon(VadeIcons.ChevronRight, null, size = 18.dp, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                                onClick = { scope.launch { directory.openProduct(active.id, row) } },
                            )
                        }
                    }
                }
                WorkspaceActions {
                    if (ready.offset > 0 && !ready.loadingProducts) WorkspaceButton(text = "上一页",
                        onClick = { scope.launch { directory.loadPage(ready.offset - WorkspaceDirectory.PAGE_SIZE) } })
                    if (ready.more && ready.offset < 10000 && !ready.loadingProducts) WorkspaceButton(text = "下一页",
                        onClick = { scope.launch { directory.loadPage(ready.offset + WorkspaceDirectory.PAGE_SIZE) } })
                }
            }
            WorkspaceButton(text = "关闭", modifier = Modifier.fillMaxWidth(), onClick = ::dismiss)
        }
    }
}

@Composable
internal fun DirectoryNotice(view: DirectoryView, refresh: () -> Unit) {
    Text(when (view) {
        DirectoryView.Loading -> "正在读取工作区…"
        DirectoryView.Offline -> "尚未连接工作区"
        DirectoryView.Unsupported -> "当前 Core 不支持工作区目录"
        DirectoryView.Failed -> "工作区未确认，请重新读取"
        is DirectoryView.Ready -> return
    })
    if (view == DirectoryView.Failed) WorkspaceButton(text = "重新读取", onClick = refresh)
}
