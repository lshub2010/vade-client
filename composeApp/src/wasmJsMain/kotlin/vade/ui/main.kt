@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui

import vade.ui.pages.chat.WorkspaceDocuments

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlin.JsFun
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.NodeList
import org.w3c.dom.events.Event
import vade.ui.app.VadeApp
import vade.ui.pages.modules.NavigationRequest
import androidx.compose.runtime.mutableStateOf
import vade.ui.app.WorkspaceHost
import vade.ui.app.WebWorkspaceAdmin
import vade.ui.app.LocalWorkspaceImageDownloader
import vade.ui.app.ConnectionGate
import vade.ui.app.EntryEndpoint
import vade.ui.platform.VadeFonts

/**
 * Browser entry point. Keep the Compose viewport separate from the native
 * browser controls so the two layers never cover one another or share focus.
 *
 * Query keys: `font=off|<path>`（跳过 / 覆盖随包的 CJK 子集 —— 回归与失败路径的开关，见
 * [installVadeSans]）。旧的 `?motion-probe` 分支随旧 UI（皮肤层 + 旧壳 + 运动探针）一起
 * 删除：新壳的动效由 `vade.ui.ds` 自己管，探针页不再有可量的对象。
 *
 * 系统的动效 / 透明度偏好都在运行时更新，不在启动时冻结。
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val params = window.location.search.removePrefix("?")
        .split('&')
        .filter { it.isNotEmpty() }

    fun value(key: String): String? = params
        .firstOrNull { it == key || it.startsWith("$key=") }
        ?.let { if (it == key) "" else it.substringAfter('=') }

    // Opt-in staging until the Miuix Wasm run is verified. Keep the released
    // browser entry and its feature switches unmodified outside this scope.
    val miuixWorkspace = value("workspace") == "miuix"

    // 字体：先把随包的 CJK 子集装进 typography，再建 viewport —— 首帧就有字形，
    // 不需要等 gstatic（断网也正常）。`?font=off` 跳过安装（回归/对照用，等于修复前），
    // `?font=<path>` 换一个 URL（验证失败回退路径用）。详见 VadeFontWasm.kt。
    // Diagnostics may point at another bundled font (including a missing
    // one), but a shared URL must never send arbitrary third-party requests.
    val fontSwitch = value("font")?.takeUnless { miuixWorkspace }?.takeUnless { window.location.hash.startsWith("#vade:") }?.takeIf { path ->
        path.matches(Regex("[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+)*")) &&
            path.split('/').none { it == ".." }
    }
    val startApp: () -> Unit = {
        val stage = document.getElementById("vade-app") as? HTMLElement ?: document.body!!
        val location = window.location
        // The Compose product keeps the Rust preview's data-plane boundary:
        // only its exact top-level, secure HTTPS origin may show real pairing.
        // An explicitly requested loopback fixture never receives real sources.
        val tls = location.protocol == "https:"
        val legacyOrigin = EntryEndpoint(
            host = if (location.protocol == "http:" || tls) location.hostname.lowercase() else "",
            port = location.port.toIntOrNull() ?: if (tls) 443 else 80,
            tls = tls,
        )
        val origin = legacyOrigin.takeIf { !miuixWorkspace || canPairInThisWindow() }
        val demo = (value("demo") == "1" || value("source") == "fixtures") &&
            (!miuixWorkspace || canPreviewInThisWindow())
        val canHandleLink = !miuixWorkspace || (origin != null && !demo)
        val firstLink = takeLinkFragment()?.takeIf { canHandleLink }?.let { NavigationRequest.launch(it) }
        ComposeViewport(stage, configure = {
            // The staged data-plane uses the bundled font, never a remote
            // fallback that could disclose which glyphs the user is seeing.
            if (miuixWorkspace) fontFallbackUrl = null
        }) {
            AnnounceBrowserReady()
            // Keep the request above fonts and the gate. Never replay it after re-pairing.
            val navigation = remember { mutableStateOf(firstLink) }
            DisposableEffect(Unit) {
                val listener: (Event) -> Unit = {
                    navigation.value = takeLinkFragment()?.takeIf { canHandleLink }?.let { NavigationRequest.current(it) }
                }
                window.addEventListener("hashchange", listener)
                onDispose { window.removeEventListener("hashchange", listener) }
            }
            WorkspaceHost(
                browser = true,
                reduceTransparency = rememberBrowserSolidSurfaces(),
                picker = if (demo || miuixWorkspace) null else BrowserPicker,
                browserUploads = if (demo || miuixWorkspace) null else BrowserBlobChannel,
                bell = if (origin == null || demo) null else remember { BrowserWorkspaceBell() },
                composerImeGuard = { BrowserComposerImeGuard() },
                miuixWorkspace = miuixWorkspace,
            ) {
                if (miuixWorkspace) SyncWebMiuixPalette()
                if (origin == null && !demo) {
                    DisposableEffect(Unit) {
                        setBrowserScreen("blocked")
                        onDispose { setBrowserScreen("pairing") }
                    }
                    BrowserOriginRequired()
                    return@WorkspaceHost
                }
                ConnectionGate(
                    demo = demo, browserOrigin = origin, diagnosticSave = BrowserDiagnosticSave,
                    navigation = navigation.value,
                    // Keep legacy admin preferences, file uploads and automatic
                    // image reads outside this data-plane Web entry.
                    admin = if (miuixWorkspace) BrowserDataPlaneOnly
                    else remember(legacyOrigin) { WebWorkspaceAdmin(legacyOrigin, ::openIsolatedAdmin) },
                ) { sources ->
                    // Only publish the kind of screen; never mirror the current
                    // address, incoming credentials or conversation titles in HTML.
                    DisposableEffect(demo) {
                        setBrowserScreen(if (demo) "demo" else "workspace")
                        onDispose { setBrowserScreen("pairing") }
                    }
                    key(VadeFonts.generation) {
                        if (miuixWorkspace) CompositionLocalProvider(
                            vade.ui.app.LocalRailTransparency provides rememberRailTransparency(),
                        ) { WorkspaceDocuments { VadeApp(realSources = sources, navigation = navigation.value) } }
                        else {
                            val downloads = rememberBrowserStoredImageDownloader(sources?.session)
                            CompositionLocalProvider(LocalWorkspaceImageDownloader provides downloads) {
                                VadeApp(realSources = sources, navigation = navigation.value)
                            }
                        }
                    }
                }
            }
        }
        // c7-wasm：canvas 建好之后立刻把键盘焦点交给它、并放开双指缩放
        // （见 installCanvasFixes 的注释）。
        installCanvasFixes()
    }

    when {
        fontSwitch.equals("off", ignoreCase = true) -> startApp()
        fontSwitch.isNullOrEmpty() -> installVadeSans(VADE_SANS_URL, startApp)
        else -> installVadeSans(fontSwitch, startApp)
    }
}

/**
 * c7-wasm · 把键盘焦点交给 Compose 的 canvas（否则 `⌘K` / `Esc` / `Tab` 一个都到不了应用）。
 *
 * 根因：CMP 1.12 的 `ComposeViewport` 不在 body 里直接放 canvas —— 它先建一个宿主 `<div>`，
 * canvas 在**该 div 的 shadow root 内**：
 *
 * ```
 * body > div > div.shadowRoot > div > canvas
 * ```
 *
 * 于是 `document.querySelector('canvas')` 恒为 null（shadow 边界挡住了选择器），而 Compose
 * 的键鼠监听挂在 canvas 上、canvas 又带 `tabindex=0`；页面加载后**没有人 focus 它**，
 * 焦点留在 `document.body`，keydown 根本到不了 Compose 的焦点树 —— 表现就是「快捷键全哑」，
 * 用户必须先用鼠标点一下画布。
 *
 * 所以先按普通选择器找（未来 CMP 若改回 light DOM，这段仍然对），再穿透 shadow root 找。
 */
private fun findComposeCanvas(): HTMLElement? {
    val body = document.getElementById("vade-app") ?: document.body ?: return null
    (body.querySelector("canvas") as? HTMLElement)?.let { return it }
    val hosts: NodeList = body.querySelectorAll("div")
    for (i in 0 until hosts.length) {
        val host = hosts.item(i) as? Element ?: continue
        val root = host.shadowRoot ?: continue
        (root.querySelector("canvas") as? HTMLElement)?.let { return it }
    }
    return null
}

/** 找到 canvas 并 focus；返回「焦点是否真的落在 canvas 上」。 */
private fun focusComposeCanvas(): Boolean {
    val canvas = findComposeCanvas() ?: return false
    canvas.setAttribute("aria-label", "偕行工作区")
    // Respect a user who tabbed into a control while Wasm was starting.
    val before = document.activeElement
    if (before != null && before != document.body && before != document.documentElement &&
        before != canvas && document.getElementById("vade-app")?.contains(before) != true
    ) return true
    // canvas 自带 tabindex，这里补一次只是为了不被宿主页面改掉（CMP 版本差异的兜底）。
    if (canvas.tabIndex != 0) canvas.tabIndex = 0
    runCatching { canvas.focus() }
        .onFailure { warnOnce("canvas-focus", "画布 focus() 失败（${it.message}）—— 快捷键可能要先点一下画布") }
    val active = document.activeElement
    // shadow root 里的元素不是 document.activeElement（那是宿主 div），所以再看 :focus。
    return active == canvas || runCatching { canvas.matches(":focus") }
        .onFailure { warnOnce("canvas-focus-match", "canvas.matches(\":focus\") 失败（${it.message}）") }
        .getOrDefault(false)
}

/**
 * c7-wasm · 放开双指缩放。
 *
 * 真正的拦路者不是 `index.html` 的 viewport：CMP 1.12 自己在建 canvas 时设的是
 * `touch-action: pan-x pan-y`（`ui-wasm-js-1.12.0.klib` 里 ComposeWindow.web.kt 那段
 * `setProperty("touch-action", "pan-x pan-y")`，同一处还设了 `outline: none`）。
 * `pan-x pan-y` **不含 `pinch-zoom`**，而 canvas 铺满视口 —— 于是两指捏合被浏览器直接
 * 忽略（不是「缩放到上限」，是根本没有缩放手势），去掉 `maximum-scale` 也就无效。
 *
 * 修法：在 CMP 设完之后把 canvas 的 `touch-action` 覆写成含 `pinch-zoom` 的列表，
 * 再用 `getComputedStyle` 读回来确认真生效（写失败/被别的样式表盖住都能当场发现）。
 * 必须是**内联** `style.setProperty`：CMP 设的是内联样式，样式表里的选择器压不过它。
 */
private const val CANVAS_TOUCH_ACTION = "pan-x pan-y pinch-zoom"

/** 覆写并校验 canvas 的 `touch-action`；返回「computed 里确实含 pinch-zoom」。 */
private fun ensureCanvasTouchAction(): Boolean {
    val canvas = findComposeCanvas() ?: return false
    val current = runCatching { canvas.style.getPropertyValue("touch-action") }
        .onFailure { warnOnce("touch-read", "读 canvas touch-action 失败（${it.message}）") }
        .getOrNull()
    if (current != CANVAS_TOUCH_ACTION) {
        val written = runCatching { canvas.style.setProperty("touch-action", CANVAS_TOUCH_ACTION) }
        if (written.isFailure) {
            warnOnce("touch-write", "写 canvas touch-action 失败（${written.exceptionOrNull()?.message}）—— 双指缩放不可用")
            return false
        }
    }
    val computed = runCatching { window.getComputedStyle(canvas).getPropertyValue("touch-action") }
        .onFailure { warnOnce("touch-computed", "读 computed touch-action 失败（${it.message}）") }
        .getOrNull()
        ?: return false
    if (!computed.contains("pinch-zoom")) {
        warnOnce("touch-verify", "canvas 的 computed touch-action 是「$computed」（不含 pinch-zoom）—— 双指缩放可能仍不可用")
        return false
    }
    return true
}

/** 一次性告警：同一条原因只喊一次，避免每帧刷控制台。 */
private val warnedKeys = HashSet<String>()

/** `kotlinx.browser` 只绑了 window/document/storage，没有 console，只能过一层 JS。 */
@JsFun("(m) => { console.warn(m); }")
private external fun jsWarn(message: String)

private fun warnOnce(key: String, message: String) {
    if (!warnedKeys.add(key)) return
    // 告警本身失败就没什么可做的了：吞掉，绝不让它冒进启动路径。
    runCatching { jsWarn("vade: $message") }
}

/** 首次指针交互的兜底监听（只挂一次；用完自己摘掉）。 */
private var pointerFocusFallback: ((Event) -> Unit)? = null

/**
 * 排一串帧等 canvas 出现再修（focus + touch-action）—— `ComposeViewport` 是异步建 canvas 的
 * （首帧才 attach），入口处同步调用时它可能还不存在；CMP 的 `touch-action` 也可能晚于我们这一帧。
 * 两项都成立就停；60 帧（约 1s）还没成就放弃，别让 rAF 常驻。
 *
 * 为什么还要指针兜底：部分浏览器/嵌入环境下「没有用户手势的 `element.focus()`」会被忽略
 * （焦点不落到 canvas 上），此时用户第一次点画布就该恢复。兜底**只在页面还没有焦点归属时**
 * 才动手（`activeElement` 是 body/html），绝不从输入框手里抢焦点 —— Compose 的文本输入
 * 靠它自己的隐藏输入元素，抢走会让「第一次点输入框就打不了字」。
 */
private fun installCanvasFixes() {
    var frames = 0
    var focused = false
    var touchOk = false
    fun attempt() {
        if (!focused) focused = focusComposeCanvas()
        if (!touchOk) touchOk = ensureCanvasTouchAction()
        frames++
        if (focused && touchOk) return
        if (frames < 60) window.requestAnimationFrame { attempt() }
    }
    attempt()
    if (pointerFocusFallback != null) return
    val listener: (Event) -> Unit = { event: Event ->
        pointerFocusFallback?.let { document.removeEventListener("pointerdown", it) }
        pointerFocusFallback = null
        val active = document.activeElement
        val idle = active == null || active == document.body || active == document.documentElement
        val node = event.target as? org.w3c.dom.Node
        val inViewport = node != null && document.getElementById("vade-app")?.contains(node) == true
        if (idle && inViewport) window.requestAnimationFrame { focusComposeCanvas() }
    }
    pointerFocusFallback = listener
    document.addEventListener("pointerdown", listener)
}

// No credential, opener, referer, bridge or data-plane request. Let URL canonicalization
// catch equivalent host spellings (e.g. bracketed IPv6) before leaving this tab.
@JsFun("""(url) => {
    const target = new URL(url);
    if (target.protocol !== 'https:' || target.origin === location.origin ||
        target.username || target.password || target.search || target.pathname !== '/' ||
        !['#/login', '#/skills', '#/memory'].includes(target.hash)) return;
    window.open(target.href, '_blank', 'noopener,noreferrer');
}""")
private external fun openIsolatedAdmin(url: String)

@JsFun("() => window.top === window && window.isSecureContext && location.protocol === 'https:' && !!location.hostname")
private external fun canPairInThisWindow(): Boolean

@JsFun("""() => window.top === window && (
    (window.isSecureContext && location.protocol === 'https:') ||
    (location.protocol === 'http:' && ['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname))
)""")
private external fun canPreviewInThisWindow(): Boolean

// Replace, do not push. Do not emit raw fragments to page state, logs, or location.assign.
@JsFun("""() => {
    const h = location.hash;
    if (!h.startsWith('#vade:')) return null;
    try { history.replaceState(history.state, '', location.href.split('#')[0]); }
    catch (_) { return ''; }
    return h.length <= 191 && !location.search ? h.slice(1) : '';
}""")
private external fun takeLinkFragment(): String?
