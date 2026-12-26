"""
e2e tests for apply_metadata_changes (kind: write-metadata).

apply_metadata_changes runs create/modify/delete steps on one project in one request: it checks the WHOLE batch first
(unknown fields inside a step, dependencies between steps), asks consent once, then runs the steps in order through the
delegated tools' own pipeline and STOPS at the first step that is not applied. The call is a background job: the
answer is inline when the job ended within waitSeconds, otherwise {success:true, status:"running", jobId} and the same
final JSON in get_job_status ## Result.

Each test restores the fixture (kind="write-metadata"); the disk is asserted before the model read-back.
"""

import json
import re
import time

from harness import (
    PROJECT,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_not_contains,
    assert_tree_unchanged,
    assert_ok,
    call,
    e2e_test,
    poll_disk_contains,
    read_disk,
    settle_or_fail,
    tree_snapshot,
    wait_for_project_ready,
)

_JOB_STATE_RE = re.compile(r"^# Background job: (\S+)", re.MULTILINE)
_JOB_RESULT_MARKER = "\n## Result\n\n"


def _poll_job(job_id, ctx):
    deadline = time.monotonic() + 300
    while True:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
        assert_ok(status, ctx + ": poll the batch job")
        state = _JOB_STATE_RE.search(status.text)
        if (state.group(1) if state else "") != "running":
            return status
        assert time.monotonic() < deadline, "%s: job %s still running: %s" % (ctx, job_id, status.text)


def _job_result(status, ctx):
    assert "# Background job: done" in status.text and _JOB_RESULT_MARKER in status.text, \
        "%s: %s" % (ctx, status.text)
    return json.loads(status.text.split(_JOB_RESULT_MARKER, 1)[1])


def _final(r, ctx):
    """The final batch answer: inline, or the polled job result of a still-running job."""
    s = r.structured or {}
    if s.get("status") == "running" and s.get("jobId"):
        return _job_result(_poll_job(s["jobId"], ctx), ctx)
    return s


def _apply(operations, ctx, **extra):
    args = {"projectName": PROJECT, "operations": operations, "waitSeconds": 45}
    args.update(extra)
    return _final(call("apply_metadata_changes", args), ctx)


def _catalogs():
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "catalogs"})
    assert_ok(r, "read-back: list catalogs")
    return r.text


def _mdo(name):
    return "src/Catalogs/%s/%s.mdo" % (name, name)


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_two_typos_both_named_zero_writes():
    settle_or_fail("apply_metadata_changes preflight")
    r = call("apply_metadata_changes", {"projectName": PROJECT, "operations": [
        {"action": "create", "fqn": "Catalog.E2EBatchTypoOk"},
        {"action": "modify", "fqn": "Catalog.Catalog.Attribute.NoSuchOne",
         "properties": [{"name": "synonym", "value": "x", "language": "en"}]},
        {"action": "modify", "fqn": "Catalog.Catalog.Attribute.NoSuchTwo",
         "properties": [{"name": "synonym", "value": "y", "language": "en"}]},
    ]})
    data = r.structured
    assert data.get("success") is False and data.get("reason") == "invalidBatch", data
    assert [e["operationIndex"] for e in data["errors"]] == [1, 2], data
    assert all(e["reason"] == "invalidNow" for e in data["errors"]), data
    assert data["completedSteps"] == [] and data["notExecutedSteps"] == [0, 1, 2], data
    assert data["persistenceState"] == "unchanged" and data["retry"]["safe"] is True, data
    assert "E2EBatchTypoOk" not in _catalogs(), "nothing of a refused batch may be written"
    assert_no_diff("a refused batch writes nothing")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_unknown_kinds_in_later_steps_refused_before_mutation():
    settle_or_fail("apply_metadata_changes unknown kinds")
    r = call("apply_metadata_changes", {"projectName": PROJECT, "operations": [
        {"action": "create", "fqn": "Catalog.E2EBatchKind"},
        {"action": "create", "fqn": "Catalog.E2EBatchKind.Attribute.Weight"},
        {"action": "create", "fqn": "Catalogue.E2EBatchKind2"},
        {"action": "create", "fqn": "Catalog.E2EBatchKind.Atribute.Height"},
    ], "confirm": True})
    data = r.structured
    assert data.get("success") is False and data.get("reason") == "invalidBatch", data
    assert [(e["operationIndex"], e["reason"]) for e in data["errors"]] == [
        (2, "invalidArgument"), (3, "invalidArgument")], data
    assert_contains(data["errors"][0]["error"], "Unknown metadata type 'Catalogue'", "the unknown type is named")
    assert_contains(data["errors"][1]["error"], "has no 'Atribute' members. It accepts: Attribute", "and the kind")
    assert data["completedSteps"] == [] and data["notExecutedSteps"] == [0, 1], data
    assert data["persistenceState"] == "unchanged" and data["retry"]["safe"] is True, data
    assert "E2EBatchKind" not in _catalogs(), "nothing of a refused batch may be written"
    assert_no_diff("a refused batch writes nothing")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_unknown_field_inside_operation_refused_before_mutation():
    settle_or_fail("apply_metadata_changes unknown field")
    r = call("apply_metadata_changes", {"projectName": PROJECT, "operations": [
        {"action": "create", "fqn": "Catalog.E2EBatchUnknown"},
        {"action": "create", "fqn": "Catalog.E2EBatchUnknown2", "bogusField": 1},
        {"action": "create", "fqn": "Catalog.E2EBatchUnknown3", "confirm": True},
    ]})
    data = r.structured
    assert data.get("reason") == "invalidBatch", data
    by_index = {e["operationIndex"]: e for e in data["errors"]}
    assert by_index[1]["reason"] == "unknownField", data
    assert_contains(by_index[1]["error"], "bogusField", "the unknown key is named")
    assert by_index[2]["reason"] == "forbiddenStepKey", data
    assert_contains(by_index[2]["error"], "confirm", "the batch-level key is named")
    assert "E2EBatchUnknown" not in _catalogs()
    assert_no_diff("a refused batch writes nothing")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_create_then_modify_chain_applies_both_with_step_markers():
    settle_or_fail("apply_metadata_changes chain")
    top = "E2EBatchChain"
    data = _apply([
        {"action": "create", "fqn": "Catalog." + top},
        {"action": "create", "fqn": "Catalog.%s.Attribute.Weight" % top},
        {"action": "modify", "fqn": "Catalog.%s.Attribute.Weight" % top,
         "properties": [{"name": "synonym", "value": "Weight kg", "language": "en"}]},
    ], "chain")
    assert data.get("success") is True and data.get("action") == "executed", data
    assert data["completedSteps"] == [0, 1, 2] and data["notExecutedSteps"] == [], data
    assert [s["status"] for s in data["steps"]] == ["applied"] * 3, data
    assert data["steps"][0]["result"].get("action") == "created", data["steps"][0]
    assert data["steps"][2]["result"].get("action") == "modified", data["steps"][2]
    mdo = poll_disk_contains(_mdo(top), "<name>Weight</name>", ctx="the chain must be on disk")
    assert "Weight kg" in mdo, mdo[:800]
    assert_contains(_catalogs(), top, "model read-back")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_failure_at_step_three_reports_completed_failed_and_not_executed():
    settle_or_fail("apply_metadata_changes failure")
    top = "E2EBatchFail"
    steps = [
        {"action": "create", "fqn": "Catalog." + top},
        {"action": "create", "fqn": "Catalog.%s.Attribute.Weight" % top},
        {"action": "modify", "fqn": "Catalog.%s.Attribute.Weight" % top,
         "properties": [{"name": "noSuchPropertyAtAll", "value": "x"}]},
        {"action": "create", "fqn": "Catalog.E2EBatchNeverRuns"},
    ]
    data = _apply(steps, "failure at step three")
    assert data.get("success") is False and data.get("action") == "stopped", data
    assert data["completedSteps"] == [0, 1], data
    assert data["failedStep"]["index"] == 2 and data["failedStep"]["reason"] == "stepFailed", data
    assert data["notExecutedSteps"] == [3], data
    assert [s["status"] for s in data["steps"]] == ["applied", "applied", "failed", "notExecuted"], data
    assert data["retry"]["safe"] is True and data["retry"]["remainingOperations"] == steps[2:], data
    assert data.get("mutationCommitted") is True, "applied steps 0-1 are a commit: %r" % (data,)
    assert "mutationOutcomeUnknown" not in data, data
    assert data.get("jobId"), "the final answer names its job for the retry check: %r" % (data,)
    assert data.get("appliedNotPersistedSteps") == [], data
    poll_disk_contains(_mdo(top), "<name>Weight</name>", ctx="steps 0-1 stay applied on disk")
    text = _catalogs()
    assert top in text and "E2EBatchNeverRuns" not in text, text


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_predefined_hierarchy_refusal_stops_before_writing():
    owner = "Catalog.Catalog"
    plain = owner + ".Predefined.E2EPlain"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": plain}), "seed plain item")
    assert_contains(read_disk(_mdo("Catalog")), "<name>E2EPlain</name>")
    before = tree_snapshot()
    for action, fqn in (("create", owner + ".Predefined.E2EGroup"), ("modify", plain)):
        steps = [{"action": action, "fqn": fqn, "properties": [{"name": "description", "value": "Changed"},
                                                              {"name": "isFolder", "value": True}]},
                 {"action": "create", "fqn": owner + ".Predefined.E2ESkipped"}]
        data = _apply(steps, "refuse a folder in a flat catalog")
        assert data["success"] is False and data["action"] == "stopped", data
        assert data["completedSteps"] == [] and data["notExecutedSteps"] == [1], data
        assert "mutationCommitted" not in data and "mutationOutcomeUnknown" not in data, data
        failed = data["failedStep"]
        assert failed["index"] == 0 and failed["reason"] == "stepFailed" and failed["fqn"] == fqn, data
        assert_error_quality(failed["message"], names=[owner, "is not hierarchical"],
                             suggests=["plain item at the top level"])
        assert_tree_unchanged(before, "refused " + action + " step")
        details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
        assert_ok(details, "read back the flat catalog")
        assert_contains(details.text, "| E2EPlain | - | E2EPlain | - | No | - |")
        assert_not_contains(details.text, "E2EGroup")
        assert_not_contains(details.text, "E2ESkipped")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_resend_full_batch_refused_without_writes_and_remaining_operations_succeed():
    settle_or_fail("apply_metadata_changes resend")
    top = "E2EBatchResend"
    first = [
        {"action": "create", "fqn": "Catalog." + top},
        {"action": "create", "fqn": "Catalog.%s.Attribute.Weight" % top},
    ]
    data = _apply(first, "resend: first")
    assert data.get("success") is True, data
    poll_disk_contains(_mdo(top), "<name>Weight</name>", ctx="the first batch must be on disk")
    wait_for_project_ready()
    again = _apply(first, "resend: full batch again")
    assert again.get("reason") == "invalidBatch", again
    assert [e["reason"] for e in again["errors"]] == ["invalidNow", "invalidNow"], again
    assert_contains(again["errors"][0]["error"], "get_job_status", "the error names the check of the previous job")
    rest = _apply([{"action": "modify", "fqn": "Catalog.%s.Attribute.Weight" % top,
                    "properties": [{"name": "synonym", "value": "Weight", "language": "en"}]}], "resend: remaining")
    assert rest.get("success") is True and rest["completedSteps"] == [0], rest


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_atomic_and_continue_on_error_refused_up_front():
    for key in ("atomic", "continueOnError"):
        r = call("apply_metadata_changes", {"projectName": PROJECT, key: True,
                                            "operations": [{"action": "create", "fqn": "Catalog.E2EBatchAtomic"}]})
        message = assert_error(r, "the %s mode does not exist" % key)
        assert_contains(message, key, "the unknown argument is named")
    assert "E2EBatchAtomic" not in _catalogs()
    assert_no_diff("a refused call writes nothing")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_delete_step_requires_preview_then_confirm_with_expected_hash():
    settle_or_fail("apply_metadata_changes delete")
    target = "E2EBatchDelete"
    created = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + target})
    assert_ok(created, "seed the delete target")
    poll_disk_contains(_mdo(target), "<name>%s</name>" % target, ctx="the target must be on disk")
    wait_for_project_ready()
    ops = [{"action": "delete", "fqn": "Catalog." + target}]
    preview = _apply(ops, "delete preview")
    assert preview.get("action") == "preview" and preview.get("contentHash"), preview
    assert preview["steps"][0]["status"] == "previewed", preview
    assert target in _catalogs(), "a preview must not delete"
    missing = _apply(ops, "confirm without a hash", confirm=True)
    assert missing.get("reason") == "hashMismatch", missing
    wrong = _apply(ops, "confirm with a wrong hash", confirm=True, expectedHash="0" * 64)
    assert wrong.get("reason") == "hashMismatch", wrong
    assert target in _catalogs(), "a refused confirm must not delete"
    done = _apply(ops, "confirmed delete", confirm=True, expectedHash=preview["contentHash"])
    assert done.get("success") is True and done["completedSteps"] == [0], done
    assert target not in _catalogs(), "the confirmed batch must delete the target"


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_rename_action_refused_unsupported():
    r = call("apply_metadata_changes", {"projectName": PROJECT, "operations": [
        {"action": "rename", "fqn": "Catalog.Catalog", "newName": "Renamed"}]})
    # The protocol's schema check refuses the undeclared action before the tool runs; the schema's
    # action description names rename_metadata_object as the way on.
    error = assert_error(r, "a rename step")
    assert_error_quality(error, names=["operations[0].action", "rename"], suggests=["create", "modify", "delete"])
    assert_contains(error, "Nothing ran", "the refusal says nothing ran")
    assert_no_diff("a refused batch writes nothing")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_apply_metadata_changes_wait_seconds_zero_returns_job_and_get_job_status_carries_the_same_result():
    settle_or_fail("apply_metadata_changes job")
    top = "E2EBatchJob"
    r = call("apply_metadata_changes", {"projectName": PROJECT, "waitSeconds": 0,
                                        "operations": [{"action": "create", "fqn": "Catalog." + top}]})
    s = r.structured
    assert s.get("success") is True and s.get("status") == "running" and s.get("jobId"), s
    assert "action" not in s, "the pending answer is accepted-only: %r" % (s,)
    result = _job_result(_poll_job(s["jobId"], "job round trip"), "job round trip")
    assert result.get("success") is True and result["completedSteps"] == [0], result
    assert result.get("jobId") == s["jobId"], "the polled answer names the same job: %r" % (result,)
    poll_disk_contains(_mdo(top), "<name>%s</name>" % top, ctx="the job's create must be on disk")


@e2e_test(tool="apply_metadata_changes", kind="write-metadata")
def test_batch_retypes_new_attribute():
    settle_or_fail("batch retype")
    top = "E2EBatchRetype1503"
    attr = "Catalog." + top + ".Attribute.Amount"
    steps = [
        {"action": "create", "fqn": "Catalog." + top},
        {"action": "create", "fqn": attr},
        {"action": "modify", "fqn": attr, "properties": [
            {"name": "type", "value": {"types": [{"kind": "Number", "precision": 10, "scale": 2}]}}]},
    ]
    preview = _apply(steps, "dry run", confirm=False)
    assert preview["action"] == "preview" and top not in _catalogs(), preview
    result = _apply(steps, "approved retype")
    assert result["completedSteps"] == [0, 1, 2] and result["success"] is True, result
    disk = read_disk(_mdo(top))
    assert "<name>Amount</name>" in disk and "<precision>10</precision>" in disk and "<scale>2</scale>" in disk
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [attr], "assignable": True})
    assert_ok(details)
    assert_contains(details.text, "Number(10, 2, Signed)")
