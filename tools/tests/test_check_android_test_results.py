"""Synthetic JUnit report regressions; these do not run Android or Core tests."""

import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).resolve().parents[1] / "check-android-test-results.py"
SPEC = importlib.util.spec_from_file_location("check_android_test_results", SCRIPT)
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)


class JUnitGateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)

    def report(self, methods=None, classname=checker.NOISE_CLASS, filename="TEST-noise.xml"):
        methods = sorted(checker.NOISE_METHODS) if methods is None else methods
        root = ET.Element("testsuite", tests=str(len(methods)), failures="0", errors="0", skipped="0")
        for method in methods:
            ET.SubElement(root, "testcase", classname=classname, name=method)
        self.save(root, filename)
        return root

    def save(self, root, filename="TEST-noise.xml"):
        ET.ElementTree(root).write(self.directory / filename)

    def test_noise_requires_all_five_executed_methods(self):
        self.report()
        self.assertIn("realCoreBindsApprovalToCurrentNativeSession", checker.NOISE_METHODS)
        self.assertIn("tests=5", checker.check_results(self.directory, "noise"))

    def test_missing_reports_fail_for_both_modes(self):
        for mode in ("noise", "compat"):
            with self.subTest(mode=mode), self.assertRaisesRegex(ValueError, "No JUnit reports"):
                checker.check_results(self.directory, mode)

    def test_zero_tests_is_not_success(self):
        self.report([])
        with self.assertRaisesRegex(ValueError, "Zero Android tests"):
            checker.check_results(self.directory, "compat")

    def test_every_required_method_is_mandatory(self):
        for missing in checker.NOISE_METHODS:
            self.report(checker.NOISE_METHODS - {missing})
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, missing):
                checker.check_results(self.directory, "noise")

    def test_skipped_live_core_fails_even_with_zero_suite_skip_counter(self):
        root = self.report()
        live = next(c for c in root if c.get("name") == "realCoreAuthorizesKnownKeyAndDeniesApproval")
        ET.SubElement(live, "skipped")
        self.save(root)
        with self.assertRaisesRegex(ValueError, "Test did not pass"):
            checker.check_results(self.directory, "noise")

    def test_failure_and_error_elements_cannot_hide_behind_zero_counters(self):
        for status in ("failure", "error"):
            root = self.report()
            ET.SubElement(root[0], status)
            self.save(root)
            with self.subTest(status=status), self.assertRaisesRegex(ValueError, "Test did not pass"):
                checker.check_results(self.directory, "noise")

    def test_nonzero_suite_status_counters_fail(self):
        for status in ("failures", "errors", "skipped"):
            root = self.report()
            root.set(status, "1")
            self.save(root)
            with self.subTest(status=status), self.assertRaisesRegex(ValueError, status):
                checker.check_results(self.directory, "noise")

    def test_wrong_class_does_not_satisfy_noise_requirement(self):
        self.report(classname="unrelated.DeviceNoiseTest")
        with self.assertRaisesRegex(ValueError, "Required Noise tests missing"):
            checker.check_results(self.directory, "noise")

    def test_suite_count_must_match_cases(self):
        root = self.report()
        root.set("tests", str(len(checker.NOISE_METHODS) + 1))
        self.save(root)
        with self.assertRaisesRegex(ValueError, "counter"):
            checker.check_results(self.directory, "noise")

    def test_duplicate_reported_case_is_rejected(self):
        root = self.report()
        self.save(root, "TEST-duplicate.xml")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            checker.check_results(self.directory, "noise")

    def test_compat_has_tests_and_no_noise_suite(self):
        self.report(["browserPolicy"], "vade.android.integration.ConnectionPolicyTest")
        self.assertIn("tests=1", checker.check_results(self.directory, "compat"))
        self.report(filename="TEST-unexpected-noise.xml")
        with self.assertRaisesRegex(ValueError, "unexpectedly ran DeviceNoiseTest"):
            checker.check_results(self.directory, "compat")

    def test_cli_fails_closed_for_malformed_xml(self):
        (self.directory / "TEST-bad.xml").write_text("<testsuite")
        result = subprocess.run([sys.executable, str(SCRIPT), "--mode", "noise", str(self.directory)],
                                capture_output=True, text=True, check=False)
        self.assertEqual(1, result.returncode)
        self.assertIn("FAIL:", result.stderr)


if __name__ == "__main__":
    unittest.main()
