# Rust frontend capability status

Audited sources: [legacy Client release](https://github.com/lshub2010/vade-client/tree/104d9376320edc4978f942de929a5eb12d0b658f)
and [its pinned Core schema](https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/schema/rpc.json).
These rows describe this client, not the mere presence of an RPC in the schema.

| Area | Same-origin Web | Rust desktop |
| --- | --- | --- |
| Core connection | Exact secure, top-level Core origin and the existing paired browser lease. HTTP previews do not pair. | Native transport unavailable; see [requirements](NATIVE-CONNECTION.md). No imported browser or native credentials. |
| Conversation | List, create/open, transcript with passive file/image history labels, plain-text stream, explicit text send, isolated drafts and an uncertain-send guard. Explicit Stop only when Core reports the exact running turn on the current verified writable attachment; an acknowledgement does not claim the turn has ended. Read the attached queue and cancel an individual pending turn only on a verified writable attachment; a queued cancel never falls back to Stop. Explicitly end an idle writable session after a separate confirmation; search and history remain available and sending stays disabled after verified closure. | Workspace shell only; no simulated messages or live transport. |
| Search & organization | Core title/body search, snippets and pagination; local filter covers loaded titles. Archived and non-archived listing, and rename/pin/archive/unarchive/assign to an existing group. Group creation and renaming require the current verified writable attachment and fresh caller-visible catalog; the catalog must confirm the result. | Unavailable without native transport. |
| Models & usage | Server catalog, effective selection, reported usage and budget. Explicitly available per-session model choice and clearing the override require a verified current writable attachment and browser proof; confirmed changes apply at the next turn. | Unavailable without native transport. |
| Activity | Authenticated task/list paging, refresh, supported state and task-kind filters, and bounded structured details already visible to the caller; no raw logs. | Unavailable without native transport. |
| Modules & capabilities | Authenticated caller-visible ui/modules projection and explicit read-only declarative pages where authorized. Only a narrow, bounded text/metric projection is rendered; no actions. | Unavailable without native transport. |
| Memory & Skills | Optional explicit official browser handoff to an operator-configured HTTPS admin origin on a distinct hostname. Never uses the chat pairing credential or reads admin records. | Use the independent official administration browser; no native sign-in in this preview. |
| Local settings | System/Light/Dark, persisted where local storage is available; version and license from the package. | Same preferences without borrowing the Web store. |
| Approvals | Current attachment only: pending notices, locally elapsed with outcome unknown, and the number of matching end notifications received. No full history, tool arguments or decision action. Browser identities cannot submit approval decisions. | Requires a live authorized native approval attachment; not available currently. |

## Not enabled in this batch

- **Native connection and approvals:** require the supported native transport, platform-backed device identity and exact server-granted native attachment. The pinned protocol library alone is not a desktop client. Do not copy a previous vault, pool browser cookies or accept an untrusted origin.
- **In-app memory, skills and server administration:** require separate admin-plane identity and endpoints. The ordinary browser/Core chat lease does not confer administrator access; the optional Web handoff leaves all administration in the official browser.
- **Task logs, cancellation and arbitrary tool actions:** task/log_tail and task/cancel are not wired. No generic RPC, shell, module tools or module page actions are supported.
- **Additional turn controls and asks:** turn/regenerate, message/edit_resubmit and turn/input are not wired. Explicit Stop never substitutes for an approval decision or an input response.
- **Additional session/group writes:** hard session deletion, group deletion and styling are not wired; reversible archive, permanent close and hard delete are different operations.
- **Global model settings and discovery:** session/model.set only affects the explicitly selected session and never runs from a read-only attachment. No global model change, provider credentials, or model/discover upstream calls.
- **Attachment upload and send:** unavailable until Core can bind the final write to the exact live attachment. No fallback to immediate file submission. Already-authorized transcript history shows attachment name, category and size. A browser user may separately prepare and save a retained JPEG/PNG/WebP (maximum 5 MiB) from an exact currently authorized history row; Core independently requires the current browser owner, and the client verifies the receipt and the snapshot digest. Nothing reads on open. No preview/thumbnail, generic file download, or persisted bytes.

Verification uses isolated Rust and browser/protocol fixtures, not production pairing or user content. A stock Wasm build does not establish live Core or physical Windows interoperability.
