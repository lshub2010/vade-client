#!/usr/bin/env bash
# Linux host. Supply a verified local Vade checkout and an Android NDK (r28c tested).
# Rust owns Noise, framing, replay and rekey. Never copy a host .so into the APK.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
source_dir=${VADE_PROTOCOL_DIR:-"$root/contracts/vade/protocol"}
ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an unpacked Android NDK}
out="$root/androidApp/.noise"
work="$root/androidApp/build/noise"
[[ -f "$source_dir/core/Cargo.lock" ]] || { echo "Initialize contracts/vade or set VADE_PROTOCOL_DIR" >&2; exit 1; }
mkdir -p "$out"
# A failed rebuild must not allow a required package to reuse an old library.
: > "$out/status"
mkdir -p "$work/core" "$work/v1"
cp -r "$source_dir"/core/{Cargo.toml,Cargo.lock,src,benches} "$work/core/"
cp "$source_dir/v1/kat.json" "$work/v1/"
cd "$work/core"
# Prime all target-specific dependencies before the offline cross-build. A
# fresh CI runner may not have the Android crates used only by one target.
cargo fetch --locked --target aarch64-linux-android --target x86_64-linux-android \
  --target armv7-linux-androideabi --target i686-linux-android
cargo build --locked --features uniffi --lib --bin uniffi-bindgen
stage=$(mktemp -d "$work/stage.XXXXXXXX")
target/debug/uniffi-bindgen generate --library target/debug/libvade_protocol.so \
  --language kotlin --no-format --out-dir "$stage/kotlin"
# UniFFI 0.32.2 emits a Kotlin property named message *and* an override
# of Throwable.message. Rename only the escaped Kotlin backing field;
# wire field order, names in messages, Rust symbols and checksums stay intact.
sed -i '/^sealed class FfiException:/,/^enum class FrameType/s/`message`/`protocolMessage`/g' \
  "$stage/kotlin/uniffi/vade_protocol/vade_protocol.kt"
mkdir -p "$stage/host"
cp target/debug/libvade_protocol.so "$stage/host/"
# The CLI is needed on the build host only. Keep Cargo.lock's exact versions
# and prune the CLI-only dependencies offline in this disposable manifest.
sed -i 's/, features = \["cli"\]//g' Cargo.toml
export PATH="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
# Keep private build and dependency paths out of distributed native diagnostics.
# Cargo gives the encoded variable priority over RUSTFLAGS. Preserve either
# supplied form, then append each remapping as a single rustc argument.
sep=$'\x1f'
encoded_flags=${CARGO_ENCODED_RUSTFLAGS-}
if [[ -z "$encoded_flags" && -n "${RUSTFLAGS-}" ]]; then
  read -r -a caller_flags <<< "$RUSTFLAGS"
  for flag in "${caller_flags[@]}"; do encoded_flags+="${encoded_flags:+$sep}$flag"; done
fi
cargo_home=$(cd "${CARGO_HOME:-$HOME/.cargo}" && pwd -P)
encoded_flags+="${encoded_flags:+$sep}--remap-path-prefix=$(cd "$work" && pwd -P)=/vade-native-build"
encoded_flags+="$sep--remap-path-prefix=$cargo_home=/vade-rust-deps"
build_abi() {
  local target=$1 abi=$2 driver=$3 key=${1//-/_}
  export "CC_$key=${driver}24-clang" "AR_$key=llvm-ar"
  export "CARGO_TARGET_${key^^}_LINKER=${driver}24-clang"
  CARGO_ENCODED_RUSTFLAGS="$encoded_flags" cargo build --offline --lib --release --features uniffi --target "$target"
  mkdir -p "$stage/jniLibs/$abi"
  cp "target/$target/release/libvade_protocol.so" "$stage/jniLibs/$abi/"
}
build_abi aarch64-linux-android arm64-v8a aarch64-linux-android
build_abi x86_64-linux-android x86_64 x86_64-linux-android
build_abi armv7-linux-androideabi armeabi-v7a armv7a-linux-androideabi
build_abi i686-linux-android x86 i686-linux-android
mkdir -p "$out"
cp -r "$stage"/{kotlin,jniLibs,host} "$out/"
printf 'ready' > "$out/status"
echo "Built Vade Android Noise libraries in $out"
