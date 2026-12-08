"""Request validation before tool lookup; uses the shared live MCP transport."""

from harness import (_post, assert_contains, assert_error, assert_error_quality, assert_no_diff,
                     assert_ok, call, e2e_test)


@e2e_test(tool="_tool_call_validation", kind="read")
def test_missing_and_blank_tool_names_are_invalid_params():
    cases = [None, {}, {"arguments": {}}, {"name": None},
             {"name": ""}, {"name": " \t\n"}]
    for params in cases:
        response = _post("tools/call", params)
        error = response.get("error") or {}
        if "result" in response or error.get("code") != -32602:
            raise AssertionError("missing or blank params.name must be invalid params: %r" % response)
        assert_error_quality(error.get("message") or "", names=["params.name"],
                             suggests=["tools/list"], ctx="missing tool-name recovery")
    assert_no_diff("rejected tool lookup must not modify the fixture")


@e2e_test(tool="_tool_call_validation", kind="read")
def test_nonblank_unknown_tool_name_keeps_lookup_error():
    name = "__history_cards_nonexistent_tool__"
    response = _post("tools/call", {"name": name, "arguments": {}})
    error = response.get("error") or {}
    if "result" in response or error.get("code") != -32601 or name not in error.get("message", ""):
        raise AssertionError("a nonblank unknown name must retain its lookup error: %r" % response)
    assert_no_diff("unknown tool lookup must not modify the fixture")


@e2e_test(tool="_tool_call_validation", kind="read")
def test_unknown_argument_of_a_read_tool_runs_and_names_the_ignored_key():
    """#1137: a typo in an optional parameter name must not pass silently."""
    r = call("get_server_status", {"ful": True})
    assert_ok(r, "a read tool runs despite an unknown argument")
    ignored = (r.structured or {}).get("ignoredArguments")
    if ignored != ["ful"]:
        raise AssertionError("the answer must list the ignored key: %r" % (r.structured,))
    text = call("get_edt_version", {"ful": True})
    assert_ok(text, "a text read tool runs despite an unknown argument")
    assert_contains(text.text, "Ignored argument 'ful'", "the text answer carries the warning")
    clean = call("get_server_status", {})
    assert_ok(clean, "a call without unknown arguments")
    if "ignoredArguments" in (clean.structured or {}):
        raise AssertionError("no unknown argument, no ignoredArguments: %r" % (clean.structured,))
    assert_no_diff("a read call must not modify the fixture")


@e2e_test(tool="_tool_call_validation", kind="action")
def test_unknown_argument_of_a_write_tool_is_refused_before_any_action():
    """#1137: create_project with locaton (for location) must create nothing."""
    name = "E2EUnknownArg1137"
    r = call("create_project", {"projectKind": "externalObjects", "name": name,
                                "locaton": "/nonexistent-e2e-1137"})
    message = assert_error(r, "an unknown argument of a write tool")
    assert_error_quality(message, names=["locaton", "location"], suggests=["Accepted top-level parameters"],
                         ctx="the refusal names the key, the closest parameter and the accepted ones")
    assert_contains(message, "Nothing ran.", "the refusal says nothing ran")
    projects = call("list_projects", {})
    assert_ok(projects, "list_projects after the refusal")
    if name in (projects.text or ""):
        raise AssertionError("the refused call must not have created the project: %s" % projects.text[:300])
    assert_no_diff("a refused call must not modify the fixture")
