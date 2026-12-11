package vade.ui.ds.tokens

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * WCAG 对比度工具（纯函数，无 Compose 组合依赖）。
 *
 * 从旧皮肤层的 `skin/glass/GlassTokens.kt` 搬过来的：那里它是「玻璃面正文可读性」的
 * 度量工具，随皮肤层一起被删。设计系统的令牌测试（`VadeTokensTest`）仍然需要它来钉住
 * 4.5:1 硬线，而且这套算法与皮肤无关 —— 它只认颜色值，所以落在令牌包。
 */

/**
 * WCAG 相对亮度（0..1）。
 *
 * 直接用 `Color.red`（sRGB 编码值）当亮度是常见错误 —— 在中间调会高估约 2 倍，
 * 于是「算出来 4.9、看着发灰」。
 */
fun relativeLuminance(color: Color): Double {
    fun linear(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
}

/**
 * source-over 合成：把半透明的 [this] 压到不透明的 [backdrop] 上，得到实际看到的颜色。
 *
 * 只处理不透明背景（玻璃层永远压在画布/卡片上），所以不需要完整的 Porter-Duff。
 */
fun Color.over(backdrop: Color): Color {
    val a = alpha
    if (a >= 1f) return this
    val outAlpha = a + backdrop.alpha * (1f - a)
    if (outAlpha <= 0f) return Color.Transparent
    fun mix(fg: Float, bg: Float): Float =
        (fg * a + bg * backdrop.alpha * (1f - a)) / outAlpha
    return Color(
        red = mix(red, backdrop.red),
        green = mix(green, backdrop.green),
        blue = mix(blue, backdrop.blue),
        alpha = outAlpha,
    )
}

/**
 * WCAG 对比度（1..21）。[foreground] 先合成到 [background] 上再算 —— 正文本身也可能带
 * alpha，直接比两个 token 会把对比度算高。
 */
fun contrastRatio(foreground: Color, background: Color): Double {
    val fg = foreground.over(background)
    val a = relativeLuminance(fg)
    val b = relativeLuminance(background)
    return (max(a, b) + 0.05) / (min(a, b) + 0.05)
}
