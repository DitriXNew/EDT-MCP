"""
e2e tests for remove_breakpoint (kind: read).

remove_breakpoint deletes a previously-set 1C BSL line breakpoint, EITHER by its
marker id (breakpointId, returned by set_breakpoint) OR by (projectName + fqn
[+ moduleType] + lineNumber) coordinates; type and kind tokens are bilingual. It is a JSON tool (getResponseType() == JSON), so the
payload lands in r.structured:
  - success: {"success": true,  "removed": <bool>}
  - error  : {"success": false, "error": "<message>"}   (surfaced as r.is_error
             via McpProtocolHandler.isJsonErrorPayload; r.error_text() reads
             structured.error)

ENVIRONMENT NOTE — this is a DEBUG tool, but it does NOT need a running session.
Eclipse line breakpoints live in the EDT WORKSPACE (the org.eclipse.debug
breakpoint manager / project markers), NOT in the git-tracked TestConfiguration
source tree. So remove_breakpoint genuinely WORKS here without any launch /
infobase: we set a real breakpoint on CommonModule.Calc via the sibling
set_breakpoint tool, then remove it and assert the REAL success contract. Because
breakpoints are workspace markers, NONE of this touches the project source —
assert_no_diff() holds on EVERY test (a debug tool that mutated project files would
be a bug, and that guardrail catches it).

execute() control flow (RemoveBreakpointTool.java), in order:
  1. breakpointId = extractLong("breakpointId", -1). If breakpointId > 0 ->
     removeBreakpointById(id): scans the breakpoint manager, removes the marker
     whose id matches; returns removed=true if found, removed=false otherwise
     (a NON-existent id is a benign success with removed=false, NOT an error).
  2. else (id <= 0): require fqn non-empty AND lineNumber >= 1, else -> error
     "Provide either breakpointId or fqn (with moduleType) and lineNumber."
  3. projectName is required with them; the address is resolved by the shared
     reader (unknown owner, foreign kind, missing project are its refusals); a
     module whose file was never written holds no breakpoint -> removed=false.
  4. else removeBreakpointAt(file, line): removed=true if a matching line breakpoint
     existed, removed=false otherwise (benign success).

Fixture inventory used (TestConfiguration):
  CommonModule.Calc — Function Add lines 1-3, Procedure Test lines 5-7; line 2
  ("Возврат A + B;") is a valid breakpointable body line.
  CommonModule.Вычисление — line 2 ("Возврат 1;"), a Cyrillic Name.
"""

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    e2e_test,
    PROJECT,
)

CALC_FQN = "CommonModule.Calc"


def _set_bp(line, fqn=CALC_FQN):
    """Set a real breakpoint on line `line` of a common module; return (breakpointId, structured)."""
    r = call("set_breakpoint", {"projectName": PROJECT, "fqn": fqn, "lineNumber": line})
    assert_ok(r, "precondition: set_breakpoint on Calc:%d" % line)
    sc = r.structured or {}
    bp_id = sc.get("breakpointId")
    return bp_id, sc


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH — breakpoints work WITHOUT a debug session (workspace markers)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="remove_breakpoint", kind="read")
def test_remove_by_coordinates_removes_the_breakpoint():
    """Set a breakpoint on Calc:2, then remove it by (project+module+line).

    The success contract is structured.removed == True (a real breakpoint WAS
    present and got deleted). A broken tool that no-ops, errors, or fails to find
    the just-set breakpoint would return removed=False / is_error -> this fails.
    Removing again must report removed=False (nothing left), proving the first
    call actually deleted it rather than reporting a constant True.
    """
    _set_bp(2)

    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 2})
    assert_ok(r, "remove existing breakpoint by coordinates")
    sc = r.structured or {}
    if sc.get("removed") is not True:
        raise AssertionError("expected removed=True for an existing breakpoint, got: %r" % sc)

    # Idempotency / mutation-proof: the breakpoint is now gone -> a second remove
    # at the SAME coordinates must report removed=False (not a constant True).
    r2 = call("remove_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "moduleType": "Module",
                                    "lineNumber": 2})
    assert_ok(r2, "second remove at the same coordinates")
    sc2 = r2.structured or {}
    if sc2.get("removed") is not False:
        raise AssertionError("expected removed=False after the breakpoint was already "
                             "removed, got: %r" % sc2)

    assert_no_diff("breakpoints are workspace markers; project source must be untouched")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_remove_by_russian_coordinates_on_a_cyrillic_name():
    """Set a breakpoint on the Cyrillic-named CommonModule.Вычисление, then remove it by coordinates spelled
    with Russian type and kind tokens. The pair set_breakpoint answers is canonical English with the Name as
    the model spells it, and the Russian spelling addresses the same module."""
    _, sc = _set_bp(2, "ОбщийМодуль.Вычисление")
    if sc.get("fqn") != "CommonModule.Вычисление" or sc.get("moduleType") != "Module":
        raise AssertionError("set_breakpoint must answer the canonical pair, got: %r" % sc)
    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": "ОбщийМодуль.Вычисление",
                                   "moduleType": "Модуль", "lineNumber": 2})
    assert_ok(r, "remove by Russian coordinates")
    if (r.structured or {}).get("removed") is not True:
        raise AssertionError("expected removed=True by the Russian spelling, got: %r" % r.structured)
    assert_no_diff("breakpoints are workspace markers; project source must be untouched")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_remove_by_breakpoint_id_round_trip():
    """set_breakpoint returns a breakpointId; remove_breakpoint must consume it.

    This exercises the breakpointId>0 branch (removeBreakpointById) end-to-end:
    the id minted by the sibling tool must round-trip to a successful removal
    (removed=True). A resolver that ignored breakpointId or matched the wrong
    marker would return removed=False here.
    """
    bp_id, _ = _set_bp(2)
    if not isinstance(bp_id, (int, float)) or bp_id <= 0:
        raise AssertionError("precondition: set_breakpoint must return a positive "
                             "breakpointId, got: %r" % bp_id)

    r = call("remove_breakpoint", {"breakpointId": bp_id})
    assert_ok(r, "remove by breakpointId")
    sc = r.structured or {}
    if sc.get("removed") is not True:
        raise AssertionError("expected removed=True removing by the minted breakpointId "
                             "%r, got: %r" % (bp_id, sc))

    assert_no_diff("remove by id must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_remove_nonexistent_coordinate_is_benign_false():
    """Removing a coordinate where NO breakpoint is set is a benign success.

    The file exists and the line is valid, but no breakpoint was placed there, so
    removeBreakpointAt finds nothing -> removed=False, success (NOT an error). This
    pins the "nothing to remove" contract: it must NOT error, and must NOT report a
    spurious removed=True. (Use line 3 — never set in this test — for isolation.)
    """
    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "lineNumber": 3})
    assert_ok(r, "remove where no breakpoint exists")
    sc = r.structured or {}
    if sc.get("removed") is not False:
        raise AssertionError("expected benign removed=False when no breakpoint exists "
                             "at the coordinate, got: %r" % sc)
    assert_no_diff("a no-op remove must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_remove_nonexistent_id_is_benign_false():
    """breakpointId>0 but no marker has that id -> removeBreakpointById returns false.

    A large, never-minted id takes the breakpointId>0 branch and finds no matching
    marker, so the contract is a benign success removed=False — NOT an error and NOT
    a spurious True. Distinguishes "id branch, nothing matched" from the coordinate
    branch and from the error paths.
    """
    r = call("remove_breakpoint", {"breakpointId": 999999999})
    assert_ok(r, "remove by a non-existent breakpointId")
    sc = r.structured or {}
    if sc.get("removed") is not False:
        raise AssertionError("expected benign removed=False for a non-existent "
                             "breakpointId, got: %r" % sc)
    assert_no_diff("an unmatched id remove must not touch the project source")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX — missing params, invalid coords, branch boundaries
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="remove_breakpoint", kind="read")
def test_no_arguments_errors_clearly():
    """No breakpointId, no module, no lineNumber -> the "Provide either ..." guard.

    With every selector absent, neither the id branch (id<=0) nor the coordinate
    branch (module empty / line<1) is satisfiable, so execute() returns the
    actionable usage error naming BOTH ways to call the tool.
    """
    r = call("remove_breakpoint", {})
    e = assert_error(r, "no selectors provided")
    # The message lists both selectors (breakpointId AND fqn+lineNumber) — it
    # both names the missing inputs and tells you exactly how to retry. Good error.
    assert_error_quality(e, names=["breakpointId"],
                         suggests=["fqn", "lineNumber", "list_breakpoints"],
                         ctx="empty call must point at both ways to identify a breakpoint")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_module_without_line_errors_clearly():
    """Coordinate branch with fqn but NO lineNumber (defaults to -1 < 1).

    A half-specified coordinate must not silently remove "line 0" or the whole
    module — it hits the same "Provide either ..." guard. Confirms lineNumber is a
    hard requirement of the coordinate path.
    """
    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN})
    e = assert_error(r, "fqn without lineNumber")
    assert_error_quality(e, names=["breakpointId"],
                         suggests=["fqn", "lineNumber", "list_breakpoints"],
                         ctx="fqn alone is incomplete; the guard must demand a line")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_line_without_module_errors_clearly():
    """Coordinate branch with lineNumber but NO module (module empty).

    A line without a module cannot resolve a file; the tool must reject it via the
    "Provide either ..." guard rather than NPE or guess a module.
    """
    r = call("remove_breakpoint", {"projectName": PROJECT, "lineNumber": 2})
    e = assert_error(r, "lineNumber without fqn")
    assert_error_quality(e, names=["breakpointId"],
                         suggests=["fqn", "lineNumber", "list_breakpoints"],
                         ctx="lineNumber alone is incomplete; the guard must demand a module")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_nonexistent_module_owner_errors_and_names_value():
    """Coordinate branch, lineNumber valid, but the owner does not exist: the shared refusal names the fqn and
    the listing tool. A resolver that returned a generic failure (or silently removed_false) would fail this."""
    bad = "CommonModule.NoSuchModule_ZZZ"
    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": bad, "lineNumber": 2})
    e = assert_error(r, "non-existent module owner")
    assert_error_quality(e, names=[bad], suggests=["get_metadata_objects"],
                         ctx="an unknown owner is named with the listing tool")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_foreign_kind_is_refused_with_the_owners_kinds():
    """A common module has only Module; ObjectModule is refused naming the owner's kinds."""
    r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": CALC_FQN, "moduleType": "ObjectModule",
                                   "lineNumber": 2})
    e = assert_error(r, "foreign module kind")
    assert_error_quality(e, names=["'CommonModule.Calc' has no ObjectModule"], suggests=["its modules: Module"],
                         ctx="a foreign kind names the owner's kinds")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_module_without_project_errors():
    """Coordinate branch, fqn + lineNumber, but NO projectName: the module is never resolved against some
    default project (which would be a cross-project leak)."""
    r = call("remove_breakpoint", {"fqn": CALC_FQN, "lineNumber": 2})
    e = assert_error(r, "module without projectName")
    assert_error_quality(e, names=["projectName"], suggests=["resolved in that project"],
                         ctx="a module needs projectName to resolve")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_old_path_arguments_and_paths_as_fqn_are_refused():
    """modulePath / module are no longer parameters: dispatch refuses them as unknown arguments. A path passed
    as fqn is no metadata address."""
    for key in ("modulePath", "module"):
        r = call("remove_breakpoint", {"projectName": PROJECT, key: "CommonModules/Calc/Module.bsl",
                                       "lineNumber": 2})
        e = assert_error(r, "old %s argument" % key)
        assert_error_quality(e, names=["Unknown argument '%s'" % key], suggests=["fqn", "moduleType"],
                             ctx="an old path argument is refused as unknown")
    for path in ("CommonModules/Calc/Module.bsl", "C:/no/such/Module.bsl", r"\\192.0.2.1\share\Module.bsl"):
        r = call("remove_breakpoint", {"projectName": PROJECT, "fqn": path, "lineNumber": 2})
        e = assert_error(r, "a path as fqn %r" % path)
        assert_error_quality(e, names=["fqn"], suggests=[], ctx="a path is no metadata object address")
    assert_no_diff("a rejected call must not touch the project source")


@e2e_test(tool="remove_breakpoint", kind="read")
def test_breakpoint_id_zero_falls_through_to_coordinate_guard():
    """Boundary: breakpointId == 0 is NOT > 0, so it does NOT take the id branch.

    With breakpointId=0 and no coordinate, execute() must fall through to the
    coordinate branch and fail the "Provide either ..." guard (rather than treat 0
    as a real id and scan/return removed=false). Pins the `breakpointId > 0`
    threshold: a regression to `>= 0` would wrongly take the id branch and SUCCEED
    here with removed=False, which this rejects by requiring is_error.
    """
    r = call("remove_breakpoint", {"breakpointId": 0})
    e = assert_error(r, "breakpointId=0 must not be treated as a real id")
    assert_error_quality(e, names=["breakpointId"],
                         suggests=["fqn", "lineNumber", "list_breakpoints"],
                         ctx="id 0 falls through to the coordinate guard")
    assert_no_diff("a rejected call must not touch the project source")
