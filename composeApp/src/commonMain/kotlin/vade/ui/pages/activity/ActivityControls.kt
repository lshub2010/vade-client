package vade.ui.pages.activity

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vade.ui.ds.components.GlassCard
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.*
import vade.ui.subagent.*

/** Available only inside the owning App. The shell checks the current session list before navigation. */
internal val LocalActivitySession = staticCompositionLocalOf<(suspend (ActivitySource, ActivityGrant, String) -> Boolean)?> { null }

@Composable
internal fun ActivityActions(content: @Composable () -> Unit) {
    if (vade.ui.app.LocalMiuixWorkspace.current) vade.ui.app.WorkspaceActions(content = content)
    else Row(Modifier.horizontalScroll(rememberScrollState())) { content() }
}

@Composable
internal fun ActivityFilters(current: ActivityView, change: (ActivityView) -> Unit) {
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        vade.ui.app.WorkspaceTabs(
            tabs = ActivityView.entries.map { it.label }, selectedTabIndex = current.ordinal,
            onTabSelected = { change(ActivityView.entries[it]) }, minWidth = 92.dp,
        )
        return
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        for (view in ActivityView.entries) {
            if (view == current) PagePill(view.label, PageTone.Info)
            else PageTextButton(view.label, { change(view) })
        }
    }
}

@Composable
internal fun ActivityPager(source: ActivitySource, page: ActivityState.Loaded, move: (Boolean) -> Unit) {
    if (!source.views || page.grant == null || (page.page == 1 && !page.hasMore)) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PageTextButton("上一页", { move(false) }, enabled = page.page > 1)
        PageText("第 ${page.page} 页", style = VadeDesign.typography.caption)
        PageTextButton("下一页", { move(true) }, enabled = page.hasMore)
    }
}

@Composable
internal fun ActivityLinks(source: ActivitySource, grant: ActivityGrant?, parent: String?, child: String?) {
    val navigate = LocalActivitySession.current ?: return
    if (grant == null || (parent.isNullOrBlank() && child.isNullOrBlank())) return
    key(grant, parent, child) {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var unavailable by remember { mutableStateOf(false) }
        fun open(id: String) {
            if (busy || !source.isCurrent(grant)) return
            busy = true
            unavailable = false
            scope.launch {
                try { unavailable = !navigate(source, grant, id) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { unavailable = true }
                finally { busy = false }
            }
        }
        ActivityActions {
            if (!parent.isNullOrBlank()) PageTextButton("打开所属会话", { open(parent) }, enabled = !busy)
            if (!child.isNullOrBlank() && child != parent)
                PageTextButton("打开子会话", { open(child) }, enabled = !busy)
        }
        if (unavailable) PageText("暂时无法打开。请核对连接、会话归档状态或待发送的附件。",
            style = VadeDesign.typography.caption, color = VadeDesign.colors.warning)
    }
}

@Composable
internal fun TaskControls(
    source: ActivitySource,
    entry: ActivityEntry,
    cancelling: Boolean,
    confirm: (CancelTask) -> Unit,
) {
    ActivityLinks(source, entry.grant, entry.sessionId, entry.childSessionId)
    val hint = vade.ui.app.LocalWorkspaceNotices.current?.hint(entry.id)
    if (entry.status == ActivityStatus.Cancelled) {
        val forced = hint?.state == vade.ui.protocol.TaskState.CANCELLED && hint.forced
        PageText(if (forced) "Core 已超时停止等待，无法确认执行端已停止。"
            else "Core 已标记取消，不代表执行端一定停止。",
            style = VadeDesign.typography.caption, color = VadeDesign.colors.warning)
    }
    if (entry.status == ActivityStatus.Failed && hint?.state == vade.ui.protocol.TaskState.FAILED) {
        hint.code?.let { PageText("错误码 $it", style = VadeDesign.typography.caption, color = VadeDesign.colors.danger) }
    }
    if (!entry.cancellable) return
    if (entry.acceptsMessages && vade.ui.app.LocalMiuixWorkspace.current) {
        key(entry.grant, entry.id, entry.childSessionId, entry.startedAt) { TaskMessage(source, entry) }
    }
    var request by remember(entry.grant, entry.id, entry.title, entry.startedAt) { mutableStateOf<CancelTask?>(null) }
    var stale by remember(entry.grant, entry.id) { mutableStateOf(false) }
    val pending = request
    if (pending == null) {
        PageTextButton("取消任务…", {
            request = source.reviewCancel(entry)
            stale = request == null
        }, enabled = !cancelling, dangerous = true)
    } else {
        PageText(pending.question, style = VadeDesign.typography.caption, color = VadeDesign.colors.danger)
        ActivityActions {
            PageTextButton("继续执行", { request = null })
            PageTextButton("确认取消任务", {
                request = null
                confirm(pending)
            }, enabled = !cancelling, dangerous = true)
        }
    }
    if (stale) PageText("任务状态已改变或尚在处理，请刷新。", style = VadeDesign.typography.caption)
}

private fun SubagentState.caption() = when (this) {
    SubagentState.SPAWNED -> "已创建"
    SubagentState.RUNNING -> "运行中"
    SubagentState.COMPLETED -> "已完成"
    SubagentState.FAILED -> "失败"
    SubagentState.CANCELLED -> "已取消"
    SubagentState.UNKNOWN -> "未知状态"
}

@Composable
internal fun ActivityRunCard(source: ActivitySource, record: ActivityRun, visible: Boolean,
                             expanded: Boolean, toggle: () -> Unit) {
    val run = record.run
    val colors = VadeDesign.colors
    val type = VadeDesign.typography
    GlassCard(modifier = Modifier.fillMaxWidth(), onClick = toggle, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PageText(run.label.ifBlank { run.runId }, Modifier.weight(1f),
                type.body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            PageText(run.state.caption(), style = type.caption,
                color = if (run.state == SubagentState.FAILED) colors.danger else colors.textSecondary)
            Spacer(Modifier.width(8.dp))
            PageChevron(expanded)
        }
        val elapsed = observedElapsed(record.clock, visible)
        val timed = if (elapsed == null) run else run.copy(durationMs = elapsed)
        PageText(durationText(timed), style = type.caption, color = colors.textSecondary)
        if (visible && expanded) {
            key(record.grant, run.runId, run.state, run.childSessionId) {
                RunDetail(source, record)
            }
        }
    }
}

@Composable
private fun RunDetail(source: ActivitySource, record: ActivityRun) {
    var loading by remember { mutableStateOf(true) }
    var detail by remember { mutableStateOf<SubagentRunView?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        loading = true
        detail = null
        try { detail = source.inspect(record) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { detail = null }
        finally { loading = false }
    }
    val type = VadeDesign.typography
    val colors = VadeDesign.colors
    val current = detail
    Spacer(Modifier.height(10.dp))
    when {
        loading -> PageText("正在读取运行记录…", style = type.caption)
        current == null -> PageText("当前连接无法核对此次运行。", style = type.caption, color = colors.warning)
        else -> {
            if (current.state != record.run.state) {
                PageText("最新状态：${current.state.caption()} · ${durationText(current)}", style = type.caption)
            }
            PageText("运行 ID · ${current.runId}", style = type.micro, color = colors.textSecondary)
            errorCell(current)?.let { PageText(it, style = type.caption, color = colors.danger) }
            PageText(PREVIEW_ONLY_NOTE, Modifier.padding(vertical = 6.dp), type.caption, color = colors.textSecondary)
            PageText(previewCell(current.resultPreview, current.resultChars).display())
            PageText("${charsCell(current.resultChars)} · ${digestText(current.resultDigest)}",
                style = type.micro, color = colors.textSecondary)
            val scoped = (source as? vade.ui.pages.real.RealActivitySource)?.runParent
            ActivityLinks(source, record.grant, current.parentSessionId.takeUnless { it == scoped },
                current.childSessionId?.takeUnless { it == current.parentSessionId })
        }
    }
    if (!loading) PageTextButton("刷新运行详情", { reload++ })
}

/** A local presentation change only; the task library and audit remain intact. */
@Composable
internal fun RecentVisibility(source: ActivitySource, page: ActivityState.Loaded) {
    val scope = rememberCoroutineScope()
    val notices = vade.ui.app.LocalWorkspaceNotices.current
    var review by remember(page.grant, page.entries) { mutableStateOf(false) }
    val type = VadeDesign.typography
    Column(Modifier.fillMaxWidth()) {
        if (page.entries.isNotEmpty()) {
            if (!review) PageTextButton("清空本地最近记录…", { review = true })
            else {
                PageText("在当前工作区隐藏这 ${page.entries.size} 条？Core 记录、任务日志和审计均会保留。",
                    style = type.caption)
                ActivityActions {
                    PageTextButton("保留记录", { review = false })
                    PageTextButton("确认隐藏", {
                        review = false
                        if (source.hideRecent(page)) page.entries.forEach { notices?.read(it.id) }
                    })
                }
            }
        }
        if (page.hiddenCount > 0) {
            PageTextButton("恢复显示已隐藏的 ${page.hiddenCount} 条", { scope.launch { source.restoreRecent(page) } })
        }
    }
}

/** Task messages target a reviewed child. RFC-0012 runs remain read-only. */
@Composable
private fun TaskMessage(source: ActivitySource, entry: ActivityEntry) {
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    if (!open) {
        PageTextButton("给子代理发消息", { open = true })
        return
    }
    PageText("发送到「${entry.title}」的子会话，作为新回合排队。", style = VadeDesign.typography.caption)
    top.yukonga.miuix.kmp.basic.TextField(
        value = draft, onValueChange = { if (it.length <= 2000) draft = it },
        label = "补充说明", enabled = !sending, maxLines = 4, modifier = Modifier.fillMaxWidth(),
    )
    notice?.let { PageText(it, style = VadeDesign.typography.caption) }
    ActivityActions {
        PageTextButton("收起", { open = false }, enabled = !sending)
        PageTextButton(if (sending) "发送中" else "发送到子会话", {
            if (!sending && draft.isNotBlank()) {
                val message = draft
                sending = true
                notice = null
                scope.launch {
                    try {
                        val result = source.sendToChild(entry, message)
                        notice = result?.label ?: "任务或连接已变更，请重新核对。"
                        if (result == ChildDelivery.Queued) draft = ""
                    } finally { sending = false }
                }
            }
        }, enabled = !sending && draft.isNotBlank())
    }
}
