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
import unittest.mock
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

    def test_checkouts_leave_no_token_on_disk(self):
        for path in (ROOT / ".github").rglob("*.y*ml"):
            text = path.read_text(encoding="utf-8")
            self.assertEqual(text.count("actions/checkout@"),
                             len(re.findall(r"persist-credentials: false\b", text)), path.name)

    def test_only_jobs_that_publish_results_may_write_checks(self):
        write = re.compile(r"""(?:checks|pull-requests)["']?\s*:\s*["']?write|write-all""")
        for path in (ROOT / ".github/workflows").glob("*.yml"):
            header, jobs = path.read_text(encoding="utf-8").split("\njobs:", 1)
            if write.search(header):
                # A caller grants what the called workflow's report job needs; every job there restates its own.
                self.assertIn("uses: ./.github/workflows/e2e-tests.yml", jobs, path.name)
            for job in re.split(r"""^  (?=["']?[\w-]+["']?:\s*(?:#.*)?$)""", jobs, flags=re.M):
                if write.search(job):
                    self.assertIn("uses: EnricoMi/publish-unit-test-result-action", job, path.name)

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
            env = stub_env(FIXTURE=str(fixture), GH_EXIT=str(gh_exit),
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


def stub_env(**extra):
    """A minimal environment for a stubbed run: nothing inherited can swap the stub."""
    keep = ("PATH", "SYSTEMROOT", "TEMP", "TMP", "TMPDIR", "HOME", "MSYSTEM")
    return {**{k: os.environ[k] for k in keep if k in os.environ}, **extra}


class MavenRetryTests(unittest.TestCase):
    """The Maven retry wrapper must retry only unambiguously transient diagnostics."""
    RETRY = ROOT / ".github/scripts/mvn-retry.sh"

    # The Maven Central hiccup that produced six red CI runs (issue #1265).
    TYCHO_LOG = (
        "[ERROR] [ERROR] Some problems were encountered while processing the POMs:\n"
        "[ERROR] Unresolveable build extension: Plugin "
        "org.eclipse.tycho:tycho-maven-plugin:5.0.4 or one of its dependencies "
        "could not be resolved:\n"
        "\tFailed to read artifact descriptor for "
        "org.eclipse.tycho:tycho-maven-plugin:jar:5.0.4\n"
        "[ERROR] The build could not read 1 project -> [Help 1]\n"
        "[ERROR]   The project com.ditrix.edt.mcp:parent:1.0.0-SNAPSHOT "
        "(/home/runner/work/EDT-MCP/EDT-MCP/mcp/pom.xml) has 1 error\n"
        "[ERROR]     Unresolveable build extension: Plugin "
        "org.eclipse.tycho:tycho-maven-plugin:5.0.4 or one of its dependencies "
        "could not be resolved:\n"
        "[ERROR]     \tFailed to read artifact descriptor for "
        "org.eclipse.tycho:tycho-maven-plugin:jar:5.0.4\n"
        "[ERROR]     -> [Help 2]\n"
    )
    # A real cause, not a resolution hiccup: it must fail at once.
    NON_PARSEABLE_LOG = "[ERROR] Non-parseable POM /tmp/pom.xml: expected '}'\n"
    # Also what a wrong coordinate prints, but Central printed it for a present plugin
    # on master 54dd93645: retried, and still red after the last attempt.
    MISSING_ARTIFACT_LOG = (
        "[ERROR] Could not find artifact org.eclipse.tycho:tycho-maven-plugin:"
        "jar:5.0.4 in central (https://repo.maven.apache.org/maven2)\n"
    )
    HELP_TRAILER = (
        "[ERROR] -> [Help 1]\n"
        "[ERROR] \n"
        "[ERROR] To see the full stack trace of the errors, re-run Maven with the -e switch.\n"
        "[ERROR] Re-run Maven using the -X switch to enable full debug logging.\n"
        "[ERROR] \n"
        "[ERROR] For more information about the errors and possible solutions, "
        "please read the following articles:\n"
    )
    THROTTLED = ("from/to central (https://repo.maven.apache.org/maven2): "
                 "status code: 429, reason phrase: Too Many Requests (429)")
    # The arch-check plugin download Maven Central throttled (PR #1367, PR #1386).
    CENTRAL_429_LOG = (
        "[ERROR] Plugin org.apache.maven.plugins:maven-resources-plugin:3.4.0 or one of "
        "its dependencies could not be resolved:\n"
        "[ERROR] \tThe following artifacts could not be resolved: "
        "org.apache.maven.plugins:maven-resources-plugin:pom:3.4.0 (absent): "
        "Could not transfer artifact org.apache.maven.plugins:maven-resources-plugin:pom:3.4.0 "
        + THROTTLED + "\n"
        + HELP_TRAILER
        + "[ERROR] [Help 1] http://cwiki.apache.org/confluence/display/MAVEN/PluginResolutionException\n"
    )
    # The same download refused as absent (master 54dd93645).
    CENTRAL_NOT_FOUND_LOG = (
        "[WARNING] The POM for org.apache.maven.plugins:maven-resources-plugin:jar:3.4.0 "
        "is missing, no dependency information available\n"
        "[ERROR] Plugin org.apache.maven.plugins:maven-resources-plugin:3.4.0 or one of "
        "its dependencies could not be resolved:\n"
        "[ERROR] \tCould not find artifact org.apache.maven.plugins:maven-resources-plugin:"
        "jar:3.4.0 in central (https://repo.maven.apache.org/maven2)\n"
        + HELP_TRAILER
        + "[ERROR] [Help 1] http://cwiki.apache.org/confluence/display/MAVEN/PluginResolutionException\n"
    )
    PREFIX_ERROR = (
        "[ERROR] No plugin found for prefix 'pmd' in the current project and in the plugin "
        "groups [org.apache.maven.plugins, org.codehaus.mojo] available from the repositories "
        "[local (/home/runner/.m2/repository), central (https://repo.maven.apache.org/maven2)] "
        "-> [Help 1]\n"
        "[ERROR] \n"
        "[ERROR] [Help 1] http://cwiki.apache.org/confluence/display/MAVEN/NoPluginFoundForPrefixException\n"
    )
    # The PMD goal prefix unresolved because Central throttled the plugin-group metadata.
    PMD_PREFIX_THROTTLED_LOG = (
        "[WARNING] Could not transfer metadata org.apache.maven.plugins/maven-metadata.xml "
        + THROTTLED + "\n"
        + PREFIX_ERROR
    )
    # Look-alikes of the throttling lines: real failures that merely mention them.
    LOOK_ALIKE_LOGS = (
        "[ERROR] /home/runner/work/x/Foo.java:[12,5] cannot find symbol: Could not transfer "
        "artifact a:b:pom:1 " + THROTTLED + "\n",
        "[ERROR] Failed to execute goal org.apache.maven.plugins:maven-surefire-plugin:3.6.1:test "
        "(default-test) on project arch-check: There are test failures: expected 429 from central\n",
        "[ERROR] Failed to execute goal on project arch-check: Could not resolve dependencies: "
        "Could not find artifact a:b:jar:1 in central (https://repo.maven.apache.org/maven2)\n",
        "[ERROR] Could not find artifact a:b:jar:1 in mirror (https://example.org/maven2)\n",
        "[ERROR] Plugin a:b:1 or one of its dependencies could not be resolved: Non-parseable POM\n",
        # A mistyped goal prefix with Central answering normally.
        PREFIX_ERROR,
    )

    def run_retry(self, log, fail_through=3, extra_env=None):
        """Run the real script with a stub mvn; return (CompletedProcess, invocations)."""
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            stub_log = path / "stub.log"
            stub_log.write_text(log, encoding="utf-8", newline="\n")
            args_log = path / "args.log"
            stub = path / "mvn"
            stub.write_text(
                '#!/usr/bin/env bash\n'
                'printf "%s\\n" "$*" >> "$MVN_ARGS_LOG"\n'
                'cat "$MVN_STUB_LOG"\n'
                'n=$(wc -l < "$MVN_ARGS_LOG")\n'
                'if [[ "$n" -le "$MVN_FAIL_THROUGH" ]]; then exit 1; fi\n'
                'exit 0\n',
                encoding="utf-8", newline="\n")
            stub.chmod(0o755)
            env = stub_env(MVN_RETRY_SLEEP_SECONDS="0",
                           MVN_STUB_LOG=str(stub_log),
                           MVN_ARGS_LOG=str(args_log),
                           MVN_FAIL_THROUGH=str(fail_through),
                           **(extra_env or {}))
            # Git Bash does not normalize Windows paths from environment
            # variables. Convert before PATH, and verify the stub is selected so
            # an offline test can never call a real Maven installation.
            script = (
                'set -e; '
                'export RUNNER_TEMP="$PWD"; '
                'if command -v cygpath >/dev/null; then '
                '  export MVN_STUB_LOG="$(cygpath -u "$MVN_STUB_LOG")"; '
                '  export MVN_ARGS_LOG="$(cygpath -u "$MVN_ARGS_LOG")"; '
                'fi; '
                'export PATH="$(dirname "$MVN_STUB_LOG"):$PATH"; '
                'test "$(command -v mvn)" = "$(dirname "$MVN_STUB_LOG")/mvn"; '
                'bash "$1" clean verify --batch-mode'
            )
            result = subprocess.run(["bash", "-c", script, "_", str(self.RETRY)],
                                    cwd=tmp, env=env, text=True, capture_output=True)
            invocations = args_log.read_text().splitlines() if args_log.exists() else []
            return result, invocations

    def test_tycho_resolution_log_is_retried(self):
        result, invocations = self.run_retry(self.TYCHO_LOG)
        self.assertEqual(len(invocations), 3, result.stdout + result.stderr)
        self.assertIn("transient p2 repository failure", result.stdout + result.stderr)

    def test_retry_attempts_force_dependency_refresh(self):
        result, invocations = self.run_retry(self.TYCHO_LOG, fail_through=2)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(invocations), 3)
        # Attempt 1 preserves the caller's arguments; retries add -U.
        self.assertNotIn("-U", invocations[0])
        self.assertIn("-U", invocations[1])
        self.assertIn("-U", invocations[2])

    def test_an_inherited_bash_startup_file_cannot_swap_the_stub(self):
        with tempfile.TemporaryDirectory() as tmp:
            decoy_dir = Path(tmp) / "decoy"
            decoy_dir.mkdir()
            called = Path(tmp) / "decoy-called"
            decoy = decoy_dir / "mvn"
            # Paths are written into the scripts: the probe depends on BASH_ENV alone.
            decoy.write_text(f'#!/usr/bin/env bash\n: > "{called.as_posix()}"\nexit 1\n',
                             encoding="utf-8", newline="\n")
            decoy.chmod(0o755)
            startup = Path(tmp) / "startup.sh"
            startup.write_text(
                f'd="{decoy_dir.as_posix()}"; '
                'if command -v cygpath >/dev/null; then d="$(cygpath -u "$d")"; fi\n'
                'export PATH="$d:$PATH"\n', encoding="utf-8", newline="\n")
            inherited = {"BASH_ENV": startup.as_posix()}
            # Control: handed to the run directly, the startup file must reach the decoy.
            self.run_retry(self.TYCHO_LOG, extra_env=inherited)
            if not called.exists():
                self.skipTest("this bash ignores BASH_ENV, so the swap cannot be staged")
            called.unlink()
            with unittest.mock.patch.dict(os.environ, inherited):
                result, invocations = self.run_retry(self.TYCHO_LOG)
            self.assertFalse(called.exists(), result.stdout + result.stderr)
            self.assertEqual(len(invocations), 3, result.stdout + result.stderr)

    def test_central_refusals_are_retried_and_stay_red_after_the_last_attempt(self):
        for log in (self.CENTRAL_429_LOG, self.CENTRAL_NOT_FOUND_LOG,
                    self.PMD_PREFIX_THROTTLED_LOG, self.MISSING_ARTIFACT_LOG):
            with self.subTest(log=log.splitlines()[0]):
                result, invocations = self.run_retry(log)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(len(invocations), 3, result.stdout + result.stderr)
                self.assertNotIn("not retrying", result.stdout + result.stderr)
                result, invocations = self.run_retry(log, fail_through=2)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn("-U", invocations[2])

    def test_real_failures_are_not_retried(self):
        # Alone, and mixed into a transient log: every line must match to retry.
        for log in (self.NON_PARSEABLE_LOG, *self.LOOK_ALIKE_LOGS):
            # A throttled attempt is the very evidence that excuses the prefix error.
            mixes = (log, self.TYCHO_LOG + log) + (
                () if log == self.PREFIX_ERROR else (self.CENTRAL_429_LOG + log,))
            for mixed in mixes:
                with self.subTest(log=mixed.strip()):
                    result, invocations = self.run_retry(mixed)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertEqual(len(invocations), 1)
                    self.assertIn("not retrying", result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
