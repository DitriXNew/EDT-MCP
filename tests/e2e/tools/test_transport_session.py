"""
e2e tests for the Streamable HTTP transport's SESSION layer and Origin allow-list
(issues #564 and #561). Not a tool: these assert the wire contract of the server
itself, which no per-tool test can reach.

Why harness.raw_request() instead of harness.call(): both contracts are HTTP STATUS
CODES (400 / 404 / 403), and call() deliberately hides them - it reads an HTTPError's
body and hands back the parsed JSON-RPC payload, so a test written through it could
not tell 404 from 200-with-an-error. These requests are also deliberately malformed
(no session, a forged session, a hostile Origin), which is not something the shared
client should learn to do.

Isolation: every test mints its OWN session with a fresh initialize and only ever
closes that one. The harness's session (captured by run_all's handshake) is never
touched, so a DELETE here cannot log the rest of the suite out.
"""

import json

import uuid

from harness import (
    INVALID_REQUEST, MCP_URL, PROTOCOL_VERSION, SESSION_HEADER, answered_while_every_slot_is_held, assert_no_diff,
    assert_ok, assert_server_instructions, call, close_raw_session, e2e_test, open_raw_session, raw_request,
    raw_tool_call, rpc_message, _fail, _initialize_params,
)


CLIENT_NAME = "e2e-transport-session"


def _tools_list(request_id, session=None, origin=None):
    """tools/list as a raw request: the cheapest request that needs a session."""
    return raw_request(rpc_message("tools/list", {}, request_id), session=session, origin=origin)


@e2e_test(tool="_transport_session", kind="read")
def test_plaintext_route_delivers_the_entire_json_result():
    url = MCP_URL + "/plaintext"
    session = open_raw_session(CLIENT_NAME, url=url)
    try:
        answer = raw_tool_call(1, "get_server_status", {}, session=session, url=url)
        assert answer.status == 200, answer.body
        result = answer.body["result"]
        assert not result.get("isError"), result
        payload = result["structuredContent"]
        assert payload["protocolVersion"] == PROTOCOL_VERSION, payload
        assert payload["transports"]["http"] is True, payload
        assert json.loads(result["content"][0]["text"]) == payload, result
    finally:
        closed = close_raw_session(session, url=url)
        assert closed.status == 200, closed.body
    assert_no_diff("plaintext delivery must not mutate the project")


def _error_text(body):
    return json.dumps(body) if body is not None else "<empty body>"


# ──────────────────────────────────────────────────────────────────────────────
# Sessions (#564)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="_transport_session", kind="read")
def test_initialize_issues_a_session_that_then_works():
    session = open_raw_session(CLIENT_NAME)

    answer = _tools_list(2, session=session)

    if answer.status != 200:
        _fail("a request carrying the issued session must be served, got %s: %s"
              % (answer.status, _error_text(answer.body)))
    if not (answer.body or {}).get("result", {}).get("tools"):
        _fail("tools/list on a valid session must return tools: %s" % _error_text(answer.body))
    assert_no_diff("the session handshake must not mutate the project")


@e2e_test(tool="_transport_session", kind="read")
def test_session_metadata_preserves_tools_list():
    session = open_raw_session(CLIENT_NAME)
    try:
        plain = _tools_list(7, session)
        assert plain.status == 200 and plain.body["result"]["tools"]
        meta = {"io.modelcontextprotocol/protocolVersion": PROTOCOL_VERSION,
                "io.modelcontextprotocol/clientCapabilities": {}}
        tagged = raw_request(rpc_message("tools/list", {"_meta": meta}, 7), session=session)
        # SSE event ids advance independently of the JSON-RPC response.
        assert tagged.status == 200 and tagged.body == plain.body
    finally:
        closed = close_raw_session(session)
        assert closed.status == 200, closed.body
    assert_no_diff()


@e2e_test(tool="_transport_session", kind="read")
def test_initialize_carries_the_working_rules_on_both_routes():
    texts = {}
    for url in (MCP_URL, MCP_URL + "/plaintext"):
        answer = raw_request(rpc_message("initialize", _initialize_params(CLIENT_NAME), request_id="init"), url=url)
        session = answer.headers.get(SESSION_HEADER)
        try:
            if answer.status != 200:
                _fail("initialize on %s must be answered 200, got %s: %s" % (url, answer.status, _error_text(answer.body)))
            texts[url] = (answer.body or {}).get("result", {}).get("instructions")
        finally:
            if session:
                close_raw_session(session, url=url)
    assert_server_instructions(texts[MCP_URL], "initialize on " + MCP_URL)
    if texts[MCP_URL + "/plaintext"] != texts[MCP_URL]:
        _fail("both HTTP routes must send the same instructions: %r" % texts)
    assert_no_diff("initialize must not mutate the project")


@e2e_test(tool="_transport_session", kind="read")
def test_a_failed_initialize_issues_no_session():
    # A session issued alongside an error would tell a client whose handshake FAILED that it may
    # proceed, and would spend a slot toward the session cap - so a stream of malformed
    # initialize requests could exhaust the registry without ever completing a handshake.
    # An unsupported JSON-RPC version is the cheapest way to make initialize fail.
    answer = raw_request({
        "jsonrpc": "1.0", "id": 1, "method": "initialize",
        "params": {"protocolVersion": PROTOCOL_VERSION, "capabilities": {}},
    })
    issued = answer.headers.get(SESSION_HEADER)
    answered = answer.body

    if answer.status >= 400 or "error" not in (answered or {}):
        _fail("test premise: this initialize must fail with a JSON-RPC error, not an HTTP error; got %s: %s"
              % (answer.status, _error_text(answered)))
    if issued:
        _fail("a failed initialize must issue no %s, got %r" % (SESSION_HEADER, issued))


@e2e_test(tool="_transport_session", kind="read")
def test_a_request_without_a_session_is_refused_with_400():
    # The drive-by case: a POST that never initialized. Before #564 this was served.
    answer = _tools_list(3)

    if answer.status != 400:
        _fail("a non-initialize request with NO %s must answer 400, got %s: %s"
              % (SESSION_HEADER, answer.status, _error_text(answer.body)))
    message = json.dumps(answer.body or {})
    if SESSION_HEADER.lower() not in message.lower():
        _fail("the refusal must name the missing header so a client can fix it: %s" % message)
    if "initialize" not in message:
        _fail("the refusal must say what to do about it: %s" % message)


@e2e_test(tool="_transport_session", kind="read")
def test_an_unknown_session_is_refused_with_404():
    answer = _tools_list(4, session="00000000-dead-beef-0000-000000000000")

    if answer.status != 404:
        _fail("a session id this server never issued must answer 404, got %s: %s"
              % (answer.status, _error_text(answer.body)))
    if "initialize" not in json.dumps(answer.body or {}):
        _fail("the refusal must tell the client to initialize again: %s" % _error_text(answer.body))


@e2e_test(tool="_transport_session", kind="read")
def test_delete_terminates_the_session_and_it_then_404s():
    session = open_raw_session(CLIENT_NAME)

    status = close_raw_session(session).status
    if status != 200:
        _fail("DELETE /mcp must answer 200, got %s" % status)

    answer = _tools_list(5, session=session)
    if answer.status != 404:
        _fail("a terminated session must answer 404 - DELETE used to terminate nothing. "
              "Got %s: %s" % (answer.status, _error_text(answer.body)))

    # Idempotent: closing it again is still a 200, not an error.
    status = close_raw_session(session).status
    if status != 200:
        _fail("a repeated DELETE must stay 200 (idempotent), got %s" % status)


@e2e_test(tool="_transport_session", kind="read")
def test_two_sessions_are_independent():
    first = open_raw_session(CLIENT_NAME)
    second = open_raw_session(CLIENT_NAME)
    if first == second:
        _fail("each initialize must mint its own session id")

    close_raw_session(first)

    status = _tools_list(6, session=second).status
    if status != 200:
        _fail("closing one client's session must not disconnect another, got %s" % status)


# ──────────────────────────────────────────────────────────────────────────────
# Origin allow-list (#561)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="_transport_session", kind="read")
def test_loopback_preflight_allows_stateless_headers():
    origin = "http://localhost:3000"
    answer = raw_request(origin=origin, http_method="OPTIONS")
    assert answer.status == 204 and answer.headers.get("Access-Control-Allow-Origin") == origin
    allowed = {name.strip().lower() for name in answer.headers["Access-Control-Allow-Headers"].split(",")}
    assert allowed == {"content-type", "accept", "authorization", "mcp-session-id", "last-event-id",
                       "mcp-protocol-version", "mcp-method", "mcp-name"}
    denied = raw_request(origin="https://example.invalid", http_method="OPTIONS")
    assert denied.status == 403 and not denied.headers.get("Access-Control-Allow-Headers")
    assert_no_diff()


@e2e_test(tool="_transport_session", kind="read")
def test_a_loopback_origin_is_still_served():
    session = open_raw_session(CLIENT_NAME)

    for origin in ("http://localhost:3000", "http://127.0.0.1:8765", "http://[::1]:3000"):
        answer = _tools_list(7, session=session, origin=origin)
        if answer.status != 200:
            _fail("a loopback Origin (%s) must still be served, got %s: %s"
                  % (origin, answer.status, _error_text(answer.body)))


@e2e_test(tool="_transport_session", kind="read")
def test_attacker_reachable_origins_are_refused_with_403():
    # Each of these is producible by a hostile page: "null" from a sandboxed iframe, a data: URL
    # or a cross-origin redirect; file:// from a downloaded page; vscode-webview:// from ANY
    # extension's webview (the host part is a per-webview UUID, never an extension id). All three
    # were on the allow-list, and on a default install (loopback, no token) the Origin check is
    # the only thing between such a page and evaluate_expression.
    session = open_raw_session(CLIENT_NAME)

    for origin in ("null", "file:///C:/page.html", "vscode-webview://abc123",
                   "https://evil.example.com", "http://localhost.attacker.com"):
        answer = _tools_list(8, session=session, origin=origin)
        if answer.status != 403:
            _fail("Origin %r must be refused with 403, got %s: %s"
                  % (origin, answer.status, _error_text(answer.body)))


@e2e_test(tool="_transport_session", kind="read")
def test_a_refused_origin_gets_no_cors_grant():
    # The refusal must not also hand the page permission to READ the answer.
    granted = _tools_list(9, origin="null").headers.get("Access-Control-Allow-Origin")
    if granted:
        _fail("a refused Origin must not receive Access-Control-Allow-Origin, got %r" % granted)
    assert_no_diff("a refused request must not mutate the project")


# ──────────────────────────────────────────────────────────────────────────────
# Messages that are not valid requests, and the control tools while every slot is held
# ──────────────────────────────────────────────────────────────────────────────

def _assert_invalid_request(answer, request_id, ctx):
    """HTTP 200 with the JSON-RPC invalid-request error under `request_id` (None for "id":null)."""
    body = answer.body if isinstance(answer.body, dict) else {}
    error = body.get("error") or {}
    if answer.status != 200 or error.get("code") != INVALID_REQUEST:
        _fail("%s must be answered 200 with %d, got %s: %s"
              % (ctx, INVALID_REQUEST, answer.status, _error_text(answer.body)))
    if "id" not in body or body["id"] != request_id:
        _fail("%s must be answered under the id %r, written out: %s" % (ctx, request_id, answer.text))


@e2e_test(tool="_transport_session", kind="read")
def test_a_tool_call_without_an_id_is_refused_and_starts_nothing():
    # A tools/call is a request: without an id nobody could be told its outcome, so it must not run at all.
    marker = "e2e-no-id-" + uuid.uuid4().hex
    session = open_raw_session(CLIENT_NAME)
    try:
        answer = raw_request(rpc_message("tools/call", {"name": "get_server_status",
                                                        "arguments": {"projectName": marker}}), session=session)
        _assert_invalid_request(answer, None, "a tools/call without an id")
    finally:
        close_raw_session(session)
    history = call("get_mcp_history", {"tool": "get_server_status", "limit": 1000, "includeBodies": True})
    assert_ok(history, "read the call history back")
    # History records the exchange - the refusal itself - and nothing else: the tool produced no result.
    rows = [rec for rec in (history.structured or {}).get("records") or []
            if marker in (rec.get("requestJson") or "")]
    ran = [rec for rec in rows
           if rec.get("status") != "error" or str(INVALID_REQUEST) not in (rec.get("responseJson") or "")]
    if len(rows) != 1 or ran:
        _fail("a tools/call without an id must be recorded once, as the refusal it got, and must not run: %r" % rows)
    assert_no_diff("a refused call must not mutate the project")


@e2e_test(tool="_transport_session", kind="read")
def test_an_invalid_message_without_a_session_gets_the_invalid_request_answer():
    # Whether a message is a valid request is decided before its session is looked at: the client is told what is
    # wrong with the message, not that a session is missing.
    request_id = "e2e-invalid-" + uuid.uuid4().hex
    message = rpc_message("tools/list", {}, request_id)
    message["jsonrpc"] = "1.0"
    answer = raw_request(message)
    _assert_invalid_request(answer, request_id, "a JSON-RPC 1.0 message without a session")
    if SESSION_HEADER.lower() in json.dumps(answer.body or {}).lower():
        _fail("an invalid message must not be told about a missing session: %s" % _error_text(answer.body))


@e2e_test(tool="_transport_session", kind="read")
def test_get_mcp_history_answers_while_every_slot_is_busy():
    """get_mcp_history is one of the control tools (McpServer.CONTROL_TOOLS): every answer that leaves an outcome
    open sends the agent to it, so it must answer while all execution slots are held."""
    answered_while_every_slot_is_held("get_mcp_history", CLIENT_NAME)
    assert_no_diff("reading the call history must not change the project")
