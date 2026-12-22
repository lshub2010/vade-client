package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/** Browser-owned preference. The host remains authoritative, including enforced system settings. */
internal data class RailTransparency(val solid: Boolean, val locked: Boolean, val toggle: () -> Unit)
internal val LocalRailTransparency = staticCompositionLocalOf<RailTransparency?> { null }

/**
 * Miuix OverlayDialog registers with the current Scaffold and does not render by itself.
 * Keep one isolated official host inside Vade's existing focus/back root, with no extra chrome.
 */
@Composable
internal fun MiuixWorkspaceOverlayLayout(
    enabled: Boolean,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier) {
        if (enabled) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { Box(Modifier.fillMaxSize(), content = content) }
        } else content()
    }
}

/** One adaptive rail. Keep session IDs, drafts and the active workspace above this width switch. */
@Composable
internal fun MiuixCapsuleWorkspace(
    selectedTab: Int, detailOpen: Boolean, sessionTitle: String?, status: String,
    showWideRail: Boolean, onToggleWideRail: (() -> Unit)?,
    onSelectTab: (Int) -> Unit, onBack: () -> Unit,
    onNew: (() -> Unit)?, onSearch: () -> Unit, onManage: (() -> Unit)?,
    sessions: @Composable (afterOpen: () -> Unit) -> Unit,
    chooser: (@Composable () -> Unit)? = null,
    artifacts: (@Composable () -> Unit)? = null,
    headerActions: @Composable () -> Unit = {},
    chatActions: @Composable () -> Unit = {},
    page: @Composable () -> Unit,
) {
    val palette = MiuixTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        val railWidth = when {
            maxWidth >= 1280.dp -> 308.dp
            maxWidth >= 840.dp -> 280.dp
            else -> 232.dp
        }
        // On a phone-sized viewport the rail takes the whole page instead of squashing chat.
        val atSessionIndex = selectedTab == 0 && !detailOpen
        var visitingRail by remember(compact, selectedTab, detailOpen) { mutableStateOf(false) }
        val compactRail = compact && (atSessionIndex || visitingRail)
        BackLayer(enabled = compact && visitingRail, onBack = { visitingRail = false })
        Row(Modifier.fillMaxSize()) {
            if (compactRail || (!compact && showWideRail)) {
                CapsuleRail(
                    modifier = if (compact) Modifier.fillMaxSize() else Modifier.width(railWidth).fillMaxHeight(),
                    selectedTab = selectedTab, status = status, onSelectTab = {
                        visitingRail = false
                        onSelectTab(it)
                    },
                    onCloseRail = if (compact && visitingRail && !atSessionIndex) ({ visitingRail = false }) else null,
                    onSearch = onSearch, onNew = onNew, chooser = chooser, artifacts = artifacts,
                    sessions = { sessions { visitingRail = false } },
                )
            }
            if (!compactRail) {
                Column(Modifier.weight(1f).fillMaxHeight().testTag("miuix-page")) {
                    // The title lives INSIDE the current page, never above the rail.
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp)
                            .testTag("miuix-page-header"),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            compact && detailOpen -> CapsuleAction(VadeIcons.Back, "返回", onBack)
                            compact -> CapsuleAction(VadeIcons.Grid, "打开侧栏", { visitingRail = true })
                            onToggleWideRail != null -> CapsuleAction(VadeIcons.PageList,
                                if (showWideRail) "收起会话列表" else "展开会话列表", onToggleWideRail)
                        }
                        Text(
                            if (selectedTab == 0 && detailOpen) sessionTitle ?: "会话详情" else VadeAppTabs[selectedTab].title,
                            modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading() },
                            style = MiuixTheme.textStyles.title4, color = palette.onBackground,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        headerActions()
                        if (selectedTab == 3 && onManage != null) TextButton(text = "连接管理", onClick = onManage)
                        if ((!compact && !showWideRail) || (compact && detailOpen)) {
                            CapsuleAction(VadeIcons.Search, "搜索会话", onSearch)
                            CapsuleAction(VadeIcons.Compose, "新建会话", onNew)
                        }
                    }
                    chatActions()
                    Box(Modifier.fillMaxWidth().weight(1f)) { page() }
                }
            }
        }
    }
}

@Composable
private fun CapsuleRail(
    modifier: Modifier, selectedTab: Int, status: String, onSelectTab: (Int) -> Unit,
    onCloseRail: (() -> Unit)?, onSearch: () -> Unit, onNew: (() -> Unit)?,
    chooser: (@Composable () -> Unit)?, artifacts: (@Composable () -> Unit)?,
    sessions: @Composable () -> Unit,
) {
    val palette = MiuixTheme.colorScheme
    var shortcuts by remember { mutableStateOf(false) }
    BackLayer(enabled = shortcuts, onBack = { shortcuts = false })
    val transparency = LocalRailTransparency.current
    BoxWithConstraints(modifier.testTag("miuix-rail")) {
        // Keep the last capsule bounded (it owns a lazy session list), even in a short window.
        val contentHeight = maxOf(maxHeight, 390.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(contentHeight).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = CircleShape, color = palette.surface, shadowElevation = 5.dp,
                modifier = Modifier.fillMaxWidth().testTag("miuix-destinations"),
            ) {
                Row(
                    Modifier.fillMaxWidth().selectableGroup().padding(4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
                ) {
                    VadeAppTabs.forEachIndexed { index, tab ->
                        val current = index == selectedTab
                        val ink = if (current) palette.onSecondaryVariant else palette.onSurfaceSecondary
                        IconButton(onClick = { onSelectTab(index) }, minWidth = 44.dp, minHeight = 48.dp,
                            cornerRadius = 22.dp, backgroundColor = if (current) palette.secondaryVariant else Color.Transparent,
                            modifier = Modifier.weight(1f).miuixKeyboardFocusRing().semantics { selected = current },
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                VadeIcon(tab.icon, null, size = 17.dp, tint = ink)
                                Text(taskTabLabel(tab), color = ink, style = MiuixTheme.textStyles.footnote1, maxLines = 1)
                            }
                        }
                    }
                    if (onCloseRail != null) CapsuleAction(VadeIcons.Close, "收起侧栏", onCloseRail)
                }
            }
            if (chooser != null || artifacts != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = palette.surface,
                    modifier = Modifier.fillMaxWidth().testTag("miuix-workspace-tools")) {
                    Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (chooser != null) Box(Modifier.weight(1f)) { chooser() }
                        artifacts?.invoke()
                    }
                }
            }
            Surface(shape = RoundedCornerShape(18.dp), color = palette.surface,
                modifier = Modifier.fillMaxWidth().testTag("miuix-status")) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkspaceMark(20.dp)
                    Text("Vade", style = MiuixTheme.textStyles.title4)
                    Spacer(Modifier.weight(1f))
                    Text(status, color = palette.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val (sessionFill, sessionInk) = miuixSessionCapsuleColors(palette)
            Surface(
                shape = RoundedCornerShape(22.dp), color = sessionFill, contentColor = sessionInk,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("miuix-session-capsule"),
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("会话列表", modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body2)
                        CapsuleAction(VadeIcons.Search, "搜索会话", onSearch)
                        CapsuleAction(VadeIcons.Compose, "新建会话", onNew)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) { sessions() }
                    // Former footer utilities: right edge of the bottom of the rail. No window-wide strip.
                    Row(Modifier.align(Alignment.End).padding(end = 6.dp, bottom = 4.dp).testTag("miuix-rail-tools"),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        CapsuleAction(VadeIcons.PageList, "快捷键", { shortcuts = true })
                        if (transparency != null) IconButton(onClick = transparency.toggle, enabled = !transparency.locked,
                            minWidth = 44.dp, minHeight = 44.dp, cornerRadius = 14.dp,
                            backgroundColor = if (transparency.solid) palette.secondaryVariant else Color.Transparent,
                            modifier = Modifier.miuixKeyboardFocusRing().semantics { selected = transparency.solid },
                        ) {
                            VadeIcon(VadeIcons.Palette, if (transparency.locked) "降低透明度（跟随系统）" else "降低透明度",
                                size = 19.dp, tint = palette.onSurface)
                        }
                    }
                }
            }
        }
    }
    if (shortcuts) OverlayDialog(show = true, title = "键盘快捷键", onDismissRequest = { shortcuts = false },
        renderInRootScaffold = false) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val key = "Ctrl / " + commandKeyLabel()
            // The bundled Web font lacks the en dash. The native UI has system fonts.
            val pageKeys = if (LocalWorkspaceMode.current == WorkspaceMode.Browser) "1 到 4" else "1–4"
            listOf("会话工具" to "\\", "搜索会话" to "K", "新建会话" to "N", "切换页面" to pageKeys, "折叠会话列表" to "B",
                "我的" to ",").forEach { (label, suffix) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label); Text("$key + $suffix", color = palette.onSurfaceVariantSummary)
                }
            }
            Text("Esc · 返回或关闭浮层", color = palette.onSurfaceVariantSummary)
            TextButton(text = "关闭", onClick = { shortcuts = false }, modifier = Modifier.align(Alignment.End))
        }
    }
}

/** A black dimmer cannot darken the stock black dark Surface. Use the stock elevated pair there. */
internal fun miuixSessionCapsuleColors(colors: Colors): Pair<Color, Color> =
    if (colors.onSurface.luminance() > colors.surface.luminance()) {
        colors.surfaceContainerHighest to colors.onSurfaceContainerHighest
    } else colors.surface to colors.onSurface

@Composable
internal fun CapsuleAction(icon: ImageVector, label: String, onClick: (() -> Unit)?) {
    IconButton(onClick = { onClick?.invoke() }, enabled = onClick != null, minWidth = 44.dp, minHeight = 44.dp,
        cornerRadius = 14.dp, backgroundColor = Color.Transparent, modifier = Modifier.miuixKeyboardFocusRing()) {
        VadeIcon(icon, label, size = 19.dp, tint = if (onClick == null) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface)
    }
}
