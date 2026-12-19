# Vade Rust frontend

This clean frontend shares one Rust/RSX application between WebAssembly in a browser and the Dioxus system WebView on desktop. It does not use Compose, a JVM runtime, Electron, Avalonia, or the previous frontends. The existing project files remain unchanged. This is a development preview, not a replacement installer or a full Core client.

The seven navigation destinations cover chat/sessions, activity, capabilities, memory, modules, skills, and connection settings. See [the capability matrix](PARITY.md) for the wired features and remaining authorization boundaries. Workspace and transcript surfaces respond to width and the system light/dark setting. Navigation, input, and submit are semantic native controls. Enter inserts a new line; the explicit Send button initiates the write. The design applies the repository's three installed Apple platform design references without copying a native app or product art.

## Build and verify

- Official Rust and Cargo 1.100.1 (see `rust-toolchain.toml`; install `wasm32-unknown-unknown`).
- Dioxus application framework packages are pinned to registry release 0.7.10. Use the matching official `dx 0.7.10` CLI, `wasm-bindgen 0.2.130`, and `esbuild 0.27.3` for the verified Web build. The newer CLI reports a version mismatch with this registry framework.
- From `rust-frontend/`: `cargo test --locked --workspace` and `cargo check --locked -p vade-frontend --target wasm32-unknown-unknown --features web`.
- From `rust-frontend/crates/vade-frontend/`: `dx build --platform web --features web`. Use the generated directory as a static Web build. Never put a pairing code or credential in the bundle, launch configuration, or URL.
- Native: `cargo build --locked -p vade-frontend --features desktop` from the workspace, with an appropriate platform toolchain and system WebView prerequisites (for example, WebKitGTK 4.1 and GTK 3 development packages on Linux). The Web and desktop feature sets are intentionally separate.

## Core boundary

Web pairing is only attempted when Vade is served on the expected top-level Core HTTPS data origin. Suitable policy and same-origin static hosting must be configured by the operator. A local HTTP fixture is a visual preview and correctly cannot pair. The adapter has typed session listing, create/open, transcript, streamed plain text, and explicit text submission via a verified writable attachment. An explicitly clicked stop targets only the exact running turn named by a current writable attachment and Core queue events. Queued turns, partial text and submit receipts do not authorize a stop. The UI waits for authoritative state changes after a stop receipt. Its approval UI shows notices only. Never resend uncertain writes automatically. See [the contract](crates/vade-frontend-core/README.md).

The native desktop shell intentionally shows that a fresh Rust native Core transport is not yet available. It does not reuse browser credentials or the previous Compose sidecar. Activity and modules/capabilities use scoped authenticated read APIs on the Web, while memory and skills require their separate admin identity. See [official admin handoff](#official-admin-handoff-web-only). No terminal execution, approval decision, or attachment upload is exposed here.

No live Core or external device is required to review the visual design. Offline tests and a browser smoke test cannot establish account, HTTPS, or platform interoperability.

## Official admin handoff (Web only)

Memory and Skills have an optional, explicit link to the **existing official Core admin browser**, not an embedded reader. For a deployment with the official Core admin SPA already available on its own HTTPS listener and a browser-trusted certificate, the operator can build the data-plane Web client with:

```sh
VADE_ADMIN_HTTPS_ORIGIN=https://admin.example.invalid:8444 dx build --platform web --features web
```

Replace the example with that deployment's verified admin origin. The build value is a **public address, not a secret**. An HTTPS scheme, host and optional port are accepted; credentials, paths, queries and fragments are not. A literal trailing slash is optional. The admin and data planes must use different hostnames, not merely different ports, because browser cookies are not scoped to ports. Do not proxy `/admin` onto the chat origin or alter Core's TLS, Host, origin, or source restrictions to make the button work.

On the top-level HTTPS data-plane Web page, clicking the link opens the official `/#/memory` or `/#/skills` destination in a new browser tab. No admin request is made before clicking. Core may redirect to its own login; after login, use the official navigation to select the requested page if needed. The independent browser admin session is still read-only and governed by Core. This frontend never receives its password, browser admin cookie, device token or any admin records. Unset/invalid builds, HTTP previews, frames and the Rust desktop preview do not offer the link; ask the Core operator for the verified address. No port or hostname is guessed.

The isolation and routes come from Core at `d182c0d`: `core/vade/admin/{app,server}.py`, `core/vade/transport/server.py` and `admin-ui/src/app/{App.tsx,router.ts}`.

## Progressive glass workspace

The right-hand workspace has one leading-aligned toolbar. On narrow windows its circular button opens
the existing sidebar as a disclosure below the same title and status. Escape in that disclosure or
its toggle closes it and restores focus. Icon actions are circular and retain accessible names;
actions whose wording carries important meaning (such as resending after a check) remain text buttons.
The approved dark sidebar selection stays borderless.

The header has five separate masked Gaussian backdrop layers (28, 18, 10, 5 and 2 CSS pixels), then
no filter at the end of the ramp. Scrolling messages pass beneath the material; the title/icons
themselves are never filtered. Cards, inputs, chips and functional chrome use shared frosted surface
styles. OS/browser reduced transparency, stronger contrast and forced-colors keep solid readable
surfaces. The chat composer, both search surfaces, and the Core pairing field use the same rounded single-row
material. Field names stay accessible without instructional placeholders or a standing helper line.
The composer is a native one-row text area, not a one-line data restriction: pasted line breaks and
Enter are preserved, and a draft can be explicitly expanded or collapsed without editing its text.
Enter in the composer never sends. The existing Send button, permissions, and uncertain-send checks
still govern delivery. In the masked Core pairing field, Enter used to confirm an active IME
composition does not submit or clear the pairing code; ordinary Enter or activating the button is
unchanged. Actual errors, connection blockers, and approval notices are not hidden.

On supported Windows desktop configurations, see [native acrylic](WINDOWS-BACKDROP.md). The Windows
compositor, not a screenshot or web filter, renders the color of the windows below Vade. A build check
does not verify the appearance on a physical Windows machine. Browsers and unsupported desktop
setups use in-app materials only.

For a downloaded static Web preview, extract the ZIP, open a terminal in the folder containing
`index.html`, run `python -m http.server 8765 --bind 127.0.0.1`, then open
`http://127.0.0.1:8765/` in a browser. Do not double-click `index.html`; WebAssembly needs the
local HTTP server. The preview is not a trusted Core origin and cannot pair, read or send.

This revision continues the already verified `2825bef753d700544364df0e974e06c5662ab8f7` source.
The source ZIP contains the Rust frontend and its installed design references; it does not change
Core, its permissions, or approval and send behavior.
