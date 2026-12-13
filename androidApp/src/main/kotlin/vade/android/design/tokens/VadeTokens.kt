package vade.android.design.tokens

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
import vade.android.design.motion.VadeMotion

/**
 * Vade Android 设计系统的**全部**令牌。
 *
 * 纪律（判据 4）：颜色 / 间距 / 圆角 / 字号 / 动效 / 玻璃参数只在这里出现字面量。
 * 其它文件一律读 [VadeDesign]，禁止 `Color(0x…)` 与裸 `.dp` / `.sp`。
 *
 * 结构：
 *  - [VadeColors]     —— 亮/暗两套语义色（两套值，不是把亮色调暗）；
 *  - [VadeSpacing]    —— 4 基准间距阶梯；
 *  - [VadeRadii]      —— 圆角阶梯；
 *  - [VadeTypography] —— 字号阶梯（每档显式带行高与字重）；
 *  - [VadeMotionTokens] —— 时长 + 三条曲线 + 按压缩放（数值唯一来源是 [VadeMotion]）；
 *  - [VadeGlassTokens] —— 玻璃层参数（模糊 / 折射 / 底色 / 描边 / 高光）；
 *  - [VadeMetrics]    —— 组件度量（描边宽度 / 图标尺寸 / 最小点击区）。
 *
 * 用 [LocalVadeTokens] 下发；[VadeDesign] 是组件里最短的读取口。默认给亮色令牌，
 * 漏包 [vade.android.design.theme.VadeTheme] 时页面仍可读，而不是抛异常白屏。
 */
@Immutable
data class VadeTokens(
    val colors: VadeColors,
    val spacing: VadeSpacing,
    val radii: VadeRadii,
    val typography: VadeTypography,
    val motion: VadeMotionTokens,
    val glass: VadeGlassTokens,
    val metrics: VadeMetrics,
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
            metrics = VadeMetrics(),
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
            metrics = VadeMetrics(),
            isDark = true,
        )

        /** 按 [dark] 选一套。 */
        fun of(dark: Boolean): VadeTokens = if (dark) dark() else light()
    }
}

/**
 * 语义色。亮/暗是**两套值**：暗色是纯深底面 + 提亮一档的强调色，亮色是浅灰画布 +
 * 压深一档的强调色。
 *
 * 单一强调色：[accent] 是全应用唯一的强调色，占屏 ≤10%；[danger] / [success] /
 * [warning] 只用于**状态**，不拿来做装饰。
 *
 * 对比度（WCAG 2.x，按令牌实算，不是眼测）：
 *  - 亮色 textPrimary/bg 16.75 · textSecondary/bg 7.90 · textTertiary/bg 4.52 ·
 *    onAccent/accent 5.53 · accent/bg 5.17；
 *  - 暗色 textPrimary/bg 16.84 · textSecondary/bg 7.02 · textTertiary/bg 5.74 ·
 *    onAccent/accent 5.80 · accent/bg 6.08。
 *  全部过 4.5:1 硬线。改任何一个值都要重算，不要只看色板。
 */
@Immutable
data class VadeColors(
    /** 画布底色。 */
    val background: Color,
    /** 内容表面（卡片 / 列表行）。 */
    val surface: Color,
    /** 抬升表面（弹层 / 菜单）。 */
    val surfaceElevated: Color,
    /** 1dp 描边色。层次先靠表面色差，再靠它，最后才用阴影。 */
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** 唯一强调色。 */
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
    val onDanger: Color,
    val success: Color,
    val warning: Color,
    /** 模态遮罩。 */
    val scrim: Color,
    /** 玻璃层顶部高光的峰值色（已含 alpha）。 */
    val glassHighlight: Color,
) {
    companion object {

        /** 亮色。`#2A62D4` 配白字 5.53:1；`#6B7280` 在画布上 4.52:1。 */
        fun light(): VadeColors = VadeColors(
            background = Color(0xFFF7F7F8L),
            surface = Color(0xFFFFFFFFL),
            surfaceElevated = Color(0xFFFFFFFFL),
            border = Color(0xFFE4E4E7L),
            textPrimary = Color(0xFF171717L),
            textSecondary = Color(0xFF4D4D4DL),
            textTertiary = Color(0xFF6B7280L),
            accent = Color(0xFF2A62D4L),
            onAccent = Color(0xFFFFFFFFL),
            danger = Color(0xFFC93030L),
            onDanger = Color(0xFFFFFFFFL),
            success = Color(0xFF2F7D5AL),
            warning = Color(0xFF9A5B00L),
            scrim = Color(0x66000000L),
            glassHighlight = Color(0x29FFFFFFL),
        )

        /**
         * 暗色。`#5B8DEF` 配深字 5.80:1；textTertiary 取 `#8A8A93`
         * （`#6B7280` 在深底上只有 4.07:1，不过线，所以暗色单独给值）。
         */
        fun dark(): VadeColors = VadeColors(
            background = Color(0xFF0B0B0EL),
            surface = Color(0xFF17171CL),
            surfaceElevated = Color(0xFF1F1F23L),
            border = Color(0x14FFFFFFL),
            textPrimary = Color(0xFFEDEDF2L),
            textSecondary = Color(0xFF9A9AA0L),
            textTertiary = Color(0xFF8A8A93L),
            accent = Color(0xFF5B8DEFL),
            onAccent = Color(0xFF0B1220L),
            danger = Color(0xFFFF6B5EL),
            onDanger = Color(0xFF1A0503L),
            success = Color(0xFF4FD1A0L),
            warning = Color(0xFFE8A33DL),
            scrim = Color(0x99000000L),
            glassHighlight = Color(0x1AFFFFFFL),
        )
    }
}

/** 4 基准的间距阶梯。名字就是数值，避免 `small/medium` 在不同页面里漂移。 */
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

/**
 * 圆角阶梯。`full` 用 999dp 而不是 `CircleShape`：同一条 `RoundedCornerShape` 才能在
 * backdrop 的 `lens` 里拿到 SDF（玻璃层的胶囊用 `com.kyant.shapes.Capsule`）。
 */
@Immutable
data class VadeRadii(
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val full: Dp = 999.dp,
)

/**
 * 字号阶梯。每档显式带 `lineHeight` 与 `fontWeight` —— 不继承外部默认值，
 * 否则 miuix / 平台默认会悄悄改掉行高。
 */
@Immutable
data class VadeTypography(
    /** 34/40，700 —— 展厅 / 空态的展示标题。 */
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
    /** 17/24，600 —— 区块 / 卡片标题。 */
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
 * 动效令牌：时长 + 三条曲线 + 按压缩放。
 *
 * 数值唯一来源是 [VadeMotion] 的常量；这里只把它们装进数据类，让主题 / 组件拿一个
 * [VadeTokens] 就能拿到全部动效参数，避免两份会漂移的数字。
 *
 * 上限 300ms；抽屉单独放到 400ms。
 */
@Immutable
data class VadeMotionTokens(
    val fastMs: Int = VadeMotion.FastMs,
    val standardMs: Int = VadeMotion.StandardMs,
    val slowMs: Int = VadeMotion.SlowMs,
    val drawerMs: Int = VadeMotion.DrawerMs,
    /** 强 ease-out：进入 / 退出。 */
    val enter: Easing = VadeMotion.Enter,
    /** 屏幕内移动。 */
    val move: Easing = VadeMotion.Move,
    /** 抽屉。 */
    val drawer: Easing = VadeMotion.Drawer,
    /** 按压目标缩放。 */
    val pressScale: Float = VadeMotion.PressScale,
    /** 进入时的起始缩放（禁 `scale(0)`，用 0.95 + opacity）。 */
    val enterFromScale: Float = VadeMotion.EnterFromScale,
)

/**
 * 玻璃层参数。玻璃**只用于控制层**（导航栏 / 底栏 / 弹层 / 菜单 / HUD），
 * 内容层（列表卡片 / 消息气泡）不用。
 *
 * 折射三件套的取值来自技术栈定稿：`vibrancy()` + `blur(2dp)` + `lens(12dp, 24dp)`。
 */
@Immutable
data class VadeGlassTokens(
    /** 背景模糊半径。 */
    val blurRadius: Dp = 2.dp,
    /** 折射带高度（只扰动边缘，中心保持清晰）。 */
    val lensHeight: Dp = 12.dp,
    /** 折射位移上限。 */
    val lensAmount: Dp = 24.dp,
    /** 玻璃底色不透明度（有模糊时）。 */
    val tintAlpha: Float = 0.42f,
    /** 降级（无 backdrop / 能力不足）时的底色不透明度 —— 必须更实，否则背后内容会透出来。 */
    val fallbackTintAlpha: Float = 0.86f,
    /** 顶部高光占层高的比例（只在边缘留光，整层加白会变成磨砂白板）。 */
    val highlightStop: Float = 0.35f,
)

/** 组件度量：描边宽度 / 图标尺寸 / 最小点击区。 */
@Immutable
data class VadeMetrics(
    /** 1dp 描边。 */
    val strokeHairline: Dp = 1.dp,
    /** 聚焦 / 选中描边。 */
    val strokeBold: Dp = 2.dp,
    val iconSm: Dp = 16.dp,
    val iconMd: Dp = 20.dp,
    val iconLg: Dp = 24.dp,
    /** 最小可点区域（无障碍）。 */
    val touchTargetMin: Dp = 44.dp,
    /** 展厅色板高度。 */
    val swatchHeight: Dp = 32.dp,
    /** 展厅间距条高度。 */
    val spacingBarHeight: Dp = 12.dp,
    /** 展厅方块边长（圆角 / 动效演示）。 */
    val demoBox: Dp = 56.dp,
    /** 展厅背景色块高度。 */
    val backdropTileHeight: Dp = 72.dp,
)

/** 令牌的 CompositionLocal。默认给亮色，让孤立预览也不白屏。 */
val LocalVadeTokens = staticCompositionLocalOf { VadeTokens.light() }

/**
 * 组件里最短的读取口：`VadeDesign.colors.accent` / `VadeDesign.spacing.space16`。
 *
 * 用 `object` 而不是名为 `VadeTheme` 的伴随对象，是为了不和
 * `vade.android.design.theme.VadeTheme` 抢同一个名字。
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

    val metrics: VadeMetrics
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.metrics

    val isDark: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalVadeTokens.current.isDark
}
