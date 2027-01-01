"""Fail-closed entry gates for the single coordinated v0.10.0 release."""
import json
import os
import re
import sys

TAG = "v0.10.0"
BRANCH = "release/" + TAG
REPO = "lshub2010/vade-client"
WORKFLOW = ".github/workflows/release.yml"
WORKFLOW_ID = 419144835


def require(value, message):
    if not value:
        raise ValueError(message)


def dispatch(env):
    phase = env["PHASE"]
    ref = {"candidate": "refs/heads/" + BRANCH, "publish": "refs/tags/" + TAG}.get(phase)
    require(ref and env["GITHUB_EVENT_NAME"] == "workflow_dispatch"
            and env["GITHUB_REPOSITORY"] == REPO and env["GITHUB_REF"] == ref
            and env["GITHUB_WORKFLOW_REF"] == f"{REPO}/{WORKFLOW}@{ref}"
            and env["GITHUB_WORKFLOW_SHA"] == env["GITHUB_SHA"]
            and re.fullmatch(r"[0-9a-f]{40}", env["GITHUB_SHA"])
            and env["GITHUB_RUN_ATTEMPT"] == "1", "wrong release source, phase, ref or attempt")
    if phase == "publish":
        require(re.fullmatch(r"[1-9][0-9]*", env["CANDIDATE"])
                and re.fullmatch(r"[0-9a-f]{64}", env["REVIEWED"]),
                "publish requires the exact candidate run and reviewed manifest")
    else:
        require(not env["CANDIDATE"] and not env["REVIEWED"], "candidate takes no publish receipt")


def candidate_run(run, expected_id, sha):
    require(str(run["id"]) == expected_id and run["workflow_id"] == WORKFLOW_ID
            and run["path"] == WORKFLOW and run["repository"]["full_name"] == REPO
            and run["head_repository"]["full_name"] == REPO and run["event"] == "workflow_dispatch"
            and run["head_sha"] == sha and run["head_branch"] == BRANCH
            and run["run_attempt"] == 1 and run["status"] == "completed"
            and run["conclusion"] == "success", "candidate run does not match the approved source")


def apk_version(badging):
    require(not any(line.strip() == "application-debuggable" for line in badging.splitlines()),
            "debuggable Android build")
    packages = [line for line in badging.splitlines() if line.startswith("package:")]
    require(len(packages) == 1, "expected one APK package identity")
    fields = re.findall(r"(?:^| )([a-zA-Z]+)='([^']*)'", packages[0])
    for key, expected in (("name", "io.github.lshub2010.vade"), ("versionCode", "11"),
                          ("versionName", TAG[1:])):
        require([value for field, value in fields if field == key] == [expected],
                "wrong APK package or version")


def signer(report, expected):
    require(re.fullmatch("[a-fA-F0-9]{64}", expected), "missing release certificate fingerprint")
    signed_by = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$",
                           report, re.MULTILINE)
    require([value.lower() for value in signed_by] == [expected.lower()], "unexpected Android signer")
    require("CN=Android Debug" not in report, "Android debug certificate")


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["dispatch"]:
            dispatch(os.environ)
        elif sys.argv[1:] == ["run"]:
            candidate_run(json.load(sys.stdin), os.environ["CANDIDATE"], os.environ["GITHUB_SHA"])
        elif sys.argv[1:] == ["signer"]:
            signer(sys.stdin.read(), os.environ["EXPECTED_SIGNER"])
        elif sys.argv[1:] == ["apk"]:
            apk_version(sys.stdin.read())
        else:
            raise ValueError("expected dispatch, run, signer or apk")
    except (ValueError, TypeError, KeyError) as error:
        raise SystemExit(f"numbered release refused: {error}") from None
