package vade.ui.ds.motion

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Android actual：`Settings.Global.ANIMATOR_DURATION_SCALE == 0` 即开发者选项/无障碍里
 * 关闭了动画。读不到（权限/异常）就按 `false` 处理。
 *
 * 只在进组合时读一次：这个值很少在会话中途改变，监听 `ContentObserver` 的复杂度
 * 不值得，任务书只要求"能减动"。
 */
@Composable
actual fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}
