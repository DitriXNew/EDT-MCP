"""
e2e tests for clean_project, including one write into the extension fixture.

What the tool does
------------------
clean_project triggers Eclipse "Project -> Clean" (CLEAN_BUILD) on one or all EDT
projects: it refreshes files from disk, clears ALL validation markers, waits for the
EDT project context to restart (STOPPED -> STARTED) and for derived-data
recomputation, then reports how many projects were cleaned. It is an ACTION tool:
it recomputes WORKSPACE state (validation markers, derived data, the in-memory
model) — it does NOT, and must NOT, rewrite the project's tracked source files. So
the correct on-disk assertion for a successful clean is assert_no_diff() on
TestConfiguration: the action is safe to run on the fixture precisely because it
touches workspace state, not the committed tree. (Reference: CleanProjectTool.java
phases 1-4; only project.refreshLocal + CLEAN_BUILD + waiters, no MDO/BSL writes.)

Response shape (IMPORTANT)
--------------------------
CleanProjectTool.getResponseType() == JSON, so the real payload lands in
Result.structured (NOT Result.text — for a JSON tool r.text is just a placeholder).
The success envelope (ToolResult.success().put(...)) is:
    {"success": true,
     "projectsCleaned": <int>,            # == len(projects)
     "projects": [ "<name>", ... ],       # the cleaned project names
     "dependentsStillBuilding": [ "<name> (<state>)", ... ],  # restarted dependents not
                                          # settled when the wait ended; [] when all settled
     "message": "Clean and revalidation completed."}
On error the envelope is {"success": false, "error": "<message>"} and the protocol
layer marks the result isError; assert_error returns that error string.

Parameter shape (from CleanProjectTool.getInputSchema / execute)
----------------------------------------------------------------
All parameters are OPTIONAL: projectName (string), timeout (integer, seconds) and
waitSeconds (integer 0..45, how long THIS call waits; a clean that outlives it continues as a
background job and the call answers {success: true, status: "running", jobId} - the harness
follows that with clean_call, and the tests marked "zero-wait" below call the tool directly).
Omitting projectName cleans ALL open EDT projects (not an error — a real happy
branch). timeout bounds the CLEAN BUILD itself (default 120s, clamped to 10..3600):
on expiry the call returns a timeout error instead of holding the MCP request open
forever (issue #349). All phases share timeout + 180 seconds (#1106). A live
timeout is not forced here — the fixture cleans in seconds, so a test that tried to
provoke it would be asserting on EDT's scheduling, not on our contract; the deadline
itself is proven by CleanProjectToolTest against a controllable clean action. What
e2e proves is that the parameter is accepted on the wire and does not change the
success envelope. There is NO enum, NO XOR pair, and NO conditional-required
parameter, so the "invalid enum" / "mutually-exclusive" / "conditional-required"
negatives from the matrix do not apply here (documented, not skipped). The reachable
negatives are driven entirely by the project-state pre-check:

  - non-existent project -> the readiness pre-check is now
    ProjectStateChecker.buildingErrorOrNull(projectName), which refuses ONLY the
    transient BUILDING state and returns null for a missing/closed/unknown project.
    So a name absent from the workspace falls through to cleanProject(), where
    ProjectContext.of(name).exists()==false returns the actionable, value-naming
    "Project not found: <name>" error (see test_nonexistent_project_*).
  - empty-string projectName -> NOT an error: extractStringArgument returns "" ,
    `projectName != null && !projectName.isEmpty()` is false, the readiness check is
    skipped, and the tool falls through to the "clean ALL projects" branch (the same
    branch as the omitted-param happy path). This is asserted as a happy branch, not
    a negative — documenting that "" behaves like "omitted", not like a bad name.

ACTION-TOOL SAFETY (why there is a real happy path here, unlike import/update)
-----------------------------------------------------------------------------
clean_project only clears/recomputes markers; it cannot corrupt the committed
fixture. So a happy call IS run, and the test proves the fixture tree is unchanged
afterwards (assert_no_diff). This is distinct from the destructive action tools
(import_configuration_from_xml, update_database) whose happy path WOULD overwrite the
fixture / mutate the infobase and is therefore intentionally never exercised; those
tools test only their negative/sentinel matrix. clean_project has no such hazard.

Mutation thinking
-----------------
Each test fails if the tool were broken: a no-op clean that returned the wrong
envelope (no success flag / wrong message / desynced count) fails the happy asserts;
a clean that silently rewrote a tracked file fails assert_no_diff; a tool that
stopped rejecting an unknown project fails assert_error.
"""

import os
import time

import harness
from harness import (
    clean_call,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    e2e_test,
    PROJECT,
    TESTS_PROJECT,
    ALL_FIXTURE_PROJECTS,
    EXT_OBJECTS_PROJECT,
    settle_or_fail,
    wait_for_project_ready,
    wait_for_named_projects_ready,
    follow_pending,
)


def _success_envelope(r, ctx):
    """Validate the JSON success envelope and return (projects_list, projectsCleaned).

    A JSON tool MUST populate structuredContent; a missing/typed-wrong envelope means
    the tool returned the wrong shape (a real regression), so we hard-fail rather than
    tolerate it."""
    sc = r.structured
    if not isinstance(sc, dict):
        raise AssertionError("expected structuredContent dict [%s]: %r" % (ctx, sc))
    # success=true positively discriminates the success payload from the error payload
    # ({"success": false, "error": ...}); a tool that mislabels the result is caught.
    if sc.get("success") is not True:
        raise AssertionError("clean envelope must set success=true [%s]: %r" % (ctx, sc))
    if "error" in sc:
        raise AssertionError("success envelope must NOT carry an 'error' field [%s]: %r" % (ctx, sc))
    projects = sc.get("projects")
    cleaned = sc.get("projectsCleaned")
    if not isinstance(projects, list):
        raise AssertionError("'projects' must be a list [%s]: %r" % (ctx, projects))
    if not isinstance(cleaned, int):
        raise AssertionError("'projectsCleaned' must be an int [%s]: %r" % (ctx, cleaned))
    # projectsCleaned is built from projectNamesList.size() — the two MUST agree; a
    # desync means the tool miscounted (counted before/after filtering), a real bug.
    if cleaned != len(projects):
        raise AssertionError(
            "projectsCleaned(%d) must equal len(projects)(%d) [%s]" % (cleaned, len(projects), ctx))
    # The completion message is part of the contract, but only its PREFIX is fixed: when the
    # workspace holds an open EDT project EDT never started, clean-all appends a clause naming it
    # as skipped (issue #647) instead of quietly leaving it out of the account. A tool that
    # finished the CLEAN_BUILD but skipped/garbled the message (or returned a stale one) is still
    # caught by the prefix.
    if not str(sc.get("message") or "").startswith("Clean and revalidation completed."):
        raise AssertionError(
            "success envelope must carry the completion message [%s]: %r"
            % (ctx, sc.get("message")))
    return projects, cleaned


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="clean_project", kind="action")
def test_clean_named_project_succeeds_and_does_not_mutate_tree():
    """Clean the named fixture project: the action completes (CLEAN_BUILD + restart +
    derived-data wait) and reports the fixture in its cleaned set, WITHOUT touching
    any tracked file.

    This is the core action-safety proof: clean_project recomputes workspace markers
    and the in-memory model, so the success envelope must name TestConfiguration as
    cleaned (projectsCleaned==1, projects==["TestConfiguration"]) AND the git working
    tree must stay clean. A clean that secretly rewrote an .mdo/.bsl (or a no-op that
    returned a bogus success without actually cleaning the requested project) is caught:
    the first by assert_no_diff, the second by the project-name assertion below."""
    r = clean_call({"projectName": PROJECT})
    assert_ok(r, "clean_project on the fixture project")

    projects, cleaned = _success_envelope(r, "named-project clean")
    # The requested project MUST be the one cleaned — a tool that cleaned the wrong
    # project (or none) would not echo TestConfiguration here.
    if PROJECT not in projects:
        raise AssertionError(
            "cleaned set must include the requested project %r: %r" % (PROJECT, projects))
    # Cleaning ONE named project must clean exactly that one (the named branch builds a
    # single-element list); a count != 1 means the named filter leaked into clean-all.
    if cleaned != 1:
        raise AssertionError(
            "cleaning a single named project must report projectsCleaned==1: %r" % cleaned)

    # The ground truth: a clean clears workspace markers, NOT the committed source tree.
    assert_no_diff("clean_project must clear markers, never rewrite tracked project files")


@e2e_test(tool="clean_project", kind="write-metadata")
def test_clean_extension_after_a_write_reimports_the_restored_fixture():
    """A clean of the extension itself must confirm the restart and discard its reverted model change."""
    name = "tests_CleanReloadProbe"
    fqn = "Subsystem." + name
    args = {"projectName": TESTS_PROJECT, "fqn": fqn}
    assert_ok(call("create_metadata", args), "create a subsystem in the extension")
    harness.poll_disk_contains_all("src/Subsystems/%s/%s.mdo" % (name, name), [name],
                                   fixture_rel=harness.TESTS_PROJECT_REL, ctx="extension change exported")
    lookup = {"projectName": TESTS_PROJECT, "objectFqns": [fqn]}
    before = call("get_metadata_details", lookup)
    assert_ok(before, "subsystem present in the live model before the revert")
    assert name in before.text and "## Errors" not in before.text, before.text

    # Match the failing cleanup sequence. The harness owns fixture recovery if this test fails or times out.
    if not harness.reset_all_fixtures():
        raise AssertionError("extension fixture revert was refused")
    cleaned = clean_call({"projectName": TESTS_PROJECT})
    assert_ok(cleaned, "clean the written extension after reverting its files")
    assert _success_envelope(cleaned, "written extension") == ([TESTS_PROJECT], 1)
    assert cleaned.structured["dependentsStillBuilding"] == []
    model = call("get_metadata_details", lookup)
    assert_ok(model, "read the rebuilt extension model")
    assert fqn in model.text and "Object not found" in model.text, model.text


@e2e_test(tool="clean_project", kind="action")
def test_clean_all_projects_succeeds_and_includes_fixture():
    """Omitting projectName cleans ALL open EDT projects (a distinct, real branch).

    The clean-all branch iterates dtProjectManager.getDtProjects() and cleans every
    open one, so the cleaned set must be non-empty and MUST include the loaded fixture
    project. A tool that ignored the omitted-param branch (e.g. erroring on a missing
    'required' arg, or cleaning nothing) would fail here. The fixture tree must remain
    unchanged."""
    r = clean_call({})
    assert_ok(r, "clean_project with no projectName (clean all)")

    projects, cleaned = _success_envelope(r, "clean-all")
    # At least the fixture project is loaded, so the clean-all set cannot be empty and
    # must contain it; an empty set means the clean-all enumeration was a no-op.
    if cleaned < 1:
        raise AssertionError("clean-all must clean at least the loaded fixture project: %r" % cleaned)
    if PROJECT not in projects:
        raise AssertionError(
            "clean-all set must include the loaded fixture project %r: %r" % (PROJECT, projects))

    assert_no_diff("clean-all must clear markers, never rewrite tracked project files")


@e2e_test(tool="clean_project", kind="action")
def test_empty_projectname_falls_through_to_clean_all():
    """Boundary: projectName="" is NOT a bad name and is NOT an error.

    extractStringArgument returns "" ; the guard `projectName != null &&
    !projectName.isEmpty()` is false, so the readiness pre-check is skipped and the
    tool takes the SAME "clean all projects" branch as the omitted-param case. This
    proves the empty string is treated as "no project specified" (clean all), not
    mistaken for a project literally named "" (which would error). A tool that routed
    "" into the named branch would hit ProjectContext.of("") / a "Project not found"
    error and fail assert_ok here."""
    r = clean_call({"projectName": ""})
    assert_ok(r, "empty-string projectName -> clean all branch")

    projects, cleaned = _success_envelope(r, "empty-string projectName")
    # Same observable contract as clean-all: the fixture is among the cleaned projects.
    if PROJECT not in projects:
        raise AssertionError(
            'empty projectName must behave like clean-all and include %r: %r' % (PROJECT, projects))

    assert_no_diff("empty-name clean-all must not rewrite tracked project files")


@e2e_test(tool="clean_project", kind="action")
def test_explicit_timeout_is_accepted_and_keeps_the_success_envelope():
    """An explicit `timeout` is accepted on the wire and does not alter the contract.

    The bound exists so a wedged CLEAN_BUILD fails honestly instead of holding the MCP
    request open forever (#349). A generous value cannot expire on the fixture (a clean
    here takes 3-5s), so the observable contract is unchanged: the same success
    envelope, the fixture among the cleaned projects, the tree untouched. A server that
    rejected the new parameter as unknown, or that let it leak into the response, fails
    here.

    The value stays well BELOW the harness call budget (CALL_TIMEOUT, 180s by default and
    600s on CI) on purpose. Passing a bound at or above that budget would mean that if this
    very call hit the CLEAN_BUILD wedge #349 exists to contain, the HTTP client would give
    up BEFORE the server-side fuse could answer - E2ECallTimeout, the remaining suite
    aborted, EDT still working. The test proving the fuse must not be the one that defeats
    it."""
    r = clean_call({"projectName": PROJECT, "timeout": 60, "waitSeconds": 45})
    assert_ok(r, "clean_project with an explicit timeout")

    projects, cleaned = _success_envelope(r, "explicit timeout")
    if PROJECT not in projects:
        raise AssertionError(
            "cleaned set must include the requested project %r: %r" % (PROJECT, projects))
    if cleaned != 1:
        raise AssertionError(
            "cleaning a single named project must report projectsCleaned==1: %r" % cleaned)

    assert_no_diff("a bounded clean must still not rewrite tracked project files")


# ──────────────────────────────────────────────────────────────────────────────
# BACKGROUND JOB (zero-wait: these tests call the tool directly to see the pending answer)
# ──────────────────────────────────────────────────────────────────────────────
_RUNNING = "# Background job: running"
_ATTEMPTS = 5


def _pending_job_id(result):
    """The jobId of a pending answer (success, status running), or None for any other answer."""
    sc = result.structured
    if not result.is_error and isinstance(sc, dict) and sc.get("status") == "running" and sc.get("jobId"):
        return str(sc["jobId"])
    return None


def _finish(pending, ctx):
    """Follow a pending answer to the clean's own JSON; asserts it is the success envelope of PROJECT."""
    done = follow_pending(pending, ctx)
    assert_ok(done, ctx)
    projects, cleaned = _success_envelope(done, ctx)
    if projects != [PROJECT] or cleaned != 1:
        raise AssertionError("%s: expected exactly [%s] cleaned: %r" % (ctx, PROJECT, projects))
    return done


@e2e_test(tool="clean_project", kind="action")
def test_clean_project_zero_wait_round_trip_sees_running_then_done():
    """waitSeconds 0 returns at once with a jobId; get_job_status (waitSeconds 0) itself shows the
    job running; the job ends with the same success envelope an inline call returns.

    A named fixture clean takes seconds, so the start answer is reliably the pending branch and
    the immediate status read reliably sees `running`; a clean that ended before the read is
    retried (bounded) rather than accepted, because then the round trip was never observed. The
    independent truth is the project reading ready and the tree unchanged."""
    pending = None
    try:
        for _ in range(_ATTEMPTS):
            started = call("clean_project", {"projectName": PROJECT, "waitSeconds": 0})
            assert_ok(started, "zero-wait clean_project")
            job_id = _pending_job_id(started)
            if job_id is None:
                _success_envelope(started, "zero-wait clean that ended before the answer")
                continue
            status = call("get_job_status", {"jobId": job_id, "waitSeconds": 0})
            assert_ok(status, "get_job_status with waitSeconds 0")
            if _RUNNING in status.text:
                pending = started
                break
            _finish(started, "zero-wait clean that ended before the status read")
        if pending is None:
            raise AssertionError("no zero-wait clean was seen running in %d attempts" % _ATTEMPTS)
        message = str(pending.structured.get("message") or "")
        for needle in ("get_job_status", "cancel_job"):
            if needle not in message:
                raise AssertionError("pending message must name %s: %r" % (needle, message))
        if "projects" in pending.structured or "projectsCleaned" in pending.structured:
            raise AssertionError("a pending answer must not claim anything cleaned: %r" % pending.structured)
    finally:
        if pending is not None:
            _finish(pending, "follow the zero-wait clean to its end")
    wait_for_named_projects_ready([PROJECT], ctx="after the zero-wait clean")
    assert_no_diff("a background clean must not rewrite tracked project files")


@e2e_test(tool="clean_project", kind="action")
def test_clean_project_invalid_wait_seconds_is_refused_before_any_clean():
    """waitSeconds outside 0..45 or not an integer is refused before anything is reserved or
    started: the error names the parameter and the range, carries no job identity, and a following
    zero-wait clean is admitted at once (no reservation was left behind)."""
    for bad in (-1, 46, 1.5, "x"):
        r = call("clean_project", {"projectName": PROJECT, "waitSeconds": bad})
        error = assert_error(r, "waitSeconds=%r" % (bad,))
        # An out-of-range integer names the range; a non-integer is refused by the protocol's
        # schema check, which names the type instead.
        expected = "0 to 45" if isinstance(bad, int) else "integer"
        for needle in ("waitSeconds", expected):
            if needle not in error:
                raise AssertionError("error for waitSeconds=%r must name %r: %s" % (bad, needle, error))
        if isinstance(r.structured, dict) and ("jobId" in r.structured or "blockingJobId" in r.structured):
            raise AssertionError("a refused call started or named no job: %r" % r.structured)
    started = call("clean_project", {"projectName": PROJECT, "waitSeconds": 0})
    assert_ok(started, "zero-wait clean after the refusals")
    job_id = _pending_job_id(started)
    if job_id is None:
        _success_envelope(started, "zero-wait clean after the refusals")
    else:
        _finish(started, "zero-wait clean after the refusals")
    wait_for_named_projects_ready([PROJECT], ctx="after the refusals")
    assert_no_diff("a refused clean must leave the tree unchanged")


@e2e_test(tool="clean_project", kind="action")
def test_clean_project_duplicate_names_the_running_job_and_cleans_once():
    """A second clean of the same project while the first runs starts nothing and names the
    running job (jobId, no blockingJobId); the first job is followed to done."""
    pending = None
    try:
        for _ in range(_ATTEMPTS):
            first = call("clean_project", {"projectName": PROJECT, "waitSeconds": 0})
            assert_ok(first, "first zero-wait clean")
            first_id = _pending_job_id(first)
            if first_id is None:
                continue
            second = call("clean_project", {"projectName": PROJECT, "waitSeconds": 0})
            if not second.is_error:
                # The first clean ended between the two calls: this pair proves nothing; settle and retry.
                _finish(first, "first clean of an unobserved pair")
                second_id = _pending_job_id(second)
                if second_id is not None:
                    _finish(second, "second clean of an unobserved pair")
                continue
            pending = first
            sc = second.structured
            if not isinstance(sc, dict) or sc.get("jobId") != first_id:
                raise AssertionError("a duplicate must name the running job %s: %r" % (first_id, sc))
            if "blockingJobId" in sc:
                raise AssertionError("a duplicate of the same scope is not a blocked clean: %r" % sc)
            if "already running" not in str(sc.get("error")):
                raise AssertionError("a duplicate must say the clean is already running: %r" % sc)
            break
        if pending is None:
            raise AssertionError("no running clean was observed for the duplicate in %d attempts" % _ATTEMPTS)
    finally:
        if pending is not None:
            _finish(pending, "follow the first clean to its end")
    wait_for_named_projects_ready([PROJECT], ctx="after the duplicate")
    assert_no_diff("a duplicate clean must leave the tree unchanged")


@e2e_test(tool="clean_project", kind="action")
def test_clean_project_cancel_is_cancelled_or_already_committed_never_half():
    """cancel_job right after a zero-wait start has exactly two honest outcomes: `cancelled`
    (before the first CLEAN_BUILD: no Result, and the project is cleanable again at once) or
    `alreadyCommitted` (the clean runs to its end and succeeds). Anything else fails."""
    started = call("clean_project", {"projectName": PROJECT, "waitSeconds": 0})
    assert_ok(started, "zero-wait clean to cancel")
    job_id = _pending_job_id(started)
    if job_id is None:
        _success_envelope(started, "zero-wait clean that ended before it could be cancelled")
        return
    cancelled = call("cancel_job", {"jobId": job_id, "confirm": True})
    assert_ok(cancelled, "cancel_job of the clean job")
    if "# Background job cancellation: alreadyCommitted" in cancelled.text:
        _finish(started, "a committed clean runs to its end")
    elif "# Background job cancellation: alreadyTerminal" in cancelled.text:
        # The clean ended between the start and the cancel: a legitimate outcome; its answer is still the clean's own.
        _finish(started, "a clean that ended before the cancel")
    elif "# Background job cancellation: cancelled" in cancelled.text:
        for _ in range(_ATTEMPTS * 4):
            status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
            assert_ok(status, "get_job_status of the cancelled clean")
            if _RUNNING not in status.text:
                break
        else:
            raise AssertionError("the cancelled clean job did not leave running: %s" % status.text[:400])
        if "# Background job: cancelled" not in status.text:
            raise AssertionError("a cancelled clean job must end cancelled: %s" % status.text[:400])
        if "## Result" in status.text:
            raise AssertionError("a cancelled clean job carries no Result: %s" % status.text[:400])
        # The scope is free again once the cancelled job's slot is released; a refusal naming THIS job is the
        # release still in flight, so retry a bounded number of times, then fail with the refusal.
        follow_up = None
        for _ in range(_ATTEMPTS):
            follow_up = clean_call({"projectName": PROJECT}, "clean after a cancelled clean")
            if not (follow_up.is_error and job_id in follow_up.text):
                break
            time.sleep(2)
        assert_ok(follow_up, "clean after a cancelled clean")
    else:
        raise AssertionError("cancel_job must answer cancelled, alreadyCommitted or alreadyTerminal: %s"
                             % cancelled.text[:400])
    wait_for_named_projects_ready([PROJECT], ctx="after the cancel round trip")
    assert_no_diff("a cancelled or committed clean must leave the tree unchanged")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="clean_project", kind="action")
def test_nonexistent_project_errors_and_does_not_mutate():
    """A syntactically valid but non-existent project name must error, not silently
    clean nothing and report success.

    ORDERING NOTE: in execute() the readiness pre-check is now
    ProjectStateChecker.buildingErrorOrNull(projectName), which refuses ONLY the
    transient BUILDING state and returns null for a missing/closed/unknown project. So
    for a name that is not a workspace project the pre-check no longer shadows the
    downstream branch: control falls through to cleanProject(), where
    ProjectContext.of(name).exists()==false yields the actionable, value-naming
    "Project not found: <name>" error the client sees.

    names=[bad] asserts that REAL downstream message echoes the offending project value
    (a broken tool that returned a fake empty-success instead of an error fails
    assert_error outright; a tool whose message regressed to a bare 'Error'/stacktrace
    fails the error-quality bareness/stacktrace check). suggests=["list_projects"] — the
    migrated ProjectContext.notFoundMessage appends "Use list_projects to see available
    projects.", so the error names the offending value AND points at the next-step
    discovery tool."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = clean_call({"projectName": bad})
    err = assert_error(r, "non-existent project")
    # Assert the REAL downstream message contract ("Project not found: <bad>. Use
    # list_projects ..."), which names the offending value AND the discovery tool. Still
    # fails loudly if the tool stopped erroring on an unknown project (e.g. cleaned all +
    # faked success), or if the actionable list_projects tail regressed away.
    assert_error_quality(err, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project surfaces the value-naming 'Project not found' error with a list_projects next step")
    # A rejected clean must not have touched any tracked file.
    assert_no_diff("a rejected clean must not touch the project on disk")


@e2e_test(tool="clean_project", kind="action")
def test_whitespace_project_name_errors_and_does_not_mutate():
    """Boundary: a whitespace-only projectName ("   ") is non-empty, so the named
    branch IS taken: the guard `!projectName.isEmpty()` is true, the BUILDING-only
    readiness pre-check (buildingErrorOrNull) returns null for the "   " handle (it is
    not building, just not an existing project), and control falls through to
    cleanProject(), where ProjectContext.of("   ").exists()==false returns
    "Project not found:    ". This proves the tool does not strip/coerce a blank name
    into clean-all or into a real project (either would be a silent-success bug). A tool
    that trimmed "   " to "" would instead fall through to clean-all and succeed — which
    would fail assert_error here.

    The reachable error is the downstream "Project not found: <value>. Use list_projects
    ..."; we assert its stable, delimiter-free "Project not found" text rather than the
    raw blank value (awkward to match through JSON whitespace), plus the actionable
    list_projects discovery tail that the migrated ProjectContext.notFoundMessage now
    appends."""
    bad = "   "
    r = clean_call({"projectName": bad})
    err = assert_error(r, "whitespace-only projectName")
    # The whitespace handle is not an existing project -> the downstream not-found error
    # fires. Asserting the stable text (not the blank value) plus the list_projects
    # next-step tail is the robust signal.
    assert_error_quality(err, names=["Project not found"], suggests=["list_projects"],
                         ctx="whitespace projectName surfaces the 'Project not found' error with a list_projects next step")
    assert_no_diff("a rejected clean must not touch the project on disk")


# Keep this last: the test deliberately breaks only its disposable extension's manifest.
@e2e_test(tool="clean_project", kind="action")
def test_clean_names_a_dependent_the_platform_could_not_restart_and_brings_the_siblings_back():
    """#789: a missing extension manifest deterministically fails EDT's restart job.

    Stand prerequisite P3 checks the trigger on the base jar. The changed jar must report
    the broken extension and restore all fixture siblings, regardless of HashSet order.
    """
    settle_or_fail("failed restart regression precondition")
    name = PROJECT + ".CleanStranded_e2e"
    call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
    extension_created = False
    try:
        created = call("create_project", {"projectKind": "extension", "name": "CleanStranded_e2e",
                                          "baseProjectName": PROJECT})
        assert_ok(created, "create disposable extension for failed restart")
        extension_created = True
        settle_or_fail("break the disposable extension's manifest")
        listed = call("list_projects", {"format": "json"})
        assert_ok(listed, "locate the extension directory and fixture projects")
        rows = listed.structured.get("projects") if isinstance(listed.structured, dict) else None
        assert isinstance(rows, list), "list_projects must return structured project rows"
        extension = next((row for row in rows if row.get("name") == name), None)
        assert extension and "path" not in extension, "the created extension is listed without a folder"
        fixture_names = {row["name"] for row in rows if row["name"] in ALL_FIXTURE_PROJECTS}
        assert {PROJECT, TESTS_PROJECT} <= fixture_names, "both required fixture projects must exist"
        manifest = os.path.join(harness.default_project_dir(name), "DT-INF", "PROJECT.PMF")
        assert os.path.isfile(manifest), "expected the created extension's manifest: %s" % manifest
        os.remove(manifest)

        cleaned = clean_call({"projectName": PROJECT})
        error = assert_error(cleaned, "the broken dependent must make a failed restart visible")
        assert_error_quality(error, names=[name], suggests=["list_projects", "restart EDT"],
                             ctx="failed restart names the broken project and recovery steps")
        sc = cleaned.structured
        assert isinstance(sc, dict), "failed clean must return structuredContent"
        assert sc.get("mutationOutcomeUnknown") is True, sc
        assert "mutationCommitted" not in sc, sc
        assert sc.get("phase") == "lifecycleRestart", sc
        assert sc.get("cleanBuildCompleted") is True, sc
        assert sc.get("projects") == [PROJECT] and sc.get("projectsCleaned") == 1, sc
        assert sc.get("notRestarted") == [name], sc
        assert "PROJECT.PMF" in sc.get("restartFailure", ""), sc
        assert isinstance(sc.get("recovered"), list), sc
        assert set(sc["recovered"]) <= fixture_names, sc
        # #797: a stranded EDT context must stay on the established state wire value,
        # with an actionable reason instead of being called a plain Eclipse project.
        stranded_list = call("list_projects", {"format": "json"})
        assert_ok(stranded_list, "inspect the stranded extension's reason")
        stranded_rows = (stranded_list.structured or {}).get("projects")
        assert isinstance(stranded_rows, list), stranded_list.structured
        stranded = next((row for row in stranded_rows if row.get("name") == name), None)
        # A context without a DtProject reads not_available. A registered one that EDT has not
        # started keeps its derived-data state (as before #797) and the reason names the start.
        assert stranded and stranded.get("state") in ("not_available", "building", "unknown"), stranded
        reason = stranded.get("reason", "")
        low_reason = reason.lower()
        if stranded.get("state") != "not_available":
            assert "is starting this project's context" in reason, stranded
        assert "context" in low_reason and any(
            state in low_reason for state in ("not started", "starting", "restart")), stranded
        assert any(remedy in low_reason for remedy in (
            "close and reopen", "clean_project", "delete_project", "poll list_projects")), stranded
        assert "Not an EDT project" not in reason, stranded
        print("#797 stranded context observed: %s" % reason)

        table = call("list_projects", {"format": "md"})
        assert_ok(table, "the stranded extension's Markdown reason")
        header = next((line for line in table.text.splitlines() if line.startswith("| Name |")), "")
        assert header.endswith("| Reason |"), header
        extension_cells = next((harness.split_markdown_row(line) for line in table.text.splitlines()
                                if line.startswith("| ") and
                                harness.split_markdown_row(line)[0] == name), None)
        assert extension_cells and len(extension_cells) == 6 and extension_cells[-1], extension_cells

        # The stand may reach a different gate before the configuration lookup. Pin the
        # shared reason when that lookup is reached, and report the other branch verbatim.
        write = call("create_metadata", {"projectName": name, "fqn": "Catalog.Zz797"})
        write_error = assert_error(write, "a write on the stranded extension must fail")
        configuration_refusal = "Could not get configuration for project: " + name
        if configuration_refusal in write_error:
            assert "context" in write_error.lower(), write_error
            assert any(remedy in write_error.lower() for remedy in (
                "close and reopen", "clean_project", "delete_project", "poll list_projects")), write_error
        else:
            print("#797 write gate reached another refusal: %s" % write_error)

        failures = []
        assert wait_for_project_ready(failure_details=failures, ignore_projects=(name,)), \
            "fixture siblings were stranded after failed restart: %s" % failures
        # Siblings can still be building immediately after the failed clean. Re-read
        # both formats only after the recovery wait before asserting their readiness.
        settled_list = call("list_projects", {"format": "json"})
        assert_ok(settled_list, "inspect the recovered fixture's reason omission")
        settled_rows = (settled_list.structured or {}).get("projects")
        assert isinstance(settled_rows, list), settled_list.structured
        ready_fixture = next((row for row in settled_rows if row.get("name") == PROJECT), None)
        assert ready_fixture and ready_fixture.get("state") == "ready", ready_fixture
        assert "reason" not in ready_fixture, ready_fixture
        settled_table = call("list_projects", {"format": "md"})
        assert_ok(settled_table, "inspect recovered siblings' Markdown readiness")
        blockers = []
        assert harness._all_edt_projects_ready(
            settled_table.text, not_ready=blockers, ignore=(name,)), blockers

        states = wait_for_named_projects_ready(fixture_names, ctx="recovered fixture siblings")
        assert all(states.get(fixture) == "ready" for fixture in fixture_names), \
            "all fixture projects must be ready after recovery: %r" % states
    finally:
        if extension_created:
            deleted = call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
            assert_ok(deleted, "delete the disposable broken extension")
            assert deleted.structured.get("state") == "released", deleted.structured
            settle_or_fail("failed restart regression cleanup")
        else:
            try:
                call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
            except Exception as cleanup_error:
                print("Best-effort cleanup after failed extension creation: %s" % cleanup_error)
    assert_no_diff("failed restart and sibling recovery must preserve committed fixture files")


@e2e_test(tool="clean_project", kind="action")
def test_clean_waits_for_the_dependents_it_restarted():
    """The response covers derived data of both extension and external-object dependents."""
    cleaned = clean_call({"projectName": PROJECT})
    assert_ok(cleaned, "clean with dependent settlement")
    listed = call("list_projects", {"format": "json"})
    assert_ok(listed, "dependent states immediately after clean")
    sc = cleaned.structured
    pending = sc.get("dependentsStillBuilding")
    assert isinstance(pending, list), "clean must declare dependentsStillBuilding: %r" % sc
    states = {row["name"]: row["state"] for row in listed.structured["projects"]}
    for name in (TESTS_PROJECT, EXT_OBJECTS_PROJECT):
        assert name in states, "required fixture dependent is missing: %r" % states
        assert states[name] == "ready", \
            "clean silently returned before %s settled: %r, %r" % (name, states, sc)
    assert pending == [], "healthy fixture dependents must settle within the wait: %r" % sc
    assert "still computing" not in sc.get("message", ""), sc
    # Read back each restarted model, not just the list_projects readiness label (#1106).
    for name, expected in ((PROJECT, "OK"), (TESTS_PROJECT, "Calc"), (EXT_OBJECTS_PROJECT, "ExtProc")):
        model = call("get_metadata_objects", {"projectName": name})
        assert_ok(model, "model read-back after clean: " + name)
        assert "| " + expected + " |" in model.text, (name, model.text)
    assert_no_diff("waiting for restarted dependents must not alter fixture sources")
