package vade.ui.app

import androidx.compose.runtime.Composable

/**
 * WasmJs actual：浏览器没有系统返回键 —— 桥为空实现。
 *
 * 返回行为由 **Esc** 驱动（与 Desktop 同一条路径：`VadeApp` 根节点的
 * `onPreviewKeyEvent` → [AppBackStack.dispatch]）。
 *
 * 浏览器「后退」按钮的历史镜像不属本棒：旧壳的 `shell/BackDispatch.wasmJs.kt` 已经有一套
 * 验证过的 `HistoryMirror`（栈深 ↔ 历史条目、back-trap、看门狗），真实接线（第 3/4 棒）
 * 复用它即可。现在在这里写第二套账目，只会造出两份会漂移的历史语义。
 */
@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    // 浏览器没有系统返回；Esc 在 VadeApp 根节点统一派发。
}
