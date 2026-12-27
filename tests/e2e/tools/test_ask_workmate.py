"""Black-box contract tests for asynchronous ask_workmate jobs.

ask_workmate ships DISABLED: it hands the question to an external plugin that
reaches a cloud service and can change the configuration with its own tools. So the
default-off contract is what runs everywhere, including CI, and everything that
actually calls the tool is opt-in - on a default server those calls answer with the
shared "disabled by the user" text instead of the behaviour under test.
"""

import os
import re

from harness import (
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_ok,
    e2e_test,
    call,
    failed_job,
    E2ESkip,
    _post,
)

# Opt-in gate for the parts that call the tool: set EDT_MCP_WORKMATE_E2E=1 on a stand
# where the operator enabled ask_workmate in the preferences.
WORKMATE_ENABLED = os.environ.get("EDT_MCP_WORKMATE_E2E", "").strip() not in (
    "", "0", "false", "no")


def _advertised_tools():
    raw = _post("tools/list", {})
    return set(t["name"] for t in (raw.get("result", {}).get("tools", []) or []))


def _requires_enabled_workmate():
    if not WORKMATE_ENABLED:
        raise E2ESkip("ask_workmate is disabled by default; set EDT_MCP_WORKMATE_E2E=1 "
                      "on a stand where the operator enabled it")


@e2e_test(tool="ask_workmate", kind="read")
def test_ask_workmate_is_disabled_by_default_and_refused():
    """A default server must NOT advertise ask_workmate, and must refuse to run it.

    Mutation check: a wrong default, a preset, or a "Restore Defaults" that clears the
    disabled set would put a tool that talks to an external cloud service - and can
    edit this configuration through Workmate - back in everyone's hands silently.
    """
    if WORKMATE_ENABLED:
        raise E2ESkip("this stand has ask_workmate ENABLED on purpose; the default-off "
                      "contract is asserted on a default server")

    if "ask_workmate" in _advertised_tools():
        raise AssertionError(
            "ask_workmate must be DISABLED by default: it appeared in tools/list.")

    # The shared disabled-tool path answers with TEXT flagged isError and no structured
    # payload: a refusal rather than a failure of the tool, but not a success either.
    r = call("ask_workmate", {"question": "anything"})
    expected = "Tool 'ask_workmate' is disabled by the user"
    if expected not in (r.text or ""):
        raise AssertionError(
            "a disabled tool must answer with the shared disabled-path message %r, got: %r"
            % (expected, (r.text or "")[:300]))
    # ... and it is flagged as an error. Nothing ran, so a success would record an empty answer
    # as this tool's output - and enablement can change between a client's tools/list and its
    # next call, so a JSON tool's advertised outputSchema would otherwise be violated by a plain
    # text success (#574). An error result is exempt from that obligation.
    if not r.is_error:
        raise AssertionError(
            "a disabled tool must answer with isError:true, got a success: %r" % (r.text or "")[:300])
    if r.structured:
        raise AssertionError(
            "the disabled path carries no structured payload - anything here means the "
            "tool RAN: %r" % r.structured)

    assert_no_diff("a refused call must not touch the project on disk")


@e2e_test(tool="ask_workmate", kind="read")
def test_ask_workmate_real_answer_or_actionable_environment_error():
    _requires_enabled_workmate()
    sentinel = "EDT_MCP_WORKMATE_E2E_OK"
    result = call("ask_workmate", {
        "question": (
            "Reply with EDT_MCP_WORKMATE_E2E_OK followed by the exact manual_id "
            "specified for JShellManual in the bridge instructions prepended "
            "to this question, and no other text. "
            "Do not call tools."
        ),
        "shareMcpTools": True,
        "maxToolRounds": 1,
        "timeoutSeconds": 30,
        "waitSeconds": 5,
    })

    if failed_job(result):
        # The job failed within the start call: the same error a poll gives.
        status, job_id = "failed", result.structured["jobId"]
        assert result.structured["success"] is False, result.structured
        assert failed_job(result)["owningTool"] == "ask_workmate", result.structured
    else:
        assert_ok(result, "start Workmate background job")
        status, job_id = _job_status_and_id(result.text)
    for _ in range(7):
        if status != "running":
            break
        result = call("get_job_status", {"jobId": job_id, "waitSeconds": 5})
        if failed_job(result):
            status, polled_id = "failed", result.structured["jobId"]
        else:
            assert_ok(result, "poll Workmate background job")
            status, polled_id = _job_status_and_id(result.text)
        if polled_id != job_id:
            raise AssertionError(
                "ask_workmate changed jobId while polling: %s -> %s"
                % (job_id, polled_id)
            )

    if status == "running":
        raise AssertionError("Workmate job did not reach a terminal state: " + result.text)
    if status == "done":
        if sentinel not in result.text:
            raise AssertionError(
                "installed Workmate did not return the requested sentinel: "
                + result.text
            )
        if "active_workbench" not in result.text:
            raise AssertionError(
                "Workmate did not receive the supported Eclipse bridge manual id: "
                + result.text
            )
    elif status == "failed":
        error = result.text
        if "is not installed" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate", "OSGi bundle"],
                suggests=["Install New Software", "restart EDT", "retry ask_workmate"],
            )
        elif "installed but switched off" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate", "ISettings.isEnabled"],
                suggests=["Window > Preferences", "retry ask_workmate"],
            )
        elif "has no valid access key" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate", "ISettings.hasClientToken"],
                suggests=["1C ITS portal", "1C:Workmate > Access key", "retry ask_workmate"],
            )
        elif "Incompatible 1C:Workmate version or structure" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate"],
                suggests=["1.0.5", "1.0.7", "1.1.0", "update EDT-MCP", "retry ask_workmate"],
            )
        elif "binds every conversation to an EDT project" in error:
            assert_error_quality(
                error,
                names=["projectName", "open EDT project"],
                suggests=["list_projects", "retry ask_workmate"],
            )
            if "Install New Software" in error or "Install a supported" in error:
                raise AssertionError(
                    "PROJECT_REQUIRED must not advise reinstalling Workmate: " + error
                )
        elif "installed but not initialized" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate"],
                suggests=["Open Workmate", "restart EDT", "retry"],
            )
        elif "did not answer within" in error or "total timeoutSeconds budget" in error:
            assert_error_quality(
                error,
                names=["30 seconds"],
                suggests=["larger timeoutSeconds", "network status"],
            )
        elif "failed to answer" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate"],
                suggests=["sign-in", "network", "settings", "retry"],
            )
        elif "returned an empty answer" in error:
            # No "retry" here on purpose: the question had already been dispatched, so the
            # message must send the caller to look before repeating the work.
            assert_error_quality(
                error,
                names=["1C:Workmate"],
                suggests=["inspect", "signed in", "configured"],
            )
        elif "failed after the request had been sent" in error:
            assert_error_quality(
                error,
                names=["1C:Workmate"],
                suggests=["Do NOT simply repeat", "get_project_errors",
                          "start a new ask_workmate job"],
            )
            if "returned a tool call as text" in error:
                assert failed_job(result)["owningTool"] == "ask_workmate", result.structured
                assert result.structured["success"] is False, result.structured
                assert result.structured["mutationOutcomeUnknown"] is True, result.structured
                assert re.search(
                    r"1C:Workmate returned a tool call as text after [0-5] continuation\(s\)\. "
                    r"No tool ran from that text\. Try skillName 'edt' or ask a narrower question\.",
                    error,
                ), error
        else:
            raise AssertionError("unexpected ask_workmate error contract: " + error)
    else:
        raise AssertionError("unexpected ask_workmate status: " + status)

    assert_no_diff()


@e2e_test(tool="ask_workmate", kind="read")
def test_ask_workmate_missing_question_is_actionable_without_workmate():
    _requires_enabled_workmate()
    result = call("ask_workmate", {})
    error = assert_error(result, "missing start mode")
    assert_error_quality(
        error,
        names=["question", "workmateTool"],
        suggests=["get_job_status"],
    )
    assert_no_diff()


@e2e_test(tool="ask_workmate", kind="read")
def test_ask_workmate_rejects_unsupported_mode_without_workmate():
    _requires_enabled_workmate()
    result = call("ask_workmate", {"question": "q", "mode": "jshell"})
    error = assert_error(result, "unsupported Workmate mode")
    assert_error_quality(
        error,
        names=["mode", "jshell"],
        suggests=["answer", "chat", "pass workmateTool instead", "retry ask_workmate"],
    )
    assert_no_diff()


@e2e_test(tool="ask_workmate", kind="read")
def test_ask_workmate_rejects_blank_workmate_tool_without_workmate():
    _requires_enabled_workmate()
    result = call("ask_workmate", {"workmateTool": "   "})
    error = assert_error(result, "blank workmateTool")
    assert_error_quality(
        error,
        names=["workmateTool", "JShellSession"],
        suggests=["non-empty name", "retry ask_workmate"],
    )
    assert_no_diff()


def _job_status_and_id(markdown):
    status_match = re.search(
        r"^# Background job: (running|done|failed|cancelled)\s*$",
        markdown,
        re.MULTILINE,
    )
    id_match = re.search(r"^\| jobId \| ([^|]+) \|\s*$", markdown, re.MULTILINE)
    if not status_match or not id_match:
        raise AssertionError("invalid ask_workmate job markdown: " + markdown)
    return status_match.group(1), id_match.group(1).strip()


@e2e_test(tool="ask_workmate", kind="read")
def test_direct_tool_requires_windowed_consent():
    """Opt in on a windowed stand with Ask always, no session grant and no environment bypass.
    Press Reject on the EDT dialog. The test supplies no script or executable input.
    """
    _requires_enabled_workmate()
    if os.environ.get("EDT_MCP_WORKMATE_REJECT_E2E") != "1":
        raise E2ESkip("set EDT_MCP_WORKMATE_REJECT_E2E=1 and reject the direct tool prompt")
    result = call("ask_workmate", {"workmateTool": "JShell"})
    error = assert_error(result, "reject direct Workmate invocation before job admission")
    assert "Operation declined by user" in error, error
    assert_no_diff("rejecting a direct call must leave the project untouched")
