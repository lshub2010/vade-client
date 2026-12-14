# Android: pre-authorized Noise IK connections

This is an **alternative** to browser pairing, not a way to upgrade a cookie.
The current Core listen socket implements Noise IK, not initial XXpsk3
enrolment. A browser code is valid only for the existing browser route.

## Build

Use Linux x86_64, an Android SDK and JDK as for the rest of the app, Rust
stable with the four Android targets below (tested with Rust 1.100.1), and an
unpacked Android NDK (tested r28c). Use a trusted matching Vade checkout.
The previously documented live test used server revision
`948dc879fbbecc75493a6284eeec919dc67cc0d6`. The CI gate now pins Core PR #46
at `88b1812ae8f8ecdc4a70e1a65b413f0fc67bbf4d`; these revisions have the same
`protocol/` tree (`595a4f3a2ebf6d77cb620ac10ba68d0ab5d7e950`), but the newer
server must pass its own live test. This pin is not a claim of test success.

```sh
export VADE_PROTOCOL_DIR="$PWD/../Vade/protocol"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
rustup target add aarch64-linux-android x86_64-linux-android armv7-linux-androideabi i686-linux-android
# The Android compilation is offline; a clean Cargo cache needs every target's deps.
cargo fetch --locked --manifest-path "$VADE_PROTOCOL_DIR/core/Cargo.toml"
tools/build-android-noise.sh
gradle :androidApp:testDebugUnitTest :androidApp:assembleDebug -PrequireNoise=true
```

The script copies protocol sources + lockfile to an isolated build directory.
It runs the upstream UniFFI 0.32.2 generator, disambiguates one Kotlin error
property that collides with Throwable.message, and cross-builds the unmodified
Rust implementation without its host-only CLI. No server source is modified.
The APK uses JNA 5.18.1 and release libraries for arm64-v8a, armeabi-v7a, x86
and x86_64. Release Rust diagnostic paths are mapped to stable virtual prefixes
so per-machine build and Cargo cache paths are not packaged. Only JVM tests use
the host library. Generated bindings and native
libraries under `androidApp/.noise/` are not checked in. Re-run the script
when changing protocol revisions. A clean checkout without those artifacts
builds the original browser-only transport; `-PrequireNoise=true` makes missing
artifacts a build error instead.

For an isolated live-server JVM test set these two variables before invoking
Gradle. Without them only the live-server test is skipped. Use the server's
own test environment with Python dependencies and its generated Python binding
installed. The fixture binds only to loopback, uses a temporary data directory,
a mock LLM and fresh test keys. It does not modify your running Core's trust
list or send messages to a model provider.

```sh
export VADE_TEST_PYTHON=/absolute/path/to/test-venv/bin/python
export VADE_TEST_ROOT="$(cd ../Vade && pwd)"
gradle :androidApp:testDebugUnitTest --tests '*DeviceNoiseTest' -PrequireNoise=true
```

## CI gates

`.github/workflows/ci.yml` retains the existing `android` job as an independent
browser compatibility check and adds `android-noise`. Both jobs are required
for a complete Android CI result; neither uses `continue-on-error` or depends
on the other job succeeding. The existing `android` check name is preserved.
Repository branch rules must include the new `android-noise` check if merges
are to require it; editing the workflow does not change those rules.

| Job | Required evidence | APK artifact |
| --- | --- | --- |
| `android` | No `.noise` directory; `requireNoise=true` must fail with the specific missing-artifact error; compatibility unit tests actually execute; APK contains no protocol/JNA native libraries | `vade-android-compat-debug-apk` |
| `android-noise` | Pinned Core, host and four Android libraries; `requireNoise=true`; all four `DeviceNoiseTest` methods execute with no skips; native APK passes the checks below | `vade-android-noise-debug-apk` |

The workflow pins Rust `1.100.1`, NDK `28.2.13676358`, JDK `21`, Gradle `9.6.1`,
Android platform `37.2` and build-tools `37.0.0`. It installs all four Rust
Android targets and prefetches the locked Cargo dependency graph before the
offline cross-build. Kotlin, Python and the JVM host library come from the
same copied protocol source and UniFFI generator. Core's `requirements-dev.txt`
provides the isolated live fixture's dependencies. The desktop real-Core job
uses the same top-level `VADE_CORE_REF`; the contracts submodule is unchanged.

The native job sets `VADE_TEST_ROOT` and `VADE_TEST_PYTHON`, clears old test XML,
and invokes Gradle with `--rerun-tasks --no-build-cache`. The Core checkout and
environment are external to Gradle's declared test inputs, so cached successes
are not valid live-test evidence. `tools/check-android-test-results.py` rejects
missing/empty reports, duplicate cases, failures, errors and skips. In native
mode it also requires these exact `vade.android.integration.DeviceNoiseTest`
methods:

- `wireRejectsMalformedEnvelopes`
- `pinAndBearerPolicy`
- `nativeIdentityRoundTrip`
- `realCoreAuthorizesKnownKeyAndDeniesApproval`

The last method checks rejected unknown keys and incorrect pins, authorized IK,
blob token/upload/download and submit, and denial of module-key approvals.
This is a JVM test with the host native library and an isolated loopback Core;
it does not execute the Android libraries on four devices or test first-time
XXpsk3 enrolment.

### APK integrity checks

```sh
python3 tools/check-android-test-results.py --mode noise androidApp/build/test-results/testDebugUnitTest
python3 tools/check-android-noise-apk.py --mode noise androidApp/build/outputs/apk/debug/androidApp-debug.apk \
  --readelf "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

The APK checker requires a readable ZIP with valid CRCs, no duplicate entries,
and nonempty manifest and DEX entries. Native mode requires both
`libvade_protocol.so` and `libjnidispatch.so` under each of `arm64-v8a`,
`armeabi-v7a`, `x86` and `x86_64`. It checks ELF shared-object type, bitness,
machine, required dynamic exports and dependencies; a Linux host library or
an unexpected copy outside the ABI paths is rejected. Each library and the APK
get a SHA-256 in the report. The workflow separately verifies APK signatures.
For a freshly built browser variant, use `--mode compat` for both checkers.
The native Gradle branch explicitly filters to these four ABIs: JNA 5.18.1's
AAR also contains `armeabi`, `mips` and `mips64`, which have no matching Vade
protocol library and must not be advertised by this APK.

JUnit XML, HTML reports, version provenance and integrity output are uploaded
as `vade-android-compat-reports` / `vade-android-noise-reports`, including on
failed jobs when reports exist. Only successful jobs upload APKs. These are
debug CI artifacts, not release publications or evidence of physical-device
acceptance. APK checks cannot prove runtime loading, Android Keystore behavior,
16 KiB page compatibility or real-device networking.

The checkers' regression suite uses synthetic ZIP/ELF and JUnit inputs:

```sh
python3 -m unittest discover -s tools/tests -p 'test_check_android_*.py' -v
```

Passing that suite validates the CI checks themselves. It does not mean Gradle,
the native build, live Core tests, a real APK or a device test has run.

## Security and usage

1. Request the device public key. The app generates one X25519 identity on
   explicit request. The 32-byte seed is wrapped using a non-exportable AES-GCM
   key in Android Keystore before being persisted in app-private storage.
   Rust needs the unwrapped seed in memory; the X25519 key itself is not
   hardware-bound. Only share the 64-hex **public** key and its SHA-256 fp8.
2. An administrator must already have authorized this device on the target
   Core. No server trust entries are created by this app. Obtain the Core
   data-plane X25519 public key via a trusted out-of-band channel. The admin
   plane's Ed25519 key, TLS certificate and fingerprints are not valid pins.
3. Enter the host, port and full 64-hex Core public key. Use system-trusted
   HTTPS; HTTP is limited to loopback and Android emulator host aliases for
   development. Blob traffic uses a bearer over HTTP(S), not the Noise WS
   tunnel. Never use a remote plaintext link for it.
4. The active connection is not replaced until the pinned peer answers IK.
   Every reconnect repeats IK; no browser or admin credential fallback.
   The key survives restarts, but this version deliberately keeps the target
   and pin in memory only. After process termination re-enter the target and
   pin. Disconnecting stops local access; revoke the public key on Core to
   withdraw authorization.

The tested Core whitelist currently names only `module_id#instance_id`.
A unique authorized key can mint `ui/blob.token` for attachment operations,
but **cannot authorize approval/decide**. Core requires a separate resolved
UI identity beginning with `ui-` and containing no `#`. The app does not
register as a module, send a claimed device id, or infer approval authority
from IK success, admin binding or possession of a blob token. A dedicated
server-side UI-device enrolment/revocation path and authenticated capability
discovery are required before enabling that action.
