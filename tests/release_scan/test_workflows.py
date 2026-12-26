"""Contracts of the workflows that run the release scan; read as text, the scanner keeps to the standard library."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github" / "workflows"


def permissions(text: str) -> dict[str, str]:
    """The workflow-level permissions block."""
    block = re.search(r"^permissions:\n((?:[ \t]+\S.*\n)+)", text, re.M)
    return dict(re.findall(r"^[ \t]+([\w-]+):[ \t]*([\w-]+)", block.group(1), re.M)) if block else {}


def scan_step(text: str) -> str:
    """The run block of the step that pipes scan.py through tee."""
    lines = text.splitlines()
    end = next(i for i, line in enumerate(lines) if "scan.py" in line and "| tee" in line)
    start = max(i for i in range(end) if lines[i].strip() == "run: |")
    return "\n".join(lines[start:end + 1])


class Workflows(unittest.TestCase):
    def test_every_caller_of_the_e2e_gate_grants_what_the_scan_job_asks_for(self) -> None:
        # GitHub checks a nested job's permissions before its if:, so a caller without them does not start at all
        callers = [f for f in sorted(WORKFLOWS.glob("*.yml")) if "uses: ./.github/workflows/e2e-tests.yml" in f.read_text(encoding="utf-8")]
        self.assertTrue(callers)
        for f in callers:
            self.assertIn(permissions(f.read_text(encoding="utf-8")).get("actions"), ("read", "write"), f.name)

    def test_a_finding_does_not_end_the_scan_step_before_its_warning(self) -> None:
        for name in ("e2e-tests.yml", "release-scan.yml"):
            step = scan_step((WORKFLOWS / name).read_text(encoding="utf-8"))
            sets = re.findall(r"^\s*set ([-+]\S*)", step, re.M)
            self.assertTrue(sets and "+e" in sets[-1], f"{name}: the shell runs with -e, so scan.py's exit code would end the step")

    def test_the_scan_job_never_fails_the_e2e_run(self) -> None:
        text = (WORKFLOWS / "e2e-tests.yml").read_text(encoding="utf-8")
        job = re.search(r"^  scan:\n((?:    .*\n|\n)+)", text, re.M)
        self.assertIsNotNone(job)
        self.assertRegex(job.group(1), r"(?m)^    continue-on-error: true$")


if __name__ == "__main__":
    unittest.main()
