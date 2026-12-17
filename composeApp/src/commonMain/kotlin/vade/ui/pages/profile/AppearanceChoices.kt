package vade.ui.pages.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageText

/** Reflow even inside a narrow dock pane. Each choice keeps its whole label and one focus target. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> AppearanceChoices(
    title: String, values: List<T>, current: T, label: (T) -> String, choose: (T) -> Unit,
) {
    val t = VadeDesign.tokens
    PageSectionLabel(title)
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup().padding(vertical = t.spacing.space8),
        horizontalArrangement = Arrangement.spacedBy(t.spacing.space4),
        verticalArrangement = Arrangement.spacedBy(t.spacing.space4),
    ) {
        values.forEach { option ->
            val selected = current == option
            val ink = if (selected) t.colors.onPrimary else t.colors.onSurface
            Row(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(t.radii.md))
                    .background(if (selected) t.colors.primary else t.colors.surfaceElevated)
                    .selectable(selected, role = Role.RadioButton) { choose(option) }
                    .padding(horizontal = t.spacing.space8, vertical = t.spacing.space8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space4),
            ) {
                Box(Modifier.size(14.dp)) {
                    if (selected) VadeIcon(VadeIcons.Check, null, size = 14.dp, tint = ink)
                }
                PageText(label(option), style = t.typography.caption, color = ink)
            }
        }
    }
}
