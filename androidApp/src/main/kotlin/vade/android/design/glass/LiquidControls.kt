package vade.android.design.glass

import android.view.View
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.catalog.components.LiquidButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import androidx.compose.ui.text.style.TextAlign
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.motion.VadeMotion
import vade.android.design.tokens.VadeDesign
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin

val LocalLiquidReducedMotion = staticCompositionLocalOf { false }
internal val LocalBackdropWindow = staticCompositionLocalOf<View?> { null }

/**
 * Only overlay controls may sample their sibling. In-flow controls (including buttons
 * inside cards) must not read the layer that is currently recording them. A new dialog
 * window also cannot reuse its parent's coordinates. Use Kyant's local material canvas
 * there: a real, uniform surface, with optical edges and interactive highlights.
 */
@Composable
internal fun controlBackdrop(): Backdrop {
    val recorded = LocalVadeBackdrop.current
    if (recorded != null && LocalBackdropWindow.current === LocalView.current.rootView) return recorded
    val surface = VadeDesign.colors.surface
    return rememberCanvasBackdrop { drawRect(surface) }
}

/** Keep a short tap visible even when a scrolling parent defers the press until pointer-up. */
@Composable
private fun pressed(source: MutableInteractionSource, enabled: Boolean): Boolean {
    var down by remember(source, enabled) { mutableStateOf(false) }
    LaunchedEffect(source, enabled) {
        if (!enabled) return@LaunchedEffect
        source.interactions.filterIsInstance<PressInteraction>().collectLatest {
            when (it) {
                is PressInteraction.Press -> down = true
                is PressInteraction.Release -> {
                    delay(VadeMotion.ReleaseMs.toLong())
                    down = false
                }
                is PressInteraction.Cancel -> down = false
            }
        }
    }
    return down
}

/** Selected state is controlled by the caller, not inferred from the previous tap. */
@Composable
fun VadeLiquidButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean? = null,
    destructive: Boolean = false,
    outlined: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val t = VadeDesign.tokens
    val skin = LocalAppearance.current?.skin ?: Skin.Glass
    val tier = if (skin == Skin.Glass) vadeGlassTier(LocalView.current.isHardwareAccelerated) else VadeGlassTier.Flat
    val shape = if (skin == Skin.Glass) CircleShape else RoundedCornerShape(t.radii.md)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val colors = t.colors.buttonColors(
        primary = primary, selected = selected == true, destructive = destructive,
        enabled = enabled, pressed = pressed(source, enabled),
    )
    val target = modifier.sizeIn(minWidth = t.metrics.touchTargetMin, minHeight = t.metrics.touchTargetMin)
        .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier)
        .then(if (outlined) Modifier.border(t.metrics.strokeHairline, t.colors.border, shape) else Modifier)
        .then(if (enabled && focused) Modifier.border(t.metrics.strokeBold, colors.ink, shape) else Modifier)
    CompositionLocalProvider(LocalContentColor provides colors.ink) {
        if (skin == Skin.Miuix) {
            Button(
                onClick = onClick, modifier = target, enabled = enabled, interactionSource = source,
                minWidth = t.metrics.touchTargetMin, minHeight = t.metrics.touchTargetMin,
                cornerRadius = t.radii.md,
                colors = ButtonDefaults.buttonColors(
                    color = colors.fill, disabledColor = colors.fill,
                    contentColor = colors.ink, disabledContentColor = colors.ink,
                ),
                insideMargin = PaddingValues(horizontal = t.spacing.space12, vertical = t.spacing.space8),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(t.spacing.space8, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically, content = content,
                )
            }
        } else if (tier == VadeGlassTier.Refraction) {
            LiquidButton(
                onClick = onClick,
                backdrop = controlBackdrop(),
                modifier = target,
                enabled = enabled,
                interactionSource = source,
                isInteractive = !LocalLiquidReducedMotion.current,
                refraction = true,
                tint = if (colors.emphasized) colors.fill else Color.Unspecified,
                surfaceColor = colors.fill.copy(alpha = colors.opacity(t.glass)),
                content = content,
            )
        } else {
            Row(
                target.clip(shape)
                    .vadeGlass(
                        backdrop = if (tier == VadeGlassTier.Blur) controlBackdrop() else null,
                        shape = shape, tintColor = colors.fill,
                        tintAlpha = if (colors.emphasized) 1f else t.glass.fallbackTintAlpha,
                    ).clickable(
                        enabled = enabled, role = Role.Button, onClick = onClick,
                        interactionSource = source, indication = null,
                    )
                    .padding(horizontal = t.spacing.space12, vertical = t.spacing.space8),
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically, content = content,
            )
        }
    }
}

@Composable
internal fun VadeLiquidTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean? = null,
    destructive: Boolean = false,
    outlined: Boolean = false,
) {
    VadeLiquidButton(
        onClick = onClick, modifier = modifier, enabled = enabled, primary = primary,
        selected = selected, destructive = destructive, outlined = outlined,
    ) {
        Text(text, color = LocalContentColor.current, textAlign = TextAlign.Center)
    }
}

/** Kyant 2.0.2 has no LiquidTextField. Leave editing, IME and semantics to Miuix. */
@Composable
fun Modifier.vadeLiquidField(focused: Boolean = false): Modifier {
    val t = VadeDesign.tokens
    return vadeGlass(
        backdrop = if ((LocalAppearance.current?.skin ?: Skin.Glass) == Skin.Glass) controlBackdrop() else null,
        shape = RoundedCornerShape(t.radii.lg),
        tintColor = t.colors.surfaceElevated,
        borderColor = if (focused) t.colors.accent else t.colors.border,
        borderWidth = if (focused) t.metrics.strokeBold else t.metrics.strokeHairline,
        tintAlpha = t.glass.composerAlpha,
    )
}
