package vade.ui.ds.platform

import com.kyant.backdrop.isRenderEffectSupported

/**
 * Desktop actual：Skiko 的 `RenderEffect` 在 JVM 上是真实可用的（desktopTest 与现有
 * glass 皮肤的探针都验证过模糊路径）。
 */
actual fun platformBackdropSupported(): Boolean = isRenderEffectSupported()
