"""
e2e tests for the EDT markers write_module_source returns after a write (#1067, part A).

After a successful write the call waits for EDT to validate the written module and reports, in the frontmatter,
`markerCount` (every marker of the module after the write), `newMarkerCount` (the ones the write added, matched
by checkId + message against the module's markers read just before the write - never by line) and
`markersIncomplete` (+ `markersIncompleteReason`) when the validation was not confirmed finished; the body has
the `New markers` and `Markers` tables. The write is not blocked or rolled back by markers unless
`rejectOnNewMarkers` asks for it (#1067, part B; the tests at the end of this file).

Anti-cheat: every claim is cross-checked against a SEPARATE tool, get_project_errors modulePaths on the same
module - the tool's own report cannot vouch for itself, and a stub that always answered "no markers" or
"everything is new" fails the before/after counts.

Fixture target: CommonModules/Вычисление/Module.bsl (the module test_get_project_errors seeds). A bare identifier
at module level is a hard syntax error, so the marker is deterministic on every EDT version; the orchestrator
resets the fixture before every write test.
"""

import json
import os
import re
import time

from harness import (
    call, assert_ok, assert_contains, assert_error, e2e_test, E2EAssertion, E2ESkip, PROJECT, split_markdown_row,
    poll_disk_path_gone, PROJECT_DIR,
)

MODULE = "CommonModules/\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435/Module.bsl"
BAD = "\nE2eMarkersProbeXyz\n"


def _field(text, key):
    m = re.search(r"\n%s: \"?([^\"\n]*)\"?\n" % re.escape(key), text or "")
    return m.group(1) if m else None


def _table(text, title):
    """The data rows [severity, check, line, message] of the `title (N)` table of a write response."""
    lines = (text or "").splitlines()
    for i, line in enumerate(lines):
        if line.startswith("**%s (" % title):
            rows = []
            header_seen = False
            for row in lines[i + 1:]:
                if not row.strip():
                    if header_seen:
                        break
                    continue
                cells = split_markdown_row(row)
                if len(cells) != 4:
                    break
                if not header_seen:
                    header_seen = True          # | Severity | Check | Line | Message |
                    continue
                if set("".join(cells)) <= set("-: "):
                    continue                    # the | --- | --- | separator row is not a marker
                rows.append(cells)
            return rows
    return []


def _module_errors(module=MODULE):
    """The (checkId, line) rows get_project_errors reports for exactly this module.

    The columns are found by their header names: the detailed format adds Offset/Length/Has docs columns, so a
    fixed column count or position would silently match nothing."""
    r = call("get_project_errors", {"projectName": PROJECT, "modulePaths": [module], "limit": 1000})
    assert_ok(r, "get_project_errors of the module")
    structured = r.structured if isinstance(r.structured, dict) else {}
    text = structured.get("report") if isinstance(structured.get("report"), str) else (r.text or "")
    rows = []
    index = None
    for line in text.splitlines():
        cells = split_markdown_row(line)
        if not cells:
            continue
        if "Module path" in cells and "Check code" in cells and "Line" in cells:
            index = (cells.index("Module path"), cells.index("Check code"), cells.index("Line"))
            continue
        if index is None or set("".join(cells)) <= set("-: ") or len(cells) <= max(index):
            continue
        if cells[index[0]] == module:
            rows.append((cells[index[1]].strip("`"), cells[index[2]]))
    return rows


def _write(mode, must_finish=False, module=MODULE, **args):
    """Writes and returns the response once the markers are confirmed complete.

    A validation that did not finish (validationPending) SKIPS the test with the reason: the contract allows it
    when the workspace-wide build consumes the bounded budget, on a busy stand even for a syntax error. Any
    other incomplete reason is a failure. `must_finish` marks the claims a syntax error proves on the build
    alone; it only changes the skip text, so the test never turns into an empty pass - it either asserts the
    markers or skips with an explicit validationPending.
    """
    r = call("write_module_source", dict({"projectName": PROJECT, "modulePath": module, "mode": mode}, **args))
    assert_ok(r, "write_module_source %s" % mode)
    if _field(r.text, "markersIncomplete") != "false":
        reason = _field(r.text, "markersIncompleteReason")
        if reason == "validationPending":
            raise E2ESkip("EDT did not finish validating the module within the budget (%s)%s"
                          % (reason, "; a syntax error is normally seen on the build alone, so the stand is busy"
                             if must_finish else ""))
        raise E2EAssertion("the validation of a plain write must be confirmed; markersIncomplete=%s reason=%s:\n%s"
                           % (_field(r.text, "markersIncomplete"), reason, r.text[:800]))
    return r


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_write_that_adds_a_syntax_error_reports_it_as_a_new_marker():
    """Scenarios A and F: the added marker is in newMarkers and agrees with get_project_errors."""
    before = _module_errors()
    r = _write("append", must_finish=True, source=BAD)
    new_rows = _table(r.text, "New markers")
    if not new_rows:
        raise E2EAssertion("a syntax error was written but no New markers table came back:\n%s" % r.text[:800])
    count = int(_field(r.text, "markerCount"))
    new_count = int(_field(r.text, "newMarkerCount"))
    if new_count != len(new_rows) or new_count < 1:
        raise E2EAssertion("newMarkerCount %d does not match the %d rows of the table" % (new_count, len(new_rows)))
    after = _module_errors()
    if count != len(after):
        raise E2EAssertion("markerCount %d disagrees with get_project_errors (%d rows):\n%s" % (count, len(after), r.text[:800]))
    if count != len(before) + new_count:
        raise E2EAssertion("markers before %d + new %d != markers after %d" % (len(before), new_count, count))
    reported = {check for check, _ in after}
    for row in new_rows:
        if row[1] not in reported:
            raise E2EAssertion("the new marker %r is not among get_project_errors' checks %s" % (row[1], sorted(reported)))
    assert_contains(r.text, "EDT validation of the written module finished: %d markers (%d new)." % (count, new_count),
                    "the closing sentence")
    # The write was not blocked: the text is in the module.
    read = call("read_module_source", {"projectName": PROJECT, "modulePath": MODULE})
    assert_ok(read, "read the module back")
    assert_contains(read.text, "E2eMarkersProbeXyz", "the write landed in spite of the marker")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_write_that_fixes_the_marker_has_no_new_markers_and_fewer_markers():
    """Scenario C."""
    seeded = _write("append", source=BAD)
    seeded_count = int(_field(seeded.text, "markerCount"))
    if int(_field(seeded.text, "newMarkerCount")) < 1:
        raise E2EAssertion("the seeding write produced no new marker:\n%s" % seeded.text[:800])
    fixed = _write("searchReplace", oldSource="E2eMarkersProbeXyz\n", source="// fixed\n")
    if _field(fixed.text, "newMarkerCount") != "0":
        raise E2EAssertion("a write that only fixes a marker must add none:\n%s" % fixed.text[:800])
    if _table(fixed.text, "New markers"):
        raise E2EAssertion("a New markers table came back for a fixing write:\n%s" % fixed.text[:800])
    fixed_count = int(_field(fixed.text, "markerCount"))
    if fixed_count >= seeded_count:
        raise E2EAssertion("markers did not drop after the fix: %d -> %d" % (seeded_count, fixed_count))
    if fixed_count != len(_module_errors()):
        raise E2EAssertion("markerCount %d disagrees with get_project_errors" % fixed_count)


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_harmless_write_does_not_turn_the_modules_old_markers_into_new_ones():
    """A line inserted BEFORE the marker shifts its line; matching by checkId + message still sees nothing new."""
    seeded = _write("append", must_finish=True, source=BAD)   # the module now has a marker of its own
    if int(_field(seeded.text, "newMarkerCount")) < 1:
        raise E2EAssertion("the seeding write produced no marker, so the test would prove nothing:\n%s"
                           % seeded.text[:800])
    before = _module_errors()
    if not before:
        raise E2EAssertion("get_project_errors shows no marker of the module after the seeding write, which "
                           "reported %s:\n%s" % (_field(seeded.text, "markerCount"), seeded.text[:800]))
    r = _write("searchReplace", oldSource="E2eMarkersProbeXyz\n",
               source="// shifts the marker down\nE2eMarkersProbeXyz\n")
    after = _module_errors()
    if sorted(int(line) for _, line in before) == sorted(int(line) for _, line in after):
        raise E2EAssertion("the inserted line did not move the old marker (%s -> %s): the test proves nothing about "
                           "matching without a line number" % (before, after))
    if _field(r.text, "newMarkerCount") != "0":
        raise E2EAssertion("a comment-only write reported new markers:\n%s" % r.text[:800])
    if int(_field(r.text, "markerCount")) != len(before):
        raise E2EAssertion("markerCount %s != %d markers before the write" % (_field(r.text, "markerCount"), len(before)))


CALC = "CommonModules/Calc/Module.bsl"
SECOND_ADD = "\n\u0424\u0443\u043d\u043a\u0446\u0438\u044f add(A, B)\n\t\u0412\u043e\u0437\u0432\u0440\u0430\u0442 0;\n" \
             "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n"


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_validation_marker_that_is_not_a_syntax_error_is_reported_as_new():
    """A validation CHECK, not the parser: a second declaration of Add (forced with skipSyntaxCheck) is marked
    by EDT's validator after the build (check bsl-legacy-check-method-names-are-unique on EDT 2026.2)."""
    r = _write("append", module=CALC, skipSyntaxCheck=True, source=SECOND_ADD)
    checks = [row[1] for row in _table(r.text, "New markers")]
    if "bsl-legacy-check-method-names-are-unique" not in checks:
        raise E2EAssertion("the validation finished but New markers has no method-names-are-unique check (got %s):\n%s"
                           % (checks, r.text[:800]))
    reported = {check for check, _ in _module_errors(CALC)}
    if "bsl-legacy-check-method-names-are-unique" not in reported:
        raise E2EAssertion("get_project_errors does not report the check the write called new: %s" % sorted(reported))


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_await_markers_false_returns_without_reading_markers():
    r = call("write_module_source", {"projectName": PROJECT, "modulePath": MODULE, "mode": "append",
                                     "source": BAD, "awaitMarkers": False})
    assert_ok(r, "write with awaitMarkers=false")
    assert_contains(r.text, "markersSkipped: true", "the response says the markers were skipped")
    for key in ("markerCount", "newMarkerCount", "markersIncomplete"):
        if _field(r.text, key) is not None:
            raise E2EAssertion("%s must be absent when awaitMarkers=false:\n%s" % (key, r.text[:800]))


# ---------------------------------------------------------------------------------------------------------------
# rejectOnNewMarkers (#1067, part B): the write is undone when it adds markers at the chosen level or higher.
# Every claim is checked by another tool: read_module_source (the hash and the text), get_project_errors (the
# markers) and the disk (a removed new module and its folder).
# ---------------------------------------------------------------------------------------------------------------

_ERROR_CLASS = ("ERRORS", "BLOCKER", "CRITICAL")
# A parser error (org.eclipse.xtext.diagnostics.Diagnostic.Syntax, severity ERRORS). The bare identifier of BAD is
# only MAJOR (library-module + simple-statement checks), below the `errors` level, so it cannot prove a rejection.
# skipSyntaxCheck keeps the plugin's own pre-write check out of the way: the point is EDT's marker after the write.
PARSE_ERROR = "\n\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 E2eMarkersProbeXyz()\n\t\u0410 = (1 + ;\n" \
              "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n"
_HASH = r'contentHash:\s*"?([0-9a-f]{16})"?'


def _read(module=MODULE):
    r = call("read_module_source", {"projectName": PROJECT, "modulePath": module})
    assert_ok(r, "read_module_source")
    m = re.search(_HASH, r.text or "")
    if not m:
        raise E2EAssertion("read_module_source carries no contentHash:\n%s" % (r.text or "")[:600])
    return m.group(1), r.text


def _raw(module=MODULE):
    """The module file's RAW bytes on disk (BOM, CRLF and every other byte as stored): read_module_source's hash
    normalizes the text, so only these prove "byte for byte"."""
    with open(os.path.join(PROJECT_DIR, "src", *module.split("/")), "rb") as f:
        return f.read()


def _assert_raw_unchanged(before, module=MODULE, ctx="the module"):
    after = _raw(module)
    if after != before:
        raise E2EAssertion("%s is not byte for byte as before the rejected write: %d bytes before, %d after, first "
                           "difference at byte %d" % (ctx, len(before), len(after), next(
                               (i for i, (a, b) in enumerate(zip(before, after)) if a != b), min(len(before), len(after)))))


def _reject(mode, level, module=MODULE, **args):
    """A write with rejectOnNewMarkers=level. A kept write whose check could not decide because the validation was
    still pending SKIPS the test (the contract allows it on a busy stand); anything else is returned."""
    r = call("write_module_source", dict({"projectName": PROJECT, "modulePath": module, "mode": mode,
                                          "rejectOnNewMarkers": level}, **args))
    if not r.is_error and _field(r.text, "newMarkerCheck") == "undecided":
        reason = _field(r.text, "newMarkerCheckReason")
        incomplete = _field(r.text, "markersIncompleteReason")
        if reason == "markersIncomplete" and incomplete == "validationPending":
            raise E2ESkip("EDT did not finish validating the module within the budget; the check could not decide")
        raise E2EAssertion("the check did not decide (%s / %s) on a plain write:\n%s" % (reason, incomplete, r.text[:800]))
    return r


def _error_json(r):
    """The JSON error payload of a refused call."""
    assert_error(r, "the write was expected to be refused")
    if isinstance(r.structured, dict) and "error" in r.structured:
        return r.structured
    try:
        return json.loads(r.text)
    except ValueError:
        raise E2EAssertion("the refusal is not a JSON payload:\n%s" % (r.text or "")[:600])


def _checks(module=MODULE):
    return sorted(check for check, _ in _module_errors(module))


def _wait_checks(expected, module=MODULE, timeout=30):
    """EDT re-validates the restored text in the background: poll until the module's checks equal `expected`."""
    deadline = time.time() + timeout
    got = _checks(module)
    while got != expected and time.time() < deadline:
        time.sleep(1.0)
        got = _checks(module)
    if got != expected:
        raise E2EAssertion("the module's markers did not return to %s within %ds (now %s)" % (expected, timeout, got))


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_on_errors_undoes_a_write_that_adds_a_syntax_error():
    """Scenarios B and F: a rejected write leaves the module byte for byte as it was."""
    before_hash, _ = _read()
    before_raw = _raw()
    before_checks = _checks()
    r = _reject("append", "errors", skipSyntaxCheck=True, source=PARSE_ERROR)
    data = _error_json(r)
    if data.get("status") != "rejected" or data.get("rollback") != "done":
        raise E2EAssertion("expected a rejected write with a done rollback:\n%s" % json.dumps(data)[:800])
    if "mutationCommitted" in data:
        raise E2EAssertion("a proven rollback must not claim mutationCommitted:\n%s" % json.dumps(data)[:800])
    if data.get("contentHash") != before_hash:
        raise E2EAssertion("the answer's contentHash %s is not the module's hash before the call %s"
                           % (data.get("contentHash"), before_hash))
    rows = data.get("newMarkers") or []
    if not rows or data.get("rejectingMarkerCount", 0) < 1 or not any(row.get("severity") in _ERROR_CLASS for row in rows):
        raise E2EAssertion("the rejection names no marker of the error class:\n%s" % json.dumps(data)[:800])
    after_hash, text = _read()
    if after_hash != before_hash:
        raise E2EAssertion("the module's hash is not back to %s (%s)" % (before_hash, after_hash))
    if "E2eMarkersProbeXyz" in text:
        raise E2EAssertion("the rejected text is still in the module")
    _assert_raw_unchanged(before_raw, ctx="the module after the rejected append")
    _wait_checks(before_checks)


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_on_all_catches_a_marker_below_the_error_class_and_errors_keeps_it():
    """Scenario: a validation CHECK (not the parser). At `all` the second Add is rejected; the severity the
    stand reports for it decides the second half: below the error class `errors` keeps the same write."""
    before_hash, _ = _read(CALC)
    before_raw = _raw(CALC)
    r = _reject("append", "all", module=CALC, skipSyntaxCheck=True, source=SECOND_ADD)
    data = _error_json(r)
    if data.get("status") != "rejected":
        raise E2EAssertion("rejectOnNewMarkers=all kept a write that adds a marker:\n%s" % json.dumps(data)[:800])
    rows = [row for row in data.get("newMarkers") or [] if row.get("checkId") == "bsl-legacy-check-method-names-are-unique"]
    if not rows:
        raise E2EAssertion("the rejection does not name method-names-are-unique:\n%s" % json.dumps(data)[:800])
    if _read(CALC)[0] != before_hash:
        raise E2EAssertion("the module is not back to its text before the rejected write")
    _assert_raw_unchanged(before_raw, CALC, "the module after the write rejected at all")
    if rows[0].get("severity") in _ERROR_CLASS:
        return  # the stand rates the check as an error: `errors` would reject it too, nothing more to prove
    kept = _reject("append", "errors", module=CALC, skipSyntaxCheck=True, source=SECOND_ADD)
    assert_ok(kept, "the same write at errors, below its severity")
    assert_contains(kept.text, "newMarkerCheck: passed", "the check passed")
    if _read(CALC)[0] == before_hash:
        raise E2EAssertion("a write that passed the check is not in the module")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_on_all_keeps_a_harmless_write():
    """Scenario C: no new marker, so nothing is undone."""
    r = _reject("append", "all", source="\n// harmless comment\n")
    assert_ok(r, "a harmless write at all")
    assert_contains(r.text, "newMarkerCheck: passed", "the check passed")
    assert_contains(r.text, "rejectOnNewMarkers: all", "the level is echoed")
    assert_contains(r.text, "rejectOnNewMarkersSource: parameter", "the source is echoed")
    _, text = _read()
    assert_contains(text, "harmless comment", "the write is in the module")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_removes_a_new_module_and_the_folder_it_created():
    module = "CommonModules/E2E1067New/Module.bsl"
    r = _reject("replace", "errors", module=module, skipSyntaxCheck=True, source=PARSE_ERROR.lstrip("\n"))
    data = _error_json(r)
    if data.get("status") != "rejected" or data.get("rollback") != "done" or data.get("newFile") is not True:
        raise E2EAssertion("expected a rejected new module:\n%s" % json.dumps(data)[:800])
    if "contentHash" in data:
        raise E2EAssertion("a removed new module has no contentHash:\n%s" % json.dumps(data)[:800])
    poll_disk_path_gone("src/" + module, ctx="the rejected new module")
    poll_disk_path_gone("src/CommonModules/E2E1067New", ctx="the folder the rejected write created")
    read = call("read_module_source", {"projectName": PROJECT, "modulePath": module})
    if not read.is_error:
        raise E2EAssertion("the rejected new module can still be read:\n%s" % (read.text or "")[:400])


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_works_for_a_method_targeted_mode_too():
    """Every mode takes the same locked write: a replaceAll that adds a marker is undone like an append."""
    seeded = call("write_module_source", {"projectName": PROJECT, "modulePath": MODULE, "mode": "append",
                                          "source": "\n// e2e-seed-1067\n", "awaitMarkers": False})
    assert_ok(seeded, "seed a comment")
    before_hash, _ = _read()
    before_raw = _raw()
    r = _reject("searchReplace", "errors", oldSource="// e2e-seed-1067", skipSyntaxCheck=True,
                source=PARSE_ERROR.strip("\n"))
    data = _error_json(r)
    if data.get("status") != "rejected" or data.get("rollback") != "done":
        raise E2EAssertion("expected a rejected searchReplace:\n%s" % json.dumps(data)[:800])
    after_hash, text = _read()
    if after_hash != before_hash or "e2e-seed-1067" not in text or "E2eMarkersProbeXyz" in text:
        raise E2EAssertion("the module is not back to its text before the rejected searchReplace")
    _assert_raw_unchanged(before_raw, ctx="the module after the rejected searchReplace")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_arguments_are_refused_before_anything_is_written():
    before_hash, _ = _read()
    r = call("write_module_source", {"projectName": PROJECT, "modulePath": MODULE, "mode": "append", "source": BAD,
                                     "rejectOnNewMarkers": "errors", "awaitMarkers": False})
    err = assert_error(r, "an explicit level without awaitMarkers")
    assert_contains(err, "awaitMarkers=true", "the error names the needed setting")
    bogus = call("write_module_source", {"projectName": PROJECT, "modulePath": MODULE, "mode": "append",
                                         "source": BAD, "rejectOnNewMarkers": "bogus"})
    err = assert_error(bogus, "an unknown level")
    assert_contains(err, "'none', 'errors', 'major', 'all'", "the error lists the values")
    if _read()[0] != before_hash:
        raise E2EAssertion("a refused call changed the module")
