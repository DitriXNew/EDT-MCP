"""E2E contract tests for infobase_sessions.

The suite never terminates a session. It exercises validation and the real application-resolution
plus list boundary, including the structural difference between a readable empty list and an
unreachable standalone server.
"""

from harness import (
    E2ESkip,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    PROJECT,
    TESTS_PROJECT,
)


@e2e_test(tool="infobase_sessions", kind="action")
def test_missing_project_errors_clearly():
    r = call("infobase_sessions", {})
    e = assert_error(r, "missing projectName")
    assert_error_quality(e, names=["projectName"], ctx="required project is named")
    assert_no_diff("session validation must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_invalid_action_is_rejected_before_platform_access():
    r = call("infobase_sessions", {"projectName": PROJECT, "action": "disconnect"})
    e = assert_error(r, "invalid action")
    assert_error_quality(e, names=["action", "disconnect"], suggests=["'list', 'terminate'"],
                         ctx="closed action vocabulary")
    assert_no_diff("invalid session action must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_real_project_unknown_application_is_actionable():
    bad = "no_such_session_application_e2e_zzz"
    r = call("infobase_sessions", {
        "projectName": PROJECT,
        "applicationId": bad,
    })
    e = assert_error(r, "real project with unknown applicationId")
    assert_error_quality(e, names=[bad], suggests=["get_applications"],
                         ctx="unknown session application names its discovery route")
    assert_no_diff("failed session target resolution must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_terminate_requires_confirmation_and_one_selector():
    r = call("infobase_sessions", {
        "projectName": PROJECT,
        "action": "terminate",
        "sessionId": "42",
    })
    e = assert_error(r, "terminate without confirm")
    assert_contains(e, "confirm=true", "termination confirmation")

    r = call("infobase_sessions", {
        "projectName": PROJECT,
        "action": "terminate",
        "confirm": True,
    })
    e = assert_error(r, "confirmed terminate without selector")
    assert_contains(e, "exactly one", "one selector is required")

    r = call("infobase_sessions", {
        "projectName": PROJECT,
        "action": "terminate",
        "sessionId": "42",
        "all": True,
        "confirm": True,
    })
    e = assert_error(r, "two terminate selectors")
    assert_contains(e, "exactly one", "selectors are mutually exclusive")
    assert_no_diff("rejected termination calls must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_real_application_list_preserves_reachability_shape():
    apps_result = call("get_applications", {"projectName": PROJECT})
    assert_ok(apps_result, "discover applications for session-list boundary")
    envelope = apps_result.structured
    if not isinstance(envelope, dict) or not isinstance(envelope.get("applications"), list):
        raise AssertionError("get_applications must return its documented JSON envelope: %r" % envelope)

    applications = envelope["applications"]
    if not applications:
        r = call("infobase_sessions", {"projectName": PROJECT})
        e = assert_error(r, "project with no default application")
        assert_error_quality(e, names=[PROJECT], suggests=["get_applications"],
                             ctx="missing default application is actionable")
        assert_no_diff("session lookup must not touch project sources")
        raise E2ESkip("no infobase on this stand: the refusal was checked, a real session list was not")

    standalone = [a for a in applications if a.get("type", "").endswith("wst-server")]
    target = (standalone or applications)[0]
    application_id = target.get("id")
    if not application_id:
        raise AssertionError("discovered application must carry an id: %r" % target)

    r = call("infobase_sessions", {
        "projectName": PROJECT,
        "applicationId": application_id,
        "action": "list",
    })
    assert_ok(r, "real application session list")
    sc = r.structured
    if not isinstance(sc, dict) or sc.get("applicationId") != application_id:
        raise AssertionError("session result must echo the resolved application: %r" % sc)
    if not isinstance(sc.get("reachable"), bool):
        raise AssertionError("session result must carry boolean reachable: %r" % sc)

    if sc["reachable"]:
        sessions = sc.get("sessions")
        if not isinstance(sessions, list) or sc.get("count") != len(sessions):
            raise AssertionError("readable result must carry a count-consistent list: %r" % sc)
        required = {
            "sessionId", "sessionNumber", "applicationKind", "userName", "host",
            "startedAt", "lastActiveAt", "applicationKindIsDesigner",
        }
        for session in sessions:
            if not isinstance(session, dict) or not required.issubset(session):
                raise AssertionError("session record has the wrong shape: %r" % session)
            if "isEdtAgent" in session:
                raise AssertionError("session record must not claim EDT ownership: %r" % session)
            expected_designer_kind = session.get("applicationKind", "").lower() == "designer"
            if session.get("applicationKindIsDesigner") is not expected_designer_kind:
                raise AssertionError("Designer application-kind flag is inconsistent: %r" % session)
    else:
        if not sc.get("unreachableReason"):
            raise AssertionError("unreachable result must name its reason: %r" % sc)
        if "sessions" in sc:
            raise AssertionError("unreachable result must not masquerade as a session list: %r" % sc)

    assert_no_diff("session listing must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_extension_project_resolves_to_its_base_project_like_get_applications():
    """An extension project owns no applications; get_applications resolves it to the base
    project's, and infobase_sessions must do the same (issue #1056) instead of refusing with
    "has no default application" about the extension.

    The fixtures carry no infobase application (they live in the workspace and need the 1C
    platform), so the CI-safe branch is the refusal: it must name the BASE project and the
    discovery route, not the extension's missing default. When the environment does have
    applications, the call must succeed through the base project and echo it."""
    listed = call("get_applications", {"projectName": TESTS_PROJECT})
    assert_ok(listed, "get_applications on the extension fixture")
    inherited = listed.structured or {}
    applications = inherited.get("applications") or []

    if not applications:
        r = call("infobase_sessions", {"projectName": TESTS_PROJECT})
        e = assert_error(r, "extension project with no inherited application")
        # The extension's own name contains the base name as a substring, so the BASE project is
        # pinned by its quoted form in the refusal's own wording.
        assert_contains(e, "base project '%s'" % PROJECT, "the refusal names the base project")
        assert_contains(e, "No session was listed or terminated", "the refusal says nothing was touched")
        assert_not_contains(e, "has no default application",
                            "the extension's own missing default is not the cause")
        assert_no_diff("a refused session lookup must not touch project sources")
        return

    standalone = [a for a in applications if a.get("type", "").endswith("wst-server")]
    target = (standalone or applications)[0]
    application_id = target.get("id")
    if not application_id:
        raise AssertionError("discovered application must carry an id: %r" % target)
    r = call("infobase_sessions", {"projectName": TESTS_PROJECT, "applicationId": application_id,
                                   "action": "list"})
    assert_ok(r, "extension project with an inherited application")
    sc = r.structured
    if not isinstance(sc, dict) or sc.get("inheritedFromProject") != PROJECT:
        raise AssertionError("the result must name the base project it used: %r" % sc)
    if sc.get("project") != TESTS_PROJECT:
        raise AssertionError("the result must echo the REQUESTED project: %r" % sc)
    assert_no_diff("session listing must not touch project sources")


@e2e_test(tool="infobase_sessions", kind="action")
def test_option_like_message_refused_before_application_lookup():
    result = call("infobase_sessions", {"projectName": PROJECT,
                                        "applicationId": "__missing_security_probe__",
                                        "action": "terminate", "sessionId": "42",
                                        "confirm": True, "message": "--option"})
    error = assert_error(result, "dash-prefixed termination message")
    assert_contains(error, "Remove the leading dash from message", "ibcmd message validation")
    assert_no_diff("rejected termination must leave project sources unchanged")
