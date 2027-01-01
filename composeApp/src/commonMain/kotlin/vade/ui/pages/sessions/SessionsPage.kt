package vade.ui.pages.sessions

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import vade.ui.app.LocalWorkspaceMode
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassCard
import vade.ui.ds.components.GlassIconButton
import vade.ui.ds.components.GlassTopBar
import vade.ui.ds.motion.VadeMotion
import vade.ui.ds.motion.rememberReducedMotion
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.meta.MetaColors
import vade.ui.data.epochNowMs
import vade.ui.pages.real.RealSessionsSource
import vade.ui.pages.real.RealSessionsSource.View
import kotlin.math.roundToInt

/**
 * 会话 · 列表页（第 3A 棒）。
 *
 * 与旧 `destinations/SessionsScreen.kt` 的功能一一对应（见 batch-results 报告里的对照表）：
 * 列表项（标题 / 摘要 / 时间 / 未读数）、点击进详情、长按开分组菜单、双栏选中高亮、新建、
 * 搜索入口、空态、加载态、错误态、未配对态、假数据横幅、分组可折叠。
 *
 * ## 状态怎么画
 *
 * 每种状态只显示一处说明和一个主要操作，避免窄侧栏同时出现重复横幅和卡片：
 *  - [SessionsState.Loading] → 骨架屏（**不**画「还没有会话」）；
 *  - [SessionsState.Empty] → 单栏使用引导卡；双栏保留顶部简短提示，由主工作区提供新建入口；
 *  - [SessionsState.Failed] → 失败卡 + 说明；可重试时才显示重试按钮；
 *  - [SessionsState.Unpaired] → 配对引导卡（首次运行 / 凭据被拒两套文案）。
 *
 * ## 长按
 *
 * 行与**组头**都能长按：行上报 [GroupMenuTarget]（带会话），组头上报不带会话的
 * 组级菜单。菜单本体在 `GroupMenu.kt`，锚点是**这一行/这一头此刻的窗口矩形**
 * （`RowBounds`，普通引用，不写快照 —— 滚动时每帧每行写快照是旧实现的性能缺陷）。
 *
 * @param source 会话列表数据源。
 * @param selectedId 双栏时被选中的会话 id。
 * @param twoPane 双栏（只有双栏才画选中高亮：单栏时详情是压在列表上的下一层，高亮没有意义）。
 * @param onOpen 点一行。
 * @param onNewSession 外部的新建入口；`null` = 直接用 [SessionsSource.newSession]。
 * @param onSearch 外部搜索入口；`null` = 在当前页面搜索。
 * @param onPair 未配对状态的配对入口；`null` = 不画配对按钮（宿主还没有配对流程）。
 * @param groupActions 分组写动作；`null` = 尝试从 [source] 里取（假源自己实现了它）。
 */
@Composable
fun SessionsPage(
    source: SessionsSource,
    modifier: Modifier = Modifier,
    selectedId: String? = null,
    twoPane: Boolean = false,
    /**
     * 是否画本页自己的玻璃顶栏。`false` = 宿主外壳已经有统一顶栏（第 4A 棒起 `VadeApp`
     * 用这一档：搜索 / 新建 / 返回 / 面板开关全在壳顶栏上，页面不再叠第二条标题栏）。
     */
    showHeader: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * 列表的滚动位置（px，向上为负 → 调用方按 0 处理）。
     *
     * 壳顶栏靠它决定「大标题 ↔ 小标题」。传 `null` = 本页不报告（独立渲染的展厅场景）。
     * 用回调而不是从外面塞一个 `ScrollState`：页面内部的 `LazyListState` 才是真值，
     * 外部持有的那个对 LazyColumn 恒为 0，接上去就是假联动。
     */
    onScrollOffsetChange: ((Float) -> Unit)? = null,
    onOpen: (SessionItem) -> Unit = {},
    onNewSession: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onPair: (() -> Unit)? = null,
    groupActions: SessionGroupActions? = null,
    autoRefresh: Boolean = true,
) {
    val controls = LocalSessionControls.current?.takeIf { it.source === source }
    val real = controls?.source
    val view = real?.view
    val archive = view == View.Archive
    val live by source.sessions.collectAsState()
    val archived = real?.archive?.collectAsState()?.value
    val state = if (archive) archived ?: SessionsState.Loading else live
    val scope = rememberCoroutineScope()
    val actions = if (controls?.readOnly == true) null else groupActions ?: (source as? SessionGroupActions)
    val groups = (state as? SessionsState.Loaded)?.groups.orEmpty()
    val timeOrder = real != null && view != View.Groups
    val displayed = remember(groups, timeOrder) {
        if (timeOrder) recentGroups(groups, epochNowMs()) else groups
    }
    LaunchedEffect(real, archive, controls?.owner) {
        if (archive && real != null && controls?.owner != null) real.loadArchive()
    }

    // 首读：页面不知道自己被谁包着，进来就读一次（与旧 loader 的 start() 同一语义）。
    if (autoRefresh) LaunchedEffect(source) { source.refresh() }

    var menuTarget by remember(source, controls?.owner, view, controls?.readOnly) {
        mutableStateOf<GroupMenuTarget?>(null)
    }
    var collapsed by remember(source, view) { mutableStateOf<Set<String>>(emptySet()) }
    var searchOpen by remember { mutableStateOf(false) }

    val unpaired = state is SessionsState.Unpaired
    val newSession: () -> Unit = {
        if (onNewSession != null) {
            onNewSession()
        } else {
            scope.launch { source.newSession() }
        }
    }
    val retry: () -> Unit = {
        scope.launch { if (archive && real != null) real.loadArchive() else source.refresh() }
    }

    Box(modifier.fillMaxSize().background(VadeDesign.colors.background)) {
        Column(Modifier.fillMaxSize().padding(contentPadding)) {
            if (showHeader) {
                GlassTopBar(
                    title = PAGE_TITLE,
                    modifier = Modifier.padding(
                        horizontal = VadeDesign.spacing.space12,
                        vertical = VadeDesign.spacing.space8,
                    ),
                    actions = {
                        GlassIconButton(
                            onClick = { if (onSearch != null) onSearch() else searchOpen = true },
                            size = 40.dp,
                        ) {
                            VadeIcon(
                                vector = VadeIcons.Search,
                                contentDescription = SEARCH_LABEL,
                                size = 20.dp,
                                tint = VadeDesign.colors.onSurface,
                            )
                        }
                        GlassIconButton(
                            onClick = newSession,
                            enabled = !unpaired && controls?.readOnly != true,
                            size = 40.dp,
                        ) {
                            VadeIcon(
                                vector = VadeIcons.Compose,
                                contentDescription = NEW_SESSION_LABEL,
                                size = 20.dp,
                                tint = if (unpaired) VadeDesign.colors.textDisabled else VadeDesign.colors.onSurface,
                            )
                        }
                    },
                )
            }

            if (real != null) SessionFilters(real, retry)
            if (state is SessionsState.Loading || state is SessionsState.Loaded ||
                (state is SessionsState.Empty && !archive && twoPane)
            ) {
                ListStatusBanner(state = state, fixture = source.isFake)
            }

            when (val current = state) {
                SessionsState.Loading -> SkeletonList(Modifier.fillMaxSize())

                SessionsState.Empty -> if (archive) BodyCard(
                    modifier = Modifier.fillMaxSize(),
                    icon = VadeIcons.Archive,
                    title = "暂无已归档会话",
                    body = "归档不会结束或删除会话。",
                ) else if (!twoPane) BodyCard(
                    modifier = Modifier.fillMaxSize(),
                    icon = VadeIcons.Chat,
                    title = EMPTY_CARD_TITLE,
                    body = EMPTY_CARD_BODY,
                    actionLabel = NEW_SESSION_ACTION.takeUnless { controls?.readOnly == true },
                    onAction = newSession.takeUnless { controls?.readOnly == true },
                )

                is SessionsState.Failed -> BodyCard(
                    modifier = Modifier.fillMaxSize(),
                    icon = if (current.kind == FailureKind.Unsupported) VadeIcons.Pending else VadeIcons.Failed,
                    title = if (current.kind == FailureKind.Unsupported) UNSUPPORTED_TITLE else FAILED_TITLE,
                    body = current.recoveryHint(),
                    actionLabel = if (current.kind == FailureKind.Read && current.retryable) RETRY else null,
                    onAction = if (current.kind == FailureKind.Read && current.retryable) retry else null,
                )

                is SessionsState.Unpaired -> BodyCard(
                    modifier = Modifier.fillMaxSize(),
                    icon = if (current.lostRealData) VadeIcons.Refresh else VadeIcons.Person,
                    title = if (current.lostRealData) UNPAIRED_LOST_TITLE else UNPAIRED_FIRST_TITLE,
                    body = if (current.lostRealData) UNPAIRED_LOST_BODY else UNPAIRED_FIRST_BODY,
                    actionLabel = if (onPair != null) {
                        if (current.lostRealData) REPAIR else PAIR
                    } else {
                        null
                    },
                    onAction = onPair,
                )

                is SessionsState.Loaded -> SessionsList(
                    groups = displayed,
                    folders = if (timeOrder) groups else null,
                    selectedId = selectedId,
                    twoPane = twoPane,
                    collapsed = collapsed,
                    onToggleCollapse = { id ->
                        collapsed = if (id in collapsed) collapsed - id else collapsed + id
                    },
                    onOpen = onOpen,
                    onLongPressSession = { session, group, anchor ->
                        menuTarget = GroupMenuTarget(session = session, group = group, anchor = anchor)
                    },
                    onLongPressGroup = { group, anchor ->
                        menuTarget = GroupMenuTarget(session = null, group = group, anchor = anchor)
                    },
                    onScrollOffsetChange = onScrollOffsetChange,
                )
            }
        }

        GroupMenuHost(
            target = menuTarget,
            groups = groups,
            actions = actions,
            onDismiss = { menuTarget = null },
        )

        SearchEntrySheet(
            visible = searchOpen, state = state, isDemo = source.isFake,
            onOpen = onOpen, onDismiss = { searchOpen = false },
        )
    }
}

/**
 * 已加载状态的列表。分组 + 行都在同一个 [LazyColumn] 里，`key` 稳定
 * （`hdr-<groupId>` / 会话 id / `tail`），所以刷新时行不会整批重建、滚动位置不丢。
 */
@Composable
private fun SessionsList(
    groups: List<SessionGroup>,
    folders: List<SessionGroup>?,
    selectedId: String?,
    twoPane: Boolean,
    collapsed: Set<String>,
    onToggleCollapse: (String) -> Unit,
    onOpen: (SessionItem) -> Unit,
    onLongPressSession: (SessionItem, SessionGroup?, IntRect) -> Unit,
    onLongPressGroup: (SessionGroup, IntRect) -> Unit,
    modifier: Modifier = Modifier,
    onScrollOffsetChange: ((Float) -> Unit)? = null,
) {
    // 列表自己的状态才是真值：外部的 ScrollState 对 LazyColumn 恒为 0。
    val listState = rememberLazyListState()
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            // 显式 Float：snapshotFlow 会按表达式推断成 Int，collect 到 (Float)->Unit 上就报类型不符。
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = VadeDesign.spacing.space4,
            bottom = VadeDesign.spacing.space24,
        ),
    ) {
        groups.forEach { group ->
            // 组头与行声明各自的 contentType：两种骨架混在一条列表里，不分开就没法复用。
            item(key = "hdr-${group.id}", contentType = "session-group-header") {
                GroupHeader(
                    group = group,
                    collapsed = group.id in collapsed,
                    onToggle = { onToggleCollapse(group.id) },
                    onLongPress = if (folders == null) { { anchor -> onLongPressGroup(group, anchor) } } else null,
                )
            }
            if (group.id !in collapsed) {
                if (group.sessions.isEmpty()) {
                    item(key = "empty-${group.id}", contentType = "group-empty") {
                        GroupEmptyRow(group = group)
                    }
                }
                items(group.sessions, key = { "row-" + it.id }, contentType = { "session-row" }) { session ->
                    val folder = if (folders == null) group else groupOf(session, folders)
                    SessionRow(
                        session = session,
                        selected = twoPane && session.id == selectedId,
                        group = folder,
                        onClick = { onOpen(session) },
                        onLongPress = { anchor -> onLongPressSession(session, folder, anchor) },
                    )
                }
            }
        }
        item(key = "tail") { Spacer(Modifier.height(VadeDesign.spacing.space16)) }
    }
}

/** 组头：图标（有就画）+ 名称 + 数量 + 折叠箭头。整行可点 = 折叠/展开，长按 = 组级菜单。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupHeader(
    group: SessionGroup,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onLongPress: ((IntRect) -> Unit)?,
) {
    val reduced = rememberReducedMotion()
    val bounds = remember { RowBounds() }
    val angle by animateFloatAsState(
        targetValue = if (collapsed) -90f else 0f,
        animationSpec = VadeMotion.tween(durationMs = if (reduced) 0 else VadeMotion.StandardMs),
        label = "groupChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .rowBounds(bounds)
            .combinedClickable(onClick = onToggle, onLongClick = onLongPress?.let { open -> { open(bounds.value) } })
            .padding(
                start = VadeDesign.spacing.space16,
                end = VadeDesign.spacing.space16,
                top = VadeDesign.spacing.space12,
                bottom = VadeDesign.spacing.space4,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = MetaIcons[group.iconName.orEmpty()]
        if (icon != null) {
            VadeIcon(
                vector = icon,
                contentDescription = null,
                size = 14.dp,
                tint = groupColorOr(group, VadeDesign.colors.textSecondary),
            )
            Spacer(Modifier.width(VadeDesign.spacing.space8))
        }
        Text(
            text = group.title,
            color = VadeDesign.colors.textSecondary,
            style = VadeDesign.typography.micro.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(VadeDesign.spacing.space8))
        Text(
            text = "${group.sessions.size}",
            color = VadeDesign.colors.textDisabled,
            style = VadeDesign.typography.micro,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        VadeIcon(
            vector = VadeIcons.ChevronDown,
            contentDescription = if (collapsed) EXPAND_LABEL else COLLAPSE_LABEL,
            size = 14.dp,
            tint = VadeDesign.colors.textDisabled,
            modifier = Modifier.graphicsLayer { rotationZ = angle },
        )
    }
}

/** 空分组占位：一条折叠起来的分组不该看起来像加载失败。 */
@Composable
private fun GroupEmptyRow(group: SessionGroup) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = VadeDesign.spacing.space16 + 24.dp,
                end = VadeDesign.spacing.space16,
                top = VadeDesign.spacing.space8,
                bottom = VadeDesign.spacing.space8,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (group.isDefault) "未分组的会话会出现在这里" else "这个分组还没有会话",
            color = VadeDesign.colors.textDisabled,
            style = VadeDesign.typography.caption,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 一行会话：组色点 →（置顶）（归档）→ 标题 + 时间 → 摘要 + 未读数。
 *
 * 信息顺序沿用旧实现的裁决（未读/置顶在标题之前），但摘要是**第二行**：
 * 旧实现只有单行、摘要一律不画（当时真源没有 preview），本棒要求「标题 + 最后消息摘要」，
 * 所以摘要为空串时**不占位**（不画一条空白预览 —— 那是凭空造内容）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SessionRow(
    session: SessionItem,
    selected: Boolean,
    group: SessionGroup?,
    onClick: () -> Unit,
    onLongPress: (IntRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bounds = remember { RowBounds() }
    val workspace = LocalWorkspaceMode.current != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = VadeDesign.spacing.space8)
            .then(if (workspace) Modifier.heightIn(min = 68.dp) else Modifier.height(SESSION_ROW_HEIGHT))
            .rowBounds(bounds)
            .clip(RoundedCornerShape(if (selected) VadeDesign.radii.md else VadeDesign.radii.sm))
            .background(
                if (selected) {
                    VadeDesign.colors.primary.copy(alpha = if (VadeDesign.isDark) 0.16f else 0.12f)
                } else {
                    Color.Transparent
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = { onLongPress(bounds.value) })
            .padding(start = VadeDesign.spacing.space4, end = VadeDesign.spacing.space12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupDot(group)
        if (session.pinned) {
            VadeIcon(
                vector = VadeIcons.Pin,
                contentDescription = PINNED_LABEL,
                size = 13.dp,
                tint = VadeDesign.colors.primary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space4))
        }
        if (session.archived) {
            VadeIcon(
                vector = VadeIcons.Archive,
                contentDescription = ARCHIVED_LABEL,
                size = 13.dp,
                tint = VadeDesign.colors.textSecondary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space4))
        }
        Column(Modifier.weight(1f).padding(start = VadeDesign.spacing.space4)
            .padding(vertical = if (workspace) 10.dp else 0.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (session.closed) "已结束 · ${session.title}" else session.title,
                    modifier = Modifier.weight(1f),
                    color = VadeDesign.colors.onSurface,
                    style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = if (workspace) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session.updatedLabel.isNotEmpty()) {
                    Spacer(Modifier.width(VadeDesign.spacing.space8))
                    Text(
                        text = session.updatedLabel,
                        color = VadeDesign.colors.textSecondary,
                        style = VadeDesign.typography.micro,
                        maxLines = 1,
                    )
                }
            }
            if (session.preview.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = session.preview,
                    color = VadeDesign.colors.textSecondary,
                    style = VadeDesign.typography.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (session.unreadCount > 0) UnreadBadge(session.unreadCount)
        if (LocalSessionControls.current?.source?.localUnread?.contains(session.id) == true) {
            Box(Modifier.padding(horizontal = 4.dp).size(8.dp).clip(CircleShape)
                .background(VadeDesign.colors.primary).semantics { contentDescription = "已标为未读（本次连接）" })
        }
        SessionMore(session)
    }
}

/** 组色点：固定 24dp 槽位，让「有组 / 无组」两行的标题起点对齐；颜色只认合法 `#RRGGBB`。 */
@Composable
private fun GroupDot(group: SessionGroup?) {
    Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
        if (group != null) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(groupColorOr(group, VadeDesign.colors.textDisabled))
                    .semantics { contentDescription = "分组：${group.title}" },
            )
        }
    }
}

/** 组色：非法或缺省时退到 [fallback]，绝不编一个颜色出来。 */
private fun groupColorOr(group: SessionGroup, fallback: Color): Color {
    val hex = group.colorHex ?: return fallback
    return if (MetaColors.isValid(hex)) MetaColors.parse(hex) else fallback
}

/** 未读数徽标（`>99` 显示 `99+`；语义里带上数字，读屏能听见计数）。 */
@Composable
private fun UnreadBadge(count: Int) {
    Box(
        Modifier
            .padding(start = VadeDesign.spacing.space8)
            .clip(RoundedCornerShape(VadeDesign.radii.full))
            .background(VadeDesign.colors.primary)
            .padding(horizontal = VadeDesign.spacing.space8, vertical = 2.dp)
            .semantics { contentDescription = "未读 $count 条" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 99) "99+" else "$count",
            color = VadeDesign.colors.onPrimary,
            style = VadeDesign.typography.micro,
            maxLines = 1,
        )
    }
}

/**
 * 骨架屏：6 条占位行。**没有**脉冲动画 —— 静止的骨架已经表达了「还在读」，而一个一直在
 * 呼吸的效果在大列表上就是白烧帧（emil：高频、长驻的动画要能不画就不画）。
 */
@Composable
private fun SkeletonList(modifier: Modifier) {
    Column(
        modifier = modifier.padding(
            horizontal = VadeDesign.spacing.space16,
            vertical = VadeDesign.spacing.space8,
        ),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4),
    ) {
        repeat(6) { index ->
            Row(
                Modifier.fillMaxWidth().height(SESSION_ROW_HEIGHT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(VadeDesign.colors.surfaceElevated),
                )
                Spacer(Modifier.width(VadeDesign.spacing.space12))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBar(if (index % 2 == 0) 0.62f else 0.44f, 12.dp)
                    SkeletonBar(if (index % 3 == 0) 0.4f else 0.72f, 9.dp)
                }
            }
        }
    }
}

@Composable
private fun SkeletonBar(widthFraction: Float, height: Dp) {
    Box(
        Modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .clip(RoundedCornerShape(VadeDesign.radii.sm))
            .background(VadeDesign.colors.surfaceElevated),
    )
}

/** 空 / 失败 / 未配对三种「整页说明」共用的卡片。 */
@Composable
private fun BodyCard(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(modifier.padding(VadeDesign.spacing.space24), contentAlignment = Alignment.Center) {
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(VadeDesign.spacing.space24),
        ) {
            VadeIcon(vector = icon, contentDescription = null, size = 28.dp, tint = VadeDesign.colors.textSecondary)
            Spacer(Modifier.height(VadeDesign.spacing.space12))
            Text(
                text = title,
                color = VadeDesign.colors.onSurface,
                style = VadeDesign.typography.subtitle,
                maxLines = 2,
            )
            Spacer(Modifier.height(VadeDesign.spacing.space8))
            Text(
                text = body,
                color = VadeDesign.colors.textSecondary,
                style = VadeDesign.typography.caption,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(VadeDesign.spacing.space16))
                GlassButton(onClick = onAction) {
                    Text(
                        text = actionLabel,
                        color = VadeDesign.colors.onPrimary,
                        style = VadeDesign.typography.subtitle,
                    )
                }
            }
        }
    }
}

/**
 * 行长按锚点 / 组头锚点的持有者：一个**普通引用**，绝不写快照状态。
 *
 * 滚动 / 惯性时每一可见行的窗口矩形每帧都在变 —— 那里若是 `mutableStateOf`，就是
 * 「每帧 × 可见行数」次快照写入，而唯一的消费者是「长按」（一次交互最多一次）。
 * 与旧实现 `SessionRowBounds` 同一模板（那次性能审查 H3 的结论）。
 */
internal class RowBounds {
    var value: IntRect = IntRect.Zero
        private set

    fun update(rect: IntRect) {
        if (rect != value) value = rect
    }
}

/** 布局后把本节点的窗口矩形记进 [bounds]（不读写任何快照状态）。 */
internal fun Modifier.rowBounds(bounds: RowBounds): Modifier =
    onGloballyPositioned { coords ->
        val origin = coords.localToRoot(Offset.Zero)
        bounds.update(
            IntRect(
                left = origin.x.roundToInt(),
                top = origin.y.roundToInt(),
                right = (origin.x + coords.size.width).roundToInt(),
                bottom = (origin.y + coords.size.height).roundToInt(),
            ),
        )
    }

// --- 文案与尺寸 ----------------------------------------------------------------------

internal const val PAGE_TITLE: String = "会话"
internal const val SEARCH_LABEL: String = "搜索会话"
internal const val NEW_SESSION_LABEL: String = "新建会话"
internal const val NEW_SESSION_ACTION: String = "新建会话"

internal const val EMPTY_CARD_TITLE: String = "还没有会话"
internal const val EMPTY_CARD_BODY: String = "新建一个会话，开始第一轮对话。"

internal const val PINNED_LABEL: String = "已置顶"
internal const val ARCHIVED_LABEL: String = "已归档"
internal const val EXPAND_LABEL: String = "展开分组"
internal const val COLLAPSE_LABEL: String = "折叠分组"

/** 行高 64dp：两行（15sp 标题 + 13sp 摘要）在 56dp 下会贴边（旧实现 56dp 只有一行）。 */
internal val SESSION_ROW_HEIGHT = 64.dp
