"""
e2e tests for switch_git_branch (kind: action).

WHAT THE TOOL DOES
------------------
switch_git_branch performs a headless EGit checkout of a project's git repository
onto another branch, after pre-checks (branch exists, not already on it, working
tree clean) and a bounded background Job.

RESPONSE SHAPE
--------------
JSON tool (getResponseType() == JSON); payload in r.structured:
  success:  {"success": true, "previousBranch", "branch", "bindings"?}
  error:    {"success": false, "error": "..."}

CI ISOLATION
------------
PROJECT lives in the plugin's own checkout. Only pre-check refusals may target it.
The real switch uses a unique external EDT project in a disposable repository.

JOB MODE (#1080)
----------------
The pre-checks answer in the call. Follow an accepted checkout through get_job_status.
"""

import os
from pathlib import Path
import subprocess
import tempfile
import uuid

from harness import (
    E2ESkip,
    call,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_ok,
    e2e_test,
    follow_pending,
    PROJECT,
    rooted,
    wait_for_named_projects_ready,
    _git,
)

NONEXISTENT_PROJECT = "NoSuchProject_sgb_zzz"
NONEXISTENT_BRANCH = "no_such_branch_sgb_zzz"


@e2e_test(tool="switch_git_branch", kind="action")
def test_short_name_checks_out_the_branch_when_a_tag_names_another_commit():
    name = "ZZGitSwitch" + uuid.uuid4().hex[:10]
    branch = "release-" + name
    with tempfile.TemporaryDirectory(prefix="edt_git_switch_") as root:
        folder = Path(root).resolve() / name
        env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}

        def git(*args):
            return subprocess.run(
                ["git", "-c", "core.hooksPath=", "-c", "init.templateDir=", "-c", "commit.gpgSign=false",
                 "-c", "core.autocrlf=false",
                 "-c", "user.name=EDT tests", "-c", "user.email=tests@example.invalid", *args],
                cwd=root, env=env, check=True, capture_output=True, text=True, timeout=60,
            ).stdout.strip()

        def properties():
            model = call("get_configuration_properties", {"projectName": name})
            assert_ok(model, "read the disposable project's configuration")
            assert "projectName: " + name in model.text, model.text
            return model.text

        try:
            created = follow_pending(call("create_project", {"projectKind": "configuration", "name": name,
                                    "location": rooted(str(folder))}), "create disposable project", writes=True)
            assert_ok(created, "create disposable project")
            assert created.structured["project"] == name and created.structured["placement"] == "external"
            assert (folder / ".project").is_file()
            states = wait_for_named_projects_ready([name], ctx="before branch switch")
            assert states.get(name) == "ready", states
            git("init", "-q", "-b", "trunk")
            assert Path(git("rev-parse", "--show-toplevel")).resolve() == Path(root).resolve()
            marker = folder / "version.txt"
            marker.write_bytes(b"branch\n")
            git("add", "-f", "--", name + "/version.txt")
            git("commit", "-qm", "branch commit")
            target = git("rev-parse", "HEAD")
            git("branch", branch)
            marker.write_bytes(b"tag\n")
            git("commit", "-qam", "tag commit")
            git("tag", "--no-sign", branch)
            tag = git("rev-parse", "refs/tags/" + branch)
            assert tag != target

            branches = call("list_git_branches", {"projectName": name})
            assert_ok(branches, "confirm EDT sees the disposable repository")
            assert "**Current:** trunk" in branches.text and branch in branches.text, branches.text
            before = properties()
            full_tag = "refs/tags/" + branch
            refused = follow_pending(call("switch_git_branch", {"projectName": name, "branch": full_tag}),
                                     "explicit tag", writes=True)
            error = assert_error(refused, "explicit tag")
            assert_error_quality(error, names=[full_tag, "not a branch"], suggests=["list_git_branches"])
            duplicate = follow_pending(call("create_git_branch", {"projectName": name, "branch": branch,
                                       "checkout": True}), "duplicate branch", writes=True)
            error = assert_error(duplicate, "duplicate branch")
            assert_error_quality(error, names=["refs/heads/" + branch], suggests=["switch_git_branch"])
            assert git("symbolic-ref", "HEAD") == "refs/heads/trunk"
            assert git("rev-parse", "refs/heads/" + branch) == target and git("rev-parse", full_tag) == tag
            assert git("rev-parse", "HEAD") == tag and marker.read_bytes() == b"tag\n"
            assert git("status", "--porcelain", "--untracked-files=no") == ""
            assert properties() == before

            switched = follow_pending(call("switch_git_branch", {"projectName": name, "branch": branch,
                                      "waitSeconds": 0}), "checkout by short name", writes=True)
            assert_ok(switched, "checkout by short name")
            data = switched.structured
            assert data["success"] is True and data["previousBranch"] == "trunk" and data["branch"] == branch, data
            assert git("symbolic-ref", "HEAD") == "refs/heads/" + branch
            assert git("rev-parse", "HEAD") == target and marker.read_text() == "branch\n"
            assert git("rev-parse", full_tag) == tag

            next_branch = branch + "-next"
            new = follow_pending(call("create_git_branch", {"projectName": name, "branch": next_branch,
                                 "startPoint": branch, "checkout": True}), "create from branch", writes=True)
            assert_ok(new, "create from branch")
            assert new.structured["created"] is True and new.structured["checkedOut"] is True, new.structured
            assert git("symbolic-ref", "HEAD") == "refs/heads/" + next_branch and git("rev-parse", "HEAD") == target

            # On an opted-in stand exercise the native process and the queued merge in the same isolated tree.
            if os.environ.get("EDT_MCP_GIT_E2E", "").strip() not in ("", "0", "false", "no"):
                marker.write_bytes(b"local edit\n")
                restored = call("git", {"projectName": name, "command": "checkout -- " + name + "/version.txt"})
                assert_ok(restored, "restore one path")
                assert restored.structured["exitCode"] == 0 and marker.read_text() == "branch\n"
                merged = follow_pending(call("git", {"projectName": name, "command": "merge --ff-only trunk",
                                             "waitSeconds": 0}), "fast-forward the new branch", writes=True)
                assert_ok(merged, "fast-forward the new branch")
                assert merged.structured["exitCode"] == 0 and marker.read_text() == "tag\n"
                assert git("symbolic-ref", "HEAD") == "refs/heads/" + next_branch and git("rev-parse", "HEAD") == tag
        finally:
            listed = call("list_projects", {"format": "json"})
            assert_ok(listed, "look up the disposable project for cleanup")
            if any(row["name"] == name for row in listed.structured["projects"]):
                removed = follow_pending(call("delete_project", {"projectName": name, "deleteContent": False,
                                         "confirm": True}), "unregister disposable project", writes=True)
                assert_ok(removed, "unregister disposable project")
    assert_no_diff("the real switch must leave the shared fixture clean")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (CI-safe: every case is rejected before any checkout runs)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="switch_git_branch", kind="action")
def test_missing_projectname_errors_with_hint():
    """No projectName -> the shared required-arg guard fires, names the parameter,
    and steers to list_projects."""
    r = call("switch_git_branch", {"branch": "main"})
    err = assert_error(r, "missing projectName")
    assert_error_quality(err, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName must name it and steer to list_projects")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="switch_git_branch", kind="action")
def test_missing_branch_errors_clearly():
    """A real project but no branch -> the tool's own required-arg guard fires,
    naming the missing parameter."""
    r = call("switch_git_branch", {"projectName": PROJECT})
    err = assert_error(r, "missing branch")
    assert_error_quality(err, names=["branch"],
                         ctx="missing branch must name the parameter")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="switch_git_branch", kind="action")
def test_nonexistent_project_errors_with_hint():
    """A non-existent project cannot resolve a repository -> 'not found' error
    naming the bad value and steering to list_projects."""
    r = call("switch_git_branch", {"projectName": NONEXISTENT_PROJECT, "branch": "main"})
    err = assert_error(r, "nonexistent project")
    assert_error_quality(err, names=[NONEXISTENT_PROJECT], suggests=["list_projects"],
                         ctx="nonexistent project is named in the not-found error")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="switch_git_branch", kind="action")
def test_nonexistent_branch_names_it_and_the_current_branch():
    """A real project but an unknown branch -> Repository.findRef returns null ->
    an actionable error naming BOTH the bad branch AND the branch currently checked
    out (independent ground truth via a direct `git` call, NOT the tool under test —
    anti-cheat: this proves the error message reflects the REAL repo state, not a
    hardcoded placeholder)."""
    current = _git("rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    if not current:
        raise AssertionError("could not determine the plugin repo's current branch via git")
    if current == "HEAD":
        # Detached HEAD (the CI checkout): the tool honestly reports the commit SHA instead
        # of a branch name - keep the same independent ground truth, just in SHA form.
        current = _git("rev-parse", "HEAD").stdout.strip()

    r = call("switch_git_branch", {"projectName": PROJECT, "branch": NONEXISTENT_BRANCH})
    err = assert_error(r, "nonexistent branch")
    assert_error_quality(err, names=[NONEXISTENT_BRANCH, current], suggests=["list_git_branches"],
                         ctx="nonexistent branch must name the bad value, the current branch, "
                             "and steer to list_git_branches")
    assert_no_diff("a rejected call must not touch the fixture or the plugin repo's checkout")


@e2e_test(tool="switch_git_branch", kind="action")
def test_switching_to_the_current_branch_is_rejected():
    """Switching to the branch already checked out must be an 'already on it' error,
    never a silent no-op success (which would also be indistinguishable from a
    successful-but-broken checkout). Ground truth for 'current' comes from a direct
    `git` call, independent of the tool under test."""
    current = _git("rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    if not current or current == "HEAD":
        # Detached HEAD (the CI checkout leaves the merge ref detached): there is no named
        # branch to be "already on", so this path is untestable here - covered by the unit
        # tests and the live-gate scenario. SKIP, not fail.
        raise E2ESkip("plugin repo is on a detached HEAD (CI checkout); the already-on-it "
                      "path needs a named branch")

    r = call("switch_git_branch", {"projectName": PROJECT, "branch": current})
    err = assert_error(r, "already on the current branch")
    assert_error_quality(err, names=[current],
                         ctx="already-on-it error must name the current branch")
    assert_no_diff("a rejected call must not touch the fixture or the plugin repo's checkout")


# ──────────────────────────────────────────────────────────────────────────────
# JOB MODE (#1080) -- still CI-safe: no checkout is ever started
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="switch_git_branch", kind="action")
def test_out_of_range_wait_seconds_is_refused_before_anything_runs():
    """waitSeconds is validated first (0..45, like every job-mode tool): an
    out-of-range value names the parameter, the value and the range, and no
    repository is resolved or checked out."""
    head_before = _git("rev-parse", "HEAD").stdout.strip()
    r = call("switch_git_branch", {"projectName": PROJECT, "branch": NONEXISTENT_BRANCH,
                                   "waitSeconds": 46})
    err = assert_error(r, "out-of-range waitSeconds")
    assert_error_quality(err, names=["waitSeconds", "46"], suggests=["0 to 45"],
                         ctx="out-of-range waitSeconds names the parameter, the value and the range")
    if _git("rev-parse", "HEAD").stdout.strip() != head_before:
        raise AssertionError("a refused switch must not move the plugin repo's HEAD")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="switch_git_branch", kind="action")
def test_wait_seconds_zero_still_answers_a_refusal_inline_never_as_a_job():
    """waitSeconds=0 never waits for a job, but the pre-checks run in the call
    itself: an unknown branch is refused in the same answer, with no jobId, so a
    client never polls for a switch that cannot happen."""
    r = call("switch_git_branch", {"projectName": PROJECT, "branch": NONEXISTENT_BRANCH,
                                   "waitSeconds": 0})
    err = assert_error(r, "unknown branch with waitSeconds=0")
    assert_error_quality(err, names=[NONEXISTENT_BRANCH], suggests=["list_git_branches"],
                         ctx="the refusal names the bad branch and steers to list_git_branches")
    if isinstance(r.structured, dict) and r.structured.get("jobId"):
        raise AssertionError("a refused switch must not hand back a jobId: %r" % r.structured)
    assert_no_diff("a rejected call must not touch the fixture or the plugin repo's checkout")
