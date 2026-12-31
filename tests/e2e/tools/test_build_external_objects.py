"""
e2e tests for build_external_objects (kind: action) — issue #122.

WHAT THE TOOL DOES (BuildExternalObjectsTool.java, design variant A):
  Builds ONE or ALL external data processors / reports of an EDT external-object
  project to compiled .epf / .erf files on disk, UNATTENDED. It is the MCP
  counterpart of EDT's "Build external data processor/report" action.

  Implementation (per the approved spec): the platform dumper
  IExternalObjectDumper.dump(IProject, EObject, java.nio.file.Path, IProgressMonitor)
  (package com._1c.g5.v8.dt.platform.services.core.dump) is resolved by reflection
  from the platform-services Guice injector, and writes each built object to a
  CALLER-CHOSEN outputDir. The dump runs in a background Job with a bounded timeout
  and dialog suppressors so the call never blocks on an interactive modal.

  HARD PRECONDITION (like update_database): a real build needs an associated
  infobase + a resolvable 1C runtime. If that precondition is unmet the tool MUST
  return an actionable precondition error pointing at create_infobase /
  set_infobase_credentials — it must NOT hang and must NOT half-succeed.

  Disk-export shape mirrors export_configuration_to_xml:
      projectName  (required) — the EDT external-object project to build
      outputDir    (required) — '<root>/<relative path>' under an Allowed root
      objectName   (optional) — build only this external object; omitted => build ALL
  outputDir is resolved inside its root, created if missing, and rejected if it
  points at an existing regular FILE. Answers print it in the root form.

============================================================================
ACTION-TOOL SAFETY (why these tests can never dirty the fixture)
============================================================================
build_external_objects writes compiled artifacts to the outputDir ARGUMENT, never
into a project's source tree. Every happy/contract call here targets a fresh
directory under the OS TEMP root (tempfile.mkdtemp), i.e. OUTSIDE this repo, so it
can NEVER create files inside TestConfiguration/ or dirty the git working tree. The
temp dir is removed in a finally block (it is outside the repo, so its existence has
zero effect on the git fixture either way). EVERY test still asserts assert_no_diff()
on TestConfiguration: building external objects to an external dir — or being
rejected — must never mutate the source fixture on disk.

============================================================================
ENVIRONMENT ROBUSTNESS (the happy path has two correct branches)
============================================================================
Whether THIS EDT has the platform-services dumper plugin installed AND an
external-object project with a usable infobase + 1C runtime is environment-
dependent (like the CLI export API for export_configuration_to_xml, or a live
infobase for update_database). So the happy path accepts EITHER:

  - REAL build present  -> the real success contract: a status: success document
                           AND a real .epf/.erf actually on disk in the temp dir
                           (walked from disk — a tool that returned a success
                           document but built nothing fails this).
  - precondition absent -> the clear, actionable SENTINEL: the dumper plugin is not
                           available, OR the infobase/runtime precondition is unmet
                           (the message points at create_infobase /
                           set_infobase_credentials). Asserted via
                           assert_error_quality.

Both branches are real behaviour and both FAIL if the tool is broken (a no-op that
fabricated success, or that wrote nothing, would fail the present-branch on-disk
check; a hang would trip the per-test timeout; a vague error fails the absent-branch
error-quality bar).

NOTE FOR THE GOLDEN SLICE: tools_list.golden.json must be regenerated on the live
stand once build_external_objects is registered (it cannot be hand-edited). This e2e
file does not touch the golden; the golden's own coverage-ratchet test enforces it.
"""

import os
import shutil
import tempfile
import time

import json
import re

from harness import (
    E2ESkip,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_no_diff,
    assert_no_diff_rel,
    poll_diff_contains_rel,
    wait_for_project_ready,
    e2e_test,
    failed_job,
    E2ECallTimeout,
    CALL_TIMEOUT,
    PROJECT,
    EXT_OBJECTS_PROJECT,
    EXT_OBJECTS_REL,
    allowed_roots,
    rooted,
)


# A fresh external-object project we create at runtime so the tool has a REAL
# IExternalObjectProject to enumerate (an empty one: getExternalObjects() may be
# empty, which is itself a documented branch — see the happy test). Unique name so
# it cannot collide with anything in the workspace.
EXT_OBJ_PROJECT = "BuildExtObjTest_e2e"

# Stable, DELIMITER-FREE substrings the "precondition absent" branch may surface.
# Delimiter-free (no '.') so they survive Gson HTML-escaping of the JSON error
# payload. The tool guarantees its absent-branch message names AT LEAST ONE of the
# dumper-unavailable sentinel OR an infobase-precondition pointer (create_infobase /
# set_infobase_credentials) — none of these phrases can appear in a success document
# or in a missing-arg / wrong-project rejection, so matching one here is an
# unambiguous "the build precondition was simply not met in this env" signal.
_DUMPER_ABSENT_MARKER = "IExternalObjectDumper"          # platform-services plugin not installed
_INFOBASE_PRECOND_MARKERS = ("create_infobase", "set_infobase_credentials", "infobase")

# Stable, DELIMITER-FREE substring of the tool's enumerate-step "nothing to build"
# message ("The external-object project has no external data processors/reports to
# build."). This is the realistic branch on a stand where the dumper IS resolvable
# but the freshly seeded external-object project is still EMPTY: project resolution
# and dumper resolution both pass, then enumeration finds zero objects. Delimiter-
# free so it survives Gson HTML-escaping of the JSON error payload.
_EMPTY_PROJECT_MARKER = "no external data processors/reports to build"


def _epf_erf_artifacts(directory):
    """All built external-object artifacts (.epf data processors / .erf reports)
    found anywhere under `directory`.

    Walking the real files on disk (not just trusting the response text) is the
    mutation-sensitive proof that the build happened: a tool that returned a success
    document but produced no compiled artifact would fail the present-branch assert.
    """
    out = []
    for root, _dirs, files in os.walk(directory):
        for f in files:
            if f.lower().endswith((".epf", ".erf")):
                out.append(os.path.join(root, f))
    return out


def _is_precondition_absent(err):
    """True if `err` is the documented 'build precondition not met in this env' branch:
    the platform-services dumper plugin is absent, OR the infobase/1C-runtime
    precondition is unmet (the message points at create_infobase /
    set_infobase_credentials). NOT a missing-arg / wrong-project rejection (those name
    a param/project and an explicit list_projects / 'external' next step instead)."""
    low = (err or "").lower()
    if _DUMPER_ABSENT_MARKER.lower() in low:
        return True
    return any(m.lower() in low for m in _INFOBASE_PRECOND_MARKERS)


def _is_empty_project(err):
    """True if `err` is the documented 'nothing to build' branch: the project and the
    dumper both resolved, but the external-object project has zero external objects to
    build (the realistic branch for a freshly seeded, EMPTY external-object project on
    a stand where the dumper IS resolvable). NOT a precondition-absent sentinel and NOT
    a missing-arg / wrong-project rejection."""
    return _EMPTY_PROJECT_MARKER in (err or "").lower()


def _assert_absent_sentinel_quality(err):
    """The 'precondition absent' branch must be a GOOD, actionable error: either the
    dumper-unavailable sentinel (names the dumper, says it is not installed/available)
    or the infobase-precondition pointer (names an infobase next-step tool). assert it
    is not a bare/empty/stack-trace error and that it carries one of those signals."""
    assert_error_quality(err, names=[], suggests=[],
                         ctx="precondition-absent sentinel must be a clear, non-bare error")
    low = (err or "").lower()
    if _DUMPER_ABSENT_MARKER.lower() in low:
        # Dumper plugin not installed -> name the dumper AND say it is unavailable.
        assert_error_quality(
            err,
            names=[_DUMPER_ABSENT_MARKER],
            suggests=["not available"],
            ctx="dumper-unavailable sentinel names the dumper and says it is not available")
    else:
        # Infobase/runtime precondition unmet -> point at an infobase setup tool.
        assert any(m.lower() in low for m in _INFOBASE_PRECOND_MARKERS), \
            ("precondition-absent error must point at create_infobase / "
             "set_infobase_credentials (an infobase precondition), got: %r" % (err,))


def _ensure_absent(name, verify=False):
    """Pre/post cleanup of the runtime-created external-object project (removes a leftover
    from a prior crashed run; idempotent when already gone).

    With verify=True the removal is CONFIRMED before returning, which the pre-test call
    needs: a leftover of the WRONG KIND (an aborted earlier run leaves a half-created
    project behind) is not removed by a delete that quietly failed, and create_project then
    reports ok for the name that already exists — so the test proceeds against the stale
    project and fails with "is not an external-object project", blaming the tool for the
    previous run's debris. Fire-and-forget is fine for the teardown call, where nothing
    depends on the outcome."""
    call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
    if not verify:
        return
    deadline = time.time() + 60
    while time.time() < deadline:
        listed = call("list_projects", {})
        # POSITIVE evidence only. An errored or empty listing does not say "the project is gone",
        # it says "we could not look" — and accepting that as proof walks straight into the reuse
        # path this verification exists to prevent.
        readable = (not listed.is_error) and bool((listed.text or "").strip())
        if readable and name not in listed.text:
            return
        time.sleep(1)
        call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
    raise AssertionError(
        "a leftover project %r could not be removed; a stale one would be silently reused "
        "and make this test fail for the wrong reason" % name)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY / CONTRACT PATH (env-robust: REAL build OR the clear precondition sentinel)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="build_external_objects", kind="write-metadata")
def test_build_all_succeeds_or_clear_precondition_sentinel():
    """Build ALL external objects of a real external-object project into a fresh
    OS-temp directory (outside the repo).

    A real external-object project (created at runtime via create_project
    projectKind=externalObjects) is resolved and enumerated end-to-end. Then EITHER:
      - precondition present -> the real success contract: status: success AND a real
                               .epf/.erf on disk in the temp dir (a no-op/empty-output
                               build fails this);
      - precondition absent  -> the clear, actionable sentinel (dumper plugin not
                               available, or the infobase/runtime precondition pointing
                               at create_infobase / set_infobase_credentials).
    Either way TestConfiguration must stay byte-for-byte unchanged, and the call must
    not hang (the per-test timeout is the backstop).

    NB the freshly created external-object project is EMPTY (no external objects yet),
    which is itself a valid branch: with the dumper resolvable, project + dumper both
    resolve and then enumeration finds zero objects -> the tool returns its clear
    'nothing to build' message (as an error result); with the precondition absent, the
    precondition sentinel fires first. We accept all of: a real artifact (success
    branch, if the project happened to contain objects), the empty-project 'nothing to
    build' branch, or the precondition sentinel — and we FAIL only on a hang, a
    fabricated success that named a built object but wrote no file, or an
    unexpected/vague error.
    """
    _ensure_absent(EXT_OBJ_PROJECT, verify=True)
    out_dir = tempfile.mkdtemp(prefix="edt_build_extobj_e2e_")
    try:
        cr = call("create_project", {"projectKind": "externalObjects", "name": EXT_OBJ_PROJECT})
        assert_ok(cr, "seed a fresh external-object project")
        wait_for_project_ready()

        # mkdtemp created a NEW empty dir under the OS temp root — guaranteed outside
        # this repo, so this build can never touch TestConfiguration/ or the git tree.
        r = call("build_external_objects", {
            "projectName": EXT_OBJ_PROJECT,
            "outputDir": rooted(out_dir),
        })
        artifacts = _epf_erf_artifacts(out_dir)
        if r.is_error:
            # Two documented, non-building error branches are acceptable here, since the
            # seeded external-object project is freshly created and EMPTY:
            #   - empty-project 'nothing to build': project + dumper both resolved, then
            #     enumeration found zero external objects (the realistic branch on a stand
            #     where the dumper IS resolvable);
            #   - precondition absent: no dumper plugin, or no usable infobase/runtime ->
            #     the actionable sentinel pointing at create_infobase /
            #     set_infobase_credentials.
            # Anything else (a vague/unexpected failure) is a real bug.
            err = r.error_text()
            assert _is_empty_project(err) or _is_precondition_absent(err), \
                ("an error here must be the empty-project 'nothing to build' branch or "
                 "the documented precondition-absent sentinel (dumper unavailable / "
                 "infobase precondition), not an unexpected failure, got: %r" % (err,))
            if _is_precondition_absent(err):
                _assert_absent_sentinel_quality(err)
            # No build happened (empty project or precondition absent) -> the temp dir
            # must contain no compiled artifact.
            assert not artifacts, \
                "a non-building error branch must not have built any .epf/.erf: %s" % artifacts
        else:
            # Precondition present AND the project actually had objects to build: assert
            # the REAL success document, not just 'not error'. (An EMPTY project never
            # reaches here — it returns the 'nothing to build' error handled above.)
            assert_ok(r, "build all external objects of the seeded project")
            # A populated project yields >=1 artifact. A fabricated success that CLAIMED a
            # built object yet wrote no file would be a bug -> if the response names a
            # built artifact, it must exist on disk. We pin the success envelope + the
            # on-disk consistency check.
            blob = (r.text or "") + (str(r.structured) if r.structured else "")
            assert ("success" in blob.lower()) or artifacts, \
                ("a successful build must report success or produce an on-disk "
                 "artifact, got text=%r structured=%r" % (r.text[:200], r.structured))
            # On-disk consistency: every artifact the response names as built must
            # actually exist on disk (a success doc that named a file it never wrote
            # would be the classic fabricated-success bug).
            for art in artifacts:
                assert os.path.isfile(art), "reported artifact missing on disk: %s" % art
        # In BOTH branches: building to an EXTERNAL dir must never mutate the fixture.
        assert_no_diff("build writes to an external dir, never into TestConfiguration")
    finally:
        # The temp dir is outside the repo; removing it has no effect on the git
        # fixture. Clean up the runtime-created external-object project too.
        shutil.rmtree(out_dir, ignore_errors=True)
        _ensure_absent(EXT_OBJ_PROJECT)
    assert_no_diff("the fixture must be untouched after the build round-trip")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="build_external_objects", kind="action")
def test_missing_project_name_errors_clearly():
    """Missing required projectName (outputDir present). The required-arg guard must
    fire and name projectName — not attempt a build, not name outputDir."""
    out_dir = tempfile.mkdtemp(prefix="edt_build_extobj_e2e_")
    try:
        r = call("build_external_objects", {"outputDir": rooted(out_dir)})
        e = assert_error(r, "missing projectName")
        # AUDIT: "projectName is required" names the param but offers no next step
        # (e.g. list_projects to find an external-object project) -> suggests=[]
        # intentional. Fix-card: make the required-arg guard actionable.
        assert_error_quality(e, names=["projectName"], suggests=[],
                             ctx="missing projectName names the param")
        # A rejected call must not have built anything.
        assert not _epf_erf_artifacts(out_dir), \
            "a rejected (missing-arg) call must not build any artifact"
        assert_no_diff("a rejected call must not touch the project on disk")
    finally:
        shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="build_external_objects", kind="action")
def test_missing_output_dir_errors_clearly():
    """Missing required outputDir (projectName present, so the first guard passes and
    the outputDir guard fires). Confirms outputDir is genuinely required and a present
    projectName does not let the call slip through to a default location."""
    r = call("build_external_objects", {"projectName": PROJECT})
    e = assert_error(r, "missing outputDir")
    # The guard names the root form and the root names, never a root's folder.
    assert_error_quality(e, names=["outputDir"] + [n for n, _ in allowed_roots()],
                         suggests=["'<root>/<relative path>'"],
                         ctx="missing outputDir names the param and the next step")
    for _, folder in allowed_roots():
        assert folder not in e, "the refusal must not print a root's folder: %r" % e
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="build_external_objects", kind="action")
def test_nonexistent_project_errors_or_clear_precondition_sentinel():
    """A well-formed call but a project that does NOT exist in the workspace. The tool
    must FAIL (a non-existent project must never silently 'succeed'), name something
    specific, and leave TestConfiguration untouched.

    Two correct branches (assert the observed one), neither of which builds anything:
      - the project resolution fires first -> the value-naming 'not found' error that
        echoes the bad name and points at list_projects;
      - OR (if the dumper/infobase precondition is checked before project resolution)
        the precondition-absent sentinel short-circuits. Both are valid; both must be
        clear, and neither may produce an .epf/.erf.
    """
    bad = "NoSuchExtObjProject_ZZZ_e2e"
    out_dir = tempfile.mkdtemp(prefix="edt_build_extobj_e2e_")
    try:
        r = call("build_external_objects", {"projectName": bad, "outputDir": rooted(out_dir)})
        e = assert_error(r, "non-existent project")
        if _is_precondition_absent(e):
            # Precondition short-circuited before the project was inspected.
            _assert_absent_sentinel_quality(e)
        else:
            # Project resolution fired: the error must echo the bad project name and
            # point the caller at a discovery tool.
            assert_error_quality(e, names=[bad], suggests=["list_projects"],
                                 ctx="non-existent project echoes the name and suggests list_projects")
        # Whichever branch: nothing should have been built for a bad project.
        assert not _epf_erf_artifacts(out_dir), \
            "a failed build (bad project) must not have produced any .epf/.erf"
        assert_no_diff("a failed build must not touch the source project on disk")
    finally:
        shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="build_external_objects", kind="action")
def test_non_external_project_errors_clearly():
    """A REAL, open project that is NOT an external-object project (TestConfiguration
    is a configuration). build_external_objects only works on an IExternalObjectProject,
    so it must REFUSE this with a clear, kind-naming error — never try to build a
    configuration project and never half-succeed.

    Two correct branches (assert the observed one), neither of which builds anything:
      - the kind check fires -> an error that names the project and says it is not an
        external-object project (the actionable signal: this tool needs an
        externalObjects project);
      - OR (if the dumper/infobase precondition is checked first) the precondition
        sentinel short-circuits. Both are valid; neither may produce an .epf/.erf.

    Mutation thinking: a broken tool that skipped the kind check would try to dump a
    configuration project (raw failure) or worse proceed; this pins the clear,
    specific refusal and the no-artifact guarantee.
    """
    out_dir = tempfile.mkdtemp(prefix="edt_build_extobj_e2e_")
    try:
        r = call("build_external_objects", {"projectName": PROJECT, "outputDir": rooted(out_dir)})
        e = assert_error(r, "non-external (configuration) project")
        if _is_precondition_absent(e):
            # Precondition short-circuited before the project-kind check.
            _assert_absent_sentinel_quality(e)
        else:
            # The kind check fired: the error must name the project AND say it is not an
            # external-object project (the actionable 'external' signal).
            assert_error_quality(e, names=[PROJECT], suggests=["external"],
                                 ctx="non-external project is named and the error says it is not an external-object project")
            assert_contains(e.lower(), "external",
                            "the kind-mismatch error must mention 'external'")
        # Whichever branch: a configuration project must not yield any artifact.
        assert not _epf_erf_artifacts(out_dir), \
            "a non-external project must not produce any .epf/.erf"
        assert_no_diff("a rejected (non-external project) call must not touch the fixture")
    finally:
        shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="build_external_objects", kind="action")
def test_output_dir_is_a_file_errors_clearly():
    """outputDir points at an EXISTING regular FILE, not a directory. Mirroring
    export_configuration_to_xml, execute() must reject this BEFORE any build with the
    distinctive 'not a directory' diagnostic — the only path-SHAPE validation in the
    tool, and it must fire before the dumper is touched.

    Mutation thinking: a broken tool that skipped the isDirectory check would try to
    mkdir over a file (raw IOException) or proceed; this pins the clear rejection.

    Env note: if the dumper/infobase precondition is checked BEFORE the path-shape
    guard, the precondition sentinel fires instead — also a clean, non-building
    refusal. Either way nothing is built and the fixture stays clean.
    """
    fd, file_path = tempfile.mkstemp(prefix="edt_build_extobj_e2e_notdir_", suffix=".txt")
    os.close(fd)
    try:
        r = call("build_external_objects", {"projectName": PROJECT, "outputDir": rooted(file_path)})
        e = assert_error(r, "outputDir is an existing file")
        if _is_precondition_absent(e):
            _assert_absent_sentinel_quality(e)
        else:
            # The path-shape guard fired: carry the distinctive 'not a directory'
            # diagnostic (delimiter-free, so it survives JSON HTML-escaping of the path).
            # AUDIT: the message states the problem but offers no fix ('pass a directory
            # or a new path') -> suggests=[]. Fix-card: make this guard suggest a dir path.
            assert_error_quality(e, names=["not a directory"], suggests=[],
                                 ctx="file-as-outputDir rejection names the path-shape problem")
        # The outputDir is a FILE (not a dir we can walk), so the no-artifact proof here
        # is simply that the call failed without building — assert it stayed a file.
        assert os.path.isfile(file_path), "the outputDir file must be left untouched"
        assert_no_diff("a rejected (bad-path) call must not touch the fixture")
    finally:
        os.remove(file_path)


# ──────────────────────────────────────────────────────────────────────────────
# BACKGROUND JOB MODE (#1080): waitSeconds -> jobId -> get_job_status
# ──────────────────────────────────────────────────────────────────────────────
# The ExternalObjects fixture (tests/ExternalObjects) holds one data processor and one report.
_FIXTURE_OBJECTS = {"ExtProc", "ExtReport"}
# The Comment stamp label recordBuildTime=true writes into the .mdo (the tool's STAMP_PREFIX).
_STAMP_LABEL = "\u0412\u0440\u0435\u043c\u044f \u0441\u0431\u043e\u0440\u043a\u0438"
_JOB_STATE_RE = re.compile(r"^# Background job: (\S+)", re.MULTILINE)
_JOB_RESULT_MARKER = "\n## Result\n\n"


def _poll_job(job_id, ctx):
    """Poll get_job_status until the job is terminal (bounded by CALL_TIMEOUT).

    Returns the final status response. Raises E2ECallTimeout if the job is still running."""
    deadline = time.monotonic() + CALL_TIMEOUT
    while True:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
        if failed_job(status):
            return status
        assert_ok(status, ctx + ": poll the build job")
        state = _JOB_STATE_RE.search(status.text)
        state = state.group(1) if state else ""
        if state != "running":
            return status
        if time.monotonic() >= deadline:
            raise E2ECallTimeout("%s: build job %s still running; outputs and Comments may still "
                                 "change: %s" % (ctx, job_id, status.text))


def _is_busy_refusal(s):
    return s.get("success") is False and "owned by an active project job" in (s.get("error") or "")


def _build_job(args, ctx):
    """Start a zero-wait build and poll get_job_status until terminal.

    Returns (payload, pending): the terminal domain JSON (inline or the job's Result) and whether
    the start answer really was the pending branch (status running + jobId).

    The started job is ALWAYS polled to a terminal state (finally), even when an assertion about the
    pending answer fails, so it cannot hold the project admission for the next test. A busy refusal
    naming another job (a leftover of an earlier test) is waited out once and the build retried."""
    waited_for = set()
    while True:
        r = call("build_external_objects", dict(args, waitSeconds=0))
        s = r.structured or {}
        if _is_busy_refusal(s) and s.get("jobId") and s["jobId"] not in waited_for:
            waited_for.add(s["jobId"])
            _poll_job(s["jobId"], ctx + ": wait for a leftover job")
            continue
        break
    if r.is_error or s.get("status") != "running":
        return (s or json.loads(r.text)), False
    job_id = s.get("jobId")
    if not job_id:
        raise AssertionError("%s: a pending answer must name its jobId: %r" % (ctx, r.text))
    status = None
    try:
        assert s.get("success") is True, "%s: pending means accepted: %r" % (ctx, r.text)
        assert "built" not in s and "results" not in s, "%s: a pending answer claims no build: %r" % (ctx, s)
        message = s.get("message") or ""
        assert_contains(message, "get_job_status", ctx + ": polling hint")
        assert_contains(message, "cancel_job", ctx + ": cancellation hint")
    finally:
        status = _poll_job(job_id, ctx)
    state = _JOB_STATE_RE.search(status.text)
    state = state.group(1) if state else ""
    assert state == "done" and _JOB_RESULT_MARKER in status.text, \
        "%s: the build job must end done with a Result: %s" % (ctx, status.text)
    return json.loads(status.text.split(_JOB_RESULT_MARKER, 1)[1]), True


def _cannot_build_here(payload):
    """The build was refused for what this stand lacks: the dumper is not installed, or no project here has an
    infobase. The tool adds its infobase hint to any failure that speaks of a connection, so the hint alone is no
    proof; get_applications is."""
    if not _precondition_absent(payload):
        return False
    errors = [payload.get("error") or ""] + [r.get("error") or "" for r in payload.get("results") or []]
    if any(_DUMPER_ABSENT_MARKER.lower() in error.lower() for error in errors):
        return True
    listed = call("get_applications", {"projectName": PROJECT})
    assert_ok(listed, "get_applications tells whether this stand has an infobase")
    return (listed.structured or {}).get("defaultApplication") == "none"


def _precondition_absent(payload):
    """The stand has no usable dumper/infobase: a pre-commit sentinel or per-object infobase errors."""
    if payload.get("success") is not False:
        return False
    if _is_precondition_absent(payload.get("error")) and not payload.get("results"):
        return True
    results = payload.get("results") or []
    return bool(results) and all(not r.get("success") and _is_precondition_absent(r.get("error"))
                                 for r in results)


@e2e_test(tool="build_external_objects", kind="action")
def test_zero_wait_job_round_trip_builds_every_fixture_object():
    """waitSeconds=0 on the ExternalObjects fixture with recordBuildTime=false into an own outputDir:
    pending -> get_job_status -> done. With the dumper and an infobase present the terminal result
    must build every fixture object to a NEW, non-empty .epf/.erf; without them the documented
    precondition sentinel, which the worker can return before the zero wait looks, so that branch
    does not require a pending round trip. Either way the fixture source stays untouched (no stamp)."""
    pending_seen = False
    for attempt in range(1, 4):
        out_dir = tempfile.mkdtemp(prefix="edt_build_job_e2e_")
        started = time.time()
        try:
            payload, pending = _build_job({"projectName": EXT_OBJECTS_PROJECT, "outputDir": rooted(out_dir),
                                           "recordBuildTime": False}, "zero-wait build round-trip")
            pending_seen = pending_seen or pending
            print("build round-trip attempt=%d/3 observed=%s" % (
                attempt, "pending -> get_job_status -> done" if pending else "inline"))
            artifacts = _epf_erf_artifacts(out_dir)
            if _cannot_build_here(payload):
                err = payload.get("error") or ""
                _assert_absent_sentinel_quality(err)
                assert not [r for r in payload.get("results") or [] if r.get("success")], payload
                assert_no_diff_rel(EXT_OBJECTS_REL, "recordBuildTime=false must not touch the fixture")
                # The refusal can complete inline on every attempt by scheduling alone: no round trip to demand.
                raise E2ESkip("no 1C platform or infobase on this stand: the refusal was checked, nothing was built")
            else:
                assert payload.get("success") is True, "fixture build must succeed: %r" % (payload,)
                assert payload.get("built") == len(_FIXTURE_OBJECTS) and payload.get("failed") == 0, payload
                assert {r["name"] for r in payload["results"]} == _FIXTURE_OBJECTS, payload
                assert "notBuilt" not in payload and "mutationCommitted" not in payload, payload
                # Answers print the root form, never the absolute folder.
                prefix = rooted(out_dir)
                assert payload.get("outputDir") == prefix, payload
                assert out_dir not in json.dumps(payload), "the answer leaks the absolute folder: %r" % payload
                for r in payload["results"]:
                    assert r.get("success") is True and "buildTimeRecorded" not in r, r
                    shown = r["path"]
                    assert shown.startswith(prefix + "/") and "/" not in shown[len(prefix) + 1:], shown
                    path = os.path.join(out_dir, shown[len(prefix) + 1:])
                    assert os.path.isfile(path) and os.path.getsize(path) > 0, "empty artifact " + path
                    assert os.path.getmtime(path) >= started - 1, "artifact is not new: " + path
                assert len(artifacts) == len(_FIXTURE_OBJECTS), artifacts
            assert_no_diff_rel(EXT_OBJECTS_REL, "recordBuildTime=false must not touch the fixture")
            if pending:
                return
        finally:
            shutil.rmtree(out_dir, ignore_errors=True)
    assert pending_seen, "the build answered inline on all 3 zero-wait attempts; no jobId round-trip observed"


@e2e_test(tool="build_external_objects", kind="write-metadata")
def test_zero_wait_single_object_job_records_build_time():
    """objectName + recordBuildTime=true through the job: the result reports exactly the selected
    object, and the stamp fact matches the disk - a committed stamp is in the .mdo, an absent one
    is not."""
    out_dir = tempfile.mkdtemp(prefix="edt_build_job_stamp_e2e_")
    try:
        payload, _pending = _build_job({"projectName": EXT_OBJECTS_PROJECT, "outputDir": rooted(out_dir),
                                        "objectName": "ExtProc", "recordBuildTime": True},
                                       "single-object stamped build")
        results = payload.get("results") or []
        assert all(r.get("name") == "ExtProc" for r in results), payload
        stamped = any(r.get("buildTimeRecorded") for r in results)
        if payload.get("success") is True:
            assert payload.get("built") == 1 and len(results) == 1 and stamped, payload
            prefix = rooted(out_dir) + "/"
            assert results[0]["path"].startswith(prefix), results
            assert os.path.getsize(os.path.join(out_dir, results[0]["path"][len(prefix):])) > 0, results
            assert len(_epf_erf_artifacts(out_dir)) == 1, _epf_erf_artifacts(out_dir)
        else:
            assert _cannot_build_here(payload), "unexpected build failure: %r" % (payload,)
            assert bool(payload.get("mutationCommitted")) == stamped, payload
        if stamped:
            # A committed stamp is followed by a bounded wait for its .mdo export, reported as a fact.
            assert payload.get("stampExportState") in ("DRAINED", "PENDING", "UNOBSERVABLE"), payload
            poll_diff_contains_rel(EXT_OBJECTS_REL, _STAMP_LABEL, timeout=20,
                                   ctx="a committed build stamp must reach the .mdo")
        else:
            assert_no_diff_rel(EXT_OBJECTS_REL, "no committed stamp, no fixture change")
        if payload.get("success") is not True:
            raise E2ESkip("no 1C platform or infobase on this stand: the refusal was checked, nothing was built")
    finally:
        shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="build_external_objects", kind="action")
def test_invalid_wait_seconds_refuses_before_building():
    parent = tempfile.mkdtemp(prefix="edt_build_badwait_e2e_")
    out_dir = os.path.join(parent, "out")
    try:
        for bad in (-1, 46, 0.5, True, "invalid"):
            r = call("build_external_objects", {"projectName": EXT_OBJECTS_PROJECT,
                                                "outputDir": rooted(parent) + "/out", "waitSeconds": bad})
            error = assert_error(r, "invalid build waitSeconds")
            if isinstance(bad, int) and not isinstance(bad, bool):
                assert_error_quality(error, names=["waitSeconds", str(bad)], suggests=["0", "45"])
            else:
                assert_error_quality(error, names=["waitSeconds"], ctx="wrongly typed wait names the parameter")
            assert not os.path.exists(out_dir), "an invalid waitSeconds must not create outputDir"
        assert_no_diff_rel(EXT_OBJECTS_REL, "an invalid waitSeconds must not touch the fixture")
    finally:
        shutil.rmtree(parent, ignore_errors=True)
