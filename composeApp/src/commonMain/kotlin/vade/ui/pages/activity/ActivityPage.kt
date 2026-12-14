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
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val active = LocalWindowInfo.current.isWindowFocused
    var retryIndex by remember(source) { mutableStateOf(0) }
    var expanded by remember(source) { mutableStateOf<String?>(null) }
    val visibleIds by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.map { it.key }.toSet() }
    }
    val retry: () -> Unit = {
        if (state is ActivityState.Failed) retryIndex++
        else if (active) scope.launch { source.refresh() }
    }

    // 首读：页面进来读一次（与 SessionsPage 的 `LaunchedEffect(source)` 同一条口径）。
    LaunchedEffect(source, active, retryIndex) {
        if (active) source.whileVisible()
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

        when (val current = state) {
            ActivityState.Loading -> item(key = "loading", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Waiting,
                    title = "正在读取活动记录",
                    body = "还没有结果。读取完成前不显示任何占位条目 ——「还没读到」不是「没有活动」。",
                )
            }

            ActivityState.Empty -> item(key = "empty", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Empty,
                    title = "还没有活动记录",
                    actionLabel = if (!source.isFake) "刷新活动" else null,
                    onAction = if (!source.isFake) retry else null,
                    body = "core 已成功返回，但时间线是空的。跑一次任务或调用一次工具后，记录会出现在这里。",
                )
            }

            is ActivityState.Failed -> item(key = "failed", contentType = "status") {
                val retryable = current.retryable
                PageStatusCard(
                    icon = if (retryable) VadeIcons.Failed else VadeIcons.Pending,
                    title = if (retryable) "读取活动记录失败" else "core 不支持活动记录",
                    body = if (retryable) {
                        "${current.message}。点下面的按钮再读一次；还是失败就把这句原话一起报上来。"
                    } else {
                        "${current.message}。重试不会变好 —— 这个 core 版本还没有这条读取方法。"
                    },
                    tone = if (retryable) PageTone.Danger else PageTone.Warning,
                    actionLabel = if (retryable) "重试" else null,
                    onAction = if (retryable) retry else null,
                )
            }

            is ActivityState.Loaded -> {
                item(key = "summary", contentType = "summary") {
                    ActivitySummary(counts = state.counts(), total = current.entries.size,
                        refresh = if (!source.isFake) retry else null)
                }
                items(
                    items = current.entries,
                    key = { "task:" + it.id },
                    contentType = { "activity-row" },
                ) { entry ->
                    ActivityRow(
                        entry = entry,
                        source = source,
                        visible = active && "task:" + entry.id in visibleIds,
                        expanded = entry.id == expanded,
                        onToggle = { expanded = if (expanded == entry.id) null else entry.id },
                    )
                }
                item(key = "tail", contentType = "tail") {
                    PageText(
                        text = "时间线只列 core 真的发出过的事件；没有发生的事不会补一行占位。",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                        style = VadeDesign.typography.micro,
                        color = colors.textDisabled,
                    )
                }
            }
        }
    }
}

/** 顶部汇总：每个状态一枚药丸，数量为 0 的不画（0 不是信息，是噪音）。 */
@Composable
private fun ActivitySummary(counts: Map<ActivityStatus, Int>, total: Int, refresh: (() -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = VadeDesign.spacing.space4),
        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageSectionLabel(text = "最近活动（$total）")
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

            val meta = buildString {
                entry.progressPct?.let { append("进度 $it%") }
                if (entry.durationLabel.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(entry.durationLabel)
                }
                if (entry.summary.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(entry.summary)
                }
                if (entry.timeLabel.isNotBlank()) {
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
                if (entry.logAvailable) ActivityLog(source, entry, visible)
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
                        text = "这条记录只有汇总，没有更细的步骤 —— 真源没有给出，这里也不补。",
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
