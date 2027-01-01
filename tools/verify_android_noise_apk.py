"""Fail closed if packaging dropped or misrouted a Noise or JNA native library."""

import argparse
from collections import Counter
from pathlib import Path
from zipfile import BadZipFile, ZipFile

# ELF class and e_machine for Android's four supported little-endian ABIs.
ABIS = {
    "arm64-v8a": (2, 183),
    "armeabi-v7a": (1, 40),
    "x86_64": (2, 62),
    "x86": (1, 3),
}
LIBRARIES = ("libvade_protocol.so", "libjnidispatch.so")


def verify(apk: Path) -> None:
    with ZipFile(apk) as package:
        entries = Counter(package.namelist())
        for abi, (elf_class, machine) in ABIS.items():
            for library in LIBRARIES:
                name = f"lib/{abi}/{library}"
                if entries[name] != 1:
                    raise ValueError(f"expected exactly one {name}, found {entries[name]}")
                with package.open(name) as stream:
                    header = stream.read(64)
                if (
                    len(header) < (64 if elf_class == 2 else 52)
                    or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1))
                    or int.from_bytes(header[16:18], "little") != 3  # ET_DYN
                    or int.from_bytes(header[18:20], "little") != machine
                ):
                    raise ValueError(f"wrong or invalid shared library for {name}")
        bad = package.testzip()
        if bad is not None:
            raise ValueError(f"APK checksum error: {bad}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    try:
        verify(parser.parse_args().apk)
    except (BadZipFile, ValueError, OSError) as failure:
        parser.error(str(failure))
    print("Verified Noise and JNA libraries for " + ", ".join(ABIS))
