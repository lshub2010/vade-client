package vade.ui.pages.capabilities

import vade.ui.pages.modules.LocalModuleHost
import vade.ui.pages.modules.ModuleEntries

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageChevron
import vade.ui.pages.PageDivider
import vade.ui.pages.PageFixtureNote
import vade.ui.pages.PageListCard
import vade.ui.pages.PagePill
import vade.ui.pages.PageRow
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageStatusCard
import vade.ui.pages.PageText
import vade.ui.pages.PageTone

/**
 * 能力 · 模块清单页（第 4B 棒）。
 *
 * 与旧 `destinations/CapabilitiesScreen.kt` 的对照：
 *  - 旧页平铺「模块」卡（每实例一行：显示名 / 身份 / 版本 / 在线态 / 页数）→ 本页**按类型
 *    分组**（工具 / 模型 / 技能 / 集成），每行仍带身份、版本、可用性与页数；
 *  - 旧页的模块行是纯展示 → 本页每行可展开：说明、页面入口（页数）、权限、不可用原因；
 *  - 旧页的加载 / 空 / 失败 / 「方法不存在」四态全部保留，且「不支持」与「读失败」
 *    在**图标、标题、有没有重试**三处都不同（重试对 `-32601` 永远不会成功）；
 *  - 旧页的「模块页面」宿主（`ModulePageHost`）不在本棒：它要真页面体与页内导航，
 *    属于独立一棒。行内保留「N 个页面」的入口说明，点了展开而不是跳走 —— 不造一个
 *    点开是空白的页面。
 *
 * @param source 数据缝（本棒只有 [FakeCapabilitiesSource]）。
 * @param contentPadding 壳的浮层留白，作为列表 `contentPadding` 消费。
 * @param onScrollOffsetChange 真实滚动偏移上报（壳顶栏跟随它）。
 */
@Composable
fun CapabilitiesPage(
    source: CapabilitiesSource,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onScrollOffsetChange: ((Float) -> Unit)? = null,
) {
    val colors = VadeDesign.colors
    val state by source.capabilities.collectAsState()
    val workspace = vade.ui.app.LocalMiuixWorkspace.current
    var query by remember(source) { mutableStateOf("") }
    var filter by remember(source) { mutableStateOf(0) }
    val modules = LocalModuleHost.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    val retry: () -> Unit = { scope.launch { source.refresh() } }

    LaunchedEffect(source) { source.refresh() }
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

        if (modules != null && (modules.error != null || modules.nav.note != null ||
                modules.routes.any { it.canEnter(false) && (!modules.wide || it.page.entry == "capabilities") })) {
            item(key = "module-pages", contentType = "pages") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { ModuleEntries(modules, panel = false) }
            }
        }
        when (val current = state) {
            CapabilitiesState.Loading -> item(key = "loading", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Waiting,
                    title = "正在读取模块清单",
                    body = "清单返回前不显示任何模块行 ——「还没有结果」不是「没有模块」。",
                )
            }

            CapabilitiesState.Empty -> item(key = "empty", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Empty,
                    title = "core 报告没有模块",
                    body = "清单已成功返回，模块是空的。装上模块后这里会出现分组卡片 —— 这不是加载失败。",
                )
            }

            is CapabilitiesState.Failed -> item(key = "failed", contentType = "status") {
                val unsupported = current.unsupported
                val retryable = current.retryable && !unsupported
                PageStatusCard(
                    icon = if (unsupported) VadeIcons.Pending else VadeIcons.Failed,
                    title = when {
                        unsupported -> "core 还没有模块清单方法"
                        retryable -> "读取模块清单失败"
                        else -> "模块清单不可读"
                    },
                    body = when {
                        unsupported ->
                            "core 对 ui/modules 回答方法不存在（${current.message}）。" +
                                "这不是加载失败，也不代表没有模块：这个 core 版本还没有清单。升级后会自动出现。"
                        retryable ->
                            "${current.message}。点下面的按钮再读一次；还是失败就把这句原话一起报上来。"
                        else ->
                            "${current.message}。重试不会变好，先按说明修权限或配置。"
                    },
                    tone = if (unsupported) PageTone.Warning else PageTone.Danger,
                    actionLabel = if (retryable) "重试" else null,
                    onAction = if (retryable) retry else null,
                )
            }

            is CapabilitiesState.Loaded -> {
                val matches = current.modules.filter { entry ->
                    (filter == 0 || entry.available == (filter == 1)) &&
                        listOf(entry.id, entry.title, entry.description).any { it.contains(query.trim(), true) }
                }
                val groups = capabilityGroups(matches)
                if (workspace) item(key = "catalog-filter") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        vade.ui.pages.PageSearchField(query, { query = it }, "查找模块、工具或模型")
                        top.yukonga.miuix.kmp.basic.TabRow(
                            tabs = listOf("全部", "可用", "不可用"), selectedTabIndex = filter,
                            onTabSelected = { filter = it }, height = 42.dp, minWidth = 76.dp)
                        if (matches.isEmpty()) PageText("未找到符合条件的模块。")
                    }
                }
                val available = current.modules.count { it.available }
                item(key = "summary", contentType = "summary") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4),
                        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PageSectionLabel(text = "模块（${current.modules.size}）")
                        Spacer(Modifier.weight(1f))
                        PagePill(text = "可用 $available", tone = PageTone.Success)
                        if (current.modules.size - available > 0) {
                            PagePill(text = "不可用 ${current.modules.size - available}", tone = PageTone.Warning)
                        }
                    }
                }
                groups.forEach { group ->
                    item(key = "group-${group.kind.name}", contentType = "group-header") {
                        PageSectionLabel(
                            text = "${group.kind.label()}（${group.modules.size}）",
                            modifier = Modifier.padding(top = VadeDesign.spacing.space8, bottom = VadeDesign.spacing.space4),
                        )
                    }
                    item(key = "group-card-${group.kind.name}", contentType = "group-card") {
                        CapabilityGroupCard(
                            group = group,
                            expanded = expanded,
                            onToggle = { id ->
                                expanded = if (id in expanded) expanded - id else expanded + id
                            },
                        )
                    }
                }
                if (!workspace) item(key = "tail", contentType = "tail") {
                    PageText(
                        text = "不可用的能力保留在列表里并写明原因 —— 藏起来只会让人以为它被删了。",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                        style = VadeDesign.typography.micro,
                        color = colors.textDisabled,
                    )
                }
            }
        }
    }
}

/** 一组模块：一张卡里逐行排列，行间一条 1px 分隔线。 */
@Composable
private fun CapabilityGroupCard(
    group: CapabilityGroup,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
) {
    PageListCard {
        group.modules.forEachIndexed { index, module ->
            if (index > 0) PageDivider()
            CapabilityRow(
                module = module,
                expanded = module.id in expanded,
                onToggle = { onToggle(module.id) },
            )
        }
    }
}

/**
 * 一行模块：图标 + 名称 + 身份/版本 + 可用性药丸 + 展开箭头。
 *
 * 展开后：说明、页面入口（页数 > 0 才有）、权限（未报时明说「未报」，不写「无权限」）、
 * 不可用原因（危险 / 警告色）。
 */
@Composable
private fun CapabilityRow(
    module: CapabilityModule,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth()) {
        PageRow(
            title = module.title,
            icon = module.kind.icon(),
            subtitle = buildString {
                append(module.id)
                append(" · ")
                append(if (module.version.isBlank()) "版本未报" else "v${module.version}")
            },
            onClick = onToggle,
            showChevron = false,
            trailing = {
                PagePill(
                    text = if (module.available) "可用" else "不可用",
                    tone = if (module.available) PageTone.Success else PageTone.Warning,
                )
                Spacer(Modifier.width(VadeDesign.spacing.space4))
                PageChevron(expanded = expanded)
            },
        )
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = VadeDesign.spacing.space4 + 20.dp + VadeDesign.spacing.space12,
                        end = VadeDesign.spacing.space4,
                        bottom = VadeDesign.spacing.space8,
                    ),
                verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space4),
            ) {
                if (module.description.isNotBlank()) {
                    PageText(
                        text = module.description,
                        style = VadeDesign.typography.caption,
                        color = colors.textSecondary,
                    )
                }
                DetailPair(
                    label = "页面",
                    value = if (module.pageCount > 0) {
                        "${module.pageCount} 个模块页面"
                    } else {
                        "没有声明页面"
                    },
                )
                DetailPair(
                    label = "权限",
                    value = if (module.permissions.isEmpty()) {
                        "core 未报权限"
                    } else {
                        module.permissions.joinToString(" · ")
                    },
                )
                if (!module.available && module.unavailableReason.isNotBlank()) {
                    PageText(
                        text = module.unavailableReason,
                        modifier = Modifier.padding(top = VadeDesign.spacing.space4),
                        style = VadeDesign.typography.caption,
                        color = colors.warning,
                    )
                }
            }
        }
    }
}

/** 展开里的「字段：值」一行。 */
@Composable
private fun DetailPair(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        PageText(
            text = label,
            modifier = Modifier.width(44.dp),
            style = VadeDesign.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = VadeDesign.colors.textSecondary,
            maxLines = 1,
        )
        PageText(
            text = value,
            style = VadeDesign.typography.caption,
            color = VadeDesign.colors.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 种类 → 中文标签。 */
internal fun CapabilityKind.label(): String = when (this) {
    CapabilityKind.Tool -> "工具"
    CapabilityKind.Model -> "模型"
    CapabilityKind.Skill -> "技能"
    CapabilityKind.Integration -> "集成"
}

/**
 * 种类 → 矢量图标。
 *
 * 只经 `VadeIcons` / `MetaIcons`（后者的白名单键）。集成用 `world`，取不到就落回
 * `PageFile` —— 绝不用字符兜底。
 */
@Composable
internal fun CapabilityKind.icon(): ImageVector = when (this) {
    CapabilityKind.Tool -> VadeIcons.PageTool
    CapabilityKind.Model -> VadeIcons.Model
    CapabilityKind.Skill -> VadeIcons.Star
    CapabilityKind.Integration -> MetaIcons["world"] ?: VadeIcons.PageFile
}
