from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_windows_link as link

PRODUCT = "{00000000-0000-0000-0000-000000000001}"
PACKAGE = "{00000000-0000-0000-0000-000000000002}"
LOCATION = r"C:\Program Files\偕行"
EXE = LOCATION + r"\vade-ui.exe"
OPEN = f'"{EXE}" --vade-open "%1"'


class WindowsLinkTests(unittest.TestCase):
    """Controlled API inputs only. These tests do not install or activate an application."""

    def setUp(self):
        self.product = {"InstalledProductName": "vade-ui", "PackageCode": PACKAGE,
                        "VersionString": "0.8.0", "InstallLocation": LOCATION + "\\"}
        self.responses = {(kind, verb): value for verb in (None, "open")
                          for kind, value in ((1, OPEN), (2, EXE))}
        self.calls = []

    def product_info(self, product, key, out, size):
        self.assertEqual(product, PRODUCT)
        out.value = self.product[key]
        return 0

    def association(self, flags, kind, scheme, verb, out, size):
        self.assertEqual((flags, scheme), (0x1120, "vade"))
        self.calls.append((kind, verb))
        out.value = self.responses[kind, verb]
        return 0

    def check(self):
        link.verify(PRODUCT, PACKAGE, "0.8.0", self.product_info, self.association)

    def test_exact_installed_identity_and_default_and_explicit_open(self):
        self.check()
        self.assertEqual(self.calls, [(1, None), (2, None), (1, "open"), (2, "open")])
        self.product["InstallLocation"] = LOCATION
        self.check()

    def test_no_fallback_to_another_package_or_profile(self):
        for key, other in (("PackageCode", PRODUCT), ("VersionString", "0.8.1"),
                           ("InstalledProductName", "another")):
            with self.subTest(key=key), patch.dict(self.product, {key: other}):
                with self.assertRaises(ValueError):
                    self.check()
        self.assertFalse(self.calls)

    def test_reject_ambiguous_or_missing_locations(self):
        for location in ("", "relative", r"\\server\folder", "C:\\", r"C:\data\..\other",
                         LOCATION + " ", LOCATION + ".", LOCATION + "%", LOCATION + '"'):
            with self.subTest(location=location), patch.dict(self.product, {"InstallLocation": location}):
                with self.assertRaises(ValueError):
                    self.check()
        self.assertFalse(self.calls)

    def test_no_other_command_arguments_or_unquoted_substitution(self):
        for verb in (None, "open"):
            for other in ("", '"other.exe" --vade-open "%1"', OPEN.replace('"%1"', "%1"),
                          OPEN.replace("--vade-open ", ""), OPEN + " --demo", OPEN.replace('"', "")):
                with self.subTest(verb=verb, other=other), patch.dict(self.responses, {(1, verb): other}):
                    with self.assertRaises(ValueError) as caught:
                        self.check()
                    self.assertNotIn(LOCATION, str(caught.exception))
            with patch.dict(self.responses, {(2, verb): r"D:\Portable\vade-ui.exe"}):
                with self.assertRaises(ValueError):
                    self.check()

    def test_non_success_or_truncated_reply_never_matches(self):
        for status in (1, -2147467261, 234):
            def incomplete(*args):
                self.association(*args)
                return status
            with self.assertRaises(ValueError):
                link.verify(PRODUCT, PACKAGE, "0.8.0", self.product_info, incomplete)

    def test_no_cross_platform_false_positive_or_invalid_identifiers(self):
        with patch.object(link.sys, "platform", "linux"):
            with self.assertRaises(ValueError):
                link.check_installed(PRODUCT, PACKAGE, "0.8.0")
        for identity in ((PRODUCT, PRODUCT, "0.8.0"), ("invalid", PACKAGE, "0.8.0"),
                         (PRODUCT, PACKAGE, "0.8.0-beta")):
            with self.assertRaises(ValueError):
                link.verify(*identity, None, None)
