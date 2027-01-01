package vade.ui.pages.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import vade.ui.app.LocalWorkspaceNotices
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vade.ui.ds.components.GlassCard
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageChevron
import vade.ui.pages.PageFixtureNote
import vade.ui.pages.PagePill
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageStatusCard
import vade.ui.pages.PageText
import vade.ui.pages.PageTone
import vade.ui.pages.PageTextButton

/**
 * 活动 · 时间线页（第 4B 棒）。
 *
 * 与旧 `destinations/ActivityScreen.kt` 的功能对照（详见本轮报告）：
 *  - 旧页三段「运行中 / 待审批 / 最近失败」的空态卡 → 本页是一条**统一的运行时间线**
 *    （每行带状态标签），运行中 / 已完成 / 失败 / 排队都能在同一处读到；
 *  - 旧页的用量面板 / 子代理面板依赖 `session/usage.get` 与 `subagent/list`（真 core），
 *    本棒不接真源、也不伪造数字：它们的位置留给时间线，真读数在第 5 棒接进 `ActivitySource`；
 *  - 旧页的加载 / 失败 / 空三态全部保留，且**互不借用文案**：
 *    [ActivityState.Loading] 画「正在读取」，[ActivityState.Empty] 画「读到空」，
 *    [ActivityState.Failed] 画「读失败 + 可重试」。
 *
 * 点击一行 = 就地展开明细（`emil`：同一层内的变化不做整页跳转；展开只动文字与箭头，
 * 不位移、不缩放）。展开状态按行 id 记，刷新后仍在的那几行保持展开。
 *
 * @param source 数据缝（本棒只有 [FakeActivitySource]）。
 * @param contentPadding 壳的浮层留白（顶栏 / 底栏），作为列表的 `contentPadding` 消费。
 * @param onScrollOffsetChange 真实滚动偏移上报（壳顶栏的大/小标题跟随它，与列表页同口径）。
 */
@Composable
fun ActivityPage(
    source: ActivitySource,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onScrollOffsetChange: ((Float) -> Unit)? = null,
) {
    val colors = VadeDesign.colors
    val state by source.activities.collectAsState()
    val workspace = vade.ui.app.LocalMiuixWorkspace.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val active = LocalWindowInfo.current.isWindowFocused
    var retryIndex by remember(source) { mutableStateOf(0) }
    var view by remember(source) { mutableStateOf(source.lastView) }
    var statusFilter by remember(source, view) { mutableStateOf<ActivityStatus?>(null) }
    var expanded by remember(source, view) { mutableStateOf<String?>(null) }
    var message by remember(source, view, active) { mutableStateOf<String?>(null) }
    var cancelling by remember(source, view, active) { mutableStateOf(false) }
    val confirm: (CancelTask) -> Unit = { request ->
        if (active && !cancelling) {
            cancelling = true
            message = "正在提交取消请求…"
            scope.launch {
                try { message = source.cancel(request) ?: "任务或连接已改变，请重新核对。" }
                finally { cancelling = false }
            }
        }
    }
    val visibleIds by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.map { it.key }.toSet() }
    }
    val retry: () -> Unit = {
        if (state is ActivityState.Failed) retryIndex++
        else if (active) scope.launch { source.refresh() }
    }

    // 首读：页面进来读一次（与 SessionsPage 的 `LaunchedEffect(source)` 同一条口径）。
    LaunchedEffect(source, active, retryIndex, view) {
        if (active) source.whileVisible(view)
    }
    val notices = LocalWorkspaceNotices.current
    val jump = notices?.jump
    LaunchedEffect(view) { listState.scrollToItem(0) }
    LaunchedEffect(source, view, jump, active) {
        if (!active || jump == null || notices == null || !source.views) return@LaunchedEffect
        if (view != ActivityView.RECENT) {
            view = ActivityView.RECENT
            return@LaunchedEffect
        }
        // A notice is an untrusted lookup hint, not a row or an automatic log/attachment read.
        source.refresh()
        val page = source.activities.first {
            it is ActivityState.Loaded && it.view == ActivityView.RECENT ||
                it is ActivityState.Empty || it is ActivityState.Failed
        } as? ActivityState.Loaded
        if (notices.jump !== jump) return@LaunchedEffect
        val index = page?.entries?.indexOfFirst { it.id == jump.id } ?: -1
        if (index >= 0 && page?.grant?.let(source::isCurrent) == true) {
            message = null
            statusFilter = null
            expanded = jump.id
            withFrameNanos { }
            if (notices.jump === jump && source.isCurrent(page.grant)) {
                // A notice always targets an unfiltered recent page. Account for the workspace status tabs.
                val firstTask = 2 + (if (workspace) 1 else 0) + page.runs.size
                listState.scrollToItem(firstTask + index)
            }
        } else {
            message = "这条任务不在最近 50 条中，或重读失败。请在全部任务中核对。"
        }
        notices.resolved(jump)
    }
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().background(colors.background),
        contentPadding = PaddingValues(
            start = VadeDesign.spacing.space16,
            end = VadeDesign.spacing.space16,
            top = contentPadding.calculateTopPadding() + VadeDesign.spacing.space8,
            bottom = contentPadding.calculateBottomPadding() + VadeDesign.spacing.space24,
        ),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        if (source.isFake) {
            item(key = "fixture-note", contentType = "note") { PageFixtureNote() }
        }

        if (source.views) {
            item(key = "views") { ActivityFilters(view) { view = it } }
            message?.let { note ->
                item(key = "notice") { PageText(note, style = VadeDesign.typography.caption) }
            }
        }
        when (val current = state) {
            ActivityState.Loading -> item(key = "loading", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Waiting,
                    title = "正在读取活动记录",
                    body = "正在与 Core 同步。",
                )
            }

            ActivityState.Empty -> item(key = "empty", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Empty,
                    title = when (view) {
                        ActivityView.RUNS -> "还没有子代理运行记录"
                        ActivityView.LIVE -> "没有进行中的任务"
                        ActivityView.RECENT -> "还没有已结束的任务"
                        ActivityView.TASKS -> "还没有任务记录"
                    },
                    actionLabel = if (!source.isFake) "刷新活动" else null,
                    onAction = if (!source.isFake) retry else null,
                    body = if (view == ActivityView.RUNS) "子代理的独立运行记录会显示在这里。"
                        else "可切换分类或刷新查看最新状态。",
                )
            }

            is ActivityState.Failed -> item(key = "failed", contentType = "status") {
                val retryable = current.retryable
                PageStatusCard(
                    icon = if (retryable) VadeIcons.Failed else VadeIcons.Pending,
                    title = "暂时无法读取活动记录",
                    body = if (retryable) "请确认连接后重试。" else "请核对 Core 版本和当前连接的访问权限。",
                    tone = if (retryable) PageTone.Danger else PageTone.Warning,
                    actionLabel = if (retryable) "重试" else null,
                    onAction = if (retryable) retry else null,
                )
            }

            is ActivityState.Loaded -> if (current.view == view) {
                item(key = "summary", contentType = "summary") {
                    ActivitySummary(view = view, counts = state.counts(),
                        total = current.entries.size + current.runs.size,
                        refresh = if (!source.isFake) retry else null)
                }
                if (workspace && current.entries.isNotEmpty()) item(key = "status-filter") {
                    val statuses = ActivityStatus.entries
                    vade.ui.app.WorkspaceTabs(
                        tabs = listOf("全部") + statuses.map { it.label() },
                        selectedTabIndex = statusFilter?.let { it.ordinal + 1 } ?: 0,
                        onTabSelected = { statusFilter = statuses.getOrNull(it - 1); expanded = null },
                        minWidth = 66.dp)
                }
                val matching = current.entries.filter { statusFilter == null || it.status == statusFilter }
                if (matching.isEmpty() && current.entries.isNotEmpty()) item { PageText("本页没有匹配的任务。") }
                items(current.runs, key = { "run:" + it.run.runId }, contentType = { "run" }) { run ->
                    val id = "run:" + run.run.runId
                    ActivityRunCard(source, run, active && id in visibleIds, expanded == id) {
                        expanded = if (expanded == id) null else id
                    }
                }
                items(
                    items = matching,
                    key = { "task:" + it.id },
                    contentType = { "activity-row" },
                ) { entry ->
                    ActivityRow(
                        entry = entry,
                        source = source,
                        cancelling = cancelling,
                        confirm = confirm,
                        visible = active && "task:" + entry.id in visibleIds,
                        expanded = entry.id == expanded,
                        onToggle = {
                            if (expanded != entry.id) notices?.read(entry.id)
                            expanded = if (expanded == entry.id) null else entry.id
                        },
                    )
                }
                if (current.view == ActivityView.RECENT && source.views) {
                    item(key = "history-visibility") { RecentVisibility(source, current) }
                }
                item(key = "pager") {
                    val grant = current.grant
                    if (grant != null) ActivityPager(source, current) { forward ->
                        if (active && !cancelling) scope.launch {
                            expanded = null
                            message = null
                            source.move(grant, forward)
                            listState.scrollToItem(0)
                        }
                    }
                }
            }
        }
    }
}

/** 顶部汇总：每个状态一枚药丸，数量为 0 的不画（0 不是信息，是噪音）。 */
@Composable
private fun ActivitySummary(view: ActivityView, counts: Map<ActivityStatus, Int>, total: Int, refresh: (() -> Unit)?) {
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        val palette = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
        val labels = listOf("本页记录" to total) + ActivityStatus.entries.mapNotNull {
            val count = counts[it] ?: 0
            if (count > 0) it.label() to count else null
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val minCell = 96.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = ((maxWidth + 8.dp) / (minCell + 8.dp)).toInt().coerceIn(1, labels.size)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.chunked(columns).forEachIndexed { row, group ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        group.forEachIndexed { index, (label, count) ->
                            top.yukonga.miuix.kmp.basic.Card(
                                modifier = Modifier.weight(1f),
                                colors = top.yukonga.miuix.kmp.basic.CardDefaults.defaultColors(
                                    color = palette.surface, contentColor = palette.onSurface),
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                PageText(label, style = VadeDesign.typography.caption)
                                top.yukonga.miuix.kmp.basic.Text(count.toString(),
                                    style = top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles.title2,
                                    color = if (row == 0 && index == 0) palette.primary else palette.onSurface)
                            }
                        }
                    }
                }
                if (refresh != null) PageTextButton("刷新活动", refresh, Modifier.align(Alignment.End))
            }
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = VadeDesign.spacing.space4),
        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageSectionLabel(text = if (view == ActivityView.RECENT) "最近结束 · 最多 50 条（$total）" else "本页 $total 条")
        if (refresh != null) PageTextButton("刷新活动", refresh)
        for (status in ActivityStatus.entries) {
            val count = counts[status] ?: 0
            if (count > 0) {
                PagePill(text = "${status.label()} $count", tone = status.tone())
            }
        }
    }
}

/**
 * 时间线一行：左侧轨道（状态点 + 连线）→ 玻璃卡（标题 / 副标题 / 状态药丸 / 时长）。
 *
 * 展开内容在卡内：步骤明细逐条列出（带时间与对错），失败原因单独一段危险色正文。
 * 没有更细的步骤时**明说**这一点 —— 空白的展开区会让人以为展开坏了。
 */
@Composable
private fun ActivityRow(
    entry: ActivityEntry,
    source: ActivitySource,
    cancelling: Boolean,
    confirm: (CancelTask) -> Unit,
    visible: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = VadeDesign.colors
    Row(Modifier.fillMaxWidth()) {
        // 轨道：状态点 + 一段竖线。竖线是固定长度而不是「撑满行高」——撑满需要 Intrinsic
        // 测量，展开长内容时会反复测量整棵子树（长列表下是白烧帧）。
        Column(
            modifier = Modifier.width(20.dp).padding(top = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(entry.status.dotColor()),
            )
            Box(
                Modifier
                    .width(1.dp)
                    .height(40.dp)
                    .background(colors.divider),
            )
        }
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        GlassCard(
            modifier = Modifier.weight(1f),
            onClick = onToggle,
            contentPadding = PaddingValues(
                horizontal = VadeDesign.spacing.space16,
                vertical = VadeDesign.spacing.space12,
            ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PageText(
                    text = entry.title,
                    modifier = Modifier.weight(1f),
                    style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(VadeDesign.spacing.space8))
                PagePill(text = entry.status.label(), tone = entry.status.tone())
                Spacer(Modifier.width(VadeDesign.spacing.space4))
                PageChevron(expanded = expanded)
            }

            val duration = observedElapsed(entry.clock, visible)?.let {
                vade.ui.pages.real.durationLabel(it, running = true)
            } ?: entry.durationLabel
            val meta = buildString {
                entry.progressPct?.let { append("进度 $it%") }
                if (duration.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(duration)
                }
                if (entry.summary.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(entry.summary)
                }
                if (entry.timeLabel.isNotBlank() && entry.clock == null) {
                    if (isNotEmpty()) append(" · ")
                    append(entry.timeLabel)
                }
            }
            if (meta.isNotEmpty()) {
                PageText(
                    text = meta,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VadeDesign.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }

            if (expanded) {
                Spacer(Modifier.height(VadeDesign.spacing.space12))
                if (entry.sessionTitle.isNotBlank()) {
                    DetailLine(label = "会话", value = entry.sessionTitle)
                }
                if (entry.toolCount > 0) {
                    DetailLine(label = "工具调用", value = "${entry.toolCount} 次")
                }
                entry.failureReason?.let { reason ->
                    PageText(
                        text = reason,
                        modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                        style = VadeDesign.typography.caption,
                        color = colors.danger,
                    )
                }
                if ((visible && source.views) || entry.logAvailable) {
                    val controls: @Composable () -> Unit = {
                        if (visible && source.views) TaskControls(source, entry, cancelling, confirm)
                        if (entry.logAvailable) ActivityLog(source, entry, visible)
                    }
                    if (vade.ui.app.LocalMiuixWorkspace.current) {
                        Column(Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) { controls() }
                    } else controls()
                }
                if (entry.steps.isNotEmpty()) {
                    PageText(
                        text = "步骤",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space12, bottom = VadeDesign.spacing.space4),
                        style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textSecondary,
                    )
                    entry.steps.forEach { step ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VadeIcon(
                                vector = if (step.ok) VadeIcons.Check else VadeIcons.Failed,
                                contentDescription = if (step.ok) "该步成功" else "该步失败",
                                size = 13.dp,
                                tint = if (step.ok) colors.success else colors.danger,
                            )
                            Spacer(Modifier.width(VadeDesign.spacing.space8))
                            PageText(
                                text = step.label,
                                modifier = Modifier.weight(1f),
                                style = VadeDesign.typography.caption,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(VadeDesign.spacing.space8))
                            PageText(
                                text = step.timeLabel,
                                style = VadeDesign.typography.micro,
                                color = colors.textDisabled,
                                maxLines = 1,
                            )
                        }
                    }
                } else if (entry.failureReason == null && !entry.logAvailable) {
                    PageText(
                        text = "此任务没有可查看的步骤或日志。",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                        style = VadeDesign.typography.micro,
                        color = colors.textDisabled,
                    )
                }
            }
        }
    }
}

/** 展开后的「字段：值」一行。 */
@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PageText(
            text = label,
            style = VadeDesign.typography.caption,
            color = VadeDesign.colors.textSecondary,
            maxLines = 1,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        PageText(
            text = value,
            style = VadeDesign.typography.caption,
            color = VadeDesign.colors.onSurface,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/** 状态 → 中文标签（唯一来源，页面与汇总药丸共用）。 */
internal fun ActivityStatus.label(): String = when (this) {
    ActivityStatus.Running -> "运行中"
    ActivityStatus.Queued -> "排队中"
    ActivityStatus.Completed -> "已完成"
    ActivityStatus.Failed -> "失败"
    ActivityStatus.Cancelled -> "已取消"
}

/** 状态 → 语义色调。 */
internal fun ActivityStatus.tone(): PageTone = when (this) {
    ActivityStatus.Running -> PageTone.Info
    ActivityStatus.Queued -> PageTone.Neutral
    ActivityStatus.Completed -> PageTone.Success
    ActivityStatus.Failed -> PageTone.Danger
    ActivityStatus.Cancelled -> PageTone.Neutral
}

/** 状态 → 时间线圆点颜色。 */
@Composable
internal fun ActivityStatus.dotColor(): Color {
    val colors = VadeDesign.colors
    return when (this) {
        ActivityStatus.Running -> colors.primary
        ActivityStatus.Queued -> colors.textDisabled
        ActivityStatus.Completed -> colors.success
        ActivityStatus.Failed -> colors.danger
        ActivityStatus.Cancelled -> colors.textDisabled
    }
}
