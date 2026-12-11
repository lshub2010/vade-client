package vade.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * FR-8.74 · 「有文字输入框握着焦点吗」的全局读点。
 *
 * 为什么不是 CompositionLocal：根节点的 `onPreviewKeyEvent` 在**组合树的上方**，而输入框
 * 在下方 —— 组合局部值只往下流，根读到的永远是默认值。这里用一个可观察的计数器：
 * 输入框在拿到 / 失去焦点时加减一，组合根直接读 [isTextInputFocused] 就会在焦点变化时
 * 重组。
 *
 * 为什么要计数而不是布尔：同时可能有多个输入源（composer、内联编辑、问答卡的自由文本）。
 * 一个布尔会被后一个 `false` 提前清掉，计数则只有最后一个失焦才归零。
 *
 * 配平靠 [TrackTextInputFocus] 的 `DisposableEffect`：**获得焦点才 +1，离开组合或失焦才 -1**，
 * 中途被移出组合也不会漏减（这正是只用 `onFocusChanged` 做不到的那一半）。
 */
object InputFocus {

    private var holders by mutableIntStateOf(0)

    /** 当前是否有文字输入框握着焦点（组合根读它来让出全局快捷键）。 */
    val isTextInputFocused: Boolean
        get() = holders > 0

    internal fun acquire() {
        holders += 1
    }

    internal fun release() {
        holders = (holders - 1).coerceAtLeast(0)
    }
}

/** 把一个输入框的焦点状态登记进 [InputFocus]；`focused` 变化与离开组合都会配平。 */
@Composable
fun TrackTextInputFocus(focused: Boolean) {
    DisposableEffect(focused) {
        if (focused) InputFocus.acquire()
        onDispose { if (focused) InputFocus.release() }
    }
}
