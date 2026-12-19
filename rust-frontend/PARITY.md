# Rust frontend capability status

Audited sources: [legacy Client release](https://github.com/lshub2010/vade-client/tree/104d9376320edc4978f942de929a5eb12d0b658f)
and [its pinned Core schema](https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/schema/rpc.json).
These rows describe this client, not the mere presence of an RPC in the schema.

| Area | Same-origin Web | Rust desktop |
| --- | --- | --- |
| Core connection | Exact secure, top-level Core origin and the existing paired browser lease. HTTP previews do not pair. | Native transport unavailable; see [requirements](NATIVE-CONNECTION.md). No imported browser or native credentials. |
| Conversation | List, create/open, plain-text transcript and stream, explicit text send, isolated drafts and an uncertain-send guard. | Workspace shell only; no simulated messages or live transport. |
| Search & organization | Core title/body search, snippets and pagination; local filter covers loaded titles. Archived and non-archived listing, and rename/pin/archive/unarchive/assign to an existing group on a verified currently writable attachment. | Unavailable without native transport. |
| Models & usage | Server catalog, effective selection, reported usage and budget are read separately. Reading never discovers upstream models. | Unavailable without native transport. |
| Activity | Authenticated task/list paging and refresh. | Unavailable without native transport. |
| Modules & capabilities | Authenticated caller-visible ui/modules projection and explicit read-only declarative pages where authorized. Only a narrow, bounded text/metric projection is rendered; no actions. | Unavailable without native transport. |
| Local settings | System/Light/Dark, persisted where local storage is available; version and license from the package. | Same preferences without borrowing the Web store. |
| Approvals | Notices only. Browser identities cannot submit approval decisions. | Requires a live authorized native approval attachment; not available currently. |

## Not enabled in this batch

- **Native connection and approvals:** require the supported native transport, platform-backed device identity and exact server-granted native attachment. The pinned protocol library alone is not a desktop client. Do not copy a previous vault, pool browser cookies or accept an untrusted origin.
- **Memory, skills and server administration:** require their separate admin-plane identity and endpoints. The ordinary browser/Core chat lease does not confer administrator access.
- **Task logs, cancellation and arbitrary tool actions:** task/log_tail and task/cancel are not wired. No generic RPC, shell, module tools or module page actions are supported.
- **Turn controls and asks:** Core declares ui/interrupt, ui/queue.cancel, turn/regenerate, message/edit_resubmit and turn/input. This client does not yet implement their authoritative turn/offer state and corresponding user actions.
- **Additional session/group writes:** session close/delete and group creation/rename/deletion and styling are not wired; archive is reversible metadata, not close or delete.
- **Model writes and discovery:** session/model.set is a separate write, and model/discover can contact a configured upstream. Neither runs from the read-only panel.
- **Attachments:** existing blob mechanisms have specific ownership, upload and credential requirements; text transport does not stand in for those grants. No implicit file/thumbnail fetching.

Verification uses isolated Rust and browser/protocol fixtures, not production pairing or user content. A stock Wasm build does not establish live Core or physical Windows interoperability.
