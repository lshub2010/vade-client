package vade.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import vade.ui.pages.profile.NotificationPrefs
import vade.ui.pages.profile.PreferenceBackend
import vade.ui.platform.Preferences

/**
 * FR-8.70 · 把**现有的**三端偏好存储接给「我的 → 通知」四个开关。
 *
 * 依赖方向是单向的：`pages/profile` 只认自己的 `PreferenceBackend` 窄口，不认识
 * `vade.ui.platform`；这一个文件是页面层与存储层之间唯一的接缝（和 `AppearancePrefs`
 * 一样是「键与编解码集中一处」的纪律，只是这次键在页面包里，编解码在后端实现里）。
 *
 * 三端实现都**不会抛**：桌面 `java.util.prefs`、Android SharedPreferences（未 install
 * context 时读到 null）、Web localStorage（无痕模式被拒时当没存过）。读不到 = 用规格
 * 里的默认值，写不上 = 这一轮设置照样生效、下次启动不记得 —— 不假装记住。
 */
object SkinPreferenceBackend : PreferenceBackend {

    override fun read(key: String): String? = Preferences.read(key)

    override fun write(key: String, value: String?) {
        Preferences.write(key, value)
    }
}

/** 组合根用的读取器：一个 App 一只（`remember` 持有），切 tab 不重建。 */
@Composable
fun rememberNotificationPrefs(): NotificationPrefs = remember {
    NotificationPrefs(SkinPreferenceBackend)
}
