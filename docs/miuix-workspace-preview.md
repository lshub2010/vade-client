# Miuix workspace preview · Desktop and Web

This is an opt-in workspace. The default Kotlin launchers, Android UI and Rust fallback are not switched over. Standard Miuix light and dark palettes are used directly; no Material or dynamic seed is applied.

## Open it

- **Desktop demo:** `gradle :composeApp:run -PrequireDesktopNoise=true --args='--miuix-workspace --demo'`. Omit `--demo` to use the normal device/connect flow on a compatible installation.
- **Web demo:** build with `gradle :composeApp:wasmJsBrowserDistribution`, serve the assets, and open `?workspace=miuix&demo=1`. The explicit demo also works on top-level loopback HTTP. The live Web entry, `?workspace=miuix`, requires a top-level HTTPS page and the existing same-origin Core pairing flow. Do not pass credentials in the URL.
- **Offline demo packages** use local fixtures. Sample workspaces, documents and conversations let you try the UI; they do not pair with a Core, call a model or prove that a live change succeeded. Opening either inference control explains why it has no options in demo mode.

## Find your way around

The top floating capsule in the left rail holds the four destinations. Separate capsules for workspace actions and connection status sit below it, with gaps between them. The session list fills the remaining height. Search and New are in its header; shortcuts and, on the Web, the reduce-transparency control are at its lower right. There is no workspace-wide footer. Compact rows have transparent idle backgrounds and slightly darkened selection without a selection outline; keyboard focus remains visible.

Each page has its own left-aligned header, not a second app-wide title bar. At widths below 600 dp, the rail and page take turns using the window; open a session to see its conversation and use Back to return. A short window can scroll the rail. Desktop keeps its native caption controls. An Acrylic request on supported Windows is not proof of transparency through the product's opaque content or of a particular compositor result.

## Chat and documents

Outgoing text appears in a right-aligned bubble without a visible “我” author label. The composer supports multiline paste and explicit send-button activation; pressing Enter in the editor is not a send action. The authenticated writable attachment and outbox still own live message delivery.

Headings, lists, emphasis, inline and fenced code, bounded tables and common inline/display math render locally. Links are inert, code is not executed, and attachments display metadata rather than automatically opening files. See [document examples and formula limits](miuix-workspace-documents.md).

## Live workspace actions

1. Open **工作区**, enter a new workspace name and choose **创建工作区**, or select an existing workspace. The session list shows the confirmed workspace membership.
2. To include an eligible session, choose **查看共享会话**, then open or create the chat. **加入工作区** is an explicit action on an eligible, writable, currently attached chat. This organizes already-shared Core sessions; it does not make a private chat readable or claim older sessions.
3. In a member chat, choose **保存回答为产物** on an eligible completed assistant text (at most 16 KiB), then **产物** in the rail to open the saved document. The viewer reads the Core-confirmed document, not a local path. File uploads, arbitrary directory browsing and general attachment downloads are not part of this flow. Demo sessions can open sample documents but cannot publish live artifacts.

Workspace lists, membership and saved documents require the matching workspace-capable Core. An older Core can still serve existing chat functionality; the preview reports an unsupported workspace directory rather than inventing workspaces.

## Live model and reasoning choices

Open **模型** or **思考强度** next to the chat composer. Model choices come from Core's real catalog. A writable attached session can select an available model or return to **跟随 Core 默认模型**. There is no global settings change. Selection is confirmed by reading the session back after an acknowledged write. If delivery is uncertain, use **刷新** rather than replaying the write.

Reasoning choices apply **from the next turn** and are shown only if the connected Core advertises them for the exact effective model. **跟随模型默认强度** clears the override. A read-only attachment can inspect the confirmed settings but cannot change them. Older Core versions without the reasoning methods, or models without advertised choices, are labelled accordingly without hiding model selection.

For operators using the companion reasoning-capable Core: declare supported levels for each exact, verified canonical model in `[llm.reasoning_efforts_by_model]` in `core.toml` and restart that Core. Only declare levels supported by the configured provider/adapter. The preview does not infer capabilities from a model's name.

## Other boundaries

Activity and capabilities remain read-only in the preview. Appearance, About and explicit connection management remain available; administrative credentials, raw logs, terminal panes, direct tool invocation and approval decisions are not exposed. A Web or Linux run does not verify Windows compositor or IME behavior. The preview alone neither deploys a Core upgrade nor changes a release channel.
