# SPDX-License-Identifier: AGPL-3.0-or-later
"""Offline product release selection contracts."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SELECT = ROOT / ".github/scripts/select-product-release.sh"

class ReleaseSelectionTests(unittest.TestCase):
    @staticmethod
    def release(tag, draft=False, prerelease=False):
        return {"tag_name": tag, "draft": draft, "prerelease": prerelease}

    def select(self, pages, gh_exit=0):
        # Real gh --paginate emits sequential JSON arrays, not one combined array.
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            fixture = path / "pages"
            fixture.write_text("\n".join(json.dumps(page) for page in pages), encoding="utf-8")
            fake = path / "gh"
            fake.write_text('#!/usr/bin/env bash\n'
                            'touch "$(dirname "$FIXTURE")/invoked"\n'
                            'cat "$FIXTURE"\n'
                            'if [[ "$GH_EXIT" != 0 ]]; then echo "simulated pagination failure" >&2; fi\n'
                            'exit "$GH_EXIT"\n', encoding="utf-8", newline="\n")
            fake.chmod(0o755)
            # Git Bash does not normalize Windows paths supplied in environment
            # variables. Convert before dirname/PATH, and verify the fake gh is
            # selected so offline tests can never accidentally call live GitHub.
            env = dict(os.environ, FIXTURE=str(fixture), GH_EXIT=str(gh_exit),
                       GITHUB_REPOSITORY="test/repo")
            result = subprocess.run(["bash", "-c",
                'set -e; if command -v cygpath >/dev/null; then '
                'export FIXTURE="$(cygpath -u "$FIXTURE")"; fi; '
                'export PATH="$(dirname "$FIXTURE"):$PATH"; '
                'test "$(command -v gh)" = "$(dirname "$FIXTURE")/gh"; bash "$1"', "_", str(SELECT)],
                env=env, capture_output=True, text=True)
            self.assertTrue((path / "invoked").is_file(), f"Fake gh was not invoked: {result.stderr}")
            return result

    def test_pagination_ignores_newest_model_and_drafts(self):
        result = self.select([[self.release("semantic-model-1.0.0"), self.release("semantic-sidecar-rcore-0.1.0"), self.release("v9.9.9", draft=True)],
                              [self.release("v1.0.0"), self.release("v2.3.4")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v2.3.4")

    def test_highest_stable_version_across_pages(self):
        result = self.select([[self.release("v2.9.9"), self.release("v99.0.0", prerelease=True),
                               self.release("v100.0.0-rc1"), self.release("vbroken"),
                               self.release("v99.02.3"), self.release("v99.0"),
                               self.release("v99.0.0\n")],
                              [self.release("v.2.10.0"), self.release("v2.9.100")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v.2.10.0")

    def test_version_components_are_compared_without_rounding(self):
        result = self.select([[self.release("v9007199254740992.0.0"),
                               self.release("v9007199254740993.0.0")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v9007199254740993.0.0")

    def test_empty_or_nonproduct_fails(self):
        for pages in ([[]], [[self.release("semantic-model-1.0.0")]],
                      [[self.release("v9.9.9", draft=True)]],
                      [[self.release("v9.9.9", prerelease=True)]],
                      [[self.release("v9.9"), {"tag_name": "v1.2.3", "draft": False}]]):
            with self.subTest(pages=pages):
                result = self.select(pages)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("No published EDT-MCP product release found", result.stderr)

    def test_failed_pagination_cannot_select_from_partial_data(self):
        result = self.select([[self.release("v1.2.3")]], gh_exit=1)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertIn("simulated pagination failure", result.stderr)
        self.assertIn("Failed to fetch all GitHub release pages", result.stderr)


if __name__ == "__main__":
    unittest.main()
