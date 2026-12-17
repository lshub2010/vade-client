from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_windows_protocol_tables as gate

COM = "VadeDesktopUriRegistration"
FILE = "Fmain"
CMD = '"[#Fmain]" --vade-open "%1"'
GUID = "{106892C6-4FAF-402A-BF13-16121CA16E38}"
KEY = "VadeDesktopUriOpenCommand"
CAP = r"Software\Vade\Desktop\Capabilities"
PROG = r"Software\Classes\Vade.Desktop.Uri.1"

# These are synthetic table exports, not an emitted or installed MSI.
HEADERS = {
    "Registry": "s72\ti2\tl255\tL255\tL0\ts72",
    "RemoveRegistry": "s72\ti2\tl255\tL255\ts72",
    "Component": "s72\tS38\ts72\ti2\tS255\tS72",
    "Feature": "s38\tS38\tL64\tL255\tI2\ti2\tS72\ti2",
    "FeatureComponents": "s38\ts72",
    "File": "s72\ts72\tl255\ti4\tS72\tS20\tI2\ti2",
}


class ProtocolTableTests(unittest.TestCase):
    def write_verify(self, tables, opt_in, code_pages=None):
        with tempfile.TemporaryDirectory() as path:
            directory = Path(path)
            for table, rows in tables.items():
                columns = gate.SCHEMAS[table].split()
                pk = columns[:2] if table == "FeatureComponents" else columns[:1]
                code_page = (code_pages or {}).get(table)
                header = ([] if code_page is None else [code_page]) + [table, *pk]
                (directory / f"{table}.idt").write_text(
                    "\n".join(["\t".join(columns), HEADERS[table], "\t".join(header)]
                              + ["\t".join(row) for row in rows]) + "\n", encoding="utf-8")
            gate.verify(directory, opt_in)

    @staticmethod
    def fixtures(opt_in=True):
        rows = {
            "Registry": [["appRoot", "2", r"Software\Vade\Unrelated", "Test", "ab", "Cmain"]],
            "RemoveRegistry": [],
            "Component": [
                ["Cmain", "{00000000-0000-0000-0000-000000000001}", "INSTALLDIR", "256", "", FILE],
            ],
            "Feature": [["DefaultFeature", "", "The app", "", "2", "1", "", "0"]],
            "FeatureComponents": [["DefaultFeature", "Cmain"]],
            "File": [[FILE, "Cmain", "VADEUI~1.EXE|vade-ui.exe", "7", "", "", "0", "1"]],
        }
        if opt_in:
            rows["Component"].append([COM, GUID, "INSTALLDIR", "260", "", KEY])
            rows["FeatureComponents"].append(["DefaultFeature", COM])
            rows["Registry"].extend([
                ["VadeDesktopUriName", "2", CAP, "ApplicationName", "Vade.Desktop", COM],
                ["VadeDesktopUriDescription", "2", CAP, "ApplicationDescription",
                 "Open Vade sessions and settings", COM],
                ["VadeDesktopUriScheme", "2", CAP + r"\URLAssociations", "vade", "Vade.Desktop.Uri.1", COM],
                ["VadeDesktopUriApp", "2", r"Software\RegisteredApplications", "Vade.Desktop", CAP, COM],
                ["VadeDesktopUriClass", "2", PROG, "", "Vade link", COM],
                ["VadeDesktopUriProtocol", "2", PROG, "URL Protocol", "", COM],
                [KEY, "2", PROG + r"\shell\open\command", "", CMD, COM],
            ])
        return rows

    def test_plain_and_opt_in_are_disjoint(self):
        self.write_verify(self.fixtures(False), False)
        self.write_verify(self.fixtures(), True)
        with self.assertRaises(ValueError):
            self.write_verify(self.fixtures(), False)
        with self.assertRaises(ValueError):
            self.write_verify(self.fixtures(False), True)

    def test_direct_file_reference_one_quoted_argument_only(self):
        for command in (CMD.replace('"%1"', "%1"), CMD + " --demo", CMD.replace("Fmain", "Fother"),
                        CMD.replace('"[#Fmain]"', '"[INSTALLDIR]vade-ui.exe"'), CMD.replace("--vade-open ", "")):
            rows = self.fixtures()
            rows["Registry"][-1][4] = command
            with self.assertRaises(ValueError):
                self.write_verify(rows, True)

    def test_no_shared_scheme_or_userchoice_even_if_own_rows_correct(self):
        for root, key, name in (
            ("0", r"vaDe\shell\open\command", ""),
            ("1", r"Software\Microsoft\Windows\Shell\Associations\UrlAssociations\Vade\UserChoice", "ProgId"),
            ("3", r"S-1-A\Software\Classes\vade", ""),
            ("3", r"S-1-A_Classes\vade", ""),
            ("2", r"Software\Classes\WOW6432Node\vade", ""),
            ("2", r"Software\Classes\Vade.Desktop.Uri.1\shell\open\ddeexec", ""),
            ("2", r"Software\registeredapplications", "vade.desktop"),
        ):
            for mode in (False, True):
                rows = self.fixtures(mode)
                rows["Registry"].append(["Alternative", root, key, name, "inert", "Cmain"])
                with self.assertRaises(ValueError):
                    self.write_verify(rows, mode)

    def test_uninstall_identity_and_ownership(self):
        for column, value in ((1, "{00000000-0000-0000-0000-000000000003}"), (2, "TARGETDIR"),
                              (3, "276"), (4, "FALSE"), (5, "unrelated")):
            rows = self.fixtures()
            rows["Component"][-1][column] = value
            with self.assertRaises(ValueError):
                self.write_verify(rows, True)
        rows = self.fixtures()
        rows["Component"][0][1] = GUID
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)
        for root, key in (("0", "Vade.Desktop.Uri.1"), ("2", r"Software\Classes"), ("2", CAP)):
            rows = self.fixtures()
            rows["RemoveRegistry"].append(["broadRemoval", root, key, "-", "Cmain"])
            with self.assertRaises(ValueError):
                self.write_verify(rows, True)
        rows = self.fixtures()
        rows["Registry"].append(["recursiveDelete", "2", r"Software\Classes", "*", "", "Cmain"])
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)

    def test_no_orphan_or_ambiguous_executable(self):
        rows = self.fixtures()
        rows["FeatureComponents"].pop()
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)
        rows = self.fixtures()
        rows["File"].append(["Fother", "Cmain", "vade-ui.exe", "7", "", "", "0", "2"])
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)
        rows = self.fixtures()
        rows["Component"][0][2] = "WRONGDIR"
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)

    def test_protocol_component_owns_no_files_in_either_mode(self):
        for opt_in in (False, True):
            rows = self.fixtures(opt_in)
            rows["File"].append(["Fother", COM, "inert.txt", "7", "", "", "0", "2"])
            with self.assertRaisesRegex(ValueError, "registry-only"):
                self.write_verify(rows, opt_in)

    def test_launcher_is_an_unconditional_local_file_of_the_enabled_root_feature(self):
        for col, value in ((1, ""), (3, "257"), (3, "258"), (3, "260"), (4, "FALSE"), (5, "other")):
            rows = self.fixtures()
            rows["Component"][0][col] = value
            with self.assertRaisesRegex(ValueError, "launcher must"):
                self.write_verify(rows, True)
        rows = self.fixtures()
        rows["FeatureComponents"][0][0] = "NonDefault"
        with self.assertRaisesRegex(ValueError, "launcher must"):
            self.write_verify(rows, True)
        rows = self.fixtures()
        rows["FeatureComponents"].append(["Other", "Cmain"])
        with self.assertRaisesRegex(ValueError, "launcher must"):
            self.write_verify(rows, True)
        for col, value in ((0, "Other"), (1, "AParent"), (5, "0"), (7, "1"), (7, "4")):
            rows = self.fixtures()
            rows["Feature"][0][col] = value
            with self.assertRaisesRegex(ValueError, "root DefaultFeature"):
                self.write_verify(rows, True)

    def test_exact_standard_utf8_codepage_header(self):
        rows = self.fixtures()
        rows["Feature"][0][2] = "偕行"
        self.write_verify(rows, True, {"Feature": "65001", "FeatureComponents": "65001"})
        with self.assertRaisesRegex(ValueError, "invalid Feature table header"):
            self.write_verify(rows, True)
        for prefix in ("1252", "65001\t65001", "+65001", "065001"):
            with self.assertRaisesRegex(ValueError, "invalid Feature table header"):
                self.write_verify(rows, True, {"Feature": prefix})

    def test_missing_export_duplicates_and_wrong_root_fail_closed(self):
        for correct in (False, True):
            rows = self.fixtures(correct)
            rows.pop("RemoveRegistry")
            with self.assertRaises(FileNotFoundError):
                self.write_verify(rows, correct)
        rows = self.fixtures()
        rows["Registry"].append(rows["Registry"][-1].copy())
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)
        rows = self.fixtures()
        rows["Registry"][-1][1] = "-1"
        with self.assertRaises(ValueError):
            self.write_verify(rows, True)
