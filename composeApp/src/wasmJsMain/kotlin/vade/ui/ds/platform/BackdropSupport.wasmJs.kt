package vade.ui.ds.platform

/**
 * Wasm actual：**故意报告不支持**，直到有一次 canvas 像素验证。
 *
 * 事实边界：backdrop 的 `isRenderEffectSupported()` 在 Skiko/Wasm 上返回 `true`，但
 * Compose/Wasm 的一切都画在 canvas 里，`RenderEffect` 是否真的落到 WebGL 后端**没有
 * 截图证据**（现有 `skin/glass` 对 Wasm 也是这个立场：报 `Blur` 但标注未验证）。
 * 设计系统宁可先降级成「半透明纯色 + 描边 + 顶部高光」——那是一个完整可读的玻璃层，
 * 不会白屏——也不在 wasm 上押注一条没验过的渲染路径。
 *
 * 验证之后如果确认可用，把这里改成 `isRenderEffectSupported()` 即可，组件侧一个字都不用动。
 */
actual fun platformBackdropSupported(): Boolean = false
