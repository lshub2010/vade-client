package vade.ui.pages.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import vade.ui.admin.MemoryDateRange
import vade.ui.admin.MemoryInspection
import vade.ui.data.epochNowMs
import kotlinx.coroutines.launch
import vade.ui.admin.adminUnauthorizedText
import vade.ui.ds.components.GlassDialog
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageChip
import vade.ui.pages.PageListCard
import vade.ui.pages.PageFixtureNote
import vade.ui.pages.PagePill
import vade.ui.pages.PagePrimaryButton
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageSearchField
import vade.ui.pages.PageStatusCard
import vade.ui.pages.PageSubpageHeader
import vade.ui.pages.PageText
import vade.ui.pages.PageTextButton
import vade.ui.pages.PageTone

/**
 * 记忆 · 列表页（第 4B 棒）。
 *
 * 与旧 `destinations/MemoryScreen.kt` 的对照：
 *  - 旧页的「层级」「状态」两排筛选 chip → 本页保留，并多了**文字搜索**
 *    （服务端关键词、精确命名空间和 UTC 创建时间范围）；
 *  - 旧页的 promote / archive / restore 三动作 → 本页同样只有这三个：
 *    暂存候选可晋升，全局和会话生效行可归档，已归档行仅可尝试恢复；
 *    归档沿用 core 的必填理由，弹层里空理由时确认按钮置灰、不发请求；
 *  - 旧页的加载 / 空 / 401 / 403 / 传输失败 → [MemoryState] 四态，401 给绑定入口、
 *    只有传输失败给重试；
 *  - 没有就地编辑、也没有物理删除：core 的 `PATCH` 是 405，`store.py` 从不 DELETE。
 *    页面底部的说明把这条现状写给用户，不让它只活在这段注释里。
 *
 * 作为「我的」下的全屏子页打开时传 [onBack]。
 *
 * @param source 当前管理面的记忆目录，换绑时重建页面。
 * @param onBack 非空 = 子页形态（画返回 + 标题）。
 * @param onBindAdmin 未授权卡上的「去绑定管理面」出口；`null` = 正文直接说路径。
 */
@Composable
fun MemoryPage(
    source: MemorySource,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onScrollOffsetChange: ((Float) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onBindAdmin: (() -> Unit)? = null,
) {
    key(source) {
        MemoryBrowser(source, modifier, contentPadding, onScrollOffsetChange, onBack, onBindAdmin)
    }
}

@Composable
private fun MemoryBrowser(
    source: MemorySource,
    modifier: Modifier,
    contentPadding: PaddingValues,
    onScrollOffsetChange: ((Float) -> Unit)?,
    onBack: (() -> Unit)?,
    onBindAdmin: (() -> Unit)?,
) {
    val colors = VadeDesign.colors
    val observed by source.memories.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var text by remember { mutableStateOf("") }
    var layer by remember { mutableStateOf<MemoryLayer?>(null) }
    var status by remember { mutableStateOf<MemoryStatus?>(null) }
    var namespace by remember { mutableStateOf("") }
    var days by remember { mutableStateOf(0) }
    var since by remember { mutableStateOf("") }
    var until by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var writing by remember { mutableStateOf(false) }
    val span = remember(days, since, until) { if (days < 0) MemoryDateRange.parse(since, until) else null }
    val invalidDate = days < 0 && span == null
    val from = remember(days, span, reload) { if (days > 0) epochNowMs() / 1000L - days * 86_400L else span?.start }
    val filters = MemoryQuery(text, layer, status, namespace, sinceSeconds = from, untilSeconds = span?.end)
    var cursors by remember(filters) { mutableStateOf(emptyList<String>()) }
    val query = filters.copy(cursor = cursors.lastOrNull())
    val state = when (val visible = observed) {
        is MemoryState.Loaded -> if (visible.query != null && visible.query != query) MemoryState.Loading else visible
        else -> visible
    }
    fun organize() {
        text = ""; namespace = ""; since = ""; until = ""; days = 0; status = MemoryStatus.Active; layer = MemoryLayer.Global
        cursors = emptyList()
        reload++
    }

    // 写动作的本地状态：同一时刻只允许一条（弹层是单实例，避免互相覆盖）。
    var archivingId by remember { mutableStateOf<String?>(null) }
    var archiveReason by remember { mutableStateOf("") }
    var promotingId by remember { mutableStateOf<String?>(null) }
    var restoringId by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionSuccess by remember { mutableStateOf<String?>(null) }

    // 首读 + 换筛选 / 改搜索词。搜索打字带 200ms 防抖：每个键都打一次请求是白烧流量
    // （假源看不出来，真源会）。清空搜索立即读。
    LaunchedEffect(source, query, reload, invalidDate) {
        archivingId = null; promotingId = null; restoringId = null; archiveReason = ""
        if (invalidDate) return@LaunchedEffect
        if (text.isNotEmpty() || namespace.isNotEmpty() || days < 0) delay(200)
        source.refresh(query)
        listState.scrollToItem(0)
    }
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }

    val readOnly = !source.writable || state is MemoryState.Unauthorized ||
        (state as? MemoryState.Failed)?.readOnly == true
    val items = if (invalidDate) emptyList() else (state as? MemoryState.Loaded)?.items.orEmpty()
    val filtered = text.isNotBlank() || namespace.isNotBlank() || days != 0 || layer != null || status != null

    /** 三个写动作共用的收尾：成功后重读当前筛选，失败把原因留在页面上（绝不静默吞掉）。 */
    fun submit(actionLabel: String, block: suspend () -> Unit) {
        if (readOnly || writing) return
        actionError = null
        actionSuccess = null
        writing = true
        scope.launch {
            try {
                block()
                actionSuccess = "管理面已确认$actionLabel。请以刷新后的列表为准。"
                // A successful write can reorder records or consume an ID. Retire old cursors.
                cursors = emptyList()
                reload++
            } catch (e: CancellationException) { throw e }
            catch (e: vade.ui.protocol.VadeException) {
                actionError = "$actionLabel 未确认：${e.message ?: "请刷新列表"}"
            } catch (_: Exception) {
                actionError = "$actionLabel 未确认，请先刷新列表。"
            } finally { writing = false }
            if (actionError != null) listState.scrollToItem(0)
        }
    }

    fun submitArchive(id: String) {
        val reason = archiveReason.trim()
        if (reason.isEmpty()) return
        archivingId = null
        archiveReason = ""
        submit(actionLabel = "归档") { source.archive(id, reason) }
    }

    fun submitPromote(id: String) {
        promotingId = null
        submit(actionLabel = "提升为全局") { source.promote(id) }
    }

    fun submitRestore(id: String) {
        restoringId = null
        submit(actionLabel = "恢复") { source.restore(id) }
    }

    Box(modifier.fillMaxSize().background(colors.background)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = VadeDesign.spacing.space16,
                end = VadeDesign.spacing.space16,
                top = contentPadding.calculateTopPadding() + VadeDesign.spacing.space8,
                bottom = contentPadding.calculateBottomPadding() + VadeDesign.spacing.space24,
            ),
            verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
        ) {
            if (onBack != null) {
                item(key = "header", contentType = "header") {
                    PageSubpageHeader(
                        title = "记忆",
                        onBack = onBack,
                        trailing = {
                            if (readOnly) PagePill(text = "只读", tone = PageTone.Warning)
                        },
                    )
                }
            }
            if (source.isFake) {
                item(key = "fixture-note", contentType = "note") { PageFixtureNote() }
            }

            (actionError ?: actionSuccess)?.let { message ->
                item(key = "action-notice", contentType = "notice") {
                    PageListCard {
                        PageText(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = VadeDesign.typography.caption,
                            color = if (actionError != null) colors.danger else colors.success)
                        PageTextButton("知道了", { actionError = null; actionSuccess = null })
                    }
                }
            }
            item(key = "search", contentType = "search") {
                PageSearchField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = "搜索记忆",
                    enabled = !writing && state !is MemoryState.Unauthorized,
                )
            }

            item(key = "memory-tools", contentType = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    vade.ui.app.WorkspaceActions {
                        PageTextButton(if (expanded) "收起筛选" else "更多筛选", { expanded = !expanded }, enabled = !writing)
                        PageTextButton("刷新", { cursors = emptyList(); reload++ }, enabled = !writing)
                        if (filtered) PageTextButton("重置", {
                            text = ""; layer = null; status = null; namespace = ""; since = ""; until = ""; days = 0
                        }, enabled = !writing)
                    }
                    if (expanded) {
                        PageSearchField(namespace, { namespace = it }, placeholder = "命名空间（精确匹配）",
                            modifier = Modifier.semantics { contentDescription = "记忆命名空间" }, enabled = !writing)
                        FilterBlock("创建时间", listOf(0, 1, 7, 30, 90, -1).map { n ->
                            val title = when (n) { -1 -> "自定义日期"; 0 -> "不限"; else -> "近 $n 天" }
                            FilterOption(title, days == n) { if (!writing) days = n }
                        })
                        if (days == -1) {
                            PageText("日期按 UTC 计算，包含截止当天；至少填一端。", style = VadeDesign.typography.caption)
                            PageSearchField(since, { since = it }, "从 YYYY-MM-DD 起",
                                modifier = Modifier.semantics { contentDescription = "记忆开始日 UTC" }, enabled = !writing)
                            PageSearchField(until, { until = it }, "至 YYYY-MM-DD 止",
                                modifier = Modifier.semantics { contentDescription = "记忆截止日 UTC" }, enabled = !writing)
                        }
                    }
                }
            }
            source.inspection?.let { reader ->
                item(key = "memory-quota", contentType = "quota") { MemoryQuota(reader, reload, ::organize) }
            }
            item(key = "layer-filter", contentType = "filters") {
                FilterBlock(
                    label = "层级",
                    options = listOf(
                        FilterOption("全部", layer == null) { layer = null },
                        FilterOption("会话", layer == MemoryLayer.Session) { layer = MemoryLayer.Session },
                        FilterOption("全局", layer == MemoryLayer.Global) { layer = MemoryLayer.Global },
                    ),
                )
            }
            item(key = "status-filter", contentType = "filters") {
                FilterBlock(
                    label = "状态",
                    options = listOf(
                        FilterOption("常规", status == null) { status = null },
                        FilterOption("暂存", status == MemoryStatus.Staging) { status = MemoryStatus.Staging },
                        FilterOption("生效", status == MemoryStatus.Active) { status = MemoryStatus.Active },
                        FilterOption("已归档", status == MemoryStatus.Archived) { status = MemoryStatus.Archived },
                        FilterOption("已被取代", status == MemoryStatus.Superseded) { status = MemoryStatus.Superseded },
                    ),
                )
            }

            if (invalidDate) item(key = "invalid-date") {
                PageText("请在更多筛选中填写有效日期，开始日不得晚于截止日。", color = colors.warning)
            } else when (val current = state) {
                MemoryState.Loading -> item(key = "loading", contentType = "status") {
                    PageStatusCard(
                        icon = VadeIcons.Waiting,
                        title = "正在读取记忆",
                        body = "正在从管理面读取记忆条目…",
                    )
                }

                is MemoryState.Unauthorized -> item(key = "unauthorized", contentType = "status") {
                    PageStatusCard(
                        icon = MetaIcons["lock"] ?: VadeIcons.Pending,
                        title = "未授权",
                        // 同 SkillsPage：共享文案，不各抄一份。
                        body = buildString {
                            append(adminUnauthorizedText(hasBindEntry = onBindAdmin != null))
                            if (current.detail.isNotBlank()) append("（管理面原话：${current.detail}）")
                        },
                        tone = PageTone.Warning,
                        actionLabel = if (onBindAdmin != null) "去绑定管理面" else null,
                        onAction = onBindAdmin,
                    )
                }

                is MemoryState.Failed -> item(key = "failed", contentType = "status") {
                    val retryable = current.retryable && !current.readOnly
                    PageStatusCard(
                        icon = if (current.readOnly) MetaIcons["lock"] ?: VadeIcons.Pending else VadeIcons.Failed,
                        title = if (current.readOnly) "只读" else "读取记忆失败",
                        body = if (current.readOnly) {
                            "管理面把当前会话判为只读，写操作已关闭。${current.message}"
                        } else if (retryable) {
                            "${current.message}。点下面的按钮再读一次。"
                        } else {
                            "${current.message}。重试不会变好，先按说明处理权限或配置。"
                        },
                        tone = if (current.readOnly) PageTone.Warning else PageTone.Danger,
                        actionLabel = if (retryable) "重试" else null,
                        onAction = if (retryable) {
                            { scope.launch { source.refresh(query) } }
                        } else {
                            null
                        },
                    )
                }

                is MemoryState.Loaded -> {
                    if (cursors.isNotEmpty() || current.next != null) item(key = "pages") {
                        vade.ui.app.WorkspaceActions {
                            PageTextButton("上一页", { cursors = cursors.dropLast(1) },
                                enabled = !writing && cursors.isNotEmpty())
                            PageText("第 ${cursors.size + 1} 页", style = VadeDesign.typography.caption)
                            val next = current.next
                            PageTextButton("下一页", { if (next != null && next !in cursors) cursors = cursors + next },
                                enabled = !writing && next != null && next !in cursors)
                        }
                        if (current.next?.let { it in cursors } == true)
                            PageText("管理面重复返回已有分页，请刷新。", color = colors.warning)
                    }
                    if (items.isEmpty()) {
                        item(key = "empty", contentType = "status") {
                            PageStatusCard(
                                icon = VadeIcons.Empty,
                                title = if (filtered) "没有匹配的记忆" else "还没有记忆条目",
                                body = if (filtered) {
                                    "当前筛选下一条都没有。换一个层级 / 状态，或清空搜索再看 —— 这不是加载失败。"
                                } else {
                                    "当前页没有记录。可切换到暂存查看候选，或刷新列表。"
                                },
                            )
                        }
                    } else {
                        item(key = "summary", contentType = "summary") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4),
                                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PageSectionLabel(text = "记忆（${items.size}）")
                                Spacer(Modifier.weight(1f))
                                if (filtered) PagePill(text = "已筛选", tone = PageTone.Info)
                            }
                        }
                        items(items = items, key = { "record:" + it.id }, contentType = { "memory-row" }) { item ->
                            val record: @Composable () -> Unit = {
                                MemoryRow(
                                    item = item,
                                    readOnly = readOnly || writing,
                                    inspection = source.inspection,
                                    onPromote = {
                                        actionError = null
                                        promotingId = item.id
                                    },
                                    onArchive = {
                                        actionError = null
                                        archiveReason = ""
                                        archivingId = item.id
                                    },
                                    onRestore = { actionError = null; restoringId = item.id },
                                )
                            }
                            if (vade.ui.app.LocalMiuixWorkspace.current) PageListCard { record() }
                            else record()
                        }
                    }
                    item(key = "tail", contentType = "tail") {
                        PageText(
                            text = "只有暂存候选能晋升。归档需填写理由；恢复受配额和遗忘规则限制。记忆原文不可编辑。",
                            modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                            style = VadeDesign.typography.micro,
                            color = colors.textDisabled,
                        )
                    }
                }
            }

        }

        // 归档确认：core 的 archive 必须带非空 reason。空理由时确认按钮置灰，
        // 连点都点不进去 —— 不让用户发出一次注定 400 的请求。
        val archiveTarget = archivingId?.let { id -> items.firstOrNull { it.id == id && it.canArchive } }
        GlassDialog(
            visible = archiveTarget != null,
            onDismissRequest = {
                archivingId = null
                archiveReason = ""
            },
            title = "归档这条记忆？",
        ) {
            if (archiveTarget != null) {
                PageText(
                    text = archiveTarget.text,
                    style = VadeDesign.typography.caption,
                    color = VadeDesign.colors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.heightIn(min = VadeDesign.spacing.space8))
                PageText(
                    text = "归档后停止召回，并保留记录。此操作不是物理删除。",
                    style = VadeDesign.typography.micro,
                    color = VadeDesign.colors.textDisabled,
                )
                Spacer(Modifier.heightIn(min = VadeDesign.spacing.space12))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(VadeDesign.radii.md))
                        .background(VadeDesign.colors.surfaceElevated.copy(alpha = 0.7f))
                        .heightIn(min = 44.dp)
                        .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
                ) {
                    if (archiveReason.isEmpty()) {
                        PageText(
                            text = "归档理由（必填，≤ 300 字符）",
                            style = VadeDesign.typography.body,
                            color = VadeDesign.colors.textDisabled,
                        )
                    }
                    BasicTextField(
                        value = archiveReason,
                        onValueChange = { archiveReason = it.take(300) },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "归档理由" },
                        textStyle = VadeDesign.typography.body.copy(color = VadeDesign.colors.onSurface),
                        cursorBrush = SolidColor(VadeDesign.colors.primary),
                        maxLines = 3,
                    )
                }
                if (archiveReason.isBlank()) {
                    PageText(
                        text = "填写理由后才能归档（core 侧 reason 必填）。",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space4),
                        style = VadeDesign.typography.micro,
                        color = VadeDesign.colors.textDisabled,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = VadeDesign.spacing.space20),
                    horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PageTextButton(
                        label = "取消",
                        onClick = {
                            archivingId = null
                            archiveReason = ""
                        },
                    )
                    PagePrimaryButton(
                        label = "确认归档",
                        enabled = !writing && !readOnly && archiveReason.isNotBlank(),
                        dangerous = true,
                        onClick = { submitArchive(archiveTarget.id) },
                    )
                }
            }
        }

        val restoreTarget = restoringId?.let { id -> items.firstOrNull { it.id == id && it.canRestore } }
        GlassDialog(
            visible = restoreTarget != null,
            onDismissRequest = { restoringId = null },
            title = "恢复这条记忆？",
        ) {
            if (restoreTarget != null) {
                PageText(restoreTarget.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                PageText("恢复后可能重新参与召回。容量不足时服务端可能归档其他条目；已遗忘的内容不能恢复。",
                    style = VadeDesign.typography.caption, color = colors.warning)
                vade.ui.app.WorkspaceActions(Modifier.padding(top = 16.dp)) {
                    PageTextButton("取消", { restoringId = null })
                    PagePrimaryButton("确认恢复", { submitRestore(restoreTarget.id) }, enabled = !writing && !readOnly)
                }
            }
        }
        // 晋升会消耗暂存 ID，可能与现有全局行合并。
        val promoteTarget = promotingId?.let { id -> items.firstOrNull { it.id == id && it.canPromote } }
        GlassDialog(
            visible = promoteTarget != null,
            onDismissRequest = { promotingId = null },
            title = "提升为全局？",
        ) {
            if (promoteTarget != null) {
                PageText(
                    text = promoteTarget.text,
                    style = VadeDesign.typography.caption,
                    color = VadeDesign.colors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.heightIn(min = VadeDesign.spacing.space8))
                PageText(
                    text = "候选将参与全局召回，可能与已有记录合并。容量不足时服务端可能归档其他条目。",
                    style = VadeDesign.typography.micro,
                    color = VadeDesign.colors.textDisabled,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = VadeDesign.spacing.space20),
                    horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space12, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PageTextButton(label = "取消", onClick = { promotingId = null })
                    PagePrimaryButton(
                        label = "确认提升",
                        enabled = !writing && !readOnly,
                        onClick = { submitPromote(promoteTarget.id) },
                    )
                }
            }
        }
    }
}

/** 一排筛选药丸（横向可滚，数量多了不挤压标题）。 */
@Composable
private fun FilterBlock(label: String, options: List<FilterOption>) {
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PageSectionLabel(label, Modifier.width(84.dp))
            vade.ui.app.WorkspaceTabs(
                tabs = options.map { it.label },
                selectedTabIndex = options.indexOfFirst { it.selected }.coerceAtLeast(0),
                onTabSelected = { options[it].onClick() }, modifier = Modifier.weight(1f),
                minWidth = if (label == "创建时间") 92.dp else 68.dp)
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        PageSectionLabel(text = label)
        Row(
            modifier = Modifier
                .fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(top = VadeDesign.spacing.space4),
            horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
        ) {
            options.forEach { option ->
                PageChip(
                    label = option.label,
                    selected = option.selected,
                    onClick = option.onClick,
                )
            }
        }
    }
}

/** 一个筛选选项。 */
private class FilterOption(
    val label: String,
    val selected: Boolean,
    val onClick: () -> Unit,
)

/**
 * 一条记忆：正文 + 元信息 + 标签 + 动作（提升 / 归档 / 恢复）。
 *
 * 动作按 core 真实可用的端点显示，不画做不到的入口：
 *  - 已归档 → 只有「恢复」（restore 无需理由）；
 *  - 暂存候选 → 提升为全局；生效 → 归档；已替代或未知 → 只读。
 */
@Composable
private fun MemoryRow(
    item: MemoryItem,
    readOnly: Boolean,
    inspection: MemoryInspection?,
    onPromote: () -> Unit,
    onArchive: () -> Unit,
    onRestore: () -> Unit,
) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PagePill(text = if (item.recognized) item.layer.label() else "未知记录", tone = PageTone.Neutral)
            Spacer(Modifier.width(VadeDesign.spacing.space4))
            if (item.recognized) PagePill(text = item.status.label(), tone = item.status.tone())
            Spacer(Modifier.weight(1f))
            val time = if (item.createdAtLabel.isNotBlank()) item.createdAtLabel else memoryTimeLabel(item.createdAt)
            if (time.isNotEmpty()) {
                PageText(
                    text = time,
                    style = VadeDesign.typography.micro,
                    color = colors.textDisabled,
                    maxLines = 1,
                )
            }
        }

        PageText(
            text = item.text.ifBlank { "（无正文）" },
            modifier = Modifier.padding(top = VadeDesign.spacing.space8),
            style = VadeDesign.typography.body,
            color = colors.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = buildString {
            if (item.namespace.isNotBlank()) append(item.namespace)
            if (item.createdAt > 0L && item.createdAtLabel.isBlank()) {
                append(if (isNotEmpty()) " · " else "")
                append(memoryTimeLabel(item.createdAt))
            }
        }
        if (meta.isNotBlank()) {
            PageText(
                text = meta,
                modifier = Modifier.padding(top = 2.dp),
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
                maxLines = 1,
            )
        }
        if (item.tags.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(top = VadeDesign.spacing.space4),
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4),
            ) {
                item.tags.forEach { tag ->
                    PagePill(text = tag, tone = PageTone.Info)
                }
            }
        }
        if (inspection != null && item.recognized) MemoryInspectionPanel(inspection, item)
        if (!readOnly && (item.canPromote || item.canArchive || item.canRestore)) {
            Row(
                modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
            ) {
                if (item.canRestore) PageTextButton(label = "恢复", onClick = onRestore)
                if (item.canPromote) PageTextButton(label = "提升为全局", onClick = onPromote)
                if (item.canArchive) PageTextButton(label = "归档", onClick = onArchive, dangerous = true)
            }
        }
    }
}

/** 状态 → 语义色调。 */
internal fun MemoryStatus.tone(): PageTone = when (this) {
    MemoryStatus.Staging -> PageTone.Info
    MemoryStatus.Active -> PageTone.Success
    MemoryStatus.Archived -> PageTone.Neutral
    MemoryStatus.Superseded -> PageTone.Warning
}
