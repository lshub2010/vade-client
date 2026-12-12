package vade.ui.ds.platform

import android.os.Build
import com.kyant.backdrop.isRenderEffectSupported

/**
 * Android actual：`RenderEffect` 的模糊路径从 API 31（Android 12）起才真实可用。
 *
 * 低于 31 直接返回 `false`，`GlassSurface` 降级成「半透明纯色 + 描边 + 顶部高光」。
 * 这正是现有 `skin/glass` 皮肤用过的同一条门禁（`ANDROID_GLASS_BLUR_MIN_SDK = 31`），
 * 不重复发明门槛。
 */
actual fun platformBackdropSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isRenderEffectSupported()
