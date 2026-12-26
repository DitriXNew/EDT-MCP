"""Black-box contract tests for shared background-job polling."""

import os
import re

from harness import (
    PROJECT,
    E2ESkip,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_ok,
    call,
    e2e_test,
    failed_job,
)


WORKMATE_ENABLED = os.environ.get("EDT_MCP_WORKMATE_E2E", "").strip() not in (
    "", "0", "false", "no"
)


@e2e_test(tool="get_job_status", kind="read")
def test_get_job_status_unknown_id_is_actionable():
    unknown = "e2e-expired-background-job"
    result = call("get_job_status", {"jobId": unknown, "waitSeconds": 0})
    error = assert_error(result, "unknown background job")
    assert_error_quality(
        error,
        names=["jobId", unknown],
        suggests=["may have changed the project", "tool that originally created it", "new jobId", "get_job_status"],
    )
    assert_no_diff()


@e2e_test(tool="get_job_status", kind="read")
def test_get_job_status_missing_id_is_actionable():
    result = call("get_job_status", {})
    error = assert_error(result, "missing background job id")
    assert_error_quality(
        error,
        names=["jobId"],
        suggests=["tool that started the job"],
    )
    assert_no_diff()


@e2e_test(tool="get_job_status", kind="read")
def test_get_job_status_rejects_unsafe_wait():
    result = call(
        "get_job_status",
        {"jobId": "e2e-any-job", "waitSeconds": 46},
    )
    error = assert_error(result, "transport-unsafe polling wait")
    assert_error_quality(
        error,
        names=["waitSeconds", "46", "0 to 45"],
        suggests=["Pass 0", "omit it"],
    )
    assert_no_diff()


@e2e_test(tool="get_job_status", kind="read")
def test_get_job_status_reports_a_failed_job_as_an_error():
    """The poll of a job that FAILED is an error in both channels, not a success that says failed in its text."""
    revision = "no-such-revision-job-status-zzz"
    started = call("compare_configurations", {
        "projectName": PROJECT, "otherRevision": revision, "ancestorRevision": "HEAD", "waitSeconds": 0})
    assert_ok(started, "the start only accepts the job")
    job_id = re.search(r"^\| jobId \| ([^|]+) \|\s*$", started.text, re.MULTILINE).group(1).strip()
    for _ in range(4):
        polled = call("get_job_status", {"jobId": job_id, "waitSeconds": 30})
        if polled.is_error or "| status | running |" not in polled.text:
            break

    error = assert_error(polled, "poll of a failed job")
    # The wording is compare_configurations' own (its tests pin it); a linked worktree fails before the revision.
    assert error and not error.lstrip().startswith(("#", "{")), "the error is the owner's message: %r" % error
    payload = polled.structured
    assert payload["success"] is False and payload["jobId"] == job_id, payload
    assert polled.text.startswith(error), "the text channel carries the same error: %r" % polled.text
    job = failed_job(polled)
    assert job and job["owningTool"] == "compare_configurations" and job["elapsed"], payload
    assert job["progress"] and all(entry["at"] and entry["message"] for entry in job["progress"]), job
    assert "mutationCommitted" not in payload and "mutationOutcomeUnknown" not in payload, payload
    assert_no_diff()


@e2e_test(tool="get_job_status", kind="read")
def test_get_job_status_polls_a_real_workmate_job_when_enabled():
    if not WORKMATE_ENABLED:
        raise E2ESkip(
            "requires EDT_MCP_WORKMATE_E2E=1 and an enabled ask_workmate tool"
        )

    started = call(
        "ask_workmate",
        {
            "question": "Reply with exactly JOB_STATUS_E2E_OK. Do not call tools.",
            "maxToolRounds": 1,
            "timeoutSeconds": 30,
            "waitSeconds": 0,
        },
    )
    assert_ok(started, "start a real background job")
    match = re.search(r"^\| jobId \| ([^|]+) \|\s*$", started.text, re.MULTILINE)
    if not match:
        raise AssertionError("ask_workmate did not return a jobId: " + started.text)

    job_id = match.group(1).strip()
    polled = call("get_job_status", {"jobId": job_id, "waitSeconds": 5})
    failed = failed_job(polled)
    if failed:
        # Workmate not signed in, switched off or absent: the poll is the owner's error.
        assert failed["owningTool"] == "ask_workmate" and polled.structured["jobId"] == job_id, polled.structured
        assert_no_diff()
        return
    assert_ok(polled, "poll the real Workmate job")
    if "# Background job:" not in polled.text:
        raise AssertionError("missing shared job snapshot heading: " + polled.text)
    if "| owningTool | ask_workmate |" not in polled.text:
        raise AssertionError("snapshot did not retain the owning tool: " + polled.text)
    if "| jobId | %s |" % job_id not in polled.text:
        raise AssertionError("snapshot changed the jobId: " + polled.text)
    assert_no_diff()
