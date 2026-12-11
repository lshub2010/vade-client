package vade.ui.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily

/**
 * The font seam for every typography token.
 *
 * 从旧皮肤层的 `SkinTypography` 里搬出来的：那时它是「皮肤换字族」的钩子；现在只有一套
 * 设计系统，它剩下的职责是**宿主装载字族**这一个平台动作（Web 没有系统字体，wasm 入口
 * 必须在第一帧之前把随包的 CJK 子集装上）。
 *
 * 为什么需要这一层（根因见 `shots/g-font-recon/RECON.md`）：Web 端 Skiko/CanvasKit 只能画
 * 拿到字节的字形，而 CMP 自带的兜底（`NotoFontDownloader`，`internal`）会在运行时逐个子集
 * 去 `fonts.gstatic.com` 取——中文屏在 CDN 回应之前是豆腐块，离线则永远是豆腐块。所以
 * wasm 入口在首次组合**之前**调用 [installSans] 装随包子集；其它端保持默认，不会重排。
 *
 * [generation] 每次安装都自增：CMP 在字形字节「后来才到」时**不会**重绘（实测 30s 同一帧
 * 豆腐），在读它的组合里当 `key(...)` 用，安装那一刻整棵树才会失效重建。
 */
object VadeFonts {
    /** Family used by the design-system typography; `FontFamily.Default` unless a host installs one. */
    var sans: FontFamily = FontFamily.Default
        private set

    /** Increments each time [sans] is replaced — read it in composition to be invalidated. */
    var generation by mutableStateOf(0)
        private set

    fun installSans(fontFamily: FontFamily) {
        sans = fontFamily
        generation++
    }
}
