"""Batch UUID mapping: refusal/preview contracts, disk-first S1 and S2 cross-tool checks."""

from pathlib import Path
import xml.etree.ElementTree as ET

from harness import (
    PROJECT, PROJECT_REL, TESTS_PROJECT, TESTS_PROJECT_REL, SUPPORTED_PROJECT, SUPPORTED_REL,
    EXT_OBJECTS_PROJECT, REPO_ROOT, call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_no_diff, assert_no_diff_rel,
    read_fixture_file, restore_extension_fixture, split_markdown_row, e2e_test,
)

TOOL = "set_extension_object_mapping"
ROOT_MDO = "src/Configuration/Configuration.mdo"
CATALOG_MDO = "src/Catalogs/Catalog/Catalog.mdo"
CALC_MDO = "src/CommonModules/Calc/Calc.mdo"
MAPPING_FLAG = "keepMappingToExtendedConfigurationObjectsByIDs"


def _json_call(tool, arguments):
    result = call(tool, arguments)
    assert_ok(result, tool)
    assert isinstance(result.structured, dict), result
    assert result.structured.get("success") is True, result.structured
    return result.structured


def _preview(project, operation, **extra):
    result = _json_call(TOOL, dict(projectName=project, operation=operation, **extra))
    assert result["action"] == "preview", result
    assert result["confirmationRequired"] is True, result
    return result


def _confirm(project, operation, preview, **extra):
    result = _json_call(TOOL, dict(projectName=project, operation=operation, confirm=True,
                                  expectedHash=preview["contentHash"], **extra))
    if result["action"] == "changed":
        assert result["verificationState"] == "verified", result
    return result


def _rows(preview):
    return {row["fqn"]: row for row in preview["rows"]}


def _project_directory(project):
    result = call("list_projects", {})
    assert_ok(result, "discover temporary project's directory")
    columns = None
    for line in result.text.splitlines():
        cells = split_markdown_row(line)
        if not cells:
            continue
        if columns is None:
            names = [cell.lower() for cell in cells]
            if "name" in names and "path" in names:
                columns = names.index("name"), names.index("path")
        elif len(cells) > max(columns) and cells[columns[0]] == project:
            return Path(cells[columns[1]])
    raise AssertionError("list_projects did not report a path for " + project)


def _language(root):
    return next(node for node in root.findall("languages") if node.findtext("name") == "English")


def _assert_unmapped(root):
    for node in root.iter():
        assert "extendedConfigurationObject" not in node.attrib, ET.tostring(node, encoding="unicode")
        assert not (node.tag == "extendedConfigurationObject" and node.text == "Checked"), node.text


def _fixture_clean(context):
    assert_no_diff(context)
    assert_no_diff_rel(TESTS_PROJECT_REL, context)


@e2e_test(tool=TOOL, kind="action")
def test_mapping_schema_refusal_changes_neither_fixture():
    error = assert_error(call(TOOL, {"projectName": TESTS_PROJECT, "operation": "bogus"}),
                         "schema-invalid operation")
    assert_error_quality(error, names=["operation", "bogus"], suggests=["disable", "relink", "inputSchema"])
    assert_contains(error, "Invalid arguments for 'set_extension_object_mapping'; nothing was run:")
    _fixture_clean("schema refusal is read only")


@e2e_test(tool=TOOL, kind="action")
def test_mapping_refusals_change_neither_fixture():
    cases = [
        ({}, ["projectName"], ["Pass"]),
        ({"projectName": PROJECT, "operation": "disable"}, [PROJECT], ["list_projects"]),
        ({"projectName": EXT_OBJECTS_PROJECT, "operation": "disable"},
         [EXT_OBJECTS_PROJECT], ["list_projects"]),
        ({"projectName": TESTS_PROJECT, "operation": "disable", "objectFqns": ["Catalog.tests_ExtOnly"]},
         ["Catalog.tests_ExtOnly"], ["get_metadata_objects"]),
        ({"projectName": TESTS_PROJECT, "operation": "disable", "objectFqns": ["Catalog.DoesNotExist"]},
         ["Catalog.DoesNotExist"], ["get_metadata_objects"]),
        ({"projectName": TESTS_PROJECT, "operation": "disable", "confirm": True},
         ["expectedHash"], ["preview"]),
        ({"projectName": TESTS_PROJECT, "operation": "disable", "confirm": True, "expectedHash": "foreign"},
         ["expectedHash"], ["preview"]),
        ({"projectName": TESTS_PROJECT, "operation": "disable", "limit": 0}, ["limit", "0"], ["1..500"]),
    ]
    root_before = read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO)
    catalog_before = read_fixture_file(TESTS_PROJECT_REL, CATALOG_MDO)
    for arguments, names, suggests in cases:
        error = assert_error(call(TOOL, arguments), "mapping refusal")
        assert_error_quality(error, names=names, suggests=suggests)
        assert error.endswith("Nothing was changed."), error
        assert read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO) == root_before
        assert read_fixture_file(TESTS_PROJECT_REL, CATALOG_MDO) == catalog_before
        _fixture_clean("mapping refusal is read only")


@e2e_test(tool=TOOL, kind="read")
def test_mapping_preview_covers_members_and_bilingual_selection_with_one_hash_per_plan():
    complete = _preview(TESTS_PROJECT, "disable")
    rows = _rows(complete)
    for fqn in ("Language.English", "Catalog.Catalog", "Catalog.Catalog.Form.ItemForm", "CommonModule.Calc"):
        assert rows[fqn]["state"] == "Checked", rows
        assert rows[fqn]["link"] == "linked", rows
        assert rows[fqn]["result"] == "change", rows
    assert complete["totals"]["covered"] == complete["total"], complete
    for offset in range(complete["total"]):
        page = _preview(TESTS_PROJECT, "disable", offset=offset, limit=1)
        assert page["contentHash"] == complete["contentHash"], page
        assert page["rows"] == complete["rows"][offset:offset + 1], page
        assert page["hasMore"] is (offset + 1 < complete["total"]), page
    past = _preview(TESTS_PROJECT, "disable", offset=complete["total"], limit=1)
    assert past["rows"] == [] and past["hasMore"] is False, past
    english = _preview(TESTS_PROJECT, "disable", objectFqns=["Language.English", "Catalog.Catalog"])
    russian = _preview(TESTS_PROJECT, "disable", objectFqns=["Язык.English", "Справочник.Catalog"])
    assert english["rows"] == russian["rows"], (english, russian)
    assert english["contentHash"] == russian["contentHash"], (english, russian)
    _fixture_clean("preview and pages must not write")


@e2e_test(tool=TOOL, kind="write-metadata")
def test_mapping_disable_xml_round_trip_and_relink_to_another_base():
    name = "Tmp1062Mapping_e2e"
    project = PROJECT + "." + name
    directory = None
    attempted = False
    try:
        attempted = True
        created = _json_call("create_project", {"projectKind": "extension", "name": name, "baseProjectName": PROJECT})
        assert created["project"] == project, created
        directory = _project_directory(project)
        adopted = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": "Catalog.Catalog",
                                                 "extensionProjectName": project})
        assert_ok(adopted, "S2: adopt the catalog in the temporary extension")
        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Configuration",
                                            "properties": [{"name": MAPPING_FLAG, "value": False}]}), "S1 flag")
        disable = _preview(TESTS_PROJECT, "disable")
        changed = _confirm(TESTS_PROJECT, "disable", disable)
        # DISK FIRST: no further MCP call may give a broken early-returning writer time to catch up.
        _assert_unmapped(ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, CATALOG_MDO)))
        _assert_unmapped(ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, CALC_MDO)))
        _assert_unmapped(_language(ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO))))
        assert changed["action"] == "changed" and changed["exported"] == "completed", changed
        unchanged = _preview(TESTS_PROJECT, "disable")
        assert unchanged["totals"]["change"] == 0, unchanged
        disabled_rows = _rows(unchanged)
        for fqn in ("Language.English", "Catalog.Catalog", "Catalog.Catalog.Form.ItemForm", "CommonModule.Calc"):
            assert disabled_rows[fqn]["state"] == "None", disabled_rows[fqn]
        assert _confirm(TESTS_PROJECT, "disable", unchanged)["action"] == "unchanged"
        assert_ok(call("clean_project", {"projectName": TESTS_PROJECT}), "refresh EDT validation before XML export")
        output = directory / "mapping-xml"
        assert_ok(call("export_configuration_to_xml", {"projectName": TESTS_PROJECT,
                                                       "outputPath": str(output)}), "S1 XML export")
        assert (output / "Configuration.xml").is_file(), output
        xml_roots = [ET.parse(path).getroot() for path in output.rglob("*.xml")]
        nodes = [node for root in xml_roots for node in root.iter()]
        assert not any(node.tag.rsplit("}", 1)[-1] == "ExtendedConfigurationObject" for node in nodes)
        flags = [node.text for node in nodes
                 if node.tag.rsplit("}", 1)[-1] == "KeepMappingToExtendedConfigurationObjectsByIDs"]
        assert flags == ["false"], flags
        relink = _preview(TESTS_PROJECT, "relink")
        _confirm(TESTS_PROJECT, "relink", relink)
        # Verify UUIDs against independent committed base files, including the subordinate form and language.
        base_catalog = ET.fromstring(read_fixture_file(PROJECT_REL, CATALOG_MDO))
        extension_catalog = ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, CATALOG_MDO))
        assert extension_catalog.attrib["extendedConfigurationObject"] == base_catalog.attrib["uuid"]
        assert (extension_catalog.find("forms").attrib["extendedConfigurationObject"]
                == base_catalog.find("forms").attrib["uuid"])
        base_language = _language(ET.fromstring(read_fixture_file(PROJECT_REL, ROOT_MDO)))
        extension_language = _language(ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, ROOT_MDO)))
        assert extension_language.attrib["extendedConfigurationObject"] == base_language.attrib["uuid"]
        restore_extension_fixture("S1 completed before the S2 move")
        _fixture_clean("S1 restored")
        moved = _json_call("set_extension_base_project", {"projectName": project,
                                                          "baseProjectName": SUPPORTED_PROJECT, "confirm": True})
        assert moved["restart"] == "completed", moved
        transferred = _preview(project, "relink")
        rows = _rows(transferred)
        assert rows["Language.English"]["link"] == "uuidDiffers", rows
        assert rows["Language.English"]["result"] == "change", rows
        assert rows["Catalog.Catalog"]["result"] == "skip", rows
        assert rows["Catalog.Catalog"]["reason"] == "missingInBase", rows
        catalog_path = directory / CATALOG_MDO
        missing_before = catalog_path.read_bytes()
        _confirm(project, "relink", transferred)
        root_after = ET.parse(directory / ROOT_MDO).getroot()
        assert catalog_path.read_bytes() == missing_before, "missing counterpart must not be written"
        target_language = _language(ET.fromstring(read_fixture_file(SUPPORTED_REL, ROOT_MDO)))
        expected_uuid = target_language.attrib["uuid"]
        stored_language = _language(root_after)
        assert stored_language.attrib["extendedConfigurationObject"] == expected_uuid, ET.tostring(stored_language)
        assert stored_language.findtext("extension/extendedConfigurationObject") == "Checked", (
            ET.tostring(stored_language))
        # The mismatch audit omits UUID mappings; full mode reads the stored model property itself.
        model = call("get_metadata_details", {"projectName": project, "objectFqns": ["Language.English"],
                                              "full": True})
        assert_ok(model, "S2 readback through metadata details")
        assert_contains(model.text, "| Extended Configuration Object | " + expected_uuid + " |",
                        "the model mapping property is the new base UUID")
    finally:
        try:
            if attempted:
                assert_ok(call("delete_project", {"projectName": project, "deleteContent": True, "confirm": True}),
                          "delete the temporary extension and its XML export")
                if directory is not None:
                    assert not directory.exists(), directory
        finally:
            restore_extension_fixture("mapping round-trip cleanup")
    _fixture_clean("mapping S1/S2 leave both fixtures unchanged")
