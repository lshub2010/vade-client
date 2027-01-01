# Vade conversation workspace

This crate renders the same RSX conversation interface in the Dioxus Web and desktop hosts. It reads model and capability state only; it does not open network connections, store credentials, impersonate Core, or implement approval decisions. The stylesheet is a Dioxus external asset.

Mount `ChatWorkspace { model, drafts, on_action }` with session-scoped `ChatModel`, an app-owned `Signal<DraftBook>`, and a handler for `ChatAction`. Disable or refuse host actions again at the transport boundary. Core connection and authority may change after an action is rendered.

- Keep drafts in memory through routes and reconnects to the same authority. Call `DraftBook::clear` when the selected Core/account authority changes. Never persist them by default.
- Return `SendOutcome::Accepted` only upon a valid Core receipt. Return `Rejected` only when non-acceptance is certain; otherwise return `Unconfirmed`. Settle with the exact submission and don't retry a submission automatically.
- Enter remains a textarea newline, including on desktop. Only explicit activation of Send submits.
- Approval notice state is only a read-only indicator from a current session. No decision action is exposed.
- The local tests include synthetic Core DTOs solely in test modules. There are no example conversations in the runtime.
