package vade.ui.ds.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Desktop actual：先读 AWT 的 `awt.reduceMotion` 桌面属性（Linux/Windows/macOS 的
 * 系统无障碍开关会映射到它），再读 `vade.reducedMotion` 系统属性（方便 CI/演示强制）。
 *
 * `Toolkit` 在 headless 环境可能抛 `HeadlessException`，整段包在 `runCatching` 里。
 */
@Composable
actual fun rememberReducedMotion(): Boolean = remember {
    runCatching {
        java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("awt.reduceMotion") as? Boolean
    }.getOrNull()
        ?: runCatching {
            System.getProperty("vade.reducedMotion")?.toBooleanStrictOrNull()
        }.getOrNull()
        ?: false
}
