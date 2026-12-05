"""Revalidation: terminal Markdown, job polling, strict waits, and fresh validation markers.

The harness owns disk/model resets. Effect probes edit one fixture module externally;
only revalidate_objects refreshes it before the immediate marker read-back. No production delay.
"""

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    PROJECT, PROJECT_DIR, os, read_disk, assert_diff_contains, wait_for_project_ready,
)


def _domain_success(text):
    assert_contains(text, "tool: revalidate_objects", "domain owner")
    assert ("# Full project revalidation completed" in text or "# Revalidation completed" in text), text


def _complete(result):
    """Return the domain text; a done job is not itself evidence of domain success."""
    assert_ok(result, "accepted or completed revalidation")
    ids = [line[len("jobId: "):] for line in result.text.splitlines() if line.startswith("jobId: ")]
    if not ids:
        assert_contains(result.text, "status: success", "fast inline must be terminal success")
        _domain_success(result.text)
        print("revalidate_objects: observed verified fast inline completion")
        return result.text
    assert len(ids) == 1, result.text
    assert_contains(result.text, "status: running", "pending state")
    assert_contains(result.text, "get_job_status", "pending polling hint")
    for _ in range(15):
        polled = call("get_job_status", {"jobId": ids[0], "waitSeconds": 20})
        assert_ok(polled, "poll revalidation")
        assert_contains(polled.text, ids[0], "job identity survives polling")
        assert_contains(polled.text, "revalidate_objects", "poll retains the owning tool")
        if polled.text.startswith("# Background job: done"):
            assert_contains(polled.text, "## Result", "terminal job retains domain result")
            assert_contains(polled.text, "status: success", "done must contain domain success")
            _domain_success(polled.text)
            print("revalidate_objects: observed pending jobId round-trip to done")
            return polled.text
        assert_contains(polled.text, "# Background job: running", "no failed/cancelled state allowed")
    raise AssertionError("revalidate_objects job did not finish; last poll: " + polled.text)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS (safe: recompute markers, never touch the project tree)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="revalidate_objects", kind="action")
def test_full_project_revalidation_reports_success_and_does_not_mutate():
    """Full revalidation: omit `objects` -> the tool runs an INCREMENTAL_BUILD and
    returns the full-mode MARKDOWN status. Asserts the real FrontMatter contract
    (status: success, mode: full, the right project) AND that no project file
    changed on disk.

    Mutation thinking: a tool that no-oped, returned an error, swapped the mode
    token, or reported the wrong project would fail one of these. A tool that
    secretly wrote into the project tree would fail assert_no_diff().
    """
    r = call("revalidate_objects", {"projectName": PROJECT})
    text = _complete(r)
    assert_ok(r, "full project revalidation")

    # FrontMatter (in text for a MARKDOWN tool) must tag the producing tool,
    # carry success status, name the project, and select the FULL mode branch.
    assert_contains(text, "tool: revalidate_objects",
                    "FrontMatter must tag the producing tool")
    assert_contains(text, "status: success",
                    "full revalidation must report success status")
    assert_contains(text, "project: " + PROJECT,
                    "FrontMatter must echo the requested project")
    assert_contains(text, "mode: full",
                    "omitting `objects` must select the full-project mode")
    # Body heading is mode-specific: full uses "# Full project revalidation completed".
    assert_contains(text, "# Full project revalidation completed",
                    "full-mode body heading must render")

    assert_no_diff("revalidation recomputes markers only; the project tree must be clean")


@e2e_test(tool="revalidate_objects", kind="action")
def test_partial_revalidation_validates_real_fqn_and_does_not_mutate():
    """Partial revalidation of a REAL fixture object (Catalog.Catalog exists, name
    'Catalog'): the tool looks it up in the BM model, schedules validation, and
    reports it under "## Validated (1)" with mode: objects.

    Mutation thinking: a broken FQN lookup (wrong normalization, reading outside the
    BM read transaction, or dropping the object) would push Catalog.Catalog into the
    "Not found" section instead of "Validated", failing the Validated assertion. The
    objectsFound: 1 frontmatter count is the second independent signal.
    """
    r = call("revalidate_objects", {
        "projectName": PROJECT,
        "objects": ["Catalog.Catalog"],
    })
    text = _complete(r)
    assert_ok(r, "partial revalidation of Catalog.Catalog")

    assert_contains(text, "status: success",
                    "partial revalidation of a real object must succeed")
    assert_contains(text, "mode: objects",
                    "passing `objects` must select the per-object mode")
    assert_contains(text, "objectsRequested: 1",
                    "frontmatter must count the one requested FQN")
    assert_contains(text, "objectsFound: 1",
                    "Catalog.Catalog exists -> it must be counted as found")
    # The found object is listed in the Validated table; "Not found" must NOT appear
    # for a real object (no spurious not-found section).
    assert_contains(text, "## Validated (1)",
                    "the resolved object must be reported under Validated")
    assert_contains(text, "Catalog.Catalog",
                    "the validated FQN must be echoed in the body")

    assert_no_diff("partial revalidation recomputes markers only; project tree must be clean")


@e2e_test(tool="revalidate_objects", kind="action")
def test_partial_revalidation_nonexistent_fqn_is_reported_not_errored():
    """EDGE (not an error): a non-existent FQN in `objects` is NOT a tool error.
    Partial revalidation reports it under "## Not found (n)" and still returns
    status: success with objectsFound: 0. This pins the documented behaviour: a
    missing object is surfaced, not silently dropped and not raised as isError.

    Mutation thinking: if the lookup mis-reported the missing FQN as "Validated"
    (objectsFound: 1) or the tool raised isError, this fails. The bad FQN value must
    appear in the body so the caller knows WHICH object was missing.
    """
    bad = "Catalog.NoSuchCatalog_e2e"
    r = call("revalidate_objects", {
        "projectName": PROJECT,
        "objects": [bad],
    })
    # This is a SUCCESS response (the tool succeeds, the object is merely "not found").
    text = _complete(r)
    assert_ok(r, "partial revalidation with a non-existent FQN is a success, not an error")

    assert_contains(text, "status: success",
                    "a missing object is reported, not raised as a tool error")
    assert_contains(text, "objectsFound: 0",
                    "a non-existent FQN must NOT be counted as found")
    assert_contains(text, "## Not found (1)",
                    "the missing object must be surfaced in the Not found section")
    assert_contains(text, bad,
                    "the Not found section must name WHICH FQN was missing")
    # Guardrail: it must NOT have invented a Validated section for the missing object.
    assert_not_contains(text, "## Validated",
                        "a non-existent object must not appear as Validated")

    assert_no_diff("a no-op lookup must not touch the project tree")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="revalidate_objects", kind="action")
def test_missing_project_name_errors_clearly():
    """Missing required projectName. execute() skips the ProjectStateChecker
    pre-check (empty name) and revalidateObjects hits the guard
    `ToolResult.error("projectName is required")`.

    Must be a clean, named required-arg error -> NOT a NullPointer / generic failure.
    """
    r = call("revalidate_objects", {"objects": ["Catalog.Catalog"]})
    e = assert_error(r, "missing projectName")
    # Message names the missing parameter.
    # AUDIT: "projectName is required" names the param but offers no next step
    # (no sibling such as list_projects to discover a valid project) -> suggests=[]
    # intentionally. Fix-card: make the required-arg guard actionable.
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="revalidate_objects", kind="action")
def test_empty_project_name_errors_clearly():
    """Boundary: projectName present but the EMPTY string. extractStringArgument
    yields an empty value -> the pre-check is skipped (its guard is
    `projectName != null && !projectName.isEmpty()`) and revalidateObjects' own
    `projectName == null || projectName.isEmpty()` guard fires with
    "projectName is required". An empty name must NOT silently resolve to a default
    project (that would be a silent-success bug).
    """
    r = call("revalidate_objects", {"projectName": "", "objects": ["Catalog.Catalog"]})
    e = assert_error(r, "empty-string projectName")
    # AUDIT: empty value is reported via the same "projectName is required" guard;
    # it does not distinguish "empty" from "omitted" and offers no next step.
    # suggests=[] intentional; fix-card to make the guard actionable.
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="empty projectName rejected by the required-arg guard")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="revalidate_objects", kind="action")
def test_nonexistent_project_errors_clearly():
    """Valid-shaped args, but the project does not exist. execute() runs
    ProjectStateChecker.buildingErrorOrNull(projectName) FIRST; that pre-check refuses
    ONLY the transient BUILDING state and returns null for an unknown name, so control
    falls through to revalidateObjects' own resolution: ProjectContext.of(bad).exists()
    is false -> ToolResult.error(ProjectContext.notFoundMessage(bad)).

    Assert the real downstream error -- it echoes the bad name the caller passed AND
    points at list_projects to discover a valid project, which is the diagnostic plus
    next step the user actually needs.
    """
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("revalidate_objects", {
        "projectName": bad,
        "objects": ["Catalog.Catalog"],
    })
    e = assert_error(r, "non-existent project")
    # The error surfaced is the shared ProjectContext.notFoundMessage(name) branch:
    # "Project not found: <name>. Use list_projects to see available projects." -- it
    # echoes the bad project name AND points the caller at list_projects to discover a
    # valid one, so the error is actionable.
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="revalidate_objects", kind="action")
def test_nonexistent_project_with_full_mode_errors_clearly():
    """Same unknown-project case, but via the FULL-mode path (no `objects` at all),
    to prove an unknown project is rejected regardless of mode (a full revalidation of
    a non-existent project must NOT silently "succeed"). The BUILDING-only pre-check
    returns null for an unknown name, so revalidateObjects' own resolution emits the
    same shared, actionable ProjectContext.notFoundMessage(name) error as the
    partial-mode case (names the value AND points at list_projects).
    """
    bad = "GhostProject_full_e2e"
    r = call("revalidate_objects", {"projectName": bad})
    e = assert_error(r, "non-existent project, full mode")
    # Same shared ProjectContext.notFoundMessage(name) branch as the partial-mode case:
    # it names the bad value AND points the caller at list_projects to discover a valid one.
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="full-mode unknown project names the bad value and points at list_projects")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="revalidate_objects", kind="action")
def test_invalid_wait_seconds_refused_without_work():
    # Out-of-range integers reach the tool, which names the range and the recovery.
    for bad in (-1, 46):
        r = call("revalidate_objects", {"projectName": PROJECT, "waitSeconds": bad})
        err = assert_error(r, "out-of-range waitSeconds")
        assert_error_quality(err, names=["waitSeconds", "0 to 45"], suggests=["Pass 0", "omit"],
                             ctx="invalid wait names the range and recovery")
        assert not (r.structured or {}).get("jobId"), r.structured
    # Values of the wrong type are refused earlier by the shared inputSchema validator, which names the
    # parameter and says nothing ran; either refusal must name the parameter and start no job.
    # JSON null is treated as an omitted argument by the transport (the default wait applies), so it is
    # not a refusal case here.
    for bad in (0.5, 2147483648, "bad", True):
        r = call("revalidate_objects", {"projectName": PROJECT, "waitSeconds": bad})
        err = assert_error(r, "wrongly typed waitSeconds")
        assert_error_quality(err, names=["waitSeconds"], ctx="wrongly typed wait names the parameter")
        assert not (r.structured or {}).get("jobId"), r.structured
    assert_no_diff("invalid waits cannot refresh or validate")


def _fresh_marker_attempt(objects, probe):
    wait_for_project_ready()
    before = call("get_project_errors", {"projectName": PROJECT, "objects": ["CommonModule.OK"]})
    assert_ok(before, "baseline marker read")
    assert_not_contains(before.text, probe, "probe marker absent before the external edit")
    path = "CommonModules/OK/Module.bsl"
    source = read_disk("src/" + path)
    assert_not_contains(source, probe, "fixture does not already contain the probe")
    addition = "\nProcedure " + probe + "Probe() Export\n    " + probe + "();\nEndProcedure\n"
    with open(os.path.join(PROJECT_DIR, "src", path), "w", encoding="utf-8", newline="") as module:
        module.write(source + addition)
    assert_diff_contains(probe + "();", "controlled external source edit reached disk")
    args = {"projectName": PROJECT, "waitSeconds": 0}
    if objects is not None:
        args["objects"] = objects
    result = call("revalidate_objects", args)
    terminal = _complete(result)
    assert_contains(terminal, "mode: " + ("full" if objects is None else "objects"), "requested scope")
    if objects is not None:
        assert_contains(terminal, "objectsFound: 1", "target object was resolved")
    # No polling of markers after terminal: an early-success implementation must fail this immediate read.
    after = call("get_project_errors", {"projectName": PROJECT, "objects": ["CommonModule.OK"]})
    assert_ok(after, "fresh markers after terminal revalidation")
    assert_contains(after.text, probe, "undefined procedure marker proves revalidation picked up the external edit")
    assert_diff_contains(probe + "();", "revalidation must preserve the external source edit")
    # _complete validates running + jobId and always polls that identity when it is present.
    return any(line.startswith("jobId: ") for line in result.text.splitlines())


def _fresh_marker_round_trip(objects, probe):
    """Require an observed pending response; inline-only runs do not prove the round-trip."""
    mode = "full" if objects is None else "objects"
    attempts = 5
    for attempt in range(1, attempts + 1):
        # Each external edit invalidates the fixture again; a warm no-op cannot reuse an old marker.
        pending = _fresh_marker_attempt(objects, probe + "Attempt" + str(attempt))
        observed = "pending -> get_job_status -> done" if pending else "inline (retry required)"
        print("revalidate_objects round-trip: mode=%s attempt=%d/%d observed=%s" % (
            mode, attempt, attempts, observed))
        if pending:
            return
    raise AssertionError(
        "revalidate_objects mode=%s completed inline on all %d fresh-marker attempts; "
        "no pending status: running/jobId round-trip through get_job_status was observed" % (mode, attempts))


@e2e_test(tool="revalidate_objects", kind="write-metadata")
def test_zero_wait_full_job_round_trip_has_fresh_markers():
    _fresh_marker_round_trip(None, "E2eRevalidateMissingFull1080")


@e2e_test(tool="revalidate_objects", kind="write-metadata")
def test_zero_wait_targeted_job_round_trip_has_fresh_markers():
    _fresh_marker_round_trip(["CommonModule.OK"], "E2eRevalidateMissingTarget1080")
