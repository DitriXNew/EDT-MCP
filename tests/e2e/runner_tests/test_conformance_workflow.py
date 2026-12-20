"""Both live protocol gates run on one stand, and a failure of one does not skip the other."""

import json
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]


class ConformanceWorkflowTest(unittest.TestCase):
    def test_one_stand_runs_both_suites_and_neither_hides_the_other(self):
        workflow = (ROOT / ".github/workflows/conformance.yml").read_text(encoding="utf-8")
        jobs = dict(re.findall(r"^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)", workflow.split("\njobs:\n")[1],
                               re.MULTILINE | re.DOTALL))
        self.assertEqual(sorted(jobs), ["build", "conformance"])
        job = jobs["conformance"]
        self.assertEqual(job.count("uses: ./.github/actions/setup-edt"), 1)
        self.assertIn("        id: edt\n", job)
        legacy, modern = job.split("      - name: Run MCP 2026-07-28 conformance and Skills\n")
        modern = modern.split("      - name:")[0]
        self.assertIn("--expected-failures tests/conformance/baseline.yml", legacy)
        self.assertNotIn("modern.sh", legacy)
        self.assertIn("        if: ${{ !cancelled() && steps.edt.outcome == 'success' }}\n", modern)
        self.assertNotIn("continue-on-error", job)
        self.assertIn("bash tests/conformance/modern.sh http://127.0.0.1:8765/mcp --locked", modern)
        self.assertIn("npm ci --prefix .github/conformance-modern --ignore-scripts", modern)
        lock = json.loads((ROOT / ".github/conformance-modern/package-lock.json").read_text(encoding="utf-8"))
        package = "@modelcontextprotocol/conformance"
        version = lock["packages"]["node_modules/" + package]["version"]
        script = (ROOT / "tests/conformance/modern.sh").read_text(encoding="utf-8")
        self.assertIn(package + "@" + version + ")", script)
        self.assertIn(".github/conformance-modern/node_modules/" + package + "/dist/index.js", script)
        self.assertIn("--locked", script)
        self.assertIn("baseline-2026-07-28.yml", script)
        self.assertIn("--spec-version 2026-07-28", script)
        self.assertNotIn("sep-2164-resource-not-found",
                         (ROOT / "tests/conformance/baseline-2026-07-28.yml").read_text(encoding="utf-8"))
