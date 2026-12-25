# Windows desktop backdrop

Windows 11 build 22621 and newer can use **Desktop Acrylic**. Unlike Mica, background acrylic blends colors from the active window's surroundings, including other windows behind it. The Windows compositor renders it; Vade does not capture the desktop, inspect other windows or send their pixels anywhere. Browser builds use ordinary in-page materials only.

The native host opts out of an opaque redirection bitmap on supported Windows; WebView2 starts opaque. Once the OS permits advanced effects and high contrast is off, the host requests DWMWA_SYSTEMBACKDROP_TYPE / DWMSBT_TRANSIENTWINDOW via the pinned window-vibrancy API. Only after success and a successful switch of WebView2's default background to transparent does the host set the document's data-vade-native-backdrop="acrylic" marker. Older Windows builds never call the library's legacy effects path. Failures revert to an opaque WebView and unset the marker. Windows and its power/accessibility policies ultimately decide whether to render acrylic or a solid fallback. The host observes live high-contrast/advanced-effects changes; the CSS must also honor forced colors and reduced transparency. Non-Windows desktop builds keep their normal background.

Build check: from rust-frontend, run
`cargo check --locked -p vade-frontend --features desktop --target x86_64-pc-windows-gnu`
or use the native MSVC target on Windows. A successful cross-target check is **not** a compositor or WebView2 acceptance test.

Manual Windows acceptance, offline, when a Windows build is available:
1. Windows 11 22H2+ with WebView2 and Transparency effects on: put two differently colored benign windows behind Vade; activate Vade and move it across them. The tint should respond softly; title text and icons remain sharp.
2. Toggle Transparency effects off in Windows Settings, then high contrast on. An opaque, readable surface should replace the effect, including after refocusing the window. Restore both settings and check the material again.
3. Check minimize/restore, resize, keyboard focus and the merged narrow header. The fallback must stay usable when the material is unsupported. No Core credentials or online session are needed.

References: [DWM system backdrop types and minimum build](https://learn.microsoft.com/windows/win32/api/dwmapi/ne-dwmapi-dwm_systembackdrop_type), [Microsoft's background versus in-app acrylic](https://learn.microsoft.com/windows/apps/design/style/acrylic), [WebView2 controller background color](https://learn.microsoft.com/microsoft-edge/webview2/reference/win32/icorewebview2controller2).
