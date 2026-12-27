package vade.android.design.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.tokens.VadeTokens

internal fun VadeTokens.segmentHeight(lineHeight: Dp): Dp =
    maxOf(metrics.segmentTrackHeight, lineHeight + spacing.space32)

internal fun VadeTokens.segmentWidth(labelWidth: Dp): Dp =
    (labelWidth + spacing.space16).coerceIn(metrics.touchTargetMin, metrics.segmentMaxWidth)

/** Let Miuix scroll rather than squeezing labels as the pane narrows or system type grows. */
@Composable
internal fun VadeSegments(
    tabs: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelected: (Int) -> Unit,
) {
    if (tabs.isEmpty()) return
    val t = VadeDesign.tokens
    val miuix = vade.ui.ds.theme.LocalAppearance.current?.skin != vade.ui.ds.theme.Skin.Material
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // Bound work for module-provided names. The actual tabs retain their complete labels.
    val widest = remember(measurer, tabs, t.typography.body) {
        tabs.maxOf { label ->
            measurer.measure(label.take(24), style = t.typography.body, maxLines = 1, softWrap = false).size.width
        }
    }
    TabRowWithContour(
        tabs = tabs,
        selectedTabIndex = selectedIndex.coerceIn(tabs.indices),
        onTabSelected = { if (it in tabs.indices && it != selectedIndex) onSelected(it) },
        modifier = modifier.fillMaxWidth(),
        minWidth = t.segmentWidth(with(density) { widest.toDp() }),
        maxWidth = t.metrics.segmentMaxWidth,
        height = t.segmentHeight(with(density) { t.typography.body.lineHeight.toDp() }),
        cornerRadius = t.radii.md,
        itemSpacing = t.spacing.space4,
        colors = TabRowDefaults.tabRowColors(
            backgroundColor = if (miuix) t.colors.background else t.colors.border.compositeOver(t.colors.surface),
            contentColor = t.colors.textSecondary,
            selectedBackgroundColor = if (miuix) t.colors.surface else t.colors.accent,
            selectedContentColor = if (miuix) t.colors.textPrimary else t.colors.onAccent,
        ),
    )
}

/** A single-choice chip keeps the same glass material as the other in-content controls. */
@Composable
internal fun VadeChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    VadeLiquidTextButton(
        text = label, onClick = onClick, enabled = enabled, selected = selected,
        modifier = Modifier.heightIn(min = VadeDesign.metrics.choiceMinHeight)
            .semantics { role = Role.RadioButton },
    )
}
