# Client credentials, drafts and release checks

These checks cover the REQ-001 client boundaries, not a declaration that all
requirements or all platforms have passed. Run only against a Core you own.

## Desktop

Use JDK 21, Gradle 9.6.1, Python 3 and Rust stable. The client pins the Vade
protocol revision in its gitlink. Rebuild the bindings after changing it.

```sh
git submodule update --init --recursive contracts/vade
python3 tools/build-desktop-noise.py
gradle -PrequireDesktopNoise=true :composeApp:run
```

A clean build without the generated host library supports pairing codes only.
Release packaging requires native bindings. Build on the target OS and CPU;
the generated JNA resource is selected for that host, never an Android ABI.
On a packaged build run `python3 tools/verify_desktop_noise.py PATH_TO_APP`
and launch the packaged executable with `--verify-install` as its only argument
(`vade-ui.exe --verify-install` on Windows). This offline smoke test exercises
the *bundled* JNA/UniFFI and Ed25519 implementations and checks that the
trimmed JVM contains PBKDF2, AES-GCM and TLS 1.3 providers. It exits nonzero
on missing providers and does not need a screen, saved account or network.
It cannot replace opening a window, signing in, creating a test identity and
unlocking it after a restart.

- **Windows screen readers**: both Windows packages include the Java Access
  Bridge runtime; Vade does not enable it or change Windows settings. Validate
  both shipped packages with an already approved Bridge-capable screen reader
  on a disposable interactive Windows account. Use the matching full JDK's
  documented per-user opt-in only in that test account. With the real app
  open, navigate using the keyboard and confirm names, roles, focus changes
  and announcements in the screen reader, then restore the test setting.
  The module/DLL check, an accessibility tree alone, or `--verify-install`
  cannot prove those announcements. See [Compose desktop accessibility](https://kotlinlang.org/docs/multiplatform/compose-desktop-accessibility.html).

- **Windows animation effects** (FR-8.73): on a disposable Windows installation,
  record the exact MSI digest, Windows and bundled Java versions. Start from
  the installed shortcut without flags, once with Accessibility → Visual
  effects → Animation effects on and once off. Check streaming cursor blink,
  loading shimmer and expanding tool cards in both states. With the window
  open, toggle the OS setting in each direction, wait for the next one-second
  poll, then repeat the interactions. Confirm drafts and the session survive.
  Separately launch with `--reduce-motion` while OS animations are enabled;
  this must force reduced motion and is not evidence of OS detection. Restore
  the test setting. Record any effect that persists separately from detection.
  Linux tests, transparency settings and `--verify-install` cannot certify this.
- **Shared browser session**: one-time pairing code, not a device key. It does
  not authorize the Desktop bearer-based blob API. A browser can instead use
  same-origin cookies and CSRF for its own upload route. Do not copy credentials
  between these paths. Disconnect an existing Web login before re-pairing.
- **Desktop device** (FR-8.40–42): explicitly create an X25519 software key
  with a separate 12–256 character passphrase. Have the operator authorize
  its *public* key. Verify the Core's full X25519 public key separately. Supply
  it, not a TLS hash, admin fingerprint, secret seed or pairing code. Use
  system-trusted HTTPS for remote hosts. A successful IK probe is required
  before replacing the previous login. A new pairing does not add trust rows.
- **Drafts** (FR-8.44): browser sessions use a per-login memory store; a page
  remount within that login keeps the text, while disconnect or restart does
  not. Desktop device mode and Android can recover encrypted text drafts
  locally after the same verified peers reconnect at the same endpoint. Desktop
  uses independent random indexing and encryption keys, not its X25519 secret.
  Text saves after 500 ms of inactivity or on editor blur. Unsent files use a
  separate ordered list of display names and optional confirmed blob IDs in
  the same login or encrypted namespace. The picker does not retain local
  paths or URI grants. Reopening shows **需重新选择**: remove the entry and
  pick again. File bytes, old progress, local access and retries never resume
  from this record. A confirmed send clears its file receipts; rejection keeps
  the picks. No shared plaintext fallback or cross-device draft sync.
- **Message length** (FR-8.45): compose and edit count Unicode code points,
  not UTF-16 units. At 30,000 the counter appears. At 32,001 the controls
  explain how to split the message instead of truncating it; keyboard send,
  edit-resubmit and previously queued text cannot bypass the same ceiling.
- **Desktop administration** (FR-9.56): use a trusted HTTPS admin invitation,
  confirm certificate and Ed25519 identity, then bind a separate Ed25519
  **software** key. Do not enter the admin password as the local passphrase.
  After restart sign in again against the same verified endpoint. Local files
  use PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-GCM; refresh credentials
  live only in memory. There is no automatic override of an existing key,
  identity, or certificate pin. Keys are under `VADE_HOME`, otherwise
  `$XDG_CONFIG_HOME/vade` or `~/.config/vade`. Losing the password requires
  operator-assisted recovery, not an in-app overwrite.
- **Self-signed admin HTTPS** (FR-9.61, Android and Desktop only): use a
  trusted full C-17 invitation. Check the actual management host and port,
  Core identity fingerprint and TLS SPKI separately with the operator before
  sending the ticket. The host must be reachable and covered by a SAN; never
  edit a wildcard or server-local address into a different destination.
  With `tls=` (16 lowercase hex characters of SHA-256 over the leaf SPKI),
  discovery aborts before HTTP. A self-signed leaf must be valid for TLS
  server use, at most 3072 DER bytes, and signed with ECDSA (EC ≥256 bits)
  or PKCS#1 RSA (≥2048 bits) with SHA-256/384/512. The isolated trust store
  is restricted to that exact certificate and origin; even a reissue with
  the same key requires explicit recovery and re-enrollment. No pin means
  normal system trust only. A CA-issued leaf still requires system trust,
  including when a pin is supplied. No browser, data-plane or OS trust changes.
- **Module invitations** (C-08): sign in to the pinned native management
  endpoint first. In Desktop management or Android Profile, choose
  **邀请模块接入**, check the module's manifest ID and explicitly issue a
  short-lived pairing code after the second confirmation. Show it only to the intended module. It is visible
  only on that screen until the earlier of the returned expiry or 180 seconds;
  switching login or leaving the page forgets the display, **not** the remote
  invitation. Use **撤销本次邀请** while it is still displayed to revoke the
  unused code. Revocation does not remove a paired module. A lost acknowledgement
  is not retried automatically. This is not browser login, UI-device enrollment
  or evidence that a particular module completed its handshake.
- **Web administration** (FR-9.16): enter the separately trusted HTTPS admin
  site under Profile → 管理面. Login, skills and memory open in independent
  tabs without opener or referrer. Browser admin is read-only and does not
  authorize the data-plane tab. Do not proxy the admin API into the data
  origin, supply an admin password to that page, or relax Origin checks.

## Loopback checks

Provide absolute paths to a disposable Core test environment matching the
gitlink, with `requirements-dev.txt` installed and the Rust Python binding
available under `protocol/core/python`. The live tests **skip** without
these variables. Inspect the JUnit report, not just the Gradle exit status.

```sh
export VADE_TEST_ROOT="$PWD/contracts/vade"
export VADE_TEST_PYTHON=/absolute/path/to/test-venv/bin/python
gradle -PrequireDesktopNoise=true :core:desktopTest --tests '*DesktopAdminOwnerTest' --tests '*ModuleInvitesTest' --tests '*CoreSwitchTest' --tests '*QueuedUserTest' \
  :composeApp:desktopTest --tests '*DesktopNoiseTest' --tests '*SignedSkillRenderTest' --tests '*LiveBrowserPeerTest' --tests '*WorkspaceEntryTest' --tests '*RealDraftIsolationTest'
python3 -m unittest discover -s tools -p 'test_android_noise_apk.py'
```

The fixture uses temporary keys and a mock model on loopback. It checks an
encrypted local identity, IK pairing through the production mount, upload,
byte-for-byte download, file-part submit, encrypted draft recovery, and a
separate TLS-admin bind, manual module invitation, signed refresh, revocation,
logout and same-key login. Its test
certificate is trusted only in one child JVM. It does not reconfigure system
trust, authorize a real device, or send data to an external model.

### Local modules on the Core host

1. Use a disposable Core whose operator has approved an offline module bundle.
   Sign in with a pinned **management** device, not a data-plane pairing.
   On Android, open **我的 → Core 本机模块**. On Desktop, open
   **管理面绑定**. Select **安装模块与查看状态**. Empty catalogues and legacy
   Cores must leave manual invitations available. The separate Web management
   site shows **节点 → Core 本机模块 → 查看清单** only. It cannot install.
2. Select **安装…**, then check the Core address (not the phone or desktop),
   module and instance IDs, version, trusted source and full manifest digest.
   Treat the module as trusted Core-host code: a separate process under the
   same OS user is not a security sandbox. No path, URL or command is accepted.
   Cancel once, expire a review after 90 seconds, and change the catalogue;
   none should submit an install. Check wrapping and password input at 375 pt.
3. Start a fresh review. Only in the native prompt, enter the Core administrator
   password, not a local key passphrase. Confirm exactly once. Verify a signed
   request with the reviewed strong If-Match validator. No password or pairing
   code belongs in logs, browser state or screenshots. A 202 response means
   accepted only. Wait for **已认证连接** and verify the expected registered
   instance in the node list. This confirms authenticated registration only,
   not working credentials, filesystem scopes or command permissions. Follow
   the module's deployment instructions separately for these. Exercise a tool
   under its normal approval policy; a connection alone is not that check.
4. Disconnect and refresh. Retry only with a new explicit confirmation when
   offered. Check denied credentials, stale validators and lost responses:
   no automatic resubmission. After restart check the enabled installation
   reconnects without a manual invitation; disabled or revoked instances
   must not start. The panel never substitutes for a packaged D99 WebView.
   Run `gradle :core:desktopTest --tests '*LocalModuleDirectoryTest'` for the
   controller and mocked transport; this is not a live installation test.

### Leaving the current management session (FR-9.54)

On Android, with two different signed management devices connected, open
**我的 → 绑定管理面 → 退出本机管理登录**. Check the named Core and device,
cancel once, then return and choose **仅退出本机**. On Desktop use
**退出管理登录，保留本机密钥**. This is not **登出全部设备**, device
revocation, local identity retirement or chat unpairing.

Verify a read on the other management device still works. Restart the first
client: the old session must not return after confirmed logout. Sign in with
the original device key and administrator password; verify the device ID and
number of registrations have not changed. A lost acknowledgement is not
confirmation: check state before retrying. A failed connection before sending
can leave the original Android login active. The signed JVM account fixture
uses disposable software keys, not Android hardware or an embedded WebView.

### Administrative devices (FR-8.68, C-17)

On Desktop, open **管理设备授权** after a signed native admin login. On
Android, use the devices page. The identity shown here is the registered
management key, not a chat connection or a paired module. A separate
protection indicator explains the local chat connection, if available; a
remote device registration never proves an active chat or its transport.
The current device is identified by the authenticated owner, not by matching labels.
This Core returns a label, algorithm and usage times but no verified
platform or application version. Hardware protection is self-reported;
software keys are identified explicitly. The native list never shows an
IP address or key material.

Check the exact device ID and management site before confirming revocation.
The signed client rereads that registration before it writes, then refreshes
the directory. Revocation ends its management access and prevents reuse of
the same key. It does not remove separately paired chat sessions or modules.
Android already supports confirmed local key retirement. Desktop requires
a second authorized device for revocation of the current desktop identity:
there is no automatic replacement or deletion of the encrypted local key.
Use logout if the goal is merely to end the current management session.

With VADE_TEST_ROOT and VADE_TEST_PYTHON set, SignedDeviceRenderTest starts
two isolated Desktop owners on a local trusted HTTPS fixture. It checks the
displayed devices, cancellation without a write, a single confirmed peer
revocation, one audit entry, a normal next directory read by the retired
peer, and continued access by the first. This is not Android hardware
attestation or a claim about data-plane socket closure.

### Native memory review (FR-9.42–44)

**记忆** uses the signed native management binding, not the chat credential.
The server owns filtering: a regular list does not include the staging table,
so choose **暂存** for proposed entries. Search supports text, exact namespace,
layer, status, rolling time windows and inclusive custom UTC dates. Opaque cursors are scoped to one
query; clearing filters or writing a change discards old positions. **查看记忆容量**
is an explicit read. If full, **去整理全局记忆** opens active global entries.
It does not retire anything on its own.

Inspect the record as plain text. Source session/turn identifiers,
direct predecessor references and the server-ordered related chain are not
links. No transcript is fetched, original text edited or tool called. Only a
staged candidate may be promoted. It can be merged into a different global
record, not renamed in place. Active records require a nonblank reason for
archive. Restoring an archived row requires confirmation and can be refused
by quota or forgetting rules. Unknown and superseded rows have no actions.
The client rereads the selected record before a write; this guards against
stale UI but is not an atomic version condition on Core. Check the server
list again after an interrupted operation. Never automatically resend it.
Browser management remains separately hosted and read-only.

With the Core environment and matching SDK wheel described below:

```sh
gradle -PrequireDesktopNoise=true :core:desktopTest --tests '*MemoryInspectionTest' \
  :composeApp:desktopTest --tests '*SignedMemoryRenderTest' --rerun
```

The default live test provisions a disposable device and SDK over local
HTTPS and WSS. The C-16 module in that run is a contract fixture. To verify
an independently reviewed memory implementation, additionally set
```sh
export VADE_TEST_MEMORY_ROOT=/absolute/path/to/reviewed/Vade-module-memory
```
and repeat the same test. It must load the supplied source, not fall back to
the fixture. Use a trusted test checkout: its code runs in the SDK subprocess.
This mode uses the actual SQLite backend under a temporary directory with a
deterministic local embedding function, not a production model or database.
The test checks paging, quota, detail, distinct confirmations and private RPC
readback after promotion, archive and restore. The fixture also checks for one
audit row per change (no record text). It does not certify external
embedding/evolution services, Android UI, audit durability or cross-machine
operation. For a deployment, independently verify the write-only audit trail
and the absence of memory text in the event stream.

### Native skill review (D99)

On a signed HTTPS admin binding, open **技能 → 导入技能**. A local
SKILL.md (up to 64 KiB), pasted text or a public HTTPS address goes to
the named admin site only after **发送预检**. Never include credentials.
The client does not fetch URLs itself. Core fetches and validates the
remote document, then re-fetches and checks its digest on submission.
An address cannot include credentials, a query or fragment. On this Core
pin C-08 accepts text and URLs only; a remote ZIP is validated at Core,
but direct local ZIP upload is not available. Do not unpack it client-side.

Preview, explicit single-use submission and approval are separate actions.
The screen retires its proof on changes, timeout, exit or consumption.
A missing, expired, conflicting or ambiguous receipt is not a success.
Check the list before retrying. Updates remain separate pending rows
while the current revision can be disabled or enabled. Inspect the plain
text diff, including metadata, then confirm the selected pending revision.
A missing or possibly clipped legacy diff cannot be approved. Rejecting a
proposal requires a reason. Old C-08 only returns revision and byte counts
for history; it cannot provide an arbitrary pair of historical texts, a
hit count or a triggering turn from a failure count. The event badge
notifies without querying another origin; it never authorizes a change.

On an approved installation without a pending sibling, **回滚到 rN** restores
the selected historical file as a new revision. The page states that Core
does not expose the old body for comparison. Uninstall is a different action
from disable: type the full name, review the target and confirm separately.
It uses C-08's name-scoped operation, which moves the installation and any
same-name pending directory to the server trash. There is no in-app undo or
manual rescan API. Do not edit this skill concurrently. Native clients retire
the decision, reread the entire detail and require explicit absence of a
pending sibling before sending; Core does not offer an atomic version
condition here. An uncertain operation requires manual readback, not a retry.
Browser admin remains read-only.

The signed Core fixture uses only a temporary skill, data directory and
locally generated identity. It checks revision-zero review, independent
active and pending states and rejection of an update. The desktop render
test uses the same isolated native authorization and normal Compose
controls, not a browser cookie. These tests do not certify Android device
interaction, external downloads or Windows packaging.

### Optional module handoff (Core RFC-0023 or newer)

On an isolated checkout with a matching Core and its locally built SDK wheel,
set `VADE_TEST_SDK_WHEEL` to the **absolute** path of that trusted wheel.
Use the same root/Python variables as above and rerun
`gradle :core:desktopTest --rerun --tests '*DesktopAdminOwnerTest'`. The test
creates a second temporary TLS data listener, links the same pairing store to
the admin fixture, and hands an explicitly issued code through a private pipe
to the packaged SDK. It checks registration, heartbeat, a new IK registration
with no code, and stable key and pin bytes. No system trust, user profile,
operational keys or external model is used. The default fixture still covers
issuance/revocation only; a passing test with no wheel is **not** proof of
module enrollment.

Use the SDK at the client’s exact Core pin (RFC-0028 and the C-19 page
readers), not another wheel with the same release label. In a disposable
copy of `contracts/vade/sdk/python`, CI stamps a local test version,
builds the wheel and passes its absolute path to the suite. It neither
publishes the artifact nor edits the pinned checkout. With the same fixture
environment, run:

```sh
gradle -Pvade.excludeModulePageE2E=false :core:desktopTest --rerun --tests '*RealCoreModulePageE2ETest'
```

Each case issues a fresh instance-bound invitation, pairs an SDK module and
a distinct browser-session client, then opens a declared page over WSS.
The inline and hash-pinned reference pages bind live state; a static page
with no reader must return revision zero and an empty object. Each test
checks that rendering did not run a tool, explicitly selects the parsed Ping
action and verifies one response and one single-use marker. This exercises
the actual directory, page and tool route, not native rendering or a browser
UI click. Without the wheel these cases skip locally. The integrated CI
report requires all three to pass, as well as the native, signed admin,
session, peer and activity suites.

## Session lifecycle (RFC-0021, C-05 1.12.0 / C-06 2.1.0 proposal)

In a connected chat use the composer’s additional options (Android: More) and
explicitly confirm permanent closure. Back, detach and archive never close a
session. Closing keeps the transcript, prevents further submissions, editing,
regeneration and session-model changes, and leaves archive/unarchive independent.
A pending or running turn prevents closure. Unknown outcomes must be reloaded;
the client never substitutes a different write when a server lacks this RPC.
Only the exact attached authenticated UI may close; browser sockets also need
the same-origin CSRF proof. A Noise-authenticated legacy whitelist entry is
**not** a UI grant. The native negative case is intentional.

`LiveBrowserPeerTest` creates two independent Ktor browser-session clients
against the pinned Core. The fixture holds the model, verifies busy rejection,
then releases it, checks explicit closure on one client, live read-only state
on the peer and retained text after reattach and archive/unarchive. This JVM
test does not stand in for browser-origin cookie/CSRF or Android UI checks.

## Live user messages (AC-10, RFC-0022, C-05 1.13.0 / C-06 2.2.0 proposal)

Open the same session in two independently paired UI clients. While a model is
blocked, send a message on one. The other should see one user row **before**
the first model token, without a refresh, an attachment download, an automatic
retry or a second connection. Only the sender owns local echo and queue actions.
The stream requires a literal `queued_user_v1` acknowledgment for that sink;
`quote_v1` is independent. If a client receives a pointer, reopen the session
to read the complete content. Oversize previews are not edit/quote sources.
Missed input can cause a reconnect to return a bounded snapshot in place of
replay. Reconcile it at the given cursor; do not resubmit pending text.

`QueuedUserTest` checks negotiation, scope, fallback, preview replacement and
reconnect with a test transport. `LiveBrowserPeerTest` times the production
composer's submit to the second client’s **ChatState**, not rendered pixels.
The 500 ms UI requirement still needs a measured frame on real client devices
and representative networks, including the cross-platform combinations.

## Native node controls (AC-20, RFC-0025, C-08 1.1.0 proposal)

After signed management login, **查看节点** reads the operator's enablement
separately from transport health. Only an unambiguous module instance with a
known control state can be changed. Check **取消** before the confirmation
step, then disable a disposable instance. Verify the impact report and audit
warnings, that the next turn no longer offers its tools, and that **允许重连**
does not start any process. Restart the module separately to restore service.
An older Core without `disabled_ids` shows unknown control state, not an
enabled switch. The separate browser management site remains read-only.

For the local wheel handoff above, adding `VADE_TEST_GOVERNANCE=1` also
exercises the signed GET, PATCH and read-back against a compatible Core. The
SDK has disconnected by that point. A second native directory observes the
changes through a separate pinned SSE reader, including renewal of a short-lived
signed grant. Check the live label only while this panel is open. A reconnect,
node event or gap re-reads authoritative state without replaying an operation.
A failed stream falls back to manual refresh. The test verifies that a
re-enabled node remains offline, not that any actual operator process restarted.

## Browser acceptance on loopback (UI HTTP 1.1.0 / RFC-0027 proposal)

On Linux install Chromium, Python Playwright, Pillow and NSS `certutil`. Set
`VADE_TEST_ROOT` and `VADE_TEST_PYTHON` for the matching Core fixture as above.
Set `VADE_CHROMIUM` if using a local browser executable. No admin listener,
live model, untrusted TLS mode or regular browser profile is needed.

```sh
gradle :composeApp:wasmJsBrowserDevelopmentExecutableDistribution
python3 tools/test-web-workspace.py composeApp/build/dist/wasmJs/developmentExecutable
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable --activity
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable --draft
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable --ime
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable --models
python3 tools/test-web-session.py composeApp/build/dist/wasmJs/developmentExecutable --usage
```

The test creates a short-lived, private browser trust database, serves the
unmodified bundle and Core on one HTTPS origin, then uses the visible controls
at 1366×840. A second page replaces the same site's cookie; retiring the first
page must not send DELETE against the new session. The active page must still
choose, upload and submit a local file. The first close click must leave the
conversation open. Only the confirmation closes it, retaining both messages of
the unarchived transcript in a read-only view before logout. There is no
script-readable copy of the session token. The CSRF proof stays in the paired
page only; a reload still requires a new pairing. The client checks for a
replacement before reconnect, close, upload and logout. Core must also
validate the DELETE proof to cover a change while the request is in flight.

The separate `--activity` pass starts a disposable job and run. It opens the
parent-scoped list through the composer, verifies that a preview requires a
click and that Back returns to the parent. It exercises the 5,000-line log,
pause, resume and confirmed cancellation with one request, then reopens
the child through the global run list and checks that Back returns there
rather than to the conversation. Only method counts and synthetic markers
are retained; no model provider, worker process or external site is called.

The `--draft` pass uses the same visible editor, not an injected DOM value.
It uploads one synthetic attachment, switches sessions twice, and verifies
that the restored receipt cannot submit or fetch a blob. After removing the
receipt it repeatedly selects and replaces 40,000 characters. The offline
Core must receive exactly one submit containing only the corrected text.
In Chromium, Compose Web 1.13 can otherwise restore an old selection offset
into a shorter text node. The workaround suppresses only the browser's
duplicate edit on selected, non-composing text in the workspace backing DIV.
Keep IME, mobile keyboard and physical Android checks separate.

The `--ime` pass checks FR-8.36 with a synthetic Chromium composition sequence.
Five candidate confirmations, including late IME-marked Enter and keypad Enter,
must not submit anything. One ordinary Enter must then submit the complete
draft exactly once. This is **not** a test of a real OS Pinyin keyboard.

The `--models` pass adds one text-only builtin on this same loopback
origin; a local executor handles the turn. The inherited model must be
selectable as an explicit session override. Clearing it sends JSON null;
a concrete resolved ID in the reply is **not** an override. Each panel
refreshes the per-connection catalogue with `if_revision`. No upstream
discovery is called. The image filter must hide the text-only choice.
Before an explicit file decision a selected PNG must cause **zero** blob
requests. On confirmation, upload still uses the validated image bytes,
MIME, dimensions and original picker grant. Only the outgoing message part
is downgraded to `file`, and only a separate Send click submits it. The
JVM tests also check unknown capabilities, limits, cancellation, late
model changes and server-side rejection. These are client-side checks:
independent Core enforcement and Android picker tests remain necessary.

The `--usage` pass drives two real submits with a local model reporting 81
and 3 tokens. Core's loop, audit writer, budget notifications and accounting
reader stay in the path. An 80% warning appears before the second turn; the
client makes **no** usage query until asked. Opening the ledger, refreshing
it, dismissing the hint and reopening from session settings must show the
same 84/100 budget. The test also confirms the session closure and opens
usage from its read-only transcript. Each read is checked against the
chat, auxiliary, per-model and UTC-day totals. This tests metering with a
synthetic provider, not a real provider's billing.

## Instance-bound invitations (RFC-0028, C-08 1.3.0 proposal)

A module ID alone allows the registering instance to supply its ID. If the
operator knows the target instance, specify it as well. A per-instance receipt
must match exactly. Do not display a generic code on a mismatched response.
A pending slot is a placeholder, not a registered service. It has no switch
or tools and can be withdrawn using the original invitation only.

Set `VADE_TEST_BOUND_INSTANCE=1` together with the wheel and governance flags
to check a pending slot, real SDK registration at the specified instance,
and the subsequent control and event flow.

## Native policy changes (C-08, RFC-0026)

Use the pinned management login, not a paired chat socket. **默认模型与管理策略**
reads only the matching administrator's catalogue. A policy change needs an
explicit review and an exact strong `If-Match` tag. A stale tag reloads the
current values without replaying a write. Missing tags, older contract versions,
command-line/environment overrides and read-only mirrors cannot be edited.
The separate Web management app remains read-only.

With the SDK fixture above, enable `VADE_TEST_POLICY=1` to verify a local
catalogue update, two editors racing one recall setting, and truthful reporting
when no policy subscriber receives the change. A dispatched notification is not
an acknowledgment; less restrictive module limits can require local configuration
and a module restart. Review the extra warnings for disabling evolution, a
five-turn review interval and zero (no Core daily token cap).

## Reviewed native node operations (RFC-0029, C-08 1.4.0 proposal)

The device-signed Android and Desktop panels request both governance
capabilities. Old servers without a preview support only the previous switch.
After the listener advertises versioned previews, a failed preview or missing
capability never falls back to an unversioned write. Review the affected
scope, confirm and send one strong If-Match. A stale operation must cause a
refresh and a new decision, not a resend. Session counts can be unknown.

- Disconnect drops the current connection without revoking the key. A module
  can connect again immediately. The enable switch persists across restarts.
- A risk increase affects the same tool across this module's instances.
  Admission can only be restricted to one instance or restored to the
  module's declared mode. Both controls last for this Core run.
- Revoke targets every binding sharing **this key**, not every instance of
  this module. Verify each listed binding and known tool before confirming.
  Afterward the module needs a new pairing. Missing or oversized previews
  are not actionable; an incomplete receipt is not a reason to retry.

With the isolated wheel, governance and instance fixture above, set
`VADE_TEST_GOVERNANCE_V2=1` and run
`gradle :core:desktopTest --rerun --tests '*DesktopAdminOwnerTest' --tests '*NodeReviewTest'`.
The test controls only the disposable SDK binding it just made. Check the
signed active connection, disconnect, stored switch, risk increase, admission
restriction and final key revocation separately. This does not certify an
Android device or a live deployment.

## Tasks and independent subagent runs (FR-8.56–62)

The shared Desktop/Web **Activity** page has separate task and subagent views.
Task filters use the server states; recent history is the first 50 terminal
tasks returned by Core, not a separate local audit store. Other views follow
opaque cursors. Hiding recent rows changes only the paired workspace's
in-memory view: it does not delete tasks or log data and can be undone.
Running durations tick from the latest Core report without extra RPCs.
Only expanding a log requests a bounded tail. Cancellation
requires an explicit confirmation on a currently visible task; a lost reply
prompts a read-back, never a second write. A *cancelling* receipt is not
completion. Even *cancelled* can mean Core stopped waiting for a worker.
Leaving the page stops reads, not the task. There is no invented task retry.

An independent run is read via `subagent/list` and, only on expansion,
`subagent/get`. Only the bounded preview is shown. Runs are not tasks: no
run ID is sent to `task/cancel`. A session link opens only a currently listed
parent or child; missing, archived or inaccessible targets have an inline
fallback rather than opening an unverified target.

The optional browser `--activity` route pairs a fresh tab, submits a turn to
an offline executor, opens a bounded log, pauses and resumes with appended
output, checks one cancellation and follows an independent child's transcript
and Back. The fixture reports only counts and status, not request bodies.

The active composer’s advanced menu has a **子代理运行** entry independent
of model availability. It sends the current parent ID on every page, rejects
rows for other parents and does not change the global Activity filter. Opening
a listed child is an explicit action, blocked while a file is pending.
Back restores the parent and attempts to keep the same top-of-list pixel
offset on a stable layout; readers already at the bottom keep following.
Check actual rendering with long histories, resized windows and a delayed
snapshot as well as the pure navigation tests.

With the isolated Core environment from **Loopback checks** above:

```sh
gradle -PrequireDesktopNoise=true :core:desktopTest --rerun --tests '*VadeClientSmokeTest' \
  :composeApp:desktopTest --rerun --tests '*Activity*Test' --tests '*AppNavigationTest'
```

`LiveActivityTest` pairs, creates a session, starts a local synthetic job and
an independent run, reads the last 200 of 5,000 log lines, leaves and reopens
the task page, confirms a single cancellation, reads the terminal task and
inspects global and parent-scoped run details over actual Core routes.
`VadeClientSmokeTest` can start its own isolated local listener. Neither test
uses an external worker or proves OS notifications, rendering latency, or
that a real worker stopped. Check these separately on the target platform.

## Task alerts and local notification preferences (FR-8.61, FR-8.70)

A connected Desktop/Web workspace observes live events from the attached Core
session. A terminal task adds an **Activity** count; following the count selects
the matching task only if the latest server list contains it. This never opens
a log, responds to an approval or repeats a task. At most 50 pending IDs, 200
terminal hints and 2,048 deduplication IDs are kept in memory for that paired
workspace, not in a device-wide inbox. There is no offline replay or
cross-device deduplication guarantee. Reopening a task still uses Core.

System delivery requires explicit activation under **我的 → 通知**. Only
that gesture can request browser notification permission. The four category
settings filter generic, content-free alerts while the window lacks focus;
foreground, unsupported or denied delivery leaves in-app results and
approval cards available. No service worker, background launcher or remote
push is installed. The active OS notification is dismissed on disconnect,
replacement or exit. Desktop delivery needs an available system tray;
browser delivery needs a supported secure origin and granted permission.
Check each manually with isolated test data: allow, deny, revoke, background,
click, reconnect and logout. Do not use a headless run as proof of visible
system delivery.

## Before calling an artifact ready

1. **Android:** follow [the native build recipe](ANDROID-NOISE.md) on an
   authorized SDK. Install the verified APK on representative arm64 and x86_64
   devices. Check launch, first unlock, Android Keystore, re-pair/restart,
   composer and actual upload/download, permission denial, encrypted draft
   recovery, keyboard insets, bottom navigation and accessibility/reduced
   motion. Verify production signing separately.
2. **Desktop:** launch the installed Windows archive/MSI on a clean machine,
   not just a Gradle classpath. Check both credential modes, upload and
   cancelled picker, draft recovery with the correct and a different Core,
   management permissions, stream interruption and application restart.
3. **Web:** load the Wasm distribution in a supported browser under an owned
   HTTPS data origin. Check first-use cookie acceptance, explicit logout and
   re-pair, attachment upload with CSRF, no login inheritance, and independent
   read-only admin navigation. A static shell smoke test alone is insufficient.
