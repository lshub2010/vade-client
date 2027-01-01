from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_msi_start_menu as msi


class MsiAccessibilityTest(unittest.TestCase):
    """Inert table rows: no MSI installation or Windows dependencies in these tests."""

    def setUp(self):
        self.dirs = (
            ("runtime", "INSTALLDIR", "RUNTIME~1|runtime"),
            ("bin", "runtime", "bin"),
            ("lib", "runtime", "lib"),
            ("wrong", "INSTALLDIR", "bin"),
        )
        self.components = (("bin-files", "bin"), ("lib-files", "lib"), ("release", "runtime"), ("wrong", "wrong"))
        self.payload = {
            "runtime/bin/javaaccessbridge.dll": 42,
            "runtime/bin/windowsaccessbridge-64.dll": 43,
            "runtime/lib/modules": 100,
            "runtime/release": 70,
        }
        self.files = [
            ("bin-files", "JAVAAC~1.DLL|javaaccessbridge.dll", 42),
            ("bin-files", "WINDOW~1.DLL|windowsaccessbridge-64.dll", 43),
            ("lib-files", "modules", 100),
            ("release", "release", 70),
        ]

    def verify(self):
        def rows(_, sql, __, integer_fields=()):
            self.assertEqual((3,) if sql.endswith("FROM `File`") else (), integer_fields)
            return next(getattr(self, key) for name, key in (
                ("Directory", "dirs"), ("Component", "components"), ("File", "files"),
            ) if sql.endswith("FROM `" + name + "`"))
        with patch.object(msi, "rows", side_effect=rows), patch.object(msi, "accessibility_sizes", return_value=self.payload):
            msi.verify_accessibility_payload(object(), Path("unused"))

    def test_required_payload_matches_exact_install_paths(self):
        self.verify()

    def test_required_files_cannot_be_omitted(self):
        baseline = self.files[:]
        for omitted in range(len(baseline)):
            with self.subTest(omitted=omitted):
                self.files = [row for i, row in enumerate(baseline) if i != omitted]
                with self.assertRaises(ValueError):
                    self.verify()

    def test_wrong_destination_size_and_duplicate_are_rejected(self):
        baseline = self.files[:]
        first = baseline[0]
        for files in (
            [("wrong", first[1], first[2]), *baseline[1:]],
            [(first[0], first[1], 44), *baseline[1:]],
            [*baseline, first],
        ):
            with self.assertRaises(ValueError):
                self.files = files
                self.verify()

    def test_ambiguous_runtime_directory_is_rejected(self):
        self.dirs += (("ALTERNATE", "INSTALLDIR", "runtime"),)
        with self.assertRaises(ValueError):
            self.verify()


if __name__ == "__main__":
    unittest.main()
