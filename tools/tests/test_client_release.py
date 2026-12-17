import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import client_release as cli

WASM = b"\0asm\x01\0\0\0"
MAP_SECTION = b"\0\x25\x10sourceMappingURL\x13composeApp.wasm.map"


class ClientReleaseTests(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.data = cli.identity("0.8.0-beta", "v0.8.0-beta", "a"*40, "b"*40, "123")
        self.prefix = "vade-ui-0.8.0-beta-"
        self.note = self.root / (self.prefix + "manifest.json")
        self.assets = [self.root / (self.prefix + s) for s in cli.SUFFIXES]
        for suffix, name in (("android.apk", "classes.dex"), ("windows-x64.zip", "app/vade-ui.exe")):
            with zipfile.ZipFile(self.root / (self.prefix + suffix), "w") as archive:
                archive.writestr(name, b"synthetic")
                archive.writestr("docs/hs_err_pid16785.log.md", b"fixture")
        (self.root / (self.prefix + "windows-x64.msi")).write_bytes(b"synthetic")
        self.web = self.root / (self.prefix + "web.zip")
        self.write_web()

    def write_web(self, **overrides):
        site = {
            "index.html": b"<script src='composeApp.js'></script>",
            "composeApp.js": b"console.log('ok')",
            "composeApp.js.LICENSE.txt": b"NOTICE",
            "fonts/OFL-VadeSansSC.txt": b"OFL",
            "app.wasm": WASM,
        }
        with zipfile.ZipFile(self.web, "w", zipfile.ZIP_DEFLATED) as archive:
            for name, data in (site | overrides).items():
                if data is not None:
                    archive.writestr(name, data)

    def test_jvm_diagnostics_rejected_without_echoing_paths_or_reading_payloads(self):
        for suffix, name in (
            ("android.apk", "composeApp/hs_err_pid16785.log"),
            ("windows-x64.zip", r"private\HS_ERR_PID1.MDMP"),
            ("windows-x64.zip", "private/replay_pid100.log"),
            ("web.zip", "java_pid2.hprof"),
            ("web.zip", "nested/java_pid4.hprof.gz.1"),
        ):
            with self.subTest(suffix=suffix, name=name):
                path = self.root / (self.prefix + suffix)
                before = path.read_bytes()
                with zipfile.ZipFile(path, "a") as archive:
                    archive.writestr(name, b"synthetic")
                with mock.patch.object(zipfile.ZipFile, "open", side_effect=AssertionError("read payload")):
                    with self.assertRaisesRegex(ValueError, "^release contains a JVM diagnostic file$"):
                        cli.manifest(self.root, self.data)
                self.assertFalse(self.note.exists())
                path.write_bytes(before)
        # A rule about generated filenames should not reject normal logs or documentation.
        self.write_web(**{"activity.log": b"fixture", "hs_err_pid.log": b"example"})
        cli.manifest(self.root, self.data)

    def test_prior_matching_manifest_cannot_promote_a_diagnostic_dump(self):
        with zipfile.ZipFile(self.root / (self.prefix + "windows-x64.zip"), "a") as archive:
            archive.writestr("app/java_pid7.hprof.gz", b"synthetic")
        files = {path.name: cli.sha256(path) for path in self.assets}
        payload = json.dumps(dict(self.data, files=files), sort_keys=True, separators=(",", ":")).encode() + b"\n"
        self.note.write_bytes(payload)
        with self.assertRaisesRegex(ValueError, "JVM diagnostic"):
            cli.manifest(self.root, self.data, expected=hashlib.sha256(payload).hexdigest())

    def test_diagnostic_scan_bounds_zip_metadata_and_fails_closed(self):
        with mock.patch.object(cli._ZipMetadata, "remaining", 96):
            with self.assertRaisesRegex(ValueError, "oversized ZIP metadata"):
                cli.manifest(self.root, self.data)
        self.assets[0].write_bytes(b"not an archive")
        with self.assertRaisesRegex(ValueError, "invalid ZIP metadata"):
            cli.manifest(self.root, self.data)
        self.assertFalse(self.note.exists())

    def test_no_public_maps_or_references_before_staging(self):
        for name, data in [
            ("stale/hidden.js.MAP", b"{}"),
            ("nested/hidden.js.map.br", b"compressed"),
            ("app.wasm.map", b"{}"),
            ("composeApp.js", b"code();\n//# sourceMappingURL=composeApp.js.map"),
            ("nested/chunk.mjs", b"//@ sourceMappingURL=data:application/json;base64,e30="),
            ("workspace.css", b"/*# sourceMappingURL=missing.css.map */"),
            ("index.html", b"<script>//# sourceMappingURL=foo\n</script>"),
            ("other.wasm", WASM + MAP_SECTION),
        ]:
            with self.subTest(name=name):
                self.write_web(**{name: data})
                with self.assertRaisesRegex(ValueError, "source map"):
                    cli.manifest(self.root, self.data)
                self.assertFalse(self.note.exists())

    def test_matching_pre_policy_manifest_cannot_promote_a_map(self):
        self.write_web(**{"stale.js.map": b"{}"})
        files = {path.name: cli.sha256(path) for path in self.assets}
        payload = json.dumps(dict(self.data, files=files), sort_keys=True, separators=(",", ":")).encode() + b"\n"
        self.note.write_bytes(payload)
        with self.assertRaisesRegex(ValueError, "source map"):
            cli.manifest(self.root, self.data, expected=hashlib.sha256(payload).hexdigest())

    def test_invalid_wasm_framing_and_missing_notices_fail_closed(self):
        for data in (b"bad", WASM + b"\0\x80", WASM + b"\0\x01\x10",
                     WASM + b"\x02\x80\x80\x80\x80\x10", WASM + MAP_SECTION[:-1]):
            self.write_web(**{"app.wasm": data})
            with self.assertRaisesRegex(ValueError, "Wasm"):
                cli.manifest(self.root, self.data)
        for name in ("composeApp.js.LICENSE.txt", "fonts/OFL-VadeSansSC.txt"):
            self.write_web(**{name: None})
            with self.assertRaisesRegex(ValueError, "notice"):
                cli.manifest(self.root, self.data)

    def test_wasm_imports_and_unrelated_custom_sections_are_not_debug_links(self):
        # One immutable i32 global import whose field name looks like the debug section.
        imports = b"\x02\x17\x01\x01m\x10sourceMappingURL\x03\x7f\x00"
        other = b"\0\x83\x01\x02ok" + b"x" * 128
        self.write_web(**{"app.wasm": WASM + imports + other,
                          "composeApp.js.LICENSE.txt": b"mentions //# sourceMappingURL=text"})
        before = self.web.read_bytes()
        digest = cli.manifest(self.root, self.data)
        self.assertEqual(cli.manifest(self.root, self.data, expected=digest), digest)
        self.assertEqual(self.web.read_bytes(), before)

    def test_verified_bytes_are_the_only_files_promoted(self):
        digest = cli.manifest(self.root, self.data)
        self.assertEqual(digest, hashlib.sha256(self.note.read_bytes()).hexdigest())
        data = json.loads(self.note.read_bytes())
        self.assertEqual(self.data, {k:v for k,v in data.items() if k != "files"})
        self.assertEqual(data["files"], {f.name: cli.sha256(f) for f in self.assets})
        self.assertEqual(cli.manifest(self.root, self.data, expected=digest), digest)
        with self.assertRaises(ValueError):
            cli.manifest(self.root, self.data)

    def test_missing_empty_extra_and_links(self):
        path = self.assets[-1]
        for action in (path.unlink, path.touch):
            action()
            with self.assertRaises(ValueError):
                cli.manifest(self.root, self.data)
        path.write_bytes(b"fixture")
        extra = self.root / "unexpected"
        extra.write_bytes(b"extra")
        with self.assertRaises(ValueError):
            cli.manifest(self.root, self.data)
        extra.unlink()
        if sys.platform != "win32":
            path.unlink()
            path.symlink_to(self.assets[0])
            with self.assertRaises(ValueError):
                cli.manifest(self.root, self.data)

    def test_reject_wrong_source_run_digest_manifest_or_asset(self):
        digest = cli.manifest(self.root, self.data)
        for patch in ({"client":"c"*40}, {"core":"d"*40}, {"run_id":"124"}):
            with self.assertRaises(ValueError):
                cli.manifest(self.root, self.data | patch, expected=digest)
        with self.assertRaises(ValueError):
            cli.manifest(self.root, self.data, expected="0"*64)
        note = self.note.read_bytes()
        self.note.write_bytes(note + b" ")
        with self.assertRaises(ValueError):
            cli.manifest(self.root, self.data, expected=digest)
        self.note.write_bytes(note)
        self.assets[0].write_bytes(b"different")
        with self.assertRaises(ValueError):
            cli.manifest(self.root, self.data, expected=digest)

    def test_reject_bad_identifiers(self):
        valid = ["0.8.0-beta","v0.8.0-beta","a"*40,"b"*40,"9"]
        for index, invalid in enumerate(["0.8.0", "v0.8.0-beta.1", "main", "abc", "09"]):
            values = valid.copy()
            values[index] = invalid
            with self.assertRaises(ValueError):
                cli.identity(*values)

    def test_pre_tag_candidate_and_post_tag_verification(self):
        # Only isolated synthetic metadata. No production tag, remote or signing key.
        with tempfile.TemporaryDirectory() as synthetic:
            repo = Path(synthetic)
            core = repo / "contracts" / "vade"
            core.mkdir(parents=True)
            def git(path, *args):
                return subprocess.check_output(["git","-C",str(path),"-c","user.name=test",
                    "-c","user.email=test@invalid",*args],text=True,stderr=subprocess.PIPE).strip()
            for path in (repo,core):
                git(path,"init","-q")
            git(core,"commit","-qm","fixture","--allow-empty")
            (repo / "gradle.properties").write_text("vadeVersion=0.0.1-beta\n")
            git(repo, "add", "gradle.properties")
            git(repo,"update-index","--add","--cacheinfo","160000",git(core,"rev-parse","HEAD"),"contracts/vade")
            git(repo,"commit","-qm","fixture")
            for path in self.assets:
                path.rename(self.root / path.name.replace("0.8.0", "0.0.1"))
            def run(*args):
                return subprocess.run([sys.executable,cli.__file__,*args,"--client",git(repo,"rev-parse","HEAD"),
                    "--tag","v0.0.1-beta","--run","17",str(self.root)],cwd=repo,text=True,capture_output=True)
            # Force an ignored name into the index, then stage its removal while HEAD
            # still contains it. Neither candidate may pass. Untracked files are left alone.
            (repo / ".gitignore").write_bytes((Path(cli.__file__).resolve().parents[1] / ".gitignore").read_bytes())
            dump = "private-fixture/hs_err_pid16785.log"
            (repo / dump).parent.mkdir()
            (repo / dump).write_bytes(b"synthetic")
            for name in (dump, "a/hs_err_pid1.mdmp", "b/replay_pid42.log", "java_pid7.hprof.gz.2"):
                self.assertEqual(git(repo, "check-ignore", "--", name), name)
            git(repo, "add", "-f", "--", dump)
            for phase in ("index", "HEAD"):
                with self.subTest(phase=phase):
                    blocked = run("create")
                    self.assertNotEqual(blocked.returncode, 0)
                    self.assertIn("JVM diagnostic", blocked.stderr)
                    self.assertNotIn("private-fixture", blocked.stderr)
                    self.assertFalse(list(self.root.glob("*manifest.json")))
                if phase == "index":
                    git(repo, "commit", "-qm", "tracked fixture")
                    git(repo, "update-index", "--force-remove", "--", dump)
            git(repo, "commit", "-qm", "remove fixture from release")
            self.assertEqual((repo / dump).read_bytes(), b"synthetic")
            create = run("create")
            self.assertEqual(create.returncode,0,create.stderr)
            verify = ("verify","--sha256",create.stdout.strip())
            self.assertNotEqual(run("verify").returncode,0)
            self.assertNotEqual(run(*verify).returncode,0)
            git(repo,"tag","v0.0.1-beta")
            self.assertEqual(run(*verify).returncode,0)
            git(core,"commit","-qm","wrong revision","--allow-empty")
            self.assertNotEqual(run(*verify).returncode,0)
