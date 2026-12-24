"""Offline JSON-fixture analysis through the live MCP wire; no running 1C session needed."""
import re
from pathlib import Path

from harness import (REPO_ROOT, call, assert_ok, assert_error, assert_error_quality,
                     assert_contains, assert_not_contains, assert_no_diff, e2e_test, rooted)

FIXTURE_DIR = Path(REPO_ROOT) / "tests/fixtures/tech-log"


def _fixture():
    """The committed fixture as the tool takes it (root 'repo' on CI); resolved per test, not at import."""
    return rooted(FIXTURE_DIR)


@e2e_test(tool="get_tech_log", kind="read")
def test_fixture_summary_details_chain_and_events():
    summary = call("get_tech_log", {"path": _fixture()})
    assert_ok(summary, "JSON fixture summary")
    assert_contains(summary.text, "## Problems")
    assert_contains(summary.text, "## Coverage")
    assert_contains(summary.text, "capture enablement unknown")
    match = re.search(r"\| ([a-f0-9]{24}) \| slow-db \| DBV8DBENG", summary.text)
    assert match, summary.text
    details = call("get_tech_log", {"mode": "details", "path": _fixture(),
                                   "groupId": match.group(1), "limit": 1})
    assert_ok(details, "SQL group details")
    assert_contains(details.text, "showing 1-1 of 2")
    assert_contains(details.text, "FULL SCAN")
    occurrence = re.search(r"\| ([a-f0-9]{24}) \|", details.text)
    assert occurrence, details.text
    chain = call("get_tech_log", {"mode": "chain", "path": _fixture(),
                                 "occurrenceId": occurrence.group(1)})
    assert_ok(chain, "nested operation chain")
    assert_contains(chain.text, "CALL")
    assert_contains(chain.text, "SDBL")
    assert_contains(chain.text, "INCOMPLETE")
    events = call("get_tech_log", {"mode": "events", "path": _fixture(),
                                  "event": "EXCP", "property": "descr",
                                  "contains": "Failure", "session": "7", "limit": 1, "offset": 1})
    assert_ok(events, "filtered raw events")
    assert_contains(events.text, "Failure id=456")
    assert_contains(events.text, "showing 2-2 of 2")
    assert_no_diff()


@e2e_test(tool="get_tech_log", kind="read")
def test_reference_and_actionable_refusals():
    for selector, name in (("event", "TLOCK"), ("property", "duration"),
                           ("profile", "locks"), ("problem", "slow-db")):
        result = call("get_tech_log", {"mode": "describe", selector: name})
        assert_ok(result, "reference " + name)
        assert_contains(result.text, "https://")
    result = call("get_tech_log", {"mode": "describe"})
    assert_ok(result, "reference desk")
    assert_contains(result.text, "Workflow")
    for params, names, suggests in (
        ({"mode": "describe", "event": "TDEADLOK"}, ["TDEADLOK"], ["TDEADLOCK"]),
        ({"mode": "sideways"}, ["sideways"], ["summary", "events"]),
        ({"mode": "summary"}, ["path"], ["describe", "'<root>/<path>'"]),
        ({"mode": "details", "path": _fixture(), "groupId": "missing"}, ["missing"], ["summary"]),
        ({"mode": "chain", "path": _fixture(), "occurrenceId": "missing"}, ["missing"], ["details"]),
        ({"mode": "events", "path": _fixture(), "contains": "X"}, ["contains"], ["property"]),
        ({"mode": "summary", "path": _fixture(), "minDurationMs": 1000}, ["minDurationMs"], ["mode=events"]),
        ({"mode": "details", "path": _fixture(), "groupId": "x", "session": "7"}, ["session"], ["mode=events"]),
    ):
        error = assert_error(call("get_tech_log", params), "invalid tech log input")
        assert_error_quality(error, names=names, suggests=suggests)
    assert_no_diff()


@e2e_test(tool="get_tech_log", kind="read")
def test_a_file_that_is_not_a_log_returns_none_of_its_content():
    """#1182: path may name any file; its rejected lines are reported by file and offset only, never quoted."""
    import json
    import tempfile
    marker = "e2e1182marker"
    first = "API_KEY=%s\n" % marker
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "not-a-log.env"
        path.write_bytes((first + "{\"password\":\"%s\"}\n" % marker).encode("utf-8"))
        result = call("get_tech_log", {"path": rooted(path)})
    assert_ok(result, "a file that is not a log is analysed, not refused")
    assert_not_contains(result.text, str(Path(folder).resolve()), "the answer names the file by its root, not its folder")
    seen = (result.text or "") + json.dumps(result.structured or {}) + json.dumps(result.raw)
    assert marker not in seen and "password" not in seen and "API_KEY" not in seen, \
        "the answer quotes the file it was pointed at: %s" % seen[:600]
    for expected in ("events indexed: 0; rejected: 2;", "Rejected lines (showing 2 of 2)",
                     "not-a-log.env:0 not a JSON technological-log record (IllegalArgumentException)",
                     "not-a-log.env:%d Expected JSON ts and name properties" % len(first.encode("utf-8"))):
        assert_contains(result.text, expected)
    assert_no_diff()


@e2e_test(tool="get_tech_log", kind="read")
def test_a_window_with_a_utc_offset_is_converted_to_local_time():
    """#1555: from/to with an explicit offset name an instant; the window is not read as local wall-clock time."""
    import datetime
    import tempfile
    local = datetime.datetime(2026, 11, 15, 23, 43, 10)
    instant = local.astimezone()  # the log's local time, on the machine that runs EDT and this test
    hours = 6 if instant.utcoffset() == datetime.timedelta(hours=5) else 5
    zone = datetime.timezone(datetime.timedelta(hours=hours))

    def window(delta_from, delta_to):
        return {"from": (instant + delta_from).astimezone(zone).isoformat(),
                "to": (instant + delta_to).astimezone(zone).isoformat()}

    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "offset.log"
        path.write_bytes(b'{"ts":"2026-11-15T23:43:10.000000","duration":"1","name":"CALL"}\n')
        around = call("get_tech_log", dict({"path": rooted(path)},
                                           **window(datetime.timedelta(minutes=-3), datetime.timedelta(minutes=7))))
        later = call("get_tech_log", dict({"path": rooted(path)},
                                          **window(datetime.timedelta(hours=1), datetime.timedelta(hours=2))))
    assert_ok(around, "a window around the event, written with an offset")
    assert_contains(around.text, "events indexed: 1;", "the event inside the converted window is found")
    assert_ok(later, "a window an hour after the event")
    assert_contains(later.text, "events indexed: 0;", "a window after the event finds nothing")
    assert_no_diff()
