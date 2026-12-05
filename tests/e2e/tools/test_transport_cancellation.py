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

import threading
import time
import uuid

from harness import (
    EXECUTION_SLOTS, NOT_STARTED, QUEUE_WAIT_SECONDS, SLOT_HOLD_SECONDS, SLOW_TOOL,
    answered_while_every_slot_is_held, call, assert_ok, assert_no_diff, close_raw_session, e2e_test,
    every_slot_held, has_result, open_raw_session, quietly, raw_request, raw_tool_call, rpc_message,
    running_calls, wait_until, _fail,
)


CLIENT_NAME = "e2e-transport-cancellation"
TOOL_TIMEOUT_SECONDS = 15
# An ordinary tool - no slots of its own - that answers at once once it runs.
BEYOND_TOOL = "get_edt_version"


def _cancel(session, request_id):
    return raw_request(rpc_message("notifications/cancelled",
                                   {"requestId": request_id, "reason": "e2e cancellation"}), session=session)


def _history_rows(request_id):
    history = call("get_mcp_history", {"tool": SLOW_TOOL, "limit": 1000, "includeBodies": True})
    assert_ok(history, "read the cancelled call back from history")
    return [rec for rec in (history.structured or {}).get("records") or []
            if request_id in (rec.get("requestJson") or "")]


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
        wait_until("the probe call to run", running, 10)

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
        wait_until("the probe operation to return", lambda: not running(), TOOL_TIMEOUT_SECONDS + 15)
        late = {}

        def outcome_attached():
            late["rows"] = _history_rows(request_id)
            return any("backgroundOutcome" in row for row in late["rows"])

        wait_until("the background outcome on the history row", outcome_attached, 10)
        rows = late["rows"]
        if len(rows) != 1 or rows[0].get("interrupted") is not True \
                or (rows[0].get("backgroundOutcome") or {}).get("status") != "success":
            _fail("the operation's outcome must be attached to the one interrupted row: %r" % rows)
    finally:
        # The operation keeps its execution slot until it returns; let it, so later tests start clean.
        quietly(lambda: wait_until("the probe operation to return", lambda: not running(),
                                   TOOL_TIMEOUT_SECONDS + 15))
        for session in sessions:
            quietly(lambda session=session: close_raw_session(session))
    assert_no_diff("a cancelled read must not change the project")


@e2e_test(tool="_transport_cancellation", kind="read")
def test_a_call_beyond_every_slot_waits_and_then_runs():
    """With all EXECUTION_SLOTS busy, one more tools/call is neither refused nor answered "not started": it
    waits for a slot (no 503) and runs once one frees. What shows the wait is the server's state, not a time:
    every ordinary tool call queues behind the holders, and this one, which answers at once once it runs, is
    answered only when the server no longer lists every holder as running - a call leaves that list before
    its slot is given back. A call that ran for a while could see a holder end on its own while it ran."""
    with every_slot_held(CLIENT_NAME) as (session, finish, _):
        before = len(running_calls(SLOW_TOOL))
        if before < EXECUTION_SLOTS:
            _fail("only %d of the %d holders still ran before the call beyond them went out: getting them running "
                  "took most of their %ss, so this run cannot tell whether that call waits"
                  % (before, EXECUTION_SLOTS, SLOT_HOLD_SECONDS))
        answer = raw_tool_call("e2e-beyond-" + uuid.uuid4().hex, BEYOND_TOOL, {},
                               session=session, timeout=SLOT_HOLD_SECONDS + 60)
        still = len(running_calls(SLOW_TOOL))

        if answer.status != 200:
            _fail("a call beyond the %d slots must wait, not get HTTP %s: %r"
                  % (EXECUTION_SLOTS, answer.status, answer.text))
        if NOT_STARTED in answer.text:
            _fail("a call that can get a slot within %d s must run, not be answered 'not started': %r"
                  % (QUEUE_WAIT_SECONDS, answer.text))
        if not has_result(answer):
            _fail("the call beyond the slots must end with its tool result: %r" % answer.text)
        if still >= EXECUTION_SLOTS:
            _fail("the call beyond the slots was answered while all %d holders still ran: it did not wait for a "
                  "slot of the %ss holders" % (EXECUTION_SLOTS, SLOT_HOLD_SECONDS))
        finish()
    assert_no_diff("waiting reads must not change the project")


@e2e_test(tool="_transport_cancellation", kind="read")
def test_list_projects_answers_while_every_slot_is_busy():
    """list_projects has slots of its own (McpServer.LIST_PROJECTS_SLOTS): with all EXECUTION_SLOTS busy it
    is answered at once, not after a holder ends. That is what lets the Multi-EDT proxy see the projects of
    a busy EDT and route a call to it."""
    answered_while_every_slot_is_held("list_projects", CLIENT_NAME)
    assert_no_diff("listing the projects must not change the project")
