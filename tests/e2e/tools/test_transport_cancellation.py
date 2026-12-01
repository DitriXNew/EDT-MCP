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

Why harness.raw_request() instead of harness.call(): the contract is HTTP statuses and empty bodies,
which the shared client hides, and the cancellation must come from sessions this test owns. Every
session is minted here and closed here; the harness's own session is never touched.
"""

import contextlib
import threading
import time
import uuid

from harness import (
    call, assert_ok, assert_no_diff, close_raw_session, e2e_test, open_raw_session, raw_request, raw_tool_call,
    rpc_message, running_calls, _fail,
)


CLIENT_NAME = "e2e-transport-cancellation"
SLOW_TOOL = "wait_for_break"
TOOL_TIMEOUT_SECONDS = 15


def _cancel(session, request_id):
    return raw_request(rpc_message("notifications/cancelled",
                                   {"requestId": request_id, "reason": "e2e cancellation"}), session=session)


def _history_rows(request_id):
    history = call("get_mcp_history", {"tool": SLOW_TOOL, "limit": 1000, "includeBodies": True})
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
    # wait_for_break does not read projectName; it is passed so that this call can be told apart from any
    # other wait_for_break in the list of running calls.
    marker = "e2e-cancel-marker-" + uuid.uuid4().hex
    outcome = {}

    def running():
        return bool(running_calls(SLOW_TOOL, marker))

    def run_call():
        started = time.monotonic()
        try:
            answer = raw_tool_call(
                request_id, SLOW_TOOL,
                {"applicationId": "e2e-cancel-probe-" + uuid.uuid4().hex,
                 "timeout": TOOL_TIMEOUT_SECONDS, "projectName": marker},
                session=own, timeout=TOOL_TIMEOUT_SECONDS + 30)
            outcome["status"], outcome["body"] = answer.status, answer.text
        except Exception as e:
            outcome["error"] = repr(e)
        outcome["seconds"] = time.monotonic() - started

    caller = threading.Thread(target=run_call, name="e2e-cancel-probe", daemon=True)
    try:
        own = open_raw_session(CLIENT_NAME, opened=sessions)
        other = open_raw_session(CLIENT_NAME, opened=sessions)
        caller.start()
        # Running, not merely sent: the cancellations below must reach this very call in progress.
        _wait_for("the probe call to run", running, 10)

        # 2. Another session cannot cancel it.
        answer = _cancel(other, request_id)
        if answer.status != 202 or answer.text != "":
            _fail("a cancellation is answered 202 with no body, got %s: %r" % (answer.status, answer.text))
        caller.join(1.0)
        if not caller.is_alive() or not running():
            _fail("a cancellation naming another session's request must not end the call: %r" % outcome)

        # 1 + 3. Its own session cancels it: 202 with no body, and the wait ends at once - with an
        # empty 202 on the call's own POST, not a dropped connection.
        answer = _cancel(own, request_id)
        if answer.status != 202 or answer.text != "":
            _fail("a cancellation is answered 202 with no body, got %s: %r" % (answer.status, answer.text))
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
        _wait_for("the probe operation to return", lambda: not running(), TOOL_TIMEOUT_SECONDS + 15)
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
        _quietly(lambda: _wait_for("the probe operation to return", lambda: not running(),
                                   TOOL_TIMEOUT_SECONDS + 15))
        for session in sessions:
            _quietly(lambda session=session: close_raw_session(session))
    assert_no_diff("a cancelled read must not change the project")


# How many tool operations the server runs at once: McpServer.TOOL_EXECUTION_PERMITS.
EXECUTION_SLOTS = 8
# How long a call waits for a slot before it is answered "not started": McpServer.TOOL_QUEUE_WAIT_MS, in s.
QUEUE_WAIT_SECONDS = 30
HOLD_SECONDS = 6


@contextlib.contextmanager
def _every_slot_held():
    """Holds all EXECUTION_SLOTS with read-only wait_for_break calls of HOLD_SECONDS on made-up application
    ids, and yields (session, finish): finish() waits for the holders and checks that each ended with its
    own result. While they run every ordinary tool call queues - get_server_status too."""
    sessions = []
    holders = []
    held = {}

    def hold(index, session):
        held[index] = raw_tool_call(
            "e2e-hold-%d-%s" % (index, uuid.uuid4().hex), SLOW_TOOL,
            {"applicationId": "e2e-hold-" + uuid.uuid4().hex, "timeout": HOLD_SECONDS},
            session=session, timeout=HOLD_SECONDS + 60)

    def finish():
        for thread in holders:
            thread.join(HOLD_SECONDS + 60)
        for index, kept in held.items():
            if kept.status != 200 or '"result"' not in kept.text:
                _fail("holder %d must end with its own result: %s %r" % (index, kept.status, kept.text))

    try:
        session = open_raw_session(CLIENT_NAME, opened=sessions)
        for i in range(EXECUTION_SLOTS):
            thread = threading.Thread(target=hold, args=(i, session), name="e2e-hold-%d" % i, daemon=True)
            thread.start()
            holders.append(thread)
        time.sleep(1.5)  # every holder is running by now: nothing else holds a slot in a serial e2e run
        yield session, finish
    finally:
        for thread in holders:
            _quietly(lambda thread=thread: thread.join(HOLD_SECONDS + 60))
        for session in sessions:
            _quietly(lambda session=session: close_raw_session(session))


@e2e_test(tool="_transport_cancellation", kind="read")
def test_a_call_beyond_the_eight_slots_waits_and_then_runs():
    """With all EXECUTION_SLOTS busy, one more tools/call is neither refused nor answered "not started": it
    waits for a slot (no 503) and runs once one frees. The wait is measured by time, not by asking the
    server: every ordinary tool call queues behind the holders."""
    with _every_slot_held() as (session, finish):
        started = time.monotonic()
        answer = raw_tool_call(
            "e2e-beyond-" + uuid.uuid4().hex, SLOW_TOOL,
            {"applicationId": "e2e-beyond-" + uuid.uuid4().hex, "timeout": 1},
            session=session, timeout=HOLD_SECONDS + 60)
        waited = time.monotonic() - started

        if answer.status != 200:
            _fail("a call beyond the %d slots must wait, not get HTTP %s: %r"
                  % (EXECUTION_SLOTS, answer.status, answer.text))
        if "did not start" in answer.text:
            _fail("a call that can get a slot within %d s must run, not be answered 'not started': %r"
                  % (QUEUE_WAIT_SECONDS, answer.text))
        if '"result"' not in answer.text:
            _fail("the call beyond the slots must end with its tool result: %r" % answer.text)
        if waited < HOLD_SECONDS - 2.5:
            _fail("the call beyond the slots ran after %.1fs: it did not wait for a slot of the %ss holders"
                  % (waited, HOLD_SECONDS))
        finish()
    assert_no_diff("waiting reads must not change the project")


@e2e_test(tool="_transport_cancellation", kind="read")
def test_list_projects_answers_while_every_slot_is_busy():
    """list_projects has slots of its own (McpServer.LIST_PROJECTS_PERMITS): with all EXECUTION_SLOTS busy it
    is answered at once, not after a holder ends. That is what lets the Multi-EDT proxy see the projects of
    a busy EDT and route a call to it."""
    with _every_slot_held() as (session, finish):
        started = time.monotonic()
        answer = raw_tool_call("e2e-projects-" + uuid.uuid4().hex, "list_projects", {},
                               session=session, timeout=HOLD_SECONDS + 60)
        waited = time.monotonic() - started

        if answer.status != 200 or '"result"' not in answer.text:
            _fail("list_projects must be answered while the %d slots are busy: %s %r"
                  % (EXECUTION_SLOTS, answer.status, answer.text))
        if "did not start" in answer.text:
            _fail("list_projects must run on its own slots, not be answered 'not started': %r" % answer.text)
        if waited > HOLD_SECONDS - 2.5:
            _fail("list_projects was answered after %.1fs: it waited for a slot of the %ss holders"
                  % (waited, HOLD_SECONDS))
        finish()
    assert_no_diff("listing the projects must not change the project")
