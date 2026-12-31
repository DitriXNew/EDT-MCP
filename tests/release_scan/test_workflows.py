"""Contracts of the workflows that run the release scan; read as text, the scan keeps to the standard library."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

from scanner import release

GITHUB = Path(__file__).resolve().parents[2] / ".github"
WORKFLOWS = GITHUB / "workflows"


def text(name: str) -> str:
    return (WORKFLOWS / name).read_text(encoding="utf-8")


def permissions(source: str) -> dict[str, str]:
    """The workflow-level permissions block."""
    block = re.search(r"^permissions:\n((?:[ \t]+\S.*\n)+)", source, re.M)
    return dict(re.findall(r"^[ \t]+([\w-]+):[ \t]*([\w-]+)", block.group(1), re.M)) if block else {}


def scan_job(name: str) -> str:
    return re.search(r"^  scan:\n((?:    .*\n|\s*\n)+)", text(name) + "\n", re.M)[1]  # type: ignore[index]


def steps(name: str) -> list[str]:
    """The steps of the scan job, each with its comments cut off."""
    body = re.sub(r"(?m)^ *#.*\n", "", scan_job(name).split("    steps:\n", 1)[1])
    return ["      - " + s for s in re.split(r"(?m)^      - ", body) if s.strip()]


def minutes(source: str, indent: int) -> int:
    return int(re.search(rf"(?m)^ {{{indent}}}timeout-minutes: (\d+)$", source)[1])  # type: ignore[index]


BOTH = ("e2e-tests.yml", "release-scan.yml")


class Workflows(unittest.TestCase):
    def test_every_caller_of_the_e2e_gate_grants_what_the_scan_job_asks_for(self) -> None:
        # GitHub checks a nested job's permissions before its if:, so a caller without them does not start at all
        callers = [f for f in sorted(WORKFLOWS.glob("*.yml")) if "uses: ./.github/workflows/e2e-tests.yml" in f.read_text(encoding="utf-8")]
        self.assertTrue(callers)
        for f in callers:
            self.assertIn(permissions(f.read_text(encoding="utf-8")).get("actions"), ("read", "write"), f.name)

    def test_no_step_can_turn_a_check_red(self) -> None:
        for name in BOTH:
            found = steps(name)
            self.assertGreater(len(found), 10)
            for step in found:
                self.assertIn("\n        continue-on-error: true\n", step, f"{name}: {step.splitlines()[0]}")
        self.assertRegex(scan_job("e2e-tests.yml"), r"(?m)^    continue-on-error: true$")

    def test_the_result_is_there_before_the_setup_and_told_whatever_happened(self) -> None:
        for name in BOTH:
            found = steps(name)
            self.assertIn("actions/checkout", found[0])
            self.assertIn("ci.py begin", found[1])
            finish = next(i for i, s in enumerate(found) if "ci.py finish" in s)
            upload = next(i for i, s in enumerate(found) if "id: upload" in s)
            self.assertLess(finish, upload, "finish may write the result anew")
            for step in (found[finish], found[upload], found[-1]):
                self.assertIn("if: always()", step)
            self.assertIn("if-no-files-found: error", found[upload])
            self.assertIn("steps.upload.outcome == 'failure'", found[-1])

    def test_only_the_result_and_the_sealed_observation_are_uploaded(self) -> None:
        for name in BOTH:
            uploads = [s for s in steps(name) if "actions/upload-artifact" in s]
            paths = [re.search(r"(?m)^          path: (.+)$", s)[1] for s in uploads]  # type: ignore[index]
            self.assertEqual(paths, ["${{ env.RESULT }}", *(["release-scan-baseline/observation.json"] if name == "e2e-tests.yml" else [])])
            self.assertNotIn("--evidence", scan_job(name), "raw answers stay on the machine")

    def test_the_token_is_in_no_step_that_runs_code_of_the_pull_request(self) -> None:
        self.assertNotIn("github.token", scan_job("release-scan.yml"))
        held = [s for s in steps("e2e-tests.yml") if "github.token" in s or "GH_TOKEN" in s]
        self.assertEqual(len(held), 1)
        for word in ("python", "tests/", ".github/", "mvn", "uses:"):
            self.assertNotIn(word, held[0])
        for name in BOTH:
            for step in steps(name):
                if "actions/checkout" in step:
                    self.assertIn("persist-credentials: false", step)

    def test_the_budget_ends_before_the_step_and_the_step_before_the_job(self) -> None:
        for name in BOTH:
            found = steps(name)
            scan = next(s for s in found if "scan.py" in s)
            budget = int(re.search(r"--budget (\d+)", scan)[1]) / 60  # type: ignore[index]
            others = sum(minutes(s, 8) for s in found if s is not scan and "timeout-minutes" in s)
            self.assertLess(budget + 5, minutes(scan, 8), name)
            self.assertLessEqual(minutes(scan, 8) + others + 10, minutes(scan_job(name), 4), name)

    def test_the_scanner_installs_the_edt_of_the_e2e_gate(self) -> None:
        source = text("e2e-tests.yml")
        env = dict(re.findall(r'(?m)^  ([A-Z0-9_]+): "([^"]+)"$', source))
        inputs = dict(re.findall(r"(?m)^      ([a-z0-9-]+):\n(?:        .*\n)*?        default: \"([^\"]+)\"$", source))
        self.assertEqual(release.IUS, ["com._1c.g5.v8.dt.feature.feature.group", *(env[k] for k in ("PLATFORM_SUPPORT_IU", "PROFILING_IU", "BSL_EXTENSION_IU", "EXTENSION_IU", "BP_SCHEME_IU", "V8CODESTYLE_IU", "THIRDPARTY_IU"))])
        self.assertEqual(release.repos("2026.2")[0], env["EDT_P2"].replace("${{ inputs.edt }}", "2026.2"))
        self.assertEqual(release.repos("2026.2")[1:], [inputs["eclipse-p2"], env["ORBIT_P2"], inputs["orbit-simrel-p2"]])
        self.assertEqual(release.ECLIPSE, inputs["eclipse-archive"])

    def test_a_change_of_the_base_key_runs_the_gate_with_the_variant(self) -> None:
        self.assertIn('".github/scripts/edt-base-key.sh"', text("e2e-2027.1-languagetool.yml"))

    def test_the_manual_run_names_both_builds(self) -> None:
        source = text("release-scan.yml")
        for name in ("head", "base"):
            self.assertRegex(source, rf"(?m)^      {name}:\n        description: .*\n        required: true$")
        self.assertRegex(source, r"(?m)^          ref: master$")

    def test_the_scanner_tests_are_not_part_of_the_blocking_build(self) -> None:
        self.assertNotIn("release_scan", text("build.yml"))
        for name in BOTH:
            self.assertTrue(any("unittest discover -s tests/release_scan" in s and "id: tests" in s for s in steps(name)))


if __name__ == "__main__":
    unittest.main()
