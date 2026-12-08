"""The fixture-only semantic search cases must not silently skip on every PR."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]


class SemanticFixtureWorkflowTest(unittest.TestCase):
    def test_configured_semantic_sources_are_enabled_in_e2e_ci(self):
        workflow = (ROOT / ".github/workflows/e2e-tests.yml").read_text(encoding="utf-8")
        self.assertIn("com.ditrix.edt.mcp.server.semantic.feature.feature.group", workflow)
        for name, folder, suffix in (("DOC_DIRS", "documentation", "*.md"), ("TEST_DIRS", "tests", "*.feature")):
            self.assertIn(f'export EDT_MCP_SEMANTIC_{name}="$GITHUB_WORKSPACE/tests/fixtures/semantic-search/{folder}"', workflow)
            self.assertTrue(list((ROOT / "tests/fixtures/semantic-search" / folder).glob(suffix)))
        self.assertIn("export EDT_MCP_SEMANTIC_PROVIDER=none", workflow)
        self.assertIn('EDT_MCP_SEMANTIC_FIXTURE_E2E: "1"', workflow)
        test = (ROOT / "tests/e2e/tools/test_semantic_search.py").read_text(encoding="utf-8")
        self.assertIn('call("semantic_index", {"projectName": PROJECT, "action": "start"})', test)
        self.assertIn('call("get_job_status"', test)
