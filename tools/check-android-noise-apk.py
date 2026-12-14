#!/usr/bin/env python3
"""Check APK contents for the Noise or browser-compatible Android build.

This is a packaging gate, not a device test. It does not execute Android code or
verify the APK signature (use apksigner separately). Only Python's standard
library and GNU readelf / NDK llvm-readelf are needed.
"""

import argparse
from collections import Counter
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile


# ABI -> (ELF class, e_machine). Both generated Rust and JNA must match.
ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
LIBRARIES = ("libvade_protocol.so", "libjnidispatch.so")
ANDROID_DEPENDENCIES = {"libc.so", "libdl.so", "libm.so", "liblog.so"}

# UniFFI API checked against Core PR #46 at 88b1812ae8f8ecdc4a70e1a65b413f0fc67bbf4d
# (protocol/core/python/vade_protocol.py), with UniFFI 0.32.2. Generated Kotlin
# bindings check all API checksums at startup, including methods not called by
# NativeBackend.kt; their fn and checksum exports must both be present.
PROTOCOL_API = (
    "func_protocol_version",
    "func_version",
    "constructor_ffiidentity_generate",
    "constructor_ffiidentity_from_secret_hex",
    "method_ffiidentity_fingerprint_hex",
    "method_ffiidentity_public_key_hex",
    "method_ffiidentity_to_secret_hex",
    "constructor_ffihandshake_new",
    "method_ffihandshake_handshake_hash",
    "method_ffihandshake_write",
    "method_ffihandshake_read",
    "method_ffihandshake_is_finished",
    "method_ffihandshake_remote_static",
    "method_ffihandshake_into_transport",
    "method_ffitransport_open_frame",
    "method_ffitransport_seal_frame",
    "method_ffitransport_begin_rekey",
    "method_ffitransport_handshake_hash",
    "method_ffitransport_recv_generation",
    "method_ffitransport_send_generation",
)
PROTOCOL_SYMBOLS = {
    "ffi_vade_protocol_uniffi_contract_version",
    *(f"ffi_vade_protocol_rustbuffer_{op}" for op in ("alloc", "from_bytes", "free", "reserve")),
    *(f"uniffi_vade_protocol_{kind}_{api}" for api in PROTOCOL_API for kind in ("fn", "checksum")),
    *(f"uniffi_vade_protocol_fn_{op}_{obj}"
      for op in ("clone", "free") for obj in ("ffiidentity", "ffihandshake", "ffitransport")),
}
# https://github.com/java-native-access/jna/blob/5.18.1/native/dispatch.c
# The JNI bridge and dynamic library lookup path.
JNA_SYMBOLS = {
    "JNI_OnLoad",
    "Java_com_sun_jna_Native_initIDs",
    "Java_com_sun_jna_Native_open",
    "Java_com_sun_jna_Native_findSymbol",
}


class CheckError(ValueError):
    pass


def check_elf_header(data, abi, member):
    elf_class, machine = ABIS[abi]
    size = 64 if elf_class == 2 else 52
    if len(data) < size or data[:4] != b"\x7fELF":
        raise CheckError(f"{member}: empty, truncated or non-ELF library")
    if data[4:7] != bytes((elf_class, 1, 1)):
        raise CheckError(f"{member}: expected ELF{elf_class * 32}, little endian, version 1")
    e_type, e_machine, e_version = struct.unpack_from("<HHI", data, 16)
    e_ehsize = struct.unpack_from("<H", data, 52 if elf_class == 2 else 40)[0]
    if (e_type, e_machine, e_version, e_ehsize) != (3, machine, 1, size):
        raise CheckError(f"{member}: expected ET_DYN / machine {machine} / valid ELF header")


def inspect_dynamic_library(tool, path, member):
    try:
        result = subprocess.run(
            [tool, "--dynamic", "--dyn-syms", "--wide", str(path)],
            capture_output=True, text=True, timeout=30, check=False,
            env={**os.environ, "LC_ALL": "C"},
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise CheckError(f"{member}: readelf could not inspect the library: {error}") from error
    if result.returncode or result.stderr.strip():
        raise CheckError(f"{member}: readelf rejected the library: {result.stderr.strip()}")
    needed = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", result.stdout))
    if "libc.so" not in needed or not needed <= ANDROID_DEPENDENCIES:
        raise CheckError(
            f"{member}: expected Android system dependencies, got {sorted(needed)}; "
            "a host .so or unreviewed dependency must not enter the APK"
        )
    exports = set()
    for line in result.stdout.splitlines():
        fields = line.split()
        # GNU and LLVM readelf: Num Value Size Type Bind Vis Ndx Name.
        if (len(fields) >= 8 and fields[0].rstrip(":").isdigit()
                and fields[3] == "FUNC" and fields[4] in ("GLOBAL", "WEAK")
                and fields[5] in ("DEFAULT", "PROTECTED") and fields[6] != "UND"):
            exports.add(fields[7].split("@", 1)[0])
    required = PROTOCOL_SYMBOLS if path.name == LIBRARIES[0] else JNA_SYMBOLS
    missing = required - exports
    if missing:
        raise CheckError(f"{member}: missing defined dynamic exports: {', '.join(sorted(missing))}")
    return sorted(needed), len(required)


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def check_apk(apk, mode, readelf=None):
    """Return verified library inventory; raise on an incomplete/mixed APK."""
    if mode not in ("noise", "compat"):
        raise CheckError(f"Unknown mode: {mode}")
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        duplicates = sorted(name for name, count in Counter(names).items() if count > 1)
        if duplicates:
            raise CheckError(f"Duplicate ZIP entries: {', '.join(duplicates)}")
        corrupted = archive.testzip()
        if corrupted:
            raise CheckError(f"ZIP CRC check failed: {corrupted}")
        for member in ("AndroidManifest.xml", "classes.dex"):
            if member not in names or archive.getinfo(member).file_size == 0:
                raise CheckError(f"APK is missing nonempty {member}")
        native = {name for name in names if PurePosixPath(name).name in LIBRARIES}
        if mode == "compat":
            if native:
                raise CheckError(f"Compatible APK contains Noise/JNA libraries: {', '.join(sorted(native))}")
            return []
        expected = {f"lib/{abi}/{library}" for abi in ABIS for library in LIBRARIES}
        if native != expected:
            raise CheckError(
                f"Incomplete Noise APK: missing={sorted(expected - native)}, "
                f"unexpected={sorted(native - expected)}"
            )
        tool = readelf or shutil.which("llvm-readelf") or shutil.which("readelf")
        if not tool:
            raise CheckError("readelf not found; pass --readelf $ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf")
        inventory = []
        with tempfile.TemporaryDirectory(prefix="vade-apk-check-") as directory:
            for abi in ABIS:
                for library in LIBRARIES:
                    member = f"lib/{abi}/{library}"
                    data = archive.read(member)
                    check_elf_header(data, abi, member)
                    # Write only known basenames, never extract untrusted ZIP paths.
                    path = Path(directory) / library
                    path.write_bytes(data)
                    needed, symbols = inspect_dynamic_library(tool, path, member)
                    inventory.append({
                        "member": member, "size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                        "elf_bits": ABIS[abi][0] * 32, "needed": needed, "required_exports": symbols,
                    })
        return inventory


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("noise", "compat"), required=True)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--readelf", help="NDK llvm-readelf or GNU readelf executable")
    args = parser.parse_args(argv)
    try:
        inventory = check_apk(args.apk, args.mode, args.readelf)
        digest = sha256_file(args.apk)
    except (CheckError, OSError, zipfile.BadZipFile, RuntimeError, NotImplementedError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 1
    for item in inventory:
        print(f"{item['member']}: bytes={item['size']} ELF{item['elf_bits']} "
              f"needed={','.join(item['needed'])} exports={item['required_exports']} "
              f"sha256={item['sha256']}")
    print(f"PASS: APK contents mode={args.mode} sha256={digest} file={args.apk}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
