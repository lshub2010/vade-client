package vade.android.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.window.WindowListPopup
import vade.android.design.components.VadeHeaderAction
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.ShellGlyphs
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

@Composable
internal fun headerHeight(mode: HeaderMode) = with(VadeDesign.tokens) {
    val density = LocalDensity.current
    val status = with(density) { typography.caption.lineHeight.toDp() }
    when (mode) {
        HeaderMode.None -> metrics.zero
        HeaderMode.Actions -> maxOf(metrics.touchTargetMin, status + spacing.space12)
        HeaderMode.Detail -> maxOf(metrics.topBarHeight,
            with(density) { typography.subtitle.lineHeight.toDp() } + status + spacing.space16)
    }
}

internal data class HeaderAction(
    val icon: ImageVector,
    val label: String,
    val invoke: () -> Unit,
    val count: Int = 0,
    val primary: Boolean = false,
    val selected: Boolean? = null,
)

internal fun headerActions(
    onSearch: (() -> Unit)?, onNew: (() -> Unit)?,
    approvalCount: Int, onApprovals: (() -> Unit)?,
    proposalCount: Int, onProposals: (() -> Unit)?,
    onPanel: (() -> Unit)?, panelOpen: Boolean,
): List<HeaderAction> = buildList {
    if (approvalCount > 0 && onApprovals != null) {
        add(HeaderAction(VadeIcons.Pending, "查看待审批，$approvalCount 条", onApprovals, approvalCount))
    }
    if (onNew != null) add(HeaderAction(VadeIcons.Compose, "新建会话", onNew, primary = true))
    if (onSearch != null) add(HeaderAction(VadeIcons.Search, "搜索会话", onSearch))
    if (proposalCount > 0 && onProposals != null) {
        add(HeaderAction(VadeIcons.PageFile, "审核技能提案，$proposalCount 条", onProposals, proposalCount))
    }
    if (onPanel != null) add(HeaderAction(
        if (panelOpen) ShellGlyphs.PanelCollapse else ShellGlyphs.PanelExpand,
        if (panelOpen) "关闭侧面板" else "打开侧面板", onPanel, selected = panelOpen,
    ))
}

@Composable
internal fun Header(
    mode: HeaderMode, title: String?, connected: Boolean?, connectionLabel: String?,
    approvalCount: Int, titleMotion: Modifier, actions: List<HeaderAction>,
    onBack: (() -> Unit)?, onList: (() -> Unit)?, modifier: Modifier,
) {
    val t = VadeDesign.tokens
    val state = connectionLabel?.takeIf(String::isNotBlank) ?: when (connected) {
        true -> "已连接"
        false -> "未连接"
        null -> null
    }
    val gap = if (onBack != null) t.spacing.space8 else t.metrics.zero
    BoxWithConstraints(
        modifier.fillMaxWidth().height(headerHeight(mode))
            .padding(start = if (onBack == null) t.spacing.space20 else t.spacing.space12, end = t.spacing.space12),
    ) {
        val available = if (onBack == null) maxWidth else maxWidth - t.metrics.touchTargetMin - gap
        val slots = headerSlots(
            available.value, t.metrics.headerTitleMin.value * LocalDensity.current.fontScale,
            t.metrics.touchTargetMin.value, actions.size,
        )
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                VadeHeaderAction(VadeIcons.Back, "返回", onClick = onBack)
                Spacer(Modifier.width(gap))
            }
            // Only an open conversation has a title. Its disclosure still opens the drawer.
            val disclosure = if (onList == null) Modifier else Modifier
                .clip(RoundedCornerShape(t.radii.md))
                .clickable(role = Role.Button, onClickLabel = "打开会话列表", onClick = onList)
            Column(
                Modifier.weight(1f).heightIn(min = t.metrics.touchTargetMin).then(disclosure)
                    .semantics(mergeDescendants = true) { if (title != null) heading() },
                verticalArrangement = Arrangement.Center,
            ) {
                if (title != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title, Modifier.weight(1f, fill = false).offset(y = -t.metrics.titleLift).then(titleMotion), color = t.colors.textPrimary,
                            style = t.typography.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (onList != null) {
                            Spacer(Modifier.width(t.spacing.space4))
                            VadeIcon(VadeIcons.ChevronDown, null, tint = t.colors.textSecondary, size = t.metrics.iconSm)
                        }
                    }
                }
                if (approvalCount > 0 || state != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val color = when (connected) {
                            true -> t.colors.success
                            false -> t.colors.warning
                            null -> t.colors.textTertiary
                        }
                        Spacer(Modifier.size(t.metrics.statusDot).background(color, CircleShape))
                        Spacer(Modifier.width(t.spacing.space4))
                        Text(
                            if (approvalCount > 0) "待审批 $approvalCount 条" else state.orEmpty(),
                            modifier = Modifier.semantics { if (approvalCount > 0) liveRegion = LiveRegionMode.Polite },
                            color = if (approvalCount > 0) t.colors.warning else t.colors.textSecondary,
                            style = t.typography.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (slots < actions.size) Overflow(actions.drop(slots))
            for (action in actions.take(slots).asReversed()) {
                Box {
                    VadeHeaderAction(action.icon, action.label, primary = action.primary,
                        selected = action.selected, onClick = action.invoke)
                    Counter(action.count, Modifier.align(Alignment.TopEnd), dot = LocalDensity.current.fontScale > 1.25f)
                }
            }
        }
    }
}

@Composable
private fun Overflow(actions: List<HeaderAction>) {
    var expanded by remember { mutableStateOf(false) }
    val count = actions.sumOf { it.count }
    val label = if (count > 0) "更多操作，$count 条待查看" else "更多操作"
    Box {
        VadeHeaderAction(VadeIcons.More, label, selected = expanded) { expanded = true }
        Counter(count, Modifier.align(Alignment.TopEnd), dot = true)
        WindowListPopup(show = expanded, onDismissRequest = { expanded = false }) {
            ListPopupColumn {
                val t = VadeDesign.tokens
                for (action in actions) {
                    BasicComponent(
                        modifier = Modifier.heightIn(min = t.metrics.touchTargetMin),
                        title = action.label,
                        role = Role.Button,
                        startAction = {
                            VadeIcon(action.icon, null, tint = t.colors.textSecondary, size = t.metrics.iconMd)
                        },
                        onClick = { expanded = false; action.invoke() },
                    )
                }
            }
        }
    }
}
