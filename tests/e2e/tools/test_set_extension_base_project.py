"""
e2e tests for set_extension_base_project (kinds: action, write-metadata).

THE TOOL: changes the base configuration project of an EXISTING extension, the way EDT's project
editor does (IExtensionProjectManager.setParent): EDT rewrites DT-INF/PROJECT.PMF and restarts the
extension. Without confirm it only previews; adopted objects, their UUIDs and the extension files
are never touched.

THE FIXTURE (deterministic): the extension TESTS_PROJECT (TestConfiguration.tests) adopts four
objects of PROJECT (TestConfiguration): the configuration root, Language.English, Catalog.Catalog
and CommonModule.Calc. Moving it to SUPPORTED_PROJECT (SupportedConfiguration, whose root and
language have other UUIDs and which has neither Catalog nor Calc) therefore gives
total 4 / linked 0 / matchedByName 1 (the root) / uuidDiffers 1 (the language) / missing 2
(Catalog.Catalog, CommonModule.Calc). Moving back, EDT finds all four again: linked 3,
matchedByName 1. The numbers were measured on a live EDT (issue #1062).

ANTI-CHEAT: the effect is proved by the DISK (the PMF text, the git status of the extension, the
bytes of an adopted object that must not be rewritten) and by OTHER tools (get_project_errors
grows by EDT's own md-ext-legacy-* errors for the orphans and returns to the baseline,
get_metadata_details reports the orphan as having no base object, get_metadata_objects still lists
the orphans: nothing is deleted). The response is never the only evidence.

Every confirmed move is undone in a finally block (the tool itself, then restore_extension_fixture).
The orphan test does not look at the EDT log: EDT's platform validator can log a
NullPointerException for an adopted module without a base counterpart, which is not ours.
"""

import os
import re

from harness import (
    REPO_ROOT,
    PROJECT,
    SUPPORTED_PROJECT,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    EXT_OBJECTS_PROJECT,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_no_diff_rel,
    assert_ok,
    call,
    e2e_test,
    follow_pending,
    restore_extension_fixture,
    settle_or_fail,
    status_porcelain_rel,
    _fail,
)

TOOL = "set_extension_base_project"
PMF_REL = TESTS_PROJECT_REL + "/DT-INF/PROJECT.PMF"
CALC_MDO_REL = TESTS_PROJECT_REL + "/src/CommonModules/Calc/Calc.mdo"

# Measured on the fixture; see the module docstring.
TO_SUPPORTED = {"total": 4, "linked": 0, "matchedByName": 1, "uuidDiffers": 1, "missing": 2}
BACK_TO_BASE = {"total": 4, "linked": 3, "matchedByName": 1, "uuidDiffers": 0, "missing": 0}
TO_SUPPORTED_ROWS = {
    ("Catalog.Catalog", "missing"),
    ("CommonModule.Calc", "missing"),
    ("Language.English", "uuidDiffers"),
}
# EDT reports 8 more problems once the orphans have no base counterpart (13 -> 21 on the fixture).
ORPHAN_ERRORS = 8


def _bytes(rel):
    with open(os.path.join(REPO_ROOT, *rel.split("/")), "rb") as f:
        return f.read()


def _declared_base():
    """The Base-Project line of the extension's manifest, read from disk."""
    match = re.search(rb"^Base-Project:\s*(\S+)\s*$", _bytes(PMF_REL), re.M)
    return match.group(1).decode("utf-8") if match else None


def _args(base, confirm=None, project=TESTS_PROJECT):
    args = {"projectName": project, "baseProjectName": base}
    if confirm is not None:
        args["confirm"] = confirm
    return args


def _apply(base, ctx, wait_seconds=None):
    """A confirmed change, followed to its end when the restart outlives the call."""
    args = _args(base, True)
    if wait_seconds is not None:
        args["waitSeconds"] = wait_seconds
    return follow_pending(call(TOOL, args), ctx)


def _answer(result, ctx):
    assert_ok(result, ctx)
    if not isinstance(result.structured, dict) or result.structured.get("success") is not True:
        _fail("%s: expected a success object, got %r" % (ctx, result.structured))
    return result.structured


def _error_total(project):
    """How many problems get_project_errors reports for the project (0 when it says none)."""
    r = call("get_project_errors", {"projectName": project, "responseFormat": "detailed", "limit": 1})
    assert_ok(r, "get_project_errors total of " + project)
    total = r.structured.get("problemsTotal") if isinstance(r.structured, dict) else None
    if isinstance(total, int):
        return total
    if "No Errors Found" in (r.text or ""):
        return 0
    match = re.search(r"\*\*Found:\*\*\s+(\d+)", r.text or "")
    if not match:
        _fail("cannot read the problem total of %s from: %s" % (project, (r.text or "")[:300]))
    return int(match.group(1))


def _assert_adopted(answer, expected, ctx):
    adopted = answer.get("adopted")
    if not isinstance(adopted, dict):
        _fail("%s: no adopted block in %r" % (ctx, answer))
    for key, value in expected.items():
        if adopted.get(key) != value:
            _fail("%s: adopted.%s expected %r, got %r (adopted=%r)" % (ctx, key, value, adopted.get(key), adopted))


def _rows(answer):
    return {(row["fqn"], row["pair"]) for row in answer["adopted"].get("rows", [])}


def _assert_applications(answer, ctx):
    applications = answer.get("applications")
    if not isinstance(applications, dict) or "before" not in applications or "after" not in applications:
        _fail("%s: applications must carry before and after, got %r" % (ctx, applications))


def _warnings_text(answer):
    return "\n".join(answer.get("warnings") or [])


# ── negative: nothing may change ──────────────────────────────────────────────────────────────
@e2e_test(tool=TOOL, kind="action")
def test_refusals_name_the_value_and_change_nothing():
    pmf_before = _bytes(PMF_REL)
    cases = [
        ("no arguments", {}, ["projectName"], ["list_projects"]),
        ("no baseProjectName", {"projectName": TESTS_PROJECT}, ["baseProjectName"], ["list_projects"]),
        ("a configuration is not an extension",
         _args(SUPPORTED_PROJECT, True, project=PROJECT), [PROJECT, "configuration"],
         ["list_projects", "Nothing was changed"]),
        ("external objects are not supported",
         _args(SUPPORTED_PROJECT, True, project=EXT_OBJECTS_PROJECT), [EXT_OBJECTS_PROJECT],
         ["Nothing was changed"]),
        ("the base is an extension", _args(TESTS_PROJECT, True), [TESTS_PROJECT, "not a configuration"],
         ["Nothing was changed"]),
        ("an unknown base", _args("NoSuchBase1062", True), ["Base project 'NoSuchBase1062' not found"],
         ["list_projects", "Nothing was changed"]),
        ("an unknown extension", _args(SUPPORTED_PROJECT, True, project="NoSuchExtension1062"),
         ["NoSuchExtension1062"], ["list_projects", "Nothing was changed"]),
        ("an unknown base in the preview", _args("NoSuchBase1062"), ["NoSuchBase1062"], ["list_projects"]),
    ]
    for label, args, names, suggests in cases:
        err = assert_error(call(TOOL, args), label)
        assert_error_quality(err, names=names, suggests=suggests, ctx=label)
    if _bytes(PMF_REL) != pmf_before:
        _fail("a refused call rewrote DT-INF/PROJECT.PMF of %s" % TESTS_PROJECT)
    assert_no_diff_rel(TESTS_PROJECT_REL, "refusals must not touch the extension")
    assert_no_diff("refusals must not touch the base project")
    if _declared_base() != PROJECT:
        _fail("the fixture extension no longer declares %s: %s" % (PROJECT, _declared_base()))


# ── preview: reports, changes nothing ─────────────────────────────────────────────────────────
@e2e_test(tool=TOOL, kind="action")
def test_preview_reports_orphans_against_the_new_base_and_changes_nothing():
    errors_before = _error_total(TESTS_PROJECT)
    pmf_before = _bytes(PMF_REL)
    answer = _answer(call(TOOL, _args(SUPPORTED_PROJECT)), "preview of the fixture extension")
    if answer.get("action") != "preview" or answer.get("confirmationRequired") is not True:
        _fail("expected a preview that asks for confirmation, got %r" % answer)
    if answer.get("project") != TESTS_PROJECT or answer.get("previousBase") != PROJECT \
            or answer.get("baseProject") != SUPPORTED_PROJECT:
        _fail("preview names the wrong projects: %r" % answer)
    _assert_adopted(answer, TO_SUPPORTED, "preview")
    if _rows(answer) != TO_SUPPORTED_ROWS:
        _fail("preview rows differ from the fixture's orphans: %r" % sorted(_rows(answer)))
    _assert_applications(answer, "preview")
    if not isinstance(answer.get("keepMappingByIds"), bool):
        _fail("keepMappingByIds must be a boolean: %r" % answer.get("keepMappingByIds"))
    if not answer.get("warnings") or not answer.get("next"):
        _fail("a preview with orphans must warn and suggest the next step: %r" % answer)
    if "restart" in answer:
        _fail("a preview does not restart anything: %r" % answer)
    # Nothing moved: disk, EDT's model and the problem list are as before.
    if _bytes(PMF_REL) != pmf_before:
        _fail("the preview rewrote DT-INF/PROJECT.PMF")
    assert_no_diff_rel(TESTS_PROJECT_REL, "a preview must not change the extension")
    if _error_total(TESTS_PROJECT) != errors_before:
        _fail("the preview changed the problems of %s" % TESTS_PROJECT)
    # The same call spelled confirm=false is the same preview.
    again = _answer(call(TOOL, _args(SUPPORTED_PROJECT, False)), "explicit confirm=false")
    if again.get("action") != "preview":
        _fail("confirm=false must preview, got %r" % again)


# ── unchanged: the same base again ────────────────────────────────────────────────────────────
@e2e_test(tool=TOOL, kind="write-metadata")
def test_the_current_base_is_unchanged_and_nothing_restarts():
    pmf_before = _bytes(PMF_REL)
    for confirm in (True, None):
        answer = _answer(call(TOOL, _args(PROJECT, confirm)), "the base the extension already has")
        if answer.get("action") != "unchanged" or answer.get("baseProject") != PROJECT \
                or answer.get("manifestBase") != PROJECT:
            _fail("expected unchanged on %s, got %r" % (PROJECT, answer))
        if "restart" in answer:
            _fail("unchanged must not restart anything: %r" % answer)
        _assert_adopted(answer, BACK_TO_BASE, "unchanged")
        _assert_applications(answer, "unchanged")
    if _bytes(PMF_REL) != pmf_before:
        _fail("an unchanged call rewrote DT-INF/PROJECT.PMF")
    assert_no_diff_rel(TESTS_PROJECT_REL, "unchanged must not touch the extension")


# ── happy: move, verify with the disk and other tools, move back ──────────────────────────────
@e2e_test(tool=TOOL, kind="write-metadata")
def test_change_the_base_and_back_proved_by_disk_and_other_tools():
    errors_before = _error_total(TESTS_PROJECT)
    calc_before = _bytes(CALC_MDO_REL)
    objects_before = call("get_metadata_objects", {"projectName": TESTS_PROJECT, "limit": 1000})
    assert_ok(objects_before, "the adopted objects before the move")
    moved = False
    try:
        moved = True
        changed = _answer(_apply(SUPPORTED_PROJECT, "move"), "move to " + SUPPORTED_PROJECT)
        if changed.get("action") != "changed" or changed.get("restart") != "completed":
            _fail("expected changed + restart completed, got %r" % changed)
        if changed.get("previousBase") != PROJECT or changed.get("baseProject") != SUPPORTED_PROJECT \
                or changed.get("manifestBase") != SUPPORTED_PROJECT:
            _fail("the answer names the wrong bases: %r" % changed)
        _assert_adopted(changed, TO_SUPPORTED, "after the move")
        if _rows(changed) != TO_SUPPORTED_ROWS:
            _fail("rows after the move: %r" % sorted(_rows(changed)))
        _assert_applications(changed, "changed")
        assert_contains(_warnings_text(changed), "PROJECT.PMF", "the manifest really changed on disk")

        # The DISK: only the manifest line moved; no extension file was rewritten.
        if _declared_base() != SUPPORTED_PROJECT:
            _fail("DT-INF/PROJECT.PMF declares %r, expected %s" % (_declared_base(), SUPPORTED_PROJECT))
        status = status_porcelain_rel(TESTS_PROJECT_REL).splitlines()
        if len(status) != 1 or not status[0].rstrip().endswith("DT-INF/PROJECT.PMF"):
            _fail("only DT-INF/PROJECT.PMF may change in %s, git says:\n%s" % (TESTS_PROJECT_REL, "\n".join(status)))
        if _bytes(CALC_MDO_REL) != calc_before:
            _fail("the orphan CommonModule.Calc was rewritten; adopted objects must stay as they are")

        # OTHER tools: EDT itself sees the orphans, and nothing was deleted.
        settle_or_fail("reading the extension after the base change")
        objects_after = call("get_metadata_objects", {"projectName": TESTS_PROJECT, "limit": 1000})
        assert_ok(objects_after, "the adopted objects after the move")
        for fqn_part in ("Calc", "Catalog"):
            assert_contains(objects_after.text, fqn_part, "the orphan stays in the extension")
        errors_after = _error_total(TESTS_PROJECT)
        if errors_after != errors_before + ORPHAN_ERRORS:
            _fail("EDT must report %d more problems for the orphans: before %d, after %d"
                  % (ORPHAN_ERRORS, errors_before, errors_after))
        detailed = call("get_project_errors", {"projectName": TESTS_PROJECT, "responseFormat": "detailed",
                                               "limit": 1000})
        assert_ok(detailed, "the extension's problems after the move")
        assert_contains(detailed.text, "md-ext-legacy", "EDT's own check for an adopted object without a base")
        details = call("get_metadata_details", {"projectName": TESTS_PROJECT,
                                                "objectFqns": ["CommonModule.Calc"],
                                                "controlledMismatches": True})
        assert_ok(details, "get_metadata_details of the orphan")
        assert_contains(details.text, "cannot find the base object", "EDT's view of the orphan")

        # Idempotent: the same call again does nothing.
        repeated = _answer(call(TOOL, _args(SUPPORTED_PROJECT, True)), "the same move again")
        if repeated.get("action") != "unchanged":
            _fail("a repeated move must be unchanged, got %r" % repeated)

        # Back: the preview of the return sees every object again.
        preview_back = _answer(call(TOOL, _args(PROJECT)), "preview of the way back")
        if preview_back.get("action") != "preview":
            _fail("expected a preview, got %r" % preview_back)
        _assert_adopted(preview_back, BACK_TO_BASE, "preview of the way back")
        back = _answer(_apply(PROJECT, "move back"), "move back to " + PROJECT)
        if back.get("action") != "changed" or back.get("restart") != "completed" \
                or back.get("manifestBase") != PROJECT:
            _fail("expected changed + restart completed on %s, got %r" % (PROJECT, back))
        _assert_adopted(back, BACK_TO_BASE, "after the way back")
        moved = False
        settle_or_fail("reading the extension after the way back")

        # The way back leaves the extension exactly as committed.
        assert_no_diff_rel(TESTS_PROJECT_REL, "the way back must restore DT-INF/PROJECT.PMF byte for byte")
        if _declared_base() != PROJECT:
            _fail("DT-INF/PROJECT.PMF declares %r after the way back" % _declared_base())
        errors_back = _error_total(TESTS_PROJECT)
        if errors_back != errors_before:
            _fail("the problems must return to the baseline: before %d, after the way back %d"
                  % (errors_before, errors_back))
        objects_back = call("get_metadata_objects", {"projectName": TESTS_PROJECT, "limit": 1000})
        assert_ok(objects_back, "the adopted objects after the way back")
        if objects_back.text != objects_before.text:
            _fail("the adopted objects differ after the round trip:\n%s\nvs\n%s"
                  % (objects_before.text[:400], objects_back.text[:400]))
    finally:
        try:
            if moved:
                _apply(PROJECT, "undo the move")
        finally:
            restore_extension_fixture("a base change of %s" % TESTS_PROJECT)


# ── job mode: waitSeconds 0 answers a jobId, get_job_status delivers the final answer ─────────
@e2e_test(tool=TOOL, kind="write-metadata")
def test_an_unfinished_change_returns_a_job_that_delivers_the_final_answer():
    invalid = dict(_args(SUPPORTED_PROJECT, True), waitSeconds=46)
    assert_error_quality(assert_error(call(TOOL, invalid), "waitSeconds out of range"),
                         names=["waitSeconds", "46"], suggests=["0 to 45"], ctx="the accepted range")
    assert_no_diff_rel(TESTS_PROJECT_REL, "an invalid wait must not start the change")

    moved = False
    try:
        moved = True
        first = call(TOOL, dict(_args(SUPPORTED_PROJECT, True), waitSeconds=0))
        running = _answer(first, "a confirmed change with waitSeconds 0")
        job_id = running.get("jobId")
        if running.get("status") != "running" or not job_id or "action" in running:
            _fail("expected a running job and no outcome yet, got %r" % running)
        assert_contains(running.get("message"), "get_job_status", "the answer says how to follow the job")
        # The extension is held: a second call is refused and names the job.
        second = assert_error(call(TOOL, _args(PROJECT, True)), "a second change while the job runs")
        assert_error_quality(second, names=[job_id, TESTS_PROJECT], suggests=["get_job_status"],
                             ctx="the refusal names the running job")

        changed = _answer(follow_pending(first, "the job of the move"), "the final answer of the job")
        if changed.get("action") != "changed" or changed.get("restart") != "completed" \
                or changed.get("manifestBase") != SUPPORTED_PROJECT:
            _fail("expected changed + restart completed, got %r" % changed)
        if "jobId" in changed or "status" in changed:
            _fail("the final answer is the ordinary one, got %r" % changed)
        _assert_adopted(changed, TO_SUPPORTED, "after the move")
        if _declared_base() != SUPPORTED_PROJECT:
            _fail("DT-INF/PROJECT.PMF declares %r, expected %s" % (_declared_base(), SUPPORTED_PROJECT))

        # The extension is free again: the way back is accepted.
        settle_or_fail("the way back")
        back = _answer(_apply(PROJECT, "move back", wait_seconds=0), "move back to " + PROJECT)
        if back.get("action") != "changed" or back.get("manifestBase") != PROJECT:
            _fail("expected the extension back on %s, got %r" % (PROJECT, back))
        moved = False
        settle_or_fail("reading the extension after the way back")
        assert_no_diff_rel(TESTS_PROJECT_REL, "the way back must restore DT-INF/PROJECT.PMF byte for byte")
    finally:
        try:
            if moved:
                _apply(PROJECT, "undo the move")
        finally:
            restore_extension_fixture("a base change of %s" % TESTS_PROJECT)
