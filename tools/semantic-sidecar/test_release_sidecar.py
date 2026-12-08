# SPDX-License-Identifier: AGPL-3.0-or-later
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch, Mock

import release_sidecar as release


class ReleaseSidecarTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in release.ASSETS:
            file = self.root / name
            file.write_bytes(name.encode("ascii"))
            file.with_name(name + ".sha256").write_text(
                f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {name}\n", encoding="ascii")

    def test_checksums_and_exact_pins(self):
        rows, paths = release.stage(self.root)
        self.assertEqual(len(paths), 4)
        text = 'static final String SIDECAR_RELEASE_TAG = "semantic-sidecar-rcore-0.1.0";\nstatic final String VERSION = "0.1.0";\nASSETS = List.of(\n' + release.java_rows(rows) + ");"
        with patch.object(release.subprocess, "run", return_value=Mock(stdout=text)) as run:
            release.check_java(rows, "semantic-sidecar-rcore-0.1.0", "a" * 40)
            self.assertEqual(run.call_args.args[0], ["git", "show", "a" * 40 + ":" + release.STORE])
            with self.assertRaises(ValueError):
                release.check_java(rows, "unpublished", "a" * 40)
            with self.assertRaises(ValueError):
                release.check_java(rows[::-1], "semantic-sidecar-rcore-0.1.0", "a" * 40)

    def test_mismatch(self):
        (self.root / release.ASSETS[0]).write_bytes(b"changed")
        with self.assertRaises(ValueError):
            release.stage(self.root)

    def test_draft_requires_explicit_sha(self):
        with patch.object(sys, "argv", ["release_sidecar.py", str(self.root), "--create-draft"]), patch.object(release.subprocess, "run") as run:
            with self.assertRaises(SystemExit):
                release.main()
            run.assert_not_called()

    def test_draft_only_after_check(self):
        with patch.object(sys, "argv", ["release_sidecar.py", str(self.root), "--create-draft", "--target", "a" * 40]), patch.object(release, "check_java") as check, patch.object(release.subprocess, "run") as run:
            release.main()
            check.assert_called_once()
            args = run.call_args.args[0]
            self.assertIn("--draft", args)
            self.assertIn("--latest=false", args)
            self.assertEqual(args[args.index("--target") + 1], "a" * 40)

    def test_published_check_rejects_draft_latest_or_wrong_digest(self):
        rows, _ = release.stage(self.root)
        tag = "semantic-sidecar-rcore-0.1.0"
        model = {"tag_name": tag, "draft": False, "assets": [
            {"name": name, "size": size, "digest": "sha256:" + sha} for name, size, sha in rows]}
        with patch.object(release.subprocess, "run", side_effect=[Mock(stdout=json.dumps(model)), Mock(stdout='{"tag_name":"v1.0.0"}')]):
            release.verify_published(tag, rows)
        with patch.object(release.subprocess, "run", side_effect=[Mock(stdout=json.dumps(model)), Mock(stdout=json.dumps({"tag_name": tag}))]):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows)
        model["draft"] = True
        with patch.object(release.subprocess, "run", return_value=Mock(stdout=json.dumps(model))):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows)
        model["draft"] = False
        model["assets"][0]["digest"] = "bad"
        with patch.object(release.subprocess, "run", return_value=Mock(stdout=json.dumps(model))):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows)


if __name__ == "__main__":
    unittest.main()
