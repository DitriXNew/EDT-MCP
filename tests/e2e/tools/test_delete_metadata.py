"""
e2e tests for delete_metadata (kind: write-metadata).

delete_metadata deletes a metadata node (a top-level object or a subordinate member:
attribute / tabular section / dimension / resource / enum value) addressed by a 1C
full-name FQN. A TOP-LEVEL object goes via EDT's refactoring service, which cleans up
the references it CAN auto-clean in BSL code, forms and other metadata (one it cannot
blocks the delete instead); a form object / form member / XDTO member is removed from
its own container with no reference cascade at all. It folds the former delete_metadata_object onto the unified
`fqn` parameter and the shared MetadataNodeResolver.

JSON-responseType tool (payload in r.structured). Two-phase:
  * confirm absent/false -> PREVIEW: action="preview", refactoringTitle, items,
    blocking, blockingReferences, blockingReferencesCount, message. Model NOT mutated.
  * confirm=true         -> EXECUTE: action="executed"; the node is gone. On the
    md-refactoring path its auto-cleanable references are cleaned too (with force,
    the ones that blocked are left dangling); a form / XDTO member gets no cleanup.

reset: kind="write-metadata" -> the orchestrator runs reset_model() (clean_project,
discarding the unsaved delete) AFTER each test, so each test starts clean.

Fixture inventory (TestConfiguration, English Names):
  Catalog.Catalog (attribute "Attribute", form ItemForm), CommonModule.Error/OK/Calc/DrySignal,
  CommonForm.Form, Subsystem.Subsystem, CommonAttribute.CommonAttribute,
  SessionParameter.SessionParameter.
"""

import json
import re
import time

from harness import (
    module_address,
    module_file,
    call,
    assert_no_marker_fields,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    assert_no_diff_rel,
    PROJECT_REL,
    assert_tree_unchanged,
    assert_diff_contains,
    assert_disk_lacks,
    assert_disk_path_gone,
    poll_disk_path_gone,
    poll_disk_lacks,
    poll_disk_contains,
    poll_disk_contains_all,
    read_disk,
    tree_snapshot,
    settle_or_fail,
    wait_for_project_ready,
    wait_for_named_projects_ready,
    e2e_test,
    PROJECT,
    TESTS_PROJECT,
    EXT_OBJECTS_PROJECT,
)


# The fixture Catalog's own .mdo — the file a member delete under Catalog.Catalog has to rewrite,
# because a member's container IS its owning top object.
_CATALOG_MDO = "src/Catalogs/Catalog/Catalog.mdo"


def _list_commonmodules():
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "commonModules"})
    assert_ok(r, "read-back: list commonModules")
    return r.text


def _uncalled_module(name):
    """A fresh common module nothing calls: a BSL caller would block its plain delete (#1371)."""
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + name}),
              "create the uncalled CommonModule." + name)
    wait_for_project_ready()
    assert_contains(_list_commonmodules(), "| " + name + " ", "baseline: CommonModule.%s must exist" % name)
    return "CommonModule." + name


def _list_catalogs():
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "catalogs"})
    assert_ok(r, "read-back: list catalogs")
    return r.text


# ──────────────────────────────────────────────────────────────────────────────
# Happy — CONFIRM deletes (verified by model read-back + disk)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_top_object_gone_from_model_and_disk():
    # Settle first, so this measures the delete rather than a backlog it inherited.
    settle_or_fail("this delete (its Configuration.mdo export is asserted below)")
    assert_contains(_list_commonmodules(), "Calc", "baseline: CommonModule.Calc must exist")

    # The extension's tests_SampleTests calls Calc.Add, a BSL caller that blocks without force (#1371).
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule.Calc", "confirm": True,
                                 "force": True})
    assert_ok(r, "delete CommonModule.Calc (confirm=true, force=true)")
    assert r.structured is not None, "a JSON tool must return structuredContent"
    assert r.structured.get("action") == "executed", \
        "confirm=true must take the execute branch (action=executed): %r" % (r.structured,)
    assert r.structured.get("fqn") == "CommonModule.Calc", "must echo the target fqn"
    callers = [row.get("referencingObject") for row in r.structured.get("blockingReferences") or []]
    assert TESTS_PROJECT + "/CommonModules/tests_SampleTests/Module.bsl" in callers, \
        "the extension's BSL caller is reported as left dangling: %r" % (r.structured,)

    # The two files are asserted DIFFERENTLY, and the difference is the whole point of #408.
    #
    # #406 gave the write tools an export barrier, but a barrier that only WAITS is ordered with an
    # export only when the same call SUBMITTED it. Until #408 the generic mdclass delete path
    # submitted nothing at all - the refactoring scheduled its own save - so "is the export segment
    # quiet?" could answer yes truthfully and too early. That is not theory: on run 31728870176 the
    # Configuration.mdo assertion below failed at 6.34s (the call returned on its own, nowhere near
    # the 60s deadline) with the object's own .mdo ALREADY gone, Configuration.mdo not yet
    # rewritten, and none of the barrier's failure markers in that shard's EDT log.
    #
    # Now the delete queues the export of the CONTAINER that registers the deleted node - here the
    # Configuration - before the barrier runs, so nothing of THIS call's export is still queued
    # when it answers, and the file is read immediately. (Which is what makes the read fair, not a
    # promise about the bytes: the platform logs a per-file write failure and completes the
    # computation anyway, so a drained queue never means "the write succeeded" - the assertion
    # below is what checks that.)
    #
    # The object's OWN .mdo is still polled, and deliberately: EDT builds a save task by looking the
    # FQN up in the transaction, so an FQN that no longer resolves yields no task, and that file
    # cannot be resubmitted by anyone but the refactoring. Asserting more than the tool promises is
    # the same defect as promising more than it does.
    #
    # Why both files at all: they are SEPARATE export tasks with no ordering between them, so the
    # tree passes through a state where Configuration.mdo still references an object whose own file
    # is already gone.
    #
    # ORDER MATTERS HERE, and it is the difference between a proof and a decoration: the immediate
    # assertion has to be the FIRST thing after the call. Putting the 10s poll first would hand a
    # build that queued nothing ten seconds to finish, and the "immediate" read below would then
    # pass on the very defect it exists to catch.
    #
    # assert_disk_lacks, not poll_disk_lacks: the polling helper treats a MISSING file as "lacks",
    # so it would also pass if Configuration.mdo vanished entirely. The claim is that the file is
    # present and already correct the moment the call returned.
    assert_disk_lacks("src/Configuration/Configuration.mdo", "CommonModule.Calc",
                      ctx="delete must remove the Configuration.mdo collection reference")
    poll_disk_path_gone("src/CommonModules/Calc/Calc.mdo",
                        ctx="delete must remove the object's own .mdo from disk")

    after = _list_commonmodules()
    assert_not_contains(after, "| Calc ", "CommonModule.Calc must be GONE from the model")
    assert_contains(after, "OK", "sibling CommonModule.OK must survive a targeted delete")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_member_attribute():
    # Create a uniquely-named attribute, let the model settle, then delete it by FQN.
    attr = "E2EDelAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute to delete")
    settle_or_fail("this delete (the owner .mdo export is asserted below)")
    # POSITIVE CONTROL for the disk assertion after the delete. create_metadata reports success
    # even when its own export did not complete, so without this the "gone from the owner .mdo"
    # check below would also pass on a token that never got written - the failure mode and the
    # pass would be the same observation.
    poll_disk_contains(_CATALOG_MDO, "<name>%s</name>" % attr,
                       ctx="baseline: the seeded attribute must be in the owner .mdo before it is deleted")

    russian_fqn = "Справочник.Catalog.Реквизит." + attr
    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": russian_fqn})
    assert_ok(preview, "preview the member through Russian structural tokens")
    assert preview.structured.get("fqn") == "Catalog.Catalog.Attribute." + attr, preview.structured
    r = call("delete_metadata", {
        "projectName": PROJECT,
        "fqn": russian_fqn,
        "confirm": True,
    })
    assert_ok(r, "delete the seeded attribute")
    assert r.structured.get("fqn") == "Catalog.Catalog.Attribute." + attr, r.structured
    assert r.structured.get("action") == "executed", "member delete must execute: %r" % (r.structured,)
    # #408: a confirmed delete states the project it wrote in, so the barrier waits for the export
    # of THAT project rather than for whatever the arguments named. The cascade participants are
    # awaited too but deliberately NOT listed here - "the platform may have written there" must not
    # be published under a name that says "wrote".
    assert r.structured.get("writtenProjects") == [PROJECT],         "a confirmed delete must publish the project it wrote in: %r" % (
            r.structured.get("writtenProjects"),)
    # The member half of #408, and it must come BEFORE any other MCP round trip: a member's
    # container IS its owning top object, so the owner .mdo is the file this call queued the export
    # of, and it has to be correct the moment the call returned. An intervening call is time an
    # early-returning build could use to finish, which is how the assertion stops testing anything.
    assert_disk_lacks(_CATALOG_MDO, "<name>%s</name>" % attr,
                      ctx="a member delete must remove the attribute from the owner .mdo")
    # MODEL read-back, next to the disk one: "gone from the file" and "gone from the model" are
    # separate claims, and a delete that satisfied only one of them is exactly the drift this suite
    # exists to catch.
    details = call("get_metadata_details",
                   {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog"], "full": True})
    assert_ok(details, "read back the owner after the member delete")
    assert_not_contains(details.text, attr, "the deleted attribute must be GONE from the model")
    # The parent catalog must survive a member delete.
    assert_contains(_list_catalogs(), "| Catalog ",
                    "a member delete must NOT delete the parent Catalog.Catalog")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_command_member():
    # A Command child (a new kind create_metadata can address) is deletable by FQN.
    cmd = "E2EDelCmd"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Command." + cmd}),
              "seed command to delete")
    wait_for_project_ready()

    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Command." + cmd, "confirm": True,
    })
    assert_ok(r, "delete the seeded command")
    assert r.structured.get("action") == "executed", "command delete must execute: %r" % (r.structured,)
    assert_contains(_list_catalogs(), "| Catalog ", "the parent catalog must survive a command delete")
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", cmd,
                    ctx="the deleted command must be gone from the owner .mdo")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_nested_tabular_section_attribute():
    # A NESTED member (depth-6) is deletable: resolveExisting resolves the leaf and the refactoring
    # service removes it.
    ts, attr = "E2EDelTab", "E2EDelNestedAttr"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.TabularSection." + ts}),
              "seed tabular section")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.TabularSection.%s.Attribute.%s" % (ts, attr)}), "seed nested attribute")
    wait_for_project_ready()

    r = call("delete_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.TabularSection.%s.Attribute.%s" % (ts, attr), "confirm": True,
    })
    assert_ok(r, "delete the nested tabular-section attribute (depth-6)")
    assert r.structured.get("action") == "executed", "nested delete must execute: %r" % (r.structured,)
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", attr,
                    ctx="the deleted nested attribute must be gone from the owner .mdo")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_inline_special_child():
    # A type-specific inline child (a ChartOfAccounts AccountingFlag) is deletable by FQN.
    coa, flag = "E2EDelCoA", "E2EDelFlag"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "ChartOfAccounts." + coa}),
              "seed chart of accounts")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "ChartOfAccounts.%s.AccountingFlag.%s" % (coa, flag)}),
        "seed accounting flag")
    wait_for_project_ready()

    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "ChartOfAccounts.%s.AccountingFlag.%s" % (coa, flag), "confirm": True,
    })
    assert_ok(r, "delete the accounting flag")
    assert r.structured.get("action") == "executed", "special-child delete must execute: %r" % (r.structured,)
    # Anti-cheat (path-independent): re-creating the same flag must SUCCEED - it would fail with
    # "already exists" if the delete had been a no-op.
    wait_for_project_ready()
    again = call("create_metadata", {
        "projectName": PROJECT, "fqn": "ChartOfAccounts.%s.AccountingFlag.%s" % (coa, flag)})
    assert_ok(again, "re-creating the flag proves the delete actually removed it")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_template_factory_child():
    # A Template (a factory-initialized child create_metadata addresses) is deletable by FQN. Verified
    # on the known owner path, closing the gap on the generalized "any addressable node" claim.
    tpl = "E2EDelTpl"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Template." + tpl}),
              "seed template to delete")
    wait_for_project_ready()
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Template." + tpl, "confirm": True,
    })
    assert_ok(r, "delete the seeded template")
    assert r.structured.get("action") == "executed", "template delete must execute: %r" % (r.structured,)
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", tpl,
                    ctx="the deleted template must be gone from the owner .mdo")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — PREVIEW (confirm absent) lists change points and does NOT mutate
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_preview_without_confirm_lists_changepoints_and_does_not_mutate():
    assert_contains(_list_commonmodules(), "Calc", "baseline: CommonModule.Calc must exist")

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule.Calc"})
    assert_ok(r, "preview delete CommonModule.Calc (no confirm)")
    assert r.structured.get("action") == "preview", \
        "absent confirm must produce a preview: %r" % (r.structured,)
    assert r.structured.get("fqn") == "CommonModule.Calc", "preview must echo the target fqn"
    assert "items" in r.structured, "preview must list refactoring items"
    assert "blockingReferencesCount" in r.structured, "preview must report the blocking-reference count"
    assert_contains(r.structured.get("message", ""), "confirm=true",
                    "preview message must instruct re-calling with confirm=true")

    # #408: the preview states that it queued nothing, instead of the barrier inferring it from
    # the `confirm` ARGUMENT - which says the caller authorized a destructive path, not that
    # anything was written.
    assert r.structured.get("writtenProjects") == [],         "a preview writes nowhere and must say so: %r" % (r.structured.get("writtenProjects"),)

    assert_contains(_list_commonmodules(), "Calc", "preview must NOT delete CommonModule.Calc")
    assert_no_diff("a preview must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_preview_accepts_explicit_timeout_and_clamps_out_of_range_value():
    assert_contains(_list_commonmodules(), "Calc", "baseline: CommonModule.Calc must exist")

    for timeout in (324, 600, 3600, 1):
        r = call("delete_metadata", {
            "projectName": PROJECT,
            "fqn": "CommonModule.Calc",
            "timeout": timeout,
        })
        assert_ok(r, "preview with timeout=%s" % timeout)
        assert r.structured is not None, "a JSON tool must return structuredContent"
        assert r.structured.get("action") == "preview", \
            "timeout=%s must still return a normal preview: %r" % (timeout, r.structured)
        assert r.structured.get("fqn") == "CommonModule.Calc", \
            "the preview must echo its target when timeout=%s" % timeout
        assert r.structured.get("writtenProjects") == [], \
            "a bounded preview must still declare that it wrote nowhere: %r" % (r.structured,)

    assert_contains(_list_commonmodules(), "Calc",
                    "explicit and clamped preview timeouts must not delete CommonModule.Calc")
    assert_no_diff("explicit and clamped preview timeouts must not touch the project on disk")

    # The other half of #509: the guide has to SAY what a timeout leaves the model in. This is what
    # makes the test fail on a pre-fix server - an unknown 'timeout' argument is simply ignored, so
    # the calls above would pass there too.
    g = call("get_tool_guide", {"toolName": "delete_metadata"})
    assert_ok(g, "the delete_metadata guide must be readable")
    assert_contains(g.text, "Timeout, and what the model is left in",
                    "the guide must document what a timed-out delete leaves the model in")
    assert_contains(g.text, "clamped to 60..324", "publish the transport-safe clamp range")
    assert_contains(g.text, "prompt capped at 55s", "publish consent's separate allowance")
    assert_contains(g.text, "`timeout`",
                    "the guide's parameter list must name the timeout parameter")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_zero_and_small_value_proceed_on_a_ready_project():
    # #582: on a ready project the wait is a no-op - 0 and a small positive value behave as an omitted one.
    fqn = _uncalled_module("E2EReadyWaitDel")
    settle_or_fail("wait_for_ready delete")
    before = tree_snapshot()
    for seconds in (0, 2):
        r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn,
                                     "waitForReadySeconds": seconds})
        assert_ok(r, "preview with waitForReadySeconds=%s" % seconds)
        assert r.structured.get("action") == "preview", r.structured
        # A ready project: the job (seconds > 0) ends within the default waitSeconds and answers inline.
        assert "jobId" not in r.structured and "status" not in r.structured, r.structured
    assert_tree_unchanged(before, "a preview with waitForReadySeconds must not touch the project")

    # The confirm job may outlive the default waitSeconds (export barrier): wait the maximum, poll if still pending.
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True,
                                 "waitForReadySeconds": 2, "waitSeconds": 45})
    assert_ok(r, "confirm delete with waitForReadySeconds=2")
    result = _final_delete_answer(r, "confirm delete with waitForReadySeconds=2")
    assert result.get("action") == "executed", result
    assert_not_contains(_list_commonmodules(), "| E2EReadyWaitDel ", fqn + " must be gone")
    g = call("get_tool_guide", {"toolName": "delete_metadata"})
    assert_ok(g, "the delete_metadata guide must be readable")
    assert_contains(g.text, "waitForReadySeconds", "the guide must document waitForReadySeconds")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_invalid_values_refused_before_any_change():
    settle_or_fail("wait_for_ready invalid")
    for bad in (-1, 901, 100000, "soon", 1.5):
        r = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule.Calc", "confirm": True,
                                     "waitForReadySeconds": bad})
        message = assert_error(r, "waitForReadySeconds=%r" % (bad,))
        assert_contains(message, "waitForReadySeconds", "the refusal must name the parameter")
        if isinstance(bad, int):
            assert_contains(message, "0 to", "an out-of-range value's refusal must state the accepted range")
        else:
            # A non-integer is refused by the shared schema validator before the tool runs.
            assert_contains(message, "integer", "a non-integer value's refusal must say an integer is expected")
    assert_contains(_list_commonmodules(), "Calc", "refused values must not delete CommonModule.Calc")
    assert_no_diff("refused waitForReadySeconds values must not touch the project")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_batch_accepts_zero_and_small_value_and_refuses_invalid():
    settle_or_fail("wait_for_ready batch")
    operations = _batch_operations("Command.WaitReadyAbsent")
    for seconds in (0, 2):
        r = call("delete_metadata", {"projectName": PROJECT, "operations": operations,
                                     "waitForReadySeconds": seconds})
        # The absent member is refused by the batch preflight - which proves the wait did not stand in the way
        # and that the parameter is a known batch key (an unknown one would be refused by name).
        message = assert_error(r, "batch with waitForReadySeconds=%s" % seconds)
        assert_not_contains(message, "waitForReadySeconds", "a valid wait must not be what is refused")
    r = call("delete_metadata", {"projectName": PROJECT, "operations": operations,
                                 "waitForReadySeconds": -5})
    assert_error(r, "batch with a negative waitForReadySeconds")
    assert any("waitForReadySeconds" in entry["error"] for entry in r.structured["errors"]), r.structured
    assert r.structured["applied"] == [] and r.structured["committed"] is False, r.structured
    r = call("delete_metadata", {"projectName": PROJECT, "operations": operations, "waitSeconds": 5})
    assert_error(r, "batch with waitSeconds but no waitForReadySeconds")
    assert any("waitSeconds applies only with" in entry["error"] for entry in r.structured["errors"]), r.structured
    assert_no_diff("the batch wait checks must not touch the project")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_wait_seconds_without_a_ready_wait_is_refused():
    # #582/#1080: waitSeconds belongs to a job - a positive waitForReadySeconds or confirm=true starts one. An inline
    # preview refuses it rather than silently ignoring it.
    settle_or_fail("wait_for_ready waitSeconds alone")
    for args in ({"waitSeconds": 5}, {"waitSeconds": 5, "waitForReadySeconds": 0}):
        r = call("delete_metadata", dict({"projectName": PROJECT, "fqn": "CommonModule.Calc"}, **args))
        message = assert_error(r, "waitSeconds with %r" % (args,))
        assert_contains(message, "waitSeconds applies only with waitForReadySeconds > 0 or confirm=true",
                        "the refusal names the rule")
        assert "jobId" not in r.structured, r.structured
    for bad in (-1, 46):
        r = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule.Calc", "confirm": True,
                                     "waitForReadySeconds": 5, "waitSeconds": bad})
        message = assert_error(r, "waitSeconds=%r" % (bad,))
        assert_contains(message, "waitSeconds", "the refusal must name the parameter")
        assert "jobId" not in r.structured, r.structured
    assert_contains(_list_commonmodules(), "Calc", "refused calls must not delete CommonModule.Calc")
    assert_no_diff("refused waitSeconds values must not touch the project")


_JOB_STATE_RE = re.compile(r"^# Background job: (\S+)", re.MULTILINE)
_JOB_RESULT_MARKER = "\n## Result\n\n"


def _poll_delete_job(job_id, ctx):
    """Poll get_job_status until the delete job is terminal; returns the status response."""
    deadline = time.monotonic() + 300
    while True:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
        assert_ok(status, ctx + ": poll the delete job")
        state = _JOB_STATE_RE.search(status.text)
        if (state.group(1) if state else "") != "running":
            return status
        assert time.monotonic() < deadline, "%s: delete job %s still running: %s" % (ctx, job_id, status.text)


def _job_result(status, ctx):
    """The final JSON answer a done delete job carries in its get_job_status ## Result."""
    assert "# Background job: done" in status.text and _JOB_RESULT_MARKER in status.text, \
        "%s: %s" % (ctx, status.text)
    return json.loads(status.text.split(_JOB_RESULT_MARKER, 1)[1])


def _final_delete_answer(r, ctx):
    """The final delete answer: inline, or (a still-running job) the polled job result."""
    s = r.structured or {}
    if s.get("status") == "running" and s.get("jobId"):
        return _job_result(_poll_delete_job(s["jobId"], ctx), ctx)
    assert "jobId" not in s, "%s: a finished job answers inline without a jobId: %r" % (ctx, s)
    return s


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_confirm_job_deletes_once_and_duplicate_is_refused_naming_the_blocking_job():
    # #582: a confirm job started with waitSeconds=0 deletes its target exactly once; a second call while the job
    # runs is refused (nothing ran) and names the running job as blockingJobId - never as its own jobId.
    cmd = "E2EWaitJobCmd"
    fqn = "Catalog.Catalog.Command." + cmd
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed command for the job delete")
    wait_for_project_ready()
    args = {"projectName": PROJECT, "fqn": fqn, "confirm": True, "waitForReadySeconds": 30, "waitSeconds": 0}
    r = call("delete_metadata", args)
    assert_ok(r, "a zero-wait confirm job start")
    s = r.structured
    job_id = s.get("jobId")
    assert job_id and s.get("status") == "running", "waitSeconds=0 returns the pending jobId: %r" % (s,)
    assert "action" not in s, "pending = accepted, nothing reported deleted: %r" % (s,)
    second = call("delete_metadata", args)
    s2 = second.structured or {}
    status = _poll_delete_job(job_id, "confirm job")
    result = _job_result(status, "confirm job")
    assert result.get("success") is True and result.get("action") == "executed", result
    if s2.get("status") == "running":
        # The first job had already ended: the second is a fresh job and must find nothing to delete.
        late = _job_result(_poll_delete_job(s2["jobId"], "late second job"), "late second job")
        assert late.get("success") is False, "the second delete must not delete again: %r" % (late,)
    elif s2.get("blockingJobId") is None:
        # The first job had already ended and the second ran inline: nothing left to delete.
        assert s2.get("success") is False, "the second delete must not delete again: %r" % (s2,)
    else:
        message = assert_error(second, "a second call while the job runs")
        assert s2.get("blockingJobId") == job_id, "the refusal names the running job: %r" % (s2,)
        assert "jobId" not in s2, "the holder is not the second call's job: %r" % (s2,)
        assert s2.get("reason") == "busyWithAnotherJob", s2
        assert_contains(message, "Nothing ran.", "the refused call did not run")
        assert_contains(message, "Repeat this call after that job ends", "the refusal says to repeat later")
    assert_not_contains(_list_catalogs(), "| " + cmd + " ", "the command row must be gone")
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", cmd, ctx="the job-deleted command must be gone from the .mdo")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_runs_as_a_job_without_a_ready_wait_and_deletes_once():
    # #1080: a confirmed delete answers within waitSeconds. waitSeconds=0 returns either the finished answer or the
    # pending jobId - which says whether cancel_job still stops it and whether the delete committed - and
    # get_job_status then carries the final answer. The target is deleted exactly once.
    cmd = "E2EConfirmJobCmd"
    fqn = "Catalog.Catalog.Command." + cmd
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed command for the confirm job")
    wait_for_project_ready()
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True, "waitSeconds": 0})
    assert_ok(r, "a confirm with waitSeconds=0")
    s = r.structured
    if s.get("status") == "running":
        assert s.get("success") is True and s.get("jobId") and "action" not in s, s
        assert isinstance(s.get("cancellable"), bool) and isinstance(s.get("deleteCommitted"), bool), s
        assert not (s["cancellable"] and s["deleteCommitted"]), "a committed delete is not cancellable: %r" % (s,)
        assert_contains(s.get("message") or "", "get_job_status", "the pending answer names the polling tool")
        assert_contains(s.get("message") or "", "do not repeat the delete", "the pending answer forbids a repeat")
    result = _final_delete_answer(r, "confirm job without a ready wait")
    assert result.get("success") is True and result.get("action") == "executed", result
    assert "jobId" not in result and "status" not in result, "the final answer is the delete's own: %r" % (result,)
    assert_not_contains(_list_catalogs(), "| " + cmd + " ", "the command row must be gone")
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", cmd, ctx="the job-deleted command must be gone from the .mdo")
    again = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_error(again, "a repeated confirm finds nothing left to delete")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_preview_without_a_ready_wait_still_answers_inline():
    # #1080: only a confirm became a job; a preview stays an inline answer with no job fields.
    settle_or_fail("inline preview")
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule.Calc"})
    assert_ok(r, "an inline preview")
    assert r.structured.get("action") == "preview", r.structured
    assert "jobId" not in r.structured and "status" not in r.structured, r.structured
    assert_no_diff("a preview must not touch the project")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_wait_for_ready_job_round_trip_wait_seconds_zero_returns_job_id_then_the_preview():
    # #582: waitSeconds=0 returns the pending jobId at once (accepted, nothing changed); get_job_status then
    # carries the final preview answer verbatim. A second call while it runs is refused naming it (blockingJobId).
    settle_or_fail("wait_for_ready job round trip")
    args = {"projectName": PROJECT, "fqn": "CommonModule.Calc", "waitForReadySeconds": 30, "waitSeconds": 0}
    r = call("delete_metadata", args)
    assert_ok(r, "a zero-wait job start")
    s = r.structured
    job_id = s.get("jobId")
    assert job_id, s
    jobs = [job_id]
    try:
        assert s.get("status") == "running", "the start answer must really be the pending branch: %r" % (s,)
        assert s.get("success") is True and "action" not in s, "pending = accepted, nothing deleted: %r" % (s,)
        assert_contains(s.get("message") or "", "get_job_status", "the pending answer names the polling tool")
        second = call("delete_metadata", args)
        s2 = second.structured or {}
        if s2.get("status") == "running":
            jobs.append(s2["jobId"])  # the first job had already ended: a fresh job, polled below
        else:
            message = assert_error(second, "a second call while the job runs")
            assert_contains(message, "Nothing ran.", "the duplicate did not run")
            assert s2.get("blockingJobId") == job_id, "the duplicate names the running job: %r" % (s2,)
            assert "jobId" not in s2, "the holder is not the duplicate's own job: %r" % (s2,)
    finally:
        statuses = [_poll_delete_job(j, "delete job round trip") for j in jobs]
    result = _job_result(statuses[0], "delete job round trip")
    assert result.get("success") is True and result.get("action") == "preview", result
    assert result.get("fqn") == "CommonModule.Calc", result
    assert_contains(_list_commonmodules(), "Calc", "a preview job must not delete CommonModule.Calc")
    assert_no_diff("a preview job must not touch the project")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — FORM members (the cross-model hop: delete an item / attribute / command /
# handler from the editable .form). Fixture: Catalog.Catalog has form "ItemForm".
# ──────────────────────────────────────────────────────────────────────────────

_FORM = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"


def _batch_operations(*members):
    return [{"action": "delete", "fqn": "Catalog.Catalog.Form.ItemForm." + member}
            for member in members]


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_preflight_reports_two_typos_with_zero_writes():
    settle_or_fail("batch preflight")
    r = call("delete_metadata", {
        "projectName": PROJECT,
        "operations": _batch_operations("Command.BatchTypoOne", "Command.BatchTypoTwo"),
        "confirm": True, "atomic": True,
    })
    assert_error(r, "two independent missing batch targets")
    data = r.structured
    assert data["reason"] == "invalidBatch", data
    assert [entry["operationIndex"] for entry in data["errors"]] == [0, 1], data
    for entry, name in zip(data["errors"], ["BatchTypoOne", "BatchTypoTwo"]):
        assert entry["reason"] == "invalidNow", entry
        assert_error_quality(entry["error"], names=[name], suggests=["get_metadata_details"])
    assert data["applied"] == [] and data["committed"] is False, data
    assert data["persistenceState"] == "unchanged", data
    assert "mutationCommitted" not in data and "mutationOutcomeUnknown" not in data, data
    assert_no_diff()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_unknown_fields_refused_before_mutation():
    operations = _batch_operations("Group.FormCommandBar", "Command.Anything")
    operations[1]["unknownOperationField"] = True
    r = call("delete_metadata", {
        "projectName": PROJECT, "operations": operations,
        "confirm": True,
    })
    assert_error(r, "unknown batch parameters")
    data = r.structured
    assert len(data["errors"]) == 1, data
    errors = " ".join(entry["error"] for entry in data["errors"])
    assert_error_quality(errors, names=["unknownOperationField"],
                         suggests=["Use only action and fqn"])
    assert data["applied"] == [] and data["committed"] is False, data
    assert_no_diff()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_unknown_argument_top_level_refused_before_mutation():
    # #1137: a top-level key the schema does not declare is refused by the shared check, before the tool.
    operations = _batch_operations("Group.FormCommandBar", "Command.Anything")
    r = call("delete_metadata", {"projectName": PROJECT, "operations": operations,
                                 "unknownTopLevelField": True, "confirm": True})
    message = assert_error(r, "unknown top-level argument")
    assert_error_quality(message, names=["unknownTopLevelField", "Nothing ran."],
                         suggests=["Accepted top-level parameters"])
    assert_no_diff()
    # An argument no delete_metadata mode has (here one a batch caller might guess) is refused the same way.
    r = call("delete_metadata", {"projectName": PROJECT, "operations": operations,
                                 "continueOnError": True, "confirm": True})
    assert_error_quality(assert_error(r, "unknown top-level argument"), names=["continueOnError", "Nothing ran."],
                         suggests=["Accepted top-level parameters"])
    assert_no_diff()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_rejects_unsupported_modes_and_create_modify_chain():
    operations = _batch_operations("Command.A", "Command.A")
    operations[0]["action"] = "create"
    operations[1]["action"] = "modify"
    r = call("delete_metadata", {"projectName": PROJECT, "operations": operations, "confirm": True})
    assert_error(r, "unsupported dependency chain")
    assert len(r.structured["errors"]) == 2, r.structured
    assert r.structured["applied"] == [], r.structured
    for entry in r.structured["errors"]:
        assert entry["reason"] == "unsupportedBatch", entry
        assert_error_quality(entry["error"], names=["action"], suggests=["create_metadata", "modify_metadata"])
    for extra in ({"atomic": False}, {"force": True}, {"timeout": 600},
                  {"fqn": "Catalog.Catalog"}):
        r = call("delete_metadata", {"projectName": PROJECT, "operations": _batch_operations("Command.A"),
                                     "confirm": True, **extra})
        assert_error(r, "unsupported batch mode %r" % extra)
        assert r.structured["applied"] == [] and r.structured["committed"] is False, r.structured
        assert r.structured["errors"], r.structured
        errors = " ".join(entry["error"] for entry in r.structured["errors"])
        assert_error_quality(errors, names=list(extra),
                             suggests=["Omit" if "atomic" in extra or "force" in extra else "Pass operations"])
    assert_no_diff()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_preview_then_confirm_deletes_group_and_commands_once():
    members = ["Group.BatchGroup", "Command.BatchFirst", "Command.BatchSecond", "Command.BatchKeep"]
    for member in members:
        assert_ok(call("create_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm." + member}), "seed " + member)
        wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Decoration.BatchChild",
        "properties": [{"name": "parent", "value": "BatchGroup"}]}), "seed contained child")
    settle_or_fail("batch delete")
    for name in ["BatchGroup", "BatchFirst", "BatchSecond", "BatchKeep", "BatchChild"]:
        assert_contains(read_disk(_FORM), "<name>%s</name>" % name, "positive disk control " + name)
    before = tree_snapshot()
    operations = _batch_operations(*members[:3])
    preview = call("delete_metadata", {"projectName": PROJECT, "operations": operations, "atomic": True})
    assert_ok(preview, "batch preview")
    assert preview.structured["action"] == "preview", preview.structured
    assert preview.structured["applied"] == [] and preview.structured["committed"] is False, preview.structured
    assert preview.structured["items"][0]["descendants"][0]["name"] == "BatchChild", preview.structured
    assert_no_marker_fields(preview.structured, "batch preview")
    assert_tree_unchanged(before, "batch preview must not mutate the seeded tree")
    readback = call("get_metadata_details", {"projectName": PROJECT,
                                             "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(readback, "preview model unchanged")
    for name in ["BatchGroup", "BatchFirst", "BatchSecond", "BatchChild"]:
        assert_contains(readback.text, name, "preview keeps " + name)
    result = call("delete_metadata", {"projectName": PROJECT, "operations": operations,
                                      "atomic": True, "confirm": True})
    assert_ok(result, "confirmed single-form batch")
    # Disk FIRST: the batch itself submits and awaits this form export.
    for name in ["BatchGroup", "BatchFirst", "BatchSecond", "BatchChild"]:
        assert_disk_lacks(_FORM, "<name>%s</name>" % name, ctx="batch removes " + name)
    assert_contains(read_disk(_FORM), "<name>BatchKeep</name>", "unselected command survives")
    data = result.structured
    assert data["action"] == "executed" and data["applied"] == [0, 1, 2], data
    assert data["committed"] is True and data["rollbackPerformed"] is False, data
    assert data["exportSubmitted"] is True, data
    assert data["writtenProjects"] == [PROJECT], data
    assert data["persistenceState"] == "exportDrainedBytesUnverified", data
    assert isinstance(data["markersIncomplete"], bool), data
    assert isinstance(data["markerCount"], int) and isinstance(data["markers"], list), data
    assert "Do not repeat" in data["safeRetry"], data
    readback = call("get_metadata_details", {"projectName": PROJECT,
                                             "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(readback, "batch model read-back")
    for name in ["BatchGroup", "BatchFirst", "BatchSecond", "BatchChild"]:
        assert_not_contains(readback.text, name, "batch removed " + name)
    assert_contains(readback.text, "BatchKeep", "unselected command survives in model")


def _assert_failure_facts(data, index, reason, retry_safe, ctx):
    """#582: every batch failure answer names the failing operation and carries the #693 retry facts."""
    for key in ("applied", "committed", "rollbackPerformed", "persistenceState", "remainingState", "safeRetry",
                "failedOperation", "retry"):
        assert key in data, "%s: missing %s in %r" % (ctx, key, data)
    failed = data["failedOperation"]
    assert failed["index"] == index and failed["action"] == "delete", (ctx, failed)
    assert failed["reason"] == reason and failed["message"], (ctx, failed)
    assert data["retry"]["safe"] is retry_safe and data["retry"]["instruction"], (ctx, data["retry"])
    return failed


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_third_operation_failure_names_op_and_changes_nothing():
    """Operations 1-2 are valid, operation 3 is not: nothing is applied and the answer names operation 3.

    A failure INSIDE the BM transaction (after a clean preflight) cannot be provoked deterministically
    without a test hook, so the rollback of earlier removals is proven by the unit test
    DeleteMetadataBatchTest.thirdOperationFailureEscapesOneWriteBoundaryAndCommitsNothing; this e2e
    proves the live whole-request refusal and that the form is unchanged on disk and in the model."""
    for member in ("Command.BatchFailOne", "Command.BatchFailTwo"):
        assert_ok(call("create_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm." + member}), "seed " + member)
        wait_for_project_ready()
    settle_or_fail("batch third-operation failure")
    for name in ("BatchFailOne", "BatchFailTwo"):
        assert_contains(read_disk(_FORM), "<name>%s</name>" % name, "positive disk control " + name)
    before = tree_snapshot()
    r = call("delete_metadata", {
        "projectName": PROJECT,
        "operations": _batch_operations("Command.BatchFailOne", "Command.BatchFailTwo", "Command.BatchFailThree"),
        "confirm": True, "atomic": True,
    })
    assert_error(r, "third operation does not exist")
    data = r.structured
    assert data["reason"] == "invalidBatch", data
    failed = _assert_failure_facts(data, 2, "invalidNow", True, "third operation")
    assert failed["fqn"].endswith("Command.BatchFailThree"), failed
    assert_error_quality(failed["message"], names=["BatchFailThree"], suggests=["get_metadata_details"])
    assert data["applied"] == [] and data["committed"] is False, data
    assert data["rollbackPerformed"] is False and data["persistenceState"] == "unchanged", data
    assert "mutationCommitted" not in data and "mutationOutcomeUnknown" not in data, data
    assert_tree_unchanged(before, "a refused batch must not touch the form")
    for name in ("BatchFailOne", "BatchFailTwo"):
        assert_contains(read_disk(_FORM), "<name>%s</name>" % name, "disk keeps " + name)
    readback = call("get_metadata_details", {"projectName": PROJECT,
                                             "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(readback, "refused batch model read-back")
    for name in ("BatchFailOne", "BatchFailTwo"):
        assert_contains(readback.text, name, "model keeps " + name)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_batch_success_reports_the_written_object_marker_members_693():
    """A batch success reports the shared written-object marker members (markersIncomplete, markerCount,
    markers) that create_metadata reports too (#693), with consistent types and count; a single delete
    reports none (test_delete_success_carries_no_marker_fields). Marker entries themselves are compared
    only when both answers carry some - this test does not claim their shapes are equal otherwise."""
    created = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.BatchMarkOne"})
    assert_ok(created, "seed marker command one")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.BatchMarkTwo"}), "seed two")
    wait_for_project_ready()
    settle_or_fail("batch markers")
    result = call("delete_metadata", {
        "projectName": PROJECT, "operations": _batch_operations("Command.BatchMarkOne", "Command.BatchMarkTwo"),
        "confirm": True})
    assert_ok(result, "confirmed batch")
    data = result.structured
    marker_keys = {key for key in ("markersIncomplete", "markerCount", "markers") if key in created.structured}
    assert marker_keys == {"markersIncomplete", "markerCount", "markers"}, created.structured
    for key in marker_keys:
        assert key in data, "batch success lacks the #693 member %s: %r" % (key, data)
    assert isinstance(data["markersIncomplete"], bool) and isinstance(created.structured["markersIncomplete"], bool)
    assert isinstance(data["markerCount"], int) and data["markerCount"] == len(data["markers"]), data
    if data["markers"] and created.structured["markers"]:
        assert set(data["markers"][0]) == set(created.structured["markers"][0]), (data["markers"][0],
                                                                                 created.structured["markers"][0])
    assert data["committed"] is True and data["rollbackPerformed"] is False and data["applied"] == [0, 1], data
    assert "failedOperation" not in data, data


def _seed_form_attribute(attr):
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "seed form attribute " + attr)
    wait_for_project_ready()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_field_preview_then_confirm():
    # Seed an attribute + a bound field, PREVIEW the field delete (no mutation shape), then confirm.
    _seed_form_attribute("DFAttr")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.DFField",
        "properties": [{"name": "dataPath", "value": "DFAttr"}]})
    assert_ok(r, "seed bound field")
    wait_for_project_ready()
    fqn = "Catalog.Catalog.Form.ItemForm.Field.DFField"
    # Preview (confirm omitted): shape only, nothing removed yet.
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the field delete")
    assert pv.structured.get("action") == "preview", "must be a preview: %r" % (pv.structured,)
    names = [it.get("name") for it in (pv.structured.get("items") or [])]
    assert "DFField" in names, "preview items must list the field: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""), "confirm=true",
                    "preview must instruct re-calling with confirm=true")
    # Confirm: the field is removed and the form persisted.
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the field (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    poll_disk_lacks(_FORM, "DFField", ctx="the deleted field must be gone from the .form on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_attribute_confirm():
    _seed_form_attribute("DAAttr")
    canonical = "Catalog.Catalog.Form.ItemForm.Attribute.DAAttr"
    preview = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Справочник.Catalog.Форма.ItemForm.Реквизит.DAAttr"})
    assert_ok(preview, "preview a form attribute through Russian tokens")
    assert preview.structured.get("fqn") == canonical, preview.structured
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": preview.structured["fqn"],
        "confirm": True, "expectedHash": preview.structured["contentHash"]})
    assert_ok(r, "delete a form attribute (confirm)")
    assert r.structured.get("fqn") == canonical, r.structured
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    poll_disk_lacks(_FORM, "DAAttr", ctx="the deleted form attribute must be gone from the .form")


# The designer's delete of a FORM ATTRIBUTE (issue #600): EDT's form-attribute service removes the
# items bound to the attribute with it, and keeps the form root's extInfo. Fixture: ItemForm's main
# attribute 'Object' backs the fields Code / Description / Attribute (dataPath Object.*).
_OBJECT_FIELDS = ("Code", "Description", "Attribute")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_attribute_stale_hash_refuses_without_writing():
    form = "Catalog.Catalog.Form.ItemForm"
    fqn = form + ".Attribute.Object"
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview main attribute deletion")
    assert pv.structured.get("action") == "preview", repr(pv.structured)
    old_hash = pv.structured.get("contentHash")
    assert isinstance(old_hash, str) and old_hash, "preview must return contentHash: %r" % pv.structured
    assert_no_diff()

    created = call("create_metadata", {
        "projectName": PROJECT, "fqn": form + ".Field.HashLateField",
        "properties": [{"name": "dataPath", "value": "Object.Code"}]})
    assert_ok(created, "grow the deletion scope after preview")
    assert_contains(read_disk(_FORM), "<name>HashLateField</name>", "new field persisted before refusal")
    wait_for_project_ready()
    before = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [form]})
    assert_ok(before, "read the changed form before confirm")
    assert_contains(before.text, "HashLateField", "MODEL: scope grew after preview")
    snapshot = tree_snapshot()

    refused = call("delete_metadata", {
        "projectName": PROJECT, "fqn": fqn, "confirm": True, "expectedHash": old_hash})
    error = assert_error(refused, "stale form-attribute hash")
    assert_error_quality(error, names=[fqn, "expectedHash"], suggests=["confirm=false", "contentHash"])
    assert_contains(error, "The form changed since the preview", "actionable stale-preview refusal")
    assert_tree_unchanged(snapshot, "refusal must preserve every fixture file, including the new field")
    after = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [form]})
    assert_ok(after, "read the form after refusal")
    assert after.text == before.text, "refusal must preserve the complete form model"
    fresh = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(fresh, "preview again after refusal")
    assert fresh.structured.get("contentHash") != old_hash, "expanded scope must have a different hash"
    assert "HashLateField" in [it.get("name") for it in fresh.structured.get("items", [])], \
        "new preview must disclose the field the old preview did not authorize"
    assert_tree_unchanged(snapshot, "read-back and new preview must also leave the fixture unchanged")


def _picked(structured):
    """The items EDT's delete picks by binding: {name: dataPath}, without what only sits inside them
    (contained) or merely loses its path (unbound)."""
    return {it.get("name"): it.get("dataPath") for it in (structured.get("items") or [])
            if it.get("dataPath") is not None and not it.get("contained") and not it.get("unbound")}


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_main_form_attribute_takes_its_bound_fields_and_keeps_root_ext_info():
    # A handler INSIDE the root extInfo, as the owner bound it in the designer before deleting Object.
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Handler.BeforeWriteAtServer",
        "properties": [{"name": "procedure", "value": "MainDelBeforeWriteAtServer_zz"}]})
    assert_ok(r, "seed the root BeforeWriteAtServer handler")
    wait_for_project_ready()
    poll_disk_contains(_FORM, "MainDelBeforeWriteAtServer_zz", ctx="the seeded handler must be on disk")
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute.Object"

    before = tree_snapshot()
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the main attribute delete")
    assert pv.structured.get("action") == "preview", "must be a preview: %r" % (pv.structured,)
    bound = _picked(pv.structured)
    assert bound == {"Code": "Object.Code", "Description": "Object.Description",
                     "Attribute": "Object.Attribute"}, \
        "the preview must list exactly the three fields bound to Object, with their paths: %r" % (
            pv.structured,)
    msg = pv.structured.get("message", "")
    assert_contains(msg, "3 item(s) bound to it", "the preview must count the bound items")
    assert_contains(msg, "MAIN attribute", "the preview must say it is the main attribute")
    assert_contains(msg, "orphan-form-ext-info", "the preview must name the validator finding it leaves")
    assert_not_contains(msg, "NOT rewritten", "an attribute delete no longer leaves dangling bindings")
    assert_tree_unchanged(before, "a preview must not touch the form")

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the main attribute (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    removed = _picked(r.structured)
    assert sorted(removed) == sorted(_OBJECT_FIELDS), \
        "the response must name the fields it removed: %r" % (r.structured,)
    assert_contains(r.structured.get("message", ""), "3 member(s) removed",
                    "the response must report the removal it observed")

    poll_disk_lacks(_FORM, "<segments>Object.", ctx="no item may keep a path through the deleted attribute")
    xml = read_disk(_FORM)
    for name in _OBJECT_FIELDS:
        assert_not_contains(xml, "<name>%s</name>" % name, "the bound field %s must be gone" % name)
    assert_not_contains(xml, "<name>Object</name>", "the attribute itself must be gone")
    assert_contains(xml, "<name>Decoration1</name>", "an unbound item must survive the delete")
    ext_at = xml.find('<extInfo xsi:type="form:CatalogFormExtInfo"')
    assert ext_at != -1, "the root CatalogFormExtInfo must be KEPT, as the designer keeps it: %s" % (xml,)
    assert xml.find("MainDelBeforeWriteAtServer_zz") > ext_at, \
        "the handler inside the root extInfo must be kept: %s" % (xml,)

    d = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(d, "model read-back of the form")
    assert_not_contains(d.text, "Object.Code", "MODEL read-back: no item bound through Object remains")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_non_main_form_attribute_takes_only_its_own_bound_field():
    _seed_form_attribute("DNAttr")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.DNField",
        "properties": [{"name": "dataPath", "value": "DNAttr"}]})
    assert_ok(r, "seed a field bound to the attribute")
    wait_for_project_ready()
    poll_disk_contains(_FORM, "<name>DNField</name>", ctx="the seeded field must be on disk")
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute.DNAttr"

    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the non-main attribute delete")
    bound = _picked(pv.structured)
    assert bound == {"DNField": "DNAttr"}, \
        "the preview must list only the field bound to DNAttr: %r" % (pv.structured,)
    assert_not_contains(pv.structured.get("message", ""), "MAIN attribute",
                        "a non-main attribute carries no main-attribute note")

    content_hash = pv.structured.get("contentHash")
    assert isinstance(content_hash, str) and content_hash, "form-attribute preview must return contentHash"
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": fqn, "confirm": True, "expectedHash": content_hash})
    assert_ok(r, "delete the non-main attribute with its matching preview hash")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    poll_disk_lacks(_FORM, "<name>DNField</name>", ctx="the field bound to DNAttr must be gone")
    xml = read_disk(_FORM)
    assert_not_contains(xml, "<name>DNAttr</name>", "the attribute itself must be gone")
    for name in _OBJECT_FIELDS:
        assert_contains(xml, "<name>%s</name>" % name, "a field bound elsewhere (%s) must survive" % name)
    assert_contains(xml, "<name>Object</name>", "the main attribute must survive")
    details = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(details, "model read-back after matching-hash delete")
    assert_not_contains(details.text, "DNAttr", "MODEL: deleted attribute is gone")
    assert_not_contains(details.text, "DNField", "MODEL: bound field is gone")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_collection_form_attribute_discloses_and_takes_everything_inside_its_table():
    # EDT removes a table bound to the attribute WITH its whole subtree - a field inside it bound to
    # ANOTHER attribute included - so the preview must disclose that member as well, flagged contained.
    # (A table cannot hold a decoration; create_metadata refuses one there, as the designer does.)
    attr, col, tbl, other, inner = "DTRows", "DTPrice", "DTTable", "DTOther", "DTOtherField"
    a = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(a, "seed the attribute")
    wait_for_project_ready()
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column." + col})
    assert_ok(c, "seed the column")
    wait_for_project_ready()
    t = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Table." + tbl,
        "properties": [{"name": "dataPath", "value": attr}]})
    assert_ok(t, "seed a table bound to the attribute")
    wait_for_project_ready()
    _seed_form_attribute(other)
    f = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + inner,
        "properties": [{"name": "dataPath", "value": other}, {"name": "parent", "value": tbl}]})
    assert_ok(f, "seed a field bound to another attribute inside the table")
    wait_for_project_ready()
    poll_disk_contains(_FORM, "<name>%s</name>" % inner, ctx="the seeded field must be on disk")
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr

    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the collection attribute delete")
    items = pv.structured.get("items") or []
    assert _picked(pv.structured).get(tbl) == attr, \
        "the preview must list the table EDT removes with the attribute: %r" % (pv.structured,)
    inside = {it.get("name"): it.get("dataPath") for it in items if it.get("contained")}
    assert inside.get(inner) == other, \
        "the field inside the removed table must be disclosed, flagged contained, with its own " \
        "binding: %r" % (items,)
    assert inner not in _picked(pv.structured), "EDT's collector does not pick a field bound elsewhere"
    assert_contains(pv.structured.get("message", ""), "member(s) inside them",
                    "the preview message must count what goes with the removed table")

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the collection attribute (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    gone = [it.get("name") for it in (r.structured.get("items") or []) if it.get("contained")]
    assert inner in gone, "the response must report the field it observed going: %r" % (r.structured,)
    poll_disk_lacks(_FORM, "<name>%s</name>" % tbl, ctx="the bound table must be gone")
    xml = read_disk(_FORM)
    for name in (inner, attr, col):
        assert_not_contains(xml, "<name>%s</name>" % name, "%s must be gone with the attribute" % name)
    assert_contains(xml, "<name>%s</name>" % other, "the other attribute itself must survive")
    for name in _OBJECT_FIELDS:
        assert_contains(xml, "<name>%s</name>" % name, "a field bound elsewhere (%s) must survive" % name)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_dynamic_list_form_attribute_discloses_and_detaches_its_list_settings():
    # EDT's delete detaches the attribute's extInfo object - for a dynamic list its settings, a
    # separate BM object stored as ListSettings.dcss - so the preview must disclose it and the
    # confirmed response must report it detached.
    catalog_name = "E2EDelDynList"
    catalog = "Catalog." + catalog_name
    form = catalog + ".Form.ListForm"
    fqn = form + ".Attribute.List"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": catalog}), "seed catalog")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": form}), "seed list form")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed form attribute")
    wait_for_project_ready()
    holder = {"items": [], "viewMode": "Normal"}
    configured = call("dcs", {
        "projectName": PROJECT, "fqn": fqn, "action": "upsert", "type": "dynamicList", "language": "en",
        "body": {
            "queryText": "SELECT Ref, Description AS Description FROM " + catalog,
            "customQuery": True,
            "mainTable": catalog,
            "listSettings": {
                "selection": dict(holder, userSettingID="selection"),
                "filter": dict(holder, userSettingID="filter"),
                "order": dict(holder, userSettingID="order"),
                "conditionalAppearance": dict(holder, userSettingID="appearance"),
            },
        }})
    assert_ok(configured, "configure the dynamic list with its shared settings")
    wait_for_project_ready()
    form_rel = "src/Catalogs/%s/Forms/ListForm/Form.form" % catalog_name
    settings_rel = "src/Catalogs/%s/Forms/ListForm/Attributes/List/ExtInfo/ListSettings.dcss" % catalog_name
    poll_disk_contains(settings_rel, "selection", ctx="the list settings must be on disk before the delete")

    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the dynamic-list attribute delete")
    detached = [it for it in (pv.structured.get("items") or []) if it.get("detached")]
    assert [(it.get("name"), it.get("type"), it.get("extInfo")) for it in detached] == \
        [("listSettings", "DataCompositionSettings", "DynamicListExtInfo")], \
        "the preview must disclose the detached list settings: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""),
                    "It also detaches DynamicListExtInfo.listSettings (DataCompositionSettings)",
                    "the preview message must name the detached object")
    assert [(it.get("file"), it.get("deletedFromDisk")) for it in detached] == [(settings_rel, True)], \
        "the preview must name the file the confirm deletes: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""),
                    "Its file %s is deleted from disk by EDT's export." % settings_rel,
                    "the preview message must name the file EDT's export deletes")

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the dynamic-list attribute (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    assert_contains(r.structured.get("message", ""), "detached DynamicListExtInfo.listSettings",
                    "the response must report the settings it observed detached")
    assert [it.get("name") for it in (r.structured.get("items") or []) if it.get("detached")] == \
        ["listSettings"], "the response items must carry the detached settings: %r" % (r.structured,)
    removal = [(it.get("file"), it.get("fileRemoval"))
               for it in (r.structured.get("items") or []) if it.get("detached")]
    assert removal == [(settings_rel, "REMOVED")], \
        "the response must report the settings file observed gone after the export: %r" % (r.structured,)
    assert "persisted" not in r.structured, \
        "a file observed gone and a rewritten Form.form leave the result complete: %r" % (r.structured,)
    assert all(member not in (r.text or "") and member not in r.structured
               for member in ("pendingFileRemoval", "formCheck")), \
        "no internal post-export member may reach the caller: %r" % (r.structured,)
    poll_disk_lacks(form_rel, "<name>List</name>", ctx="the attribute must be gone from Form.form")
    poll_disk_path_gone(settings_rel, ctx="the detached list settings must leave the disk with it")
    d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [form]})
    assert_ok(d, "model read-back of the list form")
    assert_not_contains(d.text, "DynamicList", "MODEL read-back: the dynamic-list attribute is gone")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_command_confirm():
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.DCmd"})
    assert_ok(r, "seed form command")
    wait_for_project_ready()
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.DCmd", "confirm": True})
    assert_ok(r, "delete a form command (confirm)")
    poll_disk_lacks(_FORM, "DCmd", ctx="the deleted form command must be gone from the .form")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_group_cascades_subtree():
    # A Group with a nested Decoration: the preview lists the descendant, confirm cascades the subtree.
    g, d = "DGroup", "DDeco"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group." + g})
    assert_ok(r, "seed group")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Decoration." + d,
        "properties": [{"name": "parent", "value": g}]})
    assert_ok(r, "seed nested decoration")
    wait_for_project_ready()
    fqn = "Catalog.Catalog.Form.ItemForm.Group." + g
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the group delete")
    names = [it.get("name") for it in (pv.structured.get("items") or [])]
    assert g in names and d in names, \
        "the preview must list the group AND its contained decoration: %r" % (pv.structured,)
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the group (confirm, cascades)")
    poll_disk_lacks(_FORM, g, ctx="the deleted group must be gone from the .form")
    poll_disk_lacks(_FORM, d, ctx="the cascaded decoration must be gone from the .form")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_field_preview_lists_the_handler_it_takes():
    # A field's event handler lives in a `handlers` containment - not in `items`, not a FormItem - so
    # the walk that named the features it followed never saw it, while EcoreUtil.remove takes it with
    # the field. The delete was authorized and previewed as "one member" and carried the procedure
    # binding off silently (issue #295 review). The radius now follows the CONTAINMENT structure.
    _seed_form_attribute("DHAttr")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.DHField",
        "properties": [{"name": "dataPath", "value": "DHAttr"}]})
    assert_ok(r, "seed bound field")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.DHField.Handler.OnChange",
        "properties": [{"name": "procedure", "value": "DHFieldOnChange_zz"}]})
    assert_ok(r, "seed the field's OnChange handler")
    wait_for_project_ready()

    fqn = "Catalog.Catalog.Form.ItemForm.Field.DHField"
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the field delete")
    names = [it.get("name") for it in (pv.structured.get("items") or [])]
    assert "DHFieldOnChange_zz" in names, \
        "the preview must list the handler the delete takes with the field: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""), "EventHandler",
                    "the message must break the radius down by what it actually found")

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the field (confirm)")
    poll_disk_lacks(_FORM, "DHFieldOnChange_zz",
                    ctx="the handler binding must be gone from the .form with its field")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_handler_confirm():
    # Seed a form-level OnOpen handler with a distinctive proc name, then delete it by event FQN.
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Handler.OnOpen",
        "properties": [{"name": "procedure", "value": "DelHandlerProc_zz"}]})
    assert_ok(r, "seed form handler")
    wait_for_project_ready()
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Handler.OnOpen", "confirm": True})
    assert_ok(r, "delete a form handler (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    poll_disk_lacks(_FORM, "DelHandlerProc_zz",
                    ctx="the deleted handler's procedure must be gone from the .form")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_command_action_confirm():
    # Issue #138: a command's Action handler is addressed the same way it is created
    # (...Command.X.Handler.Action) - deleting it clears the binding but keeps the command.
    cmd, proc = "DelActCmd", "DelActProc_zz"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd})
    assert_ok(r, "seed form command")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Command.%s.Handler.Action" % cmd,
        "properties": [{"name": "procedure", "value": proc}]})
    assert_ok(r, "seed the command's Action handler")
    wait_for_project_ready()
    r = call("delete_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Command.%s.Handler.Action" % cmd, "confirm": True})
    assert_ok(r, "delete the command's Action handler (confirm)")
    poll_disk_lacks(_FORM, proc, ctx="the cleared action's procedure must be gone from the .form")
    # The command itself must survive; only its action binding was removed.
    rb = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(rb, "read the form structure back")
    assert_contains(rb.text, cmd, "the command must survive its action's deletion")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_missing_member_is_error():
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.NoSuchField_zz",
        "confirm": True})
    e = assert_error(r, "delete a missing form member")
    assert_error_quality(e, names=["NoSuchField_zz"], suggests=["not found", "get_metadata_details"],
                         ctx="a missing form member points to get_metadata_details")
    assert_no_diff("a rejected form-member delete must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# Negative — the FQN's KIND segment is part of the address, not a hint (issue #343).
# Before the fix every kind except Attribute / Command fell through to a by-NAME item
# search, so 'Button.<a field>' - and even a misspelt 'Fielld.<a field>' - previewed
# removing the FIELD and, with confirm=true, would have deleted the wrong element.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_member_addressed_with_a_foreign_kind_is_refused():
    _seed_form_attribute("KpAttr")
    poll_disk_contains(_FORM, "KpAttr", timeout=60,
                       ctx="the seeded attribute must be visible before the field binds to it")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.KindProbeFld",
        "properties": [{"name": "dataPath", "value": "KpAttr"}]})
    assert_ok(r, "seed the probe field")
    wait_for_project_ready()
    poll_disk_contains(_FORM, "KindProbeFld", timeout=60,
                       ctx="the seeded probe field must be on disk first")

    # Every foreign kind - and a typo in the kind segment - is refused, in PREVIEW already.
    for kind in ("Button", "Decoration", "Group", "Table", "Fielld"):
        fqn = "Catalog.Catalog.Form.ItemForm.%s.KindProbeFld" % kind
        pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
        e = assert_error(pv, "preview a delete addressed with kind '%s'" % kind)
        assert_error_quality(e, names=["KindProbeFld"], suggests=["Field"],
                             ctx="a foreign kind must name the kind the element REALLY has "
                                 "(kind '%s')" % kind)
        assert_contains(e, "Catalog.Catalog.Form.ItemForm.Field.KindProbeFld",
                        "the refusal must spell the CORRECTED address (kind '%s')" % kind)

    # confirm=true is refused the same way, and the field is still on disk afterwards.
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button.KindProbeFld",
        "confirm": True})
    assert_error(r, "a CONFIRMED delete addressed with a foreign kind")
    assert_contains(read_disk(_FORM), "KindProbeFld",
                    "the wrongly-addressed delete must not have removed the field")

    # The element's OWN kind still deletes it (the fix refuses the wrong address, not the right one).
    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.KindProbeFld",
        "confirm": True})
    assert_ok(r, "delete the field by its own kind")
    poll_disk_lacks(_FORM, "KindProbeFld", timeout=60,
                    ctx="the correctly-addressed delete must remove the field")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_handler_owner_with_a_foreign_kind_is_refused():
    # The OWNER's kind segment of an item-level handler address is resolved too: a handler
    # addressed at 'Button.<a field>' must not be found on the same-named FIELD.
    _seed_form_attribute("HkAttr")
    poll_disk_contains(_FORM, "HkAttr", timeout=60,
                       ctx="the seeded attribute must be visible before the field binds to it")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.HandlerKindFld",
        "properties": [{"name": "dataPath", "value": "HkAttr"}]})
    assert_ok(r, "seed the handler-owner probe field")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.HandlerKindFld.Handler.OnChange",
        "properties": [{"name": "procedure", "value": "HandlerKindProc_zz"}]})
    assert_ok(r, "seed the field's OnChange handler")
    wait_for_project_ready()
    poll_disk_contains(_FORM, "HandlerKindProc_zz", timeout=60,
                       ctx="the seeded handler must be on disk first")

    r = call("delete_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Button.HandlerKindFld.Handler.OnChange",
        "confirm": True})
    e = assert_error(r, "delete a handler addressed at an owner of a foreign kind")
    assert_error_quality(e, names=["HandlerKindFld"], suggests=["Field"],
                         ctx="a foreign owner kind must name the kind the owner really has")
    # The miss is the OWNER's, not the handler's: blaming a missing handler would be false about an
    # element that does have one, and the message must name the kind that found nothing.
    assert_contains(e, "Form item not found",
                    "a foreign OWNER kind must be reported as the owner miss it is")
    assert_contains(e, "(kind 'Button')", "the refusal must name the kind that found nothing")
    assert_not_contains(e, "No event handler",
                        "the handler exists - the address named the wrong owner kind")
    assert_contains(read_disk(_FORM), "HandlerKindProc_zz",
                    "the wrongly-addressed handler delete must not have removed the handler")

    # The owner's own kind still deletes it.
    r = call("delete_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.HandlerKindFld.Handler.OnChange",
        "confirm": True})
    assert_ok(r, "delete the handler by the owner's own kind")
    poll_disk_lacks(_FORM, "HandlerKindProc_zz", timeout=60,
                    ctx="the correctly-addressed handler delete must remove the binding")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_preview_reaches_a_designer_child_by_its_inherited_kind_only():
    # Regression guard for the OTHER half of issue #343: the designer's own children have no kind
    # token of their own, but a token addresses its EClass AND its subclasses - an AutoCommandBar IS
    # a Group. So the form-root command bar keeps exactly ONE supported address ('Group'), and a
    # foreign token must NOT reach it either ("no token denotes it" is not "every token fits").
    pv = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.FormCommandBar"})
    assert_ok(pv, "preview the auto command bar via its inherited kind 'Group'")
    names = [it.get("name") for it in (pv.structured.get("items") or [])]
    assert "FormCommandBar" in names, \
        "the auto command bar must stay addressable via 'Group': %r" % (pv.structured,)

    for kind in ("Field", "Button", "Decoration", "Table", "Grroup"):
        r = call("delete_metadata", {
            "projectName": PROJECT,
            "fqn": "Catalog.Catalog.Form.ItemForm.%s.FormCommandBar" % kind})
        e = assert_error(r, "preview the auto command bar via the foreign kind '%s'" % kind)
        assert_error_quality(e, names=["FormCommandBar"], suggests=["not found"],
                             ctx="a designer child must not answer to a foreign kind ('%s')" % kind)
    assert_no_diff("previews must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — FORM OBJECT delete (symmetric with create_metadata). An owned form
# created by the 4-part FQN 'Type.Object.Form.Name' is deletable by the SAME FQN
# (previously returned "Node not found"). Preview (no confirm) lists it; confirm=true
# removes the form + its content Form.form and clears the owner default-form ref.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_object_preview_then_confirm():
    # Create a NEW owned form, PREVIEW its delete (no mutation), then confirm it is gone.
    form = "Z_McpDelForm"
    fqn = "Catalog.Catalog.Form." + form
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(cr, "seed form object to delete")
    wait_for_project_ready()
    # A form-level event handler: it lives in the form's `handlers` containment, which is neither the
    # items tree nor one of the three named features the old count walked - so a whole-form delete
    # carried the procedure binding off unmentioned (issue #295 review).
    h = call("create_metadata", {
        "projectName": PROJECT, "fqn": fqn + ".Handler.OnOpen",
        "properties": [{"name": "procedure", "value": "ZDelFormOnOpen_zz"}]})
    assert_ok(h, "seed a form-level handler")
    wait_for_project_ready()

    # Preview (confirm omitted): the form is LISTED and nothing is removed.
    pv = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(pv, "preview the form-object delete")
    assert pv.structured.get("action") == "preview", "must be a preview: %r" % (pv.structured,)
    names = [it.get("name") for it in (pv.structured.get("items") or [])]
    assert form in names, "preview items must list the form: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""), "confirm=true",
                    "preview must instruct re-calling with confirm=true")
    assert "ZDelFormOnOpen_zz" in names, \
        "the preview must list the handler the form delete takes with it: %r" % (pv.structured,)
    assert_contains(pv.structured.get("message", ""), "EventHandler",
                    "the breakdown must name what the walk actually found")
    # ...and it must NOT be padded with the form's DERIVED data (the form-data structure, the BSL
    # context types/parameters/events, the standard commands): none of that is authored or persisted,
    # and counting it turned a small form into a 450-entry prompt (found by this round's live probe).
    assert len(names) < 60, \
        "the preview must count authored content, not derived data: %d entries" % (len(names),)
    # The prompt counts the form's CONTENT and points the caller here for the details, so the preview
    # has to list that content too - it used to answer with the BasicForm alone (issue #295 review).
    # A fresh form already carries its auto command bar.
    assert len(names) > 1, \
        "the preview must list the form's content, not the form alone: %r" % (pv.structured,)
    # The form must still render after a preview (not mutated).
    d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(d, "the form must still resolve after a preview")
    assert_contains(d.text, "Form Structure", "a preview must NOT remove the form")

    # Confirm: the form is removed (no "Node not found"), persisted off the owner .mdo.
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the form object (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    assert r.structured.get("fqn") == fqn, "must echo the target form fqn"
    # IMMEDIATE, unlike the top-object delete above, and for the reason spelled out there: the
    # owned-form branch calls forceExportToDisk itself, so its submission happens-before the #406
    # barrier's wait and the files really are settled when the call returns.
    assert_disk_path_gone("src/Catalogs/Catalog/Forms/%s/Form.form" % form,
                          ctx="the deleted form's content Form.form must be gone from disk")
    # The form's whole resource FOLDER (not just Form.form) must be gone - an orphan
    # Forms/<Name>/ folder survived the model delete, the owner delete and resync_to_disk before.
    assert_disk_path_gone("src/Catalogs/Catalog/Forms/%s" % form,
                          ctx="the deleted form's resource folder must be gone from disk")
    assert_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", form,
                      ctx="the deleted form's <forms> entry must be gone from the owner .mdo")
    # With the orphan folder gone, get_metadata_details on the form FQN no longer resolves it -
    # it must NOT render a live structure, and must behave exactly like a form that NEVER existed (the
    # form branch reports the same unresolvable-form ERROR for both, so the deleted form is now
    # indistinguishable from a never-existed one rather than half-resolving off the orphan file).
    gd = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    body = (gd.text or "") + (gd.error_text() if gd.is_error else "")
    assert_not_contains(body, "Form Structure",
                        "the deleted form must no longer render a structure")
    never = call("get_metadata_details",
                 {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ZZ_NeverExisted_e2e"]})
    never_body = (never.text or "") + (never.error_text() if never.is_error else "")
    deleted_unresolved = ("ERROR" in body) or ("no editable content model" in body)
    never_unresolved = ("ERROR" in never_body) or ("no editable content model" in never_body)
    assert deleted_unresolved and never_unresolved, \
        "the deleted form FQN must be as unresolvable as a never-existed one: %r vs %r" % (body, never_body)
    # Anti-cheat: re-creating the same form must SUCCEED (would fail "already exists" on a no-op delete).
    wait_for_project_ready()
    again = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(again, "re-creating the form proves the delete actually removed it")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_default_form_object_clears_owner_ref():
    # A form registered as the owner's default object form is deletable; the owner's
    # defaultObjectForm reference is cleared (no dangling ref) so the owner stays valid.
    form = "Z_McpDelDefaultForm"
    fqn = "Catalog.Catalog.Form." + form
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": fqn, "setAsDefault": True})
    assert_ok(cr, "seed default-object form to delete")
    wait_for_project_ready()

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete the default-object form (confirm)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    poll_disk_lacks("src/Catalogs/Catalog/Catalog.mdo", form,
                    ctx="the deleted default form must be gone from the owner .mdo (incl. the default ref)")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_form_object_missing_is_error():
    # Deleting a non-existent owned form is a clean error, not a silent no-op.
    fqn = "Catalog.Catalog.Form.NoSuchForm_zz"
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    e = assert_error(r, "delete a missing form object")
    assert_error_quality(e, names=["NoSuchForm_zz"], suggests=["not found", "get_metadata_details"],
                         ctx="a missing form object points to get_metadata_details")
    assert_no_diff("a rejected form-object delete must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# Reference blocking + force override. An object still referenced
# by other metadata the refactoring CANNOT auto-clean must BLOCK a confirm=true
# delete (action='blocked', success=false) unless force=true is also passed, in
# which case the object is deleted and the incoming reference is left dangling.
# Setup: a fresh Catalog referenced by an attribute Type on Catalog.Catalog.
# ──────────────────────────────────────────────────────────────────────────────


def _seed_referenced_catalog(cat, ref_attr):
    """Create Catalog.<cat>, then an attribute on Catalog.Catalog whose Type points at it.
    Deleting Catalog.<cat> is then blocked by that incoming metadata reference."""
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + cat})
    assert_ok(cr, "seed catalog to be referenced: " + cat)
    wait_for_project_ready()
    ca = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + ref_attr})
    assert_ok(ca, "seed the referencing attribute: " + ref_attr)
    wait_for_project_ready()
    st = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + ref_attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "CatalogRef", "ref": cat}]}}],
    })
    assert_ok(st, "point the attribute Type at Catalog." + cat)
    wait_for_project_ready()


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_without_force_is_blocked_by_incoming_reference():
    # The referenced catalog cannot be deleted while an attribute Type still points at it.
    cat, ref_attr = "E2EBlockedCat", "E2ERefAttr"
    _seed_referenced_catalog(cat, ref_attr)
    # The seeding itself dirties the tree (new catalog dir + Catalog.mdo/Configuration.mdo edits
    # are force-exported), so a plain assert_no_diff would flag the setup. Snapshot after the
    # seeding and assert the BLOCKED delete added NOTHING on top (verified live: status, tracked
    # diff and untracked-file hashes are byte-identical before/after a blocked delete).
    before = tree_snapshot()

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": "Catalog." + cat, "confirm": True})
    e = assert_error(r, "delete a still-referenced catalog without force must be blocked")
    # "reference", not "referenced": the message distinguishes incoming REFERENCES from platform
    # prohibitions now, so it says "incoming reference(s)" - pinning one inflection would fail the
    # test for a wording that is more precise, not less.
    assert_error_quality(e, names=[cat], suggests=["reference", "force"],
                         ctx="a blocked delete names the target and points at force=true")
    # Structured envelope marks the block and lists the referencer.
    assert r.structured is not None, "a JSON tool must return structuredContent on a blocked delete"
    assert r.structured.get("action") == "blocked", \
        "a still-referenced confirm=true delete without force must be blocked: %r" % (r.structured,)
    assert (r.structured.get("blockingReferencesCount") or 0) >= 1, \
        "the blocked delete must report at least one blocking reference: %r" % (r.structured,)
    # The object must SURVIVE and nothing must be written.
    assert_contains(_list_catalogs(), "| " + cat + " ",
                    "a blocked delete must NOT remove the still-referenced catalog")
    assert_tree_unchanged(before, "a blocked delete must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_force_deletes_referenced_object_leaving_dangling_reference():
    # force=true overrides the reference block: the catalog is deleted, the attribute Type is
    # left dangling (the refactoring did not auto-clean it).
    cat, ref_attr = "E2EForceCat", "E2EForceRefAttr"
    _seed_referenced_catalog(cat, ref_attr)

    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog." + cat, "confirm": True, "force": True,
    })
    assert_ok(r, "force-delete a still-referenced catalog")
    assert r.structured.get("action") == "executed", \
        "force=true must take the execute branch even when referenced: %r" % (r.structured,)
    assert r.structured.get("forced") is True, "a forced delete must echo forced=true: %r" % (r.structured,)
    # The catalog is gone from the model and disk; its sibling Catalog.Catalog survives.
    after = _list_catalogs()
    assert_not_contains(after, "| " + cat + " ", "force=true must remove Catalog." + cat)
    assert_contains(after, "| Catalog ", "the referencing Catalog.Catalog must survive a forced delete")
    poll_disk_path_gone("src/Catalogs/%s/%s.mdo" % (cat, cat),
                        ctx="a forced delete must remove the object's own .mdo from disk")


def _preview_until_caller(fqn, caller, timeout=60):
    """Preview until `caller` is listed: a freshly written caller reaches the index asynchronously."""
    deadline = time.monotonic() + timeout
    while True:
        r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn})
        assert_ok(r, "preview the delete of " + fqn)
        rows = r.structured.get("blockingReferences") or []
        if any(row.get("referencingObject") == caller for row in rows) or time.monotonic() > deadline:
            return r, rows
        time.sleep(2)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_a_bsl_caller_is_previewed_blocks_the_delete_and_is_left_dangling_by_force():
    """#1371: EDT's refactoring never rewrites nor reports a BSL caller, so the preview lists it from the
    code index, a plain confirm is blocked, and force reports it as left dangling."""
    callee, user = "E2EDelCallee1371", "E2EDelCaller1371"
    callee_path = module_file("CommonModules/%s/Module.bsl" % callee, "CommonModule." + callee, "Module")
    caller = module_file("CommonModules/%s/Module.bsl" % user, "CommonModule." + user, "Module")
    for name in (callee, user):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + name}),
                  "create CommonModule." + name)
    assert_ok(call("write_module_source", {"projectName": PROJECT, **module_address(callee_path), "mode": "create",
                                           "source": "Procedure Ping() Export\nEndProcedure\n\n"
                                                     "Procedure Again() Export\n\t" + callee + ".Ping();\n"
                                                     "EndProcedure\n"}),
              "write the callee, which also calls itself")
    assert_ok(call("write_module_source", {"projectName": PROJECT, **module_address(caller), "mode": "create",
                                           "source": "Procedure Use() Export\n\t" + callee + ".Ping();\n"
                                                     "EndProcedure\n"}),
              "write the caller")
    wait_for_named_projects_ready({PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT}, ctx="#1371 caller")

    for fqn in ("CommonModule." + callee, "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c." + callee):
        preview, rows = _preview_until_caller(fqn, caller)
        assert preview.structured.get("blocking") is True, \
            "a BSL caller makes the preview blocking: %r" % (preview.structured,)
        assert [(row.get("referencingObject"), row.get("reference"), row.get("line")) for row in rows] \
            == [(caller, "BSL code", 2)], \
            "exactly the caller is listed, with its line; the callee's own module is not: %r" % (rows,)
    before = tree_snapshot()

    blocked = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + callee, "confirm": True})
    e = assert_error(blocked, "a confirm=true delete of a module BSL still calls must be blocked")
    assert_error_quality(e, names=[callee], suggests=["reference", "force"],
                         ctx="the block names the target and points at force=true")
    assert blocked.structured.get("action") == "blocked", "%r" % (blocked.structured,)
    assert blocked.structured.get("blockingReferencesCount") == 1, "%r" % (blocked.structured,)
    assert_contains(_list_commonmodules(), "| " + callee + " ", "a blocked delete keeps the module")
    assert_tree_unchanged(before, "a blocked delete must not touch the project on disk")

    forced = call("delete_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + callee,
                                      "confirm": True, "force": True})
    assert_ok(forced, "force-delete the still-called module")
    assert forced.structured.get("action") == "executed", "%r" % (forced.structured,)
    assert_contains(forced.structured.get("message", ""), "1 incoming reference(s) were left dangling",
                    "force reports the caller as left dangling")
    assert [row.get("referencingObject") for row in forced.structured.get("blockingReferences") or []] \
        == [caller], "the dangling caller is listed: %r" % (forced.structured,)
    assert_not_contains(_list_commonmodules(), "| " + callee + " ", "force removes the module")
    assert_contains(_list_commonmodules(), "| " + user + " ", "the caller module itself is kept")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_preview_flags_blocking_reference_without_mutating():
    # The preview (confirm omitted) must surface the blocking reference so a caller sees what
    # would block, and must NOT mutate the project.
    cat, ref_attr = "E2EPreviewBlockCat", "E2EPreviewRefAttr"
    _seed_referenced_catalog(cat, ref_attr)
    # Snapshot after the (legitimately dirtying) seeding — the preview must add nothing on top.
    before = tree_snapshot()

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": "Catalog." + cat})
    assert_ok(r, "preview a still-referenced catalog delete")
    assert r.structured.get("action") == "preview", "absent confirm must preview: %r" % (r.structured,)
    assert r.structured.get("blocking") is True, \
        "the preview must mark a still-referenced node as blocking: %r" % (r.structured,)
    assert (r.structured.get("blockingReferencesCount") or 0) >= 1, \
        "the preview must list the blocking reference: %r" % (r.structured,)
    assert_contains(_list_catalogs(), "| " + cat + " ", "a preview must NOT delete the catalog")
    assert_tree_unchanged(before, "a preview must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix — bad input must error clearly AND change nothing
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_missing_project_name_is_error():
    r = call("delete_metadata", {"fqn": "CommonModule.Calc", "confirm": True})
    e = assert_error(r, "missing required projectName")
    assert_error_quality(e, names=["projectName"], suggests=["required", "list_projects"])
    assert_contains(_list_commonmodules(), "Calc", "a rejected call must not delete CommonModule.Calc")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_missing_fqn_is_error():
    r = call("delete_metadata", {"projectName": PROJECT, "confirm": True})
    e = assert_error(r, "missing required fqn")
    assert_error_quality(e, names=["fqn", "operations"], suggests=["required", "exactly one"])
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_nonexistent_project_is_error():
    bogus = "NoSuchProject_ZZZ_e2e"
    r = call("delete_metadata", {"projectName": bogus, "fqn": "CommonModule.Calc", "confirm": True})
    e = assert_error(r, "non-existent project")
    assert_error_quality(e, names=[bogus], suggests=["not found", "list_projects"])
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_nonexistent_node_is_error():
    bad = "CommonModule.DoesNotExist_e2e"
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": bad, "confirm": True})
    e = assert_error(r, "non-existent node")
    assert_error_quality(e, names=[bad], suggests=["Type.Name", "Catalog.Products"])
    assert_contains(e, "get_tool_guide('create_metadata')",
                    "the not-found message points to the create guide for the addressable kinds")
    assert_contains(_list_commonmodules(), "OK", "a rejected lookup must not delete the sibling OK")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_malformed_fqn_is_error_and_parent_survives():
    # A well-formed nested FQN whose CHILD does not exist -> resolveExisting returns null.
    # The parent must NOT be deleted as a side effect (the arity/child guard prevents that).
    bad = "Catalog.Catalog.Attribute.NoSuchAttr_e2e"
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": bad, "confirm": True})
    e = assert_error(r, "non-existent nested attribute")
    assert_error_quality(e, names=[bad], suggests=["not found"])
    assert_contains(_list_catalogs(), "| Catalog ",
                    "a failed nested-attribute delete must NOT delete the parent Catalog.Catalog")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_bare_token_without_dot_is_error():
    bad = "JustAName"
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": bad, "confirm": True})
    e = assert_error(r, "malformed FQN (no dot)")
    assert_error_quality(e, names=[bad], suggests=["Type.Name"])
    assert_no_diff("a rejected call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# XDTO PACKAGE MEMBER delete (issue #183 stream 1) — a Property nested in an
# ObjectType is deleted by its own FQN; its SIBLING property + the owning (now
# emptied) ObjectType both survive. Confirmed live: after the delete, the owner
# collapses to a self-closed <objectType name="Row"/> once its last remaining
# property is also gone, but here ONE sibling survives, so the ObjectType stays
# non-empty. On disk the change lands in the package's own Package.xdto.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_xdto_member():
    pkg, obj = "E2EXdtoDel", "Row"
    pkg_fqn = "XDTOPackage." + pkg
    xdto_path = "src/XDTOPackages/%s/Package.xdto" % pkg
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": pkg_fqn}), "seed the XDTO package")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": pkg_fqn + ".ObjectType." + obj}),
              "seed the ObjectType " + obj)
    wait_for_project_ready()
    gone_fqn = pkg_fqn + ".ObjectType.%s.Property.Gone" % obj
    kept_fqn = pkg_fqn + ".ObjectType.%s.Property.Kept" % obj
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": gone_fqn,
        "properties": [{"name": "type", "value": "string"}]}), "seed Property Gone")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": kept_fqn,
        "properties": [{"name": "type", "value": "string"}]}), "seed Property Kept")
    wait_for_project_ready()

    r = call("delete_metadata", {"projectName": PROJECT, "fqn": gone_fqn, "confirm": True})
    assert_ok(r, "delete the Gone property (confirm=true)")
    assert r.structured.get("action") == "executed", "confirm must execute: %r" % (r.structured,)
    assert r.structured.get("fqn") == gone_fqn, "must echo the target fqn"

    # Package.xdto is a brand-new UNTRACKED file (this test creates the whole package), so a plain
    # `git diff` (tracked files only) would never see it -- assert_diff_contains covers untracked
    # files too (the same reason poll_disk_lacks / poll_disk_path_gone read the actual file for
    # "gone" checks rather than relying on git diff).
    poll_disk_lacks(xdto_path, 'name="Gone"',
                    ctx="the deleted property must be gone from Package.xdto on disk")
    assert_diff_contains('name="Kept"',
                         ctx="the surviving sibling property must remain in Package.xdto on disk")
    assert_diff_contains('name="%s"' % obj,
                         ctx="the owning ObjectType must survive a member-only delete")

    # MODEL read-back: the direct type page no longer lists Gone, still lists Kept.
    type_fqn = pkg_fqn + ".ObjectType." + obj
    d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [type_fqn]})
    assert_ok(d, "get_metadata_details read-back on the owning type")
    assert_not_contains(d.text, "| Gone |", "the deleted property must be GONE from the model read-back")
    assert_contains(d.text, "| Kept |", "the surviving property must remain in the model read-back")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_preview_of_a_collection_attribute_lists_its_columns():
    """The preview must name the COLUMNS the confirmed delete will take with the attribute.

    Columns are containment children of a collection-typed form attribute, so EcoreUtil.remove
    removes them - but they are not in the `items` tree the preview used to walk. Listing only the
    attribute would understate the destruction of a two-phase confirm (issue #295 review).
    """
    attr, col = "E2EDelColOwner", "E2EDelCol"
    a = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(a, "seed the attribute")
    wait_for_project_ready()
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column." + col})
    assert_ok(c, "seed the column")
    wait_for_project_ready()

    r = call("delete_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "preview the collection attribute delete")
    assert r.structured.get("action") == "preview", \
        "confirm absent must take the preview branch: %r" % (r.structured,)
    names = [str(item.get("name")) for item in (r.structured.get("items") or [])]
    assert col in names, \
        "the preview must list the column the delete will remove: %r" % (names,)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_success_carries_no_marker_fields():
    """#643 reports markers for create/modify only: a delete's consequences land on its REFERRERS,
    which blockingReferences already names, so a delete success carries none of the four members."""
    fqn = _uncalled_module("E2ENoMarkersDel")
    settle_or_fail("this delete")
    r = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(r, "delete %s (confirm=true)" % fqn)
    assert r.structured.get("action") == "executed", "must take the execute branch: %r" % (r.structured,)
    assert r.structured.get("forced") is False and "blockingReferences" not in r.structured, \
        "a plain success, not a forced one: %r" % (r.structured,)
    assert_no_marker_fields(r.structured, "a delete success reports no written-object markers")
    assert_not_contains(_list_commonmodules(), "| E2ENoMarkersDel ", "MODEL read-back: %s is gone" % fqn)


# Nested subsystems (#734). The orchestrator owns fixture and model restoration.
_SUBSYSTEM_PARENT_FQN = "Subsystem.Subsystem"
_SUBSYSTEM_PARENT_MDO = "src/Subsystems/Subsystem/Subsystem.mdo"
_SUBSYSTEM_CHILD_FQN = "Subsystem.Subsystem.Subsystem.E2EDelChild"
_SUBSYSTEM_CHILD_MDO = "src/Subsystems/Subsystem/Subsystems/E2EDelChild/E2EDelChild.mdo"
_CONFIGURATION_MDO = "src/Configuration/Configuration.mdo"


def _seed_nested_delete_child():
    seed = call("create_metadata", {"projectName": PROJECT, "fqn": _SUBSYSTEM_CHILD_FQN})
    assert_ok(seed, "seed the nested subsystem under the fixture's Subsystem.Subsystem")
    # The seed is setup, not the call under test: poll, as the nested-create e2e does, so a slow
    # seed export fails here as a setup problem instead of looking like a delete defect.
    parent_xml = poll_disk_contains_all(_SUBSYSTEM_PARENT_MDO, ["<subsystems>E2EDelChild</subsystems>"],
                                        ctx="the parent must register the seeded child on disk")
    child_xml = poll_disk_contains_all(_SUBSYSTEM_CHILD_MDO, ["<name>E2EDelChild</name>"],
                                       ctx="the seeded child must have its own persisted top-object file")
    settle_or_fail("the delete of the newly created nested subsystem")
    return parent_xml, child_xml


def _exercise_nested_subsystem_delete(address, preview_only=False, force=False):
    settle_or_fail("the nested-subsystem delete round trip")
    configuration_before = read_disk(_CONFIGURATION_MDO)
    parent_before, child_before = _seed_nested_delete_child()
    if preview_only:
        before_preview = tree_snapshot()
        preview = call("delete_metadata", {"projectName": PROJECT, "fqn": address})
        # Preview reads once immediately too: no later model request can hide a write.
        parent_after_preview = read_disk(_SUBSYSTEM_PARENT_MDO)
        child_after_preview = read_disk(_SUBSYSTEM_CHILD_MDO)
        assert_ok(preview, "preview deleting the addressed nested subsystem")
        assert preview.structured.get("action") == "preview", preview.structured
        assert preview.structured.get("fqn") == _SUBSYSTEM_CHILD_FQN, preview.structured
        items = preview.structured.get("items") or []
        assert any("E2EDelChild" in str(item.get("name")) for item in items), \
            "preview must name the child it would remove: %r" % (items,)
        assert parent_after_preview == parent_before, "preview must not alter the seeded parent"
        assert child_after_preview == child_before, "preview must not alter the seeded child"
        assert_tree_unchanged(before_preview, "the nested delete preview must write nothing")
        assert_no_diff_rel(PROJECT_REL + "/" + _CONFIGURATION_MDO,
                           "nested create and preview must leave Configuration.mdo unchanged")

        model = call("list_subsystems", {"projectName": PROJECT})
        assert_ok(model, "read back the unmodified subsystem tree after preview")
        assert_contains(model.text, _SUBSYSTEM_CHILD_FQN, "preview must keep the child in the model")
        return

    result = call("delete_metadata", {
        "projectName": PROJECT, "fqn": address, "confirm": True, "force": force,
    })
    # The delete submits its PARENT's export. Assert that file immediately, before polling
    # the child's removal or making a model call; those would give a broken barrier more time.
    parent_after_delete = read_disk(_SUBSYSTEM_PARENT_MDO)
    assert_ok(result, "confirm the nested-subsystem delete")
    configuration_after_delete = read_disk(_CONFIGURATION_MDO)
    assert_not_contains(parent_after_delete, "<subsystems>E2EDelChild</subsystems>",
                        "the parent registration must already be removed on return")
    assert_contains(parent_after_delete, "<name>Subsystem</name>", "the parent itself must survive")
    assert configuration_after_delete == configuration_before, \
        "a nested delete must leave Configuration.mdo unchanged"
    assert result.structured.get("action") == "executed", result.structured
    assert result.structured.get("fqn") == _SUBSYSTEM_CHILD_FQN, result.structured
    assert result.structured.get("forced") is force, result.structured
    # A completed generic delete omits persisted; only a partial result carries persisted=false.
    assert "persisted" not in result.structured, result.structured
    poll_disk_path_gone(_SUBSYSTEM_CHILD_MDO,
                        ctx="EDT must remove the deleted child's separate top-object file")
    assert_no_diff_rel(PROJECT_REL + "/" + _CONFIGURATION_MDO,
                       "nested delete must not rewrite Configuration.mdo")
    after = call("list_subsystems", {"projectName": PROJECT})
    assert_ok(after, "read the subsystem tree after deleting the child")
    assert_not_contains(after.text, "E2EDelChild", "the child must also be absent from the model")
    assert_contains(after.text, _SUBSYSTEM_PARENT_FQN, "the parent must remain in the model")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_nested_subsystem_preview_writes_nothing():
    _exercise_nested_subsystem_delete(_SUBSYSTEM_CHILD_FQN, preview_only=True)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_nested_subsystem_from_model_and_disk():
    # This deliberately reaches confirm directly, so the OLD jar's confirmed-chain refusal is red
    # in its own scenario instead of being hidden by the separate preview regression.
    _exercise_nested_subsystem_delete(_SUBSYSTEM_CHILD_FQN)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_nested_subsystem_delete_with_russian_nonleading_token():
    _exercise_nested_subsystem_delete(
        "Subsystem.Subsystem.\u041f\u043e\u0434\u0441\u0438\u0441\u0442\u0435\u043c\u0430.E2EDelChild",
        force=True)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_missing_nested_subsystem_explains_the_whole_chain():
    address = "Subsystem.Subsystem.Subsystem.E2ENoSuchDeleteChild"
    result = call("delete_metadata", {"projectName": PROJECT, "fqn": address, "confirm": True})
    error = assert_error(result, "a missing nested subsystem must be refused")
    assert_error_quality(error, names=[address], suggests=["list_subsystems"])
    assert_contains(error, "Subsystem.<Parent>.Subsystem.<Child>", "the error must teach the chain grammar")
    assert_not_contains(error, "Any node create_metadata can address", "remove the old false promise")
    assert_no_diff("a missing nested-subsystem delete must write nothing")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_malformed_subsystem_chain_is_refused_by_the_shared_rule():
    # #897 review: the same rule modify_metadata refuses a malformed chain request with, whether or not
    # the address parses as a chain - and the fixture subsystem it starts from survives.
    for address, reason in (("Subsystem.Subsystem..Subsystem.E2EX", "EMPTY segment"),
                            ("Subsystem.Subsystem.Catalog.Catalog", "is not a subsystem address")):
        result = call("delete_metadata", {"projectName": PROJECT, "fqn": address, "confirm": True})
        error = assert_error(result, "a malformed subsystem chain " + address)
        assert_error_quality(error, names=[address], suggests=[reason, "Nothing was deleted"],
                             ctx="the shared malformed-chain refusal")
    assert_no_diff("a refused malformed chain must delete nothing")


def _exercise_subsystem_parent_cascade(nested_parent):
    settle_or_fail("the subsystem tree delete")
    configuration_before = read_disk(_CONFIGURATION_MDO)
    if nested_parent:
        parent_fqn = _SUBSYSTEM_CHILD_FQN
        parent_name = "E2EDelChild"
        parent_folder = "src/Subsystems/Subsystem/Subsystems/E2EDelChild"
        container_mdo = _SUBSYSTEM_PARENT_MDO
        registration = "<subsystems>E2EDelChild</subsystems>"
    else:
        parent_fqn = "Subsystem.E2EDelParent"
        parent_name = "E2EDelParent"
        parent_folder = "src/Subsystems/E2EDelParent"
        container_mdo = _CONFIGURATION_MDO
        registration = "<subsystems>Subsystem.E2EDelParent</subsystems>"

    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": parent_fqn}),
              "seed the parent whose tree will be deleted")
    poll_disk_contains(container_mdo, registration, ctx="the container must register the parent")
    poll_disk_contains(parent_folder + "/" + parent_name + ".mdo", "<name>%s</name>" % parent_name,
                       ctx="the seeded parent must be on disk")
    settle_or_fail("seeding the subsystem descendants")
    child_fqn = parent_fqn + ".Subsystem.E2EDelCascadeChild"
    child_folder = parent_folder + "/Subsystems/E2EDelCascadeChild"
    descendants = [
        (child_fqn, child_folder, "E2EDelCascadeChild"),
        (child_fqn + ".Subsystem.E2EDelCascadeGrandchild",
         child_folder + "/Subsystems/E2EDelCascadeGrandchild", "E2EDelCascadeGrandchild"),
        (parent_fqn + ".Subsystem.E2EDelCascadeSibling",
         parent_folder + "/Subsystems/E2EDelCascadeSibling", "E2EDelCascadeSibling"),
    ]
    for fqn, folder, name in descendants:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
                  "seed a nested descendant for the cascade preview")
        poll_disk_contains(folder + "/" + name + ".mdo", "<name>%s</name>" % name,
                           ctx="every descendant must have its own persisted file")
        settle_or_fail("the cascade preview after seeding " + fqn)

    before_preview = tree_snapshot()
    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": parent_fqn})
    assert_tree_unchanged(before_preview, "the parent preview must preserve the whole seeded tree")
    assert_ok(preview, "preview deleting a subsystem and its descendants")
    assert preview.structured.get("action") == "preview", preview.structured
    for fqn, _, _ in descendants:
        assert_contains(preview.structured.get("message", ""), fqn,
                        "the preview message must disclose every nested descendant by chain FQN")
    before = call("list_subsystems", {"projectName": PROJECT})
    assert_ok(before, "read the tree preserved by the preview")
    assert_contains(before.text, parent_fqn, "preview must preserve the parent in the model")
    for fqn, _, _ in descendants:
        assert_contains(before.text, fqn, "preview must preserve every descendant in the model")

    result = call("delete_metadata", {
        "projectName": PROJECT, "fqn": parent_fqn, "confirm": True, "force": nested_parent,
    })
    # The registering file is read ONCE, immediately after the delete call, before any other MCP call.
    container_after = read_disk(container_mdo)
    assert_ok(result, "confirm the subsystem tree cascade")
    assert_not_contains(container_after, registration, "the parent's registration must be gone on return")
    assert result.structured.get("action") == "executed", result.structured
    assert result.structured.get("forced") is nested_parent, result.structured
    assert "persisted" not in result.structured, result.structured
    if nested_parent:
        assert read_disk(_CONFIGURATION_MDO) == configuration_before, \
            "a nested parent cascade must leave Configuration.mdo unchanged"
    poll_disk_path_gone(parent_folder, ctx="EDT must remove the deleted parent's folder")
    for _, folder, _ in descendants:
        poll_disk_path_gone(folder, ctx="EDT must remove every descendant folder")
    after = call("list_subsystems", {"projectName": PROJECT})
    assert_ok(after, "read the subsystem tree after the cascade")
    assert_not_contains(after.text, parent_name, "the parent must be absent from the model")
    for _, _, name in descendants:
        assert_not_contains(after.text, name, "no descendant may survive under another parent or as an orphan")
    assert_contains(after.text, _SUBSYSTEM_PARENT_FQN, "the fixture's top-level subsystem must survive")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_top_level_subsystem_preview_and_confirm_cascade_to_all_descendants():
    _exercise_subsystem_parent_cascade(False)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_nested_subsystem_preview_and_force_confirm_cascade_to_all_descendants():
    _exercise_subsystem_parent_cascade(True)


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_delete_external_data_source_cube_members_825():
    eds = "ExternalDataSource.E2E825Delete"
    cube = eds + ".Cube.C"
    table = cube + ".DimensionTable.DT"
    field = table + ".Field.F"
    dimension = cube + ".Dimension.D"
    resource = cube + ".Resource.R"
    base = "src/ExternalDataSources/E2E825Delete/Cubes/C/"
    for fqn in [eds, cube, table, field, dimension, resource]:
        assert wait_for_project_ready(), "indexing before create " + fqn
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    for fqn, path, needle in [
        (field, base + "DimensionTables/DT/DT.mdo", "<name>F</name>"),
        (dimension, base + "C.mdo", "<name>D</name>"),
        (resource, base + "C.mdo", "<name>R</name>"),
        (table, base + "C.mdo", "<dimensionTables>" + table + "</dimensionTables>"),
    ]:
        assert wait_for_project_ready(), "indexing before delete preview " + fqn
        before = read_disk(path)
        assert_contains(before, needle, "present before delete")
        requested = fqn.replace(".DimensionTable.", ".ТаблицаИзмерения.").replace(".Field.", ".Поле.")
        preview = call("delete_metadata", {"projectName": PROJECT, "fqn": requested})
        assert_ok(preview, "preview " + fqn)
        assert read_disk(path) == before, "preview must preserve the registering file"
        present = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
        assert_ok(present)
        assert_not_contains(present.text, "## Errors", "preview preserves the node")
        assert wait_for_project_ready(), "indexing before delete confirm " + fqn
        deleted = call("delete_metadata", {"projectName": PROJECT, "fqn": requested, "confirm": True})
        assert_ok(deleted, "delete " + fqn)
        assert deleted.structured.get("persisted") is not False, deleted.structured
        assert_not_contains(read_disk(path), needle, "immediate registering-file export")
        gone = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
        assert_ok(gone)
        assert_contains(gone.text, "## Errors", "confirmed delete removes the addressed node")
        assert_contains(gone.text, "not found", "the missing-node read must name its failure")
    poll_disk_path_gone(base + "DimensionTables/DT")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_confirm_deletes_style_item_with_verified_directory_cleanup():
    fqn = "StyleItem.E2EDeleteStyleDirectory"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed a style item")
    directory = "src/StyleItems/E2EDeleteStyleDirectory"
    assert_contains(read_disk(directory + "/E2EDeleteStyleDirectory.mdo"),
                    "<name>E2EDeleteStyleDirectory</name>", "positive control: the export exists")
    result = call("delete_metadata", {"projectName": PROJECT, "fqn": fqn, "confirm": True})
    assert_ok(result, "delete must verify the StyleItems directory instead of reporting mutation failure")
    assert result.structured.get("action") == "executed", result.structured
    poll_disk_path_gone(directory, ctx="the deleted style item's directory is removed")
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(details)
    assert_contains(details.text, "## Errors", "deleted style item must no longer resolve in the model")
    assert_contains(details.text, fqn)
    assert_not_contains(details.text, "**Origin:**", "deleted object must not render")


@e2e_test(tool="delete_metadata", kind="write-metadata")
def test_a_caller_written_just_before_blocks_the_delete():
    """#1617: the delete reads its BSL callers from the index a rename reads, so a module written right before it
    must be reported at once, on the preview and on the confirm."""
    target = _uncalled_module("E2EУдаляемый1617")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule.E2EDelUser1617"}),
              "create the caller module")
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, "fqn": "CommonModule.E2EDelUser1617", "mode": "create", "awaitMarkers": False,
        "source": "Procedure Use() Export\n\tE2EУдаляемый1617.Выполнить1();\nEndProcedure\n"}), "write the caller")
    preview = call("delete_metadata", {"projectName": PROJECT, "fqn": target})
    assert_ok(preview, "preview right after the write")
    assert preview.structured.get("blockingReferencesCount") == 1, "%r" % (preview.structured,)
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, "fqn": "CommonModule.E2EDelUser1617", "mode": "append", "awaitMarkers": False,
        "source": "Procedure UseAgain() Export\n\tE2EУдаляемый1617.Выполнить1();\nEndProcedure\n"}),
        "write the caller again")
    refused = call("delete_metadata", {"projectName": PROJECT, "confirm": True,
                                       "fqn": "ОбщийМодуль.E2EУдаляемый1617"})
    assert_error(refused, "the caller written right before the confirm blocks the delete")
    rows = [row.get("referencingObject") for row in refused.structured.get("blockingReferences") or []]
    assert rows == ["CommonModules/E2EDelUser1617/Module.bsl"] * 2, "both calls block: %r" % (refused.structured,)
    assert_contains(_list_commonmodules(), "E2EУдаляемый1617", "the module is still there")
