package vade.ui

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import vade.ui.app.VadeApp
import vade.ui.component.insets.LocalOverlayInsets
import vade.ui.component.insets.rememberRawOverlayInsets
import vade.ui.data.AndroidSourceEnv
import vade.ui.ds.tokens.VadeColors
import vade.ui.pages.real.rememberRealSources

/**
 * Android entry point — same `VadeApp()` as desktop and wasm; only the host container differs.
 *
 * Safe areas (c-inset): API 35+ forces edge-to-edge — `setDecorFitsSystemWindows(true)` is
 * ignored there and the window draws under the system bars. 本类只做三件事：
 *
 *  1. **edge-to-edge + 系统栏图标配色**：暗色 → 浅色图标，亮色 → 深色图标。真相只有系统
 *     uiMode 一处（新壳的「我的 → 外观」在组合里改主题，这里随 `isSystemInDarkTheme()`
 *     重组）。`SystemBarStyle.auto` 读不到应用内主题，所以这里自己算；
 *  2. **状态栏条带涂色**：根 Box 用设计系统的 `background` 铺满（窗口背景 XML 只是首帧
 *     之前的底色）；
 *  3. **平台上下文安装**：偏好存储（`VadePreferenceContext`）与配对凭据
 *     （`PairingStoreContext`）都要 `Context`，而 commonMain 的组合根拿不到它。
 *
 * 系统栏 inset 由**壳自己**消费（`app/AppShell.kt` 读 `WindowInsets.statusBars` /
 * `navigationBars`），IME 由会话页的输入区消费（`pages/chat/ChatPage.kt` 的 `imePadding`）
 * —— 这里不再叠一层 `statusBarsPadding` / `imePadding`，否则 Android 上会比桌面/Web 多让
 * 一次，和壳的几何打架。
 *
 * K1 · reduced-motion 也不在这里安装：`rememberReducedMotion()`（Android actual）每次组合
 * 直接读 `Settings.Global.ANIMATOR_DURATION_SCALE`，用户改了开发者选项回到前台会自动重读。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        vade.ui.platform.VadePreferenceContext.install(applicationContext)
        // P0-1 · 配对凭据的 SharedPreferences 需要 Context：与偏好存储同一个时机安装，
        // 之后「启动恢复配对」读到的就是上次配对成功写下的那张 cookie。
        vade.ui.data.PairingStoreContext.install(applicationContext)
        super.onCreate(savedInstanceState)
        // 首帧之前的一次解析：系统 uiMode（应用内主题尚未组合，默认跟随系统）。
        applySystemBars(dark = systemNightMode())
        setContent {
            // 读一次即建立重组依赖：系统 uiMode 切换（manifest 已声明 configChanges=…|uiMode）
            // 会重设两条系统栏。
            val isDark = isSystemInDarkTheme()
            LaunchedEffect(isDark) { applySystemBars(dark = isDark) }
            // g-live: install the launch intent's extras BEFORE composition so the shared
            // source switch (vade.ui.data.SourceConfig) can read them — extras beat env vars
            // per key (see SourceConfig.android.kt). 新壳本棒用夹具源，真数据接线（第 8 棒）
            // 仍走同一张 `SourceKeys` 表，所以这里照旧安装。
            AndroidSourceEnv.intentExtras = intent?.extras
            // P1-8 · 原始 inset 只在根节点读一次 —— 必须在下传之前，否则子树里读到的是被
            // 消费后的值（浮层会拿 0 IME 再叠一遍导航条）。下传走 LocalOverlayInsets。
            val overlayInsets = rememberRawOverlayInsets()
            val canvas = remember(isDark) {
                (if (isDark) VadeColors.dark() else VadeColors.light()).background
            }
            CompositionLocalProvider(LocalOverlayInsets provides overlayInsets) {
                Box(Modifier.fillMaxSize().background(canvas)) {
                    // 第 8 棒 · 真 core 的五个页面源。remember 在组合里只建一次；没有真源
                    // 配置（默认启动 / 未配对）时返回 null，VadeApp 走假源路径。
                    VadeApp(realSources = rememberRealSources())
                }
            }
        }
    }

    /** 本次配置的夜间掩码（不依赖组合，可在 `onCreate` 里读）。 */
    private fun systemNightMode(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
}

/**
 * 系统栏的唯一切换点：edge-to-edge + 两条系统栏的图标风格。
 *
 * 暗色主题 → 浅色图标（[SystemBarStyle.dark]），亮色主题 → 深色图标
 * （[SystemBarStyle.light]）。scrim 一律透明：窗口背景由主题的 `windowBackground`
 * 铺满，系统再垫一层半透明背板只会在暗色下露出更浅的一条带子。
 */
private fun ComponentActivity.applySystemBars(dark: Boolean) {
    enableEdgeToEdge(
        statusBarStyle = vadeSystemBarStyle(dark),
        navigationBarStyle = vadeSystemBarStyle(dark),
    )
}

private fun vadeSystemBarStyle(dark: Boolean): SystemBarStyle =
    if (dark) {
        SystemBarStyle.dark(Color.TRANSPARENT)
    } else {
        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    }
