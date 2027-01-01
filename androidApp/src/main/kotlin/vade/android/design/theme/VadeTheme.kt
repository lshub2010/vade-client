package vade.android.design.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme as materialDark
import androidx.compose.material3.lightColorScheme as materialLight
import androidx.compose.material3.Typography
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import vade.ui.ds.tokens.LocalVadeTokens as LocalLegacyTokens
import vade.ui.ds.tokens.VadeTokens as LegacyTokens
import vade.ui.ds.tokens.withSkin
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import top.yukonga.miuix.kmp.theme.lightColorScheme
import vade.android.design.tokens.LocalVadeTokens
import vade.android.design.tokens.VadeColors
import vade.android.design.tokens.VadeTokens

/**
 * Vade Android 设计系统的主题入口。
 *
 * 职责只有两件：
 *  1. 把 [VadeTokens] 通过 [LocalVadeTokens] 下发给所有 `vade.android.design` 组件；
 *  2. 在内部包一层 miuix 的 [MiuixTheme]，让设计系统里用到的 miuix **非玻璃**基础件
 *     （`Text` / `Switch` / 图标容器）拿到同一套配色与字体。
 *
 * 设计系统只消费自己的令牌：miuix 的配色是把 Vade 语义色**投影**过去的结果，
 * 不是第二个真相。
 *
 * 不提供动态取色（Monet）：设计规范要求**单一强调色**，动态色会把它换掉。
 *
 * @param darkTheme 是否暗色。默认跟随系统；显式传值可强制某一边。
 * @param content 主题内容。
 *
 * 用法：
 * ```
 * VadeTheme {
 *     DesignGallery()
 * }
 * ```
 */
@Composable
fun VadeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    appearance: AppearanceState? = LocalAppearance.current,
    content: @Composable () -> Unit,
) {
    val skin = appearance?.skin ?: Skin.Miuix
    val light = remember(skin) { androidTokens(false, skin) }
    val dark = remember(skin) { androidTokens(true, skin) }
    val tokens = if (darkTheme) dark else light

    val controller = remember(darkTheme, skin) {
        ThemeController(
            colorSchemeMode = ColorSchemeMode.System,
            lightColors = if (skin == Skin.Material) light.colors.toMiuixColors(dark = false) else lightColorScheme(),
            darkColors = if (skin == Skin.Material) dark.colors.toMiuixColors(dark = true) else darkColorScheme(),
            isDark = darkTheme,
        )
    }

    MiuixTheme(
        controller = controller,
        textStyles = remember { defaultTextStyles() },
    ) {
        val c = tokens.colors
        val scheme = remember(tokens) {
            (if (darkTheme) materialDark() else materialLight()).copy(
                primary = c.accent, onPrimary = c.onAccent,
                primaryContainer = c.accent.copy(alpha = .13f), onPrimaryContainer = c.accent,
                secondary = c.accent, onSecondary = c.onAccent,
                secondaryContainer = c.accent.copy(alpha = .12f), onSecondaryContainer = c.accent,
                tertiary = c.accent, onTertiary = c.onAccent,
                background = c.background, onBackground = c.textPrimary,
                surface = c.surface, onSurface = c.textPrimary,
                surfaceVariant = c.surfaceElevated, onSurfaceVariant = c.textSecondary,
                surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceElevated,
                surfaceContainerHighest = c.surfaceElevated, surfaceContainerLow = c.background,
                outline = c.textTertiary, outlineVariant = c.border, surfaceTint = c.accent,
                error = c.danger, onError = c.onDanger,
            )
        }
        val type = remember(tokens) {
            with(tokens.typography) {
                Typography(
                    headlineLarge = display, headlineMedium = title, titleLarge = title,
                    titleMedium = subtitle, bodyLarge = body, bodyMedium = body,
                    bodySmall = caption, labelLarge = body, labelMedium = caption, labelSmall = micro,
                )
            }
        }
        val shapes = remember(tokens) {
            with(tokens.radii) {
                Shapes(
                    extraSmall = RoundedCornerShape(sm), small = RoundedCornerShape(md),
                    medium = RoundedCornerShape(lg), large = RoundedCornerShape(xl),
                    extraLarge = RoundedCornerShape(xl),
                )
            }
        }
        // Existing feature screens still consume their own composition local. Bridge the
        // semantic colours here so a user-selected dark theme survives an in-app handoff.
        val legacy = remember(tokens) {
            val original = LegacyTokens.of(darkTheme).withSkin(if (skin == Skin.Glass) Skin.Miuix else skin)
            original.copy(colors = original.colors.copy(
                background = c.background, onBackground = c.textPrimary,
                surface = c.surface, surfaceElevated = c.surfaceElevated, onSurface = c.textPrimary,
                primary = c.accent, secondary = c.accent, onPrimary = c.onAccent,
                textSecondary = c.textSecondary, divider = c.border, danger = c.danger,
                onDanger = c.onDanger, warning = c.warning, success = c.success,
            ))
        }
        MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes) {
            CompositionLocalProvider(
                LocalAppearance provides appearance,
                LocalVadeTokens provides tokens, LocalLegacyTokens provides legacy,
                LocalContentColor provides c.textPrimary,
                content = content,
            )
        }
    }
}

/**
 * 把 Vade 语义色投影到 miuix 的 `Colors`。
 *
 * 只覆盖设计系统真的会读到的槽位；其余保留 miuix 默认值，避免上游默认值变更时
 * 悄悄改掉我们的页面。`background` 用画布色：miuix 的 `Scaffold` / `Surface` 默认画
 * `background`，设计系统希望玻璃背后的底就是画布。
 */
private fun VadeColors.toMiuixColors(dark: Boolean): Colors {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = surfaceElevated,
        onPrimaryContainer = accent,
        secondary = accent,
        onSecondary = onAccent,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        onBackgroundVariant = textSecondary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceSecondary = textSecondary,
        onSurfaceVariantSummary = textSecondary,
        onSurfaceVariantActions = textSecondary,
        surfaceContainer = surface,
        onSurfaceContainer = textPrimary,
        surfaceContainerHigh = surfaceElevated,
        onSurfaceContainerHigh = textPrimary,
        surfaceContainerHighest = surfaceElevated,
        onSurfaceContainerHighest = textPrimary,
        outline = border,
        dividerLine = border,
        error = danger,
        onError = onDanger,
        errorContainer = surfaceElevated,
        onErrorContainer = danger,
        disabledPrimary = textTertiary,
        disabledOnPrimary = surface,
        disabledPrimaryButton = surfaceElevated,
        disabledOnPrimaryButton = textTertiary,
        disabledOnSurface = textTertiary,
    )
}

/** Project the shared visual hierarchy without changing the Android hit targets or selector metrics. */
internal fun androidTokens(dark: Boolean, skin: Skin): VadeTokens {
    val base = VadeTokens.of(dark)
    // Glass is a material treatment, not a separate palette or spacing system.
    if (skin != Skin.Material) {
        val palette = if (dark) darkColorScheme() else lightColorScheme()
        // Small labels on selected navigation surfaces need a higher-contrast blue
        // than a filled stock switch or slider. Keep their actual Miuix palette unchanged.
        val inkBlue = if (dark) Color(0xFF92BCFF) else Color(0xFF1453AD)
        return base.copy(colors = base.colors.copy(
            background = palette.surface, surface = palette.surfaceContainer,
            surfaceElevated = palette.surfaceContainerHighest, border = palette.outline,
            accent = inkBlue, onAccent = if (dark) Color.Black else Color.White, textPrimary = palette.onSurface,
        ))
    }
    val style = LegacyTokens.of(dark).withSkin(skin)
    return base.copy(
        colors = base.colors.copy(
            background = style.colors.background, surface = style.colors.surface,
            surfaceElevated = style.colors.surfaceElevated, accent = style.colors.primary,
            border = style.colors.divider,
        ),
        spacing = base.spacing.copy(
            space12 = style.spacing.space12, space16 = style.spacing.space16, space20 = style.spacing.space20,
        ),
        radii = base.radii.copy(sm = style.radii.sm, md = style.radii.md, lg = style.radii.lg, xl = style.radii.xl),
        typography = base.typography.copy(
            title = style.typography.title, subtitle = style.typography.subtitle,
            body = style.typography.body, caption = style.typography.caption,
        ),
        motion = base.motion.copy(
            fastMs = style.motion.fastMs, standardMs = style.motion.standardMs,
            enter = style.motion.enter, move = style.motion.move,
        ),
    )
}
