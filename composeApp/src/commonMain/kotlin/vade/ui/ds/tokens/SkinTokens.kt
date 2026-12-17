package vade.ui.ds.tokens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vade.ui.ds.theme.Skin

/** Shared values for both renderers. Preserve platform fonts and the safety/status colours. */
fun VadeTokens.withSkin(skin: Skin): VadeTokens {
    if (skin == Skin.Glass) return this
    val material = skin == Skin.Material
    val accent = when {
        material && isDark -> Color(0xFFD0BCFF)
        material -> Color(0xFF5B3A91)
        isDark -> Color(0xFF64DCC4)
        else -> Color(0xFF006354)
    }
    val canvas = when {
        material && isDark -> Color(0xFF17141D)
        material -> Color(0xFFF8F5FD)
        isDark -> Color(0xFF0D1414)
        else -> Color(0xFFF1F6F5)
    }
    val surface = when {
        !isDark -> Color.White
        material -> Color(0xFF211E29)
        else -> Color(0xFF152020)
    }
    val elevated = when {
        material && isDark -> Color(0xFF2D2938)
        material -> Color(0xFFEFE9FA)
        isDark -> Color(0xFF1E2A29)
        else -> Color(0xFFE8F2F0)
    }
    return copy(
        colors = colors.copy(
            primary = accent, secondary = accent, background = canvas, surface = surface,
            surfaceElevated = elevated, divider = if (isDark) Color(0xFF384347) else Color(0xFFD6DFE2),
        ),
        radii = if (material) VadeRadii(12.dp, 16.dp, 22.dp, 28.dp)
            else VadeRadii(6.dp, 8.dp, 12.dp, 16.dp),
        spacing = if (material) spacing.copy(space12 = 14.dp, space16 = 18.dp, space20 = 24.dp)
            else spacing.copy(space12 = 10.dp, space16 = 12.dp, space20 = 16.dp),
        typography = if (material) typography.copy(
            title = typography.title.copy(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium),
            subtitle = typography.subtitle.copy(fontSize = 18.sp, lineHeight = 26.sp),
            body = typography.body.copy(fontSize = 16.sp, lineHeight = 24.sp),
            caption = typography.caption.copy(fontSize = 14.sp, lineHeight = 20.sp),
        ) else typography.copy(
            title = typography.title.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
            subtitle = typography.subtitle.copy(fontSize = 16.sp, lineHeight = 22.sp),
            body = typography.body.copy(fontSize = 14.sp, lineHeight = 20.sp),
            caption = typography.caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
        ),
        motion = if (material) motion.copy(
            fastMs = 150, standardMs = 240, enter = CubicBezierEasing(0f, 0f, .2f, 1f),
            move = CubicBezierEasing(.4f, 0f, .2f, 1f),
        ) else motion.copy(
            fastMs = 110, standardMs = 160, enter = CubicBezierEasing(.16f, .8f, .35f, 1f),
            move = CubicBezierEasing(.2f, .7f, .35f, 1f),
        ),
    )
}
