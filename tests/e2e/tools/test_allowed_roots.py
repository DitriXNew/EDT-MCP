"""Named Allowed roots: get_server_status lists names only, and location parameters refuse anything
that is not '<root>/<relative path>' while naming the roots and never printing a root's folder.

Read-only tools only: the refusals happen before any file is touched."""

import json
import re
import tempfile
import uuid
from pathlib import Path

from harness import (REPO_ROOT, call, e2e_test, assert_ok, assert_error, assert_contains, assert_not_contains,
                     assert_no_diff, allowed_roots, rooted, ALLOWED_ROOTS_ENV)

SHAPE = "must be '<root>/<relative path>'"
ADVICE = "Pass '<root>/<relative path>' with one of the Allowed roots: "
_NAME = re.compile(r"^[\w-]{1,64}$")


def _roots():
    roots = allowed_roots()
    assert roots, "%s is unset for the suite; export the same value the stand's EDT reads" % ALLOWED_ROOTS_ENV
    return roots


def _cases(parameter):
    """(label, value, rule) for an absolute path, a '..' escape and an unknown root."""
    scratch = tempfile.gettempdir()
    first = _roots()[0][0]
    unknown = "e2e-no-such-root-" + uuid.uuid4().hex[:8]
    return (
        ("absolute " + parameter, scratch, SHAPE),
        ("escaping " + parameter, first + "/../e2e-outside", "must not contain '..'"),
        ("unknown-root " + parameter, unknown + "/e2e", "does not start with a configured root name"),
    )


def _assert_refusal(result, parameter, rule, ctx):
    error = assert_error(result, ctx)
    seen = error + json.dumps(result.structured or {}, ensure_ascii=False)
    assert_contains(error, parameter, ctx + ": names the parameter")
    assert_contains(error, rule, ctx + ": states the rule")
    names = [name for name, _ in _roots()]
    assert_contains(error, ADVICE + ", ".join(names) + ".", ctx + ": lists every root name, in order")
    for _, folder in _roots():
        assert_not_contains(seen, folder, ctx + ": a root's folder is never printed")
        assert_not_contains(seen, folder.replace("\\", "\\\\"), ctx + ": not even JSON-escaped")


@e2e_test(tool="get_server_status", kind="read")
def test_server_status_lists_the_root_names_and_no_folder():
    result = call("get_server_status", {})
    assert_ok(result, "get_server_status")
    assert isinstance(result.structured, dict), result.raw
    shown = result.structured.get("allowedRoots")
    expected = [name for name, _ in _roots()]
    assert shown == expected, "allowedRoots must be exactly the configured names %r, got %r" % (expected, shown)
    for name in shown:
        assert _NAME.match(name), "a root name, not a location: %r" % name
    payload = json.dumps(result.raw, ensure_ascii=False)
    for _, folder in _roots():
        assert_not_contains(payload, folder, "get_server_status never prints a root's folder")
        assert_not_contains(payload, folder.replace("\\", "\\\\"), "not even JSON-escaped")
    assert_no_diff()


@e2e_test(tool="get_tech_log", kind="read")
def test_tech_log_path_outside_the_root_form_is_refused_naming_the_roots():
    for ctx, value, rule in _cases("path"):
        _assert_refusal(call("get_tech_log", {"mode": "summary", "path": value}), "path", rule, ctx)
    # Control: the same tool accepts the root form, so the refusals above are about the spelling.
    accepted = call("get_tech_log", {"mode": "summary", "path": rooted(Path(REPO_ROOT) / "tests/fixtures/tech-log")})
    assert_ok(accepted, "the rooted committed fixture is accepted")
    assert_contains(accepted.text, "## Coverage", "the rooted fixture is really read")
    assert_no_diff()


@e2e_test(tool="get_event_log", kind="read")
def test_event_log_logdir_outside_the_root_form_is_refused_naming_the_roots():
    for ctx, value, rule in _cases("logDir"):
        _assert_refusal(call("get_event_log", {"logDir": value}), "logDir", rule, ctx)
    assert_no_diff()
