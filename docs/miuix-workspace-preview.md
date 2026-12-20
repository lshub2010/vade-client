# Miuix Desktop + Web workspace preview

This is an opt-in application path for evaluation, not a release-channel or Android migration.
The existing Kotlin Desktop/Web default and Rust workspace remain unchanged as launch choices.
The Android launcher does not invoke `WorkspaceHost` and the shared preview composition local defaults to false.

The opt-in preview uses Miuix's standard light and dark colors directly. It does not
seed a Material or dynamic palette, and the preview's desktop caption and Web
chrome follow the same live appearance preference as the content.

## Start the preview

- Desktop: `gradle :composeApp:run -PrequireDesktopNoise=true --args='--miuix-workspace --demo'`. Omit `--demo` for the existing device/connect flow on a compatible real installation. Demo is local fixture data.
- Web: build `gradle :composeApp:wasmJsBrowserDistribution`, serve those assets, and open `?workspace=miuix&demo=1` in a top-level HTTPS page (top-level loopback HTTP also works for the explicit offline demo). Real pairing without the demo flag requires the same top-level secure HTTPS origin as existing Core routes. No origin/project credential is accepted through the query.
- Android keeps the existing entry point, dependencies and legacy UI path. Core, protocol/native implementations, release automation and Rust are not modified here.

## Component and parity ledger

| Surface | Opt-in preview | Existing behavior outside preview |
| --- | --- | --- |
| Workspace UI | Official Miuix 0.9.5-rc06 `SmallTopAppBar`, `Surface`, `WindowListPopup`, `Card`, `IconButton`, `Button`, `TextField`, `OverlayDialog`, `RadioButton` and progress. A slim floating capsule at the left holds the four destinations on wide windows. Narrow lists use the existing top bar’s left disclosure; narrow detail retains the same header and Back action. | Unchanged. |
| Desktop window | Official Miuix `MiuixWindow`, caption actions, drag area and Acrylic request on supported Windows, gated by high contrast/reduced transparency. The product content and its sidebar remain opaque. No fake Acrylic, no claim about host compositor results. | Old stock launch window unchanged. |
| Sessions | Existing real list and new session, compact transparent rows with a softly darkened selection, keyboard focus, local search over loaded session titles, original history and distinct loading/error/empty states. | Existing metadata actions, remote search, groups/pin/archive/close and incoming deep links are not promoted to this preview. |
| Chat | Passive text and filename labels, failure/loading/sending states, click/keyboard-activated send button only. Multiline paste uses a single-row viewport until expanded. The live text path uses the existing authenticated writable attachment/outbox; it has no legacy unchecked submit fallback. | Attachment preview/save/upload, tool detail, approval/ask-user controls, queue/stop, and model/usage controls are not mounted by this preview. |
| Activity / capabilities | Existing typed task list/paging and caller-visible capabilities rendered as passive cards. | No raw logs, cancellation, tool launch, module page actions, or hidden restored terminal panes in this preview. |
| Settings / connection | Official appearance controls and on-demand About; connection management uses the existing explicit pairing/revocation dialogs and native device transport. | Does not read or promote legacy admin tokens/preferences in the workspace; no memory/skills/admin UI is mounted. |

The older UI remains the fallback until exact Web and native verification, including a genuine Windows compositor check if Acrylic is a promotion requirement. A Linux or Web run cannot establish what an underlying Windows window looks like through the material.
