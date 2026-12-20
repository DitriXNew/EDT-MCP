"""Keep both live protocol gates independent on the same stand configuration."""

import json
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]


class ConformanceWorkflowTest(unittest.TestCase):
    def test_two_stands_share_build_and_use_separate_suites(self):
        workflow = (ROOT / ".github/workflows/conformance.yml").read_text(encoding="utf-8")
        jobs = dict(re.findall(r"^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)", workflow.split("\njobs:\n")[1],
                               re.MULTILINE | re.DOTALL))
        self.assertIn("modern", jobs.keys())
        legacy, modern = jobs["conformance"], jobs["modern"]
        for job in (legacy, modern):
            self.assertIn("    needs: build\n", job)
            self.assertIn("uses: ./.github/actions/setup-edt", job)
            self.assertIn("name: mcp-plugin-p2", job)

        def setup(job):
            return job.split("    steps:")[1].split("      - name: Run MCP")[0]

        self.assertEqual(setup(legacy), setup(modern))
        self.assertIn("--expected-failures tests/conformance/baseline.yml", legacy)
        self.assertNotIn("modern.sh", legacy)
        self.assertIn("bash tests/conformance/modern.sh http://127.0.0.1:8765/mcp --locked", modern)
        self.assertIn('EDT_MCP_GUIDED_WORKFLOWS: "false"', modern)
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
