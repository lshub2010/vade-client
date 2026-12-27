package vade.android.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import vade.android.design.glass.LocalLiquidReducedMotion
import vade.android.design.glass.controlBackdrop
import vade.android.design.glass.vadeGlass
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import vade.android.design.glass.buttonColors
import vade.android.design.motion.pressScale
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.VadeIcon

/** A small matte plate inside a full touch target. In-content actions still use VadeAction. */
@Composable
internal fun VadeHeaderAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean? = null,
    roundBackPlate: Boolean = false,
    onClick: () -> Unit,
) {
    val t = VadeDesign.tokens
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val colors = t.colors.buttonColors(primary = primary, selected = selected == true, pressed = pressed)
    val skin = LocalAppearance.current?.skin ?: Skin.Miuix
    val shape = when {
        roundBackPlate -> CircleShape
        skin == Skin.Material -> RoundedCornerShape(t.metrics.materialButtonRadius)
        else -> RoundedCornerShape(t.radii.md)
    }
    val plate = if (roundBackPlate && skin == Skin.Glass) {
        Modifier.vadeGlass(backdrop = controlBackdrop(), shape = shape, tintColor = colors.fill,
            tintAlpha = colors.opacity(t.glass))
    } else Modifier.background(colors.fill, shape)
    Box(
        modifier.size(t.metrics.touchTargetMin)
            .then(if (selected == null) Modifier else Modifier.semantics { this.selected = selected })
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(t.metrics.actionPlate)
                .pressScale(source, reducedMotion = LocalLiquidReducedMotion.current)
                .then(plate)
                .then(if (focused) Modifier.border(t.metrics.strokeBold, colors.ink, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            VadeIcon(icon, label, size = t.metrics.iconLg, tint = colors.ink)
        }
    }
}
