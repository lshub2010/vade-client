package vade.ui

import vade.ui.pages.chat.WorkspaceDocuments

import androidx.compose.foundation.isSystemInDarkTheme
import vade.ui.app.MiuixAppearance
import vade.ui.ds.theme.AppearanceState

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import vade.ui.app.LocalDesktopConsolePane
import vade.ui.app.LocalCloseDesktopConsole
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import vade.ui.app.VadeApp
import vade.ui.pages.modules.NavigationRequest
import vade.ui.app.WorkspaceHost
import vade.ui.app.VadeAppTabs
import vade.ui.icon.IconGallery
import vade.ui.pages.profile.VadeThemeMode
import vade.ui.app.ConnectionGate
import vade.ui.app.desktopDeviceVault
import vade.ui.app.DesktopWorkspaceAdmin
import vade.ui.data.rawSourceStrings
import vade.ui.ds.motion.DesktopMotionProvider
import java.awt.GraphicsEnvironment

/**
 * Desktop entry point.
 *
 * Flags (used by `ui/tools/capture-window.ps1`, harmless otherwise):
 *   --dest=sessions|activity|capabilities|me
 *                                  first-level tab to start in (default `sessions`)
 *   --size=466x893                 window size in dp (overrides the desktop default)
 *   --panel=open                   start with the ≥1200dp right panel expanded
 *   --dark                         start in the dark theme (otherwise follow the system;
 *                                  the in-app 「我的 → 外观」 switch still works)
 *   --reduce-motion                Force reduced motion even if Windows animations are on.
 *                                  Normal launch follows the system when available.
 *   --verify-install               check the packaged providers and link envelope offline, then exit
 *   --vade-open <uri>              isolated external session/settings hint; no other flags
 *   --demo                        use a labelled, isolated fixture instead of pairing
 *   --miuix-workspace             opt into the guarded Miuix desktop preview (combine with --demo for offline QA)
 *   --gallery                      w2-icons: the IconGallery grid (every VadeIcons vector on
 *                                  the §2 dark canvas) instead of the app shell. `--light`
 *                                  flips it to the §2 light canvas. Screenshot-only branch.
 *   --light                        with --gallery: use the light token set.
 *
 * 旧 UI 的旗标（`--skin=` / `--bar=` / `--search=` / `--open=` / `--chat=` /
 * `--showcase=` / `--motion-probe`）随旧 UI 一起删除：皮肤层已经没有可选项，底栏由壳按
 * 断点决定，搜索与详情由新壳自己管理（`VadeApp` 的 `navState`）。
 *
 * Default launch fits the usable desktop. Explicit --size remains available for small
 * window testing, and users can resize to the narrow single-column layout.
 */
fun main(args: Array<String>) {
    val activation = desktopProtocolLaunch(args)
    if (activation == DesktopProtocolLaunch.Reject) return
    if (args.singleOrNull() == "--verify-install") {
        verifyDesktopProtocolEnvelope()
        verifyDesktopInstallation()
        println("Vade: packaged native and JVM providers are available.")
        return
    }

    val demo = args.has("--demo") || System.getenv("VADE_SOURCE")?.lowercase() == "fixtures"
    // Never open a real profile from an explicitly isolated fixture launch.
    if (activation == DesktopProtocolLaunch.Hint && demo) return

    // K1 · 必须在 `application {}` 组合之前立起来：`rememberReducedMotion()` 在首次组合
    // 就读它，晚一步会让首帧先播满速动画再降级。
    if (args.has("--reduce-motion")) {
        System.setProperty("vade.reducedMotion", "true")
    }

    val navigation = if (activation == DesktopProtocolLaunch.Hint) {
        NavigationRequest.launch(args[1])
    } else NavigationRequest.desktop(args)
    // A navigation delivery must not combine with developer flags that load/save dock panes.
    val dest = if (navigation == null) args.flag("--dest=")?.let(::parseDest) ?: 0 else 0
    val (width, height) = args.flag("--size=")?.let(::parseSize) ?: initialWindowSize()
    val panelOpen = navigation == null && args.flag("--panel=")?.equals("open", ignoreCase = true) == true
    val dark = args.has("--dark") || System.getenv("VADE_DARK") == "1"
    // w2-icons: IconGallery acceptance page (--gallery), dark §2 canvas unless --light.
    val gallery = args.has("--gallery")
    val galleryLight = args.has("--light")

    // OS protocol activations cannot combine this flag with a navigation hint.
    val miuixWorkspace = activation == DesktopProtocolLaunch.Ordinary && args.has("--miuix-workspace") && !gallery
    val reduceTransparency = args.has("--reduce-transparency")

    application {
        val icon = remember { BitmapPainter(DesktopBrand.image.toComposeImageBitmap()) }
        val state = rememberWindowState(width = width.dp, height = height.dp)
        val previewAppearance = if (miuixWorkspace) remember {
            MiuixAppearance(AppearanceState(vade.ui.app.SkinPreferenceBackend),
                if (dark) VadeThemeMode.Dark else VadeThemeMode.FollowSystem)
        } else null
        val windowBody: @Composable FrameWindowScope.(Boolean) -> Unit = { useOpaqueUi ->
            if (gallery) {
                // The established icon validation branch is independent of the preview shell/theme.
                IconGallery(
                    tint = if (galleryLight) Color(0xFF17171A) else Color(0xFFEDEDF0),
                    labelColor = if (galleryLight) Color(0xFF6B6B73) else Color(0xFF9A9AA3),
                    background = if (galleryLight) Color(0xFFF7F7F8) else Color(0xFF0E0E10),
                )
            } else DesktopMotionProvider {
                WorkspaceHost(
                    browser = false,
                    reduceTransparency = useOpaqueUi,
                    miuixWorkspace = miuixWorkspace,
                    miuixAppearance = previewAppearance,
                    picker = if (miuixWorkspace) null else remember(window) { DesktopWorkspacePicker(window) },
                    imageDownloader = if (miuixWorkspace) null else remember(window) { DesktopStoredImages(window) },
                    bell = remember(window) { DesktopWorkspaceBell(window) },
                ) {
                    ConnectionGate(
                        demo = demo,
                        desktopLaunch = if (navigation == null && !miuixWorkspace) ::rawSourceStrings else null,
                        navigation = navigation,
                        deviceVault = if (demo) null else remember { desktopDeviceVault() },
                        admin = if (miuixWorkspace) null else remember { DesktopWorkspaceAdmin() },
                        diagnosticSave = remember(window) { DesktopDiagnosticSave(window) },
                        allowLegacyAdmin = !miuixWorkspace,
                    ) { sources ->
                        val workspaceBody: @Composable () -> Unit = {
                            VadeApp(
                                initialDest = dest,
                                navigation = navigation,
                                initialPanelOpen = panelOpen,
                                initialThemeMode = if (dark) VadeThemeMode.Dark else VadeThemeMode.FollowSystem,
                                realSources = sources,
                            )
                        }
                        if (miuixWorkspace) {
                            WorkspaceDocuments(content = workspaceBody)
                        } else {
                            val consoleScope = rememberCoroutineScope()
                            val localConsole = remember(sources) { DesktopLocalConsole(consoleScope) }
                            DisposableEffect(localConsole) { onDispose { localConsole.stop(clear = true) } }
                            CompositionLocalProvider(
                                LocalDesktopConsolePane provides { DesktopLocalConsolePane(localConsole) },
                                LocalCloseDesktopConsole provides { localConsole.stop(clear = true) },
                                content = workspaceBody,
                            )
                        }
                    }
                }
            }
        }
        if (miuixWorkspace) {
            VadeDesktopWindow(
                onCloseRequest = ::exitApplication,
                title = WINDOW_TITLE,
                forceDark = previewAppearance?.dark(isSystemInDarkTheme()),
                reduceTransparency = reduceTransparency,
                icon = icon,
                state = state,
                content = windowBody,
            )
        } else {
            Window(onCloseRequest = ::exitApplication, title = WINDOW_TITLE, icon = icon, state = state) {
                windowBody(reduceTransparency)
            }
        }
    }
}

/**
 * 桌面窗口标题。
 *
 * g-first-run · P5：首次真实验收抓到它在窗口上写的是「Vade · UI 骨架」（`capture-window.ps1`
 * 的匹配行原文），那是脚手架期的占位符，Alpha 用户看到的是「骨架」两个字。产品名按仓库
 * README 第 3 行：Vade Agent Runtime（中文「偕行」），所以标题是 `Vade · 偕行`。
 *
 * 提成常量是为了可被测试钉住（`WindowTitleTest`）：标题一变，「不再出现『UI 骨架』」这条
 * 回归才有唯一的断言点。`tools/capture-window.ps1` 按**窗口类 + 尺寸**匹配（`SunAwt*`、
 * >300×300），不按标题，所以改标题不会打断截图链路。
 */
internal const val WINDOW_TITLE: String = "Vade · 偕行"

private fun Array<String>.has(flag: String): Boolean = any { it == flag }

private fun Array<String>.flag(prefix: String): String? =
    firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.takeIf { it.isNotEmpty() }

/**
 * `--dest=` 接受 tab id（`sessions` / `activity` / `capabilities` / `me`）或原始下标。
 * 认不出的值退回第一个 tab —— 截图脚本给错值时停在可解释的位置，而不是抛。
 */
private fun parseDest(raw: String): Int {
    val id = raw.trim().lowercase()
    val byId = VadeAppTabs.indexOfFirst { it.id == id }
    if (byId >= 0) return byId
    return raw.trim().toIntOrNull()?.coerceIn(0, VadeAppTabs.lastIndex) ?: 0
}

private fun parseSize(raw: String): Pair<Int, Int>? {
    val parts = raw.lowercase().split('x')
    if (parts.size != 2) return null
    val w = parts[0].trim().toIntOrNull() ?: return null
    val h = parts[1].trim().toIntOrNull() ?: return null
    if (w < 320 || h < 320) return null
    return w to h
}


private fun initialWindowSize(): Pair<Int, Int> {
    val usable = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    return fitWindowToDesktop(usable.width, usable.height)
}

// Bounds are AWT logical pixels; leave room for decorations and always permit small screens.
internal fun fitWindowToDesktop(width: Int, height: Int): Pair<Int, Int> =
    (width - 32).coerceIn(1, 1280) to (height - 48).coerceIn(1, 840)
