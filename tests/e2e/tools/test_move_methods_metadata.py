"""Metadata references are manual work. Changing a module's execution context is a blocker."""

import xml.etree.ElementTree as ET

from harness import (
    PROJECT, assert_contains, assert_ok, assert_tree_unchanged, call, e2e_test, follow_pending,
    read_disk, settle_or_fail, tree_snapshot,
)


@e2e_test(tool="move_methods", kind="write-metadata")
def test_preview_keeps_handler_and_job_bindings_and_blocks_new_remote_calls():
    # Calc.Add is an exported function called by Calc.Test. DrySignal has an unrelated Add.
    event = "EventSubscription.E2E1637OnWrite"
    job = "ScheduledJob.E2E1637Nightly"
    remote = "CommonModule.E2E1637Remote"
    bindings = [(event, "handler", "EventSubscriptions"), (job, "methodName", "ScheduledJobs")]
    for fqn, prop, folder in bindings:
        name = fqn.split(".")[1]
        path = "src/%s/%s/%s.mdo" % (folder, name, name)
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "create " + fqn)
        assert ET.fromstring(read_disk(path)).findtext("name") == name
        settle_or_fail("create " + fqn)
        properties = [{"name": prop, "value": "ОбщийМодуль.Calc.Add"}]
        if fqn == event:
            properties = [{"name": "source", "value": {"types": [{"kind": "CatalogObject", "ref": "Catalog"}]}},
                          {"name": "event", "value": "BeforeWrite"}] + properties
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": properties}),
                  "bind " + fqn)
        assert ET.fromstring(read_disk(path)).findtext(prop) == "CommonModule.Calc.Add"
        settle_or_fail("read back " + fqn)
        details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(details, fqn)
        assert_contains(details.text, "CommonModule.Calc.Add", "the stored metadata binding")

    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": remote,
                                        "commonModuleKind": "ServerCall"}), "create a remote target")
    owner = ET.fromstring(read_disk("src/CommonModules/E2E1637Remote/E2E1637Remote.mdo"))
    assert owner.findtext("serverCall") == "true"
    settle_or_fail("preview the method move")
    before = tree_snapshot()
    args = {"projectName": PROJECT, "fromFqn": "CommonModule.Calc",
            "toFqn": "CommonModule.CascadeUser", "methodNames": ["ADD"]}
    preview = follow_pending(call("move_methods", args), "preview string-valued metadata references")
    assert_ok(preview, "preview metadata bindings")
    data = preview.structured
    assert data["canConfirm"] is True and data["complete"] is True, data
    assert [(row["fqn"], row["line"]) for row in data["calls"]] == [("CommonModule.Calc", 6)], data
    assert data["totalMetadata"] == 2, data
    assert data["metadata"] == [
        f"{PROJECT} {fqn}.{prop} - update manually from CommonModule.Calc.Add to CommonModule.CascadeUser.Add"
        for fqn, prop, _ in bindings], data
    assert_tree_unchanged(before, "manual binding review must not edit any file")

    unsafe = follow_pending(call("move_methods", dict(args, toFqn=remote)), "check server-call exposure")
    assert_ok(unsafe, "preview an incompatible target")
    data = unsafe.structured
    assert data["canConfirm"] is False and "contentHash" not in data, data
    assert any(remote + " has serverCall=true" in reason and "serverCall=false" in reason
               for reason in data["blockers"]), data
    assert_tree_unchanged(before, "a broader execution context cannot be applied")
