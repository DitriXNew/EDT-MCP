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

    def gpu_fixture(self, manifest_fp16=True):
        rows = []
        for name in release.GPU_ASSETS:
            path = self.model / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(name.encode())
            rows.append((name, path.stat().st_size, release.sha256(path)))
        manifest = json.loads((self.model / "export_manifest.json").read_text(encoding="utf-8"))
        manifest["files"].update({name: {"size": size, "sha256": sha} for name, size, sha in rows})
        if manifest_fp16:
            manifest["fp16"] = "model-fp16.onnx: convert_float_to_float16"
        (self.model / "export_manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        return rows

    def gpu_java(self, gpu_tag, gpu_row, graph="GPU_MODEL_ASSET"):
        return (self.java(self.tag) + f'static final String GPU_MODEL_RELEASE_TAG = "{gpu_tag}";\n'
                'static final String GPU_MODEL = "model-fp16.onnx";\n'
                f'static final Asset GPU_MODEL_ASSET = new Asset(GPU_MODEL, {gpu_row[1]}, "{gpu_row[2]}");\n'
                f'static final List<Asset> GPU_ASSETS = java.util.stream.Stream.concat(java.util.stream.Stream.of({graph}),\n'
                '        ASSETS.stream().filter(a -> !a.name().equals(MODEL))).toList();\n')

    def test_fp16_release_checks_the_gpu_tag_and_shares_the_int8_rows(self):
        rows = self.gpu_fixture()
        gpu_tag = "semantic-model-user2-1c-onnx-fp16-1.0.0"
        argv = self.argv[:2] + ["--variant", "fp16"] + self.argv[2:]
        with patch.object(sys, "argv", argv), patch.object(
            release.subprocess, "run", return_value=subprocess.CompletedProcess(
                [], 0, stdout=self.gpu_java(gpu_tag, rows[0]))
        ) as run:
            release.main()
            command = run.call_args_list[1].args[0]
            self.assertEqual(command[:4], ["gh", "release", "create", gpu_tag])
            self.assertEqual(command[command.index("--title") + 1], "USER2-1C ONNX fp16 1.0.0")
        self.assertTrue((self.output / "model-fp16.onnx").is_file())
        self.assertFalse((self.output / "model-int8.onnx").exists())
        notes = (self.output / "release-notes.md").read_text(encoding="utf-8")
        self.assertIn("--fp16", notes)
        self.assertIn("Conversion: ", notes)
        self.assertNotIn("Quantization:", notes)
        notice = (self.output / "NOTICE").read_text(encoding="utf-8")
        self.assertIn("float16", notice)
        self.assertNotIn("int8", notice)

    def test_fp16_release_rejects_a_stale_gpu_hash(self):
        rows = self.gpu_fixture()
        stale = (rows[0][0], rows[0][1], "f" * 64)
        with self.assertRaisesRegex(ValueError, "differs from ModelStore.ASSETS"):
            with patch.object(release.subprocess, "run", return_value=subprocess.CompletedProcess(
                    [], 0, stdout=self.gpu_java("t", stale))):
                release.check_java(rows, "t", "b" * 40, "fp16")

    def test_fp16_release_rejects_gpu_assets_wired_to_another_graph(self):
        rows = self.gpu_fixture()
        with patch.object(release.subprocess, "run", return_value=subprocess.CompletedProcess(
                [], 0, stdout=self.gpu_java("t", rows[0], graph="ASSETS.get(0)"))):
            with self.assertRaisesRegex(ValueError, "GPU_ASSETS is not GPU_MODEL_ASSET"):
                release.check_java(rows, "t", "b" * 40, "fp16")

    def test_fp16_release_ignores_commented_out_wiring(self):
        rows = self.gpu_fixture()
        java = self.gpu_java("t", rows[0]).replace("static final List<Asset> GPU_ASSETS", "/* static final List<Asset> GPU_ASSETS")
        java = java.replace(".toList();\n", ".toList(); */\nstatic final List<Asset> GPU_ASSETS = ASSETS;\n")
        with patch.object(release.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=java)):
            with self.assertRaisesRegex(ValueError, "GPU_ASSETS is not GPU_MODEL_ASSET"):
                release.check_java(rows, "t", "b" * 40, "fp16")

    def test_fp16_release_rejects_the_int8_tag(self):
        rows = self.gpu_fixture()
        with patch.object(release.subprocess, "run", return_value=subprocess.CompletedProcess(
                [], 0, stdout=self.gpu_java("semantic-model-user2-1c-onnx-fp16-1.0.0", rows[0]))):
            with self.assertRaisesRegex(ValueError, "pins .*fp16.* requested release tag"):
                release.check_java(rows, self.tag, "b" * 40, "fp16")

    def test_fp16_release_requires_the_fp16_export(self):
        self.gpu_fixture(manifest_fp16=False)
        with self.assertRaisesRegex(ValueError, "--fp16"):
            release.stage(self.model, self.output, "1.0.0", False, variant="fp16")
        self.assertFalse(self.output.exists())

    def test_real_commit_rejects_wrong_tag_before_asset_comparison(self):
        # Exercise actual git show at the CI checkout, not the mocked subprocess.
        target = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=release.ROOT,
                                         encoding="utf-8").strip()
        with self.assertRaisesRegex(ValueError, "pins .* requested release tag"):
            release.check_java([], "semantic-model-user2-1c-onnx-int8-999.0.0", target)


if __name__ == "__main__":
    unittest.main()
