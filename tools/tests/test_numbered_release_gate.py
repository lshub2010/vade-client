from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import numbered_release_gate as gate


class StableRelease(unittest.TestCase):
    sha = "a" * 40
    digest = "f" * 64

    def env(self, phase):
        ref = {"candidate": "refs/heads/" + gate.BRANCH, "publish": "refs/tags/" + gate.TAG}[phase]
        return dict(PHASE=phase, GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_REF=ref,
                    GITHUB_WORKFLOW_REF=f"{gate.REPO}/{gate.WORKFLOW}@{ref}",
                    GITHUB_WORKFLOW_SHA=self.sha, GITHUB_SHA=self.sha, GITHUB_REPOSITORY=gate.REPO,
                    GITHUB_RUN_ATTEMPT="1", CANDIDATE="135" if phase == "publish" else "",
                    REVIEWED=self.digest if phase == "publish" else "")

    def test_phase_is_bound_to_single_repo_source_ref_and_attempt(self):
        for phase in ["candidate", "publish"]:
            env = self.env(phase)
            gate.dispatch(env)
            for k, values in {
                    "PHASE": ["", "dispatch"],
                    "GITHUB_EVENT_NAME": ["push", "release"],
                    "GITHUB_REPOSITORY": ["fork/client"],
                    "GITHUB_REF": ["refs/heads/main", "refs/tags/v0.8.0-beta",
                                   self.env("candidate" if phase == "publish" else "publish")["GITHUB_REF"]],
                    "GITHUB_WORKFLOW_REF": ["other", env["GITHUB_WORKFLOW_REF"].upper()],
                    "GITHUB_WORKFLOW_SHA": ["b" * 40],
                    "GITHUB_RUN_ATTEMPT": ["2", ""],
                    "CANDIDATE": ["", "0135"] if phase == "publish" else ["135"],
                    "REVIEWED": ["", self.digest.upper()] if phase == "publish" else [self.digest]
                }.items():
                for value in values:
                    with self.subTest(phase=phase, key=k, value=value), self.assertRaises(ValueError):
                        gate.dispatch({**env, k: value})

    def test_producing_run_is_bound_to_complete_single_attempt_on_candidate_branch(self):
        run = dict(id=12345, workflow_id=419144835, repository={"full_name": gate.REPO},
                   head_repository={"full_name": gate.REPO}, path=gate.WORKFLOW, head_sha=self.sha,
                   head_branch=gate.BRANCH, status="completed", conclusion="success",
                   event="workflow_dispatch", run_attempt=1)
        gate.candidate_run(run, "12345", self.sha)
        for key, invalid in dict(id=12346, workflow_id=777, repository={"full_name": "test/client"},
                                 head_repository={"full_name": "test/client"}, path=".github/workflows/ci.yml",
                                 head_sha="b"*40, head_branch=gate.TAG, status="in_progress",
                                 conclusion="skipped", event="push", run_attempt=2).items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                gate.candidate_run({**run,key:invalid}, "12345", self.sha)

    def test_apk_carries_real_release_identity_not_an_old_renamed_apk(self):
        package = ("package: name='io.github.lshub2010.vade' versionCode='11' "
                   "versionName='0.10.0' platformBuildVersionName='16'")
        gate.apk_version("label\n" + package + "\nsdkVersion:'24'\n")
        for invalid in (package.replace("0.10.0", "0.8.0-beta.1"), package + "\napplication-debuggable", package.replace("'11'", "'10'"),
                        package.replace("lshub2010","thirdparty"), package + "\n" + package,
                        package.replace("versionCode='11'", "versionCode='11' versionCode='9'"), ""):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                gate.apk_version(invalid)


    def test_only_single_pinned_non_debug_signer(self):
        valid = "Signer #1 certificate SHA-256 digest: " + self.digest
        gate.signer(valid, self.digest)
        for report in ("", valid + "\n" + valid, valid + "\nSigner #1 certificate DN: CN=Android Debug",
                       valid.replace(self.digest, "0" * 64)):
            with self.assertRaises(ValueError):
                gate.signer(report, self.digest)

    def test_only_the_exact_stable_tag_can_be_promoted(self):
        from client_release import identity
        self.assertEqual(gate.TAG, "v0.10.0")
        identity("0.10.0", gate.TAG, self.sha, self.sha, "1")
        for tag in ("v0.10.1", "v0.8.0", "v0.10.0-rc1"):
            with self.assertRaises(ValueError):
                identity(tag[1:], tag, self.sha, self.sha, "1")


if __name__ == "__main__":
    unittest.main()
