"""Cross-job Web ZIP handoff: real static assets, synthetic Wasm binaries."""
from hashlib import sha256
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from io import BytesIO
import zipfile

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
import pack_web


class WebCandidateHandoff(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        site = self.root / "productionExecutable"
        shutil.copytree(TOOLS.parent / "composeApp/src/wasmJsMain/resources", site)
        (site / "composeApp.js").write_bytes(b"// bundled JS")
        (site / "composeApp.js.LICENSE.txt").write_bytes(b"fixture notice")
        for digit in "01":
            (site / (digit * 20 + ".wasm")).write_bytes(b"\0asm\x01\0\0\0")
        self.src = self.root / "candidate-web.zip"
        self.out = self.root / "vade-ui-0.8.0-beta-web.zip"
        pack_web.pack(site, self.src)
        self.digest = sha256(self.src.read_bytes()).hexdigest()

    def receive(self, digest):
        return subprocess.run([sys.executable, "-B", str(TOOLS / "receive_candidate_web.py"),
                               str(self.src), str(self.out), digest], capture_output=True)

    def test_exact_pass_through_no_overwrite(self):
        self.assertEqual(self.receive(self.digest).returncode, 0)
        self.assertEqual(self.src.read_bytes(), self.out.read_bytes())
        self.out.write_bytes(b"prior")
        self.assertNotEqual(self.receive(self.digest).returncode, 0)
        self.assertEqual(self.out.read_bytes(), b"prior")

    def test_wrong_or_missing_digest_and_tampered_transport(self):
        for value in ("", "0" * 64, self.digest.upper()):
            self.assertNotEqual(self.receive(value).returncode, 0)
            self.assertFalse(self.out.exists())
        self.src.write_bytes(self.src.read_bytes() + b"x")
        self.assertNotEqual(self.receive(self.digest).returncode, 0)
        self.assertFalse(self.out.exists())

    def test_matching_digest_is_not_layout_or_content_approval(self):
        raw = self.src.read_bytes()
        self.src.write_bytes(raw + b"x")
        self.assertNotEqual(self.receive(sha256(self.src.read_bytes()).hexdigest()).returncode, 0)
        self.assertFalse(self.out.exists())
        with zipfile.ZipFile(BytesIO(raw)) as before, zipfile.ZipFile(self.src, "w") as after:
            for info in before.infolist():
                body = before.read(info)
                after.writestr(info, b"//# sourceMappingURL=bad" if info.filename == "composeApp.js" else body)
        self.assertNotEqual(self.receive(sha256(self.src.read_bytes()).hexdigest()).returncode, 0)
        self.assertFalse(self.out.exists())
