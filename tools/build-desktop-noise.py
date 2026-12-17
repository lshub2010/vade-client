"""Build local JVM Noise bindings from the exact protocol submodule for the current host."""

import os
from pathlib import Path
import platform
from shutil import copyfile
import subprocess
import sys
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
PROTOCOL = Path(os.environ.get("VADE_PROTOCOL_DIR", ROOT / "contracts/vade/protocol")).resolve()
BUILD = ROOT / "composeApp/build/desktop-noise"
OUT = ROOT / "composeApp/.noise"
LIBRARY = {
    "linux": ("linux", "libvade_protocol.so"),
    "win32": ("win32", "vade_protocol.dll"),
    "darwin": ("darwin", "libvade_protocol.dylib"),
}
ARCH = {"amd64": "x86-64", "x86_64": "x86-64", "arm64": "aarch64", "aarch64": "aarch64"}


def main() -> None:
    if sys.platform not in LIBRARY or platform.machine().lower() not in ARCH:
        raise SystemExit(f"Unsupported desktop Noise host: {sys.platform}/{platform.machine()}")
    system, filename = LIBRARY[sys.platform]
    resource = f"{system}-{ARCH[platform.machine().lower()]}/{filename}"
    if not (PROTOCOL / "core/Cargo.lock").is_file():
        raise SystemExit("Missing contracts/vade/protocol; initialize the pinned submodule first.")
    # A failed or interrupted generation must not satisfy a later required build.
    OUT.mkdir(parents=True, exist_ok=True)
    marker = OUT / "host"
    marker.unlink(missing_ok=True)
    env = os.environ.copy()
    env["CARGO_TARGET_DIR"] = str(BUILD)
    cargo_home = Path(env.get("CARGO_HOME", Path.home() / ".cargo")).resolve()
    flags = env.get("CARGO_ENCODED_RUSTFLAGS", "").split("\x1f") if "CARGO_ENCODED_RUSTFLAGS" in env else env.get("RUSTFLAGS", "").split()
    flags += [f"--remap-path-prefix={PROTOCOL}=/vade-protocol",
              f"--remap-path-prefix={cargo_home}=/vade-rust-deps",
              f"--remap-path-prefix={BUILD}=/vade-build"]
    env["CARGO_ENCODED_RUSTFLAGS"] = "\x1f".join(flags)
    subprocess.run(["cargo", "build", "--locked", "--release", "--features", "uniffi",
                    "--lib", "--bin", "uniffi-bindgen"], cwd=PROTOCOL / "core", env=env, check=True)
    release = BUILD / "release"
    binary = release / ("uniffi-bindgen.exe" if sys.platform == "win32" else "uniffi-bindgen")
    with TemporaryDirectory(dir=BUILD) as temporary:
        subprocess.run([str(binary), "generate", "--library", str(release / filename),
                        "--language", "kotlin", "--no-format", "--out-dir", temporary],
                       cwd=PROTOCOL / "core", env=env, check=True)
        relative = "uniffi/vade_protocol/vade_protocol.kt"
        generated = (Path(temporary) / relative).read_text(encoding="utf-8")
        # Same UniFFI 0.32.2 backing-field collision as tools/build-android-noise.sh.
        start = generated.index("sealed class FfiException:")
        end = generated.index("enum class FrameType", start)
        generated = generated[:start] + generated[start:end].replace("`message`", "`protocolMessage`") + generated[end:]
        source = OUT / "kotlin" / relative
        source.parent.mkdir(parents=True, exist_ok=True)
        source.write_text(generated, encoding="utf-8")
    library = OUT / "jna" / Path(resource).parent / "resources" / resource
    library.parent.mkdir(parents=True, exist_ok=True)
    copyfile(release / filename, library)
    marker.write_text(resource, encoding="utf-8")
    print("Prepared desktop Noise: " + resource)


if __name__ == "__main__":
    main()
