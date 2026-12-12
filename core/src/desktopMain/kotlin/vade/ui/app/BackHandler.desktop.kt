package vade.ui.app

import androidx.compose.runtime.Composable

/**
 * Desktop actual：JVM 没有系统返回 —— 桥为空实现。
 *
 * 返回行为由 **Esc** 驱动：`VadeApp` 的根节点用 `onPreviewKeyEvent` 把 `Escape`
 * 交给同一个 [AppBackStack]（层先关 → 再退页面 → 栈空不消费）。这里故意不吞任何事件：
 * 键盘路由只应有一个入口，多一个「隐式的返回监听」就是下一棒的坑。
 */
@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    // 桌面没有系统返回；Esc 在 VadeApp 根节点统一派发。
}
