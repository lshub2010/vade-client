"""The same selected RoundD2 mark is used at each actual application entry point."""
import hashlib
import struct
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "androidApp/src/main/res"
WEB = ROOT / "composeApp/src/wasmJsMain/resources"
DESKTOP = ROOT / "composeApp/src/desktopMain/resources/vade/brand/launcher.png"
A = "{http://schemas.android.com/apk/res/android}"
S = "{http://www.w3.org/2000/svg}"
PNG = b"\x89PNG\r\n\x1a\n"


def png_size(raw):
    assert raw[:8] == PNG and raw[12:16] == b"IHDR"
    return struct.unpack(">II", raw[16:24])


class RoundD2Test(unittest.TestCase):
    def test_android_launchers_and_monochrome(self):
        paths = []
        app = ET.parse(ROOT / "androidApp/src/main/AndroidManifest.xml").find("application")
        self.assertEqual(app.get(A + "icon"), "@mipmap/ic_vade_agent")
        self.assertEqual(app.get(A + "roundIcon"), "@mipmap/ic_vade_agent_round")
        for suffix in ("", "_round"):
            for density, size in zip(("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"), (48,72,96,144,192)):
                path = RES / f"mipmap-{density}/ic_vade_agent{suffix}.png"
                self.assertEqual(png_size(path.read_bytes()), (size, size))
                paths.append(path)
            for api in (26, 33):
                icon = ET.parse(RES / f"mipmap-anydpi-v{api}/ic_vade_agent{suffix}.xml")
                self.assertEqual(icon.find("background").get(A + "drawable"), "@color/vade_agent_background")
                self.assertEqual(icon.find("foreground").get(A + "drawable"), "@drawable/vade_agent_foreground")
                if api == 33:
                    self.assertEqual(icon.find("monochrome").get(A + "drawable"), "@drawable/vade_agent_foreground")
        # All ten launcher PNGs are verbatim owner-supplied Black resources, not approximations.
        self.assertEqual(hashlib.sha256(b"".join(p.read_bytes() for p in sorted(paths))).hexdigest(),
                         "10caa32199ab9a028d9d7d8d6c2ac61fcc746582a5efa8bf3062a4693420e65a")
        svg = ET.parse(WEB / "vade-mark.svg").find(f"{S}g/{S}path")
        for rel in ("drawable-v26/vade_agent_foreground.xml", "drawable/ic_vade_notice.xml"):
            path = ET.parse(RES / rel).find("group/path")
            self.assertEqual(path.get(A+"fillType"), "evenOdd")
            self.assertEqual(path.get(A+"pathData").split(), svg.get("d").split())

    def test_web_uses_selected_square_vector(self):
        self.assertEqual(hashlib.sha256((WEB / "vade-mark.svg").read_text(encoding="utf-8").encode()).hexdigest(),
                         "eb75430866a4d902fec7daba141e93be3c059d877ebccf4b226ffd9f378c0d7f")
        page = (WEB / "index.html").read_text(encoding="utf-8")
        self.assertIn('rel="icon" type="image/svg+xml" href="vade-mark.svg"', page)
        self.assertEqual(page.count('src="vade-mark.svg"'), 2)  # footer and startup screen

    def test_desktop_source_and_native_frames(self):
        master = DESKTOP.read_bytes()
        self.assertEqual(hashlib.sha256(master).hexdigest(),
                         "dd331a2690d6db0479c0fa7f29b142cea7a629427d4d4dcb9950cfd79042dfb7")
        self.assertEqual(png_size(master), (512, 512))
        icons = ROOT / "deploy/desktop/icons"
        ico = (icons / "vade.ico").read_bytes()
        reserved, kind, count = struct.unpack_from("<HHH", ico)
        self.assertEqual((reserved, kind, count), (0, 1, 7))
        for i, size in enumerate((16, 24, 32, 48, 64, 128, 256)):
            w, h, _, _, _, _, length, offset = struct.unpack_from("<BBBBHHII", ico, 6+16*i)
            self.assertEqual((w or 256,h or 256), (size, size))
            self.assertEqual(png_size(ico[offset:offset+length]), (size, size))
        icns = (icons / "vade.icns").read_bytes()
        self.assertEqual(struct.unpack_from(">4sI", icns), (b"icns", len(icns)))
        off = 8
        for name, size in zip((b"icp4", b"icp5", b"icp6", b"ic07", b"ic08", b"ic09"), (16,32,64,128,256,512)):
            key, length = struct.unpack_from(">4sI", icns, off)
            body = icns[off+8:off+length]
            self.assertEqual(key, name)
            self.assertEqual(png_size(body), (size, size))
            if size == 512:
                self.assertEqual(body, master)
            off += length
        self.assertEqual(off, len(icns))
