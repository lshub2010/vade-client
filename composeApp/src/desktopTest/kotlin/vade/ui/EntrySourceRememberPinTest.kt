package vade.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P0 · 入口的源必须**组合期只建一次**（remember），三端同一形状。
 *
 * 事故形态：f4 合并把 androidMain 的 `remember { … }` 丢了，留下
 * `val booted = runCatching { sessionSourceFromEnvironment() }`。那一行在
 * `setContent { }` 里，于是**任何**重组（暗色切换、IME/inset 变化、任一 state 读取）
 * 都会新建一个 `RealSessionSource`：`App()` 的 `remember(effectiveSource)` 换 key →
 * 新 `UiState` → 新 `VadeClient`。旧 client 的 runner 没有任何人关，按 500 ms→30 s
 * 退避无限重连，新 client 又从头连一次 —— 用户看到的是「界面自己把连接掐了又接」，
 * core 侧则是一串重复的连接。
 *
 * 为什么用源码扫描而不是组合测试：这段代码在 `androidMain` 的 `ComponentActivity`
 * 里，desktop/wasm 既编不到也跑不到它；而「重组是否重建了源」在桌面上根本不会发生
 * （桌面入口已经写着 `remember`，所以桌面测试对这一行永远是绿的 —— 正是它让 P0
 * 溜进了合并）。可测的那一半是**结构**：与 `TopGlassGuardTest` 的 androidMain 扫描
 * 同一形态，注释先剥掉，免得 KDoc 里的解释文字把钉子自己钉绿。
 */
class EntrySourceRememberPinTest {

    // A0 moved Android launchers to :androidApp. The retained fallback uses
    // the shared shell; the new launcher owns its own remembered connection.
    private val sourceRoot = File(requireNotNull(System.getProperty("vade.src.root")))
    private val android = sourceRoot.resolve("../../androidApp/src/main/kotlin/vade").normalize()

    private fun codeOf(file: File): String = file.readText()
        .replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun vadeAppRemembersTheSessionsSource() {
        val app = codeOf(sourceRoot.resolve("commonMain/kotlin/vade/ui/app/VadeApp.kt"))
        assertTrue(
            Regex("""sessionsSource\s*\?:\s*remember\s*\{""").containsMatchIn(app),
            "VadeApp 必须 `remember` 持有 sessionsSource：每次重组新建一个会让 " +
                "SessionsPage 的 LaunchedEffect(source) 反复首读（P0）",
        )
    }

    @Test
    fun platformEntriesDelegateToVadeAppWithoutBuildingTheirOwnSource() {
        // 三个入口都不许自己建源/建 client —— 那是 VadeApp 的职责。
        for (entry in listOf(
            android.resolve("ui/MainActivity.kt"),
            sourceRoot.resolve("desktopMain/kotlin/vade/ui/Main.kt"),
            sourceRoot.resolve("wasmJsMain/kotlin/vade/ui/main.kt"),
        )) {
            val text = codeOf(entry)
            assertTrue(
                text.contains("VadeApp("),
                "$entry 必须调 VadeApp()",
            )
            assertFalse(
                text.contains("RealSessionSource("),
                "$entry 不该自己建 RealSessionSource —— 源由 VadeApp 持有",
            )
        }
    }

    @Test
    fun androidRewriteRemembersAndDisposesItsConnection() {
        val entry = codeOf(android.resolve("android/AndroidRewriteActivity.kt"))
        assertTrue(entry.contains("rememberVadeConnection()"))
        assertFalse(entry.contains("RealSessionSource("))
        val connection = codeOf(android.resolve("android/integration/VadeConnection.kt"))
        assertTrue(Regex("""remember\s*\([^)]*\)\s*\{\s*VadeConnection\(""").containsMatchIn(connection))
        assertTrue(Regex("""onDispose\s*\{\s*connection\.close\(\)""").containsMatchIn(connection))
    }
}
