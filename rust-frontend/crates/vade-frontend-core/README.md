# Vade frontend core boundary (Rust)

This is a new Rust crate, independent of Dioxus, Compose, JVM companions, .NET, or Electron.
It exports a narrow typed client interface and a display projection. Keep errors, link state,
session lists and empty conversations separate: an unavailable transport never returns a fake list.
Streaming rows from another session, stale attach results and non-text delta kinds are not shown.

## Web

Enable the web feature for wasm32-unknown-unknown and instantiate BrowserClient. Deploy the shared
Web bundle on the exact trusted **top-level HTTPS data origin** of the pinned Vade Core, as required
by the [current Vade client contract](https://github.com/lshub2010/vade-client/blob/104d9376320edc4978f942de929a5eb12d0b658f/README.md#2-point-the-client-at-the-core).
Separate preview hosts, HTTP, file URLs and the admin site are not paired destinations. The
adapter checks the existing /healthz before sending the explicitly provided one-time browser code
to /ui/session. No Origin override, CORS modifications, manually constructed session cookie,
code in an address bar, body token opt-in, or credential persistence. The browser manages its
HttpOnly cookie. Only the same in-page CSRF proof is retained and rechecked; a different tab's
replacement is never adopted or revoked. WebSocket OPEN does not count as authenticated:
a correctly framed session/list response is required before reporting connected.

Supported operations include paginated list, explicit create/open, typed transcript, streamed text,
and explicit text submission with an idempotency key. A named attachment needs an exact live
text_outbox_v1 write grant on that same socket before sending. After creation, explicitly open the
new named session before sending. Disconnect, Core rejection, protocol errors, and uncertain
writes never trigger an automatic resend. Check session history before supplying a new identifier
for an outcome-unknown operation. An existing same-page validated browser lease can reconnect
without replaying writes; page reload still requires explicit pairing. The adapter projects
pending approval deadlines only, does not export tool arguments and cannot decide an approval.
Attachment upload, model controls, remote command execution and other mutations are not present.

## Desktop gate

UnavailableClient::desktop() is deliberate. The pinned primary
[Vade Rust protocol package](https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/protocol/core/src/lib.rs)
has published wire/handshake building blocks, not a ready end-user Rust desktop UI account vault,
device enrollment UI, TLS WebSocket lifecycle, and typed audited native approval stack. The JVM
companion from older work depends on the previous Compose application and is not used. A new
desktop transport needs a separately authorized device identity design and genuine integration
verification. Do not substitute Browser credentials, legacy local grants, untrusted TLS, or demo
responses; display native connection unavailable. No approval-decision control is enabled.

## Offline acceptance

    cargo test --offline --all-features
    cargo check --offline --features web --target wasm32-unknown-unknown

Unit cases use synthetic wire fixtures, without a live server, keys, browser profile, or user data.
Wasm Rust compilation does not verify browser cookies, HTTPS deployment, or Core interoperability.
A real test needs an isolated authorized matching Core and its own trusted HTTPS origin, browser
pairing code, test sessions, and environment. The user should not share a personal pairing code
or allow an automated run to connect to their existing profile.
