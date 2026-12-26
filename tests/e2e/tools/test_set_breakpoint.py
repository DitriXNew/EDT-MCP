"""
e2e tests for set_breakpoint (kind: read).

What the tool does
------------------
set_breakpoint creates a 1C BSL line breakpoint via the Eclipse breakpoint
framework (SetBreakpointTool -> BreakpointUtils.createLineBreakpoint). It takes a
projectName, the module as `fqn` + `moduleType` (the owner's metadata FQN and the
module kind; the kind may be omitted when the owner has one module; type and
kind tokens are bilingual), plus a 1-based lineNumber. The answer names the
module by its canonical English pair, never by a file path. The old `modulePath`
/ `module` arguments are refused as unknown arguments.

ENVIRONMENT / WHY THIS IS STILL A REAL HAPPY PATH
-------------------------------------------------
set_breakpoint does NOT require an active debug session or a running infobase.
A breakpoint is a workspace-level Eclipse artifact: it is registered on the
IBreakpointManager and its backing IMarker lives on the workspace resource, NOT
in the git-tracked TestConfiguration source tree. So set_breakpoint genuinely
SUCCEEDS here, and the project working tree must stay clean.

The breakpoint MAY come back "degraded" (marker-only) if the EDT BSL breakpoint
class is not on the runtime classpath. Both outcomes are successes; the test
asserts what holds in either case and, IF degraded, that the warning is present.

Response type / where the payload is
------------------------------------
getResponseType() == JSON, so the payload is in r.structured. Success keys:
  breakpointId, fqn, moduleType, lineNumber, action, and on degraded:
  degraded=true + warning.

Error paths (SetBreakpointTool.java, all via ToolResult.error):
  - lineNumber < 1 (incl. omitted=-1)    -> "lineNumber must be >= 1"
  - no project                           -> "projectName is required: the module is resolved in that project."
  - fqn missing / not an address         -> the shared address refusal ("fqn is required: ...")
  - a kind the owner lacks               -> "'<fqn>' has no <kind>; its modules: ..."
  - missing project                      -> "Project not found: <name>. Use list_projects ..."
  - no such object                       -> "No metadata object '<fqn>' in this project ... get_metadata_objects ..."

Fixture inventory used (TestConfiguration, English Names):
  CommonModule.Calc -> Function Add on lines 1-3 (line 2 = "Возврат A + B;"),
    Procedure Test on lines 5-7.

Cleanup note: a breakpoint set here lives in the EDT workspace (NOT the project
tree), so reset_fixture() does not remove it. The happy-path test removes its own
breakpoint by id at the end.
"""

import json
from pathlib import Path

from harness import (
    call,
    assert_ok,
    E2ESkip,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_no_diff,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
)

CALC_FQN = "CommonModule.Calc"
CALC_LINE = 2


def _is_calc(entry):
    """A list_breakpoints line entry on the Calc module, by the pair the answer names it with."""
    return entry.get("kind") == "line" and entry.get("fqn") == CALC_FQN and entry.get("moduleType") == "Module"


def _require_free_probe():
    """Raises E2ESkip when the coordinate this test writes to already holds a breakpoint.

    set_breakpoint RECONFIGURES what is already there rather than creating a second breakpoint,
    and this test cleans up by the returned id - so in a reused workspace it would rewrite a
    breakpoint it does not own, then delete it. The same precondition guards the probe in
    test_list_breakpoints.py.
    """
    existing = call("list_breakpoints", {"projectName": PROJECT})
    assert_ok(existing, "precondition: list_breakpoints must answer before the breakpoint is set")
    for entry in (existing.structured or {}).get("breakpoints", []):
        if _is_calc(entry) and entry.get("lineNumber") == CALC_LINE:
            raise E2ESkip(
                "%s:%d already holds a breakpoint (%r); this test would reconfigure and then "
                "delete it" % (CALC_FQN, CALC_LINE, entry)
            )


def _breakpoint_ids():
    """The ids of every breakpoint the workspace holds now."""
    listed = call("list_breakpoints", {})
    assert_ok(listed, "list_breakpoints must answer")
    return {bp.get("breakpointId") for bp in (listed.structured or {}).get("breakpoints", [])}


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH (set_breakpoint works WITHOUT a debug session; breakpoints are a
# workspace artifact, so the project tree must stay clean)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="set_breakpoint", kind="read")
def test_sets_breakpoint_on_calc_module_line_and_does_not_touch_project():
    """Set a breakpoint at the fixture's Calc module, line 2 (a real executable
    line inside Function Add). The tool must SUCCEED even with no debug session,
    echo the exact coordinates, resolve to the real Calc module file, and return a
    numeric breakpointId — while leaving the git-tracked project source untouched
    (a breakpoint lives in the workspace, not the project tree).

    Mutation sensitivity: a broken tool that no-ops, resolves the wrong file,
    drops the line number, or returns no id would FAIL one of these asserts. A
    tool that secretly wrote into the project tree would FAIL assert_no_diff().
    """
    _require_free_probe()
    r = call("set_breakpoint", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
        "lineNumber": 2,
        "condition": "A > 0",
    })
    assert_ok(r, "set_breakpoint on Calc module line 2")

    # JSON tool -> the real payload is in structuredContent, not r.text.
    assert r.structured is not None, \
        "set_breakpoint is a JSON tool; structuredContent must carry the result"
    sc = r.structured

    # The module comes back as its canonical pair - the kind was omitted (Calc has one module) - and no
    # answer field carries a file path.
    assert sc.get("fqn") == CALC_FQN and sc.get("moduleType") == "Module", \
        "the answer must name the module as fqn + moduleType; got %r" % sc
    assert sc.get("lineNumber") == 2, \
        "structured lineNumber must be the requested line 2; got %r" % sc.get("lineNumber")
    for gone in ("modulePath", "module", "resolvedFile"):
        assert gone not in sc, "the answer must not carry the path field %r any more; got %r" % (gone, sc)
    assert ".bsl" not in json.dumps(sc, ensure_ascii=False), "no answer field may print a module file: %r" % sc

    # A breakpoint was really created -> a numeric marker id is returned. -1 means
    # the marker was not created (a broken/degraded-to-nothing path).
    bp_id = sc.get("breakpointId")
    assert isinstance(bp_id, int) and bp_id > 0, \
        "breakpointId must be a positive marker id (a real breakpoint was created); got %r" % bp_id

    # If the EDT BSL breakpoint class was unavailable, the tool degrades to a
    # marker-only breakpoint — that is still a success, but it MUST announce itself
    # with an actionable warning (so a silent degradation cannot pass unnoticed).
    degraded = bool(sc.get("degraded"))
    if degraded:
        warning = str(sc.get("warning") or "")
        assert_contains(warning, "marker-only",
                        "a degraded breakpoint must say it is marker-only")
        assert_contains(warning, "Breakpoints view",
                        "the degraded warning must tell the user how to verify (Breakpoints view)")
        # The fallback deliberately does not carry a BSL condition, so the tool must SAY the
        # condition did not land rather than let the caller assume a live one.
        assert sc.get("conditionApplied") is False, \
            "a degraded breakpoint must report conditionApplied=false; got %r" \
            % sc.get("conditionApplied")

    # Read it back through the sibling list tool: the breakpoint we just set must be
    # enumerable by breakpointId, on the requested project + line. This proves the
    # breakpoint is really registered on the manager, not just reported.
    listed = call("list_breakpoints", {"projectName": PROJECT})
    assert_ok(listed, "list_breakpoints read-back")
    assert listed.structured is not None, "list_breakpoints is a JSON tool"
    bps = listed.structured.get("breakpoints") or []
    mine = [b for b in bps if b.get("breakpointId") == bp_id]
    assert mine, \
        "the breakpoint just set (id=%r) must appear in list_breakpoints; got ids %r" \
        % (bp_id, [b.get("breakpointId") for b in bps])
    assert mine[0].get("lineNumber") == 2, \
        "the listed breakpoint must report line 2; got %r" % mine[0].get("lineNumber")
    assert _is_calc(mine[0]) and "file" not in mine[0], \
        "the listed breakpoint must name the Calc module by its pair, not a file; got %r" % mine[0]
    # Native only: configureLineBreakpoint deliberately writes no condition onto the marker-only
    # fallback, so demanding the round-trip here would fail in exactly the degraded environment
    # this test declares a valid success above.
    if not degraded:
        assert mine[0].get("condition") == "A > 0", \
            "the real BSL condition must round-trip through list_breakpoints; got %r" \
            % mine[0].get("condition")

    # The same coordinates, spelled with Russian type and kind tokens, must UPDATE the existing
    # breakpoint, not create a second independently firing marker. Also exercise all extended settings.
    updated = call("set_breakpoint", {
        "projectName": PROJECT,
        "fqn": "ОбщийМодуль.Calc",
        "moduleType": "Модуль",
        "lineNumber": 2,
        "condition": "B > 0",
        "hitCount": 2,
        "hitCondition": "EQUAL_OR_HIGHER",
    })
    assert_ok(updated, "update the existing conditioned breakpoint")
    usc = updated.structured or {}
    assert usc.get("fqn") == CALC_FQN and usc.get("moduleType") == "Module", \
        "Russian tokens must answer the canonical English pair; got %r" % usc
    assert usc.get("action") == "updated", \
        "same-coordinate set must report action=updated; got %r" % usc
    assert usc.get("breakpointId") == bp_id, \
        "updating must preserve the existing marker id; got %r then %r" \
        % (bp_id, usc.get("breakpointId"))

    relisted = call("list_breakpoints", {"projectName": PROJECT})
    assert_ok(relisted, "list_breakpoints after in-place update")
    same_position = [b for b in (relisted.structured or {}).get("breakpoints", [])
                     if b.get("project") == PROJECT
                     and b.get("lineNumber") == 2
                     and _is_calc(b)]
    assert len(same_position) == 1, \
        "updating one source position must leave exactly one breakpoint; got %r" % same_position
    if not degraded:
        assert same_position[0].get("condition") == "B > 0", \
            "updated condition must be visible; got %r" % same_position[0]
        assert same_position[0].get("hitCount") == 2, \
            "configured hitCount must be visible; got %r" % same_position[0]
        assert same_position[0].get("hitCondition") == "EQUAL_OR_HIGHER", \
            "configured hitCondition must be visible; got %r" % same_position[0]
    else:
        # Degraded: the settings could not be applied, so the SECOND call must own up to that
        # too - a silent second success would be the very hiding this test exists to prevent.
        assert usc.get("conditionApplied") is False and usc.get("hitCountApplied") is False, \
            "a degraded update must report neither setting as applied; got %r" % usc

    # The whole sequence must NOT have modified the git-tracked project source —
    # breakpoints are a workspace artifact, never a project-tree edit.
    assert_no_diff("setting a breakpoint must not touch the project source tree")

    # Clean up our own workspace breakpoint (reset_fixture does not, since it is
    # not in the project tree). Best-effort: a failure here does not change the
    # already-proven contract above, but normally this removes the breakpoint so
    # the workspace does not accumulate state across runs.
    removed = call("remove_breakpoint", {"breakpointId": bp_id})
    assert_ok(removed, "remove_breakpoint cleanup of the breakpoint we set")
    assert removed.structured and removed.structured.get("removed") is True, \
        "cleanup remove_breakpoint must report removed=true for our own breakpoint id"


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (mandatory: missing required, bad values, bad combinations)
# ──────────────────────────────────────────────────────────────────────────────
def _calc_breakpoint_lines():
    listed = call("list_breakpoints", {"projectName": PROJECT})
    assert_ok(listed, "list_breakpoints must answer")
    return sorted(entry.get("lineNumber") for entry in (listed.structured or {}).get("breakpoints", [])
                  if _is_calc(entry))


@e2e_test(tool="set_breakpoint", kind="read")
def test_blank_line_between_methods_is_refused_with_the_line_edt_uses():
    """Calc line 4 is the blank line between Add (1-3) and Test (5-7). EDT's own toggle places a
    breakpoint for it on line 5, so the tool refuses and names that line instead of setting a
    breakpoint that can never stop."""
    before = _calc_breakpoint_lines()
    if 4 in before:
        raise E2ESkip("%s:4 already holds a breakpoint; an existing one is updated, not refused" % CALC_FQN)
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 4})
    e = assert_error(r, "a blank line between methods")
    assert_error_quality(e, names=["Line 4"],
                         suggests=["EDT places a breakpoint for it on line 5", "lineNumber=5",
                                   "Nothing was set"],
                         ctx="a non-executable line names the line EDT uses")
    assert _calc_breakpoint_lines() == before, "a refused call must not register a breakpoint"
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_missing_fqn_errors_clearly():
    """fqn omitted -> the shared address refusal "fqn is required: the metadata object that owns the module"."""
    r = call("set_breakpoint", {"projectName": PROJECT, "lineNumber": 2})
    e = assert_error(r, "missing fqn")
    assert_error_quality(e, names=["fqn is required"], suggests=["CommonModule."],
                         ctx="missing fqn names the param and the owner shape")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_missing_line_number_errors_clearly():
    """lineNumber omitted -> JsonUtils.extractIntArgument defaults to -1 -> the
    "lineNumber must be >= 1" guard fires; the module is valid, isolating that guard."""
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN})
    e = assert_error(r, "missing lineNumber")
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="missing lineNumber names the param and the >=1 constraint")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_zero_line_number_rejected_at_boundary():
    """Boundary: lineNumber == 0 is below the 1-based minimum -> "lineNumber must
    be >= 1". Guards the exact `lineNumber < 1` boundary (0 must be rejected, not
    coerced to line 1)."""
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 0})
    e = assert_error(r, "zero lineNumber")
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="zero lineNumber rejected at the >=1 boundary")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_negative_line_number_rejected():
    """A negative lineNumber (-5) is below the minimum -> "lineNumber must be >= 1"."""
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": -5})
    e = assert_error(r, "negative lineNumber")
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="negative lineNumber rejected at the >=1 boundary")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_extended_breakpoint_validation_refusals_are_actionable():
    """Negative hit counts, orphan hit conditions, and unknown enum literals
    are rejected before any workspace lookup or mutation."""
    negative = call("set_breakpoint", {
        "projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 2,
        "hitCount": -2,
    })
    error = assert_error(negative, "negative hitCount")
    assert_error_quality(error, names=["hitCount", "-2"],
                         suggests=["positive", "0"],
                         ctx="negative hitCount names the value and clearing rule")

    orphan = call("set_breakpoint", {
        "projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 2,
        "hitCondition": "MULTIPLIER",
    })
    error = assert_error(orphan, "hitCondition without hitCount")
    assert_error_quality(error, names=["hitCondition", "MULTIPLIER", "hitCount"],
                         suggests=["positive", "omit"],
                         ctx="orphan hitCondition explains the required companion")

    unknown = call("set_breakpoint", {
        "projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 2,
        "hitCount": 2, "hitCondition": "AFTER",
    })
    error = assert_error(unknown, "unknown hitCondition")
    assert_error_quality(error, names=["hitCondition", "AFTER"],
                         suggests=["EQUALS", "EQUAL_OR_LESS",
                                   "EQUAL_OR_HIGHER", "MULTIPLIER"],
                         ctx="unknown hitCondition names all exact platform literals")
    assert_no_diff("extended-option refusals must not touch project source")


@e2e_test(tool="set_breakpoint", kind="read")
def test_module_without_project_errors_actionably():
    """The module is resolved in a project, so projectName is required:
    "projectName is required: the module is resolved in that project."."""
    r = call("set_breakpoint", {"fqn": CALC_FQN, "lineNumber": 2})
    e = assert_error(r, "module without projectName")
    assert_error_quality(e, names=["projectName"], suggests=["resolved in that project"],
                         ctx="missing projectName for a module is explained")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_nonexistent_project_errors():
    """A valid address in a project that does not exist -> "Project not found: <name>. Use list_projects"."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("set_breakpoint", {"projectName": bad, "fqn": CALC_FQN, "lineNumber": 2})
    e = assert_error(r, "non-existent project")
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="a missing project is named with the discovery tool")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_nonexistent_module_owner_in_real_project_errors_and_names_value():
    """A valid, existing project but an owner that does not exist -> the shared refusal
    "No metadata object '<fqn>' in this project ... get_metadata_objects lists the objects"."""
    bad_fqn = "CommonModule.NoSuchModule_e2e"
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": bad_fqn, "lineNumber": 2})
    e = assert_error(r, "non-existent module owner in a real project")
    assert_error_quality(e, names=[bad_fqn], suggests=["get_metadata_objects"],
                         ctx="an unknown owner is named with the listing tool")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_a_kind_the_owner_lacks_is_refused_with_its_kinds():
    """A common module has only Module: ObjectModule (here in Russian) is refused with the owner's real kinds."""
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "moduleType": "МодульОбъекта",
                                "lineNumber": 2})
    e = assert_error(r, "a foreign module kind")
    assert_error_quality(e, names=["'CommonModule.Calc' has no ObjectModule"], suggests=["its modules: Module"],
                         ctx="a foreign kind names the owner's kinds")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_old_path_arguments_and_paths_as_fqn_are_refused():
    """modulePath / module are no longer parameters: dispatch refuses them as unknown arguments and names the
    accepted ones. A path passed as fqn (the old spelling, an absolute path, a share) is no metadata address.
    Nothing is created either way."""
    real_module = str((Path(PROJECT_DIR) / "src" / "CommonModules" / "Calc" / "Module.bsl").resolve())
    before = _breakpoint_ids()
    for key in ("modulePath", "module"):
        r = call("set_breakpoint", {"projectName": PROJECT, key: "CommonModules/Calc/Module.bsl",
                                    "lineNumber": CALC_LINE})
        e = assert_error(r, "old %s argument" % key)
        assert_error_quality(e, names=["Unknown argument '%s'" % key], suggests=["fqn", "moduleType"],
                             ctx="an old path argument is refused as unknown")
    for path in ("CommonModules/Calc/Module.bsl", real_module, r"\\192.0.2.1\share\Module.bsl"):
        r = call("set_breakpoint", {"projectName": PROJECT, "fqn": path, "lineNumber": CALC_LINE})
        e = assert_error(r, "a path as fqn %r" % path)
        assert_error_quality(e, names=["fqn"], suggests=[], ctx="a path is no metadata object address")
    after = _breakpoint_ids()
    if after != before:
        raise AssertionError("a refused set_breakpoint must create no breakpoint: before %r, after %r"
                             % (sorted(before), sorted(after)))
    assert_no_diff("refused calls must not touch the project")


@e2e_test(tool="set_breakpoint", kind="read")
def test_past_end_never_registers_a_breakpoint():
    before = _calc_breakpoint_lines()
    result = call("set_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 999})
    message = assert_error(result, "line past Calc")
    assert_error_quality(message, names=["lineNumber 999", "totalLines: 7"], suggests=["read_module_source"])
    assert_contains(message, "lineNumber 999 is past the end of CommonModule.Calc Module (totalLines: 7). "
                    "Choose an executable line with read_module_source. No breakpoint changed.")
    assert not {"action", "breakpointId", "breakpointIds"}.intersection(result.structured or {}), result.structured
    after = _calc_breakpoint_lines()
    assert after == before, (before, after)
    assert_no_diff()
