"""
e2e test for notifications/cancelled over the Streamable HTTP transport. Not a tool: this asserts
the wire contract of the server itself, which no per-tool test can reach.

A long call is needed that changes nothing. wait_for_break with an applicationId no debug session
has simply waits out its timeout and answers {hit:false, reason:"timeout"} (see
test_wait_for_break.py), so it is read-only and its duration is the timeout we pass.

The contract:
  1. A notifications/cancelled is answered 202 with no body.
  2. One naming another session's request changes nothing: the call keeps running.
  3. One from the call's own session ends the wait at once, with no JSON-RPC response (an empty
     202 ends the exchange), long before the tool's own timeout.
  4. The server answers the next request promptly - the cancelled call no longer holds a request
     thread.
  5. get_mcp_history records the call once, as interrupted.
  6. When the operation returns, its outcome is attached to that row (backgroundOutcome) - still one row.

The EDT operation of a cancelled call keeps running until it returns, and so does its execution
slot; the test waits for it to end so the rest of the suite starts with every slot free.

Why raw urllib instead of harness.call(): the contract is HTTP statuses and empty bodies, which the
shared client hides, and the cancellation must come from sessions this test owns. Every session is
minted here and closed here; the harness's own session is never touched.
"""

import json
import threading
import time
import urllib.error
import urllib.request
import uuid

import harness
from harness import MCP_URL, call, assert_ok, assert_no_diff, e2e_test, _fail


PROTOCOL_VERSION = harness.PROTOCOL_VERSION
SESSION_HEADER = "Mcp-Session-Id"
TOOL_TIMEOUT_SECONDS = 15


def _post(message, session=None, http_method="POST", timeout=60):
    """One request, returning (status, raw body text). An HTTP error status is a result here."""
    headers = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json, text/event-stream",
        "MCP-Protocol-Version": PROTOCOL_VERSION,
    }
    if session:
        headers[SESSION_HEADER] = session
    data = json.dumps(message).encode("utf-8") if message is not None else None
    req = urllib.request.Request(MCP_URL, data=data, headers=headers, method=http_method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", "replace"), resp.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace"), e.headers


def _open_session(sessions):
    """Opens a session and adds it to `sessions` as soon as it is issued, so the caller's cleanup closes it
    even when the rest of the handshake fails."""
    status, body, headers = _post({
        "jsonrpc": "2.0", "id": "init", "method": "initialize",
        "params": {"protocolVersion": PROTOCOL_VERSION, "capabilities": {},
                   "clientInfo": {"name": "e2e-transport-cancellation", "version": "1.0"}},
    })
    if status != 200:
        _fail("initialize must be answered 200, got %s: %s" % (status, body))
    session = {k.lower(): v for k, v in headers.items()}.get(SESSION_HEADER.lower())
    if not session:
        _fail("initialize must issue an %s header" % SESSION_HEADER)
    sessions.append(session)
    _post({"jsonrpc": "2.0", "method": "notifications/initialized"}, session=session)
    return session


def _cancel(session, request_id):
    return _post({"jsonrpc": "2.0", "method": "notifications/cancelled",
                  "params": {"requestId": request_id, "reason": "e2e cancellation"}}, session=session)


def _running(marker):
    """Whether get_server_status lists the call carrying this marker.

    get_server_status reports a running call by its tool and its string `projectName` argument only, so
    the probe passes a unique `projectName` (wait_for_break does not read it) to be told apart from any
    other wait_for_break that may be running.
    """
    status = call("get_server_status", {})
    assert_ok(status, "get_server_status while the probe runs")
    calls = (status.structured or {}).get("activeCalls") or []
    return any(c.get("tool") == "wait_for_break" and c.get("projectName") == marker for c in calls)


def _history_rows(request_id):
    history = call("get_mcp_history", {"tool": "wait_for_break", "limit": 1000, "includeBodies": True})
    assert_ok(history, "read the cancelled call back from history")
    return [rec for rec in (history.structured or {}).get("records") or []
            if request_id in (rec.get("requestJson") or "")]


def _wait_for(what, condition, seconds):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(0.2)
    _fail("timed out after %ss waiting for: %s" % (seconds, what))


def _quietly(action):
    """Cleanup that must not mask the failure that brought the test here."""
    try:
        action()
    except Exception:  # noqa: BLE001 - best-effort cleanup
        pass


@e2e_test(tool="_transport_cancellation", kind="read")
def test_a_cancelled_http_call_ends_at_once_and_is_recorded_as_interrupted():
    sessions = []
    request_id = "e2e-cancel-" + uuid.uuid4().hex
    marker = "e2e-cancel-marker-" + uuid.uuid4().hex
    outcome = {}

    def run_call():
        started = time.monotonic()
        try:
            outcome["status"], outcome["body"], _ = _post({
                "jsonrpc": "2.0", "id": request_id, "method": "tools/call",
                "params": {"name": "wait_for_break",
                           "arguments": {"applicationId": "e2e-cancel-probe-" + uuid.uuid4().hex,
                                         "timeout": TOOL_TIMEOUT_SECONDS, "projectName": marker}},
            }, session=own, timeout=TOOL_TIMEOUT_SECONDS + 30)
        except Exception as e:
            outcome["error"] = repr(e)
        outcome["seconds"] = time.monotonic() - started

    caller = threading.Thread(target=run_call, name="e2e-cancel-probe", daemon=True)
    try:
        own = _open_session(sessions)
        other = _open_session(sessions)
        caller.start()
        # Running, not merely sent: the cancellations below must reach this very call in progress.
        _wait_for("the probe call to run", lambda: _running(marker), 10)

        # 2. Another session cannot cancel it.
        status, body, _ = _cancel(other, request_id)
        if status != 202 or body != "":
            _fail("a cancellation is answered 202 with no body, got %s: %r" % (status, body))
        caller.join(1.0)
        if not caller.is_alive() or not _running(marker):
            _fail("a cancellation naming another session's request must not end the call: %r" % outcome)

        # 1 + 3. Its own session cancels it: 202 with no body, and the wait ends at once - with an
        # empty 202 on the call's own POST, not a dropped connection.
        status, body, _ = _cancel(own, request_id)
        if status != 202 or body != "":
            _fail("a cancellation is answered 202 with no body, got %s: %r" % (status, body))
        caller.join(10)
        if caller.is_alive():
            _fail("the cancelled call must end long before the tool's %ss timeout" % TOOL_TIMEOUT_SECONDS)
        if "error" in outcome:
            _fail("the cancelled call's connection broke instead of ending with an empty 202: %r" % outcome)
        if outcome.get("status") != 202 or outcome.get("body") != "":
            _fail("a cancelled request ends with an empty 202 and no JSON-RPC message, got %s: %r"
                  % (outcome.get("status"), outcome.get("body")))
        if outcome["seconds"] >= TOOL_TIMEOUT_SECONDS:
            _fail("the call ended only with the tool's own timeout: %r" % outcome)

        # 4. The next request is served promptly.
        started = time.monotonic()
        version = call("get_edt_version", {})
        assert_ok(version, "get_edt_version right after the cancellation")
        if time.monotonic() - started > 5:
            _fail("get_edt_version took %.1fs after the cancellation" % (time.monotonic() - started))

        # 5. One history row, interrupted.
        rows = _history_rows(request_id)
        if len(rows) != 1 or rows[0].get("interrupted") is not True:
            _fail("the cancelled call must have exactly one history row, interrupted: %r" % rows)

        # 6. When the operation returns, its outcome is attached to that same row - no second row.
        _wait_for("the probe operation to return", lambda: not _running(marker), TOOL_TIMEOUT_SECONDS + 15)
        late = {}

        def outcome_attached():
            late["rows"] = _history_rows(request_id)
            return any("backgroundOutcome" in row for row in late["rows"])

        _wait_for("the background outcome on the history row", outcome_attached, 10)
        rows = late["rows"]
        if len(rows) != 1 or rows[0].get("interrupted") is not True \
                or (rows[0].get("backgroundOutcome") or {}).get("status") != "success":
            _fail("the operation's outcome must be attached to the one interrupted row: %r" % rows)
    finally:
        # The operation keeps its execution slot until it returns; let it, so later tests start clean.
        _quietly(lambda: _wait_for("the probe operation to return", lambda: not _running(marker),
                                   TOOL_TIMEOUT_SECONDS + 15))
        for session in sessions:
            _quietly(lambda session=session: _post(None, session=session, http_method="DELETE"))
    assert_no_diff("a cancelled read must not change the project")


EXECUTION_SLOTS = 8
HOLD_SECONDS = 6


@e2e_test(tool="_transport_cancellation", kind="read")
def test_a_call_beyond_the_eight_slots_waits_and_then_runs():
    """With all 8 execution slots busy, a 9th tools/call is neither refused nor answered "not started": it
    waits for a slot (no 503) and runs once one frees. The slots are held by 8 read-only wait_for_break calls
    of HOLD_SECONDS on made-up application ids. While they run every tool call queues - get_server_status too -
    so the wait is measured by time, not by asking the server."""
    sessions = []
    holders = []
    held = {}

    def hold(index, session):
        held[index] = _post({
            "jsonrpc": "2.0", "id": "e2e-hold-%d-%s" % (index, uuid.uuid4().hex), "method": "tools/call",
            "params": {"name": "wait_for_break",
                       "arguments": {"applicationId": "e2e-hold-" + uuid.uuid4().hex, "timeout": HOLD_SECONDS}},
        }, session=session, timeout=HOLD_SECONDS + 60)

    try:
        session = _open_session(sessions)
        for i in range(EXECUTION_SLOTS):
            thread = threading.Thread(target=hold, args=(i, session), name="e2e-hold-%d" % i, daemon=True)
            thread.start()
            holders.append(thread)
        time.sleep(1.5)  # all 8 are running by now: nothing else holds a slot in a serial e2e run

        started = time.monotonic()
        status, body, _ = _post({
            "jsonrpc": "2.0", "id": "e2e-ninth-" + uuid.uuid4().hex, "method": "tools/call",
            "params": {"name": "wait_for_break",
                       "arguments": {"applicationId": "e2e-ninth-" + uuid.uuid4().hex, "timeout": 1}},
        }, session=session, timeout=HOLD_SECONDS + 60)
        waited = time.monotonic() - started

        if status != 200:
            _fail("a call beyond the 8 slots must wait, not get HTTP %s: %r" % (status, body))
        if "did not start" in body:
            _fail("a call that can get a slot within 30 s must run, not be answered 'not started': %r" % body)
        if '"result"' not in body:
            _fail("the 9th call must end with its tool result: %r" % body)
        if waited < HOLD_SECONDS - 2.5:
            _fail("the 9th call ran after %.1fs: it did not wait for a slot of the %ss holders" % (waited, HOLD_SECONDS))
        for thread in holders:
            thread.join(HOLD_SECONDS + 60)
        for index, (status, body, _) in held.items():
            if status != 200 or '"result"' not in body:
                _fail("holder %d must end with its own result: %s %r" % (index, status, body))
    finally:
        for thread in holders:
            _quietly(lambda thread=thread: thread.join(HOLD_SECONDS + 60))
        for session in sessions:
            _quietly(lambda session=session: _post(None, session=session, http_method="DELETE"))
    assert_no_diff("waiting reads must not change the project")
