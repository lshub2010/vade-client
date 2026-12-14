"""Packaging-checker regressions using synthetic ZIP/ELF files, not real APKs.

Run with: python3 -m unittest discover -s tools/tests -p 'test_check_android_noise_apk.py' -v
The ELF fixtures are parsed by real GNU/NDK readelf. They contain no executable
Noise implementation and passing these tests is not Android/device validation.
"""

import importlib.util
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import warnings
import zipfile


SCRIPT = Path(__file__).resolve().parents[1] / "check-android-noise-apk.py"
SPEC = importlib.util.spec_from_file_location("apk_check", SCRIPT)
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)
READELF = shutil.which("llvm-readelf") or shutil.which("readelf")


def elf_fixture(abi, symbols, needed=("libc.so", "libdl.so"), symbol_override=None):
    """Small valid ELF tables for readelf; no Android toolchain or native code."""
    elf_class, machine = CHECK.ABIS[abi]
    is64 = elf_class == 2
    ehsize, phsize, shsize, symsize, dynsize = (64, 56, 64, 24, 16) if is64 else (52, 32, 40, 16, 8)
    align = 8 if is64 else 4
    symbols = sorted(symbols)
    strings, offsets = bytearray(b"\0"), {}
    for name in list(needed) + symbols:
        offsets[name] = len(strings)
        strings.extend(name.encode() + b"\0")
    shstrings = b"\0.dynstr\0.dynsym\0.dynamic\0.text\0.shstrtab\0"
    cursor = ehsize + 2 * phsize

    def allocate(size):
        nonlocal cursor
        cursor = (cursor + align - 1) // align * align
        offset = cursor
        cursor += size
        return offset

    stroff = allocate(len(strings))
    symoff = allocate((len(symbols) + 1) * symsize)
    dynoff = allocate((len(needed) + 5) * dynsize)
    textoff = allocate(16)
    shstroff = allocate(len(shstrings))
    shoff = allocate(6 * shsize)
    data = bytearray(cursor)
    ident = b"\x7fELF" + bytes((elf_class, 1, 1)) + bytes(9)
    header = (3, machine, 1, 0, ehsize, shoff, 0, ehsize, phsize, 2, shsize, 6, 5)
    data[:ehsize] = ident + struct.pack("<HHIQQQIHHHHHH" if is64 else "<HHIIIIIHHHHHH", *header)

    def phdr(kind, offset, size, flags):
        if is64:
            return struct.pack("<IIQQQQQQ", kind, flags, offset, offset, offset, size, size, align)
        return struct.pack("<IIIIIIII", kind, offset, offset, offset, size, size, flags, align)

    data[ehsize:ehsize + phsize] = phdr(1, 0, len(data), 5)
    data[ehsize + phsize:ehsize + 2 * phsize] = phdr(2, dynoff, (len(needed) + 5) * dynsize, 4)
    data[stroff:stroff + len(strings)] = strings
    data[shstroff:shstroff + len(shstrings)] = shstrings
    for index, name in enumerate(symbols, 1):
        info, visibility, section = (symbol_override or {}).get(name, (0x12, 0, 4))
        if is64:
            entry = struct.pack("<IBBHQQ", offsets[name], info, visibility, section, textoff, 1)
        else:
            entry = struct.pack("<IIIBBH", offsets[name], textoff, 1, info, visibility, section)
        data[symoff + index * symsize:symoff + (index + 1) * symsize] = entry
    dynamic = [(1, offsets[name]) for name in needed] + [
        (5, stroff), (10, len(strings)), (6, symoff), (11, symsize), (0, 0),
    ]
    for index, entry in enumerate(dynamic):
        data[dynoff + index * dynsize:dynoff + (index + 1) * dynsize] = struct.pack("<qQ" if is64 else "<iI", *entry)
    sections = [
        (".dynstr", 3, 2, stroff, len(strings), 0, 0, 1, 0),
        (".dynsym", 11, 2, symoff, (len(symbols) + 1) * symsize, 1, 1, align, symsize),
        (".dynamic", 6, 3, dynoff, len(dynamic) * dynsize, 1, 0, align, dynsize),
        (".text", 1, 6, textoff, 16, 0, 0, align, 0),
        (".shstrtab", 3, 0, shstroff, len(shstrings), 0, 0, 1, 0),
    ]
    for index, (name, kind, flags, offset, size, link, info, alignment, entsize) in enumerate(sections, 1):
        entry = (shstrings.index(name.encode()), kind, flags, offset if flags else 0,
                 offset, size, link, info, alignment, entsize)
        data[shoff + index * shsize:shoff + (index + 1) * shsize] = struct.pack("<IIQQQQIIQQ" if is64 else "<IIIIIIIIII", *entry)
    return bytes(data)


class ApkFixture:
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.apk = Path(self.temp.name) / "fixture.apk"
        self.entries = {"AndroidManifest.xml": b"synthetic-manifest", "classes.dex": b"synthetic-dex"}

    def noise_entries(self):
        for abi in CHECK.ABIS:
            self.entries[f"lib/{abi}/libvade_protocol.so"] = elf_fixture(abi, CHECK.PROTOCOL_SYMBOLS)
            self.entries[f"lib/{abi}/libjnidispatch.so"] = elf_fixture(abi, CHECK.JNA_SYMBOLS)

    def write_apk(self):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for member, data in self.entries.items():
                archive.writestr(member, data)

    def verify(self, mode="noise", tool=READELF):
        self.write_apk()
        return CHECK.check_apk(self.apk, mode, tool)


class ApkCheckTests(ApkFixture, unittest.TestCase):
    def test_compat_requires_no_readelf(self):
        self.assertEqual([], self.verify("compat", "/not/a/readelf"))

    def test_compat_rejects_protocol_or_jna_even_outside_lib(self):
        for member in ("lib/x86/libvade_protocol.so", "assets/host/libvade_protocol.so", "lib/x86_64/libjnidispatch.so"):
            with self.subTest(member=member):
                self.entries[member] = b"accidentally packaged"
                with self.assertRaisesRegex(CHECK.CheckError, "Compatible APK contains"):
                    self.verify("compat")
                del self.entries[member]

    def test_duplicate_zip_entry_fails(self):
        self.write_apk()
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.apk, "a") as archive:
                archive.writestr("classes.dex", b"duplicate")
        with self.assertRaisesRegex(CHECK.CheckError, "Duplicate ZIP"):
            CHECK.check_apk(self.apk, "compat")

    def test_corrupt_crc_fails(self):
        self.write_apk()
        self.apk.write_bytes(self.apk.read_bytes().replace(b"synthetic-dex", b"corrupted-dex", 1))
        with self.assertRaisesRegex(CHECK.CheckError, "CRC"):
            CHECK.check_apk(self.apk, "compat")

    def test_missing_or_empty_apk_members_fail(self):
        for member in ("AndroidManifest.xml", "classes.dex"):
            original = self.entries.pop(member)
            with self.subTest(member=member, state="missing"), self.assertRaisesRegex(CHECK.CheckError, "missing nonempty"):
                self.verify("compat")
            self.entries[member] = b""
            with self.subTest(member=member, state="empty"), self.assertRaisesRegex(CHECK.CheckError, "missing nonempty"):
                self.verify("compat")
            self.entries[member] = original

    def test_non_zip_cli_fails_without_pass_message(self):
        self.apk.write_bytes(b"not a ZIP archive")
        result = subprocess.run([sys.executable, str(SCRIPT), "--mode", "noise", str(self.apk)], capture_output=True, text=True)
        self.assertEqual(1, result.returncode)
        self.assertNotIn("PASS", result.stdout)
        self.assertIn("FAIL", result.stderr)

    def test_each_of_the_eight_libraries_is_required(self):
        self.noise_entries()
        for member in list(self.entries):
            if not member.startswith("lib/"):
                continue
            original = self.entries.pop(member)
            with self.subTest(member=member), self.assertRaisesRegex(CHECK.CheckError, "Incomplete Noise APK"):
                self.verify()
            self.entries[member] = original

    def test_unexpected_abi_or_host_copy_fails(self):
        self.noise_entries()
        for member in ("lib/riscv64/libvade_protocol.so", "assets/host/libvade_protocol.so"):
            self.entries[member] = self.entries["lib/arm64-v8a/libvade_protocol.so"]
            with self.subTest(member=member), self.assertRaisesRegex(CHECK.CheckError, "unexpected="):
                self.verify()
            del self.entries[member]


@unittest.skipUnless(READELF, "GNU/NDK readelf required for synthetic ELF integration tests")
class ElfCheckTests(ApkFixture, unittest.TestCase):
    def setUp(self):
        super().setUp()
        self.noise_entries()
        self.member = "lib/arm64-v8a/libvade_protocol.so"

    def test_complete_four_abi_cli(self):
        inventory = self.verify()
        self.assertEqual(8, len(inventory))
        self.assertEqual({32, 64}, {item["elf_bits"] for item in inventory})
        result = subprocess.run([sys.executable, str(SCRIPT), "--mode", "noise", str(self.apk), "--readelf", READELF], capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(8, result.stdout.count("exports="))
        self.assertIn("sha256=" + CHECK.sha256_file(self.apk), result.stdout)

    def test_invalid_elf_headers_fail(self):
        original = self.entries[self.member]
        cases = [b"", b"not an ELF", original[:40]]
        for offset, replacement in ((4, b"\x01"), (5, b"\x02"), (16, struct.pack("<H", 2)), (18, struct.pack("<H", 62))):
            data = bytearray(original)
            data[offset:offset + len(replacement)] = replacement
            cases.append(bytes(data))
        for index, data in enumerate(cases):
            self.entries[self.member] = data
            with self.subTest(case=index), self.assertRaisesRegex(CHECK.CheckError, "ELF|ET_DYN"):
                self.verify()

    def test_missing_noise_entry_or_checksum_fails(self):
        for symbol in ("ffi_vade_protocol_uniffi_contract_version", "uniffi_vade_protocol_fn_constructor_ffiidentity_generate", "uniffi_vade_protocol_checksum_method_ffitransport_open_frame", "uniffi_vade_protocol_checksum_method_ffitransport_recv_generation"):
            self.entries[self.member] = elf_fixture("arm64-v8a", CHECK.PROTOCOL_SYMBOLS - {symbol})
            with self.subTest(symbol=symbol), self.assertRaisesRegex(CHECK.CheckError, "missing defined dynamic exports"):
                self.verify()

    def test_undefined_or_hidden_symbols_are_not_exports(self):
        symbol = "uniffi_vade_protocol_fn_method_ffitransport_seal_frame"
        for override in ((0x12, 0, 0), (0x12, 2, 4)):
            self.entries[self.member] = elf_fixture("arm64-v8a", CHECK.PROTOCOL_SYMBOLS, symbol_override={symbol: override})
            with self.subTest(override=override), self.assertRaisesRegex(CHECK.CheckError, "missing defined dynamic exports"):
                self.verify()

    def test_missing_jna_bridge_fails(self):
        self.entries["lib/arm64-v8a/libjnidispatch.so"] = elf_fixture("arm64-v8a", CHECK.JNA_SYMBOLS - {"JNI_OnLoad"})
        with self.assertRaisesRegex(CHECK.CheckError, "JNI_OnLoad"):
            self.verify()

    def test_x86_64_host_library_with_matching_architecture_fails(self):
        self.entries["lib/x86_64/libvade_protocol.so"] = elf_fixture("x86_64", CHECK.PROTOCOL_SYMBOLS, needed=("libc.so.6", "libgcc_s.so.1"))
        with self.assertRaisesRegex(CHECK.CheckError, "expected Android system dependencies"):
            self.verify()

    def test_unknown_or_missing_dynamic_dependencies_fail(self):
        for needed in (("libc.so", "libsurprise.so"), ("libdl.so",), ()):
            self.entries[self.member] = elf_fixture("arm64-v8a", CHECK.PROTOCOL_SYMBOLS, needed=needed)
            with self.subTest(needed=needed), self.assertRaisesRegex(CHECK.CheckError, "expected Android system dependencies"):
                self.verify()

    def test_unavailable_readelf_fails_closed(self):
        with self.assertRaisesRegex(CHECK.CheckError, "readelf could not inspect"):
            self.verify(tool="/not/a/readelf")

    def test_readelf_error_or_warning_fails_closed(self):
        for code, stderr in ((1, "error: invalid ELF"), (0, "warning: broken dynamic section")):
            with self.subTest(code=code), mock.patch.object(CHECK.subprocess, "run", return_value=subprocess.CompletedProcess([], code, "", stderr)):
                with self.assertRaisesRegex(CHECK.CheckError, "readelf rejected"):
                    self.verify()


if __name__ == "__main__":
    unittest.main()
