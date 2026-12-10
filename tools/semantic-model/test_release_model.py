# SPDX-License-Identifier: AGPL-3.0-or-later
"""Release guard tests; never contact GitHub."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import release_model as release


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.model = Path(temp.name) / "model"
        self.output = Path(temp.name) / "stage"
        self.rows = []
        for name in release.ASSETS:
            path = self.model / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(name.encode())
            self.rows.append((name, path.stat().st_size, release.sha256(path)))
        (self.model / "export_manifest.json").write_text(json.dumps({
            "source": release.SOURCE, "revision": "a" * 40, "opset": 17,
            "quantization": "rowwise symmetric U8", "packages": {},
            "files": {name: {"size": size, "sha256": sha} for name, size, sha in self.rows},
        }), encoding="utf-8")
        self.tag = "semantic-model-user2-1c-onnx-int8-1.0.0"
        self.target = "b" * 40
        self.argv = ["release_model.py", str(self.model), str(self.output),
                     "--create-draft", "--target", self.target]

    def java(self, tag):
        return (f'static final String MODEL_RELEASE_TAG = "{tag}";\n'
                'static final String MODEL = "model-int8.onnx";\n'
                'static final List<Asset> ASSETS = List.of(\n'
                + release.java_rows(self.rows) + ');\n')

    def test_draft_requires_target_tag_even_without_optional_check(self):
        old_tag = "semantic-user2-1c-onnx-int8-v1"
        with patch.object(sys, "argv", self.argv), patch.object(
            release.subprocess, "run", return_value=subprocess.CompletedProcess(
                [], 0, stdout=self.java(old_tag))
        ) as run:
            with self.assertRaisesRegex(ValueError, old_tag + ".*" + self.tag):
                release.main()
            run.assert_called_once_with(
                ["git", "show", f"{self.target}:{release.MODEL_STORE}"],
                cwd=release.ROOT, check=True, capture_output=True, encoding="utf-8")
        self.assertFalse(self.output.exists())

    def test_target_asset_mismatch_blocks_draft(self):
        java = self.java(self.tag).replace(self.rows[0][2], "f" * 64)
        with patch.object(sys, "argv", self.argv), patch.object(
            release.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=java)
        ) as run:
            with self.assertRaisesRegex(ValueError, "differs from ModelStore.ASSETS"):
                release.main()
            self.assertEqual(run.call_count, 1)
        self.assertFalse(self.output.exists())

    def test_exact_target_match_allows_draft(self):
        with patch.object(sys, "argv", self.argv), patch.object(
            release.subprocess, "run", return_value=subprocess.CompletedProcess(
                [], 0, stdout=self.java(self.tag))
        ) as run:
            release.main()
            self.assertEqual(run.call_count, 2)
            self.assertEqual(run.call_args_list[0].args[0],
                             ["git", "show", f"{self.target}:{release.MODEL_STORE}"])
            command = run.call_args_list[1].args[0]
            self.assertEqual(command[:4], ["gh", "release", "create", self.tag])
            self.assertEqual(command[command.index("--target") + 1], self.target)
            self.assertIn("--draft", command)
            self.assertIn("--latest=false", command)
        self.assertTrue((self.output / "SHA256SUMS").is_file())
        sums = (self.output / "SHA256SUMS").read_bytes()
        self.assertNotIn(b"\r", sums, "sha256sum -c on Linux treats a CR as part of the file name")
        self.assertNotIn(b"\r", (self.output / "release-notes.md").read_bytes())

    def test_published_model_must_not_be_latest(self):
        with patch.object(release.subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, stdout=json.dumps({"tagName": self.tag, "isDraft": False})),
            subprocess.CompletedProcess([], 0, stdout=json.dumps({"tag_name": self.tag})),
        ]):
            with self.assertRaisesRegex(ValueError, "marked latest"):
                release.verify_published(self.tag)

    def test_published_model_does_not_displace_product(self):
        with patch.object(release.subprocess, "run", side_effect=[
            subprocess.CompletedProcess([], 0, stdout=json.dumps({"tagName": self.tag, "isDraft": False})),
            subprocess.CompletedProcess([], 0, stdout=json.dumps({"tag_name": "v2.27.2"})),
        ]) as run:
            release.verify_published(self.tag)
            self.assertEqual(run.call_count, 2)

    def test_unpublished_model_blocks_verify(self):
        with patch.object(release.subprocess, "run", return_value=subprocess.CompletedProcess(
            [], 0, stdout=json.dumps({"tagName": self.tag, "isDraft": True})
        )) as run:
            with self.assertRaisesRegex(ValueError, "Publish"):
                release.verify_published(self.tag)
            self.assertEqual(run.call_count, 1)

    def test_real_commit_rejects_wrong_tag_before_asset_comparison(self):
        # Exercise actual git show at the CI checkout, not the mocked subprocess.
        target = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=release.ROOT,
                                         encoding="utf-8").strip()
        with self.assertRaisesRegex(ValueError, "pins .* requested release tag"):
            release.check_java([], "semantic-model-user2-1c-onnx-int8-999.0.0", target)


if __name__ == "__main__":
    unittest.main()
