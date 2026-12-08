# SPDX-License-Identifier: AGPL-3.0-or-later
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import io
import tarfile
import zipfile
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
            self.make_archive(file, "a" * 40)
            file.with_name(name + ".sha256").write_text(
                f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {name}\n", encoding="ascii")

    def make_archive(self, file, commit):
        content = f"commit={commit}\nworkflow_run_id=12345\nort_version=1.24.2\n".encode("ascii")
        if file.suffix == ".zip":
            with zipfile.ZipFile(file, "w") as out:
                out.writestr("BUILD-INFO", content)
        else:
            with tarfile.open(file, "w:gz") as out:
                entry = tarfile.TarInfo("BUILD-INFO")
                entry.size = len(content)
                out.addfile(entry, io.BytesIO(content))
        file.with_name(file.name + ".sha256").write_text(
            f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}\n", encoding="ascii")

    def test_draft_rejects_archive_built_from_another_commit(self):
        self.make_archive(self.root / release.ASSETS[1], "b" * 40)
        with patch.object(sys, "argv", ["release_sidecar.py", str(self.root), "--create-draft", "--target", "a" * 40]), patch.object(release, "check_java"), patch.object(release.subprocess, "run") as run:
            with self.assertRaises(ValueError):
                release.main()
            run.assert_not_called()

    def test_published_check_rejects_wrong_target(self):
        rows, _ = release.stage(self.root)
        tag = "semantic-sidecar-rcore-0.1.0"
        model = {"tag_name": tag, "draft": False, "target_commitish": "b" * 40, "assets": [
            {"name": name, "size": size, "digest": "sha256:" + sha} for name, size, sha in rows]}
        with patch.object(release.subprocess, "run", side_effect=[Mock(stdout=json.dumps(model)), Mock(stdout='{"tag_name":"v1.0.0"}')]):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows, "a" * 40)

    def test_missing_or_malformed_build_info_is_rejected(self):
        path = self.root / release.ASSETS[0]
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("rcore-sidecar.exe", b"binary")
        path.with_name(path.name + ".sha256").write_text(
            f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n", encoding="ascii")
        with self.assertRaisesRegex(ValueError, "BUILD-INFO"):
            release.stage(self.root)
        self.make_archive(path, "bad")
        with self.assertRaisesRegex(ValueError, "BUILD-INFO"):
            release.stage(self.root)

    def test_dry_run_reports_provenance_without_release(self):
        from contextlib import redirect_stdout
        output = io.StringIO()
        with patch.object(sys, "argv", ["release_sidecar.py", str(self.root), "--dry-run"]), patch.object(release.subprocess, "run") as run, redirect_stdout(output):
            release.main()
            run.assert_not_called()
        self.assertEqual(2, output.getvalue().count("BUILD-INFO:"))
        self.assertIn("a" * 40, output.getvalue())
        self.assertIn("workflow_run_id", output.getvalue())
        self.assertIn("1.24.2", output.getvalue())

    def test_checksums_and_exact_pins(self):
        rows, paths = release.stage(self.root)
        self.assertEqual(len(paths), 4)
        text = 'static final String SIDECAR_RELEASE_TAG = "semantic-sidecar-rcore-0.1.0";\nstatic final String VERSION = "0.1.0";\nstatic final String SIDECAR_BUILD_COMMIT = "' + "a" * 40 + '";\nASSETS = List.of(\n' + release.java_rows(rows) + ");"
        def git(args, **kwargs):
            return Mock(returncode=0, stdout=text if args[1] == "show" else "refs/heads/release")
        with patch.object(release.subprocess, "run", side_effect=git) as run:
            release.check_java(rows, "semantic-sidecar-rcore-0.1.0", "b" * 40, "a" * 40)
            self.assertEqual(run.call_args.args[0], ["git", "show", "b" * 40 + ":" + release.STORE])
            with self.assertRaises(ValueError):
                release.check_java(rows, "unpublished", "b" * 40, "a" * 40)
            with self.assertRaises(ValueError):
                release.check_java(rows, "semantic-sidecar-rcore-0.1.0", "b" * 40, "c" * 40)
            with self.assertRaises(ValueError):
                release.check_java(rows[::-1], "semantic-sidecar-rcore-0.1.0", "b" * 40, "a" * 40)

    def test_mismatch(self):
        (self.root / release.ASSETS[0]).write_bytes(b"changed")
        with self.assertRaises(ValueError):
            release.stage(self.root)

    def test_draft_requires_explicit_sha(self):
        with patch.object(sys, "argv", ["release_sidecar.py", str(self.root), "--create-draft"]), patch.object(release.subprocess, "run") as run:
            with self.assertRaises(SystemExit):
                release.main()
            run.assert_not_called()

    def ancestry_fixture(self, ancestor, branches):
        rows, _ = release.stage(self.root)
        text = ('static final String SIDECAR_RELEASE_TAG = "semantic-sidecar-rcore-0.1.0";\n'
                'static final String VERSION = "0.1.0";\n'
                'static final String SIDECAR_BUILD_COMMIT = "' + "a" * 40 + '";\nASSETS = List.of(\n'
                + release.java_rows(rows) + ");")
        def git(args, **kwargs):
            if args[1] == "merge-base":
                return Mock(returncode=0 if ancestor else 1, stderr="")
            if args[1] == "rev-parse":
                return Mock(returncode=0, stdout="false\n")
            if args[1] == "for-each-ref":
                return Mock(returncode=0, stdout=branches)
            if args[1] == "show":
                return Mock(returncode=0, stdout=text)
            raise AssertionError(args)
        return rows, git

    def test_target_must_be_ancestor_of_pins(self):
        rows, git = self.ancestry_fixture(False, "refs/heads/example")
        with patch.object(release.subprocess, "run", side_effect=git) as run:
            with self.assertRaisesRegex(ValueError, "ancestor"):
                release.check_java(rows, "semantic-sidecar-rcore-0.1.0", "b" * 40, "a" * 40)
            self.assertEqual(run.call_count, 2)
            self.assertEqual(run.call_args_list[0].args[0], ["git", "merge-base", "--is-ancestor", "a" * 40, "b" * 40])
            self.assertEqual(run.call_args_list[1].args[0], ["git", "rev-parse", "--is-shallow-repository"])

    def test_missing_commit_in_shallow_clone_reports_git_error(self):
        with patch.object(release.subprocess, "run", side_effect=[
                Mock(returncode=128, stderr="fatal: Not a valid commit name"),
                Mock(returncode=0, stdout="true\n")]):
            with self.assertRaisesRegex(ValueError, "128.*Not a valid commit name.*git fetch --unshallow"):
                release.check_java([], "tag", "b" * 40, "a" * 40)

    def test_unproven_ancestry_in_shallow_clone_hints_unshallow(self):
        with patch.object(release.subprocess, "run", side_effect=[
                Mock(returncode=1, stderr=""),
                Mock(returncode=0, stdout="true\n")]):
            with self.assertRaisesRegex(ValueError, "shallow.*git fetch --unshallow"):
                release.check_java([], "tag", "b" * 40, "a" * 40)

    def test_git_error_in_full_clone_is_not_non_ancestor(self):
        with patch.object(release.subprocess, "run", side_effect=[
                Mock(returncode=128, stderr="fatal: bad revision"),
                Mock(returncode=0, stdout="false\n")]):
            with self.assertRaisesRegex(ValueError, "128.*bad revision") as err:
                release.check_java([], "tag", "b" * 40, "a" * 40)
            self.assertNotIn("unshallow", str(err.exception))

    def test_synthetic_pull_request_commit_is_rejected(self):
        rows, git = self.ancestry_fixture(True, "")
        with patch.object(release.subprocess, "run", side_effect=git) as run:
            with self.assertRaisesRegex(ValueError, "push.*workflow_dispatch"):
                release.check_java(rows, "semantic-sidecar-rcore-0.1.0", "b" * 40, "a" * 40)
            self.assertEqual(run.call_count, 2)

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
        model = {"tag_name": tag, "draft": False, "target_commitish": "a" * 40, "assets": [
            {"name": name, "size": size, "digest": "sha256:" + sha} for name, size, sha in rows]}
        with patch.object(release.subprocess, "run", side_effect=[Mock(stdout=json.dumps(model)), Mock(stdout='{"tag_name":"v1.0.0"}')]):
            release.verify_published(tag, rows, "a" * 40)
        with patch.object(release.subprocess, "run", side_effect=[Mock(stdout=json.dumps(model)), Mock(stdout=json.dumps({"tag_name": tag}))]):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows, "a" * 40)
        model["draft"] = True
        with patch.object(release.subprocess, "run", return_value=Mock(stdout=json.dumps(model))):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows, "a" * 40)
        model["draft"] = False
        model["assets"][0]["digest"] = "bad"
        with patch.object(release.subprocess, "run", return_value=Mock(stdout=json.dumps(model))):
            with self.assertRaises(ValueError):
                release.verify_published(tag, rows, "a" * 40)


if __name__ == "__main__":
    unittest.main()
