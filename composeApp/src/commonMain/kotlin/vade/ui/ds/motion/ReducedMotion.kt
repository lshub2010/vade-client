package vade.ui.ds.motion

import androidx.compose.runtime.Composable

/**
 * 当前平台是否开启了「减少动态效果」（accessibility / reduced motion）。
 *
 * 规则（emil）：减少动效 **不等于减少信息** —— 保留透明度变化，去掉位移与缩放。
 * 组件据此把 `translationY` / `scale` 归零，但保留 `alpha`。
 *
 * 三端实现：
 *  - Android：读 `Settings.Global.ANIMATOR_DURATION_SCALE`，为 0 即视为开启；
 *  - Desktop：读 `awt.reduceMotion` 桌面属性，其次 `vade.reducedMotion` 系统属性；
 *  - wasmJs：`window.matchMedia("(prefers-reduced-motion: reduce)")`。
 *
 * 拿不到就返回 `false`（按正常动效处理），所有 actual 都必须自己 `runCatching`，
 * 不让探测异常冒进组合。
 */
@Composable
expect fun rememberReducedMotion(): Boolean
