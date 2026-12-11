package vade.ui.pages.skills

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Switch
import vade.ui.admin.adminUnauthorizedText
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageDivider
import vade.ui.pages.PageFixtureNote
import vade.ui.pages.PageListCard
import vade.ui.pages.PagePill
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageStatusCard
import vade.ui.pages.PageSubpageHeader
import vade.ui.pages.PageText
import vade.ui.pages.PageTone

/**
 * 技能 · 列表页（第 4B 棒）。
 *
 * 与旧 `destinations/SkillsScreen.kt` 的对照：
 *  - 旧页的「待审核（n）」与「全部技能（n）」两块 → 本页一块列表 + 顶部汇总药丸，
 *    待审核行仍有独立状态标签（不靠位置表达）；
 *  - 旧页的启用 / 停用（`PATCH`）→ 行尾开关，**只在已启用 / 已停用时出现**；
 *    待审核与不可用的行没有开关（core 不接受那种写）；
 *  - 旧页的 401 / 403 / 501 / 传输失败四种分支 → [SkillsState.Unauthorized] 与
 *    [SkillsState.Failed]（`readOnly` 区分 403）：401 给「去绑定管理面」，
 *    只有传输失败才给「重试」—— 401 与 501 重试永远不会成功；
 *  - 旧页的只读徽标 → 标题行右侧的「只读」药丸。
 *
 * 作为「我的」下的全屏子页打开时传 [onBack]：只在那时画返回键与标题
 * （壳顶栏只管一级页面，子页必须自带出口）。
 *
 * @param source 数据缝（本棒只有 [FakeSkillsSource]）。
 * @param onBack 非空 = 子页形态（画返回 + 标题）。
 * @param onBindAdmin 未授权卡上的「去绑定管理面」出口；`null` = 正文直接说路径。
 */
@Composable
fun SkillsPage(
    source: SkillsSource,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onScrollOffsetChange: ((Float) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onBindAdmin: (() -> Unit)? = null,
) {
    val colors = VadeDesign.colors
    val state by source.skills.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(source) { source.refresh() }
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }

    val readOnly = state is SkillsState.Unauthorized ||
        (state as? SkillsState.Failed)?.readOnly == true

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
        if (onBack != null) {
            item(key = "header", contentType = "header") {
                PageSubpageHeader(
                    title = "技能",
                    onBack = onBack,
                    trailing = {
                        if (readOnly) {
                            PagePill(text = "只读", tone = PageTone.Warning)
                        }
                    },
                )
            }
        }
        if (source.isFake) {
            item(key = "fixture-note", contentType = "note") { PageFixtureNote() }
        }

        when (val current = state) {
            SkillsState.Loading -> item(key = "loading", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Waiting,
                    title = "正在读取技能",
                    body = "正在从管理面读取技能列表与审核队列…",
                )
            }

            SkillsState.Empty -> item(key = "empty", contentType = "status") {
                PageStatusCard(
                    icon = VadeIcons.Empty,
                    title = "还没有技能",
                    body = "core 已成功返回，一个技能都没装。安装入口在管理面；这一页只负责查看与启停。",
                )
            }

            is SkillsState.Unauthorized -> item(key = "unauthorized", contentType = "status") {
                PageStatusCard(
                    icon = MetaIcons["lock"] ?: VadeIcons.Pending,
                    title = "未授权",
                    // 走共享文案：两个子页各抄一份必然漂移（旧 destinations/ 时代就漂过，
                    // 重构后又漂了一次）。hasBindEntry 必须与「这一帧真的画了按钮」同一个判据。
                    body = buildString {
                        append(adminUnauthorizedText(hasBindEntry = onBindAdmin != null))
                        if (current.detail.isNotBlank()) append("（管理面原话：${current.detail}）")
                    },
                    tone = PageTone.Warning,
                    actionLabel = if (onBindAdmin != null) "去绑定管理面" else null,
                    onAction = onBindAdmin,
                )
            }

            is SkillsState.Failed -> item(key = "failed", contentType = "status") {
                val retryable = current.retryable && !current.readOnly
                PageStatusCard(
                    icon = if (current.readOnly) MetaIcons["lock"] ?: VadeIcons.Pending else VadeIcons.Failed,
                    title = if (current.readOnly) "只读" else "读取技能失败",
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
                        { scope.launch { source.refresh() } }
                    } else {
                        null
                    },
                )
            }

            is SkillsState.Loaded -> {
                val enabled = current.skills.count { it.status == SkillStatus.Enabled }
                val pending = current.skills.count { it.status == SkillStatus.Pending }
                val unavailable = current.skills.count { it.status == SkillStatus.Unavailable }
                item(key = "summary", contentType = "summary") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4),
                        horizontalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PageSectionLabel(text = "技能（${current.skills.size}）")
                        Spacer(Modifier.weight(1f))
                        if (enabled > 0) PagePill(text = "启用 $enabled", tone = PageTone.Success)
                        if (pending > 0) PagePill(text = "待审核 $pending", tone = PageTone.Info)
                        if (unavailable > 0) PagePill(text = "不可用 $unavailable", tone = PageTone.Warning)
                    }
                }
                item(key = "list", contentType = "list") {
                    PageListCard {
                        current.skills.forEachIndexed { index, skill ->
                            if (index > 0) PageDivider()
                            SkillRow(
                                skill = skill,
                                readOnly = readOnly,
                                busy = skill.id in busy,
                                onToggle = { on ->
                                    busy = busy + skill.id
                                    scope.launch {
                                        source.setEnabled(skill.id, on)
                                        busy = busy - skill.id
                                    }
                                },
                            )
                        }
                    }
                }
                item(key = "tail", contentType = "tail") {
                    PageText(
                        text = "待审核的提案不能直接启停：先批准或拒绝，状态才会变成已启用 / 已停用。",
                        modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                        style = VadeDesign.typography.micro,
                        color = colors.textDisabled,
                    )
                }
            }
        }
    }
}

/**
 * 一条技能：标题 / 说明 / 来源与修订号 + 状态药丸 + 开关。
 *
 * 开关只在可切换状态出现，且只在非只读时出现 —— 「看见了却点不动」比看不见更糟。
 */
@Composable
private fun SkillRow(
    skill: SkillEntry,
    readOnly: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth().padding(vertical = VadeDesign.spacing.space4)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VadeIcon(
                vector = if (skill.status == SkillStatus.Unavailable) VadeIcons.Pending else VadeIcons.Star,
                contentDescription = null,
                size = 20.dp,
                tint = if (skill.status == SkillStatus.Enabled) colors.primary else colors.textSecondary,
            )
            Spacer(Modifier.width(VadeDesign.spacing.space12))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PageText(
                        text = skill.title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = VadeDesign.typography.body.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(VadeDesign.spacing.space8))
                    PagePill(text = skill.status.label(), tone = skill.status.tone())
                }
                val meta = buildString {
                    if (skill.origin.isNotBlank()) append(skill.origin)
                    if (skill.revision > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("rev ${skill.revision}")
                    }
                }
                if (meta.isNotEmpty()) {
                    PageText(
                        text = meta,
                        modifier = Modifier.padding(top = 2.dp),
                        style = VadeDesign.typography.micro,
                        color = colors.textSecondary,
                        maxLines = 1,
                    )
                }
            }
            if (!readOnly && skill.canToggle()) {
                Spacer(Modifier.width(VadeDesign.spacing.space8))
                Switch(
                    checked = skill.status == SkillStatus.Enabled,
                    onCheckedChange = onToggle,
                    enabled = !busy,
                )
            }
        }
        if (skill.description.isNotBlank()) {
            PageText(
                text = skill.description,
                modifier = Modifier.padding(
                    start = 20.dp + VadeDesign.spacing.space12,
                    top = VadeDesign.spacing.space4,
                ),
                style = VadeDesign.typography.caption,
                color = colors.textSecondary,
                maxLines = 2,
            )
        }
        if (skill.unavailableReason.isNotBlank()) {
            PageText(
                text = skill.unavailableReason,
                modifier = Modifier.padding(
                    start = 20.dp + VadeDesign.spacing.space12,
                    top = VadeDesign.spacing.space4,
                ),
                style = VadeDesign.typography.micro,
                color = colors.warning,
                maxLines = 2,
            )
        }
        if (busy) {
            PageText(
                text = "处理中…",
                modifier = Modifier.padding(start = 20.dp + VadeDesign.spacing.space12, top = VadeDesign.spacing.space4),
                style = VadeDesign.typography.micro,
                color = colors.textSecondary,
            )
        }
    }
}

/** 状态 → 语义色调。 */
internal fun SkillStatus.tone(): PageTone = when (this) {
    SkillStatus.Enabled -> PageTone.Success
    SkillStatus.Disabled -> PageTone.Neutral
    SkillStatus.Pending -> PageTone.Info
    SkillStatus.Unavailable -> PageTone.Warning
}
