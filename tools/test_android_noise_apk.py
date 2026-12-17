"""Small synthetic ZIP/ELF fixtures; no device or private release key needed."""

import unittest
import warnings
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from verify_android_noise_apk import ABIS, LIBRARIES, verify


def header(abi):
    elf_class, machine = ABIS[abi]
    return b"\x7fELF" + bytes((elf_class, 1, 1)) + bytes(9) + bytes((3, 0, machine, 0)) + bytes(44)


class VerifyApkTest(unittest.TestCase):
    def exercise(self, *, omit=None, replace=None, duplicate=None):
        with TemporaryDirectory() as root:
            path = Path(root) / "fixture.apk"
            with ZipFile(path, "w") as package:
                for abi in ABIS:
                    for lib in LIBRARIES:
                        pair = (abi, lib)
                        name = f"lib/{abi}/{lib}"
                        if pair != omit:
                            package.writestr(name, (replace or {}).get(pair, header(abi)))
                        if pair == duplicate:
                            with warnings.catch_warnings():
                                warnings.simplefilter("ignore", UserWarning)
                                package.writestr(name, header(abi))
            verify(path)

    def test_complete(self):
        self.exercise()

    def test_missing_library(self):
        for abi in ABIS:
            for lib in LIBRARIES:
                with self.subTest(abi=abi, lib=lib), self.assertRaisesRegex(ValueError, "found 0"):
                    self.exercise(omit=(abi, lib))

    def test_misplaced_library(self):
        for content in (b"", b"not a .so", header("x86_64"), header("armeabi-v7a")):
            with self.subTest(content=content), self.assertRaisesRegex(ValueError, "wrong or invalid"):
                self.exercise(replace={("arm64-v8a", "libvade_protocol.so"): content})

    def test_duplicate_library(self):
        with self.assertRaisesRegex(ValueError, "found 2"):
            self.exercise(duplicate=("x86", "libjnidispatch.so"))
