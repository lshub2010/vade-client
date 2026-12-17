package vade.android.design.glass

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.material3.Switch as MaterialSwitch
import androidx.compose.material3.SwitchDefaults as MaterialSwitchDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.kyant.backdrop.catalog.components.LiquidToggle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.SwitchDefaults
import vade.android.design.tokens.VadeDesign
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin

/** One TalkBack/keyboard target and one tap handler across the label and the thumb. */
@Composable
internal fun VadeSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: Boolean = false,
    label: @Composable ColumnScope.() -> Unit,
) {
    val t = VadeDesign.tokens
    Row(
        modifier.fillMaxWidth().heightIn(min = t.metrics.choiceMinHeight)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(t.spacing.space12),
    ) {
        if (leading) Toggle(checked, enabled, onCheckedChange)
        Column(Modifier.weight(1f).padding(vertical = t.spacing.space8), content = label)
        if (!leading) Toggle(checked, enabled, onCheckedChange)
    }
}

@Composable
private fun Toggle(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val t = VadeDesign.tokens
    val c = t.colors
    val tier = vadeGlassTier(LocalView.current.isHardwareAccelerated)
    val tracks = c.switchColors(enabled)
    val skin = LocalAppearance.current?.skin ?: Skin.Glass
    if (skin == Skin.Material) {
        MaterialSwitch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
            colors = MaterialSwitchDefaults.colors(
                checkedTrackColor = tracks.on, uncheckedTrackColor = tracks.off,
                checkedThumbColor = c.onAccent, uncheckedThumbColor = c.onAccent,
                disabledCheckedTrackColor = tracks.on, disabledUncheckedTrackColor = tracks.off,
            ),
        )
    } else if (skin == Skin.Glass && tier != VadeGlassTier.Flat) {
        LiquidToggle(
            selected = checked, onSelect = onCheckedChange, enabled = enabled,
            modifier = Modifier.heightIn(min = t.metrics.choiceMinHeight),
            trackHeight = t.metrics.switchTrackHeight,
            backdrop = controlBackdrop(), reducedMotion = LocalLiquidReducedMotion.current,
            refraction = tier == VadeGlassTier.Refraction,
            accentColor = tracks.on, trackColor = tracks.off, thumbColor = c.onAccent,
        )
    } else {
        Switch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
            colors = SwitchDefaults.switchColors(
                checkedThumbColor = c.onAccent, uncheckedThumbColor = c.onAccent,
                disabledCheckedThumbColor = c.onAccent, disabledUncheckedThumbColor = c.onAccent,
                checkedTrackColor = tracks.on, uncheckedTrackColor = tracks.off,
                disabledCheckedTrackColor = tracks.on, disabledUncheckedTrackColor = tracks.off,
            ),
        )
    }
}
