"""
e2e tests for apply_quick_fix.

Applies EDT's official quick-fix to one validation marker, addressed by the SAME
locator get_project_errors prints (Check code + optional fqn / moduleType + Line) — EDT
markers carry no stable per-marker id. JSON-response tool: success lands in
Result.structured, errors in structured.error.

The happy path is DISCOVERY-based: it scans the extension project's detailed problems
for a row with a registered fix (the doc-comment checks reliably
expose fixes), reads that row's Check code / fqn / moduleType / Line, and applies it; a
locator that still matches several markers (or a multi-variant fix) is disambiguated with
index / variant. It then RE-SCANS get_project_errors and requires the marker COUNT for
that locator to have dropped - proving the fix actually changed something, not just
trusting the tool's self-reported success=true (a stub that always returned success
without doing anything would otherwise still pass). It then cleans up after itself
(revert + clean_project) so the run's tree stays clean. If the live fixture exposes no
auto-fixable marker the happy test SKIPS - a known, accepted tradeoff of discovery-based
scanning (there is no fixture-independent way to GUARANTEE a fixable marker without
seeding one, which this suite does not do here).

The table parsing itself is NOT discovery-dependent: it goes through the shared
escape-aware harness.split_markdown_row, whose contract is pinned deterministically by
test_markdown_table.py - so a parser regression fails there even when this test skips.

Negative matrix (real error paths from ApplyQuickFixTool):
  - unknown checkId           -> "No marker matches check '<id>' ... run get_project_errors"
  - missing required checkId  -> requireArguments rejects it, naming the parameter
"""

import re

from harness import (
    call, assert_ok, assert_error, assert_error_quality, e2e_test, assert_object_fix_execution, is_module_problem_row,
    PROJECT, TESTS_PROJECT, E2ESkip, restore_extension_fixture, wait_for_project_ready,
    problem_table_rows, seed_quick_fix_marker, read_disk, assert_contains, follow_pending, outcome_unknown,
)

_INDEX_RANGE_RE = re.compile(r"index=<1\.\.(\d+)>")
_VARIANT_RANGE_RE = re.compile(r"variant=<1\.\.(\d+)>")
# Either ambiguity prompt: the tool is asking for a selector, not reporting a failure.
_AMBIGUITY_RE = re.compile(r"(?:index|variant)=<1\.\.\d+>")

# The per-marker refusal reasons ApplyQuickFixTool documents (see noFixAvailableError,
# the interactiveBundle guard, and the getSelectedFixVariant==null guard in
# ApplyQuickFixTool.java) - the only refusals that mean "this candidate genuinely has no
# headless fix", as opposed to a service/environment failure that happens to also produce an
# error message.
_ACCEPTABLE_REFUSAL_MARKERS = (
    "No quick-fix is available",
    "INTERACTIVE IDE action",
    "did not accept the selected variant",
    # The tool refuses rather than index an ambiguity it cannot order: object-level markers whose
    # target did not resolve. Transient (the model was busy) and self-describing - a documented
    # per-call refusal, not the broken-engine case this classifier exists to catch.
    "could not be resolved right now",
)


def _is_acceptable_refusal(error_text):
    """True when `error_text` names one of ApplyQuickFixTool's documented per-marker refusal
    reasons. A bare message-length check would also accept a universally broken tool (a
    service-unavailable or internal error is just as "long"), which defeats the point of a
    mandatory invariant."""
    return any(marker in error_text for marker in _ACCEPTABLE_REFUSAL_MARKERS)


def _module_location(data):
    if data.get("outsideMetadata") is True:
        assert data.get("file"), data
        module = f"{data['file']} (outsideMetadata)"
    else:
        assert data.get("fqn") and data.get("moduleType"), data
        module = f"{data['fqn']} {data['moduleType']}"
    return f"{module}:{data['line']}" if "line" in data else module


def _unverified(result):
    """Stop trying variants after EDT ran a fix whose effects cannot be verified."""
    message = result.error_text()
    if not result.is_error or not message.startswith("Cannot verify the effect of quick-fix '"):
        return False
    data = result.structured
    assert isinstance(data, dict) and data.get("success") is False and data.get("checkId"), data or message
    assert "verified" not in data and "appliedVariant" not in data and "writtenProjects" not in data, data
    prefix = f"Cannot verify the effect of quick-fix '{data['checkId']}' at {_module_location(data)}. "
    dirty = "The editor has unsaved changes. Inspect the buffer and read_module_source."
    reasons = ("No saved edit was observed in this module. Check read_module_source, open editors and the project diff.",
               dirty, "Saved text changed. " + dirty)
    suffix = " Other files or metadata may have changed. Review get_project_errors before retrying."
    assert any(message.startswith(prefix + reason + suffix) for reason in reasons), message
    assert (outcome_unknown(result) and "mutationCommitted" not in data) or (
        data.get("mutationCommitted") is True and "mutationOutcomeUnknown" not in data), data
    assert "exportState" not in data, data
    return True


def _attempt(args):
    """The ONE place these tests call apply_quick_fix while resolving ambiguity.

    Raises immediately on an error that is neither an ambiguity prompt nor a documented
    per-marker refusal. That is a STRUCTURAL guarantee, not a per-caller check: the loops
    below try several candidates and keep only the last outcome, so any "remember the error
    and return it" scheme silently drops a service/internal failure the moment a later,
    more benign candidate overwrites it. Raising at the single choke point every attempt
    passes through makes that impossible to reintroduce - a broken engine fails the run
    from wherever it first appears, instead of being masked by the next candidate's
    ordinary "no fix available".

    NOT used by the negative-matrix tests below: those assert on exactly the errors this
    function rejects, so they call `call()` directly.
    """
    r = call("apply_quick_fix", args)
    if r.is_error and not _unverified(r):
        err = r.error_text() or ""
        if not (_AMBIGUITY_RE.search(err) or _is_acceptable_refusal(err)):
            raise AssertionError(
                "apply_quick_fix returned an unexpected error for %r - neither an "
                "ambiguity prompt (index=/variant=) nor one of its documented refusals "
                "(no fix available / interactive-only / selection refused). A service or "
                "internal failure must fail this test, not read as 'this marker simply "
                "has no fix': %r" % (args, err))
    return r


def _resolve_variant_ambiguity(args, r):
    """Given a Result `r` that reported a 'variant=<1..N>' ambiguity for `args` (the SAME
    marker's fix has several registered variants), tries every variant 1..N in order and
    returns the first applied Result, or the last documented refusal if none applied - a
    later variant can be the real automated edit while an earlier one is merely interactive,
    or refused for an unrelated reason, so stopping at the first refusal can silently skip
    the variant that actually works. An unexpected error from ANY variant raises (_attempt)."""
    m = _VARIANT_RANGE_RE.search(r.error_text() or "")
    variant_count = int(m.group(1)) if m else 1
    last = r
    for variant in range(1, variant_count + 1):
        last = _attempt(dict(args, variant=variant))
        if not last.is_error or _unverified(last):
            return last
    return last


def _apply_resolving_ambiguity(args):
    """Applies a quick-fix for `args`'s locator, resolving whatever ambiguity the tool
    reports instead of committing to the first option offered.

    Both 'index=<1..N>' (several MARKERS share the same locator) and 'variant=<1..N>' (the
    same marker's fix has several registered variants) ambiguities are exhausted in order,
    stopping at the first attempt that is NOT refused. Quick-fix applicability is decided per
    marker (EDT's `prepareFix`/`getApplicableFixVariants` take the specific marker instance,
    not just the check id) - so committing to index=1 the way this used to work could
    silently skip a sibling marker of the SAME check that actually has a headless fix while
    index=1 does not.

    Returns the LAST Result obtained: applied, or the final documented refusal once every
    advertised index/variant has been tried. An unexpected error from ANY of them raises
    rather than being overwritten by a later candidate - see _attempt.
    """
    r = _attempt(args)
    if _unverified(r):
        return r
    if r.is_error and "variant=" in (r.error_text() or ""):
        return _resolve_variant_ambiguity(args, r)
    if not (r.is_error and "index=" in (r.error_text() or "")):
        return r

    m = _INDEX_RANGE_RE.search(r.error_text() or "")
    index_count = int(m.group(1)) if m else 1
    last = r
    for index in range(1, index_count + 1):
        last = _attempt(dict(args, index=index))
        if not last.is_error or _unverified(last):
            return last
        if "variant=" in (last.error_text() or ""):
            last = _resolve_variant_ambiguity(dict(args, index=index), last)
            if not last.is_error or _unverified(last):
                return last
    return last


_DETAILED_SCAN_LIMIT = 1000  # Pagination.clampLimit's own cap - the highest get_project_errors accepts.


def _scan_detailed_rows(project):
    """Yields each detailed-table row of get_project_errors(project) as a dict:
    desc, loc, module (the (fqn, moduleType) pair), line, checkId, fix, hasDocs.

    Requests the tool's maximum limit rather than relying on its smaller default: a
    truncated scan would silently read as "no fixable marker beyond the cut exists", and a
    truncated before/after count comparison would misreport a real fix as having "done
    nothing" once the fixed marker's surviving siblings sit beyond the cut. Raises E2ESkip
    when the response names a next page - the marker set is then incomplete and neither
    discovery nor a count comparison can draw a reliable conclusion from it.

    Rows are split with the shared escape-aware parser (harness.split_markdown_row): a
    literal '|' inside a cell is escaped as '\\|' by production, and a naive split would
    cut such a row into extra cells, so the header-width filter would silently DROP a real,
    fixable marker. The parser's own contract is pinned by test_markdown_table.py.
    """
    r = call("get_project_errors",
             {"projectName": project, "responseFormat": "detailed", "limit": _DETAILED_SCAN_LIMIT})
    assert_ok(r, "get_project_errors detailed scan")
    text = r.text or ""
    if "next page: offset=" in text:
        raise E2ESkip(
            "get_project_errors hit its %d-row limit scanning %s - the marker set is "
            "incomplete, so a fixable-marker scan/count here would be unreliable"
            % (_DETAILED_SCAN_LIMIT, project))
    for row in problem_table_rows(text):
        yield {"desc": row["Description"], "loc": row["Location"], "module": (row["fqn"], row["moduleType"]),
               "line": row["Line"], "checkId": row["Check code"].strip("`"), "fix": row["Fix registered"],
               "hasDocs": row["Has docs"], "isModule": is_module_problem_row(row)}


def _find_fixable(project):
    """Scan a project's DETAILED problems for rows with registered fixes (including interactive refusals).
    Returns the check, position and kind of each candidate."""
    return [{"checkId": row["checkId"], "module": row["module"], "line": row["line"], "isModule": row["isModule"]}
            for row in _scan_detailed_rows(project) if row["fix"] in ("yes", "interactive")]


def _locator(candidate):
    """apply_quick_fix arguments for a discovered row: its module pair (a module outside metadata has none)."""
    args = {"projectName": TESTS_PROJECT, "checkId": candidate["checkId"]}
    fqn, module_type = candidate["module"]
    if fqn and module_type and module_type != "outsideMetadata":
        args.update(fqn=fqn, moduleType=module_type)
    if candidate["line"]:
        args["line"] = int(candidate["line"])
    return args


def _assert_success_shape(result, candidate):
    if not candidate["isModule"]:
        assert_object_fix_execution(result, candidate["checkId"])
        return
    data = result.structured
    assert isinstance(data, dict) and data.get("success") is True and data.get("verified") is True, data
    assert data.get("checkId") == candidate["checkId"] and data.get("appliedVariant"), data
    assert data.get("message") == f"Applied quick-fix '{data['appliedVariant']}' at {_module_location(data)}", data
    assert "object" not in data, data


def _count_markers(project, check_id, module):
    """How many markers get_project_errors(project) reports for this exact
    (checkId, module) pair.

    A COUNT, not a boolean: the locator can legitimately match SEVERAL markers (that is
    exactly the collision this tool disambiguates with `index`), so "is any still there?"
    is the wrong question after fixing ONE of them - a surviving sibling would read as
    "the fix did nothing". Comparing the count before/after proves one marker went away
    while tolerating its siblings. The line is deliberately not part of the key: a fix can
    shift the lines below it (e.g. inserting a doc-comment stub), so pinning the old line
    number would be fragile in the other direction.
    """
    return sum(1 for row in _scan_detailed_rows(project)
               if row["checkId"] == check_id and row["module"] == module)


# ──────────────────────────────────────────────────────────────────────────────
# THE CORE INVARIANT (mandatory - never skips while any fixable marker exists)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="apply_quick_fix", kind="write-metadata")
def test_never_reports_success_without_actually_changing_anything():
    """Check verified module edits and unverified object executions independently.
    A module without a saved edit must never answer "Applied quick-fix ...".

    This is the invariant a stub cannot fake, and it is deliberately NOT tied to any
    particular fix working: a registered fix is not always an automated edit. EDT's
    doc-comment checks, for example, register OpenBslDocCommentViewFix (in
    com.e1c.v8codestyle.bsl.ui) - it OPENS the doc-comment view for a human and edits
    nothing, so headlessly it legitimately cannot apply. The tool must refuse those with a
    clear reason instead of reporting a success it did not achieve.

    Refusals must explain the failure. A successful answer must distinguish a saved
    edit from an object execution. For both, recheck the marker after validation.

    Mandatory, not skippable: it asserts over whatever fixable markers the fixture has, and
    only an EMPTY fixable set (nothing to assert about) skips.

    EVERY advertised candidate is checked, including the ones after one genuinely applies.
    Stopping at the first success would hide exactly the regression this test exists for -
    a LATER fix reporting success while changing nothing - behind whichever earlier
    candidate happens to work. A candidate that really applied mutates the extension, so the
    fixture is restored before moving on and each candidate is measured from the same
    baseline. That restore only happens on the rare success path: when every candidate is
    refused (the fixture's doc-comment fixes are all interactive today) the loop costs
    nothing extra.
    """
    candidates = _find_fixable(TESTS_PROJECT)
    if not candidates:
        raise E2ESkip("the fixture advertises no 'Fix registered' marker at all - nothing to assert")
    try:
        for position, c in enumerate(candidates):
            before = _count_markers(TESTS_PROJECT, c["checkId"], c["module"])
            r = _apply_resolving_ambiguity(_locator(c))

            if _unverified(r):
                if position < len(candidates) - 1:
                    restore_extension_fixture("unverified quick fix")
                continue
            if r.is_error:
                # Acceptable outcome 1: refused for one of the tool's documented per-marker
                # reasons (no fix available, interactive-only, or the engine silently refusing
                # the selection). A bare message-length check would also accept a service/
                # environment failure (e.g. "Quick-fix services are not available") - which is
                # exactly the universally-broken-tool case this invariant exists to catch.
                err = r.error_text() or ""
                if not _is_acceptable_refusal(err):
                    raise AssertionError(
                        "a refused quick-fix must be one of the documented reasons (no fix "
                        "available, interactive-only, or selection refused), got an unexpected "
                        "error for %s in %s: %r" % (c["checkId"], c["module"], err))
                continue

            _assert_success_shape(r, c)
            # Independently confirm the effect after revalidation for either success shape.
            # #408: this is the ONE tool that cannot say where it wrote - EDT's fix extension
            # point reports nothing about what the variant touched - so it must publish NO write
            # scope at all. An empty list here would be a claim ("I wrote nowhere") the tool is
            # in no position to make.
            # SCOPE OF THIS ASSERTION, stated so it is not read as more: it pins that the member
            # never appears, which an UNDECLARED scope would also satisfy - so it does not
            # distinguish "declared undeterminable" from "declared nothing at all". The
            # classification itself is pinned in ApplyQuickFixToolTest; the wiring between it and
            # the barrier is not observable from outside, because the two differ only in what is
            # WAITED for.
            structured = r.structured if isinstance(r.structured, dict) else {}
            if "writtenProjects" in structured:
                raise AssertionError(
                    "apply_quick_fix cannot know what the fix touched, so it must publish no "
                    "write scope at all; got %r" % (structured.get("writtenProjects"),))
            wait_for_project_ready()
            after = _count_markers(TESTS_PROJECT, c["checkId"], c["module"])
            if after >= before:
                raise AssertionError(
                    "apply_quick_fix reported SUCCESS for '%s' in %s but the marker count did "
                    "not drop (before=%d, after=%d) - a success that changed nothing is exactly "
                    "the false report this tool must never produce"
                    % (c["checkId"], c["module"], before, after))
            # This candidate really applied, so the extension now differs from the committed
            # fixture. Put it back before judging the next one: the remaining candidates were
            # discovered against the baseline, and their before/after counts have to be measured
            # against that same baseline to mean anything. Skipped for the LAST candidate - the
            # `finally` below restores anyway, and this teardown is expensive (clean_project plus
            # two ready-waits), so running it twice back to back is pure cost.
            if position < len(candidates) - 1:
                restore_extension_fixture("applying a quick fix")
    finally:
        restore_extension_fixture("applying a quick fix")


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH (an automated fix that really edits; skips when the fixture has none)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="apply_quick_fix", kind="write-metadata")
def test_apply_a_discovered_fixable_marker():
    """Discover a fixable marker (Fix registered=yes), apply its quick-fix, and confirm the
    marker ACTUALLY disappeared from a fresh get_project_errors scan - not just that the
    tool's own response claimed success. Locator collisions (several markers / fix variants)
    are resolved with index / variant. Self-cleans the extension fixture afterwards.

    Tries every DISCOVERED candidate in turn, not just the first: an earlier candidate being
    refused (typically INTERACTIVE, UI-only) says nothing about a later one - the fixture
    could expose several fixable checks and only some of them have a real automated edit.
    Skips only once EVERY candidate has been tried and none produced an automated fix - the
    no-false-success invariant for a refused candidate is covered, mandatorily, by the test
    above, so this test does not re-validate refusal quality here.
    """
    candidates = _find_fixable(TESTS_PROJECT)
    if not candidates:
        raise E2ESkip("no auto-fixable marker in the extension fixture (env-dependent)")
    try:
        refusals = []
        for c in candidates:
            # Baseline for the effect assertion below, captured BEFORE the mutation.
            before = _count_markers(TESTS_PROJECT, c["checkId"], c["module"])
            r = _apply_resolving_ambiguity(_locator(c))

            if _unverified(r):
                restore_extension_fixture("unverified quick fix")
                refusals.append(r.error_text())
                continue
            if r.is_error:
                # No headless path for THIS candidate (typically INTERACTIVE) - move on to
                # the next discovered candidate rather than giving up on the whole test.
                refusals.append("%s in %s: %s" % (c["checkId"], c["module"],
                                                    (r.error_text() or "")[:120]))
                continue

            _assert_success_shape(r, c)
            assert r.structured is not None, "apply_quick_fix must return structured content"
            if not r.structured.get("success"):
                raise AssertionError("apply_quick_fix structured.success must be true: %r" % r.structured)
            if not r.structured.get("appliedVariant"):
                raise AssertionError("apply_quick_fix must name the applied fix variant: %r" % r.structured)
            if "modulePath" in r.structured or "location" in r.structured:
                raise AssertionError("the fixed marker's module is answered as fqn + moduleType: %r" % r.structured)

            # Anti-cheat: a self-reported success alone does not prove the fix did anything (a
            # stub that always returns success=true without touching the source would pass
            # everything above). Re-scan after the model revalidates and require the marker
            # COUNT for this locator to have DROPPED.
            #
            # Deliberately a count comparison, not "no marker with this locator survives":
            # the locator can match several markers (the very collision resolved with
            # `index` above), and this call fixed exactly ONE of them - demanding the whole
            # locator be clean would fail the test even though the tool worked correctly.
            wait_for_project_ready()
            after = _count_markers(TESTS_PROJECT, c["checkId"], c["module"])
            if after >= before:
                raise AssertionError(
                    "applying the quick-fix for '%s' in %s must REMOVE a marker, but the count "
                    "did not drop (before=%d, after=%d) - success:true alone does not prove the "
                    "fix changed anything" % (c["checkId"], c["module"], before, after))
            return  # a genuinely applied fix proves the whole path; stop mutating the fixture

        raise E2ESkip(
            "none of the %d discovered 'Fix registered' candidate(s) has a headless "
            "(automated) path - every one was refused: %s"
            % (len(candidates), "; ".join(refusals)[:400]))
    finally:
        # The fix mutated the extension (model + disk); the per-test reset only covers the
        # BASE, so revert + re-sync the extension here to keep the whole tree clean.
        restore_extension_fixture("applying a quick fix")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="apply_quick_fix", kind="write")
def test_unknown_check_is_rejected():
    """A checkId that matches no marker must error, naming the bad value and pointing the
    caller back at get_project_errors."""
    bad = "no_such_check_id_e2e_xyz"
    r = call("apply_quick_fix", {"projectName": PROJECT, "checkId": bad})
    err = assert_error(r, "unknown checkId")
    assert_error_quality(
        err,
        names=[bad],
        suggests=["get_project_errors"],
        ctx="unknown checkId names the bad value and points at get_project_errors",
    )


@e2e_test(tool="apply_quick_fix", kind="write")
def test_missing_check_id_is_rejected():
    """checkId is required: omitting it must be rejected with a message naming the missing
    parameter (not a generic failure or a silent no-op)."""
    r = call("apply_quick_fix", {"projectName": PROJECT})
    err = assert_error(r, "missing required checkId")
    assert_error_quality(
        err,
        names=["checkId"],
        ctx="missing checkId is rejected naming the parameter",
    )


@e2e_test(tool="apply_quick_fix", kind="write")
def test_nonexistent_project_is_rejected():
    """A non-existent projectName must error and name the bad value."""
    bad = "NoSuchProject_e2e_qfix"
    r = call("apply_quick_fix", {"projectName": bad, "checkId": "anything"})
    err = assert_error(r, "non-existent projectName")
    assert_error_quality(
        err,
        names=[bad],
        ctx="non-existent project names the bad value",
    )


@e2e_test(tool="apply_quick_fix", kind="write")
def test_the_old_module_path_parameter_is_refused():
    """modulePath is gone: a mutating call naming it is refused before anything runs."""
    r = call("apply_quick_fix", {"projectName": PROJECT, "checkId": "anything",
                                 "modulePath": "CommonModules/Calc/Module.bsl"})
    err = assert_error(r, "the retired modulePath parameter")
    assert_error_quality(err, names=["modulePath"], suggests=["fqn"], ctx="old modulePath is an unknown argument")


@e2e_test(tool="apply_quick_fix", kind="write")
def test_an_unknown_module_owner_is_refused():
    """The module locator is resolved against the model: an owner that does not exist is refused by name."""
    bad = "CommonModule.NoSuchModule_e2e_qfix"
    r = call("apply_quick_fix", {"projectName": PROJECT, "checkId": "anything", "fqn": bad})
    err = assert_error(r, "unknown module owner")
    assert_error_quality(err, names=[bad], suggests=["get_metadata_objects"], ctx="unknown fqn names the owner")


@e2e_test(tool="apply_quick_fix", kind="write-metadata")
def test_remove_export_requires_a_saved_edit_in_commands_and_forms():
    check = "export-method-in-command-form-module"
    command = "CommonCommand.E2EFix"
    assert_ok(follow_pending(call("create_metadata", {"projectName": PROJECT, "fqn": command})), "create command")
    assert_contains(read_disk("src/CommonCommands/E2EFix/E2EFix.mdo"), "<name>E2EFix</name>", "command on disk")
    for fqn, kind, path in ((command, "CommandModule", "src/CommonCommands/E2EFix/CommandModule.bsl"),
                            ("CommonForm.Form", "Module", "src/CommonForms/Form/Module.bsl")):
        row = seed_quick_fix_marker(fqn, kind, "Procedure Extra() Export\nEndProcedure\n", check, 1)
        assert row["Fix registered"] == "yes", row
        before = read_disk(path)
        assert "Procedure Extra() Export" in before, before
        result = call("apply_quick_fix", dict(projectName=PROJECT, checkId=check, fqn=fqn, moduleType=kind, line=1))
        after = read_disk(path)
        location = f"{fqn} {kind}:1"
        data = result.structured
        if before == after:
            message = assert_error(result, "no saved edit")
            assert_error_quality(message, names=[check, location], suggests=["read_module_source"])
            assert _unverified(result), message
            assert outcome_unknown(result), data
            prefix = f"Cannot verify the effect of quick-fix '{check}' at {location}. "
            assert message.startswith((prefix + "No saved edit was observed in this module.",
                                       prefix + "The editor has unsaved changes.")), message
        else:
            assert "Procedure Extra()" in after and "Export" not in after, after
            if _unverified(result):
                assert data.get("mutationCommitted") is True, data
                assert_contains(result.error_text(), f"at {location}. Saved text changed. The editor has unsaved changes.")
            else:
                assert_ok(result, "saved edit")
                _assert_success_shape(result, {"checkId": check, "isModule": True})
        assert data["checkId"] == check and data["fqn"] == fqn, data
        assert data["moduleType"] == kind and data["line"] == 1, data
