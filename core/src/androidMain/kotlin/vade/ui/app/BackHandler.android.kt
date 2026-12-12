package vade.ui.app

import androidx.activity.compose.BackHandler as PlatformBackHandler
import androidx.compose.runtime.Composable

/**
 * Android actual：真正的系统返回键 / 返回手势挂点。
 *
 * `androidx.activity.compose.BackHandler` 挂靠 `ComponentActivity` 的
 * `OnBackPressedDispatcher`（`MainActivity` 是 `ComponentActivity`，`setContent` 已把
 * owner 放进组合）—— `enabled = true` 时拦截并回调，`false` 时不注册，返回走系统默认
 * （允许退出 App）。
 *
 * 不用 CMP 的 `androidx.compose.ui.backhandler.BackHandler`：其 artifact
 * `org.jetbrains.compose.ui:ui-backhandler` 不在当前依赖闭包里，加依赖要动
 * `build.gradle.kts`（本棒禁改）；activity-compose 已随 `setContent` 在用，零新增依赖。
 */
@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    PlatformBackHandler(enabled = enabled, onBack = onBack)
}
