package vade.android.design.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.components.VadeSection
import vade.android.design.glass.*
import vade.android.design.theme.VadeTheme
import vade.android.design.glass.VadeLiquidButton
import vade.android.design.tokens.VadeDesign

/** Inline in Preferences. Preview choices deliberately don't write to app settings. */
@Composable
fun DesignGallery(modifier: Modifier = Modifier) {
    val initial = VadeDesign.isDark
    var dark by rememberSaveable(initial) { mutableStateOf(initial) }
    VadeTheme(darkTheme = dark) {
        val t = VadeDesign.tokens
        val c = t.colors
        Column(
            modifier.fillMaxWidth().background(c.background).padding(t.spacing.space16),
            verticalArrangement = Arrangement.spacedBy(t.spacing.space8),
        ) {
            Text("Vade", color = c.textPrimary, style = t.typography.display)
            Text("设计预览", color = c.textPrimary, style = t.typography.title)
            Text("外观仅在这里生效", color = c.textSecondary, style = t.typography.body)
            VadeLiquidButton(
                onClick = { dark = !dark }, modifier = Modifier.fillMaxWidth(), primary = true,
            ) {
                Text(if (dark) "预览浅色" else "预览深色", color = c.onAccent, style = t.typography.subtitle)
            }
            VadeSection("语义色与圆角")
            Row(horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                listOf(c.accent, c.success, c.warning, c.danger).zip(
                    listOf(t.radii.sm, t.radii.md, t.radii.lg, t.radii.xl),
                ).forEach { (color, radius) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(t.metrics.demoBox)
                            .background(color, RoundedCornerShape(radius)))
                        Text(radius.value.toInt().toString(), color = c.textSecondary, style = t.typography.micro)
                    }
                }
            }
            VadeSection("间距 · dp")
            Row(horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                with(t.spacing) {
                    listOf(space4, space8, space12, space16, space20, space24, space32, space48)
                }.forEach { step ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.height(t.spacing.space48), contentAlignment = Alignment.BottomCenter) {
                            Box(Modifier.width(t.metrics.spacingBarHeight).height(step)
                                .background(c.accent, RoundedCornerShape(t.radii.sm)))
                        }
                        Text(step.value.toInt().toString(), color = c.textSecondary, style = t.typography.micro)
                    }
                }
            }
            VadeSection("玻璃与兼容模式")
            val backdrop = rememberVadeBackdrop()
            VadeBackdropHost(
                backdrop,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(t.radii.lg)),
                background = {
                    Row(Modifier.fillMaxSize()) {
                        repeat(8) { index ->
                            val color = if (index % 2 == 0) c.accent else c.success
                            Box(Modifier.weight(1f).fillMaxHeight().background(color.copy(alpha = .5f)))
                        }
                    }
                },
            ) {
                Row(Modifier.fillMaxWidth().padding(t.spacing.space12),
                    horizontalArrangement = Arrangement.spacedBy(t.spacing.space8)) {
                    val label = when (vadeGlassTier()) {
                        VadeGlassTier.Refraction -> "折射"
                        VadeGlassTier.Blur -> "模糊"
                        VadeGlassTier.Flat -> "兼容"
                    }
                    listOf(label, "强制兼容").forEachIndexed { index, text ->
                        Box(
                            Modifier.weight(1f).heightIn(min = t.metrics.touchTargetMin)
                                .vadeGlass(backdrop = if (index == 0) backdrop else null),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text, color = c.textPrimary, style = t.typography.caption)
                        }
                    }
                }
            }
        }
    }
}
