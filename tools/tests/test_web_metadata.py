"""Private synthetic fixtures only. No compiler, network or release needed."""
from contextlib import redirect_stderr, redirect_stdout
from io import BytesIO, StringIO, TextIOWrapper
from types import SimpleNamespace
import json
import lzma
from pathlib import Path
import sys
import unittest
import struct
from unittest.mock import patch
import zipfile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_web_metadata as gate
import client_release as release

CLIENT, CORE = "a" * 40, "b" * 40
STAGE = b"/tmp/vade-dist-aaaaaaaa/"
SAMPLE = b"/fixture/example.kt"
LABEL = b"[ File '<demo>" + SAMPLE + b"' <- symbol ]"
PROJECT = b"[ File '<vade-ui:composeApp>" + STAGE + b"client/test.kt' <- symbol ]"
HEADER = b"\0asm\1\0\0\0"
GLOBAL = b"\x03\x64\x6f\0"


def size(n):
    if n < 128:
        return bytes([n])
    return bytes([128 | (n & 127)]) + size(n >> 7)


def blob(data):
    return size(len(data)) + data


def module(symbol=LABEL, owner=b"'", descriptor=GLOBAL):
    imports = b"\1" + blob(owner) + blob(PROJECT + symbol) + descriptor
    return HEADER + b"\2" + blob(imports)


def pack(files, method=zipfile.ZIP_DEFLATED, *, comment=b""):
    buf = BytesIO()
    with zipfile.ZipFile(buf, "w", method) as z:
        z.comment = comment
        for name, body in files.items():
            z.writestr(zipfile.ZipInfo(name), body, compress_type=method)
    return buf.getvalue()


class WebMetadataTests(unittest.TestCase):
    def setUp(self):
        self.supplier = pack({"ir": SAMPLE})
        self.wasm = "0" * 20 + ".wasm"
        self.site = dict.fromkeys(gate.ASSETS, b"x")
        self.site[self.wasm] = module()
        self.site["1" * 20 + ".wasm"] = HEADER
        self.site["composeApp.js"] = b'_scriptName="file://' + STAGE + b'client/test.js"'
        self.pins = {
            "transforms": {},
            "loader": gate.digest(b"client/test.js"),
            "project": [gate.digest(b"client/test.kt")],
            "vendor": {gate.digest(SAMPLE): {
                "scope": gate.digest(b"demo"), "klib": gate.digest(self.supplier),
            }},
        }

    def run_gate(self, *, receipt=None, reviewed=None, bad_zip=False, target="linux", run="local"):
        archive = pack(self.site)
        data = {"site": archive, "supplier": self.supplier, "receipt": receipt}
        argv = ["site", "--client", CLIENT, "--core", CORE, "--target", target,
                "--run", run, "--zip-sha256", "0" * 64 if bad_zip else gate.digest(archive),
                "--klibs", "supplier"]
        if receipt is not None:
            argv += ["--receipt", "receipt"]
        if reviewed is not None:
            argv += ["--reviewed-sha256", reviewed]
        out, err = BytesIO(), StringIO()
        writer = TextIOWrapper(out, encoding="ascii", write_through=True)
        with patch.object(gate, "read", side_effect=lambda p, limit: data[p.name]), \
                patch.object(gate, "catalog", return_value=self.pins), \
                redirect_stdout(writer), redirect_stderr(err):
            status = gate.main(argv)
        for sensitive in ("fixture", "private_marker", "example.kt", "client/test", "vade-dist"):
            self.assertNotIn(sensitive, err.getvalue() + out.getvalue().decode("ascii"))
        return status, out.getvalue()

    def test_embedded_catalog(self):
        pins = gate.catalog()
        self.assertTrue(pins["project"] and pins["vendor"] and pins["loader"])

    def test_pending_then_exact_review_only(self):
        status, receipt = self.run_gate()
        self.assertEqual(status, 3)
        entry = json.loads(receipt)["assets"][self.wasm]["imports"]
        self.assertEqual(entry["section"], 2)
        self.assertEqual(entry["vendor"][gate.digest(SAMPLE)]["occurrences"], 1)
        sha = gate.digest(receipt)
        self.assertEqual(self.run_gate(receipt=receipt, reviewed=sha)[0], 0)
        for kwargs in (dict(receipt=receipt), dict(reviewed=sha),
                       dict(receipt=receipt, reviewed="0"*64),
                       dict(receipt=receipt+b" ", reviewed=sha),
                       dict(receipt=receipt, reviewed=sha, target="windows"),
                       dict(receipt=receipt, reviewed=sha, run="42")):
            self.assertEqual(self.run_gate(**kwargs)[0], 2)

    def test_artifact_or_occurrences_require_fresh_review(self):
        _, original = self.run_gate()
        self.assertEqual(self.run_gate(bad_zip=True)[0], 2)
        for name, body in (("index.html", b"changed"), (self.wasm, module(LABEL * 2))):
            with patch.dict(self.site, {name: body}):
                self.assertEqual(self.run_gate()[0], 3)
                self.assertEqual(self.run_gate(receipt=original, reviewed=gate.digest(original))[0], 2)

    def test_untrusted_symbol_or_section(self):
        for raw in (module(LABEL.replace(b"example", b"private_marker")),
                    module(LABEL.replace(b"demo", b"other")), module(owner=b"!"),
                    module(descriptor=GLOBAL[:-1]+b"\1"), module()[:-1],
                    module()+b"\0"+blob(blob(b"demo")+LABEL),
                    module().replace(b"client/test", b"client/../x"),
                    module().replace(b"aaaaaaaa", b"dddddddd")):
            with patch.dict(self.site, {self.wasm: raw}):
                self.assertEqual(self.run_gate()[0], 2)

    def test_transformed_supplier_matches_only_the_wasm_members(self):
        raw = lzma.compress(pack({"platform/wasmJs/ir": SAMPLE, "other": b"excluded"}))
        self.pins["transforms"][gate.digest(self.supplier)] = gate.digest(raw)
        labels = {gate.digest(SAMPLE): SAMPLE}
        for fixture in (raw, b"untrusted", lzma.compress(pack({"platform/wasmJs/ir": b"x"}))):
            if fixture != b"untrusted":
                self.pins["transforms"][gate.digest(self.supplier)] = gate.digest(fixture)
            with patch.object(gate, "read", side_effect=[fixture, self.supplier]):
                if fixture == raw:
                    gate.suppliers(["lib"], ["kar"], self.pins, labels)
                else:
                    with self.assertRaises(gate.Blocked):
                        gate.suppliers(["lib"], ["kar"], self.pins, labels)

    def test_supplier_digest_and_label(self):
        self.supplier = pack({"ir": b"unrelated"})
        self.assertEqual(self.run_gate()[0], 2)
        self.pins["vendor"][gate.digest(SAMPLE)]["klib"] = gate.digest(self.supplier)
        self.assertEqual(self.run_gate()[0], 2)

    def test_paths_maps_and_unknown_zip_members(self):
        for name, body in (("composeApp.js", self.site["composeApp.js"].replace(b"test", b"private_marker")),
                           ("workspace.js", b'"/home/web_user/private_marker"'),
                           ("workspace.js", rb"C:\u005cUsers\u005cprivate_marker"),
                           ("workspace.js", b"%252Fhome%252Fprivate_marker"),
                           ("workspace.js", b"//# sourceMappingURL=s.js.map"),
                           ("fonts/OFL-VadeSansSC.txt", b""),
                           ("index.html", LABEL), ("index.html", b"/other/private_marker.kt"),
                           ("../private_marker", b"x")):
            with patch.dict(self.site, {name: body}):
                self.assertEqual(self.run_gate()[0], 2)

    def test_extra_zip_data_blocks_before_extraction(self):
        data = pack(self.site)
        for malformed in (data+b"note", b"prefix"+data, data[:-15]+b"\xff"*15):
            with self.assertRaises(gate.Blocked):
                gate.assets(malformed, STAGE, self.pins, {})

    def test_classic_directory_preflight_before_decode(self):
        data = pack(self.site)
        central, _ = release.web_directory(BytesIO(data))

        def set_field(at, format, value):
            mutated = bytearray(data)
            struct.pack_into(format, mutated, at, value)
            return bytes(mutated)

        for fixture in (set_field(len(data)-12, "<H", 1),  # wrong physical entry count
                        set_field(central+24, "<I", gate.WEB_MEMBER_LIMIT+1),
                        set_field(central+42, "<I", 1),  # local header offset
                        set_field(8, "<H", 0),  # local method differs from central
                        set_field(central+14, "B", 255)):  # method absent/unsupported
            with patch.object(gate, "inflate", side_effect=AssertionError("must not decode")):
                with self.assertRaises(gate.Blocked):
                    list(gate.strict_members(fixture))

    def test_size_crc_and_method_strict(self):
        package = pack(self.site, zipfile.ZIP_STORED)
        self.assertEqual(dict(gate.strict_members(package)), self.site)
        with patch.object(gate, "WEB_DECODED_LIMIT", sum(map(len, self.site.values())) - 1):
            with self.assertRaisesRegex(gate.Blocked, "bounds"):
                list(gate.strict_members(package))
        data = bytearray(pack(self.site))
        central, _ = release.web_directory(BytesIO(data))
        # Mutate the matching CRCs in both headers; the genuine decoded bytes must disagree.
        crc, = struct.unpack_from("<I", data, 14)
        for at in (14, central + 16):
            struct.pack_into("<I", data, at, crc ^ 1)
        with self.assertRaisesRegex(gate.Blocked, "CRC"):
            list(gate.strict_members(bytes(data)))

    def test_bounded_decoder_with_tiny_chunks_and_benign_inputs(self):
        payload = b"harmless fixture"
        compressor = zlib.compressobj(wbits=-zlib.MAX_WBITS)
        packed = compressor.compress(payload) + compressor.flush()
        with patch.object(gate, "CHUNK", 3):
            self.assertEqual(gate.inflate(packed, len(payload)), payload)
            for value, budget, why in ((packed, 2, "declared size"),
                                       (packed[:-1], len(payload), "incomplete"),
                                       (packed+b"x", len(payload), "trailing")):
                with self.assertRaisesRegex(gate.Blocked, why):
                    gate.inflate(value, budget)

    def test_both_map_gates_and_compatible_legacy_reader(self):
        # Vetted reader keeps legacy names/comments; strict provenance doesn't broaden its allowlist.
        site = {"example.wasm": HEADER, **dict.fromkeys(gate.ASSETS, b"x")}
        legacy = pack(site, comment=b"harmless")
        def read(data):
            return SimpleNamespace(open=lambda _mode: BytesIO(data))
        release.check_web_zip(read(legacy))

        class NonSeekable(BytesIO):
            def seek(self, *_args):
                raise OSError("fixture writer cannot seek")

        old_packager = NonSeekable()
        with zipfile.ZipFile(old_packager, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("fonts/", b"")
            for name, data in site.items():
                info = zipfile.ZipInfo(name)
                info.extra = b"\xfe\xca\x01\0x"  # harmless, legacy extra field
                archive.writestr(info, data)
        release.check_web_zip(read(old_packager.getvalue()))
        with self.assertRaises(gate.Blocked):
            list(gate.strict_members(legacy))
        for map_body in (b"//# sourceMappingURL=site.map", b"/*# sourceMappingURL=site.map */"):
            site["workspace.js"] = map_body
            with self.assertRaisesRegex(ValueError, "source map"):
                release.check_web_zip(read(pack(site)))
        site["workspace.js"] = b"x"
        site["example.wasm"] = HEADER + b"\0" + blob(blob(b"sourceMappingURL"))
        with self.assertRaisesRegex(ValueError, "source map"):
            release.check_web_zip(read(pack(site)))

    def test_unknown_argument_is_redacted(self):
        with redirect_stderr(StringIO()) as err:
            self.assertEqual(gate.main(["--private_marker"]), 2)
        self.assertNotIn("private_marker", err.getvalue())


if __name__ == "__main__":
    unittest.main()
