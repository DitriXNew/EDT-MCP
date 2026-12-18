"""
e2e tests for resync_to_disk (kind: action; the repair test is kind: write-metadata).

WHAT THE TOOL DOES (ResyncToDiskTool.java)
------------------------------------------
resync_to_disk walks EVERY metadata top object of a project's BM model (read
transaction, getTopObjectIterator, keep only MdObject), computes which of them have
no .mdo on disk (missingBefore — the real desync) and force-exports ONLY that
missing subset under src/ (fullExport=true rewrites every .mdo and every Form.form
instead — other content files such as templates are never rewritten — the export runs on
the UI thread, so the subset is the default). objects=[fqn, ...] re-saves just the
named objects or forms from the model, unchanged. It integrity-checks
src/<TypeDir>/<Name>/<Name>.mdo before AND after the export, and then scans the
Configuration's many-valued MdObject reference collections for UNRESOLVED PROXIES
("dangling"/"orphaned" entries with no .mdo and no BM body — the source of
md-reference-intergrity "lost reference" warnings that block update_database / XML
import). The dangling scan is REPORT-ONLY by default (danglingFound +
danglingDetails); cleanDanglingReferences=true is the destructive opt-in that
removes them and rewrites Configuration.mdo. With default parameters a run on an
in-sync project writes NOTHING (empty export list, report-only scan) and reports
missingBeforeCount: 0 / danglingFound: 0 — idempotent.

RESPONSE SHAPE (IMPORTANT)
--------------------------
ResyncToDiskTool.getResponseType() == JSON, so the real payload lands in
Result.structured (NOT Result.text). The success envelope is:
    {"success": true,
     "projectName": "<name>",
     "objectsExported": <int>, "totalTopObjects": <int>,
     "fullExport": <bool>, "revalidate": <bool>,        # request flags echoed back
     "missingBeforeCount": <int>, "missingBefore": [<fqn>, ...],
     "stillMissingCount": <int>, "stillMissing": [<fqn>, ...],
     "cleanDanglingReferences": <bool>,
     "danglingFound": <int>, "danglingRemovedCount": <int>,
     "danglingRemoved": [...], "danglingDetails": [...],
     "message": "..."}
On error the envelope is {"success": false, "error": "<message>"} and the protocol
layer marks the result isError; assert_error returns that error string.

ACTION-TOOL SAFETY — why the happy paths are safe on the committed fixture
--------------------------------------------------------------------------
The fixture (TestConfiguration) is committed in-sync: every metadata object has its
.mdo on disk and the Configuration has no dangling references. A default resync
therefore exports NOTHING (objectsExported == 0) and removes NOTHING — the committed
tree must stay byte-for-byte unchanged (assert_no_diff). A fullExport=true resync
re-exports the SAME bytes (idempotent), so the tree stays clean there too.

SCOPED RE-SAVE (kind: write-metadata)
-------------------------------------
test_resave_of_a_form_drops_a_value_edt_could_not_load seeds an unknown enum literal
into the fixture form's Form.form, reloads the project, and re-saves the form through
its Russian address: EDT loaded the default instead of the literal, so the rewritten
file no longer carries it. That loss is the documented price of a re-save.

REPAIR PATH (kind: write-metadata)
----------------------------------
test_repair below exercises the real desync repair end-to-end: seed a Catalog via
create_metadata, delete its .mdo straight off the fixture path (simulating the
"object in the model / Configuration.mdo but no file on disk" drift), then resync —
the EXPORT side restores the file even with all-default (report-only) parameters,
and objectsExported == missingBeforeCount pins the subset decision live.

WHY THE DANGLING-REMOVAL PATH IS UNIT-COVERED, NOT E2E
------------------------------------------------------
A genuinely dangling Configuration reference is an unresolved proxy left behind
when an object's BODY is lost while its registration survives. Every public write
tool keeps the model and the Configuration consistent (delete_metadata removes the
registration together with the object), so there is no headless way to fabricate
one through the MCP surface without hand-corrupting EDT's internal BM store. The
e2e suite therefore pins the FLAG CONTRACT (report-only default, explicit-true
echo, nothing removed on a clean project) and the commit-honest removal reporting
is pinned at the unit level: ResyncToDiskToolTest.testThrowingRemovalTaskReportsNoRemovals /
testSuccessfulRemovalTaskClaimsRemovalOnlyAfterReturn / testReportOnlyTaskClaimsNoRemoval
(a throwing BM write task must surface danglingWarning and claim NO removals).

REAL ERROR / SENTINEL PATHS (read from the Java)
------------------------------------------------
  - projectName missing/empty: AbstractMetadataWriteTool.execute() runs the
    BUILDING-only pre-check (null for an absent name) then marshals to the UI thread;
    executeOnUiThread hits `if (projectName == null || projectName.isEmpty())
    return ToolResult.error("projectName is required")`.
  - projectName non-existent: resolveProjectAndConfig -> ProjectContext.notFoundMessage
    (names the bad value AND points at list_projects).
"""

import os
import shutil
import time

from harness import (
    clean_call,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_marker_contract,
    assert_no_diff,
    assert_no_marker_fields,
    e2e_test,
    E2ESkip,
    project_error_rows,
    read_disk,
    poll_project_error_check,
    reset_model,
    settle_or_fail,
    wait_for_project_ready,
    wait_for_named_projects_ready,
    CALL_TIMEOUT,
    PROJECT,
    PROJECT_DIR,
)


def _success_envelope(r, ctx):
    """Validate the JSON success envelope and return the structured dict.

    A JSON tool MUST populate structuredContent; a missing/typed-wrong envelope means
    the tool returned the wrong shape (a real regression), so we hard-fail."""
    sc = r.structured
    if not isinstance(sc, dict):
        raise AssertionError("expected structuredContent dict [%s]: %r" % (ctx, sc))
    if sc.get("success") is not True:
        raise AssertionError("resync envelope must set success=true [%s]: %r" % (ctx, sc))
    if "error" in sc:
        raise AssertionError("success envelope must NOT carry an 'error' field [%s]: %r" % (ctx, sc))
    return sc


def _assert_clean_dangling_scan(sc, ctx):
    """On the committed fixture no valid reference may be mistaken for dangling."""
    if sc.get("danglingFound") != 0:
        raise AssertionError(
            "the in-sync fixture must have no dangling references [%s]: danglingFound=%r details=%r"
            % (ctx, sc.get("danglingFound"), sc.get("danglingDetails")))
    if sc.get("danglingRemovedCount") != 0:
        raise AssertionError(
            "nothing may be removed on a clean Configuration [%s]: danglingRemovedCount=%r"
            % (ctx, sc.get("danglingRemovedCount")))


def _poll(predicate, timeout=15):
    """Poll a boolean predicate (no blind sleep); returns its final value."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        if predicate():
            return True
        time.sleep(0.5)
    return predicate()


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH (safe: the committed fixture is in-sync -> default run is a no-op)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="resync_to_disk", kind="action")
def test_resync_in_sync_fixture_is_a_noop_and_does_not_mutate():
    """The committed fixture is in-sync, so a DEFAULT resync must report it as such and
    write nothing: missingBeforeCount==0, stillMissingCount==0, danglingFound==0 — and,
    because only the MISSING subset is exported by default, objectsExported must be 0
    (there is nothing missing to export) while totalTopObjects stays positive.

    Mutation thinking: a tool that mis-classified internal non-MdObject top objects
    (content forms, BSL index objects) as missing .mdo would push missingBeforeCount>0
    and objectsExported>0; a regression back to export-everything-by-default would show
    objectsExported==totalTopObjects; a tool that wrongly flagged a VALID reference as
    dangling would report danglingFound>0. The no-op envelope plus a clean working tree
    pins all of it."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT})
    assert_ok(r, "resync_to_disk on the in-sync fixture")

    sc = _success_envelope(r, "in-sync resync")
    assert_no_marker_fields(sc, "the default mode reports no markers")
    if sc.get("projectName") != PROJECT:
        raise AssertionError("envelope must echo the project %r: %r" % (PROJECT, sc.get("projectName")))
    # An in-sync fixture: nothing was missing on disk before or after.
    if sc.get("missingBeforeCount") != 0:
        raise AssertionError(
            "in-sync fixture must report missingBeforeCount==0: %r (missingBefore=%r)"
            % (sc.get("missingBeforeCount"), sc.get("missingBefore")))
    if sc.get("stillMissingCount") != 0:
        raise AssertionError(
            "nothing must remain missing after the export: %r" % sc.get("stillMissingCount"))
    _assert_clean_dangling_scan(sc, "in-sync resync")
    # Subset-export default: nothing missing -> nothing exported. The walk itself must
    # still have seen the whole configuration.
    if sc.get("objectsExported") != 0:
        raise AssertionError(
            "an in-sync default resync must export NOTHING (subset export): objectsExported=%r"
            % sc.get("objectsExported"))
    total = sc.get("totalTopObjects")
    if not isinstance(total, int) or total <= 0:
        raise AssertionError("totalTopObjects must be a positive int: %r" % total)

    # #408: the tool STATES that it queued nothing, instead of the barrier rebuilding that
    # boolean out of these report counters afterwards. An empty list is the finding; the member
    # would be ABSENT if the tool could not tell, and those two must never look the same.
    if sc.get("writtenProjects") != []:
        raise AssertionError(
            "an in-sync resync queued nothing and must publish an EMPTY writtenProjects: %r"
            % (sc.get("writtenProjects"),))

    # Ground truth: a default run on an in-sync project writes nothing at all, so the
    # committed tree must be unchanged.
    assert_no_diff("default resync of an in-sync project must not change any tracked file")


@e2e_test(tool="resync_to_disk", kind="action")
def test_full_export_reexports_every_top_object():
    """fullExport=true opts back in to the export-everything refresh: every top object EDT
    rewrites is force-exported - the metadata objects walked for totalTopObjects AND the
    content forms, so objectsExported > totalTopObjects - while template content and rights
    are left alone (a forced template export can write a truncated Template.mxlx) -
    the flag is echoed back, and — because the fixture is in-sync — the re-export rewrites
    the SAME bytes, so the committed tree still must not change.

    fullExport=true would overwrite on-disk edits, so it is gated behind the
    overwriteDiskEdits confirm (see test_full_export_without_confirm_is_rejected); this
    happy path passes overwriteDiskEdits=true to clear the guard.

    Mutation thinking: a fullExport that silently stayed on the subset path would
    report objectsExported==0 here; one that exported only the metadata objects (and so
    never rewrote a Form.form) would report objectsExported == totalTopObjects; an export
    that produced different bytes for an unchanged model would fail assert_no_diff."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT, "fullExport": True, "overwriteDiskEdits": True})
    assert_ok(r, "resync_to_disk fullExport=true overwriteDiskEdits=true")

    sc = _success_envelope(r, "full-export resync")
    assert_no_marker_fields(sc, "fullExport reports no markers")
    if sc.get("fullExport") is not True:
        raise AssertionError("envelope must echo fullExport=true: %r" % sc.get("fullExport"))
    exported = sc.get("objectsExported")
    total = sc.get("totalTopObjects")
    if not isinstance(exported, int) or exported <= 0:
        raise AssertionError("fullExport must export a positive count: %r" % exported)
    if not isinstance(total, int) or exported <= total:
        raise AssertionError(
            "fullExport must export every file-backed top object, content forms included, so "
            "more than the metadata objects: objectsExported(%r) <= totalTopObjects(%r)"
            % (exported, total))
    _assert_clean_dangling_scan(sc, "full-export resync")

    assert_no_diff("full re-export of an in-sync project must rewrite identical bytes")


# ──────────────────────────────────────────────────────────────────────────────
# DANGLING-SCAN FLAG CONTRACT (the removal itself is unit-covered — see module doc)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="resync_to_disk", kind="action")
def test_report_only_is_the_default():
    """A call WITHOUT cleanDanglingReferences must run the scan report-only: the
    envelope echoes cleanDanglingReferences==false and danglingRemovedCount stays 0.
    This pins the review-driven default flip (the destructive removal must be an
    explicit opt-in, never the default).

    Mutation thinking: a regression back to default-true would echo true here and (on
    a project that DID have dangling entries) silently rewrite Configuration.mdo."""
    # PRECONDITION, not politeness: this test asserts the tree is untouched, and resync's job
    # is to write the MODEL out to disk. So "no change" only means "the tool wrote nothing" if
    # the model already matches the committed disk. A prior write-metadata test whose model
    # residue outlived its cleanup would be exported by this very call - a real export of a
    # stale model, reported here as a mysterious dirty tree far from its cause. Waiting for
    # 'ready' does not establish that; only the model reset does.
    reset_model()
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT})
    assert_ok(r, "resync_to_disk with all-default parameters")

    sc = _success_envelope(r, "default resync")
    if sc.get("cleanDanglingReferences") is not False:
        raise AssertionError(
            "the DEFAULT must be report-only (cleanDanglingReferences=false): %r"
            % sc.get("cleanDanglingReferences"))
    if sc.get("danglingRemovedCount") != 0:
        raise AssertionError(
            "report-only default must remove nothing: danglingRemovedCount=%r"
            % sc.get("danglingRemovedCount"))
    if sc.get("danglingRemoved"):
        raise AssertionError(
            "report-only default must list no removed entries: %r" % sc.get("danglingRemoved"))

    assert_no_diff("a default (report-only) resync must not change any tracked file")


@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_clean_dangling_true_is_echoed_and_safe_on_clean_fixture():
    """cleanDanglingReferences=true on the CLEAN fixture: the opt-in flag must be
    echoed back, but with danglingFound==0 there is nothing to remove, so
    danglingRemovedCount stays 0 and the tree stays clean (idempotent on a clean
    Configuration). Fabricating a real dangling reference headless is not possible via
    public tools (see module doc), so the actual removal outcome is pinned by the
    runRemovalWriteTask unit tests instead.

    Mutation thinking: a tool that ignored the flag would echo false; one that
    'removed' valid references on a clean project would report danglingRemovedCount>0
    and fail assert_no_diff."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT, "cleanDanglingReferences": True})
    assert_ok(r, "resync_to_disk cleanDanglingReferences=true")

    sc = _success_envelope(r, "opt-in dangling cleanup")
    if sc.get("cleanDanglingReferences") is not True:
        raise AssertionError(
            "envelope must echo cleanDanglingReferences=true: %r" % sc.get("cleanDanglingReferences"))
    _assert_clean_dangling_scan(sc, "opt-in cleanup on a clean fixture")

    assert_no_diff("an opt-in cleanup with nothing dangling must not change any tracked file")


@e2e_test(tool="resync_to_disk", kind="action")
def test_revalidate_flag_is_echoed():
    """The revalidate request flag must be echoed in the envelope so a caller can
    verify what actually ran: absent -> false, explicit false -> false. (revalidate=true
    runs a FULL clean build as a clean_project job; that is
    test_revalidate_with_zero_wait_hands_the_clean_job_over_after_the_export.)

    Mutation thinking: a tool that dropped the echo (or hardwired the flag) would
    return a missing/true value for a default call."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT})
    sc = _success_envelope(r, "default resync (revalidate echo)")
    if sc.get("revalidate") is not False:
        raise AssertionError(
            "a default call must echo revalidate=false: %r" % sc.get("revalidate"))

    r = call("resync_to_disk", {"projectName": PROJECT, "revalidate": False})
    sc = _success_envelope(r, "explicit revalidate=false echo")
    if sc.get("revalidate") is not False:
        raise AssertionError(
            "an explicit revalidate=false must be echoed back: %r" % sc.get("revalidate"))

    assert_no_diff("the echo probes must not change any tracked file")


# ──────────────────────────────────────────────────────────────────────────────
# REVALIDATION AS A clean_project JOB (#1080)
# ──────────────────────────────────────────────────────────────────────────────
_RUNNING = "# Background job: running"


def _follow_revalidation(job_id):
    """Poll get_job_status until the revalidation clean leaves running; returns the last status answer."""
    deadline = time.monotonic() + CALL_TIMEOUT
    while True:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
        assert_ok(status, "get_job_status of the revalidation clean %s" % job_id)
        if _RUNNING not in status.text:
            return status
        if time.monotonic() >= deadline:
            raise AssertionError("revalidation clean %s still running after %gs:\n%s"
                                 % (job_id, CALL_TIMEOUT, status.text))


@e2e_test(tool="resync_to_disk", kind="action")
def test_revalidate_with_zero_wait_hands_the_clean_job_over_after_the_export():
    """revalidate=true with waitSeconds 0 never waits for the clean. The answer is resync's own success
    envelope (the export is done) and, while the clean runs on, its clean_project jobId with
    revalidateStatus running and a warning that says the export stays; get_job_status drives that job to
    the clean's own success. A clean that already ended answers inline without a jobId."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT, "revalidate": True, "waitSeconds": 0})
    assert_ok(r, "resync_to_disk revalidate=true waitSeconds=0")
    sc = _success_envelope(r, "revalidate with zero wait")
    if sc.get("revalidate") is not True:
        raise AssertionError("revalidate=true must be echoed: %r" % sc.get("revalidate"))
    _assert_clean_dangling_scan(sc, "revalidate with zero wait")
    if "status" in sc:
        raise AssertionError("resync's envelope must not carry the clean's status: %r" % sc)
    job_id = sc.get("jobId")
    if job_id:
        if sc.get("revalidateStatus") != "running":
            raise AssertionError("a handed-over clean must read revalidateStatus running: %r" % sc)
        warning = str(sc.get("revalidateWarning") or "")
        for needle in (job_id, "get_job_status", "stays there"):
            if needle not in warning:
                raise AssertionError("revalidateWarning must name %r: %r" % (needle, warning))
        done = _follow_revalidation(job_id)
        if "# Background job: done" not in done.text or "clean_project" not in done.text:
            raise AssertionError("the revalidation job must end done as a clean_project job:\n" + done.text)
        if '"projectsCleaned":1' not in done.text.replace(" ", ""):
            raise AssertionError("the job's result is clean_project's own success envelope:\n" + done.text)
    else:
        for key in ("revalidateStatus", "revalidateWarning"):
            if key in sc:
                raise AssertionError("a clean that ended in time leaves no %s on the fixture: %r" % (key, sc))
    wait_for_named_projects_ready([PROJECT], ctx="after the resync revalidation")
    assert_no_diff("a revalidating resync of the in-sync fixture must not change any tracked file")


@e2e_test(tool="resync_to_disk", kind="action")
def test_out_of_range_wait_seconds_is_refused_before_anything_runs():
    """waitSeconds is validated before the project is resolved or anything exported (0..45, like every
    job-mode tool): the error names the parameter, the value and the range, and carries no jobId."""
    r = call("resync_to_disk", {"projectName": PROJECT, "revalidate": True, "waitSeconds": 46})
    e = assert_error(r, "out-of-range waitSeconds")
    assert_error_quality(e, names=["waitSeconds", "46"], suggests=["0 to 45"],
                         ctx="out-of-range waitSeconds names the parameter, the value and the range")
    if isinstance(r.structured, dict) and "jobId" in r.structured:
        raise AssertionError("a refused call starts no job: %r" % r.structured)
    assert_no_diff("a rejected call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# REPAIR PATH (the tool's reason to exist: restore a .mdo the model still has)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_repair_restores_a_deleted_mdo_from_the_model():
    """End-to-end desync repair: create a Catalog (model + .mdo on disk), delete its
    .mdo straight off the fixture path — the exact "registered in the model /
    Configuration.mdo but no file on disk" drift the tool exists to fix — then run a
    DEFAULT resync. The export side must detect the loss (missingBeforeCount>0, the
    FQN listed in missingBefore) and restore the file (stillMissingCount==0, the .mdo
    back on disk). objectsExported == missingBeforeCount pins the subset decision
    LIVE: only the missing objects were exported, not the whole configuration.

    kind=write-metadata: the orchestrator reverts the fixture and clean_projects the
    model afterwards, so the seeded catalog never leaks into the next test."""
    name = "E2EResyncRepair"
    fqn = "Catalog." + name
    settle_or_fail("this resync")

    r = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r, "seed: create %s" % fqn)
    mdo_abs = os.path.join(PROJECT_DIR, "src", "Catalogs", name, name + ".mdo")
    # The create's own .mdo export can lag a beat; the file must exist before we can
    # meaningfully delete it.
    if not _poll(lambda: os.path.isfile(mdo_abs)):
        raise AssertionError("setup failed: %s was never written by create_metadata" % mdo_abs)
    # Let the create's derived-data recompute settle so the resync sees a stable model.
    settle_or_fail("this seed's resync")

    os.remove(mdo_abs)
    if os.path.exists(mdo_abs):
        raise AssertionError("setup failed: could not delete %s" % mdo_abs)

    r = call("resync_to_disk", {"projectName": PROJECT})
    assert_ok(r, "resync repairs the deleted .mdo")
    sc = _success_envelope(r, "repair resync")

    missing_count = sc.get("missingBeforeCount")
    if not isinstance(missing_count, int) or missing_count < 1:
        raise AssertionError(
            "the deleted .mdo must be detected as the desync: missingBeforeCount=%r" % missing_count)
    missing = sc.get("missingBefore") or []
    if fqn not in missing:
        raise AssertionError(
            "missingBefore must name the lost object %r: %r" % (fqn, missing))
    if sc.get("stillMissingCount") != 0:
        raise AssertionError(
            "the repair must leave nothing missing: stillMissingCount=%r (stillMissing=%r)"
            % (sc.get("stillMissingCount"), sc.get("stillMissing")))
    # The subset decision, observed live: exactly the missing objects were exported.
    if sc.get("objectsExported") != missing_count:
        raise AssertionError(
            "default export must cover exactly the missing subset: objectsExported=%r != "
            "missingBeforeCount=%r" % (sc.get("objectsExported"), missing_count))

    # Ground truth on disk: the .mdo is back (the flush can lag a beat — poll, no blind sleep).
    if not _poll(lambda: os.path.isfile(mdo_abs)):
        raise AssertionError("the repaired .mdo never reappeared on disk: %s" % mdo_abs)


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="resync_to_disk", kind="action")
def test_missing_project_name_errors_clearly():
    """Missing required projectName -> the executeOnUiThread guard fires with
    "projectName is required". Must be a clean, named required-arg error, not a NPE."""
    r = call("resync_to_disk", {})
    e = assert_error(r, "missing projectName")
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="resync_to_disk", kind="action")
def test_empty_project_name_errors_clearly():
    """Boundary: projectName present but the EMPTY string -> same "projectName is
    required" guard. An empty name must NOT silently resolve to a default project."""
    r = call("resync_to_disk", {"projectName": ""})
    e = assert_error(r, "empty-string projectName")
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="empty projectName rejected by the required-arg guard")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="resync_to_disk", kind="action")
def test_nonexistent_project_errors_clearly():
    """Valid-shaped args, but the project does not exist -> resolveProjectAndConfig
    surfaces the shared ProjectContext.notFoundMessage(name): it echoes the bad value
    AND points at list_projects to discover a valid project."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("resync_to_disk", {"projectName": bad})
    e = assert_error(r, "non-existent project")
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("a rejected call must not touch the project tree")


@e2e_test(tool="resync_to_disk", kind="action")
def test_full_export_without_confirm_is_rejected():
    """fullExport=true WITHOUT overwriteDiskEdits must be rejected by the confirm guard:
    force-exporting every .mdo from the in-memory model would overwrite on-disk edits, so
    the destructive full re-export is gated behind an explicit overwriteDiskEdits=true (it
    mirrors the cleanDanglingReferences opt-in / delete_project confirm early-return). The
    guard fires BEFORE any BM read, so nothing is exported and the tree stays clean.

    Mutation thinking: a tool that dropped the guard would run the full export here and
    (on a project with on-disk edits) silently clobber them; the error must name
    overwriteDiskEdits so the caller knows how to confirm, and assert_no_diff pins that the
    rejected call wrote nothing."""
    settle_or_fail("this resync")
    r = call("resync_to_disk", {"projectName": PROJECT, "fullExport": True})
    e = assert_error(r, "fullExport=true without overwriteDiskEdits")
    assert_error_quality(e, names=["overwriteDiskEdits"], suggests=["overwriteDiskEdits"],
                         ctx="the fullExport guard names overwriteDiskEdits and tells the caller to confirm")
    # The guard early-returns before the export, so a rejected fullExport must write nothing.
    assert_no_diff("a fullExport rejected by the confirm guard must not touch the project tree")


# ──────────────────────────────────────────────────────────────────────────────
# SCOPED RE-SAVE (objects)
# ──────────────────────────────────────────────────────────────────────────────
FORM_FILE = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
# The fixture catalog's item form, addressed with Russian type and form tokens.
FORM_RU = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u0424\u043e\u0440\u043c\u0430.ItemForm"


def _seed_unknown_alignment():
    """Replace the extended tooltip's horizontalAlign with a literal EDT does not know, then
    reload the project: EDT loads the default in its place."""
    xml = read_disk(FORM_FILE)
    at = xml.index("<name>Decoration1ExtendedTooltip</name>")
    good = "<horizontalAlign>Left</horizontalAlign>"
    pos = xml.index(good, at)
    if pos > xml.index("</extendedTooltip>", at):
        raise AssertionError("setup failed: the tooltip carries no alignment of its own")
    with open(os.path.join(PROJECT_DIR, FORM_FILE), "w", encoding="utf-8", newline="") as f:
        f.write(xml[:pos] + "<horizontalAlign>Leftmost</horizontalAlign>" + xml[pos + len(good):])
    assert_ok(clean_call({"projectName": PROJECT}), "reload the form from disk")
    wait_for_project_ready()


@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_resave_of_a_form_drops_a_value_edt_could_not_load():
    """objects=[<form>] rewrites the form's Form.form from the model as it stands. The seeded
    'Leftmost' never reached the model, so the re-save drops it - the loss the description
    warns about - while the rest of the form survives. The Russian address resolves to the
    same form, and the result reports the content-form file as written.

    Mutation thinking: a re-save that exported the catalog's .mdo instead of the content form
    would leave Form.form untouched ('Leftmost' still there, state not 'written'); a resolver
    that read 'Форма' as a member token would refuse the address."""
    settle_or_fail("this re-save")
    _seed_unknown_alignment()
    if "Leftmost" not in read_disk(FORM_FILE):
        raise AssertionError("setup failed: the seeded literal is not on disk")

    r = call("resync_to_disk", {"projectName": PROJECT, "objects": [FORM_RU], "overwriteDiskEdits": True})
    assert_ok(r, "re-save the form by its Russian address")
    sc = _success_envelope(r, "form re-save")
    rows = sc.get("resaved") or []
    if len(rows) != 1:
        raise AssertionError("exactly the requested form must be re-saved: %r" % rows)
    row = rows[0]
    if row.get("object") != FORM_RU or row.get("file") != FORM_FILE:
        raise AssertionError("the row must echo the request and name the form's own file: %r" % row)
    if row.get("state") != "written":
        raise AssertionError("the form's file must be reported rewritten: %r" % row)
    if sc.get("objectsExported") != 1:
        raise AssertionError("one form, one export: objectsExported=%r" % sc.get("objectsExported"))

    text = read_disk(FORM_FILE)
    if "Leftmost" in text:
        raise AssertionError("the re-save must write the model, which never held 'Leftmost'")
    for kept in ("<name>Decoration1ExtendedTooltip</name>", "<name>Description</name>",
                 "<windowOpeningMode>LockOwner</windowOpeningMode>"):
        if kept not in text:
            raise AssertionError("the re-save must keep what the model holds; %s is gone" % kept)


# The fixture catalog's item form and a field of it, as test_get_project_errors seeds them.
_MARKER_FORM = "Catalog.Catalog.Form.ItemForm"
_GHOST_HANDLER = "E2eResyncGhostHandlerXyz"
_HANDLER_CHECK = "form-legacy-check-event-handler"


def _seed_ghost_handler_and_wait():
    """Bind an OnChange handler to a procedure the form's module lacks and wait for EDT's marker."""
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "%s.Field.Code.Handler.OnChange" % _MARKER_FORM,
        "properties": [{"name": "procedure", "value": _GHOST_HANDLER}],
    }), "bind a handler to a missing procedure")
    wait_for_project_ready()
    call("revalidate_objects", {"projectName": PROJECT, "objects": [_MARKER_FORM]})
    if not poll_project_error_check(_MARKER_FORM, _HANDLER_CHECK, timeout=120):
        # The seed is deterministic (a handler bound to a missing procedure): no marker is a failure of EDT or
        # of the seed, not a reason to skip.
        raise AssertionError("check %s raised no marker on %s within 120s after a deterministic seed"
                             % (_HANDLER_CHECK, _MARKER_FORM))


def _resave_until_complete(objects, ctx):
    """Re-save `objects` and return (structured, marker rows) of a COMPLETE marker report.

    Only validationPending (EDT did not finish validating within the budget) is retried and, when it keeps
    coming, skipped; every other incomplete reason (objectUnresolved, readFailed, checksDisabled,
    validationUnobservable) is a failure of the tool."""
    sc = None
    incomplete = True
    rows = []
    for _ in range(3):
        r = call("resync_to_disk", {"projectName": PROJECT, "objects": objects, "overwriteDiskEdits": True})
        assert_ok(r, "re-save %r" % (objects,))
        sc = _success_envelope(r, ctx)
        incomplete, rows = assert_marker_contract(sc, ctx)
        if not incomplete:
            return sc, rows
        reason = sc.get("markersIncompleteReason")
        if reason != "validationPending":
            raise AssertionError("%s: unexpected incomplete marker report (%r): %r" % (ctx, reason, sc))
        wait_for_project_ready()
    raise E2ESkip("EDT did not confirm the validation within the budget: %r" % sc.get("markersIncompleteReason"))


@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_resave_reports_the_markers_of_the_resaved_form():
    """objects=[<form>] answers with the form's EDT markers: the seeded handler without a
    procedure is reported on the content form, and the four marker members are well-formed.

    Mutation thinking: a tool that never opted in carries no marker members at all; one that
    answered markersIncomplete:false with an empty list while EDT holds the marker is a false
    clean and fails the row check."""
    settle_or_fail("this re-save")
    _seed_ghost_handler_and_wait()

    sc, rows = _resave_until_complete([_MARKER_FORM], "form re-save with markers")
    hits = [row for row in rows if row.get("checkId") == _HANDLER_CHECK]
    if not hits:
        raise AssertionError("FALSE CLEAN: markersIncomplete:false without the %s marker EDT holds: %r"
                             % (_HANDLER_CHECK, rows))
    if not all(str(row.get("object")).startswith(_MARKER_FORM) for row in rows):
        raise AssertionError("every row must belong to the re-saved form: %r" % rows)
    if sc.get("markerCount", 0) < 1:
        raise AssertionError("markerCount must count the reported marker: %r" % sc.get("markerCount"))


@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_resave_keeps_the_named_configuration_in_the_markers_slice():
    """Configuration named in objects is a target of the call, not the owner of a collection:
    the call re-saves both objects and answers with the marker members, INCLUDING the markers the
    Configuration itself owns.

    Mutation thinking: a marker resolution or read that drops Configuration leaves markers=[] (or only the
    catalog's rows) and fails the Configuration-row check below. The Configuration marker is not seeded by
    the test: no deterministic way to make EDT raise a root marker on this fixture is known (the fixture's
    root has none, and the only root check seen - the extension's adopted-properties matching - needs the
    extension project). When the project carries one independently (get_project_errors), it must appear;
    when it carries none, the test says so instead of passing on an empty comparison."""
    settle_or_fail("this re-save")
    sc, rows = _resave_until_complete(["Configuration", "Catalog.Catalog"], "configuration re-save")
    if sc.get("objectsExported") != 2:
        raise AssertionError("both named objects must be re-saved: %r" % sc.get("objectsExported"))
    stray = [row for row in rows if row.get("object") not in ("Configuration", "Catalog.Catalog")]
    if stray:
        raise AssertionError("rows may only name the re-saved objects: %r" % stray)
    owned = [row for row in project_error_rows("Configuration", loose=True) if row[2] == "Configuration"]
    if not owned:
        raise E2ESkip("the re-save's structure is verified, but no marker owned by Configuration exists on this "
                      "fixture and none can be seeded deterministically: the Configuration marker row is not "
                      "testable here")
    mine = [row for row in rows if row.get("object") == "Configuration"
            and row.get("checkId") in {o[0] for o in owned}]
    if not mine:
        raise AssertionError("the Configuration-owned marker %r (confirmed by get_project_errors) is missing "
                             "from the re-save's markers: %r" % (owned[:3], rows))


@e2e_test(tool="resync_to_disk", kind="action")
def test_resave_without_confirm_is_rejected():
    """objects re-writes files from the model, so it needs the same overwriteDiskEdits confirm as
    fullExport; the guard runs before any model read and writes nothing."""
    r = call("resync_to_disk", {"projectName": PROJECT, "objects": ["Catalog.Catalog.Form.ItemForm"]})
    e = assert_error(r, "objects without overwriteDiskEdits")
    assert_error_quality(e, names=["Catalog.Catalog.Form.ItemForm"], suggests=["overwriteDiskEdits"],
                         ctx="the re-save guard names the objects and the confirm flag")
    assert_no_diff("a re-save rejected by the confirm guard must not touch the project tree")


@e2e_test(tool="resync_to_disk", kind="action")
def test_resave_cannot_be_combined_with_full_export():
    """objects and fullExport are two answers to 'what to write'; a call naming both is refused
    instead of silently picking one."""
    r = call("resync_to_disk", {"projectName": PROJECT, "objects": ["Catalog.Catalog"],
                                "fullExport": True, "overwriteDiskEdits": True})
    e = assert_error(r, "objects with fullExport")
    assert_error_quality(e, names=["objects", "fullExport"], suggests=[],
                         ctx="the refusal names both parameters")
    assert_no_diff("a refused combination must not touch the project tree")


@e2e_test(tool="resync_to_disk", kind="action")
def test_resave_of_an_unknown_object_is_refused():
    """An FQN that names nothing is refused as a whole - nothing is re-saved - with the bad value
    and the tool that lists what exists."""
    bad = "Catalog.NoSuchCatalog_ZZZ_e2e"
    r = call("resync_to_disk", {"projectName": PROJECT, "objects": ["Catalog.Catalog", bad],
                                "overwriteDiskEdits": True})
    e = assert_error(r, "unknown object")
    assert_error_quality(e, names=[bad, "Nothing was re-saved"], suggests=["get_metadata_objects"],
                         ctx="the refusal names the unknown FQN and get_metadata_objects")
    assert_no_diff("a refused re-save must not touch the project tree, not even the known object")


@e2e_test(tool="resync_to_disk", kind="action")
def test_resave_of_a_member_points_at_its_owner():
    """An attribute lives inside its owner's .mdo; the refusal says which object to re-save."""
    member = "Catalog.Catalog.Attribute.Attribute"
    r = call("resync_to_disk", {"projectName": PROJECT, "objects": [member], "overwriteDiskEdits": True})
    e = assert_error(r, "member FQN")
    assert_error_quality(e, names=[member], suggests=["re-save the owner 'Catalog.Catalog'"],
                         ctx="the refusal points at the owner")
    assert_no_diff("a refused re-save must not touch the project tree")


# ──────────────────────────────────────────────────────────────────────────────
# ORPHANED ROLE RIGHTS (issue #462)
# ──────────────────────────────────────────────────────────────────────────────
def _rights_path(role):
    return os.path.join(PROJECT_DIR, "src", "Roles", role, "Rights.rights")


def _read(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except OSError:
        return ""


def _orphan_entries(sc, role_fqn):
    return [e for e in (sc.get("orphanRoleRights") or []) if e.get("role") == role_fqn]


@e2e_test(tool="resync_to_disk", kind="write-metadata")
def test_orphaned_role_rights_are_reported_then_removed_on_request():
    """An object deleted OUTSIDE EDT (a git merge, a file removed on disk) leaves its block in
    the role's Rights.rights; on load EDT keeps it as an unresolved proxy, and EDT's own rights
    tasks then fail on the role. resync_to_disk must REPORT it by default (verdict absent, the
    real address, the RLS flag) without touching the file, the reader must name it instead of
    printing its EClass, a rights edit on the role must be refused up front, and only
    cleanOrphanRoleRights=true may remove it - leaving the live entry alone.

    Mutation thinking: a sweep that judged by resolution alone would also flag the live entry;
    one that removed in report mode would change the file on the first call; one that ignored
    the verdict would remove the stale-but-present entry too (not seeded here - unit-covered)."""
    gone, keep, role = "E2EOrphanGone", "E2EOrphanKeep", "E2EOrphanRole"
    role_fqn = "Role." + role
    settle_or_fail("this orphan sweep")
    for fqn in ("Catalog." + gone, "Catalog." + keep, role_fqn):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": role_fqn, "rights": [
        {"object": "Catalog." + gone, "right": "Read"},
        {"object": "Catalog." + gone, "right": "Update", "rls": "WHERE TRUE"},
        {"object": "Catalog." + keep, "right": "Read"},
    ]})
    assert_ok(r, "seed the role's rights")
    rights = _rights_path(role)
    if not _poll(lambda: gone in _read(rights) and keep in _read(rights), timeout=30):
        raise AssertionError("setup failed: Rights.rights never carried both catalogs: %r" % _read(rights))
    settle_or_fail("the seed")

    # Delete the catalog the way a merge would: its files and its Configuration.mdo line, then
    # re-read the project from disk.
    shutil.rmtree(os.path.join(PROJECT_DIR, "src", "Catalogs", gone))
    cfg = os.path.join(PROJECT_DIR, "src", "Configuration", "Configuration.mdo")
    text = _read(cfg)
    line = "<catalogs>Catalog.%s</catalogs>" % gone
    if line not in text:
        raise AssertionError("setup failed: Configuration.mdo does not register %s" % gone)
    with open(cfg, "w", encoding="utf-8", newline="") as f:
        f.write("".join(l for l in text.splitlines(True) if line not in l))
    assert_ok(clean_call({"projectName": PROJECT}), "re-read the project from disk")
    settle_or_fail("the re-read")

    # 1. Report only: found, addressed, and the file untouched.
    r = call("resync_to_disk", {"projectName": PROJECT})
    assert_ok(r, "report the orphan")
    sc = _success_envelope(r, "orphan report")
    entries = _orphan_entries(sc, role_fqn)
    if len(entries) != 1:
        raise AssertionError("exactly the deleted catalog's entry must be reported: %r" % entries)
    e = entries[0]
    if (e.get("target"), e.get("verdict"), e.get("hasRls")) != ("Catalog." + gone, "absent", True):
        raise AssertionError("the entry must name its target, be judged absent and carry its RLS: %r" % e)
    if sc.get("orphanRoleRightsFound") != 1 or sc.get("orphanRoleRightsRemovedCount") != 0:
        raise AssertionError("report mode must count 1 and remove 0: %r" % sc)
    if sc.get("orphanRlsFieldsFound") != len(sc.get("orphanRlsFields") or []):
        raise AssertionError("the RLS field total must match the (uncapped here) list: %r" % sc)
    if gone not in _read(rights):
        raise AssertionError("a report-only run must not rewrite Rights.rights")

    # 2. The reader names the address, not the EClass.
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [role_fqn]})
    assert_ok(r, "read the role")
    if ("Catalog.%s (unresolved)" % gone) not in (r.text or ""):
        raise AssertionError("the matrix must name the unresolved target: %s" % (r.text or "")[:800])

    # 3. A rights edit is refused before anything is written, and says how to get out.
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": role_fqn,
                                 "rights": [{"object": "Catalog." + keep, "right": "Update"}]})
    err = assert_error(r, "rights edit on a role holding an orphan")
    assert_error_quality(err, names=["Catalog." + gone], suggests=["cleanOrphanRoleRights"],
                         ctx="the refusal names the orphan and the sweep")

    # 4. Removal on request: only the absent entry goes.
    r = call("resync_to_disk", {"projectName": PROJECT, "cleanOrphanRoleRights": True})
    assert_ok(r, "remove the orphan")
    sc = _success_envelope(r, "orphan removal")
    if sc.get("orphanRoleRightsRemovedCount") != 1 or sc.get("cleanOrphanRoleRights") is not True:
        raise AssertionError("the removal must report exactly one entry removed: %r" % sc)
    if not _poll(lambda: gone not in _read(rights), timeout=30):
        raise AssertionError("Rights.rights still names the deleted catalog: %r" % _read(rights))
    if keep not in _read(rights):
        raise AssertionError("the live entry must survive the sweep: %r" % _read(rights))

    # 5. Idempotent, and the role is editable again.
    sc = _success_envelope(call("resync_to_disk", {"projectName": PROJECT}), "second report")
    if _orphan_entries(sc, role_fqn):
        raise AssertionError("nothing may be left to report: %r" % sc.get("orphanRoleRights"))
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": role_fqn,
                                       "rights": [{"object": "Catalog." + keep, "right": "Update"}]}),
              "the role takes a rights edit once the orphan is gone")
