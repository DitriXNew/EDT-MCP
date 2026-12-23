"""
e2e tests for get_event_log (kind: read).

WHAT THE TOOL DOES
------------------
get_event_log reads a 1C infobase event log (журнал регистрации) WITHOUT a running
1C session, by parsing the raw legacy-text log files (a 1Cv8.lgf references dictionary
plus dated *.lgp record partitions, "ver 2.0" format). The log directory is resolved
reflectively from projectName (+ optional applicationId) for a FILE infobase, or passed
directly via logDir (an offline copy / SERVER-mode). Filters: from/to period, user,
event, eventContains, severity, commentContains, metadataContains, session; paginated
(limit/offset/order).

RESPONSE SHAPE
--------------
JSON tool (getResponseType() == JSON); payload in r.structured:
  success:  {"success": true, "resolvedLogDir", "infobaseType", "format",
             "matched", "scanned", "returned", "limit", "offset", "truncated",
             "newestEventIso",                              # when a record was decoded
             "logModifiedIso",                              # whenever a *.lgp exists
             "skippedRecords", "incompleteTail", "warnings": [...],  # only when non-zero/true/non-empty
             "events": [{"date","severity","severityPresentation","user","computer",
                         "application","event","comment","metadata",
                         "metadataUuid","session","data"}]}
  error:    {"success": false, "error": "..."}

CI STRATEGY
-----------
The negative matrix is CI-safe: those branches validate/resolve BEFORE reading any log
(no live infobase, no real 1Cv8Log needed) and are the primary assertions here. A REAL
query needs an actual 1Cv8Log directory, so it is gated behind EDT_MCP_EVENT_LOG_DIR
(a path to a text-format 1Cv8Log) and SKIPPED otherwise — an attended/live check.

The #1052 staleness/incompleteness diagnostics (newestEventIso, warnings, incompleteTail,
skippedRecords) need a log with a controlled end; no fixture log exists in CI, so they are
covered by unit tests (EventLogReaderTest, GetEventLogToolTest) and only sanity-checked live here.

get_event_log is read-only and never writes the project tree: assert_no_diff() on all
CI-safe paths.
"""

import os
import tempfile

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    E2ESkip,
    PROJECT,
    TESTS_PROJECT,
    rooted,
)

NONEXISTENT_PROJECT = "NoSuchProject_gel_zzz"


# ──────────────────────────────────────────────────────────────────────────────
# CONTRACT / NEGATIVE (CI-safe — validated/resolved before any log is read)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_event_log", kind="read")
def test_missing_project_and_logdir_errors_with_hint():
    """Neither projectName nor logDir -> the tool cannot locate a log; it errors up front,
    names both ways to satisfy the requirement, and steers to list_projects."""
    r = call("get_event_log", {})
    err = assert_error(r, "missing projectName and logDir")
    assert_error_quality(err, names=["projectName", "logDir"], suggests=["list_projects"],
                         ctx="missing project/logDir must name both parameters and steer to list_projects")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_invalid_order_is_rejected_actionably():
    """order is a closed set {date_asc, date_desc}; an out-of-set value is rejected up front
    (before the log is located/read), echoing the bad value AND enumerating the valid set.
    A logDir is supplied only to pass the earlier project/logDir guard."""
    bad = "sideways_e2e"
    missing = rooted(os.path.join(tempfile.gettempdir(), "no_such_1cv8log_e2e"))
    r = call("get_event_log", {"logDir": missing, "order": bad})
    err = assert_error(r, "out-of-set order")
    assert_error_quality(err, names=[bad], suggests=["date_asc", "date_desc"],
                         ctx="invalid order echoes the bad value and lists the valid tokens")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_unknown_severity_is_refused_instead_of_matching_nothing():
    """A plural severity used to match no record and read as an empty log; it is refused up front,
    echoing the value and naming the accepted words."""
    missing = rooted(os.path.join(tempfile.gettempdir(), "no_such_1cv8log_e2e"))
    r = call("get_event_log", {"logDir": missing, "severity": ["Error", "Warnings"]})
    err = assert_error(r, "unknown severity")
    assert_error_quality(err, names=["Invalid severity: 'Warnings'"],
                         suggests=["Information/Warning/Error/Note"],
                         ctx="unknown severity echoes the value and lists the accepted words")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_missing_rooted_logdir_is_named_by_its_root():
    """A logDir inside a root that does not exist: the refusal names it in root form, never the folder."""
    folder = os.path.realpath(os.path.join(tempfile.gettempdir(), "no_such_1cv8log_rooted_e2e"))
    r = call("get_event_log", {"logDir": rooted(folder)})
    err = assert_error(r, "missing rooted logDir")
    assert_error_quality(err, names=["No event log directory at '%s'" % rooted(folder)],
                         suggests=["Pass logDir"])
    assert_not_contains(err, folder, "the refusal must not print the absolute folder")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_zone_suffix_and_reversed_period_are_refused():
    """A UTC bound used to be compared with the log's local time and a reversed period read as an
    empty log; both are refused up front, before the log is located."""
    missing = rooted(os.path.join(tempfile.gettempdir(), "no_such_1cv8log_e2e"))
    r = call("get_event_log", {"logDir": missing, "from": "2026-04-01T09:00:00Z"})
    err = assert_error(r, "zone suffix in from")
    assert_error_quality(err, names=["Invalid from: '2026-04-01T09:00:00Z'"], suggests=["local time"],
                         ctx="a zone suffix is refused and the expected form is named")
    r = call("get_event_log", {"logDir": missing, "from": "2026-04-02", "to": "2026-04-01"})
    err = assert_error(r, "from after to")
    assert_error_quality(err, names=["from '2026-04-02' is after to '2026-04-01'"], suggests=["Swap"],
                         ctx="a reversed period is refused")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_nonexistent_project_errors_with_hint():
    """A non-existent project cannot resolve a log directory -> a 'not found' error that names
    the bad value and points at list_projects (the reflective locator uses ProjectContext)."""
    r = call("get_event_log", {"projectName": NONEXISTENT_PROJECT})
    err = assert_error(r, "nonexistent project")
    assert_error_quality(err, names=[NONEXISTENT_PROJECT], suggests=["list_projects"],
                         ctx="nonexistent project is named in the not-found error")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="get_event_log", kind="read")
def test_extension_project_resolves_to_its_base_project_like_get_applications():
    """An extension project owns no infobase; get_applications resolves it to the base project's
    and get_event_log must as well (issue #1056). The fixtures have no infobase application, so
    the CI-safe branch is the refusal: it names the BASE project and what was not read, instead of
    "No infobase applications found in project '<extension>'"."""
    listed = call("get_applications", {"projectName": TESTS_PROJECT})
    assert_ok(listed, "get_applications on the extension fixture")
    if (listed.structured or {}).get("applications"):
        # An infobase exists in this environment: the log may be unreadable for other reasons
        # (server infobase, no log yet), so only the resolution echo is pinned when it succeeds.
        r = call("get_event_log", {"projectName": TESTS_PROJECT, "limit": 1})
        if r.is_error:
            # The log may be unreadable for environment reasons (server infobase, no log yet), but
            # such a refusal must still say it was reached through the base project, and must not
            # be the extension's own empty application list.
            e = assert_error(r, "extension project with an inherited application")
            assert_not_contains(e, "No infobase applications found",
                                "the extension's own empty list is not the cause")
            sc = r.structured
            if isinstance(sc, dict) and sc.get("inheritedFromProject") not in (None, PROJECT):
                raise AssertionError("a refusal must name the base project it used: %r" % sc)
            return
        if (r.structured or {}).get("inheritedFromProject") != PROJECT:
            raise AssertionError("a log read through an extension must name its base project: %r"
                                 % r.structured)
        return
    r = call("get_event_log", {"projectName": TESTS_PROJECT})
    e = assert_error(r, "extension project with no inherited application")
    # The extension's own name contains the base name as a substring, so the BASE project is
    # pinned by its quoted form in the refusal's own wording.
    assert_contains(e, "base project '%s'" % PROJECT, "the refusal names the base project")
    assert_contains(e, "No event log was read", "the refusal says nothing was read")
    assert_not_contains(e, "No infobase applications found",
                        "the extension's own empty list is not the cause")
    assert_no_diff("a rejected call must not touch the fixture")


# ──────────────────────────────────────────────────────────────────────────────
# LIVE / ATTENDED — a real query against an actual 1Cv8Log directory
# (gated: set EDT_MCP_EVENT_LOG_DIR to a text-format 1Cv8Log path to run)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_event_log", kind="read")
def test_live_query_returns_events_from_a_real_log():
    """Point logDir at a real text-format 1Cv8Log and read a small page. Asserts the tool
    parsed the log and returned the structured envelope + at most `limit` events. Skipped
    unless EDT_MCP_EVENT_LOG_DIR is set (an attended check — see module docstring)."""
    log_dir = os.environ.get("EDT_MCP_EVENT_LOG_DIR")
    if not log_dir:
        raise E2ESkip("set EDT_MCP_EVENT_LOG_DIR to a text-format 1Cv8Log directory to run")

    r = call("get_event_log", {"logDir": rooted(log_dir), "limit": 5})
    assert_ok(r, "live get_event_log via logDir override")
    s = r.structured or {}
    if not s.get("success"):
        raise AssertionError("expected success envelope, got: %r" % (s,))
    # The directory read is reported by its Allowed root, never as the absolute folder.
    if s.get("resolvedLogDir") != rooted(log_dir):
        raise AssertionError("resolvedLogDir must be %r: %r" % (rooted(log_dir), s.get("resolvedLogDir")))
    assert_not_contains(r.text + repr(s), os.path.realpath(log_dir), "answer must not print the absolute folder")
    for key in ("resolvedLogDir", "infobaseType", "format", "matched", "scanned",
                "returned", "limit", "offset", "truncated", "events"):
        if key not in s:
            raise AssertionError("structuredContent missing %r: %r" % (key, s))
    undecoded = int(s.get("skippedRecords", 0)) + (1 if s.get("incompleteTail") else 0)
    if s.get("scanned", 0) > undecoded and "newestEventIso" not in s:
        raise AssertionError("scanned records but no newestEventIso: %r" % (s,))
    if "warnings" in s and not (isinstance(s["warnings"], list) and s["warnings"]):
        raise AssertionError("warnings must be a non-empty list when present: %r" % (s,))
    events = s.get("events") or []
    if len(events) > 5:
        raise AssertionError("limit=5 must cap the page, got %d events" % len(events))
    assert_no_diff("a read tool must not touch the project on disk")
