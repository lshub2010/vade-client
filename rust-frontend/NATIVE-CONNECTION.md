# Native connectivity parity: not implemented

Audited baseline: Rust frontend `b244860d79ff9ffc0eb6ecadebfded3c970cf91b`,
the [v0.8.0-beta.1 client release](https://github.com/lshub2010/vade-client/releases/tag/v0.8.0-beta.1)
at `104d9376320edc4978f942de929a5eb12d0b658f`, and its
[exact Core pairing contract](https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/docs/PAIRING.md)
at `d182c0d120a5c829d52c3f368ac568257fce94e7`.

The previous Kotlin desktop client supported a browser-purpose chat session
and a separate flow for already authorized native devices. The latter requires
the existing local device identity, its authorized public key on Core, and the
trusted Core device public key. First-device QR enrollment was not shipped in
that release. Browser-purpose codes, cookies and management credentials are
different capabilities; none can substitute for native device identity.

The pinned Core's [Rust protocol crate](https://github.com/lshub2010/Vade/blob/d182c0d120a5c829d52c3f368ac568257fce94e7/protocol/core/Cargo.toml)
is `vade-protocol-core` v0.1.0 (`vade_protocol` library, `publish = false`).
It provides bytes-in/bytes-out protocol primitives, not a Rust desktop SDK,
network client, OS-backed device vault, first-device registration flow or
approval UI. The released desktop client builds its generated UniFFI bindings
from that same gitlink and provides the application integration in Kotlin.
Rust desktop must not start with hand-copied credentials, pooled browser
cookies, forged origins, trust-all TLS or generic RPC dispatch.

The Rust desktop settings page now states the blocker and provides static links
to the known official release and pairing guide. No field collects an address
or secret that this build cannot use. Links only open the system browser when
selected; Vade neither places credentials in URLs nor hands them to another
application. If already hosted, use the Web client from Core's actual exact
HTTPS origin. Core does not bundle or publish a universal Web login URL.

To close native connectivity parity, a maintained adapter must reuse the pinned
protocol library unchanged, implement only its documented device transport and
typed capabilities, and connect to an approved platform-backed device identity
store. Verify device identity provisioning/authorization independently (do not
imply that pre-enrolled key connectivity provides first-device enrollment).
Then use an isolated Core and matching Windows client build with OS trust
enabled: test invalid certificate/identity and failed pairing, genuine sessions
and message roundtrip after restart/reconnect, disconnect and verified server
revocation, capability denial and storage/URL/log secret redaction. Windows
packaging or successful compile alone do not prove these flows.
