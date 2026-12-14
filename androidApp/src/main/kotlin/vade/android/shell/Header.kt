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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.kyant.backdrop.Backdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.window.WindowListPopup
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.components.VadeAction
import androidx.compose.ui.platform.LocalView
import vade.android.design.glass.LocalBackdropWindow
import vade.android.design.glass.LocalLiquidReducedMotion
import vade.android.design.glass.LocalVadeBackdrop
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.ShellGlyphs
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

@Composable
internal fun headerHeight() = with(VadeDesign.tokens) {
    val lines = with(LocalDensity.current) {
        typography.title.lineHeight.toDp() + typography.caption.lineHeight.toDp()
    }
    maxOf(metrics.topBarHeight, lines + spacing.space16)
}

private data class HeaderAction(
    val icon: ImageVector,
    val label: String,
    val invoke: () -> Unit,
    val count: Int = 0,
    val primary: Boolean = false,
    val selected: Boolean? = null,
)

@Composable
internal fun Header(
    title: String, subtitle: String?, connected: Boolean?, connectionLabel: String?,
    proposalCount: Int, titleMotion: Modifier, backdrop: Backdrop, reduced: Boolean,
    onBack: (() -> Unit)?, onHome: (() -> Unit)?, onList: (() -> Unit)?,
    onSearch: (() -> Unit)?, onNew: (() -> Unit)?, onProposals: (() -> Unit)?,
    onPanel: (() -> Unit)?, panelOpen: Boolean, modifier: Modifier,
    approvalCount: Int, onApprovals: (() -> Unit)?,
) {
    val t = VadeDesign.tokens
    val leading = onBack ?: onHome
    val state = connectionLabel?.takeIf(String::isNotBlank) ?: when (connected) {
        true -> "已连接"
        false -> "未连接"
        null -> null
    }
    val pending = approvalCount > 0 && onApprovals != null
    val actions = buildList {
        if (pending && onApprovals != null) {
            add(HeaderAction(VadeIcons.Pending, "查看待审批，$approvalCount 条", onApprovals, approvalCount))
        }
        if (onNew != null) add(HeaderAction(VadeIcons.Compose, "新建会话", onNew, primary = true))
        if (onSearch != null) add(HeaderAction(VadeIcons.Search, "搜索会话", onSearch))
        if (proposalCount > 0 && onProposals != null) {
            add(HeaderAction(VadeIcons.Pending, "审核技能提案，$proposalCount 条", onProposals, proposalCount))
        }
        if (onPanel != null) add(HeaderAction(
            if (panelOpen) ShellGlyphs.PanelCollapse else ShellGlyphs.PanelExpand,
            if (panelOpen) "关闭侧面板" else "打开侧面板", onPanel, selected = panelOpen,
        ))
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().height(headerHeight())
            .padding(start = if (leading == null) t.spacing.space20 else t.spacing.space4, end = t.spacing.space12),
    ) {
        val available = if (leading == null) maxWidth else maxWidth - t.metrics.touchTargetMin
        val slots = headerSlots(
            available.value, t.metrics.headerTitleMin.value * LocalDensity.current.fontScale,
            t.metrics.touchTargetMin.value, actions.size,
        )
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                if (onBack != null) VadeAction(VadeIcons.Back, "返回", onClick = leading)
                else VadeAction(VadeIcons.Chat, "返回会话主页", onClick = leading)
            }
            // A detail keeps a real Back action. The disclosure beside its name opens the
            // session switcher without losing the current draft or re-creating the chat.
            val disclosure = if (onList == null) Modifier else Modifier
                .clip(RoundedCornerShape(t.radii.md))
                .clickable(role = Role.Button, onClickLabel = "打开会话列表", onClick = onList)
            Column(
                Modifier.weight(1f).heightIn(min = t.metrics.touchTargetMin).then(disclosure)
                    .semantics(mergeDescendants = true) { heading() },
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title, Modifier.weight(1f, fill = false).then(titleMotion), color = t.colors.textPrimary,
                        style = if (onBack == null) t.typography.title else t.typography.subtitle,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (onList != null) {
                        Spacer(Modifier.width(t.spacing.space4))
                        VadeIcon(VadeIcons.ChevronDown, null, tint = t.colors.textSecondary, size = t.metrics.iconSm)
                    }
                }
                if (state != null || !subtitle.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (state != null) {
                            val color = when (connected) {
                                true -> t.colors.success
                                false -> t.colors.warning
                                null -> t.colors.textTertiary
                            }
                            Spacer(Modifier.size(t.metrics.statusDot).background(color, CircleShape))
                            Spacer(Modifier.width(t.spacing.space4))
                        }
                        Text(
                            if (pending) "待审批 $approvalCount 条" else listOfNotNull(state, subtitle?.takeIf(String::isNotBlank)).joinToString(" · "),
                            modifier = Modifier.semantics { if (pending) liveRegion = LiveRegionMode.Polite },
                            color = if (pending) t.colors.warning else t.colors.textSecondary, style = t.typography.caption,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (slots < actions.size) Overflow(actions.drop(slots))
            for (action in actions.take(slots).asReversed()) {
                if (action.primary) ComposeAction(action, backdrop, reduced) else Box {
                    VadeAction(action.icon, action.label, selected = action.selected, onClick = action.invoke)
                    Counter(action.count, Modifier.align(Alignment.TopEnd), dot = LocalDensity.current.fontScale > 1.25f)
                }
            }
        }
    }
}

@Composable
private fun ComposeAction(action: HeaderAction, backdrop: Backdrop, reduced: Boolean) {
    val t = VadeDesign.tokens
    CompositionLocalProvider(
        LocalVadeBackdrop provides backdrop, LocalBackdropWindow provides LocalView.current.rootView,
        LocalLiquidReducedMotion provides reduced,
    ) {
        VadeLiquidButton(
            onClick = action.invoke, primary = true, modifier = Modifier.size(t.metrics.touchTargetMin),
        ) {
            VadeIcon(action.icon, action.label, tint = t.colors.onAccent, size = t.metrics.iconMd)
        }
    }
}

@Composable
private fun Overflow(actions: List<HeaderAction>) {
    var expanded by remember { mutableStateOf(false) }
    val count = actions.sumOf { it.count }
    val label = if (count > 0) "更多操作，$count 条待查看" else "更多操作"
    Box {
        VadeAction(VadeIcons.More, label, selected = expanded) { expanded = true }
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
