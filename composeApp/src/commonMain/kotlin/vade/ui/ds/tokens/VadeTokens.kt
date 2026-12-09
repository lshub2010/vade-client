package vade.ui.ds.tokens

import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vade.ui.ds.motion.VadeMotion

/**
 * Vade 设计系统的语义令牌（design system tokens）。
 *
 * 这一层**不依赖 `vade.ui.skin.Skin` 接口**：旧皮肤（material / miuix / glass）是上一代
 * 体系，本设计系统从 0 起炉灶，只消费自己的令牌。任何组件读色/读间距都必须经过这里，
 * 不允许直接写字面量。
 *
 * 结构：
 *  - [VadeColors] —— 亮/暗两套语义色（background / surface / primary / danger / …）；
 *  - [VadeSpacing] —— 4 基准阶梯（4/8/12/16/20/24/32/48）；
 *  - [VadeRadii] —— sm 8 / md 12 / lg 16 / xl 24 / full；
 *  - [VadeTypography] —— 6 档字号，带行高与字重；
 *  - [VadeMotionTokens] —— 时长（fast 120 / standard 200 / slow 300 / drawer 400）；
 *  - [VadeGlassTokens] —— 玻璃层自己的模糊/折射/描边参数。
 *
 * 用 [LocalVadeTokens] 下发；[VadeDesign] 是组件里最短的读取口。默认值给的是亮色令牌，
 * 这样孤立预览 / 漏包 `VadeTheme` 时页面仍然是可读的，而不是抛异常白屏。
 */
@Immutable
data class VadeTokens(
    val colors: VadeColors,
    val spacing: VadeSpacing,
    val radii: VadeRadii,
    val typography: VadeTypography,
    val motion: VadeMotionTokens,
    val glass: VadeGlassTokens,
    val isDark: Boolean,
) {
    companion object {
        /** 亮色令牌。 */
        fun light(): VadeTokens = VadeTokens(
            colors = VadeColors.light(),
            spacing = VadeSpacing(),
            radii = VadeRadii(),
            typography = VadeTypography(),
            motion = VadeMotionTokens(),
            glass = VadeGlassTokens(),
            isDark = false,
        )

        /** 暗色令牌。 */
        fun dark(): VadeTokens = VadeTokens(
            colors = VadeColors.dark(),
            spacing = VadeSpacing(),
            radii = VadeRadii(),
            typography = VadeTypography(),
            motion = VadeMotionTokens(),
            glass = VadeGlassTokens(),
            isDark = true,
        )

        /** 按 [dark] 选一套。 */
        fun of(dark: Boolean): VadeTokens = if (dark) dark() else light()
    }
}

/**
 * 语义颜色。亮/暗是**两套值**，不是把亮色调暗：暗色是纯深底面 + 提亮的强调色，
 * 亮色是浅灰画布 + 压深一档的强调色（正文/按钮都过 4.5:1，见各值注释）。
 */
@Immutable
data class VadeColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val primary: Color,
    val secondary: Color,
    val danger: Color,
    val success: Color,
    val warning: Color,
    val onBackground: Color,
    val onSurface: Color,
    val onPrimary: Color,
    val onDanger: Color,
    val textSecondary: Color,
    val textDisabled: Color,
    val divider: Color,
) {
    companion object {

        /**
         * 亮色。强调色压深过：`#2A62D4` 配白字 5.53:1，`#C93030` 5.32:1，
         * `#9A5B00` 在 `#F5F5F7` 上 4.98:1 —— 三个都过 4.5:1 硬线，不是"看着行"。
         */
        fun light(): VadeColors = VadeColors(
            background = Color(0xFFF5F5F7),
            surface = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFFFFFFF),
            primary = Color(0xFF2A62D4),
            secondary = Color(0xFF6E5AE6),
            danger = Color(0xFFC93030),
            success = Color(0xFF2F7D5A),
            warning = Color(0xFF9A5B00),
            onBackground = Color(0xFF111114),
            onSurface = Color(0xFF1A1A1F),
            onPrimary = Color(0xFFFFFFFF),
            onDanger = Color(0xFFFFFFFF),
            textSecondary = Color(0xFF5F5F66),
            textDisabled = Color(0xFF9A9AA0),
            divider = Color(0x1A000000L),
        )

        /**
         * 暗色。强调色是提亮档（`#5B8DEF` 配深字 5.80:1 / `#FF6B5E` 7.05:1），
         * 正文 `#EDEDF2` 在 `#0B0B0E` 上 16.84:1。
         */
        fun dark(): VadeColors = VadeColors(
            background = Color(0xFF0B0B0E),
            surface = Color(0xFF17171C),
            surfaceElevated = Color(0xFF22222A),
            primary = Color(0xFF5B8DEF),
            secondary = Color(0xFF9B8CFF),
            danger = Color(0xFFFF6B5E),
            success = Color(0xFF4FD1A0),
            warning = Color(0xFFE8A33D),
            onBackground = Color(0xFFEDEDF2),
            onSurface = Color(0xFFEDEDF2),
            onPrimary = Color(0xFF0B1220),
            onDanger = Color(0xFF1A0503),
            textSecondary = Color(0xFF9A9AA0),
            textDisabled = Color(0xFF5A5A62),
            divider = Color(0x33FFFFFFL),
        )
    }
}

/** 4 基准的间距阶梯。名字就是数值，避免 `small/medium` 在不同组件里漂移。 */
@Immutable
data class VadeSpacing(
    val space4: Dp = 4.dp,
    val space8: Dp = 8.dp,
    val space12: Dp = 12.dp,
    val space16: Dp = 16.dp,
    val space20: Dp = 20.dp,
    val space24: Dp = 24.dp,
    val space32: Dp = 32.dp,
    val space48: Dp = 48.dp,
)

/** 圆角阶梯。`full` 用 999dp 而不是 `CircleShape`：同一条 `RoundedCornerShape` 才能在
 * backdrop 的 `lens` 里拿到 SDF（`Capsule` 另有 `com.kyant.shapes.Capsule` 专供玻璃层）。 */
@Immutable
data class VadeRadii(
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val full: Dp = 999.dp,
)

/**
 * 字号阶梯。每档都显式带 `lineHeight` 与 `fontWeight` —— 不继承外部默认值，
 * 否则 miuix/平台默认会悄悄改变行高（旧皮肤踩过的坑）。
 */
@Immutable
data class VadeTypography(
    /** 34/40，700 —— 展厅/空态的展示标题。 */
    val display: TextStyle = TextStyle(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Default,
    ),
    /** 24/30，600 —— 页面标题。 */
    val title: TextStyle = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Default,
    ),
    /** 17/24，600 —— 区块/卡片标题。 */
    val subtitle: TextStyle = TextStyle(
        fontSize = 17.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Default,
    ),
    /** 15/22，400 —— 正文。 */
    val body: TextStyle = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        fontFamily = FontFamily.Default,
    ),
    /** 13/18，400 —— 次要说明。 */
    val caption: TextStyle = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        fontFamily = FontFamily.Default,
    ),
    /** 11/14，500 —— 标签、徽标。 */
    val micro: TextStyle = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Default,
    ),
)

/**
 * 动效令牌：时长 + 三条曲线，单位毫秒。
 *
 * 数值的唯一来源是 `ds/motion/VadeMotion.kt` 的常量；这里把它们装进数据类，
 * 让主题/组件可以只拿一个 `VadeTokens` 就拿到全部动效参数，也避免两份会漂移的数字。
 *
 * 上限 300ms（emil 标准），抽屉单独放到 400ms。
 */
@Immutable
data class VadeMotionTokens(
    val fastMs: Int = VadeMotion.FastMs,
    val standardMs: Int = VadeMotion.StandardMs,
    val slowMs: Int = VadeMotion.SlowMs,
    val drawerMs: Int = VadeMotion.DrawerMs,
    /** 强 ease-out：进入/退出。 */
    val enter: Easing = VadeMotion.Enter,
    /** 屏幕内移动。 */
    val move: Easing = VadeMotion.Move,
    /** 抽屉。 */
    val drawer: Easing = VadeMotion.Drawer,
)

/** 玻璃层参数（模糊半径 / 折射高度与位移 / 底色透明度 / 描边透明度）。 */
@Immutable
data class VadeGlassTokens(
    /** 背景模糊半径 20dp。 */
    val blurRadius: Dp = 20.dp,
    /** 折射带高度 12dp（只扰动边缘，中心保持清晰）。 */
    val lensHeight: Dp = 12.dp,
    /** 折射位移上限 24dp。 */
    val lensAmount: Dp = 24.dp,
    /** 玻璃底色不透明度：亮色下白 45% / 暗色下 surface 45%。 */
    val tintAlpha: Float = 0.45f,
    /** 降级（无 backdrop）时的描边不透明度。 */
    val borderAlpha: Float = 0.55f,
)

/** 令牌的 CompositionLocal。默认给亮色，让孤立预览也不白屏。 */
val LocalVadeTokens = staticCompositionLocalOf { VadeTokens.light() }

/**
 * 组件里最短的读取口：`VadeDesign.colors.primary` / `VadeDesign.spacing.space16`。
 *
 * 用 object 而不是名为 `VadeTheme` 的伴随对象，是为了和 `ds/theme/VadeTheme.kt` 里的
 * `VadeTheme(...)` 函数不抢同一个名字。
 */
object VadeDesign {

    val tokens: VadeTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current

    val colors: VadeColors
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.colors

    val spacing: VadeSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.spacing

    val radii: VadeRadii
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.radii

    val typography: VadeTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.typography

    val motion: VadeMotionTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.motion

    val glass: VadeGlassTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.glass

    val isDark: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.isDark
}
