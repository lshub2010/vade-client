#!/usr/bin/env python3
"""Require fresh, non-skipped Gradle JUnit results for either Android CI mode."""

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


NOISE_CLASS = "vade.android.integration.DeviceNoiseTest"
NOISE_METHODS = frozenset({
    "wireRejectsMalformedEnvelopes",
    "pinAndBearerPolicy",
    "nativeIdentityRoundTrip",
    "realCoreAuthorizesKnownKeyAndDeniesApproval",
    "realCoreBindsApprovalToCurrentNativeSession",
})


def check_results(directory: Path, mode: str) -> str:
    reports = sorted(directory.glob("TEST-*.xml"))
    if not reports:
        raise ValueError(f"No JUnit reports in {directory}")
    seen = set()
    for report in reports:
        root = ET.parse(report).getroot()
        if root.tag != "testsuite":
            raise ValueError(f"{report.name}: expected a Gradle testsuite")
        cases = root.findall("testcase")
        if int(root.get("tests", "-1")) != len(cases):
            raise ValueError(f"{report.name}: tests counter does not match testcase count")
        for status in ("failures", "errors", "skipped"):
            if int(root.get(status, "0")) != 0:
                raise ValueError(f"{report.name}: {status}={root.get(status)}")
        for case in cases:
            identity = (case.get("classname"), case.get("name"))
            if not all(identity) or identity in seen:
                raise ValueError(f"Missing or duplicate testcase identity: {identity}")
            seen.add(identity)
            if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                raise ValueError(f"Test did not pass: {identity}")
    if not seen:
        raise ValueError("Zero Android tests executed")
    noise_methods = {name for classname, name in seen if classname == NOISE_CLASS}
    if mode == "noise":
        missing = NOISE_METHODS - noise_methods
        if missing:
            raise ValueError(f"Required Noise tests missing: {', '.join(sorted(missing))}")
    elif mode == "compat":
        if noise_methods:
            raise ValueError("Compatibility job unexpectedly ran DeviceNoiseTest")
    else:
        raise ValueError(f"Unknown mode: {mode}")
    return f"PASS: {mode}: reports={len(reports)} tests={len(seen)} failures=0 errors=0 skipped=0"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("noise", "compat"), required=True)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    try:
        print(check_results(args.directory, args.mode))
    except (OSError, ValueError, ET.ParseError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
