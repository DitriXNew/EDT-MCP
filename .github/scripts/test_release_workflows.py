# SPDX-License-Identifier: AGPL-3.0-or-later
"""Offline release and supply chain contracts."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SELECT = ROOT / ".github/scripts/select-product-release.sh"
GUARD = ROOT / ".github/scripts/verify-release-tag.sh"


def fixture_git(repo):
    def git(*args):
        return subprocess.check_output(
            ["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
             "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false", *args],
            cwd=repo, text=True).strip()
    return git


class SupplyChainTests(unittest.TestCase):
    def test_release_deploys_only_after_publication_with_the_triggering_revision(self):
        workflows = ROOT / ".github/workflows"
        release = (workflows / "release.yml").read_text(encoding="utf-8")
        deploy = (workflows / "deploy-update-site.yml").read_text(encoding="utf-8")
        self.assertIn("  workflow_call:", deploy)
        self.assertIn("  workflow_dispatch:", deploy)
        job = release.split("\n  deploy:", 1)[1]
        self.assertIn("needs: publish", job)
        self.assertIn("uses: ./.github/workflows/deploy-update-site.yml", job)
        self.assertNotIn("always()", job)
        self.assertNotIn("contents: write", job)
        for permission in ("contents: read", "attestations: read", "pages: write", "id-token: write"):
            self.assertIn(permission, job)
        self.assertIn('TAG="$GITHUB_REF_NAME"', deploy)
        self.assertIn('verify-release-tag.sh "$TAG" "$GITHUB_SHA"', deploy)
        self.assertIn('gh release download "$TAG"', deploy)
        self.assertIn('--source-ref "refs/tags/$TAG" --source-digest "$COMMIT"', deploy)
        self.assertLess(deploy.index("gh attestation verify"), deploy.index("unzip -q"))
        self.assertLess(deploy.index("unzip -q"), deploy.index("actions/deploy-pages@"))

    def test_bundled_libraries_match_exact_inventory_and_digests(self):
        lib = ROOT / "mcp/bundles/com.ditrix.edt.mcp.server/lib"
        actual = [f"{hashlib.sha256(jar.read_bytes()).hexdigest()}  {jar.name}"
                  for jar in sorted(lib.glob("*.jar"))]
        self.assertTrue(actual)
        self.assertEqual(actual, (lib / "SHA256SUMS").read_text(encoding="ascii").splitlines())

    def test_remote_actions_are_commit_pinned(self):
        for folder in ("actions", "workflows"):
            for path in (ROOT / ".github" / folder).rglob("*.y*ml"):
                for action in re.findall(r"^\s*(?:-\s+)?uses:\s*(\S+)", path.read_text(encoding="utf-8"), re.M):
                    if not action.startswith("./"):
                        self.assertRegex(action, r"^[^@]+@[a-f0-9]{40}$", str(path))

    def test_tag_must_match_trigger_and_be_reachable_from_master(self):
        with tempfile.TemporaryDirectory() as repo:
            git = fixture_git(repo)

            def check(*args):
                return subprocess.run(["bash", str(GUARD), *args], cwd=repo, text=True, capture_output=True)

            git("init", "--quiet", "-b", "master")
            git("commit", "--quiet", "--allow-empty", "-m", "stable")
            sha = git("rev-parse", "HEAD")
            git("tag", "-a", "v1.0.0", "-m", "release")
            git("tag", "v1.0.0-rc")
            git("commit", "--quiet", "--allow-empty", "-m", "later")
            git("update-ref", "refs/remotes/origin/master", "HEAD")
            git("tag", "v1.0.1")
            git("commit", "--quiet", "--allow-empty", "-m", "unmerged")
            git("tag", "v1.0.2")
            for tag in ("v1.0.0", "v1.0.1"):
                commit = git("rev-list", "-n", "1", tag)
                result = check(tag, commit)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), commit)
            for args in (("v1.0.2",), ("v1.0.0-rc",), ("v1.0.1", sha), ("v9.9.9",)):
                with self.subTest(args=args):
                    result = check(*args)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertEqual(result.stdout, "")

    def test_pages_selects_triggering_release_and_refuses_rollback(self):
        workflow = (ROOT / ".github/workflows/deploy-update-site.yml").read_text(encoding="utf-8")
        step = workflow.split("- name: Extract version", 1)[1].split("run: |", 1)[1].split("- name:", 1)[0]
        with tempfile.TemporaryDirectory() as tmp:
            scripts = Path(tmp) / ".github/scripts"
            scripts.mkdir(parents=True)
            (scripts / SELECT.name).write_text('echo v2.0.0\n', encoding="utf-8", newline="\n")
            (scripts / GUARD.name).write_bytes(GUARD.read_bytes())
            git = fixture_git(tmp)
            git("init", "--quiet", "-b", "master")
            git("commit", "--quiet", "--allow-empty", "-m", "stable")
            sha = git("rev-parse", "HEAD")
            git("update-ref", "refs/remotes/origin/master", sha)
            git("tag", "v1.0.0")
            git("tag", "v2.0.0")
            output = Path(tmp) / "outputs"
            for event, ref, digest, valid in (
                    ("push", "v2.0.0", sha, True), ("release", "v2.0.0", sha, True),
                    ("workflow_dispatch", "master", sha, True),
                    ("push", "v1.0.0", sha, False), ("push", "v2.0.0", "0" * 40, False)):
                with self.subTest(event=event, ref=ref, digest=digest):
                    output.write_bytes(b"")
                    env = dict(os.environ, GITHUB_EVENT_NAME=event, GITHUB_REF_NAME=ref,
                               GITHUB_SHA=digest, GITHUB_OUTPUT=output.name)
                    result = subprocess.run(["bash", "-c", step], cwd=tmp, env=env, text=True, capture_output=True)
                    self.assertEqual(result.returncode == 0, valid, result.stderr)
                    self.assertEqual(output.read_text().splitlines(),
                                     ["commit=" + sha, "tag=v2.0.0", "version=2.0.0"] if valid else [])

    def test_jacoco_cache_integrity_and_retry_policy(self):
        action = ROOT / ".github/actions/setup-jacoco"
        spec = (action / "action.yml").read_text(encoding="utf-8")
        self.assertIn("actions/cache/restore@", spec)
        self.assertIn("actions/cache/save@", spec)
        self.assertIn("key: jacoco-${{ steps.pin.outputs.version }}-${{ steps.pin.outputs.sha256 }}", spec)
        for workflow in ("build", "coverage", "e2e-tests"):
            source = (ROOT / f".github/workflows/{workflow}.yml").read_text(encoding="utf-8")
            self.assertEqual(source.count("uses: ./.github/actions/setup-jacoco"), 1)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archive = root / "cached.zip"
            with zipfile.ZipFile(root / "source.zip", "w") as fixture:
                fixture.writestr("lib/jacococli.jar", b"cli")
                fixture.writestr("lib/jacocoagent.jar", b"agent")
            digest = hashlib.sha256((root / "source.zip").read_bytes()).hexdigest()

            def run():
                return subprocess.run(["bash", "-c", """
                    export RUNNER_TEMP="$PWD" VERSION=test ARCHIVE="$PWD/cached.zip" SHA256="$2"
                    curl() {
                        printf '%s\\n' "$@" >> requests
                        while [[ $1 != --output ]]; do shift; done
                        cp source.zip "$2"
                    }
                    source "$1"
                    """, "_", str(action / "install.sh"), digest], cwd=tmp, capture_output=True, text=True)

            result = run()
            self.assertEqual(result.returncode, 0, result.stderr)
            requests = root / "requests"
            args = requests.read_text().splitlines()
            self.assertEqual(args[args.index("--retry") + 1], "5")
            self.assertEqual(args[args.index("--retry-delay") + 1], "60")
            self.assertNotIn("--retry-max-time", args)
            self.assertEqual((root / "jacoco-tools/jacococli.jar").read_bytes(), b"cli")
            self.assertEqual((root / "jacoco-tools/jacocoagent.jar").read_bytes(), b"agent")
            requests.unlink()
            result = run()
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertFalse(requests.exists(), "A valid cache hit must not fetch anything")
            archive.write_bytes(b"corrupt")
            result = run()
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), digest)
            archive.unlink()
            (root / "source.zip").write_bytes(b"wrong bytes")
            result = run()
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("SHA-256 verification failed", result.stderr)
            self.assertFalse(archive.exists())

    def test_downloads_reject_wrong_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            for artifact in ("eclipse", "rustup-init"):
                with self.subTest(artifact=artifact):
                    # Stub the network in the shell that sources the real verification script.
                    result = subprocess.run(["bash", "-c", """
                        export RUNNER_TEMP="$PWD"
                        curl() { printf 'wrong bytes' > "$file"; }
                        script=$1
                        shift
                        source "$script"
                    """, "_", str(ROOT / ".github/scripts/download-pinned.sh"), artifact,
                        "https://example.invalid/archive"], cwd=tmp, text=True, capture_output=True)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("FAILED", result.stdout)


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
