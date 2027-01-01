from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_windows_archive as windows


class WindowsArchiveTest(unittest.TestCase):
    """Inert bytes stand in for an already verified Windows image. No installer execution."""

    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.app = self.root / "vade-ui"
        self.archive = self.root / "portable.zip"
        self.generated = self.root / "composeApp" / ".noise"
        self.generated.mkdir(parents=True)
        (self.generated / "host").write_text("win32-x86-64/vade_protocol.dll", encoding="utf-8")
        self.files = {key: b"test-only" for key in (
            "vade-ui.exe", "app/vade-ui.cfg", "app/client.jar", "runtime/lib/modules",
            "runtime/bin/server/jvm.dll", "runtime/legal/NOTICE", "app/.jpackage.xml",
        )}
        self.files["runtime/release"] = b'JAVA_VERSION="21"\nMODULES="java.desktop jdk.accessibility"\n'
        for name in windows.BRIDGE_DLLS:
            self.files[name] = b"MZ" + bytes(58) + b"\x40\0\0\0PE\0\0\x64\x86"
        for name, data in self.files.items():
            target = self.app / name
            target.parent.mkdir(exist_ok=True, parents=True)
            target.write_bytes(data)

    def write(self, members=None):
        with zipfile.ZipFile(self.archive, "w", zipfile.ZIP_DEFLATED) as archive:
            for name, data in (self.files.items() if members is None else members):
                archive.writestr(name, data)

    def verify(self):
        windows.verify(self.app, self.archive, self.generated)

    def test_exact_portable_files_and_optional_directory_entries(self):
        self.write()
        self.verify()
        self.write([("app/", b""), ("runtime/", b"")] + list(self.files.items()))
        self.verify()
        self.write([(n.replace("/", chr(92)), data) for n, data in self.files.items()])
        self.verify()

    def test_cli_checks_the_staged_file_and_does_not_change_either_input(self):
        scripts = self.root / "tools"
        scripts.mkdir()
        for name in ("client_release.py", "check_windows_archive.py"):
            shutil.copy(Path(windows.__file__).with_name(name), scripts)
        self.write()
        command = [sys.executable, "-B", scripts / "check_windows_archive.py", self.app, self.archive]
        baseline = self.archive.read_bytes()
        completed = subprocess.run(command, capture_output=True, timeout=20)
        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertEqual(baseline, self.archive.read_bytes())
        self.assertEqual(self.files["app/client.jar"], (self.app / "app/client.jar").read_bytes())
        (self.app / "app/client.jar").write_bytes(b"different")
        completed = subprocess.run(command, capture_output=True, timeout=20)
        self.assertEqual(2, completed.returncode)
        self.assertNotIn(b"client.jar", completed.stderr)
        self.assertEqual(baseline, self.archive.read_bytes())

    def test_omitted_or_substituted_files_block_the_candidate(self):
        for name in self.files:
            for replacement in (None, b"different", b"truncated or appended"):
                with self.subTest(name=name, replacement=replacement):
                    members = dict(self.files)
                    if replacement is None:
                        del members[name]
                    else:
                        members[name] = replacement
                    self.write(members.items())
                    with self.assertRaises(ValueError):
                        self.verify()

    def test_matching_zip_without_the_required_windows_accessibility_runtime_is_rejected(self):
        release = "runtime/release"
        for name, data in (
            (release, b'MODULES="java.desktop jdk.accessibility.example"\n'),
            *[(name, self.files[name][:-2] + b"\x4c\x01") for name in windows.BRIDGE_DLLS],
        ):
            with self.subTest(name=name):
                (self.app / name).write_bytes(data)
                self.write((self.files | {name: data}).items())
                with self.assertRaises(ValueError):
                    self.verify()
                (self.app / name).write_bytes(self.files[name])

    def test_case_changes_unexpected_files_and_alias_duplicates(self):
        for name in ("other", "other/", r"app\client.jar", "app/CLIENT.jar", "app//client.jar"):
            with self.subTest(name=name):
                self.write(list(self.files.items()) + [(name, b"")])
                with self.assertRaises(ValueError):
                    self.verify()

    def test_wrong_target_and_missing_input_fail_closed(self):
        self.write()
        host = self.generated / "host"
        marker = host.read_bytes()
        host.write_bytes(b"linux-x86-64/libvade_protocol.so")
        with self.assertRaises(ValueError):
            self.verify()
        host.write_bytes(marker)
        for name in windows.REQUIRED:
            with self.subTest(name=name):
                path = self.app / name
                path.write_bytes(b"")
                self.write((self.files | {name: b""}).items())
                with self.assertRaises(ValueError):
                    self.verify()
                path.write_bytes(self.files[name])

    def test_build_and_zip_are_bounded_and_contain_only_normal_files(self):
        self.write()
        for target in ("MAX_ENTRIES", "MAX_BYTES"):
            with patch.object(windows, target, 3), self.assertRaises(ValueError):
                self.verify()
        member = zipfile.ZipInfo("app/client.jar")
        member.create_system = 3
        member.external_attr = (stat.S_IFLNK | 0o777) << 16
        self.write([(member if name == member.filename else name, data) for name, data in self.files.items()])
        with self.assertRaises(ValueError):
            self.verify()

    def test_build_links_are_not_followed(self):
        self.write()
        link = self.app / "alias"
        try:
            link.symlink_to(self.app / "runtime", target_is_directory=True)
        except OSError:
            self.skipTest("creating test symlinks is not available")
        with self.assertRaises(ValueError):
            self.verify()
