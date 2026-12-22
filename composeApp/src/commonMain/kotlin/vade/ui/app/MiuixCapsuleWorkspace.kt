package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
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

/** Global navigation and the session library have independent lifetimes. */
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
    val transparency = LocalRailTransparency.current
    var shortcuts by remember { mutableStateOf(false) }
    BackLayer(enabled = shortcuts, onBack = { shortcuts = false })
    val labels = listOf("工作区", "活动", "能力", "设置")
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.surface)) {
        val compact = maxWidth < 600.dp
        val full = maxWidth >= 920.dp
        val chat = selectedTab == 0
        val inChat = chat && detailOpen
        val library = chat && if (compact) !detailOpen else showWideRail
        val railWidth = when {
            maxWidth >= 1300.dp -> 288.dp
            maxWidth >= 960.dp -> 264.dp
            else -> 228.dp
        }
        Column(Modifier.fillMaxSize()) {
            if (!compact || !inChat) Row(
                Modifier.fillMaxWidth().height(if (compact) 54.dp else 68.dp)
                    .background(palette.background).padding(horizontal = if (compact) 12.dp else 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(if (full) Modifier.width(railWidth - 20.dp) else Modifier,
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    WorkspaceMark(26.dp)
                    Text("Vade", style = MiuixTheme.textStyles.title3)
                }
                if (!compact) TabRowWithContour(
                    tabs = labels, selectedTabIndex = selectedTab, onTabSelected = onSelectTab,
                    modifier = Modifier.weight(1f, fill = false).widthIn(max = 428.dp).testTag("miuix-destinations"),
                    minWidth = 70.dp, height = 38.dp, itemSpacing = 4.dp, cornerRadius = 12.dp,
                )
                Spacer(Modifier.weight(if (full) .35f else .04f))
                if (full || compact) Text(status, color = palette.onSurfaceVariantSummary,
                    modifier = Modifier.testTag("miuix-status"), style = MiuixTheme.textStyles.footnote1, maxLines = 1)
                Row(Modifier.testTag("miuix-rail-tools")) {
                    CapsuleAction(VadeIcons.PageList, "快捷键", { shortcuts = true })
                    if (transparency != null) IconButton(
                        onClick = transparency.toggle, enabled = !transparency.locked,
                        minWidth = 44.dp, minHeight = 44.dp, cornerRadius = 14.dp,
                        backgroundColor = if (transparency.solid) palette.secondaryVariant else Color.Transparent,
                        modifier = Modifier.miuixKeyboardFocusRing().semantics { selected = transparency.solid },
                    ) {
                        VadeIcon(VadeIcons.Palette, if (transparency.locked) "降低透明度（跟随系统）" else "降低透明度",
                            size = 19.dp, tint = palette.onSurface)
                    }
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (library) {
                    val rail = if (compact) Modifier.fillMaxSize() else Modifier.width(railWidth).fillMaxHeight()
                    BoxWithConstraints(rail.testTag("miuix-rail")) {
                        val height = maxOf(maxHeight, 340.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).height(height)
                            .padding(horizontal = 8.dp, vertical = 12.dp)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).testTag("miuix-workspace-tools"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { chooser?.invoke() }
                                artifacts?.invoke()
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { onNew?.invoke() }, enabled = onNew != null,
                                    colors = ButtonDefaults.buttonColorsPrimary(), minHeight = 44.dp,
                                    insideMargin = PaddingValues(6.dp), cornerRadius = 14.dp,
                                    modifier = Modifier.weight(1f).testTag("library-new")) {
                                    VadeIcon(VadeIcons.Plus, null, size = 19.dp, tint = palette.onPrimary)
                                    Spacer(Modifier.width(6.dp))
                                    Text("新建会话", color = palette.onPrimary, style = MiuixTheme.textStyles.body2)
                                }
                                IconButton(onClick = onSearch, minHeight = 44.dp, minWidth = 44.dp,
                                    backgroundColor = palette.background, cornerRadius = 14.dp) {
                                    VadeIcon(VadeIcons.Search, "搜索会话", size = 20.dp, tint = palette.onBackground)
                                }
                            }
                            Text("会话列表", modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                style = MiuixTheme.textStyles.footnote1, color = palette.onSurfaceVariantSummary)
                            Box(Modifier.weight(1f).fillMaxWidth().testTag("miuix-session-capsule")) { sessions {} }
                        }
                    }
                }
                if (!compact || !library) {
                    val frame = if (compact) Modifier else Modifier.padding(
                        start = if (library) 0.dp else 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp)
                        .clip(RoundedCornerShape(22.dp))
                    Column(Modifier.weight(1f).fillMaxHeight().then(frame)
                        .background(palette.background).testTag("miuix-page")) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = if (compact) 4.dp else 14.dp)
                            .testTag("miuix-page-header"), verticalAlignment = Alignment.CenterVertically) {
                            if (compact && inChat) CapsuleAction(VadeIcons.Back, "返回", onBack)
                            else if (chat && onToggleWideRail != null) CapsuleAction(VadeIcons.PageList,
                                if (library) "收起会话列表" else "展开会话列表", onToggleWideRail)
                            Text(if (inChat) sessionTitle ?: "会话详情" else
                                listOf("工作区概览", "活动中心", "模块与工具", "偏好与服务")[selectedTab],
                                modifier = Modifier.weight(1f).padding(horizontal = 6.dp).semantics { heading() },
                                style = MiuixTheme.textStyles.title4, color = palette.onBackground,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            headerActions()
                            if (selectedTab == 3 && onManage != null) TextButton(text = "连接管理", onClick = onManage)
                            if (chat && !library) {
                                CapsuleAction(VadeIcons.Search, "搜索会话", onSearch)
                                CapsuleAction(VadeIcons.Compose, "新建会话", onNew)
                            }
                        }
                        HorizontalDivider()
                        chatActions()
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                            if (chat) page() else Box(Modifier.widthIn(max = 1100.dp).fillMaxSize()) { page() }
                        }
                    }
                }
            }
            if (compact && !inChat) NavigationBar(defaultWindowInsetsPadding = false,
                color = palette.background, modifier = Modifier.testTag("miuix-destinations")) {
                VadeAppTabs.forEachIndexed { i, tab ->
                    NavigationBarItem(selected = i == selectedTab, onClick = { onSelectTab(i) },
                        icon = tab.icon, label = labels[i])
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
                "设置" to ",").forEach { (label, suffix) ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label); Text("$key + $suffix", color = palette.onSurfaceVariantSummary)
                }
            }
            Text("Esc · 返回或关闭浮层", color = palette.onSurfaceVariantSummary)
            TextButton(text = "关闭", onClick = { shortcuts = false }, modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
internal fun CapsuleAction(icon: ImageVector, label: String, onClick: (() -> Unit)?) {
    IconButton(onClick = { onClick?.invoke() }, enabled = onClick != null, minWidth = 44.dp, minHeight = 44.dp,
        cornerRadius = 14.dp, backgroundColor = Color.Transparent, modifier = Modifier.miuixKeyboardFocusRing()) {
        VadeIcon(icon, label, size = 19.dp, tint = if (onClick == null) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface)
    }
}
