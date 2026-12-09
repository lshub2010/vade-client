package vade.ui.ds.platform

/**
 * 玻璃能力探测：当前平台能不能真的画出 backdrop 的模糊/折射。
 *
 * 为什么需要它：`com.kyant.backdrop` 的 `RenderEffect` 管线在 Android 上要求 API 31
 * （Android 12）以上；Wasm 的 canvas 后端**没有做过像素验证**，可能只画出一层空内容。
 * 任务书要求「不支持时降级到半透明纯色 + 边框，不能崩」，所以这一层必须是**探测 + 兜底**，
 * 而不是假设永远可用。
 *
 * 返回 `false` 时，`GlassSurface` 会走 `background(tint) + border` 的纯色路径；玻璃层
 * 仍然是一个完整的、可读的层，只是没有模糊与折射。
 *
 * 任何 actual 抛异常都收敛到 `false`，不把异常冒进组合。
 */
fun isBackdropSupported(): Boolean =
    backdropSupportOverride ?: runCatching { platformBackdropSupported() }.getOrDefault(false)

/**
 * 测试缝（`internal`）：让降级路径在单测里可被执行，而不是"看起来写了 try/catch"。
 * 传 `null` 恢复平台探测。
 */
internal var backdropSupportOverride: Boolean? = null

/** 平台上限：只回答"这个目标最多能不能画 backdrop"，不判断页面是否接了背景。 */
expect fun platformBackdropSupported(): Boolean
