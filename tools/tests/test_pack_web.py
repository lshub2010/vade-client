"""Offline packaging tests, with real static resources and synthetic linker output."""
from itertools import combinations
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
import pack_web
from check_web_metadata import ASSETS, strict_members
from client_release import check_web_zip

WASM = b"\0asm\x01\0\0\0"
FIRST = "0" * 20 + ".wasm"
SECOND = "1" * 20 + ".wasm"


class PackWebTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.site = self.base / "productionExecutable"
        self.out = self.base / "candidate.zip"
        shutil.copytree(TOOLS.parent / "composeApp/src/wasmJsMain/resources", self.site)
        for name, body in {
            FIRST: WASM, SECOND: WASM,
            "composeApp.js": b"console.log('fixture')",
            "composeApp.js.LICENSE.txt": b"fixture notice",
        }.items():
            (self.site / name).write_bytes(body)

    def cli(self):
        return subprocess.run(
            [sys.executable, "-B", str(TOOLS / "pack_web.py"), str(self.site), str(self.out)],
            capture_output=True, text=True,
        )

    def test_cli_exact_payload_reproducible_headers(self):
        files = {name: (self.site / name).read_bytes() for name in ASSETS | {FIRST, SECOND}}
        result = self.cli()
        self.assertEqual(result.returncode, 0, result.stderr)
        check_web_zip(self.out)
        self.assertEqual(dict(strict_members(self.out.read_bytes())), files)
        with zipfile.ZipFile(self.out) as archive:
            self.assertEqual(archive.namelist(), sorted(files))
            for info in archive.infolist():
                self.assertFalse(info.is_dir() or info.extra or info.flag_bits & 8)
                self.assertEqual(info.date_time, (1980, 1, 1, 0, 0, 0))
        for name in files:
            os.utime(self.site / name, (1, 1))
        second = self.base / "second.zip"
        pack_web.pack(self.site, second)
        self.assertEqual(second.read_bytes(), self.out.read_bytes())

    def test_reject_extra_or_missing_files_not_silently_filtered(self):
        for name in ("hidden.map", ".hidden", "2" * 20 + ".wasm", "fonts/unexpected"):
            with self.subTest(name=name):
                (self.site / name).write_bytes(b"unwanted")
                with self.assertRaises(ValueError):
                    pack_web.pack(self.site, self.out)
                self.assertFalse(self.out.exists())
                (self.site / name).unlink()
        (self.site / SECOND).unlink()
        with self.assertRaises(ValueError):
            pack_web.pack(self.site, self.out)
        self.assertFalse(self.out.exists())

    def compose_resources(self):
        root = self.site / "composeResources"
        root.mkdir()
        for name in ("vade_ui.composeapp", "vade_ui.core",
                     *("top.yukonga.miuix.kmp.miuix_" + suffix
                       for suffix in ("core", "icons_symbol", "material", "squircle", "ui"))):
            (root / (name + ".generated.resources")).mkdir()
        return root

    def test_empty_gradle_namespaces_do_not_change_any_archive_byte(self):
        pack_web.pack(self.site, self.out)
        self.compose_resources()
        other = self.base / "verified.zip"
        pack_web.pack(self.site, other)
        self.assertEqual(other.read_bytes(), self.out.read_bytes())

    def test_cold_dependency_directories_are_exact_and_never_archived(self):
        # Names independently taken from the eight published kotlin_resources ZIPs.
        names = [n + ".generated.resources" for n in (
            "com.composables.icons_tabler_cmp", "com.composables.icons_tabler_filled_cmp",
            "com.composables.icons_tabler_outline_cmp", "glass.backdrop",
            "haze_root.haze", "haze_root.haze_blur", "haze_root.haze_utils", "shapes.shapes")]
        root = self.compose_resources()
        legacy = self.base / "legacy.zip"
        pack_web.pack(self.site, legacy)
        # No proper nonempty subset of those new names is an approved layout.
        for size in range(1, len(names)):
            for subset in combinations(names, size):
                with self.subTest(subset=subset):
                    for name in subset:
                        (root / name).mkdir()
                    with self.assertRaises(ValueError):
                        pack_web.check_empty_namespaces(root)
                    for name in subset:
                        (root / name).rmdir()
        for name in names:
            (root / name).mkdir()
        self.assertEqual(self.cli().returncode, 0)
        self.assertEqual(self.out.read_bytes(), legacy.read_bytes())
        self.out.unlink()
        for name in names:
            extra = root / name / ".hidden"
            extra.write_bytes(b"not an empty namespace")
            with self.assertRaises(ValueError):
                pack_web.pack(self.site, self.out)
            extra.unlink()
        (root / "vade_ui.core.generated.resources").rmdir()
        with self.assertRaises(ValueError):
            pack_web.pack(self.site, self.out)
        self.assertFalse(self.out.exists())

    def test_block_changed_namespaces_and_all_contents(self):
        root = self.compose_resources()
        child = root / "vade_ui.core.generated.resources"
        for location in (root, child):
            for name in (".hidden", "anything.txt", "data.map"):
                with self.subTest(location=location.name, name=name):
                    extra = location / name
                    extra.write_bytes(b"")
                    with self.assertRaises(ValueError):
                        pack_web.pack(self.site, self.out)
                    self.assertFalse(self.out.exists())
                    extra.unlink()
            extra = location / "other.generated.resources"
            extra.mkdir()
            with self.assertRaises(ValueError):
                pack_web.pack(self.site, self.out)
            extra.rmdir()
        child.rmdir()
        with self.assertRaises(ValueError):
            pack_web.pack(self.site, self.out)
        child.touch()
        with self.assertRaises(ValueError):
            pack_web.pack(self.site, self.out)
        self.assertFalse(self.out.exists())

    @unittest.skipIf(sys.platform == "win32", "no symlink privilege assumed")
    def test_no_linked_empty_namespaces(self):
        root = self.compose_resources()
        for folder in (root, root / "vade_ui.core.generated.resources"):
            with self.subTest(folder=folder.name):
                other = self.base / "other"
                folder.rename(other)
                folder.symlink_to(other, target_is_directory=True)
                with self.assertRaises(ValueError):
                    pack_web.pack(self.site, self.out)
                self.assertFalse(self.out.exists())
                folder.unlink()
                other.rename(folder)

    def test_no_overwrite_or_path_disclosure(self):
        self.out.write_bytes(b"preserved")
        result = self.cli()
        self.assertEqual(result.returncode, 2)
        self.assertNotIn(str(self.base), result.stderr + result.stdout)
        self.assertEqual(self.out.read_bytes(), b"preserved")

    def test_no_linked_maps_empty_notices_or_invalid_wasm(self):
        for name, value in [
            ("workspace.js", b"//# sourceMappingURL=tmp"),
            ("composeApp.js.LICENSE.txt", b""),
            ("fonts/OFL-VadeSansSC.txt", b""),
            (FIRST, b"not Wasm"),
        ]:
            with self.subTest(name=name):
                path = self.site / name
                before = path.read_bytes()
                path.write_bytes(value)
                with self.assertRaises(ValueError):
                    pack_web.pack(self.site, self.out)
                self.assertFalse(self.out.exists())
                path.write_bytes(before)

    @unittest.skipIf(sys.platform == "win32", "no symlink privilege assumed")
    def test_reject_symlink_file_root_and_subdirectory(self):
        for src in (self.site / FIRST, self.site / "fonts", self.site):
            with self.subTest(src=src):
                moved = self.base / "relocated"
                src.rename(moved)
                src.symlink_to(moved, target_is_directory=moved.is_dir())
                with self.assertRaises(ValueError):
                    pack_web.pack(self.site, self.out)
                self.assertFalse(self.out.exists())
                src.unlink()
                moved.rename(src)

    def test_budget_and_receipt_mismatch_before_write(self):
        for setting in ("WEB_MEMBER_LIMIT", "WEB_DECODED_LIMIT", "WEB_ZIP_LIMIT"):
            with patch.object(pack_web, setting, 2), self.assertRaises(ValueError):
                pack_web.pack(self.site, self.out)
            self.assertFalse(self.out.exists())
        with patch.object(pack_web, "strict_members", return_value=[]), self.assertRaises(ValueError):
            pack_web.pack(self.site, self.out)
        self.assertFalse(self.out.exists())


if __name__ == "__main__":
    unittest.main()
