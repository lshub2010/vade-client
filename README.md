# Vade Client

**English** | [简体中文](README.zh-CN.md)

![Release build](https://github.com/lshub2010/vade-client/actions/workflows/release.yml/badge.svg)
![CI](https://github.com/lshub2010/vade-client/actions/workflows/ci.yml/badge.svg)

**Vade** (Chinese name 「偕行」) is an agent runtime built around a deliberately thin core: the core owns connection, routing, the turn loop, keys and audit, while models, tools, memory and clients attach as separate processes.

This repository is the **client**: one Compose Multiplatform UI shared by Android, desktop (JVM) and Web (wasmJs). The protocol core, contracts and design docs live in **[lshub2010/Vade](https://github.com/lshub2010/Vade)**. The client contains no model of its own — **it must connect to a core**.

Desktop and Web now open the [Miuix workspace](docs/miuix-workspace-preview.md) by default. Live Web pairing requires a top-level, same-origin HTTPS page.

> [!WARNING]
> **Alpha software.** Features are incomplete, and the protocol, data formats and UI behaviour may change between releases. Do not use it in production, and do not store important data that cannot be recovered. Back up before upgrading.

> [!WARNING]
> **AI-assisted development.** The code is built on AI-generated work and has gone through automated tests and human review, but consistent style, readability, complete comments and coverage of every edge case are not guaranteed. Audit, harden and extend the tests before using it in critical settings.

## Release status

- [Published downloads](https://github.com/lshub2010/vade-client/releases): use the matching Core for the exact release you install.
- This checkout targets **`v0.8.0-beta.1`** ([release notes and known limitations](docs/release/v0.8.0-beta.1.md)). A successful build alone is not a published release.
- The `0.0.5-alpha` downloads below are historical; the old APK is [debug-signed](#debug-signed-apk).

## Platform status

| Platform | Status | Notes |
|---|---|---|
| Android | 🟡 APK target | minSdk 24, targetSdk 36, compileSdk 37.2. Candidate device installation and in-place upgrades are not verified. |
| Desktop · Windows | ✅ Supported client platform | Published versions offer an MSI or portable zip (bundled runtime); that is not proof of installation for this candidate. |
| Desktop · macOS / Linux | ⚠️ Not verified | Same source and build path, but no prebuilt artifacts and no recorded test pass. Build from source with JDK 21. |
| Web · wasmJs | 🟡 Candidate tested in isolated Chromium; not released | The production build was served on the matching Core's HTTPS data origin for pairing and chat. This does not validate a hosted release. |

## Historical downloads (0.0.5-alpha)

Release page: **<https://github.com/lshub2010/vade-client/releases/tag/v0.0.5-alpha>**

| Asset | Platform | How to install |
|---|---|---|
| `vade-ui-0.0.5-alpha-android.apk` | Android | Sideload the APK (allow installation from unknown sources). |
| `vade-ui-0.0.5-alpha-windows-x64.msi` | Windows | Run the installer. If a release has no MSI (the WiX step is allowed to fail), use the zip. |
| `vade-ui-0.0.5-alpha-windows-x64.zip` | Windows | Unzip anywhere and run `vade-ui.exe`. The bundled jlink runtime means no JDK is needed. |
| `vade-ui-0.0.5-alpha-web.zip` | Web | Historical archive. Serve the extracted directory; it will not run from `file://`. For the current source, use the Web instructions below. |

### Debug-signed APK

The historical APKs and the candidate debug build are intended for testing and sideloading, not store or production distribution. Debug APKs built on different machines or CI runs may use different signing keys.

**If Android reports a signature mismatch, keep the existing app installed.** The [Android update rules](https://developer.android.com/google/play/app-updates) require a verified matching signer or a valid rotation lineage accepted on that Android version. The candidate has no verified upgrade path from the historical APKs. Uninstalling deletes local app data, including unsent drafts and settings; a fresh install does not automatically restore them. For a fresh test install, use a genuinely separate device or Android system, not a second user or work profile on the same system.

### Windows MSI and alpha versions

`jpackage` derives the MSI `ProductVersion` by dropping the `-alpha` suffix. Two alphas with the same numeric `x.y.z` (for example `0.0.5-alpha.1` and `0.0.5-alpha.2`) are therefore indistinguishable to Windows Installer: uninstall the older build first, or use the portable zip. Moving from `0.0.3` to `0.0.4` is a normal version change.

## Connect to a core

To use real sessions, models and tools, start a Core and connect the client to it. The current Web client opens the connection screen by default; use `?demo=1` to preview local sample data without connecting to a Core.

### 1. Start a core

Run the matching [Vade Core](https://github.com/lshub2010/Vade) on a supported Linux host. In the matching Core checkout, follow `docs/QUICKSTART.md` for a source-based setup or `docs/DEPLOYMENT.md` for a verified Linux archive.

The Windows desktop client connects to Core; native Windows Core is not a supported deployment. WSL2 or a Linux VM can be considered as a Linux guest, but installation, local forwarding and reconnect after guest restart are not verified for this candidate.

On startup the core prints a pairing code like:

```text
pair_code=茶源-45JV2U purpose=browser expires_in=600s
```

The code is one-time and valid for **600 seconds (10 minutes)**. If it expires, restart the core to get a new one.

### 2. Point the client at the core

The native launch examples below use **`source`**, **`host`**, **`port`** and **`pair_code`**. These are not Web URL parameters; for Web, pair on the page as described below.

| Key | Required | Meaning |
|---|---|---|
| `source` | No | The exact value `real` enables the live core. Missing or any other value keeps fixture mode. |
| `host` | No | Core host. Defaults to `127.0.0.1`. |
| `port` | No | Core port. Defaults to `8443`; a non-empty invalid value is a hard error, never a silent fallback. |
| `pair_code` | For code-based pairing | The one-time pairing code, not a device key. |

**Android** — ADB intent extras. The keys are **bare** (`source`, not `vade.source`):

```bash
adb shell am start -n io.github.lshub2010.vade/vade.ui.MainActivity \
  --es source real --es host 192.168.1.10 --es port 8443 --es pair_code ABCDEFGH
```

**Desktop** — environment variables (example uses the portable app-image; on Windows the executable is `vade-ui.exe`):

```bash
VADE_SOURCE=real VADE_HOST=192.168.1.10 VADE_PORT=8443 VADE_PAIR_CODE=ABCDEFGH ./bin/vade-ui
```

```powershell
$env:VADE_SOURCE="real"; $env:VADE_HOST="192.168.1.10"; $env:VADE_PORT="8443"; $env:VADE_PAIR_CODE="ABCDEFGH"; .\vade-ui.exe
```

**Web (current source)** — Build with `gradle :composeApp:wasmJsBrowserDistribution`. Serve the result over trusted HTTPS on the same origin as the matching Core's **data** listener (same scheme, host and port), not from `file://` or the separate admin site. The local HTTP helper, [`tools/wasm-serve.py`](tools/wasm-serve.py), is for previewing the bundle, not for connected use.

Open that site, verify the address, then enter a fresh one-time browser pairing code in **连接到 Core** and choose **配对并连接**. The destination is the current site's origin. Do not put a pairing code or credentials in the address bar. The browser manages the session cookie; requests that require CSRF protection also use the page's CSRF proof. No session token is handed to page scripts. To pair again while connected, first disconnect through **我的 → 连接与更换 Core**. Reloading the page requires a new pairing. The separate browser admin site remains read-only and does not authorize the chat tab.

### 3. First steps

1. Use **新建会话** (New session) in the workspace, or **⌘N / Ctrl+N** on desktop, to create a session on Core, not a local draft. In a browser, use the on-page control if the browser reserves the shortcut.
2. Type in the floating composer and press the round send button.
3. To change the model, use the **model chip** at the bottom-right of the composer; the refresh button in that sheet asks the core to re-read the upstream `/models` list (0.0.3).
4. If a tool call requires approval, respond from an authorized native device: ✓ allows that one call, ✕ denies it. The browser cannot grant approval. An unanswered request denies the call at timeout.

## What you can do

- **Sessions** — create, open, rename, pin, archive, group and delete; failures roll the row back and show an error instead of leaving the UI out of sync with the core.
- **Chat** — token-by-token streaming replies; the ■ button interrupts generation and keeps what was already produced.
- **Approvals** — inline cards with a tool/argument summary; decisions apply to one call only. Browser sessions cannot approve by design; approve on the device.
- **Models and usage** — per-session model selection, with the session's cumulative token usage in the header.
- **Attachments** — add images or files with **+**; image-only messages are allowed.
- **Search** — 3-character minimum, 200 ms debounce, highlighted matches.
- **Groups and appearance** — group colour/icon management (deleting a group does not delete its sessions); `material` and `miuix` skins; system/light/dark theme.

## Build from source

Requirements:

- **JDK 21**
- **Gradle 9.6.1** on `PATH` — this project does not generate a wrapper
- **Android SDK** with `platforms;android-37.0` and `build-tools;37.0.0` (only for the APK)
- `local.properties` with `sdk.dir` pointing at your SDK, using forward slashes (the file is git-ignored)

```properties
sdk.dir=D:/Android/Sdk
```

Common commands, from the repository root:

```bash
gradle :composeApp:run                          # desktop: run from source
gradle :composeApp:createDistributable          # desktop: portable app-image with bundled runtime
gradle :composeApp:packageMsi                   # desktop: MSI installer
gradle :composeApp:assembleDebug                # Android APK
gradle :composeApp:compileKotlinWasmJs          # Web: compile check
gradle :composeApp:wasmJsBrowserDistribution    # Web: static site
gradle :composeApp:desktopTest --rerun          # full desktop test suite
```

Before merging, all three gates must pass:

```bash
gradle :composeApp:desktopTest --rerun
gradle :composeApp:assembleDebug
gradle :composeApp:compileKotlinWasmJs
```

Test totals must be read from `composeApp/build/test-results/desktopTest/TEST-*.xml`; a bare `BUILD SUCCESSFUL` is not enough. The Gradle daemon caches environment variables, so run `gradle --stop` after changing `JAVA_HOME` or `ANDROID_HOME`. See [`docs/DEVELOPING.md`](docs/DEVELOPING.md) for the build matrix and anti-regression constraints, and [`docs/ENVIRONMENT.md`](docs/ENVIRONMENT.md) for why each version is pinned.

## Data and privacy

- Enter a Web pairing code only in the trusted site's in-page form. Do not put it in a URL or share it.
- The Core issues the Web session cookie; it is managed by the browser, not stored as a script-readable session token.
- Fixture mode sends **no network requests**.

## Known limitations

1. **Web pairing and chat need the Core's HTTPS data origin.** A separately hosted static preview is not a connected client. Do not substitute cross-origin hosting or change the server's trust checks to make it connect.
2. **No connection indicator mid-session.** The client reconnects automatically with exponential backoff (capped at 30 s), but the connection state is only shown while the session list first loads.
3. **A session can attach twice on one connection.** This is a known baseline issue. Normal use is unaffected, but events may be processed twice on a long-lived connection; restarting the client clears it.

**Web verification gaps.** The unreleased candidate passed isolated Chromium checks for static serving, pairing and re-pairing, chat and file upload, draft restoration within the same login, and synthetic input-method events. The connected tests used the matching Core over loopback HTTPS/WSS and a scripted model. Deployed hosting, Safari, a real OS Pinyin input method, and the exact release ZIP (including third-party metadata review) are not covered. See [Client verification](docs/CLIENT-VERIFICATION.md) for scope, test commands and separate native-platform acceptance.

## Documentation

| What you need | Where |
|---|---|
| Project design, protocol and decision log | [`docs/` in lshub2010/Vade](https://github.com/lshub2010/Vade) |
| Step-by-step setup and common errors | [`docs/QUICKSTART.md`](docs/QUICKSTART.md) |
| Build matrix, gates, anti-regression constraints | [`docs/DEVELOPING.md`](docs/DEVELOPING.md) |
| Build environment and pinned versions | [`docs/ENVIRONMENT.md`](docs/ENVIRONMENT.md) |
| Visual language (radii, shadows, blur, tokens) | [`docs/visual-language.md`](docs/visual-language.md) |
| Protocol contracts (rpc / events / schema) | [`contracts/vade`](contracts/vade) (git submodule) |
| Alpha status and known defects | [`docs/ALPHA.md` in lshub2010/Vade](https://github.com/lshub2010/Vade/blob/main/docs/ALPHA.md) |

## License

**Apache License 2.0** — see [`LICENSE`](LICENSE) for the full terms and [`NOTICE`](NOTICE) for attribution and third-party notices.

If you modify and redistribute Vade, keep `LICENSE` and `NOTICE`, state prominently in modified files that you changed them, do not imply that the original authors endorse your version, and do not use the project's trademarks. In short: you may modify, commercialise and closed-source your changes, but you may not remove the original attribution or present a modified version as the original.

## Citation

If you use Vade in academic work, cite it using the metadata in [`CITATION.cff`](CITATION.cff):

```bibtex
@software{vade2026,
  title     = {Vade: a thin-core, module-first agent runtime},
  author    = {{Vade contributors}},
  year      = {2026},
  url       = {https://github.com/lshub2010/vade-client},
  note      = {Client for Android / Desktop / Web (Kotlin Multiplatform)}
}
```

## Third-party components

The project builds on the open-source components below. Their licenses are independent of this project's license, but their notices must be retained when redistributing binaries. Versions are taken from this repository's build files; license identifiers follow the upstream projects' published metadata.

| Component | Version | License | Use / link |
|---|---|---|---|
| Compose Multiplatform | 1.12.0 | Apache-2.0 | UI runtime for all three targets · [JetBrains](https://github.com/JetBrains/compose-multiplatform) |
| Kotlin | 2.4.20 | Apache-2.0 | Language runtime |
| Ktor Client (core / websockets / content-negotiation / cio / okhttp / js) | 3.6.1 | Apache-2.0 | Transport and WebSocket · [Ktor](https://ktor.io) |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 | Android entry point |
| **Miuix** (`miuix-ui`) | 0.9.4 | **Apache-2.0** | Theme, spring and component set · [miuix](https://github.com/miuix-kotlin-multiplatform/miuix) |
| **haze** (haze / haze-blur) | 2.1.0 | **Apache-2.0** | Real Gaussian background blur · [haze](https://github.com/chrisbanes/haze) |
| **Tabler Icons** (icons-tabler-cmp / outline / filled) | 2.2.1 | **MIT** | Vector icons, packaged via [composeicons](https://github.com/composablehorizons/composeicons); icon set Copyright (c) 2018-2026 Tabler contributors |
| **KernelSU** (floating-capsule interaction port) | — | **Apache-2.0** | Damped drag indicator, press scale, velocity stretch, rubber band, inner shadow · Copyright (c) 2023-2026 weishu & contributors · [KernelSU](https://github.com/tiann/KernelSU) (original implementation adapted from `IosLiquidGlassNavigationBar` in compose-miuix-ui) |

All of the above are Apache-2.0 or MIT, which is compatible with this project's Apache-2.0 distribution. Their copyright and license notices are kept with the source and binaries; see [`NOTICE`](NOTICE).
