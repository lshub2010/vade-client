package vade.android.design.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.isRuntimeShaderSupported

/**
 * 玻璃能力阶梯 —— **全应用唯一的探测点与唯一的降级实现**。
 *
 * `com.kyant.backdrop` 的管线在 Android 上有两道硬门槛：
 *  - `RenderEffect`（模糊）要求 API 31（Android 12）；
 *  - `lens`（真折射）走 `RuntimeShader`，要求 API 33（Android 13）。
 *
 * 所以阶梯有三档：
 *  - [VadeGlassTier.Refraction] —— 模糊 + 折射透镜（完整液态玻璃）；
 *  - [VadeGlassTier.Blur]       —— 只有模糊 + 描边，**关掉 lens**（否则旧系统会在
 *    draw 阶段抛异常）；
 *  - [VadeGlassTier.Flat]       —— 完全不支持，降级为「半透明纯色 + 1dp 描边 + 顶部高光」。
 *
 * 契约：模糊探测异常回落到 [VadeGlassTier.Flat]，仅折射探测异常回落到 [VadeGlassTier.Blur]，**绝不把异常冒进组合**，
 * 也绝不白屏 —— 降级后的层仍是一个完整、可读的层。
 */
enum class VadeGlassTier {
    /** 模糊 + 折射透镜。 */
    Refraction,

    /** 只有模糊（无 RuntimeShader）。 */
    Blur,

    /** 无 backdrop：半透明纯色 + 描边 + 顶部高光。 */
    Flat,
}

/**
 * 当前设备的玻璃能力档位。
 *
 * 判据：`SDK_INT >= 31 && isRenderEffectSupported()` 才可能模糊；
 * 再叠 `isRuntimeShaderSupported()`（API 33+）才有折射。
 *
 * `isRenderEffectSupported()` / `isRuntimeShaderSupported()` 本身是 backdrop 的
 * Android actual（内部就是 `SDK_INT >= 31` / `>= 33`），这里把 SDK_INT 再显式写一次，
 * 让「门槛在哪」在阅读本文件时不需要翻库源码。
 */
fun vadeGlassTier(hardware: Boolean = true): VadeGlassTier = resolveGlassTier(
    Build.VERSION.SDK_INT, hardware, { isRenderEffectSupported() }, { isRuntimeShaderSupported() },
)

internal fun resolveGlassTier(
    api: Int, hardware: Boolean, canBlur: () -> Boolean, canRefract: () -> Boolean,
): VadeGlassTier = when {
    !hardware || api < 31 || !runCatching(canBlur).getOrDefault(false) -> VadeGlassTier.Flat
    api >= 33 && runCatching(canRefract).getOrDefault(false) -> VadeGlassTier.Refraction
    else -> VadeGlassTier.Blur
}

/**
 * 降级玻璃：**半透明纯色 + 1dp 描边 + 顶部高光**。
 *
 * 这是 [VadeGlassTier.Flat] 的全部绘制实现，也是本文件里唯一的绘制代码 ——
 * 降级路径不允许在别处再写一份，否则两端会漂移。
 *
 * 顶部高光只占上沿 [highlightStop]（默认 35%）：整层均匀加白会变成「磨砂白板」，
 * 只在边缘留光才像玻璃。
 *
 * @param shape 层形状。
 * @param tint 半透明底色（调用方按 `fallbackTintAlpha` 算好，这里不再改 alpha）。
 * @param borderColor 描边色。
 * @param borderWidth 描边宽度（令牌里的 `strokeHairline`）。
 * @param highlightColor 顶部高光峰值色（已含 alpha）。
 * @param highlightStop 高光衰减到 0 的位置（占层高的比例）。
 */
fun Modifier.vadeGlassFallback(
    shape: Shape,
    tint: Color,
    borderColor: Color,
    borderWidth: Dp,
    highlightColor: Color,
    highlightStop: Float,
): Modifier = this
    .clip(shape)
    .background(tint)
    .drawWithContent {
        drawRect(
            Brush.verticalGradient(
                0f to highlightColor,
                highlightStop to Color.Transparent,
            ),
        )
        drawContent()
    }
    .border(borderWidth, borderColor, shape)

/** No square border across the status bar when RenderEffect is unavailable. */
internal fun Modifier.vadeHeaderFallback(tint: Color, alpha: Float): Modifier = background(
    Brush.verticalGradient(
        0f to tint, .76f to tint.copy(alpha = alpha), 1f to tint.copy(alpha = 0f),
    ),
)
