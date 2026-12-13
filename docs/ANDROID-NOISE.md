# Android: pre-authorized Noise IK connections

This is an **alternative** to browser pairing, not a way to upgrade a cookie.
The current Core listen socket implements Noise IK, not initial XXpsk3
enrolment. A browser code is valid only for the existing browser route.

## Build

Use Linux x86_64, an Android SDK and JDK as for the rest of the app, Rust
stable with the four Android targets below (tested with Rust 1.100.1), and an
unpacked Android NDK (tested r28c). Use a trusted matching Vade checkout;
the tested server revision is `948dc879fbbecc75493a6284eeec919dc67cc0d6`.

```sh
export VADE_PROTOCOL_DIR="$PWD/../Vade/protocol"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
rustup target add aarch64-linux-android x86_64-linux-android armv7-linux-androideabi i686-linux-android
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
