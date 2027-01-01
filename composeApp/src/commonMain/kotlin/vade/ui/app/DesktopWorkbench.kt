package vade.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import top.yukonga.miuix.kmp.basic.Text
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.components.GlassBottomBar
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

// Four routes, not four new panes. Loading styles never calls reveal() or changes dock layout.
internal val primaryPanes = VadeAppTabs.indices.map(::desktopPaneForTab)
private val toolPanes = DockPane.entries.filterNot { it in primaryPanes }

// Measure the outer workspace before chrome or inset padding. The keyboard, drop target,
// route guards and rendered panes must all agree on which panes are currently visible.
internal fun desktopDockSupportsColumns(width: Dp, height: Dp) = width >= 960.dp && height >= 640.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopWorkbench(
    dock: DesktopDockState,
    status: String,
    connected: Boolean,
    newEnabled: Boolean,
    onNew: () -> Unit,
    onSearch: () -> Unit,
    tools: @Composable RowScope.() -> Unit = {},
    content: @Composable (DockPane) -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val columns = desktopDockSupportsColumns(maxWidth, maxHeight)
    val shortWindow = maxHeight < 500.dp
    val compact = maxWidth < 340.dp + 160.dp * LocalDensity.current.fontScale
    val colors = VadeDesign.colors
    val saved = rememberSaveableStateHolder()
    val paneRects = remember { mutableMapOf<DockPane, Rect>() }
    var dragging by remember { mutableStateOf<DockPane?>(null) }
    var over by remember { mutableStateOf<DockPane?>(null) }
    val style = LocalAppearance.current?.bar ?: NavigationStyle.FloatingBlur
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        GlassSurface(
            modifier = Modifier.padding(horizontal = 12.dp),
            shape = RoundedCornerShape(VadeDesign.radii.lg),
            contentPadding = PaddingValues(horizontal = 10.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!compact) {
                    WorkspaceMark(30.dp)
                    Spacer(Modifier.width(6.dp))
                    DockText("Vade 工作台", strong = true)
                    Spacer(Modifier.width(12.dp))
                }
                Box(Modifier.size(6.dp).background(
                    if (connected) colors.success else colors.textDisabled, RoundedCornerShape(4.dp),
                ))
                Spacer(Modifier.width(5.dp))
                Text(status, Modifier.weight(1f), color = colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = VadeDesign.typography.caption)
                DockAction("搜索", VadeIcons.Search, iconOnly = compact, onClick = onSearch)
                DockAction("新建", VadeIcons.Plus, enabled = newEnabled, iconOnly = compact, onClick = onNew)
                tools()
                val presets = listOf(
                    "标准布局" to DockLayout.Default, "任务布局" to DockLayout.TaskFocus, "仅对话" to DockLayout.EmptyChat,
                )
                DockMenu("布局", VadeIcons.Grid, presets.map { (label, value) ->
                    DockOption(label) { dock.preset(value) }
                }, iconOnly = compact)
            }
        }
        FlowRow(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 4.dp)
                .then(if (shortWindow) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            toolPanes.forEach { pane ->
                val shown = pane in dock.layout.visible
                val active = pane == dock.selected
                Row(
                    Modifier.clip(RoundedCornerShape(7.dp)).background(
                        if (active) colors.primary.copy(alpha = .15f) else if (shown) colors.surface else Color.Transparent,
                    ).selectable(active, role = Role.Tab) { dock.reveal(pane) }
                        .heightIn(min = 33.dp).padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val tint = if (active) colors.primary else if (shown) colors.onSurface else colors.textSecondary
                    VadeIcon(pane.icon(), null, size = 15.dp, tint = tint)
                    Text(pane.label, color = tint, style = VadeDesign.typography.caption, maxLines = 1)
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
            val single = dock.maximized ?: dock.selected.takeIf { !columns }
            val visible = if (single != null) listOf(single) else dock.layout.visible
            val currentVisible by rememberUpdatedState(visible)
            val pane: @Composable (DockPane, Modifier) -> Unit = { id, modifier ->
                key(id) {
                    val bring = remember { BringIntoViewRequester() }
                    LaunchedEffect(dock.selected, dock.focusRequest) {
                        if (dock.selected == id) {
                            withFrameNanos { }
                            bring.bringIntoView()
                        }
                    }
                    DockFrame(
                        id, dock, dragging == id, over == id, single != null,
                        modifier.bringIntoViewRequester(bring).onGloballyPositioned { paneRects[id] = it.boundsInRoot() },
                        onDragStart = { dragging = id; over = null },
                        onDragTo = { point ->
                            over = currentVisible.firstOrNull { other -> other != id && paneRects[other]?.contains(point) == true }
                        },
                        onDragEnd = { apply ->
                            if (apply) over?.let { dock.swap(id, it) }
                            over = null; dragging = null
                        },
                    ) { saved.SaveableStateProvider(id.name) { content(id) } }
                }
            }
            if (single != null) pane(single, Modifier.fillMaxSize()) else {
                val indices = dock.layout.columns.indices.filter { dock.layout.columns[it].isNotEmpty() }
                val widthUnits = indices.sumOf { dock.layout.widths[it] }
                val workWidth = maxWidth
                val workHeight = maxHeight
                val availableW = (workWidth.value - (indices.size - 1) * 7f).coerceAtLeast(1f)
                val minCols = indices.map { col ->
                    ceil((if (DockPane.Chat in dock.layout.columns[col]) 355f else 176f) *
                        widthUnits / availableW).toInt().coerceAtLeast(14)
                }
                val colSizes = fitDockWeights(indices.map { dock.layout.widths[it] }, minCols)
                val effective = dock.layout.widths.toMutableList()
                indices.forEachIndexed { i, col -> effective[col] = colSizes[i] }
                Row(Modifier.fillMaxSize()) {
                    indices.forEachIndexed { i, col ->
                        val ids = dock.layout.columns[col]
                        val minDps = ids.map {
                            when (it) {
                                DockPane.Chat -> 225f
                                DockPane.Terminal -> 222f
                                else -> 132f
                            }
                        }
                        val scrollThreshold = minDps.sum() + (ids.size - 1) * 7f + ids.size * 4f
                        val scrolling = workHeight.value < scrollThreshold
                        val colModifier = Modifier.weight(colSizes[i].toFloat()).fillMaxHeight()
                        Column(if (scrolling) colModifier.verticalScroll(rememberScrollState()) else colModifier) {
                            val heightUnits = ids.sumOf { dock.layout.heights[it] ?: 50 }
                            val availableH = (workHeight.value - (ids.size - 1) * 7f).coerceAtLeast(1f)
                            val minRows = minDps.map {
                                ceil(it * heightUnits / availableH).toInt().coerceAtLeast(15)
                            }
                            val rowSizes = fitDockWeights(ids.map { dock.layout.heights[it] ?: 50 }, minRows)
                            val effectiveHeights = ids.zip(rowSizes).toMap()
                            ids.forEachIndexed { j, id ->
                                pane(id, if (scrolling) Modifier.fillMaxWidth().height(if (id == DockPane.Chat) 275.dp else 222.dp)
                                    else Modifier.fillMaxWidth().weight(rowSizes[j].toFloat()))
                                if (j < ids.lastIndex) {
                                    if (scrolling) Spacer(Modifier.height(6.dp))
                                    else DockDivider(
                                        horizontal = true,
                                        description = "调整 ${id.label} 和 ${ids[j+1].label} 的高度",
                                        units = { heightUnits / workHeight.toPx().coerceAtLeast(1f) },
                                        resize = { delta ->
                                            dock.resizeVertical(id, ids[j + 1], delta, persist = false,
                                                measured = effectiveHeights, minimumTop = minRows[j], minimumBottom = minRows[j + 1])
                                        },
                                        persist = dock::persist,
                                    )
                                }
                            }
                        }
                        if (i < indices.lastIndex) DockDivider(
                            horizontal = false,
                            description = "调整第 ${i+1} 和 ${i+2} 栏的宽度",
                            units = { widthUnits / workWidth.toPx().coerceAtLeast(1f) },
                            resize = { delta ->
                                dock.resizeColumns(col, indices[i + 1], delta, persist = false,
                                    measured = effective, minimumLeft = minCols[i], minimumRight = minCols[i + 1])
                            },
                            persist = dock::persist,
                        )
                    }
                }
            }
        }
        // A measured footer, never an overlay above the terminal or composer. Secondary
        // panes remain one click away in the tools row; dragging, maximization and split
        // weights continue to be owned exclusively by DesktopDockState.
        val fixed = style == NavigationStyle.Fixed
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(if (fixed) 0.dp else 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (!fixed && maxWidth >= 1100.dp) {
                Box(Modifier.align(Alignment.CenterStart).widthIn(max = 280.dp).padding(start = 8.dp)) {
                    DockText(if (dragging == null) "拖动标题换位 · 拖动分隔线调整大小" else "松手交换位置")
                }
            }
            GlassBottomBar(
                tabs = appBarTabs(),
                selectedIndex = primaryPanes.indexOf(dock.selected),
                onSelect = { index -> dock.reveal(primaryPanes[index]) },
                modifier = if (fixed) Modifier else Modifier.widthIn(max = 480.dp),
                style = style,
            )
        }
    }
}

@Composable
private fun DockFrame(
    id: DockPane,
    dock: DesktopDockState,
    dragging: Boolean,
    target: Boolean,
    single: Boolean,
    modifier: Modifier,
    onDragStart: () -> Unit,
    onDragTo: (Offset) -> Unit,
    onDragEnd: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = VadeDesign.colors
    val shape = RoundedCornerShape(VadeDesign.radii.md)
    val start by rememberUpdatedState(onDragStart)
    val move by rememberUpdatedState(onDragTo)
    val finish by rememberUpdatedState(onDragEnd)
    var gripOrigin by remember(id) { mutableStateOf(Offset.Zero) }
    val col = dock.layout.columns.indexOfFirst { id in it }
    val at = dock.layout.columns[col].indexOf(id)
    val options = buildList {
        listOf("停靠左栏", "停靠中栏", "停靠右栏").forEachIndexed { index, label ->
            if (index != col) add(DockOption(label) { dock.move(id, index) })
        }
        if (at > 0) add(DockOption("上移一格") { dock.shift(id, -1) })
        if (at < dock.layout.columns[col].lastIndex) add(DockOption("下移一格") { dock.shift(id, 1) })
        add(DockOption(if (dock.maximized == id) "还原工作台" else "最大化") { dock.maximize(id) })
        if (dock.layout.visible.size > 1) add(DockOption("关闭窗格") { dock.close(id) })
    }
    Column(
        modifier.onFocusChanged { if (it.hasFocus) dock.activate(id) }.focusGroup()
            .pointerInput(id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.changedToDownIgnoreConsumed() }) dock.activate(id)
                    }
                }
            }
            .clip(shape).background(colors.background)
            .border(if (target) 2.dp else 1.dp,
                if (target || dragging) colors.primary else colors.divider, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).background(
                if (dragging || target) colors.primary.copy(alpha = .12f) else colors.surface,
            ).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).fillMaxHeight()
                    .onGloballyPositioned { gripOrigin = it.positionInRoot() }
                    .then(if (single) Modifier else Modifier.pointerInput(id) {
                        detectDragGestures(
                            onDragStart = { start() }, onDragCancel = { finish(false) }, onDragEnd = { finish(true) },
                        ) { change, _ -> move(gripOrigin + change.position); change.consume() }
                    }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VadeIcon(id.icon(), null, size = 15.dp, tint = colors.primary)
                DockText(id.label, strong = true)
            }
            DockMenu("排列 ${id.label}", VadeIcons.Grid, options, iconOnly = true)
            if (dock.layout.visible.size > 1) DockAction("关闭 ${id.label}", VadeIcons.Close, iconOnly = true) { dock.close(id) }
        }
        Box(Modifier.fillMaxSize()) { content() }
    }
}

@Composable
private fun DockDivider(
    horizontal: Boolean,
    description: String,
    units: androidx.compose.ui.unit.Density.() -> Float,
    resize: (Int) -> Unit,
    persist: () -> Unit,
) {
    val colors = VadeDesign.colors
    val currentUnits by rememberUpdatedState(units)
    val apply by rememberUpdatedState(resize)
    val save by rememberUpdatedState(persist)
    var active by remember { mutableStateOf(false) }
    Canvas(
        (if (horizontal) Modifier.height(7.dp).fillMaxWidth() else Modifier.width(7.dp).fillMaxHeight())
            .semantics { contentDescription = description }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val amount = when (event.key) {
                    if (horizontal) Key.DirectionUp else Key.DirectionLeft -> -3
                    if (horizontal) Key.DirectionDown else Key.DirectionRight -> 3
                    else -> return@onPreviewKeyEvent false
                }
                apply(amount); save(); true
            }
            .focusable()
            .pointerInput(horizontal) {
                var remainder = 0f
                detectDragGestures(
                    onDragStart = { remainder = 0f; active = true },
                    onDragCancel = { active = false; save() }, onDragEnd = { active = false; save() },
                ) { change, delta ->
                    remainder += (if (horizontal) delta.y else delta.x) * currentUnits(this)
                    if (abs(remainder) >= 1f) {
                        val step = remainder.roundToInt()
                        apply(step)
                        remainder -= step
                    }
                    change.consume()
                }
            },
    ) {
        val color = if (active) colors.primary else colors.textSecondary.copy(alpha = .36f)
        val radius = min(size.width, size.height) / 5f
        (-1..1).forEach { i ->
            drawCircle(color, radius, if (horizontal) Offset(center.x + i * radius * 3, center.y)
                else Offset(center.x, center.y + i * radius * 3))
        }
    }
}

private data class DockOption(val label: String, val action: () -> Unit)

@Composable
private fun DockMenu(label: String, icon: ImageVector, options: List<DockOption>, iconOnly: Boolean = false) {
    val colors = VadeDesign.colors
    var open by remember { mutableStateOf(false) }
    Box {
        DockAction(label, icon, iconOnly = iconOnly) { open = true }
        if (open) Popup(
            alignment = Alignment.TopEnd,
            onDismissRequest = { open = false },
            properties = PopupProperties(focusable = true),
        ) {
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.padding(top = 32.dp).width(155.dp).clip(shape)
                .background(colors.surfaceElevated).border(1.dp, colors.divider, shape).padding(5.dp)) {
                options.forEach { option ->
                    Box(Modifier.fillMaxWidth().height(31.dp).clip(RoundedCornerShape(5.dp))
                        .clickable(role = Role.Button) { open = false; option.action() }
                        .padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
                        DockText(option.label, strong = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun DockAction(
    label: String, icon: ImageVector, enabled: Boolean = true, iconOnly: Boolean = false, onClick: () -> Unit,
) {
    val colors = VadeDesign.colors
    Row(
        Modifier.heightIn(min = 31.dp).clip(RoundedCornerShape(VadeDesign.radii.sm)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val tint = if (enabled) colors.onSurface else colors.textDisabled
        VadeIcon(icon, if (iconOnly) label else null, size = 16.dp, tint = tint)
        if (!iconOnly) Text(label, style = VadeDesign.typography.caption, color = tint, maxLines = 1)
    }
}

@Composable
private fun DockText(label: String, strong: Boolean = false) {
    val colors = VadeDesign.colors
    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = VadeDesign.typography.caption.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal),
        color = if (strong) colors.onSurface else colors.textSecondary)
}

private fun DockPane.icon() = when (this) {
    DockPane.Sessions -> VadeIcons.PageList
    DockPane.Chat -> VadeIcons.Chat
    DockPane.Artifacts -> VadeIcons.PageFile
    DockPane.Skills -> VadeIcons.Compose
    DockPane.Tasks -> VadeIcons.Activity
    DockPane.Terminal -> VadeIcons.PageList
    DockPane.Capabilities -> VadeIcons.Grid
    DockPane.Activity -> VadeIcons.Activity
    DockPane.Memory -> VadeIcons.PageFile
    DockPane.Settings -> VadeIcons.PageSettings
    DockPane.Context -> VadeIcons.Person
}
