package vade.ui.ds.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.LocalMiuixWorkspace
import vade.ui.app.LocalMiuixAppearance
import vade.ui.platform.VadeFonts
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
import vade.ui.ds.tokens.LocalVadeTokens
import vade.ui.ds.tokens.VadeColors
import vade.ui.ds.tokens.VadeTokens
import vade.ui.ds.tokens.withSkin

/**
 * Vade 设计系统的主题入口。
 *
 * 职责只有两件：
 *  1. 把 [VadeTokens] 通过 [LocalVadeTokens] 下发给所有 `ds` 组件；
 *  2. 在内部包一层 miuix 的 [MiuixTheme]，让设计系统里用到的 miuix 基础件
 *     （`Text` / `Switch` / `Icon` …）拿到同一套配色与字体。
 *
 * @param darkTheme 是否暗色。默认跟随系统；显式传值可强制某一边。
 * @param dynamicColor 是否启用动态取色（Android 12+ Monet）。**默认关**：动态色会
 *   覆盖品牌色，设计系统只把它当可选能力。Android 12 以下 / Desktop / Wasm 上
 *   miuix 会回落到 [lightPalette] / [darkPalette]，不会崩。
 * @param content 主题内容。
 *
 * 用法：
 * ```
 * VadeTheme {
 *     DesignSystemGallery()
 * }
 * ```
 *
 * 说明：`ThemeController` 是所有目标的公共 API；`MonetSystem` 在非 Android 目标上
 * 由 miuix 自行回落到静态配色（库内 `platformDynamicColors` 的 actual）。
 */
@Composable
fun VadeTheme(
    darkTheme: Boolean = preferredVadeDarkTheme(),
    dynamicColor: Boolean = false,
    appearance: AppearanceState? = LocalAppearance.current,
    content: @Composable () -> Unit,
) {
    val workspace = LocalWorkspaceMode.current != null
    val stock = LocalMiuixWorkspace.current
    val skin = if (stock) Skin.Miuix else appearance?.skin ?: Skin.Glass
    val defaults = remember(skin, darkTheme) { VadeTokens.of(darkTheme).withSkin(skin) }
    val lightPalette = if (stock) null else remember(workspace, skin) {
        val base = VadeColors.light()
        val palette = if (!workspace) base else base.copy(
            background = Color(0xFFF6F7F9), surfaceElevated = Color(0xFFF0F2F6),
            primary = Color(0xFF1A51B9), onSurface = Color(0xFF171A21),
            onBackground = Color(0xFF171A21), textSecondary = Color(0xFF494E59),
            textDisabled = Color(0xFF646B77), divider = Color(0xFFE4E4E7),
        )
        VadeTokens.light().copy(colors = palette).withSkin(skin).colors
    }
    val darkPalette = if (stock) null else remember(workspace, skin) {
        val base = VadeColors.dark()
        val palette = if (!workspace) base else base.copy(
            background = Color(0xFF0E1014), surface = Color(0xFF181B21),
            surfaceElevated = Color(0xFF20232A), primary = Color(0xFF8EB8FF),
            textSecondary = Color(0xFFB3B6C0), textDisabled = Color(0xFF9398A5),
            divider = Color(0x14FFFFFF),
        )
        VadeTokens.dark().copy(colors = palette).withSkin(skin).colors
    }
    val base = if (darkTheme) darkPalette else lightPalette

    val controller = if (stock) {
        remember(darkTheme) {
            // Do not provide colors, a seed, or a Monet mode: read the library defaults unmodified.
            ThemeController(colorSchemeMode = if (darkTheme) ColorSchemeMode.Dark else ColorSchemeMode.Light)
        }
    } else remember(darkTheme, dynamicColor, workspace, skin) {
        ThemeController(
            colorSchemeMode = if (dynamicColor) ColorSchemeMode.MonetSystem else ColorSchemeMode.System,
            lightColors = requireNotNull(lightPalette).toMiuixColors(dark = false),
            darkColors = requireNotNull(darkPalette).toMiuixColors(dark = true),
            isDark = darkTheme,
        )
    }

    // CanvasKit has no system CJK fallback. Both control labels and manual type tokens
    // must observe the platform font generation, including the first-run gate.
    val fontGeneration = if (workspace) VadeFonts.generation else 0
    val type = remember(fontGeneration) {
        val styles = defaultTextStyles()
        if (fontGeneration == 0) styles else defaultTextStyles(
            main = styles.main.copy(fontFamily = VadeFonts.sans),
            paragraph = styles.paragraph.copy(fontFamily = VadeFonts.sans),
            body1 = styles.body1.copy(fontFamily = VadeFonts.sans),
            body2 = styles.body2.copy(fontFamily = VadeFonts.sans),
            button = styles.button.copy(fontFamily = VadeFonts.sans),
            footnote1 = styles.footnote1.copy(fontFamily = VadeFonts.sans),
            footnote2 = styles.footnote2.copy(fontFamily = VadeFonts.sans),
            headline1 = styles.headline1.copy(fontFamily = VadeFonts.sans),
            headline2 = styles.headline2.copy(fontFamily = VadeFonts.sans),
            subtitle = styles.subtitle.copy(fontFamily = VadeFonts.sans),
            title1 = styles.title1.copy(fontFamily = VadeFonts.sans),
            title2 = styles.title2.copy(fontFamily = VadeFonts.sans),
            title3 = styles.title3.copy(fontFamily = VadeFonts.sans),
            title4 = styles.title4.copy(fontFamily = VadeFonts.sans),
        )
    }
    MiuixTheme(
        controller = controller,
        textStyles = type,
    ) {
        // dynamicColor 打开时，miuix 可能已经把强调色换成了 Monet 色；Vade 令牌要跟着走，
        // 否则玻璃按钮和它内部的 miuix 文本会各说各话。静态模式直接用字面量，零推导。
        val miuixColors = MiuixTheme.colorScheme
        val effective = if (stock) {
            // Only status colors without Miuix counterparts stay product semantics.
            // Construct from the live roles: Miuix mutates one Colors instance on mode changes.
            (if (darkTheme) VadeColors.dark() else VadeColors.light()).derivedFrom(miuixColors)
        } else {
            val legacy = requireNotNull(base)
            val derived = remember(miuixColors, legacy) { legacy.derivedFrom(miuixColors) }
            if (dynamicColor) derived else legacy
        }
        val typography = remember(fontGeneration, defaults) {
            val styles = defaults.typography
            if (fontGeneration == 0) styles else styles.copy(
                display = styles.display.copy(fontFamily = VadeFonts.sans),
                title = styles.title.copy(fontFamily = VadeFonts.sans),
                subtitle = styles.subtitle.copy(fontFamily = VadeFonts.sans),
                body = styles.body.copy(fontFamily = VadeFonts.sans),
                caption = styles.caption.copy(fontFamily = VadeFonts.sans),
                micro = styles.micro.copy(fontFamily = VadeFonts.sans),
            )
        }
        val tokens = remember(effective, darkTheme, typography, workspace, defaults) {
            VadeTokens(
                colors = effective,
                spacing = defaults.spacing,
                radii = defaults.radii,
                typography = typography,
                motion = defaults.motion,
                glass = if (workspace) defaults.glass.copy(tintAlpha = .78f, borderAlpha = if (darkTheme) .09f else .72f)
                else defaults.glass,
                isDark = darkTheme,
            )
        }
        CompositionLocalProvider(LocalVadeTokens provides tokens, LocalAppearance provides appearance) {
            content()
        }
    }
}

@Composable
private fun preferredVadeDarkTheme(): Boolean {
    val systemDark = isSystemInDarkTheme()
    return LocalMiuixAppearance.current?.dark(systemDark) ?: LocalAppearance.current?.dark(systemDark) ?: systemDark
}

/**
 * 把 Vade 语义色投影到 miuix 的 `Colors`。
 *
 * 只覆盖设计系统真的会读到的槽位；其余保留 miuix 默认值，避免上游默认值变更时
 * 悄悄改掉我们的页面。`background` 用 `surface` 而不是 `canvas`：miuix 的
 * `Scaffold`/`Surface` 默认画 `background`，设计系统希望玻璃背后的底就是 surface。
 */
private fun VadeColors.toMiuixColors(dark: Boolean): Colors {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primary.copy(alpha = 0.14f),
        onPrimaryContainer = primary,
        secondary = secondary,
        onSecondary = onPrimary,
        secondaryContainer = surfaceElevated,
        onSecondaryContainer = onSurface,
        background = background,
        onBackground = onBackground,
        onBackgroundVariant = textSecondary,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceElevated,
        onSurfaceSecondary = textSecondary,
        onSurfaceVariantSummary = textSecondary,
        onSurfaceVariantActions = textSecondary,
        surfaceContainer = surface,
        onSurfaceContainer = onSurface,
        surfaceContainerHigh = surfaceElevated,
        onSurfaceContainerHigh = onSurface,
        surfaceContainerHighest = surfaceElevated,
        onSurfaceContainerHighest = onSurface,
        outline = divider.copy(alpha = 0.6f),
        dividerLine = divider,
        error = danger,
        onError = onDanger,
        errorContainer = danger.copy(alpha = 0.14f),
        onErrorContainer = danger,
        disabledPrimary = textDisabled,
        disabledOnPrimary = surface,
        disabledPrimaryButton = surfaceElevated,
        disabledOnPrimaryButton = textDisabled,
        disabledOnSurface = textDisabled,
    )
}

/**
 * Monet 生效后，从 miuix 的 `Colors` 反推 Vade 语义色。
 *
 * 只让「会被动态色影响」的槽位跟随（背景/表面/强调/危险/文字层级）；`success` /
 * `warning` 仍用设计系统的固定值 —— Monet 的种子色里没有语义上的"成功/警告"，
 * 跟着变只会让状态色失去含义。
 */
private fun VadeColors.derivedFrom(c: Colors): VadeColors = copy(
    background = c.background,
    surface = c.surface,
    surfaceElevated = c.surfaceContainerHigh,
    primary = c.primary,
    secondary = c.secondary,
    danger = c.error,
    onBackground = c.onBackground,
    onSurface = c.onSurface,
    onPrimary = c.onPrimary,
    onDanger = c.onError,
    textSecondary = c.onSurfaceSecondary,
    textDisabled = c.disabledOnSurface,
    divider = c.dividerLine,
)
