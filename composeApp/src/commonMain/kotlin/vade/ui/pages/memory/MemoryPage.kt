package vade.ui.pages.memory

import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vade.ui.ds.components.GlassDialog
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageChip
import vade.ui.pages.PageDivider
import vade.ui.pages.PageFixtureNote
import vade.ui.pages.PageListCard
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
 *    （正文 / 标签 / 命名空间，大小写不敏感；见 [filterMemories]）；
 *  - 旧页的 promote / archive / restore 三动作 → 本棒换成「编辑 / 删除」两个动作
 *    （任务书要求），并由假源真实现。**注意**：真 core 没有 edit、也没有 delete
 *    端点（`PATCH` 是 405）；接真源时删除要映射为「归档 + 原因」，编辑不支持 ——
 *    页面底部的说明把这条约束写在用户看得见的地方，不让它只活在这段注释里；
 *  - 旧页的加载 / 空 / 401 / 403 / 传输失败 → [MemoryState] 四态，401 给绑定入口、
 *    只有传输失败给重试；
 *  - 旧页的「归档理由」输入框（core 必填 reason）→ 本页的删除确认对话框里同样要求
 *    一个理由，为空时**不发请求**并就地说明（与 core 的 300 字符上限一致）。
 *
 * 作为「我的」下的全屏子页打开时传 [onBack]。
 *
 * @param source 数据缝（本棒只有 [FakeMemorySource]）。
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
    val colors = VadeDesign.colors
    val state by source.memories.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var text by remember { mutableStateOf("") }
    var layer by remember { mutableStateOf<MemoryLayer?>(null) }
    var status by remember { mutableStateOf<MemoryStatus?>(null) }
    val query = remember(text, layer, status) { MemoryQuery(text = text, layer = layer, status = status) }

    // 编辑 / 删除的本地状态：同一时刻只允许一条（输入框是单实例，避免互相覆盖）。
    var editingId by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }
    var deletingId by remember { mutableStateOf<String?>(null) }
    var deleteReason by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf<String?>(null) }

    // 首读 + 换筛选 / 改搜索词。搜索打字带 200ms 防抖：每个键都打一次请求是白烧流量
    // （假源看不出来，真源会）。清空搜索立即读。
    LaunchedEffect(source, query) {
        if (text.isNotEmpty()) delay(200)
        source.refresh(query)
    }
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }

    val readOnly = state is MemoryState.Unauthorized ||
        (state as? MemoryState.Failed)?.readOnly == true
    val items = (state as? MemoryState.Loaded)?.items.orEmpty()
    val filtered = text.isNotBlank() || layer != null || status != null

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

            item(key = "search", contentType = "search") {
                PageSearchField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = "搜索正文、标签或命名空间",
                    enabled = !readOnly,
                )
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
                        FilterOption("全部", status == null) { status = null },
                        FilterOption("待定", status == MemoryStatus.Staging) { status = MemoryStatus.Staging },
                        FilterOption("生效", status == MemoryStatus.Active) { status = MemoryStatus.Active },
                        FilterOption("已归档", status == MemoryStatus.Archived) { status = MemoryStatus.Archived },
                        FilterOption("已被取代", status == MemoryStatus.Superseded) { status = MemoryStatus.Superseded },
                    ),
                )
            }

            when (val current = state) {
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
                        body = buildString {
                            append("记忆走的是管理面凭据（Bearer），与数据面配对是两套登录。")
                            append(if (onBindAdmin != null) "点下面的按钮去绑定管理面。" else "先回到「我的」→「绑定管理面」。")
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
                    if (items.isEmpty()) {
                        item(key = "empty", contentType = "status") {
                            PageStatusCard(
                                icon = VadeIcons.Empty,
                                title = if (filtered) "没有匹配的记忆" else "还没有记忆条目",
                                body = if (filtered) {
                                    "当前筛选下一条都没有。换一个层级 / 状态，或清空搜索再看 —— 这不是加载失败。"
                                } else {
                                    "core 已成功返回，记忆库是空的。跑几轮对话后 core 会抽取条目。"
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
                        items(items = items, key = { it.id }, contentType = { "memory-row" }) { item ->
                            MemoryRow(
                                item = item,
                                readOnly = readOnly,
                                editing = editingId == item.id,
                                editText = editText,
                                onEditTextChange = { editText = it },
                                onStartEdit = {
                                    editingId = item.id
                                    editText = item.text
                                    actionError = null
                                },
                                onCancelEdit = {
                                    editingId = null
                                    editText = ""
                                },
                                onSaveEdit = {
                                    val resolved = editText.trim()
                                    if (resolved.isEmpty()) {
                                        actionError = "正文不能为空：空记忆没有意义，也过不了管理面校验。"
                                    } else {
                                        scope.launch {
                                            source.updateText(item.id, resolved)
                                            editingId = null
                                            editText = ""
                                            source.refresh(query)
                                        }
                                    }
                                },
                                onDelete = {
                                    deletingId = item.id
                                    deleteReason = ""
                                    actionError = null
                                },
                            )
                        }
                    }
                    item(key = "tail", contentType = "tail") {
                        PageText(
                            text = "删除与编辑在假数据上即时生效。真 core 只有 promote / archive / restore，" +
                                "没有 edit、也没有 delete —— 接线时删除要带理由走归档，编辑这一项要撤掉，" +
                                "不能对着不存在的端点发请求。",
                            modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                            style = VadeDesign.typography.micro,
                            color = colors.textDisabled,
                        )
                    }
                }
            }

            actionError?.let { message ->
                item(key = "action-error", contentType = "error") {
                    PageText(
                        text = message,
                        modifier = Modifier.padding(top = VadeDesign.spacing.space4),
                        style = VadeDesign.typography.caption,
                        color = colors.danger,
                    )
                }
            }
        }

        // 删除确认：真 core 的归档必须带非空 reason，这里同一条纪律（空理由不发请求）。
        val target = deletingId?.let { id -> items.firstOrNull { it.id == id } }
        GlassDialog(
            visible = target != null,
            onDismissRequest = { deletingId = null },
            title = "删除这条记忆？",
            confirmText = "确认删除",
            dismissText = "取消",
            onConfirm = {
                val id = deletingId
                val reason = deleteReason.trim()
                when {
                    id == null -> Unit
                    reason.isEmpty() -> {
                        actionError = "删除必须填写理由（真 core 的归档会把空 reason 判为参数错误）。"
                        deletingId = null
                    }
                    else -> {
                        deletingId = null
                        scope.launch {
                            source.delete(id)
                            source.refresh(query)
                        }
                    }
                }
            },
        ) {
            if (target != null) {
                PageText(
                    text = target.text,
                    style = VadeDesign.typography.caption,
                    color = VadeDesign.colors.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.heightIn(min = VadeDesign.spacing.space8))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = VadeDesign.spacing.space12)
                        .clip(RoundedCornerShape(VadeDesign.radii.md))
                        .background(VadeDesign.colors.surfaceElevated.copy(alpha = 0.7f))
                        .heightIn(min = 44.dp)
                        .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
                ) {
                    if (deleteReason.isEmpty()) {
                        PageText(
                            text = "删除理由（必填，≤ 300 字符）",
                            style = VadeDesign.typography.body,
                            color = VadeDesign.colors.textDisabled,
                        )
                    }
                    BasicTextField(
                        value = deleteReason,
                        onValueChange = { deleteReason = it.take(300) },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = VadeDesign.typography.body.copy(color = VadeDesign.colors.onSurface),
                        cursorBrush = SolidColor(VadeDesign.colors.primary),
                        maxLines = 3,
                    )
                }
            }
        }
    }
}

/** 一排筛选药丸（横向可滚，数量多了不挤压标题）。 */
@Composable
private fun FilterBlock(label: String, options: List<FilterOption>) {
    Column(Modifier.fillMaxWidth()) {
        PageSectionLabel(text = label)
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
 * 一条记忆：正文 + 元信息 + 标签 + 动作（编辑 / 删除）。
 *
 * 编辑态是一条**就地**输入框（不在同一屏上叠第二层），保存 / 取消都在行内 ——
 * 用户改的是这一条，不该离开这一条。
 */
@Composable
private fun MemoryRow(
    item: MemoryItem,
    readOnly: Boolean,
    editing: Boolean,
    editText: String,
    onEditTextChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PagePill(text = item.layer.label(), tone = PageTone.Neutral)
            Spacer(Modifier.width(VadeDesign.spacing.space4))
            PagePill(text = item.status.label(), tone = item.status.tone())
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

        if (editing) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = VadeDesign.spacing.space8)
                    .clip(RoundedCornerShape(VadeDesign.radii.md))
                    .background(colors.surfaceElevated.copy(alpha = 0.7f))
                    .heightIn(min = 64.dp)
                    .padding(horizontal = VadeDesign.spacing.space12, vertical = VadeDesign.spacing.space8),
            ) {
                if (editText.isEmpty()) {
                    PageText(
                        text = "记忆正文",
                        style = VadeDesign.typography.body,
                        color = colors.textDisabled,
                    )
                }
                BasicTextField(
                    value = editText,
                    onValueChange = onEditTextChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = VadeDesign.typography.body.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    maxLines = 8,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = VadeDesign.spacing.space8),
                horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
            ) {
                PagePrimaryButton(label = "保存", onClick = onSaveEdit)
                PageTextButton(label = "取消", onClick = onCancelEdit)
            }
        } else {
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
            if (!readOnly) {
                Row(
                    modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                    horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                ) {
                    PageTextButton(label = "编辑", onClick = onStartEdit)
                    PageTextButton(label = "删除", onClick = onDelete, dangerous = true)
                }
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
