"""Live Workmate registry. Use a disposable TestConfiguration with consent configured."""

import json
import os
from pathlib import Path

from harness import (
    E2ESkip, PROJECT, PROJECT_DIR, WORKMATE_EDIT, WORKMATE_PREFIX, _post,
    assert_contains, assert_no_diff, assert_ok, call, e2e_test, poll_disk_contains_all,
)


def _surface():
    if os.environ.get("EDT_MCP_WORKMATE_E2E", "").strip() in ("", "0", "false", "no"):
        raise E2ESkip("set EDT_MCP_WORKMATE_E2E=1 on a Workmate stand")
    catalogue = call("list_toolsets", {})
    assert_ok(catalogue)
    group = next(row for row in catalogue.structured["toolsets"] if row["id"] == "workmate")
    if not group["tools"] or not group["visible"]:
        raise E2ESkip(catalogue.structured["workmateStatus"])
    tools = _post("tools/list", {})["result"]["tools"]
    return set(group["tools"]), {t["name"]: t for t in tools if t["name"].startswith(WORKMATE_PREFIX)}


@e2e_test(tool="_workmate", kind="read")
def test_workmate_registry_and_help():
    registered, listed = _surface()
    names = {name[len(WORKMATE_PREFIX):].lower() for name in registered | set(listed)}
    excluded = {name for name in names if name in ("execute", "fetch", "jgit") or name.startswith("jshell")}
    assert not excluded, excluded
    expected = registered - {os.environ.get("EDT_MCP_WORKMATE_DISABLED")}
    assert set(listed) == expected, (expected - set(listed), set(listed) - expected)
    assert {WORKMATE_EDIT, "workmate_Read", "workmate_Write", "workmate_Glob"} <= registered
    assert WORKMATE_EDIT in listed and "workmate_Read" in listed
    properties = listed["workmate_Read"]["inputSchema"]["properties"]
    assert properties["first_line"]["description"]
    result = call(WORKMATE_EDIT, {"operation": "help"})
    assert_ok(result)
    help_data = json.loads(result.text)
    assert help_data["tool"] == "1C_EditMetadata"
    assert "createObject" in {item["operation"] for item in help_data["operations"]}
    assert_no_diff()


@e2e_test(tool="workmate_Read", kind="read")
def test_workmate_read_fixture():
    _surface()
    path = Path(PROJECT_DIR, "src/Catalogs/Catalog/Catalog.mdo")
    result = call("workmate_Read", {"path": path.as_posix(), "first_line": 1, "lines_number": 12})
    assert_ok(result)
    assert_contains(result.text, "<name>Catalog</name>")
    failed = call("workmate_Read", {})
    assert failed.is_error and "path" in failed.text and "required" in failed.text
    assert_no_diff()


@e2e_test(tool=WORKMATE_EDIT, kind="write-metadata")
def test_workmate_create_catalog():
    _surface()
    name = "E1453Workmate"
    fqn = "Catalog." + name
    result = call(WORKMATE_EDIT, {"operation": "createObject", "project_name": PROJECT, "object_name": fqn})
    assert_ok(result)
    created = json.loads(result.text)
    assert created["success"] is True and created["changed"] is True and created["target"] == fqn
    poll_disk_contains_all("src/Catalogs/%s/%s.mdo" % (name, name), ["<name>%s</name>" % name])
    poll_disk_contains_all("src/Configuration/Configuration.mdo", [fqn])
    readback = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "catalogs"})
    assert_ok(readback)
    assert_contains(readback.text, name)


@e2e_test(tool="_workmate", kind="read")
def test_workmate_one_disabled():
    registered, listed = _surface()
    if os.environ.get("EDT_MCP_WORKMATE_DISABLED") != "workmate_Glob":
        raise E2ESkip("uncheck only workmate_Glob and set EDT_MCP_WORKMATE_DISABLED=workmate_Glob")
    assert set(listed) == registered - {"workmate_Glob"} and "workmate_Glob" in registered
    refused = call("workmate_Glob", {})
    assert refused.is_error and "disabled by the user" in refused.text
    assert_no_diff()
