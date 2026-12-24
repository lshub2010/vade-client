package vade.android.design.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.basic.DropdownArrowEndAction
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.window.WindowListPopup
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.tokens.VadeTokens
import vade.ui.navigation.GuardInboundRoute

internal fun VadeTokens.segmentHeight(lineHeight: Dp): Dp =
    maxOf(metrics.segmentTrackHeight, lineHeight + spacing.space32)

internal fun VadeTokens.segmentWidth(labelWidth: Dp): Dp =
    (labelWidth + spacing.space16).coerceIn(metrics.touchTargetMin, metrics.segmentMaxWidth)

/** Account for both contour insets and every inter-tab gap before choosing the control. */
internal fun VadeTokens.segmentStripWidth(count: Int, labelWidth: Dp): Dp =
    metrics.segmentInset * 2 + segmentWidth(labelWidth) * count + spacing.space4 * (count - 1)

@Composable
internal fun VadeSegments(
    tabs: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelected: (Int) -> Unit,
) {
    if (tabs.isEmpty()) return
    val t = VadeDesign.tokens
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // Bound work for module-provided names. The actual tabs retain their complete labels.
    val widest = remember(measurer, density, tabs, t.typography.body) {
        tabs.maxOf { label ->
            measurer.measure(label.take(24), style = t.typography.body, maxLines = 1, softWrap = false).size.width
        }
    }
    val labelWidth = with(density) { widest.toDp() }
    val current = selectedIndex.coerceIn(tabs.indices)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth >= t.segmentStripWidth(tabs.size, labelWidth) &&
            labelWidth + t.spacing.space16 <= t.metrics.segmentMaxWidth
        ) {
            TabRowWithContour(
                tabs = tabs,
                selectedTabIndex = current,
                onTabSelected = { if (it in tabs.indices && it != selectedIndex) onSelected(it) },
                modifier = Modifier.fillMaxWidth(),
                minWidth = t.segmentWidth(labelWidth),
                maxWidth = t.metrics.segmentMaxWidth,
                height = t.segmentHeight(with(density) { t.typography.body.lineHeight.toDp() }),
                cornerRadius = t.radii.md,
                itemSpacing = t.spacing.space4,
                colors = TabRowDefaults.tabRowColors(
                    backgroundColor = t.colors.border.compositeOver(t.colors.surface),
                    contentColor = t.colors.textSecondary,
                    selectedBackgroundColor = t.colors.accent,
                    selectedContentColor = t.colors.onAccent,
                ),
            )
        } else {
            var expanded by remember(tabs) { mutableStateOf(false) }
            GuardInboundRoute { expanded }
            VadeLiquidButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                Text(tabs[current], Modifier.weight(1f), style = t.typography.body)
                DropdownArrowEndAction(t.colors.textSecondary)
            }
            WindowListPopup(show = expanded, enableWindowDim = false, onDismissRequest = { expanded = false }) {
                ListPopupColumn {
                    tabs.forEachIndexed { index, label ->
                        DropdownImpl(label, tabs.size, current == index, index) {
                            expanded = false
                            if (it in tabs.indices && it != current) onSelected(it)
                        }
                    }
                }
            }
        }
    }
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
