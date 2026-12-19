"""
e2e tests for set_breakpoint (kind: read).

What the tool does
------------------
set_breakpoint creates a 1C BSL line breakpoint via the Eclipse breakpoint
framework (SetBreakpointTool -> BreakpointUtils.createLineBreakpoint). It takes a
projectName and a module path relative to the project's src folder
("CommonModules/Calc/Module.bsl"), plus a 1-based lineNumber. An absolute path,
a network share or a device path is refused by its spelling, before any
filesystem or workspace call.

ENVIRONMENT / WHY THIS IS STILL A REAL HAPPY PATH
-------------------------------------------------
Unlike the other debug/runtime tools (resume/step/evaluate_expression/...),
set_breakpoint does NOT require an active debug session or a running infobase.
A breakpoint is a workspace-level Eclipse artifact: it is registered on the
IBreakpointManager and its backing IMarker lives on the workspace resource, NOT
in the git-tracked TestConfiguration source tree. So against this EDT (no debug
session, no launched application) set_breakpoint genuinely SUCCEEDS — and the
project working tree must stay clean. That is the realistic happy contract here,
so we exercise the real success path against the fixture's Calc module.

The breakpoint MAY come back "degraded" (marker-only) if the EDT BSL breakpoint
class is not on the runtime classpath — BreakpointUtils falls back through EDT
marker types to a generic Eclipse marker and sets degraded=true + a warning. Both
the native and the degraded outcome are correct *successes*; we assert the parts
of the contract that hold in either case (success + echoed coordinates + a real
resolvedFile + a numeric breakpointId) and additionally assert that IF degraded,
the warning is present and actionable (so a silent degradation can't hide).

Response type / where the payload is
------------------------------------
getResponseType() == JSON, so the real payload is in r.structured
(structuredContent); r.text is only a "Done"/placeholder string. Success keys:
  breakpointId (long marker id), modulePath, module, resolvedFile, lineNumber,
  and on degraded: degraded=true + warning.

Real execute() error paths (SetBreakpointTool.java, all via ToolResult.error):
  - module/modulePath missing            -> "modulePath is required"
  - lineNumber < 1 (incl. omitted=-1)    -> "lineNumber must be >= 1"
  - not a relative module path           -> "modulePath <rule>: '<value>'. Use
                                            list_modules to select a module."
  - no project                           -> "projectName is required: modulePath is
                                            relative to the project's src folder"
  - module project not ready          -> wait for its context and model before mutation.
                                            (transient state ONLY; a missing/closed
                                            project falls THROUGH to the not-found branch)
  - file does not resolve/exist          -> "Module file not found: <module> in project
                                            <projectName>. Use list_modules to select a
                                            module." (a non-existent project lands here
                                            and IS named)

Fixture inventory used (TestConfiguration, English Names):
  CommonModule.Calc -> src/CommonModules/Calc/Module.bsl, with
    Function Add  on lines 1-3 (line 2 = "Возврат A + B;", a real executable line)
    Procedure Test on lines 5-7
  This file is committed; line 2 is a deterministic, valid breakpoint target.

Cleanup note: a breakpoint set here lives in the EDT workspace (NOT the project
tree), so reset_fixture() does not remove it. The happy-path test therefore
removes its own breakpoint via remove_breakpoint at the end so the workspace does
not accumulate breakpoints across runs and the list_breakpoints read-back stays
deterministic. assert_no_diff() still proves the project source was untouched.
"""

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

CALC_MODULE = "CommonModules/Calc/Module.bsl"
CALC_LINE = 2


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
        # The line DTO carries its path as "file" (a workspace path), not "modulePath".
        if entry.get("kind") == "line" and entry.get("lineNumber") == CALC_LINE \
                and str(entry.get("file") or "").replace(chr(92), "/").endswith(CALC_MODULE):
            raise E2ESkip(
                "%s:%d already holds a breakpoint (%r); this test would reconfigure and then "
                "delete it" % (CALC_MODULE, CALC_LINE, entry)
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
        "modulePath": CALC_MODULE,
        "lineNumber": 2,
        "condition": "A > 0",
    })
    assert_ok(r, "set_breakpoint on Calc module line 2")

    # JSON tool -> the real payload is in structuredContent, not r.text.
    assert r.structured is not None, \
        "set_breakpoint is a JSON tool; structuredContent must carry the result"
    sc = r.structured

    # Coordinates echoed back verbatim (proves the tool used OUR inputs, not defaults).
    assert sc.get("modulePath") == CALC_MODULE, \
        "structured modulePath must echo the requested module path; got %r" % sc.get("modulePath")
    assert sc.get("module") == CALC_MODULE, \
        "structured module (legacy alias) must echo the requested path; got %r" % sc.get("module")
    assert sc.get("lineNumber") == 2, \
        "structured lineNumber must be the requested line 2; got %r" % sc.get("lineNumber")

    # resolvedFile must point at the REAL Calc module under the project (the tool
    # actually resolved the EDT module path to a workspace IFile, not a stub).
    resolved = str(sc.get("resolvedFile") or "")
    assert_contains(resolved, "Calc/Module.bsl",
                    "resolvedFile must be the actual Calc module file path")
    assert_contains(resolved, PROJECT,
                    "resolvedFile must be under the requested project")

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
    # Native only: configureLineBreakpoint deliberately writes no condition onto the marker-only
    # fallback, so demanding the round-trip here would fail in exactly the degraded environment
    # this test declares a valid success above.
    if not degraded:
        assert mine[0].get("condition") == "A > 0", \
            "the real BSL condition must round-trip through list_breakpoints; got %r" \
            % mine[0].get("condition")

    # The same coordinates must UPDATE the existing breakpoint, not create a
    # second independently firing marker. Also exercise all extended settings.
    updated = call("set_breakpoint", {
        "projectName": PROJECT,
        "modulePath": CALC_MODULE,
        "lineNumber": 2,
        "condition": "B > 0",
        "hitCount": 2,
        "hitCondition": "EQUAL_OR_HIGHER",
    })
    assert_ok(updated, "update the existing conditioned breakpoint")
    usc = updated.structured or {}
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
                     and "Calc" in str(b.get("file") or "")]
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
                  if entry.get("kind") == "line"
                  and str(entry.get("file") or "").replace(chr(92), "/").endswith(CALC_MODULE))


@e2e_test(tool="set_breakpoint", kind="read")
def test_blank_line_between_methods_is_refused_with_the_line_edt_uses():
    """Calc line 4 is the blank line between Add (1-3) and Test (5-7). EDT's own toggle places a
    breakpoint for it on line 5, so the tool refuses and names that line instead of setting a
    breakpoint that can never stop."""
    before = _calc_breakpoint_lines()
    if 4 in before:
        raise E2ESkip("%s:4 already holds a breakpoint; an existing one is updated, not refused" % CALC_MODULE)
    r = call("set_breakpoint", {"projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": 4})
    e = assert_error(r, "a blank line between methods")
    assert_error_quality(e, names=["Line 4"],
                         suggests=["EDT places a breakpoint for it on line 5", "lineNumber=5",
                                   "Nothing was set"],
                         ctx="a non-executable line names the line EDT uses")
    assert _calc_breakpoint_lines() == before, "a refused call must not register a breakpoint"
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_missing_module_path_errors_clearly():
    """modulePath/module omitted -> the first guard fires -> "modulePath is
    required" (this guard runs before the lineNumber guard, so omitting both still
    surfaces the modulePath message)."""
    r = call("set_breakpoint", {"projectName": PROJECT, "lineNumber": 2})
    e = assert_error(r, "missing modulePath")
    # AUDIT: names the missing param but offers no next step (no list_modules hint
    # to discover a valid module path). suggests=[] is intentional -> fix-card.
    assert_error_quality(e, names=["modulePath"], suggests=[],
                         ctx="missing modulePath names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_missing_line_number_errors_clearly():
    """lineNumber omitted -> JsonUtils.extractIntArgument defaults to -1 -> the
    "lineNumber must be >= 1" guard fires. modulePath is present so the modulePath
    guard does NOT win first; this isolates the lineNumber guard."""
    r = call("set_breakpoint", {"projectName": PROJECT, "modulePath": CALC_MODULE})
    e = assert_error(r, "missing lineNumber")
    # The message names the offending parameter and the constraint (>= 1).
    # AUDIT: actionable enough (states the >=1 rule) but does not name a sibling
    # tool; the constraint itself is the next step, so suggests=["lineNumber"].
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="missing lineNumber names the param and the >=1 constraint")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_zero_line_number_rejected_at_boundary():
    """Boundary: lineNumber == 0 is below the 1-based minimum -> "lineNumber must
    be >= 1". Guards the exact `lineNumber < 1` boundary (0 must be rejected, not
    coerced to line 1)."""
    r = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": 0,
    })
    e = assert_error(r, "zero lineNumber")
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="zero lineNumber rejected at the >=1 boundary")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_negative_line_number_rejected():
    """A negative lineNumber (-5) is below the minimum -> "lineNumber must be >= 1".
    Confirms a negative value is rejected with the constraint named, not silently
    accepted."""
    r = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": -5,
    })
    e = assert_error(r, "negative lineNumber")
    assert_error_quality(e, names=["lineNumber"], suggests=["lineNumber"],
                         ctx="negative lineNumber rejected at the >=1 boundary")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_extended_breakpoint_validation_refusals_are_actionable():
    """Negative hit counts, orphan hit conditions, and unknown enum literals
    are rejected before any workspace lookup or mutation."""
    negative = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": 2,
        "hitCount": -2,
    })
    error = assert_error(negative, "negative hitCount")
    assert_error_quality(error, names=["hitCount", "-2"],
                         suggests=["positive", "0"],
                         ctx="negative hitCount names the value and clearing rule")

    orphan = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": 2,
        "hitCondition": "MULTIPLIER",
    })
    error = assert_error(orphan, "hitCondition without hitCount")
    assert_error_quality(error, names=["hitCondition", "MULTIPLIER", "hitCount"],
                         suggests=["positive", "omit"],
                         ctx="orphan hitCondition explains the required companion")

    unknown = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": CALC_MODULE, "lineNumber": 2,
        "hitCount": 2, "hitCondition": "AFTER",
    })
    error = assert_error(unknown, "unknown hitCondition")
    assert_error_quality(error, names=["hitCondition", "AFTER"],
                         suggests=["EQUALS", "EQUAL_OR_LESS",
                                   "EQUAL_OR_HIGHER", "MULTIPLIER"],
                         ctx="unknown hitCondition names all exact platform literals")
    assert_no_diff("extended-option refusals must not touch project source")


@e2e_test(tool="set_breakpoint", kind="read")
def test_module_relative_path_without_project_errors_actionably():
    """A module path is relative to a project's src folder, so projectName is
    always required with it: "projectName is required: modulePath is relative to
    the project's src folder". The error names the missing parameter and why."""
    r = call("set_breakpoint", {"modulePath": CALC_MODULE, "lineNumber": 2})
    e = assert_error(r, "module path without projectName")
    assert_error_quality(e, names=["projectName"],
                         suggests=["relative", "src"],
                         ctx="missing projectName for a module path is explained")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_nonexistent_project_errors():
    """A module-relative path with a project that does not exist. File resolution precedes the context wait, so a missing project -> "Module file not found: <module> in project
    <projectName>". The bad project name IS echoed, so the error names the value.
    """
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("set_breakpoint", {
        "projectName": bad, "modulePath": CALC_MODULE, "lineNumber": 2,
    })
    e = assert_error(r, "non-existent project")
    # The downstream not-found branch names BOTH the module and the bad project.
    # suggests=[] — the list_projects discovery tail is a separate change.
    assert_error_quality(e, names=[CALC_MODULE, bad], suggests=[],
                         ctx="non-existent project falls through to module-not-found, naming the project")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_nonexistent_module_in_real_project_errors_and_names_value():
    """A valid, existing project but a module path that does not resolve to any
    file -> after the readiness check passes, file resolution returns null ->
    "Module file not found: <module> in project <projectName>". The bad module
    path AND the project are both named -> a clear, value-naming error."""
    bad_module = "CommonModules/NoSuchModule_e2e/Module.bsl"
    r = call("set_breakpoint", {
        "projectName": PROJECT, "modulePath": bad_module, "lineNumber": 2,
    })
    e = assert_error(r, "non-existent module in a real project")
    assert_error_quality(e, names=[bad_module, PROJECT], suggests=["list_modules"],
                         ctx="module-not-found names the bad module and the project")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="set_breakpoint", kind="read")
def test_absolute_and_network_module_paths_are_refused_by_spelling():
    """An absolute module path - a drive path, one with a leading slash, a network
    share, a device path - is refused before any filesystem or workspace call,
    with or without projectName, naming the value and list_modules."""
    real_module = str((Path(PROJECT_DIR) / "src" / CALC_MODULE).resolve())
    before = _breakpoint_ids()
    forms = [
        real_module,                              # the fixture's own file, absolute
        "C:/no/such/dir/NoSuchModule_e2e.bsl",
        "/CommonModules/Calc/Module.bsl",
        r"\\192.0.2.1\share\Module.bsl",
        "//192.0.2.1/share/Module.bsl",
        r"\\?\C:\no\such\Module.bsl",
        r"\\.\pipe\e2e.bsl",
    ]
    for module in forms:
        for args in ({"projectName": PROJECT, "modulePath": module, "lineNumber": CALC_LINE},
                     {"modulePath": module, "lineNumber": CALC_LINE}):
            r = call("set_breakpoint", args)
            e = assert_error(r, "absolute module path %r" % module)
            assert_error_quality(e, names=[module, "modulePath", "relative"], suggests=["list_modules"],
                                 ctx="an absolute module path is refused by its spelling")
    after = _breakpoint_ids()
    if after != before:
        raise AssertionError("a refused set_breakpoint must create no breakpoint: before %r, after %r"
                             % (sorted(before), sorted(after)))
    assert_no_diff("refused absolute module paths must not touch the project")
