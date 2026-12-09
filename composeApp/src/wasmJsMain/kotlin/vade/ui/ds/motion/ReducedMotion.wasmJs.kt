package vade.ui.ds.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.browser.window

/**
 * Wasm actual：`matchMedia('(prefers-reduced-motion: reduce)')`。
 *
 * `window` 在非浏览器环境（测试）可能不可用，所以整段包 `runCatching`，失败按 `false`。
 * 现有 `main.kt` 里已有一模一样的读法，这里保持一致。
 */
@Composable
actual fun rememberReducedMotion(): Boolean = remember {
    runCatching { window.matchMedia("(prefers-reduced-motion: reduce)").matches }
        .getOrDefault(false)
}
