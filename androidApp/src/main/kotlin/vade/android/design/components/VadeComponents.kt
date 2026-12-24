package vade.android.design.components

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign
import vade.android.design.tokens.VadeMetrics
import vade.ui.icon.VadeIcon

/** The same information hierarchy applies to phone pages and narrow tablet panes. */
internal fun VadeMetrics.stackMetadata(width: Dp, fontScale: Float): Boolean =
    width <= compactRowWidth || fontScale >= largeTextScale

/** Group related content on a solid surface; refraction is reserved for controls. */
@Composable
fun VadeCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = VadeDesign.tokens
    Card(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = t.radii.lg,
        insideMargin = PaddingValues(t.spacing.space16),
        onClick = onClick,
        showIndication = onClick != null,
        content = content,
    )
}

@Composable
fun VadeSection(title: String, modifier: Modifier = Modifier) {
    val t = VadeDesign.tokens
    Text(
        title,
        modifier.padding(start = t.spacing.space4, top = t.spacing.space12, bottom = t.spacing.space4)
            .semantics { heading() },
        color = t.colors.textSecondary,
        style = t.typography.section,
    )
}

@Composable
fun VadeAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val t = VadeDesign.tokens
    var focused by remember { mutableStateOf(false) }
    val ink = when {
        selected == true -> t.colors.onAccent
        !enabled || (secondary && !focused) -> t.colors.textSecondary
        else -> t.colors.textPrimary
    }
    if (secondary) {
        val outline = if (enabled && focused) {
            Modifier.border(t.metrics.strokeBold, ink, RoundedCornerShape(t.radii.md))
        } else Modifier
        IconButton(
            onClick = onClick, enabled = enabled,
            modifier = modifier.onFocusChanged { focused = it.hasFocus }.then(outline)
                .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier),
            minWidth = t.metrics.touchTargetMin, minHeight = t.metrics.touchTargetMin,
            cornerRadius = t.radii.md,
            backgroundColor = if (selected == true) t.colors.accent else Color.Transparent,
        ) {
            VadeIcon(icon, label, size = t.metrics.iconMd, tint = ink)
        }
    } else {
        VadeLiquidButton(onClick = onClick, enabled = enabled, selected = selected, modifier = modifier) {
            VadeIcon(icon, label, size = t.metrics.iconLg, tint = ink)
        }
    }
}
