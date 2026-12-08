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
        self.assertIn("shard: semantic", workflow)
        # Pin all three conditional boundaries, not merely the presence of the
        # optional IU/variables somewhere in the workflow.
        guard = 'if [ "$SHARD" = semantic ]; then'
        self.assertEqual(3, workflow.count(guard))
        overlay, boot, run = [block.split("\n          fi", 1)[0]
                              for block in workflow.split(guard)[1:]]
        self.assertIn('IU="$IU,com.ditrix.edt.mcp.server.semantic.feature.feature.group"', overlay)
        self.assertIn('IU="com.ditrix.edt.mcp.server.feature.feature.group"\n          ' + guard, workflow)
        for var in ("PROVIDER", "DOC_DIRS", "TEST_DIRS"):
            self.assertEqual(1, workflow.count("export EDT_MCP_SEMANTIC_" + var + "="))
            self.assertIn("export EDT_MCP_SEMANTIC_" + var + "=", boot)
        self.assertEqual(1, workflow.count("export EDT_MCP_SEMANTIC_FIXTURE_E2E=1"))
        fixture, core = run.split("\n          else\n", 1)
        self.assertIn("export EDT_MCP_SEMANTIC_FIXTURE_E2E=1", fixture)
        self.assertIn("--tool semantic_search --tool semantic_index", fixture)
        self.assertNotIn("--shard", fixture)
        self.assertIn('len(json.loads(os.environ["CORE_SHARDS"]))', core)
        self.assertIn('--shard "$SHARD/$CORE_TOTAL"', core)
        self.assertNotIn("EDT_MCP_SEMANTIC_", core)
        self.assertNotIn("--filter", core)
        self.assertNotIn("--tool", core)
        self.assertIn('EXPECTED=$((EXPECTED + 1))', workflow)
        self.assertNotIn('EDT_MCP_SEMANTIC_FIXTURE_E2E: "1"', workflow)
        self.assertNotIn('strategy.job-total }}"', workflow)
        test = (ROOT / "tests/e2e/tools/test_semantic_search.py").read_text(encoding="utf-8")
        self.assertIn('call("semantic_index", {"projectName": PROJECT, "action": "start"})', test)
        self.assertIn('call("get_job_status"', test)
