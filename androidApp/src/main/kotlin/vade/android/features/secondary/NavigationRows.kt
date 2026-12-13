package vade.android.features.secondary

import androidx.compose.foundation.layout.*
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import vade.android.design.glass.vadeLiquidField
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/** A group is one continuous surface. The entire row, including the gutters, is a target. */
internal data class Link(
    val to: Destination,
    val icon: ImageVector,
    val detail: String = "",
    val title: String = to.label,
    val count: Int = 0,
)

@Composable internal fun NavGroup(
    title: String?,
    go: (Destination) -> Unit,
    vararg items: Link?,
) {
    val t = VadeDesign.tokens
    Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        if (title != null) Text(title, Modifier.padding(start = t.spacing.space4).semantics { heading() },
            style = t.typography.section, color = t.colors.textSecondary)
        Card(Modifier.fillMaxWidth(), cornerRadius = t.radii.lg, insideMargin = PaddingValues(t.metrics.zero)) {
            items.filterNotNull().forEachIndexed { index, link ->
                if (index > 0) HorizontalDivider(
                    Modifier.padding(start = t.spacing.space16 + t.metrics.iconMd + t.spacing.space12),
                    thickness = t.metrics.strokeHairline, color = t.colors.border)
                BasicComponent(
                    title = link.title,
                    summary = link.detail.takeIf { it.isNotBlank() },
                    startAction = {
                        VadeIcon(link.icon, null, size = t.metrics.iconMd, tint = t.colors.textSecondary)
                    },
                    endActions = {
                        if (link.count > 0) Badge(containerColor = t.colors.accent, contentColor = t.colors.onAccent) {
                            Text(link.count.toString(), style = t.typography.caption)
                        }
                        VadeIcon(VadeIcons.ChevronRight, null, Modifier.padding(start = t.spacing.space8),
                            size = t.metrics.iconSm, tint = t.colors.textTertiary)
                    },
                    insideMargin = PaddingValues(horizontal = t.spacing.space16, vertical = t.spacing.space12),
                    role = Role.Button,
                    onClick = { go(link.to) },
                )
            }
        }
    }
}

/** Use Miuix’s own scrollable selector and selection semantics, including at large font scales. */
@Composable internal fun <T> Segments(
    items: List<Pair<T, String>>,
    selected: T,
    change: (T) -> Unit,
) {
    if (items.isEmpty()) return
    val t = VadeDesign.tokens
    val index = items.indexOfFirst { it.first == selected }
    TabRowWithContour(
        tabs = items.map { it.second },
        selectedTabIndex = index.coerceAtLeast(0),
        onTabSelected = { i -> if (i != index && i in items.indices) change(items[i].first) },
        modifier = Modifier.fillMaxWidth(),
        height = t.metrics.touchTargetMin,
        itemSpacing = t.spacing.space4,
        colors = TabRowDefaults.tabRowColors(
            backgroundColor = t.colors.border, contentColor = t.colors.textSecondary,
            selectedBackgroundColor = t.colors.surface, selectedContentColor = t.colors.accent,
        ),
    )
}

@Composable internal fun EmptyState(title: String, detail: String = "", icon: ImageVector = VadeIcons.Empty) {
    val t = VadeDesign.tokens
    Column(Modifier.fillMaxWidth().padding(vertical = t.spacing.space24),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
        VadeIcon(icon, null, size = t.metrics.iconLg, tint = t.colors.textTertiary)
        Section(title)
        if (detail.isNotBlank()) Hint(detail)
    }
}

internal val skillLink = Link(Destination.Skills, MetaIcons["book"] ?: VadeIcons.PageList, "说明、依赖与版本")
internal val memoryLink = Link(Destination.Memory, MetaIcons["brain"] ?: VadeIcons.Archive, "查看、整理与恢复记忆")


// Only the optical surface is supplied by Kyant. The editor, semantics and IME stay in Miuix.
// Keep cursorBrush explicit at call sites: Miuix otherwise derives the caret from transparent borderColor.
@Composable internal fun Modifier.editorSurface(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }.vadeLiquidField(focused)
}

@Composable internal fun editorColors() = TextFieldDefaults.textFieldColors(
    backgroundColor = Color.Transparent,
    labelColor = VadeDesign.colors.textSecondary,
    borderColor = Color.Transparent,
)
