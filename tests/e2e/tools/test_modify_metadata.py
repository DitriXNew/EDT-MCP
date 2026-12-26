"""
e2e tests for modify_metadata (kind: write-metadata).

modify_metadata sets properties of a metadata node (object, member, or managed-form root) addressed by a
1C full-name FQN, as properties=[{name, value, language?}]. It folds the former
set_metadata_property and adds VALIDATION: a non-assignable property is rejected WITH
the list of assignable properties; an out-of-range enum value is rejected WITH the
allowed literals; the `name` property is refused (use rename_metadata_object); the data
`type` takes a structured value. A member of a NESTED object (a tabular-section attribute) is
modifiable via in-transaction owner re-navigation. Nothing is written unless EVERY property validates.

JSON-responseType tool (payload in r.structured: {action:'modified', fqn, applied[],
persisted, message}). The assignable-property discovery lives in
get_metadata_details(assignable:true).

reset: kind="write-metadata" -> reset_model() after each test.

Fixture: Catalog.Catalog (attribute "Attribute"), CommonModule.Error/OK/Calc/DrySignal,
HTTPService.ProbeService (the only place a 64-bit property exists), ...
"""

import base64
import os
import re
import time
import uuid
import xml.etree.ElementTree as ET

from harness import (
    clean_call,
    E2ESkip,
    assert_marker_contract,
    assert_no_marker_fields,
    poll_project_error_check,
    project_error_rows,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    assert_no_diff_rel,
    assert_tree_unchanged,
    assert_diff_contains,
    calls_aborted,
    poll_diff_contains,
    tree_snapshot,
    wait_for_project_ready,
    diff,
    poll_disk_contains,
    assert_disk_lacks,
    read_disk,
    read_fixture_file,
    e2e_test,
    _fail,
    PROJECT,
    PROJECT_DIR,
    EXT_OBJECTS_PROJECT,
    EXT_OBJECTS_REL,
    reset_fixture_rel,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
    REPO_ROOT,
    restore_extension_fixture,
    poll_disk_contains_all,
)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_exchange_plan_uuid_property_round_trips_in_an_extension():
    name = "УзлыОбмена958"
    fqn = "ExchangePlan." + name
    mdo = "src/ExchangePlans/%s/%s.mdo" % (name, name)
    try:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}))
        assert_contains(read_disk(mdo), "<name>" + name + "</name>")
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn,
                                                "extensionProjectName": TESTS_PROJECT}))
        before = read_fixture_file(TESTS_PROJECT_REL, mdo)
        identity = ET.fromstring(before).attrib

        for address in (fqn, "ПланОбмена." + name):
            fresh = str(uuid.uuid4())
            result = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": address,
                                              "properties": [{"name": "thisNode", "value": fresh}]})
            assert_ok(result)
            exported = read_fixture_file(TESTS_PROJECT_REL, mdo)
            root = ET.fromstring(exported)
            assert root.attrib.get("thisNode") == fresh, root.attrib
            assert root.attrib["uuid"] == identity["uuid"]
            assert root.attrib["extendedConfigurationObject"] == identity["extendedConfigurationObject"]
            details = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [address],
                                                     "assignable": True})
            assert_ok(details)
            assert_contains(details.text, "| thisNode | UUID | " + fresh + " |")
            assert_not_contains(details.text, "| uuid |")
            assert_not_contains(details.text, "| extendedConfigurationObject |")
            full = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [address], "full": True})
            assert_ok(full)
            assert_contains(full.text, "| uuid | " + identity["uuid"] + " |")
            assert_contains(full.text, "| extendedConfigurationObject | " + identity["extendedConfigurationObject"] + " |")
            for prop, value, hint in (("thisNode", "bad-uuid", "random UUID"),
                                      ("uuid", fresh, "Remove it"),
                                      ("extendedConfigurationObject", fresh, "Remove it")):
                error = assert_error(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": address,
                                     "properties": [{"name": prop, "value": value}]}))
                assert_error_quality(error, names=[prop] + ([value] if prop == "thisNode" else []),
                                     suggests=[hint])
                assert read_fixture_file(TESTS_PROJECT_REL, mdo) == exported
    finally:
        if not calls_aborted():
            restore_extension_fixture("exchange plan UUID update")
            assert_no_diff_rel(TESTS_PROJECT_REL)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_from_base_refreshes_adopted_tabular_attribute_type():
    fqn = "Document.QueryOrder.TabularSection.Items.Attribute.Quantity"
    ru_fqn = "Документ.QueryOrder.ТабличнаяЧасть.Items.Реквизит.Quantity"
    mdo = "src/Documents/QueryOrder/QueryOrder.mdo"
    try:
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn,
                                                "extensionProjectName": TESTS_PROJECT}))
        before = read_fixture_file(TESTS_PROJECT_REL, mdo)
        qualifier = "tabularSections/attributes/extension/typeExtension/numberQualifiers/"
        assert ET.fromstring(before).findtext(qualifier + "precision") == "15"
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                  "properties": [{"name": "type", "value": {"types": [
                      {"kind": "Number", "precision": 18, "scale": 3}]}}]}))
        base = read_disk(mdo)
        assert ET.fromstring(base).findtext("tabularSections/attributes/type/numberQualifiers/scale") == "3"

        args = {"projectName": TESTS_PROJECT, "objectFqns": [fqn], "controlledMismatches": True}
        report = call("get_metadata_details", args)
        assert_ok(report)
        assert_contains(report.text, "| Number(18, 3, Signed) | MISMATCH |")
        refresh = call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": ru_fqn,
                                             "properties": [{"name": "type", "value": "fromBase"}]})
        assert_ok(refresh)
        exported = read_fixture_file(TESTS_PROJECT_REL, mdo)
        root = ET.fromstring(exported)
        assert root.findtext(qualifier + "precision") == "18"
        assert root.findtext(qualifier + "scale") == "3"
        assert root.findtext("tabularSections/attributes/extension/typeExtension/types/state") == "Checked"
        assert root.find("tabularSections/attributes/type") is None
        assert read_disk(mdo) == base, "refresh leaves the base file alone"

        read_back = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [ru_fqn],
                                                  "assignable": True})
        assert_ok(read_back)
        assert_contains(read_back.text, "Number(18, 3, Signed) (Checked)")
        assert_contains(read_back.text, "Base: Number(18, 3, Signed) [MATCH]")
        clear = call("get_metadata_details", args)
        assert_ok(clear)
        assert_contains(clear.text, "**Mismatches:** 0")
        assert_contains(clear.text, "**Unavailable:** 0")

        refused = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                            "properties": [{"name": "type", "value": "fromBase"}]})
        assert_error_quality(assert_error(refused), names=["fromBase"], suggests=["structured type"])
        assert read_disk(mdo) == base
    finally:
        if not calls_aborted():
            restore_extension_fixture("refresh a controlled tabular-section attribute")
            assert_no_diff_rel(TESTS_PROJECT_REL)


@e2e_test(tool="template_content", kind="write-metadata")
def test_template_cells_merge_preserves_parameter_and_supports_replace_and_clear():
    fqn = "Catalog.Catalog.Template.E2ECellMerge624"
    mxlx = "src/Catalogs/Catalog/Templates/E2ECellMerge624/Template.mxlx"
    ns = {"m": "http://v8.1c.ru/8.2/data/spreadsheet"}
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
              "create SpreadsheetDocument template")
    wait_for_project_ready()

    def write(cells):
        result = call("template_content", {"method": "modify", "projectName": PROJECT, "fqn": fqn,
                                          "template": {"cells": cells}})
        assert_ok(result, "write template cells")
        assert result.structured["persisted"] is True, result.structured
        assert result.structured["template"]["cells"] == len(cells), result.structured

    write([{"row": 1, "col": 0, "parameter": "Amount624", "bold": True, "fontSize": 12},
           {"row": 1, "col": 1, "text": "Neighbor624"}])
    poll_disk_contains(mxlx, "<parameter>Amount624</parameter>", ctx="seed parameter reaches disk")
    write([{"row": 1, "col": 0, "wrap": True}])
    poll_disk_contains(mxlx, "<textPlacement>Wrap</textPlacement>", ctx="merged wrap reaches disk")
    root = ET.fromstring(read_disk(mxlx))
    cells = [cell for cell in root.iter("{" + ns["m"] + "}c")
             if cell.findtext("m:parameter", namespaces=ns) == "Amount624"]
    assert len(cells) == 1, "style-only merge must keep the parameter in its cell"
    # Serialized format indices are 1-based; the implicit neutral format 0 is omitted.
    fmt = root.findall("m:format", ns)[int(cells[0].findtext("m:f", namespaces=ns)) - 1]
    assert fmt.findtext("m:fillType", namespaces=ns) == "Parameter", ET.tostring(fmt)
    assert fmt.findtext("m:textPlacement", namespaces=ns) == "Wrap", ET.tostring(fmt)
    font = root.findall("m:font", ns)[int(fmt.findtext("m:font", namespaces=ns))]
    assert font.get("bold") == "true" and font.get("height") == "12", ET.tostring(font)
    assert "Neighbor624" in read_disk(mxlx), "merge must keep neighboring cells"

    # The renderer reads the live BM content; disk checks above pin the actual parameter and style.
    wait_for_project_ready()
    shot = call("get_template_screenshot", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(shot, "merged template renders from the live model")
    blob = shot.raw["result"]["content"][0]["resource"]["blob"]
    assert base64.b64decode(blob)[:8] == b"\x89PNG\r\n\x1a\n", "renderer must return a PNG"

    write([{"row": 1, "col": 0, "wrap": True, "replace": True}])
    doc = read_disk(mxlx)
    assert "<parameter>Amount624</parameter>" not in doc, "replace must drop omitted parameter"
    assert "Neighbor624" in doc, "replace must keep neighboring cells"
    write([{"row": 1, "col": 0, "parameter": "Clear624"}])
    assert "<parameter>Clear624</parameter>" in read_disk(mxlx), "seed the binding before clearing"
    write([{"row": 1, "col": 0, "parameter": ""}])
    assert "<parameter>Clear624</parameter>" not in read_disk(mxlx), "empty parameter must clear binding"


@e2e_test(tool="template_content", kind="write-metadata")
def test_template_cells_invalid_replace_flag_is_atomic():
    result = call("template_content", {
        "method": "modify",
        "projectName": PROJECT, "fqn": "CommonTemplate.PrintForm",
        "template": {"cells": [{"row": 1, "col": 0, "text": "MustNotWrite624"},
                               {"row": 2, "col": 0, "wrap": True, "replace": "yes"}]},
    })
    error = assert_error(result, "replace must be a JSON boolean")
    # The input-schema check refuses it before the writer runs, naming the cell and the legal values.
    assert_error_quality(error, names=["cells[1].replace", "yes"], suggests=["true or false"])
    assert_no_diff("invalid replace flag must reject all cells before mutation")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_report_main_data_composition_schema_accepts_owned_template_member_reference():
    report_name = "E2EMainDcsReference"
    report = "Report." + report_name
    template = report + ".Template.AgentMainSchema"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": report}),
              "create report for main DCS reference")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": template}),
              "create the report-owned template member")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": template,
        "properties": [{"name": "templateType", "value": "DataCompositionSchema"}],
    }), "declare the owned template as a DCS")
    wait_for_project_ready()

    wired = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": report,
        "properties": [{"name": "mainDataCompositionSchema", "value": template}],
    })
    assert_ok(wired, "wire the report main schema to its BasicTemplate member")
    assert "mainDataCompositionSchema" in (wired.structured.get("applied") or [])
    poll_disk_contains("src/Reports/%s/%s.mdo" % (report_name, report_name),
                       "AgentMainSchema",
                       ctx="the report mainDataCompositionSchema reference must reach disk")


# The fixture form every form-member test writes to.
_ITEM_FORM = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
_COMMON_FORM_MDO = "src/CommonForms/Form/Form.mdo"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_parameter_and_attribute_collection_types_refused_atomically():
    form = "Catalog.Catalog.Form.ItemForm"
    for token in ("Parameter", "Attribute"):
        name = "E2ETypeGuard" + token
        fqn = form + "." + token + "." + name
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
                  "create an untyped form member")
        poll_diff_contains("<name>%s</name>" % name, ctx="untyped member reaches disk")
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "valueType", "value": {"types": [{"kind": "String"}]}}],
        }), "control: String is offered by the form type picker")
        wait_for_project_ready()
        member_xml = next(node for node in ET.fromstring(read_disk(_ITEM_FORM)).findall(
            "parameters" if token == "Parameter" else "attributes") if node.findtext("name") == name)
        assert member_xml.findtext("valueType/types") == "String", "the control type must reach disk"
        before = tree_snapshot()
        before_model = _assignable_text(fqn)
        for kind in ("Array", "Structure", "Map", "FixedArray", "FixedStructure", "FixedMap", "Массив"):
            properties = [{"name": "comment", "value": "E2EMustNotBeWritten"}] if token == "Parameter" else []
            properties.append({"name": "valueType", "value": {"types": [
                {"kind": "String"}, {"kind": kind},
            ]}})
            r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": properties})
            err = assert_error(r, "refuse %s on form %s" % (kind, token))
            canonical = "Array" if kind == "Массив" else kind
            assert_error_quality(err, names=[canonical, token],
                                 suggests=["type picker", "without a type", "arbitrary"])
            assert_tree_unchanged(before, "a refused type must change nothing on disk")
            assert _assignable_text(fqn) == before_model, "the whole batch must leave the model unchanged"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_parameter_type_guard_in_extension_project():
    owner = "DataProcessor.E2EParameterTypeGuard"
    form = owner + ".Form.Main"
    parameter = form + ".Parameter.Payload"
    try:
        for fqn in (owner, form, parameter):
            assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": fqn}),
                      "seed extension-owned form parameter")
            wait_for_project_ready()
        path = "src/DataProcessors/E2EParameterTypeGuard/Forms/Main/Form.form"
        poll_disk_contains_all(path, ["<name>Payload</name>"], fixture_rel=TESTS_PROJECT_REL,
                               ctx="extension parameter reaches disk")
        disk_path = os.path.relpath(os.path.join(REPO_ROOT, TESTS_PROJECT_REL, path), PROJECT_DIR)
        before_disk = read_disk(disk_path)
        before = call("get_metadata_details", {
            "projectName": TESTS_PROJECT, "objectFqns": [parameter], "assignable": True,
        })
        assert_ok(before, "read extension parameter before refusal")
        refused = call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": parameter,
            "properties": [{"name": "valueType", "value": {"types": [{"kind": "Array"}]}}],
        })
        err = assert_error(refused, "Array is refused in an extension too")
        assert_error_quality(err, names=["Array", "parameter"], suggests=["without a type", "arbitrary"])
        after = call("get_metadata_details", {
            "projectName": TESTS_PROJECT, "objectFqns": [parameter], "assignable": True,
        })
        assert_ok(after, "read extension parameter after refusal")
        assert before.text == after.text, "extension parameter must remain untyped"
        assert read_disk(disk_path) == before_disk, "refusal must leave the extension form file unchanged"
        valid = call("validate_form_model", {"projectName": TESTS_PROJECT, "fqn": form})
        assert_ok(valid, "validate extension form with arbitrary parameter")
        assert valid.structured.get("valid") is True, valid.structured
        assert_ok(call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": parameter,
            "properties": [{"name": "valueType", "value": {"types": [{"kind": "String"}]}}],
        }), "control: an offered type is accepted in an extension")
        poll_disk_contains_all(path, ["<name>Payload</name>", "<types>String</types>"],
                               fixture_rel=TESTS_PROJECT_REL, ctx="extension parameter type reaches disk")
        typed = call("get_metadata_details", {
            "projectName": TESTS_PROJECT, "objectFqns": [parameter], "assignable": True,
        })
        assert_ok(typed, "read back the extension parameter type")
        assert "String" in typed.text, typed.text
    finally:
        restore_extension_fixture("form parameter type guard in extension")


def _assignable_text(fqn):
    r = call("get_metadata_details",
             {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
    assert_ok(r, "get_metadata_details(assignable) for %s" % fqn)
    return r.text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_external_data_source_cube_members_825():
    eds = "ExternalDataSource.E2E825Modify"
    cube = eds + ".Cube.C"
    table = cube + ".DimensionTable.DT"
    members = [table, table + ".Field.F", cube + ".Dimension.D", cube + ".Resource.R"]
    for fqn in [eds, cube] + members:
        assert wait_for_project_ready(), "indexing before create " + fqn
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    for fqn in members:
        assert wait_for_project_ready(), "indexing before modify " + fqn
        requested = fqn.replace(".DimensionTable.", ".ТаблицаИзмерения.").replace(".Field.", ".Поле.")
        value = "E2E825 changed " + fqn.rsplit(".", 1)[-1]
        changed = call("modify_metadata", {"projectName": PROJECT, "fqn": requested,
                       "properties": [{"name": "comment", "value": value}]})
        assert_ok(changed, requested)
        assert changed.structured.get("persisted") is True, changed.structured
        path = "src/ExternalDataSources/E2E825Modify/Cubes/C/"
        path += "DimensionTables/DT/DT.mdo" if fqn.startswith(table) else "C.mdo"
        assert_contains(read_disk(path), "<comment>" + value + "</comment>", "immediate member export")
        assert_contains(_assignable_text(fqn), value, "the addressed member changed in the model")


def _commands_group_cells(owner_fqn, command):
    """The `Group` cell of `command`'s row in the owner's `### Commands` table, read in the default
    and the `full: true` view (issue #733), as {full: cell}."""
    cells_by_view = {}
    for full in (False, True):
        r = call("get_metadata_details",
                 {"projectName": PROJECT, "objectFqns": [owner_fqn], "full": full})
        assert_ok(r, "get_metadata_details(full=%s) for %s" % (full, owner_fqn))
        in_commands = False
        for line in r.text.splitlines():
            if line.startswith("### "):
                in_commands = line.strip() == "### Commands"
                continue
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if in_commands and len(cells) >= 3 and cells[0] == command:
                cells_by_view[full] = cells[2]
                break
        assert full in cells_by_view, \
            "the Commands table (full=%s) must have a %r row: %r" % (full, command, r.text[:1500])
    return cells_by_view


def _first_enum_with_value(fqn):
    """Parse the assignable table for the first ENUM property and its first allowed value."""
    for line in _assignable_text(fqn).splitlines():
        if "| ENUM |" not in line:
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        # cells: [Property, Kind, Current, Allowed values]
        if len(cells) >= 4 and cells[1] == "ENUM" and cells[3] and cells[3] != "—":
            allowed = [a.strip() for a in cells[3].split(",") if a.strip()]
            if allowed:
                return cells[0], allowed[0]
    return None, None


def _assignable_row(fqn, property_name):
    """The assignable-table row for one property, or None when the property is absent."""
    prefix = "| " + property_name + " |"
    return next((line for line in _assignable_text(fqn).splitlines()
                 if line.strip().startswith(prefix)), None)


def _assert_header_picture_reached_disk(picture_name):
    """Require one Form.form headerPicture element to name the expected picture target."""
    form_root = ET.fromstring(read_disk(_ITEM_FORM))
    header_pictures = [element for element in form_root.iter()
                       if element.tag.rsplit("}", 1)[-1] == "headerPicture"]
    assert header_pictures, "Form.form must contain a headerPicture element after the write"
    serialized_headers = [ET.tostring(element, encoding="unicode")
                          for element in header_pictures]
    assert any(picture_name in element for element in serialized_headers), \
        "a headerPicture element must name %s: %r" % (picture_name, serialized_headers)


def _assert_picture_current_value(fqn, expected):
    """Require the assignable row to expose exactly one feedable canonical picture value."""
    row = _assignable_row(fqn, "headerPicture")
    assert row is not None, "headerPicture must be listed by assignable:true after the write"
    cells = [cell.strip() for cell in row.strip().strip("|").split("|")]
    assert len(cells) >= 3, "headerPicture assignable row is malformed: %r" % row
    assert cells[1] == "PICTURE", "headerPicture must expose the PICTURE value kind: %r" % row
    assert cells[2] == expected, \
        "headerPicture current value must be exactly %s, got: %r" % (expected, row)


def _seed_web_service_parameter(stem):
    """Create a WebService -> Operation -> Parameter chain and return the parameter FQN."""
    service = stem + "Service"
    operation = stem + "Operation"
    parameter = stem + "Parameter"
    service_fqn = "WebService." + service
    operation_fqn = service_fqn + ".Operation." + operation
    parameter_fqn = operation_fqn + ".Parameter." + parameter
    for fqn, label in ((service_fqn, "WebService"),
                       (operation_fqn, "Operation"),
                       (parameter_fqn, "Parameter")):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
                  "seed %s for QName modify: %s" % (label, fqn))
        wait_for_project_ready()
    return parameter_fqn


def _seed_web_service(stem):
    """Create one isolated WebService and return (FQN, on-disk .mdo path)."""
    name = stem + "Service"
    fqn = "WebService." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
              "seed WebService for xdtoPackages: %s" % fqn)
    wait_for_project_ready()
    return fqn, "src/WebServices/%s/%s.mdo" % (name, name)


def _seed_xdto_package(stem):
    """Create one valid isolated configuration XDTOPackage and return its FQN."""
    name = stem + "Package"
    fqn = "XDTOPackage." + name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "targetNamespace": "urn:e2e:%s" % stem,
    }), "seed configuration XDTO package for xdtoPackages: %s" % fqn)
    wait_for_project_ready()
    return fqn


# ──────────────────────────────────────────────────────────────────────────────
# Happy — set scalar/synonym (verified by structured echo + disk)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_comment_persists():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "comment", "value": "E2E modify comment"}],
    })
    assert_ok(r, "set comment on Catalog.Catalog")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert "comment" in (r.structured.get("applied") or []), "comment must be in applied: %r" % (r.structured,)
    poll_diff_contains("E2E modify comment",
                       ctx="the comment must land in Catalog.Catalog.mdo on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_synonym_with_language():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "E2ESynonymMod", "language": "en"}],
    })
    assert_ok(r, "set synonym on Catalog.Catalog")
    assert "synonym" in (r.structured.get("applied") or []), "synonym must be applied: %r" % (r.structured,)
    poll_diff_contains("E2ESynonymMod", ctx="the synonym must land on disk")


# ──────────────────────────────────────────────────────────────────────────────
# ё->е normalization — localized-string / free-text values are normalized at parse
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_normalizes_yo_in_synonym_and_comment_by_default():
    # Default normalizeYo=true: the synonym + comment values are rewritten 'ё'->'е' at the parse step,
    # so they are stored compliant with mdo-ru-name-unallowed-letter.
    syn_yo, syn_ye = "Серёжки", "Сережки"        # synonym with ё / expected
    com_yo, com_ye = "Полётный журнал", "Полетный журнал"  # comment with ё / expected
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [
            # 'en' is the fixture's only declared locale; 'ru' is now rejected (issue #298).
            {"name": "synonym", "value": syn_yo, "language": "en"},
            {"name": "comment", "value": com_yo},
        ],
    })
    assert_ok(r, "set synonym + comment carrying ё on Catalog.Catalog (default normalizeYo)")
    normalized = r.structured.get("normalized") or []
    assert "synonym" in normalized and "comment" in normalized, \
        "the normalization report must list synonym + comment: %r" % (r.structured,)
    poll_diff_contains(syn_ye, ctx="the synonym must be stored in its normalized (е-form) on disk")
    assert_contains(diff(), com_ye, "the comment must be stored in its normalized (е-form) on disk")
    assert_not_contains(diff(), syn_yo, "the ё-form synonym must NOT appear on disk under default normalize")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_preserves_yo_when_normalize_disabled():
    # normalizeYo=false: the comment keeps its 'ё' exactly as supplied.
    com_yo = "Расчёт стоимости"  # contains ё
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "normalizeYo": False,
        "properties": [{"name": "comment", "value": com_yo}],
    })
    assert_ok(r, "set a comment carrying ё with normalizeYo=false")
    assert not (r.structured.get("normalized") or []), \
        "no normalization must be reported when disabled: %r" % (r.structured,)
    poll_diff_contains(com_yo, ctx="the ё-form comment must be stored verbatim when normalizeYo=false")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_enum_on_attribute_discovered_value():
    # Seed an attribute, discover one of its enum properties + an allowed value, then set it.
    attr = "E2EModEnumAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()

    fqn = "Catalog.Catalog.Attribute." + attr
    prop, value = _first_enum_with_value(fqn)
    assert prop is not None, "the attribute must expose an enum property with allowed values"

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": prop, "value": value}],
    })
    assert_ok(r, "set enum %s=%s" % (prop, value))
    assert prop in (r.structured.get("applied") or []), "%s must be applied: %r" % (prop, r.structured)


# ──────────────────────────────────────────────────────────────────────────────
# Discovery view
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="read")
def test_get_metadata_details_assignable_lists_enum_allowed_values():
    text = _assignable_text("Catalog.Catalog.Attribute.Attribute")
    assert_contains(text, "Assignable properties", "assignable mode must render the schema heading")
    assert_contains(text, "Allowed values", "assignable table must have an Allowed values column")
    assert "| ENUM |" in text, "an attribute must list at least one ENUM property: %r" % (text[:400],)


# ──────────────────────────────────────────────────────────────────────────────
# Contained mcore values — Picture (#497), QName and Value list (#450)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_form_field_header_picture_round_trips_symbolic_name():
    fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    value = "StdPicture.Change"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "headerPicture", "value": value}],
    })
    assert_ok(r, "set a standard header picture on a form field")
    assert "headerPicture" in (r.structured.get("applied") or []), \
        "headerPicture must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: modify_metadata submits/drains this form export. The containment element and
    # symbolic target must both be present before another MCP call gets time to mask an early export.
    assert_diff_contains("<headerPicture", ctx="the PictureRef containment must reach Form.form")
    assert_diff_contains("Change", ctx="the standard picture target must reach Form.form")

    row = _assignable_row(fqn, "headerPicture")
    assert row is not None, "headerPicture must be listed by assignable:true after the write"
    assert_contains(row, "PICTURE", "headerPicture must expose the PICTURE value kind")
    assert_contains(row, value, "the current picture must round-trip as StdPicture.Change")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_form_field_extended_header_picture_reaches_disk_and_round_trips_prefix():
    fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    value = "StdExtPicture.CopyToClipboard"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "headerPicture", "value": value}],
    })
    assert_ok(r, "set an extended-standard header picture on a form field")
    assert "headerPicture" in (r.structured.get("applied") or []), \
        "headerPicture must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: CopyToClipboard exists only in the extended set, so finding it inside the
    # headerPicture element proves that the full StdExtPicture provider key reached Form.form.
    _assert_header_picture_reached_disk("CopyToClipboard")

    # Exact equality pins the /Pictures/StdExt/ discriminator; StdPicture.CopyToClipboard is wrong.
    _assert_picture_current_value(fqn, value)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_standard_prefix_cannot_resolve_extended_only_picture_and_changes_nothing():
    bad = "StdPicture.CopyToClipboard"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.Description",
        "properties": [{"name": "headerPicture", "value": bad}],
    })
    e = assert_error(r, "extended-only picture requested through the standard prefix")
    assert_error_quality(e, names=[bad],
                         suggests=["platform version", "StdPicture.<Name>",
                                   "StdExtPicture.<Name>"],
                         ctx="the two platform-picture prefixes are not interchangeable")
    assert_no_diff("a rejected extended picture with the wrong prefix must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_russian_extended_picture_name_round_trips_canonical_english_name():
    fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    russian_value = "StdExtPicture.Копировать"
    canonical_value = "StdExtPicture.CopyToClipboard"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "headerPicture", "value": russian_value}],
    })
    assert_ok(r, "set an extended-standard picture through its Russian provider key")
    assert "headerPicture" in (r.structured.get("applied") or []), \
        "headerPicture must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: the bilingual provider key must serialize the same canonical platform target.
    _assert_header_picture_reached_disk("CopyToClipboard")

    _assert_picture_current_value(fqn, canonical_value)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_form_field_common_picture_persists_reference_and_round_trips():
    picture_name = "E2EHeaderCommonPicture"
    picture_fqn = "CommonPicture." + picture_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": picture_fqn,
    }), "seed a common picture for the form-field reference")
    wait_for_project_ready()

    field_fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": field_fqn,
        "properties": [{"name": "headerPicture", "value": picture_fqn}],
    })
    assert_ok(r, "set a common-picture header on a form field")
    assert "headerPicture" in (r.structured.get("applied") or []), \
        "headerPicture must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: require the exact CommonPicture reference inside headerPicture in Form.form.
    # The same FQN also occurs in Configuration.mdo after create_metadata, so a global diff
    # assertion would not prove that the PictureRef reached the form field.
    poll_disk_contains(_ITEM_FORM, picture_fqn,
                       ctx="the CommonPicture target must reach Form.form")
    form_root = ET.fromstring(read_disk(_ITEM_FORM))
    header_pictures = [element for element in form_root.iter()
                       if element.tag.rsplit("}", 1)[-1] == "headerPicture"]
    assert header_pictures, "Form.form must contain a headerPicture element after the write"
    serialized_headers = [ET.tostring(element, encoding="unicode")
                          for element in header_pictures]
    assert any(picture_fqn in element for element in serialized_headers), \
        "a headerPicture element must name %s: %r" % (picture_fqn, serialized_headers)

    # A same-session read sees the resolved object installed by modify_metadata and misses the
    # persisted-reference proxy shape. The scoped clean is the suite's measured disk re-import
    # mechanism (also used for planted form data below): it restarts only TestConfiguration's
    # project context and rebuilds this form from the Form.form asserted above.
    wait_for_project_ready()
    reloaded = clean_call({"projectName": PROJECT})
    assert_ok(reloaded, "reload the persisted CommonPicture reference from disk")
    wait_for_project_ready()

    row = _assignable_row(field_fqn, "headerPicture")
    assert row is not None, "headerPicture must be listed by assignable:true after the write"
    assert_contains(row, "PICTURE", "headerPicture must expose the PICTURE value kind")
    assert_contains(row, picture_fqn,
                    "the current picture must round-trip as CommonPicture.<Name>")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_malformed_form_field_picture_is_actionable_and_changes_nothing():
    bad = "Change"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.Description",
        "properties": [{"name": "headerPicture", "value": bad}],
    })
    e = assert_error(r, "picture value without a symbolic type prefix")
    assert_error_quality(e, names=[bad],
                         suggests=["StdPicture.<Name>", "StdExtPicture.<Name>",
                                   "CommonPicture.<Name>",
                                   "list_common_pictures"],
                         ctx="a malformed picture names all accepted forms and discovery tool")
    assert_no_diff("a rejected picture value must not change the project")


def _description_pictures(tag):
    """Serialized <tag> picture elements inside the Description field of the saved Form.form."""
    return [ET.tostring(element, encoding="unicode")
            for element in _description_item().iter() if _local(element) == tag]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_clear_request_removes_form_field_picture_and_keeps_the_other_picture():
    # #1211: {clear:true} unsets the PictureRef; the field's other picture and its title stay.
    # The fixture field has no title, so one is seeded: comparing two absent titles would let a
    # clear that also drops the title pass.
    title_text = "Clear keeps this title"
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": _FIELD_FQN,
        "properties": [{"name": "headerPicture", "value": "StdPicture.Change"},
                       {"name": "footerPicture", "value": "StdExtPicture.CopyToClipboard"},
                       {"name": "title", "value": title_text, "language": "en"}],
    }), "seed a header picture, a footer picture and a title on the form field")
    # The seed's own export is covered by the write-export barrier: its bytes are on disk now.
    seeded = read_disk(_ITEM_FORM)
    for needle in ("<headerPicture", "<footerPicture", title_text):
        assert needle in seeded, "the seed must be in Form.form before the clear: %r missing" % needle
    title_before = _description_item().find("{*}title")
    assert title_before is not None, "the seeded title must be serialized on the Description field"
    title_before = ET.tostring(title_before, encoding="unicode")
    assert title_text in title_before, "the serialized title must hold the seeded text: %r" % title_before

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": _FIELD_FQN,
        "properties": [{"name": "headerPicture", "value": {"clear": True}}],
    })
    assert_ok(r, "remove the header picture with {clear:true}")
    assert "headerPicture" in (r.structured.get("applied") or []), \
        "the cleared headerPicture must be reported as applied: %r" % (r.structured,)

    # DISK FIRST, checked once: the clear's export is covered by the write-export barrier, so the
    # containment element must already be gone from Form.form, not merely leave it eventually.
    assert_disk_lacks(_ITEM_FORM, "<headerPicture",
                      ctx="the cleared PictureRef must be removed from Form.form")
    footers = _description_pictures("footerPicture")
    assert len(footers) == 1 and "CopyToClipboard" in footers[0], \
        "the footer picture must stay exactly as seeded: %r" % (footers,)
    title_after = _description_item().find("{*}title")
    title_after = None if title_after is None else ET.tostring(title_after, encoding="unicode")
    assert title_after == title_before, \
        "the field's title must be untouched by the clear: %r -> %r" % (title_before, title_after)

    # MODEL: the cleared property is still assignable, with an empty Current value.
    _assert_picture_current_value(_FIELD_FQN, "")
    footer_row = _assignable_row(_FIELD_FQN, "footerPicture")
    assert footer_row is not None, "footerPicture must stay listed by assignable:true"
    assert_contains(footer_row, "StdExtPicture.CopyToClipboard",
                    "the footer picture must still read back after the header was cleared")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_picture_clear_needs_exactly_clear_true_and_an_empty_value_is_not_a_clear():
    for bad, names, ctx in (
            ("", ["headerPicture", "{clear:true}"], "an empty picture value is not a clear"),
            ({"clear": False}, ["{\"clear\":false}", "{clear:true}"],
             "{clear:false} is a malformed picture value, not a clear"),
    ):
        r = call("modify_metadata", {
            "projectName": PROJECT,
            "fqn": _FIELD_FQN,
            "properties": [{"name": "headerPicture", "value": bad}],
        })
        e = assert_error(r, ctx)
        assert_error_quality(e, names=names, suggests=["StdPicture.<Name>"], ctx=ctx)
    assert_no_diff("a refused picture clear must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# Form item Color / Font (#660) — the EDT designer's grammar, exact on-disk shape
# ──────────────────────────────────────────────────────────────────────────────

_FIELD_FQN = "Catalog.Catalog.Form.ItemForm.Field.Description"
_XSI_TYPE = "{http://www.w3.org/2001/XMLSchema-instance}type"


def _local(element):
    return element.tag.rsplit("}", 1)[-1]


def _description_item():
    """The Description field's <items> element in the fixture Form.form."""
    root = ET.fromstring(read_disk(_ITEM_FORM))
    for item in root:
        if _local(item) == "items" and item.findtext("name") == "Description":
            return item
    _fail("Form.form must still hold the Description field")


def _appearance_shape(holder, tag):
    """(xsi:type, [(child, text), ...]) of the ONE <tag> directly under holder, or None."""
    found = [child for child in holder if _local(child) == tag]
    if not found:
        return None
    assert len(found) == 1, "exactly one <%s> expected, got %d" % (tag, len(found))
    element = found[0]
    return element.get(_XSI_TYPE), [(_local(c), (c.text or "").strip()) for c in element]


def _extinfo_of(item):
    ext = [child for child in item if _local(child) == "extInfo"]
    assert len(ext) == 1, "the Description field must keep exactly one <extInfo>"
    return ext[0]


def _assert_assignable_current(fqn, prop, kind, expected):
    row = _assignable_row(fqn, prop)
    assert row is not None, "%s must be listed by assignable:true" % prop
    cells = [cell.strip() for cell in row.strip().strip("|").split("|")]
    assert cells[1] == kind, "%s must expose the %s kind: %r" % (prop, kind, row)
    assert cells[2] == expected, "%s current value must be exactly %r, got: %r" % (prop, expected, row)


def _assert_allowed_shapes_in_code(fqn, prop, shape):
    """The Allowed cell of a COLOR / FONT row names the `shape` form as inline code, and keeps every
    `<` inside a code span: a Markdown renderer drops a bare <Name> as an HTML tag."""
    row = _assignable_row(fqn, prop)
    assert row is not None, "%s must be listed by assignable:true" % prop
    cells = [cell.strip() for cell in row.strip().strip("|").split("|")]
    allowed = cells[3] if len(cells) >= 4 else ""
    assert "`%s`" % shape in allowed, "%s's Allowed cell must name %s as inline code: %r" % (prop, shape, row)
    in_code = False
    for c in allowed:
        if c == "`":
            in_code = not in_code
        else:
            assert c != "<" or in_code, "%s's Allowed cell has a '<' outside inline code: %r" % (prop, row)
    assert not in_code, "%s's Allowed cell leaves a code span open: %r" % (prop, row)


def _set_field_props(props, ctx):
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": _FIELD_FQN, "properties": props})
    assert_ok(r, ctx)
    applied = r.structured.get("applied") or []
    for p in props:
        assert p["name"] in applied, "%s must be reported as applied: %r" % (p["name"], r.structured)
    return r


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_title_color_takes_a_platform_web_color():
    _set_field_props([{"name": "titleTextColor", "value": {"color": "Web.AliceBlue"}}],
                     "set a platform web color as the field's title color")
    poll_disk_contains(_ITEM_FORM, "<titleTextColor",
                       ctx="the title color must reach Form.form")
    assert _appearance_shape(_description_item(), "titleTextColor") == \
        ("core:ColorRef", [("color", "Web.AliceBlue")]), \
        "the title color must be stored as the designer stores it: %r" % (
            _appearance_shape(_description_item(), "titleTextColor"),)
    _assert_assignable_current(_FIELD_FQN, "titleTextColor", "COLOR", "Web.AliceBlue")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_color_and_font_on_ext_info_take_rgb_and_absolute_font():
    _set_field_props([
        {"name": "textColor", "value": {"color": {"red": 255, "green": 128, "blue": 64}}},
        {"name": "font", "value": {"font": {"faceName": "Arial", "height": 12, "bold": True}}},
    ], "set an RGB text color and an absolute font on the input field's extInfo")
    poll_disk_contains(_ITEM_FORM, "<textColor", ctx="the text color must reach Form.form")
    ext = _extinfo_of(_description_item())
    assert _appearance_shape(ext, "textColor") == \
        ("core:ColorDef", [("red", "255"), ("green", "128"), ("blue", "64")]), \
        "the RGB color must land on the extInfo: %r" % (_appearance_shape(ext, "textColor"),)
    assert _appearance_shape(ext, "font") == \
        ("core:FontDef", [("faceName", "Arial"), ("height", "12.0"), ("bold", "true")]), \
        "the absolute font must land on the extInfo: %r" % (_appearance_shape(ext, "font"),)
    _assert_assignable_current(_FIELD_FQN, "textColor", "COLOR", "RGB(255, 128, 64)")
    _assert_assignable_current(_FIELD_FQN, "font", "FONT", "face='Arial', height=12, bold")
    _assert_allowed_shapes_in_code(_FIELD_FQN, "textColor", "{color:'Style.<Name>'}")
    _assert_allowed_shapes_in_code(_FIELD_FQN, "font", "{font:{style:'<Name>', <overrides>?}}")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_title_font_references_a_platform_style_font_with_one_override():
    _set_field_props([{"name": "titleFont",
                       "value": {"font": {"style": "NormalTextFont", "bold": True}}}],
                     "set a style-font reference with a bold override")
    poll_disk_contains(_ITEM_FORM, "<titleFont", ctx="the title font must reach Form.form")
    # Only the given override is stored; italic/underline/strikeout stay inherited (absent).
    assert _appearance_shape(_description_item(), "titleFont") == \
        ("core:FontRef", [("font", "Style.NormalTextFont"), ("bold", "true")]), \
        "the font reference must be stored as the designer stores it: %r" % (
            _appearance_shape(_description_item(), "titleFont"),)
    _assert_assignable_current(_FIELD_FQN, "titleFont", "FONT", "Style.NormalTextFont (bold)")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_title_color_references_a_configuration_style_item():
    style = "E2EBrandColor"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "StyleItem." + style}),
              "seed a style item")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT, "fqn": "StyleItem." + style,
        "properties": [{"name": "value", "value": {"color": {"red": 12, "green": 34, "blue": 56}}}],
    }), "make the style item a color")
    wait_for_project_ready()

    _set_field_props([{"name": "titleTextColor", "value": {"color": {"style": style}}}],
                     "reference the configuration style item from the field's title color")
    poll_disk_contains(_ITEM_FORM, "Style." + style,
                       ctx="the style-item reference must reach Form.form")
    assert _appearance_shape(_description_item(), "titleTextColor") == \
        ("core:ColorRef", [("color", "Style." + style)]), \
        "the style-item reference must be stored as Style.<Name>: %r" % (
            _appearance_shape(_description_item(), "titleTextColor"),)
    _assert_assignable_current(_FIELD_FQN, "titleTextColor", "COLOR", "Style." + style)

    # Same-session reads see the resolved item; a reload reads the persisted reference instead.
    wait_for_project_ready()
    assert_ok(clean_call({"projectName": PROJECT}),
              "reload the persisted style-item reference from disk")
    wait_for_project_ready()
    _assert_assignable_current(_FIELD_FQN, "titleTextColor", "COLOR", "Style." + style)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_title_font_references_a_configuration_style_font_with_an_override():
    style = "E2EHeaderFont"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "StyleItem." + style}),
              "seed a style item")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT, "fqn": "StyleItem." + style,
        "properties": [{"name": "value",
                        "value": {"font": {"faceName": "Arial", "height": 14, "bold": True}}}],
    }), "make the style item a font")
    wait_for_project_ready()

    _set_field_props([{"name": "titleFont", "value": {"font": {"style": style, "italic": True}}}],
                     "reference the configuration style font with an italic override")
    poll_disk_contains(_ITEM_FORM, "Style." + style,
                       ctx="the style-font reference must reach Form.form")
    expected = ("core:FontRef", [("font", "Style." + style), ("italic", "true")])
    assert _appearance_shape(_description_item(), "titleFont") == expected, \
        "the style-font reference must be stored as Style.<Name> plus the one override: %r" % (
            _appearance_shape(_description_item(), "titleFont"),)
    _assert_assignable_current(_FIELD_FQN, "titleFont", "FONT", "Style." + style + " (italic)")

    # The reference was bound to the item re-fetched in the write transaction: a reload reads it back.
    wait_for_project_ready()
    assert_ok(clean_call({"projectName": PROJECT}),
              "reload the persisted style-font reference from disk")
    wait_for_project_ready()
    assert _appearance_shape(_description_item(), "titleFont") == expected, \
        "the reloaded Form.form must keep the style-font reference: %r" % (
            _appearance_shape(_description_item(), "titleFont"),)
    _assert_assignable_current(_FIELD_FQN, "titleFont", "FONT", "Style." + style + " (italic)")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_auto_color_clears_the_stored_value():
    _set_field_props([{"name": "titleTextColor", "value": {"color": "Web.AliceBlue"}}],
                     "seed a title color")
    poll_disk_contains(_ITEM_FORM, "<titleTextColor", ctx="the seeded title color must reach disk")
    _set_field_props([{"name": "titleTextColor", "value": {"color": "auto"}}],
                     "reset the title color to automatic")
    deadline = time.time() + 10
    while time.time() < deadline and _appearance_shape(_description_item(), "titleTextColor"):
        time.sleep(0.5)
    assert _appearance_shape(_description_item(), "titleTextColor") is None, \
        "'auto' must remove the stored title color from Form.form"
    _assert_assignable_current(_FIELD_FQN, "titleTextColor", "COLOR", "")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_unknown_platform_color_is_refused_with_valid_names_and_changes_nothing():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": _FIELD_FQN,
        "properties": [{"name": "titleTextColor", "value": {"color": "Web.NoSuchColorE2E"}}],
    })
    e = assert_error(r, "an unknown platform web color")
    assert_error_quality(e, names=["titleTextColor", "NoSuchColorE2E"],
                         suggests=["Valid names", "Web.AliceBlue"],
                         ctx="an unknown color names the value and lists the platform's names")
    assert_no_diff("a refused color must not change the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_field_unknown_font_member_is_refused_and_changes_nothing():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": _FIELD_FQN,
        "properties": [{"name": "titleFont", "value": {"font": {"style": "NormalTextFont",
                                                                 "weight": 700}}}],
    })
    e = assert_error(r, "an unknown font member")
    assert_error_quality(e, names=["titleFont", "weight"], suggests=["faceName", "{font:"],
                         ctx="an unknown font member is named with the accepted shapes")
    assert_no_diff("a refused font must not change the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_web_service_parameter_qname_round_trips_compact_form():
    fqn = _seed_web_service_parameter("E2EQNameHappy")
    value = "{http://www.w3.org/2001/XMLSchema}string"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "xdtoValueType", "value": value}],
    })
    assert_ok(r, "set xdtoValueType on a web-service operation parameter")
    assert "xdtoValueType" in (r.structured.get("applied") or []), \
        "xdtoValueType must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: prove the nested QName, not merely the already-created Parameter name.
    assert_diff_contains("<xdtoValueType", ctx="the QName containment must reach the WebService .mdo")
    assert_diff_contains("http://www.w3.org/2001/XMLSchema",
                         ctx="the QName namespace must reach the WebService .mdo")
    assert_diff_contains("<name>string</name>",
                         ctx="the QName local name must reach the WebService .mdo")

    row = _assignable_row(fqn, "xdtoValueType")
    assert row is not None, "xdtoValueType must be listed by assignable:true after the write"
    assert_contains(row, "QNAME", "xdtoValueType must expose the QNAME value kind")
    assert_contains(row, value, "the current QName must round-trip in compact form")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_bad_compact_web_service_parameter_qname_is_actionable_and_atomic():
    fqn = _seed_web_service_parameter("E2EQNameBad")
    before = tree_snapshot()
    bad = "{http://www.w3.org/2001/XMLSchema}"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "xdtoValueType", "value": bad}],
    })
    e = assert_error(r, "compact QName with no local name")
    assert_error_quality(e, names=[bad],
                         suggests=["{nsUri}name", "nsUri", "name"],
                         ctx="a bad compact QName shows both required sides and accepted grammar")
    assert_tree_unchanged(before, "a rejected QName must not change the seeded WebService tree")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_web_service_xdto_packages_mixes_reference_and_namespace_on_disk():
    package_fqn = _seed_xdto_package("E2EXdtoPackagesHappy")
    service_fqn, service_path = _seed_web_service("E2EXdtoPackagesHappy")
    namespace = "http://v8.1c.ru/8.1/data/core"
    expected = [package_fqn, namespace]

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": service_fqn,
        "properties": [{"name": "xdtoPackages", "value": expected}],
    })
    assert_ok(r, "replace WebService.xdtoPackages with a mixed two-entry list")
    assert "xdtoPackages" in (r.structured.get("applied") or []), \
        "xdtoPackages must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: inspect only the service's own list, preserving order and checking each concrete
    # mcore Value subtype. The package FQN also exists in Configuration.mdo, so a global diff match
    # would not prove that the ReferenceValue reached WebService.xdtoPackages.
    root = ET.fromstring(read_disk(service_path))
    entries = [element for element in root.iter()
               if element.tag.rsplit("}", 1)[-1] == "xdtoPackages"]
    stored = []
    for entry in entries:
        value_type = next((value for key, value in entry.attrib.items()
                           if key.rsplit("}", 1)[-1] == "type"), None)
        value_node = next((child for child in entry
                           if child.tag.rsplit("}", 1)[-1] == "value"), None)
        stored.append((value_type, value_node.text if value_node is not None else None))
    assert stored == [
        ("core:ReferenceValue", package_fqn),
        ("core:StringValue", namespace),
    ], "WebService .mdo must preserve both concrete Value kinds and order: %r" % (stored,)

    row = _assignable_row(service_fqn, "xdtoPackages")
    assert row is not None, "xdtoPackages must be listed by assignable:true after the write"
    assert_contains(row, "MCORE_VALUE_LIST",
                    "xdtoPackages must expose the mcore Value-list kind")
    assert_contains(row, package_fqn,
                    "the configuration package must round-trip in the current array")
    assert_contains(row, namespace,
                    "the platform namespace must round-trip in the current array")
    assert row.index(package_fqn) < row.index(namespace), \
        "the current array must preserve caller order: %s" % row


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_common_form_use_purposes_array_and_scalar_replace_the_whole_list():
    fqn = "CommonForm.Form"
    array_value = ["MobileDevice"]

    array_result = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "usePurposes", "value": array_value}],
    })
    assert_ok(array_result, "replace CommonForm.usePurposes from a JSON array")
    assert "usePurposes" in (array_result.structured.get("applied") or []), \
        "the many-enum property must be reported as applied: %r" % (array_result.structured,)

    # DISK FIRST: the fixture starts with both literals, so seeing exactly one proves replacement.
    root = ET.fromstring(read_disk(_COMMON_FORM_MDO))
    stored = [element.text for element in root.iter()
              if element.tag.rsplit("}", 1)[-1] == "usePurposes"]
    assert stored == array_value, \
        "the array form must replace the persisted usePurposes list: %r" % (stored,)

    row = _assignable_row(fqn, "usePurposes")
    assert row is not None, "usePurposes must be listed by assignable:true after the array write"
    assert_contains(row, "MANY_ENUM", "usePurposes must expose the many-enum value kind")
    assert_contains(row, '["MobileDevice"]',
                    "get_metadata_details must read back the array replacement")
    assert_contains(row, "PersonalComputer, MobileDevice",
                    "get_metadata_details must list every allowed enum literal")

    scalar_value = "PersonalComputer"
    scalar_result = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "usePurposes", "value": scalar_value}],
    })
    # Before #510 this exact scalar call leaked a raw ClassCastException from EMF.
    assert_ok(scalar_result, "replace CommonForm.usePurposes from the scalar shorthand")
    assert_not_contains(scalar_result.text, "ClassCastException",
                        "the former raw EMF failure must not reach the caller")
    assert "usePurposes" in (scalar_result.structured.get("applied") or []), \
        "the scalar shorthand must be reported as applied: %r" % (scalar_result.structured,)

    root = ET.fromstring(read_disk(_COMMON_FORM_MDO))
    stored = [element.text for element in root.iter()
              if element.tag.rsplit("}", 1)[-1] == "usePurposes"]
    assert stored == [scalar_value], \
        "the scalar shorthand must replace, not append to, the persisted list: %r" % (stored,)

    row = _assignable_row(fqn, "usePurposes")
    assert row is not None, "usePurposes must be listed by assignable:true after the scalar write"
    assert_contains(row, '["PersonalComputer"]',
                    "get_metadata_details must show only the scalar replacement")
    assert_not_contains(row, '["MobileDevice"]',
                        "the earlier value must not survive as an appended entry")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_common_form_root_fallback_unknown_property_names_both_surfaces():
    bad = "usePurpose"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "properties": [{"name": bad, "value": "MobileDevice"}],
    })
    e = assert_error(r, "property absent from both common-form surfaces")
    assert_error_quality(e, names=[bad],
                         suggests=["not assignable", "Assignable properties", "autoTitle",
                                   "common form's own metadata properties",
                                   "get_metadata_details", "same FQN"],
                         ctx="the fallback refusal must identify both assignable surfaces")
    assert_no_diff("a property rejected by both common-form surfaces must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_bad_web_service_xdto_package_entry_is_actionable_and_atomic():
    service_fqn, _ = _seed_web_service("E2EXdtoPackagesBad")
    before = tree_snapshot()
    bad = "XDTOPackege.Nope"

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": service_fqn,
        "properties": [{"name": "xdtoPackages", "value": [bad]}],
    })
    e = assert_error(r, "misspelled XDTO-package type token")
    assert_error_quality(e, names=[bad],
                         suggests=["XDTOPackage.<Name>", "http://", "urn:"],
                         ctx="a bad entry names both configuration and platform package forms")
    assert_tree_unchanged(before,
                          "a rejected xdtoPackages replacement must leave the seeded tree unchanged")


# ──────────────────────────────────────────────────────────────────────────────
# Validation matrix (the requirement) — every reject is actionable + changes nothing
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_unknown_property_lists_assignable():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "noSuchProperty_e2e", "value": "x"}],
    })
    e = assert_error(r, "unknown property")
    assert_error_quality(e, names=["noSuchProperty_e2e"],
                         suggests=["not assignable", "Assignable properties", "assignable:true"])
    assert_no_diff("a rejected modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_name_property_points_to_rename():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "name", "value": "Renamed_e2e"}],
    })
    e = assert_error(r, "name property refused")
    assert_error_quality(e, suggests=["rename_metadata_object"],
                         ctx="renaming via 'name' must point at rename_metadata_object")
    assert_no_diff("a refused rename must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_bad_enum_value_lists_allowed():
    # Discover a real enum property, then send a bogus value -> error must list the allowed values.
    attr = "E2EBadEnumAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    fqn = "Catalog.Catalog.Attribute." + attr
    prop, value = _first_enum_with_value(fqn)
    assert prop is not None, "precondition: an enum property exists"

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": prop, "value": "NotAValidLiteral_zzz"}],
    })
    e = assert_error(r, "bad enum value")
    # the error names the bad value AND lists the allowed literals (the discovered one included)
    assert_error_quality(e, names=["NotAValidLiteral_zzz"], suggests=["Allowed", value])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_structured_type_number_on_attribute():
    attr = "E2ETypeNumAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Number", "precision": 10, "scale": 2}]}}],
    })
    assert_ok(r, "set type Number(10,2)")
    assert "type" in (r.structured.get("applied") or []), "type must be applied: %r" % (r.structured,)
    # the new Number qualifier lands in the owner .mdo (precision element appears in the diff)
    poll_diff_contains("precision", ctx="the new Number(10,2) type must land in the owner .mdo")


def _seed_attr_and_set_type(attr, type_value):
    """Seed an attribute on Catalog.Catalog, then set its `type` to the structured value."""
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute " + attr)
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": type_value}],
    })
    assert_ok(r, "set type on " + attr)
    assert "type" in (r.structured.get("applied") or []), "type must be applied: %r" % (r.structured,)
    return r


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_string_type_with_length():
    # String type with a length qualifier (the user-named "set string length" case).
    _seed_attr_and_set_type("E2ETypeStrAttr", {"types": [{"kind": "String", "length": 137}]})
    poll_diff_contains("137", ctx="the String length qualifier must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_boolean_type():
    _seed_attr_and_set_type("E2ETypeBoolAttr", {"types": [{"kind": "Boolean"}]})
    poll_diff_contains("Boolean", ctx="the Boolean type must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_date_type_with_fractions():
    # Use Time (a NON-default fraction): DateTime is the platform default and EDT omits it from the
    # serialized <dateQualifiers/>, so Time is what reliably proves the fraction landed.
    _seed_attr_and_set_type("E2ETypeDateAttr", {"types": [{"kind": "Date", "fractions": "Time"}]})
    poll_diff_contains("<dateFractions>Time</dateFractions>",
                       ctx="the Date Time fractions must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_composite_type():
    # A composite (mixed) type: the list may carry several kinds at once.
    _seed_attr_and_set_type("E2ETypeCompAttr",
                            {"types": [{"kind": "Number", "precision": 8}, {"kind": "Boolean"}]})
    poll_diff_contains("Boolean", ctx="a composite type's Boolean member must land in the owner .mdo")
    poll_diff_contains("precision", ctx="a composite type's Number member must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_typed_ref_shorthand():
    # The '<Type>Ref' shorthand (CatalogRef + Name) is an alternative to {kind:'Ref', ref:'Type.Name'}.
    _seed_attr_and_set_type("E2ETypeRefShAttr", {"types": [{"kind": "CatalogRef", "ref": "Catalog"}]})
    poll_diff_contains("CatalogRef.Catalog",
                       ctx="the CatalogRef shorthand must resolve to the catalog ref on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_session_parameter_accepts_fixed_collections():
    # #646: a session parameter holds FixedArray / FixedStructure / FixedMap; the stored-feature
    # refusal used to reject them. The Russian spelling must resolve to the same platform type.
    name = "E2EFixedCollectionParam"
    fqn = "SessionParameter." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
              "seed the SessionParameter")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "type", "value": {"types": [
            {"kind": "FixedArray"},
            {"kind": "Фиксированное"
                     "Соответствие"},
        ]}}],
    })
    assert_ok(r, "set a session parameter's type to FixedArray + FixedMap")
    assert "type" in (r.structured.get("applied") or []), \
        "type must be reported as applied: %r" % (r.structured,)
    path = "src/SessionParameters/%s/%s.mdo" % (name, name)
    poll_disk_contains(path, "<types>FixedArray</types>",
                       ctx="FixedArray must land in the session parameter .mdo")
    poll_disk_contains(path, "<types>FixedMap</types>",
                       ctx="the Russian FixedMap spelling must serialize as FixedMap")
    row = _assignable_row(fqn, "type")
    assert row is not None, "the session parameter type must be readable through assignable:true"
    assert_contains(row, "FixedArray", "MODEL read-back must expose the FixedArray type")

    # A mutable Array stays refused, in words that do not call a session parameter a stored feature.
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Array"}]}}],
    })
    e = assert_error(r, "a mutable Array on a session parameter")
    assert_error_quality(e, names=["Array", "session parameter"], suggests=["FixedArray"],
                         ctx="session parameter Array refusal")
    assert_not_contains(e, "stored metadata feature", "a session parameter is not a stored feature")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_event_subscription_source_accepts_concrete_document_object():
    document_name = "E2EProducedSourceDocument"
    subscription_name = "E2EProducedSourceSubscription"
    subscription_fqn = "EventSubscription." + subscription_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Document." + document_name,
    }), "seed the Document whose produced Object type will be assigned")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": subscription_fqn,
    }), "seed the EventSubscription")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": subscription_fqn,
        "properties": [{
            "name": "source",
            "value": {"types": [{"kind": "DocumentObject", "ref": document_name}]},
        }],
    })
    assert_ok(r, "set EventSubscription.source to a concrete DocumentObject")
    assert "source" in (r.structured.get("applied") or []), \
        "source must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: compare the isolated <source>/<types> element by exact value. A substring check
    # would accept a malformed token with an extra prefix/suffix, which is the regression this case
    # must catch.
    relative_path = "src/EventSubscriptions/%s/%s.mdo" % (
        subscription_name, subscription_name)
    root = ET.fromstring(read_disk(relative_path))
    source_elements = [element for element in root.iter()
                       if element.tag.rsplit("}", 1)[-1] == "source"]
    assert len(source_elements) == 1, \
        "the EventSubscription .mdo must contain exactly one <source>: %r" % source_elements
    type_elements = [element for element in source_elements[0].iter()
                     if element.tag.rsplit("}", 1)[-1] == "types"]
    assert len(type_elements) == 1, \
        "EventSubscription.source must contain exactly one <types>: %r" % type_elements
    type_element = type_elements[0]
    assert not type_element.attrib and len(type_element) == 0, \
        "EventSubscription.source <types> must be a plain text element: %s" % \
        ET.tostring(type_element, encoding="unicode")
    expected_element = "<types>DocumentObject.%s</types>" % document_name
    serialized_element = "<types>%s</types>" % (type_element.text or "")
    assert serialized_element == expected_element, \
        "EventSubscription.source must serialize exactly as %s, got %s" % (
            expected_element, serialized_element)

    row = _assignable_row(subscription_fqn, "source")
    assert row is not None, "EventSubscription.source must remain readable through assignable:true"
    assert_contains(row, "DocumentObject." + document_name,
                    "MODEL read-back must expose the concrete produced type")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_event_subscription_source_accepts_abstract_nested_produced_type():
    subscription_name = "E2ENestedProducedSourceSubscription"
    subscription_fqn = "EventSubscription." + subscription_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": subscription_fqn,
    }), "seed the EventSubscription")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": subscription_fqn,
        "properties": [{
            "name": "source",
            "value": {"types": [
                {"kind": "InformationRegisterRecordSet"},
                {"kind": "RecalculationRecordSet"},
            ]},
        }],
    })
    assert_ok(r, "set EventSubscription.source to top-level and nested abstract RecordSets")
    assert "source" in (r.structured.get("applied") or []), \
        "source must be reported as applied: %r" % (r.structured,)

    relative_path = "src/EventSubscriptions/%s/%s.mdo" % (
        subscription_name, subscription_name)
    root = ET.fromstring(read_disk(relative_path))
    source_elements = [element for element in root.iter()
                       if element.tag.rsplit("}", 1)[-1] == "source"]
    assert len(source_elements) == 1, \
        "the EventSubscription .mdo must contain exactly one <source>: %r" % source_elements
    type_elements = [element for element in source_elements[0].iter()
                     if element.tag.rsplit("}", 1)[-1] == "types"]
    assert len(type_elements) == 2, \
        "EventSubscription.source must contain exactly two <types>: %r" % type_elements
    expected_types = {"InformationRegisterRecordSet", "RecalculationRecordSet"}
    actual_types = {element.text or "" for element in type_elements}
    assert actual_types == expected_types, \
        "EventSubscription.source types must be %r, got %r" % (expected_types, actual_types)

    row = _assignable_row(subscription_fqn, "source")
    assert row is not None, "EventSubscription.source must remain readable through assignable:true"
    assert_contains(row, "InformationRegisterRecordSet",
                    "MODEL read-back must expose the top-level abstract produced type")
    assert_contains(row, "RecalculationRecordSet",
                    "MODEL read-back must expose the nested abstract produced type")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_persisted_catalog_attribute_refuses_concrete_document_object():
    document_name = "E2EProducedStoredDocument"
    attribute_name = "E2EProducedStoredAttribute"
    attribute_fqn = "Catalog.Catalog.Attribute." + attribute_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Document." + document_name,
    }), "seed the Document whose runtime Object type will be refused")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": attribute_fqn,
    }), "seed the persisted Catalog attribute")
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": attribute_fqn,
        "properties": [{
            "name": "type",
            "value": {"types": [{"kind": "DocumentObject", "ref": document_name}]},
        }],
    })
    e = assert_error(r, "a runtime DocumentObject on a persisted Catalog attribute")
    assert_error_quality(e, names=["DocumentObject"],
                         suggests=["runtime object type", "event subscription", "source", "Ref"],
                         ctx="the refusal must name the legal runtime and persisted alternatives")
    assert_tree_unchanged(before, "a rejected produced type must not touch the persisted attribute")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_valuestorage_type():
    # ValueStorage - a platform simple type with no qualifiers.
    _seed_attr_and_set_type("E2ETypeVSAttr", {"types": [{"kind": "ValueStorage"}]})
    poll_diff_contains("<types>ValueStorage</types>",
                       ctx="the ValueStorage type must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_uuid_type():
    # UUID - a platform simple type with no qualifiers. The candidate list (UUID / UniqueIdentifier)
    # tolerates a platform-version rename of the same type; UUID is the expected on-disk .mdo name.
    _seed_attr_and_set_type("E2ETypeUuidAttr", {"types": [{"kind": "UUID"}]})
    poll_diff_contains("<types>UUID</types>",
                       ctx="the UUID type must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_characteristic_value_type_on_tabular_section_attribute_bilingual():
    names = ("E2EExpenseItems811", "СтатьиРасходов811")
    for name in names:
        assert_ok(call("create_metadata", {
            "projectName": PROJECT, "fqn": "ChartOfCharacteristicTypes." + name,
        }), "seed characteristic chart " + name)
    section = "Catalog.Catalog.TabularSection.E2ECharacteristics811"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": section}),
              "seed the tabular section")
    wait_for_project_ready()
    cases = (
        {"kind": "Characteristic", "ref": names[0]},
        {"kind": "Characteristic." + names[1]},
        {"kind": "Характеристика", "ref": names[1]},
        {"kind": "Характеристика." + names[0]},
    )
    for index, item in enumerate(cases):
        attr = "Value%d" % index
        fqn = section + ".Attribute." + attr
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
                  "seed the tabular-section attribute")
        wait_for_project_ready()
        r = call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "type", "value": {"types": [item]}}],
        })
        assert_ok(r, "set characteristic VALUE type: %r" % item)
        assert "type" in (r.structured.get("applied") or [])
        expected = "Characteristic." + (item["ref"] if "ref" in item else item["kind"].split(".", 1)[1])
        # DISK FIRST: inspect this attribute inside its own section, before any further MCP call.
        root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
        sections = [el for el in root if el.tag.rsplit("}", 1)[-1] == "tabularSections"
                    and any(c.tag.rsplit("}", 1)[-1] == "name" and c.text == "E2ECharacteristics811"
                            for c in el)]
        assert len(sections) == 1
        attrs = [el for el in sections[0] if el.tag.rsplit("}", 1)[-1] == "attributes"
                 and any(c.tag.rsplit("}", 1)[-1] == "name" and c.text == attr for c in el)]
        assert len(attrs) == 1
        stored = [el.text for el in attrs[0].iter() if el.tag.rsplit("}", 1)[-1] == "types"]
        assert stored == [expected], "must store the characteristic TypeSet, got %r" % stored
        _assert_assignable_current(fqn, "type", "TYPE_DESCRIPTION", expected)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_unknown_characteristic_name_is_actionable_and_changes_nothing():
    fqn = "Catalog.Catalog.Attribute.Attribute"
    for item in ({"kind": "Characteristic", "ref": "MissingChart811"},
                 {"kind": "Характеристика.НетТакогоПВХ811"}):
        r = call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "type", "value": {"types": [item]}}],
        })
        error = assert_error(r, "unknown characteristic chart")
        name = item.get("ref") or item["kind"].split(".", 1)[1]
        assert_error_quality(error, names=[name], suggests=["ChartOfCharacteristicTypes", "get_metadata_objects"])
        assert_no_diff()


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_stored_attribute_type_to_defined_type_reaches_disk_and_model():
    defined_name = "E2EMoneyAmount"
    defined_fqn = "DefinedType." + defined_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": defined_fqn,
    }), "seed the reusable DefinedType")
    wait_for_project_ready()

    attr_name = "E2EDefinedTypeAttr"
    attr_fqn = "Catalog.Catalog.Attribute." + attr_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": attr_fqn,
    }), "seed the stored attribute that will use the DefinedType")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": attr_fqn,
        "properties": [{
            "name": "type",
            "value": {"types": [{"kind": "DefinedType", "ref": defined_name}]},
        }],
    })
    assert_ok(r, "set a stored attribute type to a DefinedType")
    assert "type" in (r.structured.get("applied") or []), \
        "the DefinedType must be reported as applied: %r" % (r.structured,)

    # DISK FIRST: inspect the new attribute's own type block, not the DefinedType collection entry
    # that create_metadata already wrote to Configuration.mdo.
    catalog_root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
    attribute_blocks = []
    for element in catalog_root:
        if element.tag.rsplit("}", 1)[-1] != "attributes":
            continue
        names = [child.text for child in element
                 if child.tag.rsplit("}", 1)[-1] == "name"]
        if names == [attr_name]:
            attribute_blocks.append(element)
    assert len(attribute_blocks) == 1, \
        "Catalog.mdo must contain exactly one attribute named %s" % attr_name
    stored_types = [element.text for element in attribute_blocks[0].iter()
                    if element.tag.rsplit("}", 1)[-1] == "types"]
    assert stored_types == [defined_fqn], \
        "the attribute type must store the DefinedType TypeSet: %r" % stored_types

    row = _assignable_row(attr_fqn, "type")
    assert row is not None, "the attribute type must remain readable through assignable:true"
    assert_contains(row, defined_fqn,
                    "the current type must round-trip as the feedable DefinedType FQN")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_unknown_defined_type_name_is_actionable_and_changes_nothing():
    attr_name = "E2EUnknownDefinedTypeAttr"
    attr_fqn = "Catalog.Catalog.Attribute." + attr_name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": attr_fqn,
    }), "seed the attribute for an unknown DefinedType refusal")
    wait_for_project_ready()
    before = tree_snapshot()

    bad_name = "NoSuchDefinedTypeE2E"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": attr_fqn,
        "properties": [{
            "name": "type",
            "value": {"types": [{"kind": "DefinedType", "ref": bad_name}]},
        }],
    })
    e = assert_error(r, "unknown DefinedType name")
    assert_error_quality(e, names=[bad_name], suggests=["DefinedType", "check", "exists"],
                         ctx="an unknown DefinedType must name the target and explain the fix")
    assert_tree_unchanged(before,
                          "a rejected DefinedType assignment must not change the seeded tree")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_type_unknown_kind_lists_valuestorage_uuid_and_defined_type():
    # An unrecognized kind is a clean error that names ValueStorage/UUID and the reusable
    # DefinedType grammar among the accepted forms.
    attr = "E2ETypeUnknownKindAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "NotAKind_zzz"}]}}],
    })
    e = assert_error(r, "unknown type kind")
    assert_error_quality(e, names=["NotAKind_zzz"],
                         suggests=["ValueStorage", "UUID", "DefinedType"],
                         ctx="the unknown-kind error must list the supported reusable type forms")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_type_on_nested_tabular_section_attribute():
    # A member of a NESTED object (a tabular-section attribute, depth-6) is modifiable: the tool
    # re-fetches the TOP object and re-navigates to the leaf's owner inside the write transaction.
    ts, attr = "E2EModTab", "E2EModNestedAttr"
    c1 = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.TabularSection." + ts})
    assert_ok(c1, "seed tabular section")
    wait_for_project_ready()
    c2 = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.TabularSection.%s.Attribute.%s" % (ts, attr),
    })
    assert_ok(c2, "seed nested attribute")
    wait_for_project_ready()

    fqn = "Catalog.Catalog.TabularSection.%s.Attribute.%s" % (ts, attr)
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Number", "precision": 8, "scale": 0}]}}],
    })
    assert_ok(r, "set type on the NESTED tabular-section attribute")
    assert "type" in (r.structured.get("applied") or []), "type must be applied: %r" % (r.structured,)
    poll_diff_contains("precision",
                       ctx="the nested attribute's Number type must land in the owner Catalog.Catalog.mdo")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — object reference properties (single + many), set by FQN
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_many_reference_subsystem_content():
    # A Subsystem's `content` is a LIST reference to metadata objects: set it to [Catalog.Catalog]
    # by FQN. The whole list is replaced; the referenced FQN lands in the subsystem .mdo.
    sub = "E2ERefSubsystem"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Subsystem." + sub})
    assert_ok(cr, "seed subsystem")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Subsystem." + sub,
        "properties": [{"name": "content", "value": ["Catalog.Catalog"]}],
    })
    assert_ok(r, "set the subsystem content list")
    assert "content" in (r.structured.get("applied") or []), "content must be applied: %r" % (r.structured,)
    poll_diff_contains("Catalog.Catalog",
                       ctx="the referenced object FQN must land in the subsystem .mdo content")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_single_reference_accounting_register_chart_of_accounts():
    # An AccountingRegister.chartOfAccounts is a SINGLE reference to a ChartOfAccounts: set it by FQN.
    coa = "E2ERefCoA"
    reg = "E2ERefAcctReg"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "ChartOfAccounts." + coa}), "seed CoA")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "AccountingRegister." + reg}), "seed register")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "AccountingRegister." + reg,
        "properties": [{"name": "chartOfAccounts", "value": "ChartOfAccounts." + coa}],
    })
    assert_ok(r, "set the chartOfAccounts single reference")
    assert "chartOfAccounts" in (r.structured.get("applied") or []), \
        "chartOfAccounts must be applied: %r" % (r.structured,)
    poll_diff_contains(coa, ctx="the referenced chart of accounts must land in the register .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")  # seeds a Subsystem -> needs the model reset
def test_assignable_lists_reference_property_with_target_type():
    # The Subsystem's `content` reference must appear in the assignable schema as a (MANY_)REFERENCE
    # with its allowed target type, so a client can discover it.
    sub = "E2ERefSubsystem2"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Subsystem." + sub}), "seed subsystem")
    wait_for_project_ready()
    text = _assignable_text("Subsystem." + sub)
    assert_contains(text, "content", "the content reference must be listed as assignable")
    assert_contains(text, "REFERENCE", "a reference property must report its REFERENCE kind")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_reference_to_nonexistent_target_is_error():
    sub = "E2ERefSubsystem3"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Subsystem." + sub}), "seed subsystem")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Subsystem." + sub,
        "properties": [{"name": "content", "value": ["Catalog.NoSuchObjectHere"]}],
    })
    e = assert_error(r, "reference to a nonexistent target")
    assert_error_quality(e, names=["Catalog.NoSuchObjectHere"],
                         ctx="a missing reference target is a clean, actionable error")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_ref_type_to_catalog():
    attr = "E2ERefTypeAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Ref", "ref": "Catalog.Catalog"}]}}],
    })
    assert_ok(r, "set a CatalogRef type")
    assert "type" in (r.structured.get("applied") or []), "type must be applied: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_ref_type_to_non_ref_object_is_clean_error():
    # A reference to an object with NO ref type (a CommonModule) must be a CLEAN error, not a crash
    # (the underlying getRefType throws AssertionError for such kinds; the tool must convert it).
    attr = "E2EBadRefAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Ref", "ref": "CommonModule.OK"}]}}],
    })
    e = assert_error(r, "ref to a non-ref object")
    assert_error_quality(e, suggests=["not a reference type"],
                         ctx="a ref to a non-ref-producing object is a clean error, not a crash")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_type_malformed_spec_is_error():
    attr = "E2ETypeBadAttr"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        # a bare string, not the structured {types:[{kind:...}]} shape -> rejected with the shape
        "properties": [{"name": "type", "value": "String"}],
    })
    e = assert_error(r, "malformed type spec")
    assert_error_quality(e, suggests=["types", "kind"],
                         ctx="a non-structured type value is rejected with the expected shape")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — FORM MODEL ROOT (the form:Form object serialized in Form.form)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_root_auto_title_persists_and_reads_back():
    fqn = "Catalog.Catalog.Form.ItemForm"
    root_title = "E2E managed form root"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [
            {"name": "autoTitle", "value": False},
            {"name": "title", "value": root_title, "language": "en"},
        ],
    })
    assert_ok(r, "set autoTitle on the managed-form model root")
    assert r.structured.get("action") == "modified", \
        "the root write must use the ordinary modified result shape: %r" % (r.structured,)
    assert r.structured.get("fqn") == fqn, \
        "the root write must echo its normalized FQN: %r" % (r.structured,)
    assert "autoTitle" in (r.structured.get("applied") or []), \
        "autoTitle must be reported as applied: %r" % (r.structured,)
    assert "title" in (r.structured.get("applied") or []), \
        "the localized root title must be reported as applied: %r" % (r.structured,)
    assert r.structured.get("language") == "en", \
        "the root title must report the language CODE used: %r" % (r.structured,)
    assert r.structured.get("localesMissing") == [], \
        "the fixture's only in-use locale was filled by this root-title write: %r" % (r.structured,)

    # DISK FIRST: modify_metadata submits and drains this exact Form.form export. Turning autoTitle
    # OFF is visible as the REMOVAL of the fixture's <autoTitle>true</autoTitle>, not as an added
    # <autoTitle>false</autoTitle>: autoTitle is a primitive boolean whose metamodel default is
    # false, and EMF does not serialize a default-valued attribute. Asserting the added element
    # would assert a shape the serializer cannot produce.
    poll_diff_contains("autoTitle",
                       ctx="the root autoTitle change must reach Form.form before read-back")
    assert "<autoTitle>" not in read_disk(_ITEM_FORM), \
        "turning the root autoTitle off must remove the element from Form.form"
    assert_diff_contains(root_title,
                         ctx="the localized root title must reach Form.form before read-back")

    row = _assignable_row(fqn, "autoTitle")
    assert row is not None, "the form-root assignable view must list autoTitle"
    assert_contains(row, "| BOOLEAN | false |",
                    "get_metadata_details(assignable) must read the changed root value back")
    title_row = _assignable_row(fqn, "title")
    assert title_row is not None, "the form-root assignable view must list title"
    assert_contains(title_row, root_title,
                    "get_metadata_details(assignable) must read the localized root title back")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_root_unknown_property_lists_assignable_root_properties():
    bad = "definitelyNotARootProp_zz549"
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm",
        "properties": [{"name": bad, "value": True}],
    })
    e = assert_error(r, "unknown managed-form root property")
    assert_error_quality(e, names=[bad],
                         suggests=["not assignable", "Assignable properties",
                                   "autoTitle", "assignable:true"],
                         ctx="an unknown root property must name the real form-root surface")
    assert_no_diff("a rejected form-root property must not touch Form.form")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — FORM members (the cross-model hop: modify an item / attribute / command)
# Fixture: Catalog.Catalog has a managed form "ItemForm".
# ──────────────────────────────────────────────────────────────────────────────

def _seed_form_attribute(attr):
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "seed form attribute " + attr)
    wait_for_project_ready()


def _seed_form_field(attr, fld):
    _seed_form_attribute(attr)
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "dataPath", "value": attr}]})
    assert_ok(r, "seed bound field " + fld)
    wait_for_project_ready()


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_field_title_visible_readonly():
    # Folds set_form_item_property: set title + visible + readOnly on a field in one call.
    _seed_form_field("MFAttr", "MFField")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MFField",
        "properties": [
            {"name": "title", "value": "Modified field title", "language": "en"},
            {"name": "visible", "value": False},
            {"name": "readOnly", "value": True},
        ],
    })
    assert_ok(r, "modify a form field's title/visible/readOnly")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    applied = r.structured.get("applied") or []
    for f in ("title", "visible", "readOnly"):
        assert f in applied, "%s must be in applied: %r" % (f, r.structured)
    poll_diff_contains("Modified field title",
                       ctx="the field title must land in the form's .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_attribute_view_and_edit_are_assignable():
    # Issue #382: view/edit were not assignable at all, so an attribute created without them
    # (every attribute created before the create-side fix) could not be repaired through MCP -
    # and the configuration stayed unloadable. The wire value is a plain boolean addressing the
    # nested <common> flag.
    _seed_form_attribute("MFViewEditAttr")
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute.MFViewEditAttr"
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": False}, {"name": "edit", "value": False}],
    })
    assert_ok(r, "set view/edit on a form attribute")
    applied = r.structured.get("applied") or []
    assert "view" in applied and "edit" in applied, \
        "both flags must be reported applied: %r" % (r.structured,)
    _poll_attribute_flag("MFViewEditAttr", "view", None,
                         ctx="the cleared view flag must land in the form's .form on disk")
    _poll_attribute_flag("MFViewEditAttr", "edit", None,
                         ctx="the cleared edit flag must land in the form's .form on disk")

    back = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": True}]})
    assert_ok(back, "set view back to true")
    _poll_attribute_flag("MFViewEditAttr", "view", "true",
                         ctx="setting the flag back on must land on disk too")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_attribute_view_rejects_a_non_boolean():
    _seed_form_attribute("MFViewBadAttr")
    snap = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFViewBadAttr",
        "properties": [{"name": "view", "value": "maybe"}]})
    e = assert_error(r, "a non-boolean view value must be refused")
    assert_error_quality(e, names=["maybe", "view"], suggests=["true or false"])
    assert_tree_unchanged(snap, ctx="a refused flag change must not touch the disk")


def _form_attribute_block(form_xml, name):
    """The <attributes> element named `name` from a Form.form document, or None."""
    root = ET.fromstring(form_xml)
    for attributes in root.iter("attributes"):
        child = attributes.find("name")
        if child is not None and child.text == name:
            return attributes
    return None


def _attribute_flag_common(attr, flag):
    """The `common` value an attribute's AdjustableBoolean flag has ON DISK, as a string.

    Returns None when the flag object is there but carries no `common` child - which is what a
    CLEARED flag looks like. EMF omits a feature sitting at its DEFAULT, and
    AdjustableBoolean.common defaults to false, so `view = false` serializes as an EMPTY
    `<view/>`; the literal `<common>false</common>` is a string the writer never emits (measured
    on the stand, not assumed). Raises when the attribute or the flag element is missing at all -
    those are different failures and must not read as "cleared".
    """
    block = _form_attribute_block(read_disk(_ITEM_FORM), attr)
    if block is None:
        raise AssertionError("attribute %s is not in %s" % (attr, _ITEM_FORM))
    element = block.find(flag)
    if element is None:
        raise AssertionError("attribute %s carries no <%s> element at all" % (attr, flag))
    common = element.find("common")
    return None if common is None else common.text


def _poll_attribute_flag(attr, flag, want, timeout=20, ctx=""):
    """Poll until an attribute's flag reads `want` on disk (None = cleared, i.e. an empty element)."""
    deadline = time.time() + timeout
    last = "<never read>"
    while time.time() < deadline:
        try:
            last = _attribute_flag_common(attr, flag)
            if last == want:
                return
        except AssertionError as e:
            last = str(e)
        time.sleep(0.5)
    raise AssertionError("expected %s.<%s> to hold common=%r [%s]; it holds %r"
                         % (attr, flag, want, ctx, last))


def _view_role_overrides(block):
    """The role FQNs of the per-role <for> overrides under an attribute's <view>; [] when none.

    An AdjustableBoolean is a `common` flag PLUS a `for` list of ForRoleType entries (role +
    value). The wire boolean addresses `common` only, so this reads the half nothing on the
    surface writes - and the half a careless applier drops without a word."""
    view = None if block is None else block.find("view")
    if view is None:
        return []
    roles = []
    for entry in view.findall("for"):
        role = entry.find("role")
        if role is not None and role.text:
            roles.append(role.text.strip())
    return roles


def _plant_view_role_override(attr, role_fqn):
    """Write a per-role override into `attr`'s <view> straight onto the fixture on disk.

    NO tool authors a ForRoleType entry: `view`/`edit` take a plain boolean and it addresses
    `common`, and nothing else in the surface writes an AdjustableBoolean's `for` list. So the
    override is planted on disk - the same supported pattern
    test_xdto_namespace_change_cascades_into_referencing_package uses to plant its referencing
    package - and the caller brings it into the MODEL with clean_project, the deterministic
    re-import (a Windows stand's auto-refresh is an accident, not a mechanism).

    The file is read and written with newline='' so its CRLF endings survive untouched."""
    full = os.path.join(PROJECT_DIR, _ITEM_FORM)
    with open(full, encoding="utf-8", newline="") as f:
        text = f.read()
    anchor = "<name>%s</name>" % attr
    if anchor not in text:
        raise AssertionError("setup failed: %s is not in %s yet" % (attr, _ITEM_FORM))
    start = text.index(anchor)
    end = text.index("</attributes>", start)
    block = text[start:end]
    if "</view>" not in block:
        raise AssertionError("setup failed: %s carries no <view> block to extend" % attr)
    override = "<for><value>true</value><role>%s</role></for>" % role_fqn
    patched = text[:start] + block.replace("</view>", override + "</view>", 1) + text[end:]
    with open(full, "w", encoding="utf-8", newline="") as f:
        f.write(patched)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_attribute_view_flip_preserves_per_role_overrides():
    """Issue #382: `view` is a CONTAINED AdjustableBoolean - a `common` flag PLUS a `for` list of
    per-role overrides. Setting the flag must rewrite `common` on the object that is already
    there; a plain eSet would put a fresh object in its place and take the overrides with it.
    That apply branch is unreachable from a unit test, so this is the only thing pinning it.

    The override has to be planted on disk (see _plant_view_role_override) because no tool
    authors one. That the platform round-trips the planted entry through clean_project and back
    out again was MEASURED on the stand, not assumed, so a failure to seed is reported as a
    failure - a skip here would be indistinguishable from a test that checks nothing. The seed
    is verified BEFORE the flag flip, so its diagnosis can never be confused with the bug under
    test."""
    role = "E2EViewForRole"
    role_fqn = "Role." + role
    attr = "MFForRoleAttr"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": role_fqn})
    assert_ok(r, "seed the role the override points at")
    poll_diff_contains(role, ctx="the seeded role must be on disk before the re-import")
    _seed_form_attribute(attr)
    poll_disk_contains(_ITEM_FORM, "<name>%s</name>" % attr,
                       ctx="the seeded attribute must be on disk before it is patched")

    _plant_view_role_override(attr, role_fqn)
    wait_for_project_ready()
    r = clean_call({"projectName": PROJECT})
    assert_ok(r, "clean_project re-imports the planted per-role override from disk")
    wait_for_project_ready()

    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr
    # Force a fresh export FROM THE MODEL through a property that has nothing to do with the
    # adjustable flags. What comes back says whether the model really holds the planted
    # override: without this probe a missing <for> after the flip could mean either "the
    # applier dropped it" or "it was never imported", and those need opposite reactions.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "type",
                        "value": {"types": [{"kind": "Number", "precision": 10, "scale": 2}]}}]})
    assert_ok(r, "re-export the form from the model through an unrelated property")
    poll_disk_contains(_ITEM_FORM, "precision",
                       ctx="the type change must re-export the form")
    seeded = _view_role_overrides(_form_attribute_block(read_disk(_ITEM_FORM), attr))
    assert role_fqn in seeded, (
        "setup failed: the planted per-role <for> override on %s did not survive the "
        "import/export round trip, so the flag flip below would have nothing to preserve and "
        "would pass vacuously; <view> holds %r" % (attr, seeded))

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": False}]})
    assert_ok(r, "clear view on an attribute carrying a per-role override")
    _poll_attribute_flag(attr, "view", None,
                         ctx="the cleared flag must land in the form's .form on disk")
    block = _form_attribute_block(read_disk(_ITEM_FORM), attr)
    assert block is not None, "the attribute must still be in Form.form"
    view = block.find("view")
    assert view is not None, "<view> must survive the flip as a structured block"
    assert role_fqn in _view_role_overrides(block), \
        "the per-role override must survive the flag flip - a plain eSet would have replaced " \
        "the AdjustableBoolean and taken it along; <view> now holds %r" % (
            _view_role_overrides(block),)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_attribute_view_flip_rewrites_the_flag_in_place():
    """The structural half of the same guarantee, needing no role fixture: the flag stays a
    NESTED object across both polarities, and only the addressed one moves.

    `view` must remain an ELEMENT the whole way - a write of a bare boolean into the slot would
    show up as `<view>false</view>` - and the untouched sibling `<edit>` pins that clearing one
    flag did not disturb the other. Turning it back ON matters as much as clearing it: that is
    the branch that REUSES the object already in the slot, and it is the same branch the
    per-role-override test proves keeps the `for` list.

    On disk a cleared flag is an EMPTY `<view/>`, never `<common>false</common>`: EMF omits a
    feature sitting at its default and `common` defaults to false (measured on the stand)."""
    attr = "MFViewInPlaceAttr"
    _seed_form_attribute(attr)
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr
    assert _attribute_flag_common(attr, "view") == "true", \
        "a newly created attribute must start with view set (issue #382)"

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": False}]})
    assert_ok(r, "clear view on a form attribute")
    _poll_attribute_flag(attr, "view", None,
                         ctx="the cleared flag must land in the form's .form on disk")
    block = _form_attribute_block(read_disk(_ITEM_FORM), attr)
    view = block.find("view")
    assert not (view.text or "").strip(), \
        "<view> must stay a structured element, not a bare boolean: %r" % view.text
    edit = block.find("edit")
    edit_common = None if edit is None else edit.find("common")
    assert edit_common is not None and edit_common.text == "true", \
        "the sibling <edit> must be untouched, got %r" % (
            None if edit_common is None else edit_common.text)

    back = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": True}]})
    assert_ok(back, "set view back on")
    _poll_attribute_flag(attr, "view", "true",
                         ctx="the reuse branch must be able to set the flag back on")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_attribute_type():
    # The deferred form-attribute value-TYPE: set Number(10,2) on a form attribute via the `type`
    # alias (mapped to the attribute's real valueType feature).
    _seed_form_attribute("MFTypeAttr")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFTypeAttr",
        "properties": [{"name": "type",
                        "value": {"types": [{"kind": "Number", "precision": 10, "scale": 2}]}}],
    })
    assert_ok(r, "set a form attribute's value type")
    assert "valueType" in (r.structured.get("applied") or []), \
        "the type alias must apply to valueType: %r" % (r.structured,)
    poll_diff_contains("precision",
                       ctx="the form attribute's Number(10,2) type must land in the .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_attribute_concrete_produced_type():
    attr = "MFProducedCatalogObject"
    _seed_form_attribute(attr)
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {
            "types": [{"kind": "CatalogObject", "ref": "Catalog"}]}}],
    })
    assert_ok(r, "set a form attribute's type to a concrete CatalogObject")
    assert "valueType" in (r.structured.get("applied") or []), \
        "the type alias must apply the concrete produced type to valueType: %r" % (r.structured,)
    poll_diff_contains("<types>CatalogObject.Catalog</types>",
                       ctx="the concrete produced type must land in the form's .form on disk")


# ──────────────────────────────────────────────────────────────────────────────
# In-memory collection types on a FORM attribute, and their refusal elsewhere (issue #295)
# ──────────────────────────────────────────────────────────────────────────────

ITEM_FORM_FILE = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_form_attribute_valuetable_type():
    # A form attribute CAN hold an in-memory collection - this is the whole point of #295.
    _seed_form_attribute("MFValueTable")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFValueTable",
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}],
    })
    assert_ok(r, "set a form attribute's type to ValueTable")
    poll_disk_contains(ITEM_FORM_FILE, "<types>ValueTable</types>",
                       ctx="the ValueTable type must land in the form's .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_form_attribute_valuetree_russian_token():
    # The kind token is bilingual, like every other type token.
    _seed_form_attribute("MFValueTree")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFValueTree",
        "properties": [{"name": "type", "value": {"types": [{"kind": "ДеревоЗначений"}]}}],
    })
    assert_ok(r, "set a form attribute's type to ValueTree via the Russian token")
    poll_disk_contains(ITEM_FORM_FILE, "<types>ValueTree</types>",
                       ctx="the Russian collection token must resolve to the ValueTree platform type")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_collection_type_refused_on_stored_attribute():
    # EDT does NOT catch this: a ValueTable written into a .mdo attribute survives a full
    # revalidation and only breaks later, in the platform. So the refusal must come from the tool,
    # and it must say where the kind IS allowed and what to use instead (issue #295).
    attr = "E2ECollectionOnStored"
    cr = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr})
    assert_ok(cr, "seed stored attribute")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}],
    })
    e = assert_error(r, "a stored attribute must refuse an in-memory collection")
    assert_error_quality(e, names=["ValueTable"], suggests=["Form", "ValueStorage"],
                         ctx="the refusal must name the kind, point at a FORM attribute and offer "
                             "ValueStorage as the persistable alternative")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_attribute_column_type():
    # A column is typed exactly like an attribute, addressed one level deeper.
    _seed_form_attribute("MFColsOwner")
    tr = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFColsOwner",
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(tr, "make the owner a ValueTable")
    wait_for_project_ready()
    cr = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFColsOwner.Column.Price"})
    assert_ok(cr, "seed the column")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.MFColsOwner.Column.Price",
        "properties": [{"name": "type",
                        "value": {"types": [{"kind": "Number", "precision": 15, "scale": 2}]}}],
    })
    assert_ok(r, "set an attribute column's type")
    assert "valueType" in (r.structured.get("applied") or []), \
        "the type alias must apply to the column's valueType: %r" % (r.structured,)
    poll_disk_contains(ITEM_FORM_FILE, "<precision>15</precision>",
                       ctx="the column's Number(15,2) type must land in the form's .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_column_type_is_rendered_by_its_platform_name():
    # The types of a just-assigned valueType are platform PROXIES whose raw EMF `name` can be empty;
    # rendering that raw feature would show the column's type as the bare EClass name `TypeItem`,
    # defeating the point of the section (issue #295 review).
    attr = "MFColRender"
    _seed_form_attribute(attr)
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column.Amount"})
    assert_ok(c, "add the column")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column.Amount",
        "properties": [{"name": "type", "value": {"types": [{"kind": "Number", "precision": 12}]}}]})
    assert_ok(r, "type the column")
    wait_for_project_ready()

    d = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    text = d.text or ""
    assert_contains(text, "## Attribute columns", "the columns section must be rendered")
    rows = [ln for ln in text.splitlines() if "Amount" in ln and "|" in ln]
    if not rows:
        _fail("the column row must be present: %r" % text[:400])
    if "Number" not in rows[0]:
        _fail("the column type must render as its platform name, not the EClass: %r" % rows[0])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_bare_column_fqn_does_not_hit_a_visual_item():
    # 'Column' is an ordinary two-segment kind token, so '...Form.F.Column.Name' parses - but it names
    # no owning attribute. Left alone it fell through to the ITEM lookup and would have modified a
    # visual item of the same name (issue #295 review). It must be refused, and the item untouched.
    fld = "MFBareCol"
    _seed_form_field("MFBareColAttr", fld)
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Column." + fld,
        "properties": [{"name": "title", "value": "Hijacked", "language": "en"}],
    })
    e = assert_error(r, "a bare Column FQN must be refused")
    assert_contains(e, "Attribute.<AttributeName>.Column",
                    ctx="the refusal must show the owner-qualified column shape")
    d = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_not_contains(d.text or "", "Hijacked",
                        ctx="the same-named visual item must NOT have been modified")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_is_refused_while_columns_exist():
    # Retyping a collection attribute to a non-collection would strand its columns - the very shape
    # create_metadata refuses to build, and EDT does not flag it either (issue #295 review).
    attr = "MFOrphanOwner"
    _seed_form_attribute(attr)
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column.Kept"})
    assert_ok(c, "add a column")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "String", "length": 10}]}}]})
    e = assert_error(r, "retyping away from a collection while columns exist must be refused")
    assert_error_quality(e, names=["Kept"], suggests=["delete_metadata", "ValueTable"],
                         ctx="the refusal must name the stranded columns and the two ways out")

    # ValueTable -> ValueTree is collection-to-collection, so it stays allowed.
    ok = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTree"}]}}]})
    assert_ok(ok, "collection-to-collection retype must still be allowed")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_of_a_column_carrying_a_nested_binding_follows_the_requested_type():
    # The orphan scan fired on the mere PRESENCE of a tail, so a column with 'Rows.Product.Description'
    # under it refused EVERY non-collection retype - including one to a REFERENCE type, whose members
    # live in the metadata and whose deeper paths createField deliberately builds. The tool was
    # stricter about editing a form than about creating one (issue #295 review). The verdict now
    # follows the REQUESTED type: memberless refuses, member-owning proceeds.
    attr, col = "MFRefCol", "Product"
    _seed_form_attribute(attr)
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.%s.Column.%s" % (attr, col)})
    assert_ok(c, "add the column")
    wait_for_project_ready()
    f = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MFRefDeep",
        "properties": [{"name": "dataPath", "value": "%s.%s.Description" % (attr, col)}]})
    assert_ok(f, "bind a field BELOW the column (createField allows this through an untyped column)")
    wait_for_project_ready()

    column_fqn = "Catalog.Catalog.Form.ItemForm.Attribute.%s.Column.%s" % (attr, col)
    ok = call("modify_metadata", {
        "projectName": PROJECT, "fqn": column_fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Ref", "ref": "Catalog.Catalog"}]}}]})
    assert_ok(ok, "a retype to a REFERENCE keeps the nested binding resolving and must be allowed")
    wait_for_project_ready()

    # A COMPOSITE {ValueTable, Ref} keeps the tail resolving through its REFERENCE half - which is
    # exactly why createField accepts such a path - so the collection guard must not fire on the mere
    # presence of a collection kind (issue #295 review).
    ok = call("modify_metadata", {
        "projectName": PROJECT, "fqn": column_fqn,
        "properties": [{"name": "type", "value": {"types": [
            {"kind": "ValueTable"}, {"kind": "Ref", "ref": "Catalog.Catalog"}]}}]})
    assert_ok(ok, "a composite collection+reference retype must be allowed")
    wait_for_project_ready()

    # ...while a PURE collection strands the same binding and must still be refused.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": column_fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    e = assert_error(r, "a PURE collection retype must still be refused")
    assert_error_quality(e, names=["MFRefDeep"], suggests=["delete_metadata", "dataPath"],
                         ctx="the refusal must name the item the collection would strand")

    # Put the column back on a reference so the scalar case below is judged on its own.
    ok = call("modify_metadata", {
        "projectName": PROJECT, "fqn": column_fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "Ref", "ref": "Catalog.Catalog"}]}}]})
    assert_ok(ok, "restore the reference type")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": column_fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "String", "length": 10}]}}]})
    e = assert_error(r, "a retype to a MEMBERLESS type must still be refused")
    assert_error_quality(e, names=["MFRefDeep"], suggests=["delete_metadata", "dataPath"],
                         ctx="the refusal must name the item it would strand and the two ways out")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_dynamic_list_conversion_is_refused_while_columns_exist():
    # The dynamic-list branch retypes the attribute to DynamicList WITHOUT building a TypeDescription,
    # so it bypassed the ordinary property path's guard and stranded the columns just the same
    # (issue #295 review). Both doors must be shut.
    attr = "MFDynOrphan"
    _seed_form_attribute(attr)
    t = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]})
    assert_ok(t, "make it a ValueTable")
    wait_for_project_ready()
    c = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr + ".Column.Survivor"})
    assert_ok(c, "add a column")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr,
        "properties": [{"name": "queryText", "value": "SELECT Catalog.Catalog.Ref FROM Catalog.Catalog"}]})
    e = assert_error(r, "dynamic-list conversion must be refused while columns exist")
    assert_error_quality(e, names=["Survivor"], suggests=["delete_metadata", "ValueTable"],
                         ctx="the refusal must name the columns the conversion would strand")

    d = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_contains(d.text or "", "Survivor",
                    ctx="the column must still be there after the refused conversion")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_addressing_error_lists_column():
    # The addressing help an agent reads when the form cannot be resolved is the kind inventory; it
    # must advertise Column, or the column FQN shape stays undiscoverable (issue #295).
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.NoSuchForm_zzz.Attribute.X",
        "properties": [{"name": "title", "value": "x", "language": "en"}],
    })
    e = assert_error(r, "an unresolvable form is refused with the addressing help")
    assert_contains(e, "Column", ctx="the form-addressing inventory must mention Column")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_command_title():
    cmd = "MFCmd"
    cr = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd})
    assert_ok(cr, "seed form command")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd,
        "properties": [{"name": "title", "value": "Refresh now", "language": "en"}],
    })
    assert_ok(r, "set a form command's title")
    assert "title" in (r.structured.get("applied") or []), "title must be applied: %r" % (r.structured,)
    poll_diff_contains("Refresh now", ctx="the command title must land in the .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_command_action_property_names_the_handler_member():
    # Issue #628: a form command's action is its handler member, not a property. The names a caller
    # reaches for - the designer's Action (in either language) and the rebind 'procedure' - are
    # refused with that member's address and both routes, instead of the bare assignable list whose
    # 'actionPurpose' read as "the action cannot be set through MCP". This is the only pin of the
    # check's wiring into the form-member path: the unit tests feed the static seams directly.
    cmd = "ActPropCmd"
    cmd_fqn = "Catalog.Catalog.Form.ItemForm.Command." + cmd
    handler_fqn = cmd_fqn + ".Handler.Action"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": cmd_fqn}),
              "seed form command")
    wait_for_project_ready()
    # The seeding dirties the tree; the refused calls below must add nothing on top of it.
    before = tree_snapshot()
    for prop in ("action", "procedure", "Действие"):
        r = call("modify_metadata", {
            "projectName": PROJECT, "fqn": cmd_fqn,
            "properties": [{"name": prop, "value": "ActPropProc"}]})
        e = assert_error(r, "'%s' on a form command" % prop)
        assert_error_quality(e, names=[prop], suggests=[
            "is its handler member '%s'" % handler_fqn,
            "bind it with create_metadata on that fqn",
            "rebind it with modify_metadata on that fqn and a 'procedure' property",
            "cannot be rebound - remove it with delete_metadata on that fqn"],
            ctx="'%s' on a command must be routed to the command's handler member" % prop)
    # Negative control: a real FormCommand property that merely starts like 'action' still reaches
    # the ordinary property pipeline and is judged as the enum it is.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": cmd_fqn,
        "properties": [{"name": "actionPurpose", "value": "NoSuch_zz"}]})
    e = assert_error(r, "an invalid actionPurpose value")
    assert_error_quality(e, names=["NoSuch_zz", "actionPurpose"], suggests=["Allowed"],
                         ctx="actionPurpose is an ordinary enum property, not the action")
    assert_not_contains(e, "Handler.Action", "actionPurpose must not be routed to the handler member")
    assert_tree_unchanged(before, "a refused action property must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_action_property_on_a_missing_command_keeps_not_found():
    # Issue #628 precedence: the action-property refusal is decided on the RESOLVED command, so an
    # address that names no command still answers "not found" - never a route to the handler member
    # of a command that does not exist.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.NoSuchCmd628",
        "properties": [{"name": "action", "value": "X"}]})
    e = assert_error(r, "'action' on a missing form command")
    assert_error_quality(e, names=["NoSuchCmd628"], suggests=["Form member not found"],
                         ctx="a missing command keeps its own answer")
    assert_not_contains(e, "Handler.Action", "a missing command must not be given a handler route")
    assert_no_diff("a refused call on a missing command must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_action_property_on_a_non_command_member_keeps_the_assignable_list():
    # Issue #628 negative control by KIND: only a form COMMAND has an action, so the action-like names
    # sent to any other member - an existing field and the form's main attribute - are not routed to a
    # '...Handler.Action' member that cannot exist; the ordinary pipeline refuses them with that
    # member's own assignable list. This is the only pin of the KIND that reaches the check: the unit
    # tests feed the kind to the static seam directly.
    for fqn in ("Catalog.Catalog.Form.ItemForm.Field.Description",
                "Catalog.Catalog.Form.ItemForm.Attribute.Object"):
        for prop in ("procedure", "action"):
            r = call("modify_metadata", {
                "projectName": PROJECT, "fqn": fqn,
                "properties": [{"name": prop, "value": "NoRouteProc628"}]})
            e = assert_error(r, "'%s' on the non-command member %s" % (prop, fqn))
            assert_error_quality(e, names=[prop],
                                 suggests=["not assignable", "Assignable properties"],
                                 ctx="a non-command member keeps the ordinary refusal")
            assert_not_contains(e, "Handler.Action",
                                "a non-command member must not be routed to a handler member")
            assert_not_contains(e, "handler member",
                                "a non-command member has no action to route")
    assert_no_diff("refused action-like properties on non-command members must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_form_button_into_auto_command_bar():
    # Reparent an EXISTING button into the form's command bar via the 'parent' property - the move
    # half of the #138 reporter's manual XML edits (new buttons can be parented at creation; this
    # covers buttons that already exist at the form root).
    cmd, btn = "MoveCmd", "MoveBtn"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd})
    assert_ok(r, "seed form command")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "command", "value": cmd}]})
    assert_ok(r, "seed a root-level button")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "parent", "value": "AutoCommandBar"}]})
    assert_ok(r, "move the button into the AutoCommandBar")
    assert "parent" in (r.structured.get("applied") or []), (
        "the move must report parent as applied: %r" % (r.structured,))
    poll_diff_contains(btn, ctx="the moved button must land in the form's .form on disk")
    # The structure read-back shows the button nested under the bar - the moved containment.
    rb = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(rb, "read the form structure back")
    lines = rb.text.splitlines()
    bar_idx = next((i for i, ln in enumerate(lines) if "AutoCommandBar" in ln), None)
    btn_idx = next((i for i, ln in enumerate(lines) if btn in ln), None)
    assert bar_idx is not None and btn_idx is not None and btn_idx > bar_idx, (
        "the moved button must render nested under the AutoCommandBar: " + rb.text[:800])


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_form_button_unknown_parent_is_error():
    cmd, btn = "MoveErrCmd", "MoveErrBtn"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd})
    assert_ok(r, "seed form command")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "command", "value": cmd}]})
    assert_ok(r, "seed a root-level button")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "parent", "value": "NoSuchParent_zz"}]})
    e = assert_error(r, "move to a missing parent")
    assert_error_quality(e, names=["NoSuchParent_zz"], suggests=["AutoCommandBar"],
                         ctx="a missing move target must advertise the AutoCommandBar token")


# ── Negative (form members) ─────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_unknown_property_lists_assignable():
    _seed_form_field("MFUAttr", "MFUField")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MFUField",
        "properties": [{"name": "definitelyNotAProp_zz", "value": "x"}],
    })
    e = assert_error(r, "unknown form item property")
    assert_error_quality(e, names=["definitelyNotAProp_zz"], suggests=["assignable", "visible"],
                         ctx="an unknown form property lists the item's assignable properties")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_id_is_rejected():
    _seed_form_field("MFIdAttr", "MFIdField")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MFIdField",
        "properties": [{"name": "id", "value": 99}],
    })
    e = assert_error(r, "form item id rejected")
    assert_error_quality(e, names=["id"], suggests=["automatically", "unique"],
                         ctx="the auto-allocated form item id cannot be set")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_handler_non_procedure_property_is_rejected():
    # A handler FQN only supports REBINDING the procedure (a 'procedure' property). Any other property
    # (here 'title') is refused with a pointer to the 'procedure' rebind + create/delete.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Handler.OnOpen",
        "properties": [{"name": "title", "value": "x"}],
    })
    e = assert_error(r, "modify form handler with a non-procedure property rejected")
    assert_error_quality(e, suggests=["procedure", "create_metadata", "delete_metadata"],
                         ctx="a non-procedure property on a handler FQN points to procedure rebind + create/delete")
    assert_no_diff("a rejected form-handler modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_form_level_handler_procedure_when_absent_is_error():
    # Rebind only re-points an EXISTING handler; with no OnOpen handler bound yet the error steers to
    # create_metadata (binding a NEW event is create_metadata's job).
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Handler.OnOpen",
        "properties": [{"name": "procedure", "value": "OnOpenProc"}],
    })
    # Either there is already a handler (then this succeeds) or there is none (then a clean error). Both
    # outcomes are acceptable here; the dedicated round-trip test below seeds then rebinds deterministically.
    if r.is_error:
        e = assert_error(r, "rebind a non-existent handler")
        assert_error_quality(e, names=["OnOpen"], suggests=["create_metadata"],
                             ctx="rebinding an absent handler steers to create_metadata")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_missing_member_is_error():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.NoSuchField_zz",
        "properties": [{"name": "visible", "value": False}],
    })
    e = assert_error(r, "missing form member")
    assert_error_quality(e, names=["NoSuchField_zz"], suggests=["not found", "get_metadata_details"],
                         ctx="a missing form member points to get_metadata_details")
    assert_no_diff("a rejected form modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_member_addressed_with_a_foreign_kind_is_refused():
    # Issue #343: the kind segment used to be a hint - modify_metadata on
    # '...Button.<a field>' reported action=modified and really changed the FIELD.
    attr, fld = "MkAttr", "ModKindFld"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "seed the probe attribute")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, attr, timeout=60,
                       ctx="the seeded attribute must be visible before the field binds to it")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "dataPath", "value": attr}]})
    assert_ok(r, "seed the probe field")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, fld, timeout=60,
                       ctx="the seeded probe field must be on disk first")

    for kind in ("Button", "Decoration", "Group", "Table", "Fielld"):
        r = call("modify_metadata", {
            "projectName": PROJECT,
            "fqn": "Catalog.Catalog.Form.ItemForm.%s.%s" % (kind, fld),
            "properties": [{"name": "title", "value": "WrongKind", "language": "en"}],
        })
        e = assert_error(r, "modify a form member addressed with kind '%s'" % kind)
        assert_error_quality(e, names=[fld], suggests=["Field"],
                             ctx="a foreign kind must name the kind the element REALLY has "
                                 "(kind '%s')" % kind)
        assert_contains(e, "Catalog.Catalog.Form.ItemForm.Field." + fld,
                        "the refusal must spell the CORRECTED address (kind '%s')" % kind)
    assert_not_contains(read_disk(_ITEM_FORM), "WrongKind",
                        "a refused modify must not have written the title anywhere")

    # The element's OWN kind still modifies it.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "title", "value": "RightKind", "language": "en"}],
    })
    assert_ok(r, "modify the field by its own kind")
    poll_disk_contains(_ITEM_FORM, "RightKind", timeout=60,
                       ctx="the correctly-addressed modify must land on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_and_button_rebind_also_refuse_a_foreign_kind():
    # The 'parent'/'position' MOVE branch and the 'command' button-rebind branch resolve the item
    # through their own strict lookup, not through the property path. Issue #343 has to hold for
    # EVERY path: before the fix these two still reached the field by NAME, so '...Button.<a field>'
    # with a 'parent' property moved the field while the same FQN with a 'title' was refused.
    attr, fld, grp = "MvAttr", "MoveKindFld", "MoveKindGrp"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "seed the probe attribute")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, attr, timeout=60,
                       ctx="the seeded attribute must be visible before the field binds to it")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "dataPath", "value": attr}]})
    assert_ok(r, "seed the probe field")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group." + grp})
    assert_ok(r, "seed the destination group")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, fld, timeout=60, ctx="the seeded field must be on disk first")

    # MOVE addressed with a foreign kind.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + fld,
        "properties": [{"name": "parent", "value": grp}]})
    e = assert_error(r, "move a form item addressed with a foreign kind")
    assert_error_quality(e, names=[fld], suggests=["Field"],
                         ctx="a move with a foreign kind must name the kind the item really has")

    # Button command re-point addressed with a foreign kind (the field is not a Button).
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + fld,
        "properties": [{"name": "command", "value": "NoSuchCmd_zz"}]})
    e = assert_error(r, "re-point a command on an item addressed with a foreign kind")
    assert_error_quality(e, names=[fld], suggests=["Field"],
                         ctx="a command re-point with a foreign kind must name the actual kind")

    # The item's OWN kind still moves it.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "parent", "value": grp}]})
    assert_ok(r, "move the field by its own kind")
    assert grp in (r.structured.get("destination") or ""), \
        "the correctly-addressed move must report the destination group: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_handler_on_an_owner_of_a_foreign_kind_is_refused():
    # The OWNER's kind of an item-level handler address is resolved too (issue #343): a rebind
    # aimed at 'Button.<a field>' must not re-point the same-named FIELD's handler.
    attr, fld = "RkAttr", "RebindKindFld"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute." + attr})
    assert_ok(r, "seed the probe attribute")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, attr, timeout=60,
                       ctx="the seeded attribute must be visible before the field binds to it")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field." + fld,
        "properties": [{"name": "dataPath", "value": attr}]})
    assert_ok(r, "seed the probe field")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.%s.Handler.OnChange" % fld,
        "properties": [{"name": "procedure", "value": "RebindKindOrig_zz"}]})
    assert_ok(r, "seed the field's OnChange handler")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, "RebindKindOrig_zz", timeout=60,
                       ctx="the seeded handler must be on disk first")

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Button.%s.Handler.OnChange" % fld,
        "properties": [{"name": "procedure", "value": "RebindKindWrong_zz"}]})
    e = assert_error(r, "rebind a handler on an owner of a foreign kind")
    assert_error_quality(e, names=[fld], suggests=["Field"],
                         ctx="a foreign owner kind must name the kind the owner really has")
    assert_contains(e, "(kind 'Button')", "the refusal must name the kind that found nothing")
    form_xml = read_disk(_ITEM_FORM)
    assert_not_contains(form_xml, "RebindKindWrong_zz",
                        "the refused rebind must not have re-pointed the field's handler")
    assert_contains(form_xml, "RebindKindOrig_zz", "the original binding must survive")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_empty_value_is_rejected_not_a_silent_clear():
    # An empty value must be rejected, never silently clear the property (parity with the former
    # set_metadata_property's "empty = not provided" guard).
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "comment", "value": ""}],
    })
    e = assert_error(r, "empty value rejected")
    assert_error_quality(e, names=["comment"], suggests=["non-empty", "does not clear"])
    assert_no_diff("a rejected modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_missing_properties_is_error():
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog"})
    e = assert_error(r, "missing properties")
    assert_error_quality(e, names=["properties"], suggests=["required"])
    assert_no_diff("a rejected modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_missing_project_name_is_error():
    r = call("modify_metadata", {"fqn": "Catalog.Catalog",
                                 "properties": [{"name": "comment", "value": "x"}]})
    e = assert_error(r, "missing projectName")
    assert_error_quality(e, names=["projectName"], suggests=["required", "list_projects"])
    assert_no_diff("a rejected modify must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_nonexistent_node_is_error():
    bad = "Catalog.DoesNotExist_e2e"
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": bad,
                                 "properties": [{"name": "comment", "value": "x"}]})
    e = assert_error(r, "nonexistent node")
    assert_error_quality(e, names=[bad], suggests=["not found", "get_metadata_objects"])
    assert_no_diff("a rejected modify must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# Happy / negative — MOVE / REORDER a form item: the 'parent' / 'position'
# move properties re-parent / reorder an item in the form's items tree.
# Fixture: Catalog.Catalog has a managed form "ItemForm".
# ──────────────────────────────────────────────────────────────────────────────

def _seed_form_group(grp):
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group." + grp})
    assert_ok(r, "seed form group " + grp)
    wait_for_project_ready()


def _form_structure_text():
    """The rendered form structure (the items outline) from get_metadata_details."""
    r = call("get_metadata_details",
             {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(r, "read ItemForm structure")
    return r.text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_field_into_group():
    # Create a group + a bound field at the form root, then move the field INTO the group:
    # the field must appear nested under the group in the structure read-back.
    _seed_form_group("MoveGrp")
    _seed_form_field("MoveAttr", "MoveFld")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MoveFld",
        "properties": [{"name": "parent", "value": "MoveGrp"}],
    })
    assert_ok(r, "move the field into the group")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert "parent" in (r.structured.get("applied") or []), "parent must be applied: %r" % (r.structured,)
    assert "MoveGrp" in (r.structured.get("destination") or ""), \
        "destination must name the target group: %r" % (r.structured,)
    # The structure outline indents children under their parent; the field is now under the group.
    text = _form_structure_text()
    assert_contains(text, "MoveGrp", "the group must be in the structure")
    g = text.index("MoveGrp")
    f = text.index("MoveFld")
    assert f > g, "the moved field must be listed AFTER (nested under) its new parent group:\n%s" % text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_reorder_field_first_at_root():
    # Two fields at the form root; reorder the second to 'first' -> it precedes the first in the outline.
    _seed_form_field("OrdAttr1", "OrdFld1")
    _seed_form_field("OrdAttr2", "OrdFld2")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.OrdFld2",
        "properties": [{"name": "position", "value": "first"}],
    })
    assert_ok(r, "reorder OrdFld2 to first")
    assert "position" in (r.structured.get("applied") or []), "position must be applied: %r" % (r.structured,)
    assert "index 0" in (r.structured.get("destination") or ""), \
        "destination must report index 0: %r" % (r.structured,)
    text = _form_structure_text()
    assert text.index("OrdFld2") < text.index("OrdFld1"), \
        "OrdFld2 must now precede OrdFld1 in the form outline:\n%s" % text


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_reorder_before_sibling_persists_to_disk():
    # 'before:<sibling>' lands the moved field at the sibling's index; verify it persists to .form.
    _seed_form_field("BefAttrA", "BefFldA")
    _seed_form_field("BefAttrB", "BefFldB")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.BefFldB",
        "properties": [{"name": "position", "value": "before:BefFldA"}],
    })
    assert_ok(r, "reorder BefFldB before BefFldA")
    assert r.structured.get("persisted") is True, \
        "the move must force-export the .form to disk: %r" % (r.structured,)
    poll_diff_contains("BefFldB", ctx="the reordered field must remain in the .form on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_field_back_to_form_root():
    # Field inside a group, then move it back to the form root by naming the form as the parent.
    _seed_form_group("BackGrp")
    _seed_form_attribute("BackAttr")
    cr = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.BackFld",
        "properties": [{"name": "dataPath", "value": "BackAttr"}, {"name": "parent", "value": "BackGrp"}]})
    # create_metadata may not accept 'parent' at creation; if not, fall back to creating then moving in.
    if cr.is_error:
        cr = call("create_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.BackFld",
            "properties": [{"name": "dataPath", "value": "BackAttr"}]})
        assert_ok(cr, "seed field at root")
        wait_for_project_ready()
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.BackFld",
            "properties": [{"name": "parent", "value": "BackGrp"}]}), "move field into group")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.BackFld",
        "properties": [{"name": "parent", "value": "ItemForm"}],
    })
    assert_ok(r, "move the field back to the form root")
    assert "form root" in (r.structured.get("destination") or ""), \
        "destination must report the form root: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_group_into_own_descendant_rejected():
    # A group cannot be moved into a group nested inside itself (a containment cycle).
    _seed_form_group("OuterGrp")
    inner = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.InnerGrp",
        "properties": [{"name": "parent", "value": "OuterGrp"}]})
    if inner.is_error:
        inner = call("create_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.InnerGrp"})
        assert_ok(inner, "seed inner group")
        wait_for_project_ready()
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.InnerGrp",
            "properties": [{"name": "parent", "value": "OuterGrp"}]}), "nest inner under outer")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.OuterGrp",
        "properties": [{"name": "parent", "value": "InnerGrp"}],
    })
    e = assert_error(r, "move group into its own descendant")
    assert_error_quality(e, suggests=["itself", "descendant"],
                         ctx="moving a group into its own descendant is a clean cycle error")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_missing_item_is_error():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.NoSuchFld_zz",
        "properties": [{"name": "position", "value": "first"}],
    })
    e = assert_error(r, "move a missing item")
    assert_error_quality(e, names=["NoSuchFld_zz"], suggests=["not found", "get_metadata_details"],
                         ctx="moving a non-existent item is a clean, actionable error")
    assert_no_diff("a rejected move must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_missing_target_group_is_error():
    _seed_form_field("TgtAttr", "TgtFld")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.TgtFld",
        "properties": [{"name": "parent", "value": "NoSuchGroup_zz"}],
    })
    e = assert_error(r, "move into a missing group")
    assert_error_quality(e, names=["NoSuchGroup_zz"], suggests=["not found"],
                         ctx="a missing target group is a clean error")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_cannot_be_mixed_with_other_properties():
    # A structural move must not be combined with an ordinary property change in one call.
    _seed_form_field("MixAttr", "MixFld")
    # The SEEDING legitimately dirties the tree (create_metadata force-exports the .form), so a
    # plain assert_no_diff would flag the setup, not the rejected call. Snapshot after seeding
    # and assert the rejected mixed call added NOTHING on top (verified live: the mix rejection
    # happens before any BM mutation, so the diff is byte-identical before/after the call).
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.MixFld",
        "properties": [{"name": "position", "value": "first"},
                       {"name": "visible", "value": False}],
    })
    e = assert_error(r, "move mixed with a property change")
    assert_error_quality(e, suggests=["cannot be combined", "separate call"],
                         ctx="a move cannot be mixed with a property change")
    assert_tree_unchanged(before, "a rejected mixed move must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_move_on_form_attribute_is_rejected():
    # 'parent'/'position' address a form ITEM only - a form ATTRIBUTE is not positioned.
    _seed_form_attribute("NoPosAttr")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.NoPosAttr",
        "properties": [{"name": "position", "value": "first"}],
    })
    e = assert_error(r, "position on a form attribute")
    assert_error_quality(e, suggests=["form ITEM", "not positioned"],
                         ctx="a form attribute cannot be positioned")


# ──────────────────────────────────────────────────────────────────────────────
# Happy / negative — REBIND a form event handler's procedure and re-point a
# button at another form command. Binding the handler / creating the button is
# create_metadata's job; modify_metadata only REBINDS the existing link.
# Fixture: Catalog.Catalog has a managed form "ItemForm".
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_item_level_handler_procedure_roundtrip():
    # Create a bound field + an item-level OnChange handler (procedure Proc1) via create_metadata, then
    # REBIND the handler's procedure to Proc2 via modify_metadata; the new name lands on disk.
    _seed_form_field("RbAttr", "RbFld")
    cr = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.RbFld.Handler.OnChange",
        "properties": [{"name": "procedure", "value": "RbProc1"}]})
    assert_ok(cr, "bind the OnChange handler to RbProc1")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.RbFld.Handler.OnChange",
        "properties": [{"name": "procedure", "value": "RbProc2"}],
    })
    assert_ok(r, "rebind the handler procedure to RbProc2")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the rebind must force-export the .form to disk: %r" % (r.structured,)
    poll_diff_contains("RbProc2", ctx="the new handler procedure name must land in the .form on disk")
    assert_not_contains(diff(), "RbProc1", "the old procedure name must be replaced on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_form_command_action_procedure_roundtrip():
    # Issue #628: the route both refusals name - modify_metadata on '...Command.<C>.Handler.Action'
    # with a 'procedure' property - really re-points a command's action at another procedure. No other
    # test rebinds a command action, so this proves the advertised route end to end.
    cmd = "RbActCmd"
    handler_fqn = "Catalog.Catalog.Form.ItemForm.Command.%s.Handler.Action" % cmd
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd}),
        "seed form command")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": handler_fqn,
        "properties": [{"name": "procedure", "value": "RbActOld"}]}),
        "bind the command's action to RbActOld")
    wait_for_project_ready()
    poll_disk_contains(_ITEM_FORM, "RbActOld", ctx="the first binding must reach disk")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": handler_fqn,
        "properties": [{"name": "procedure", "value": "RbActNew"}]})
    assert_ok(r, "rebind the command's action to RbActNew")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert r.structured.get("applied") == ["procedure"], \
        "the rebind must report procedure as applied: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the rebind must force-export the .form to disk: %r" % (r.structured,)
    form_text = poll_disk_contains(_ITEM_FORM, "RbActNew",
                                   ctx="the new action procedure must land in the .form on disk")
    assert_not_contains(form_text, "RbActOld", "the old action procedure must be replaced on disk")
    details = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(details, "read the form structure back")
    assert_contains(details.text, "RbActNew",
                    "the Commands table must show the rebound action handler")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_handler_other_property_in_same_call_rejected():
    # A handler FQN accepts only the 'procedure' rebind; mixing another property is refused.
    _seed_form_field("RbMixAttr", "RbMixFld")
    assert_ok(call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.RbMixFld.Handler.OnChange",
        "properties": [{"name": "procedure", "value": "RbMixProc1"}]}), "bind OnChange")
    wait_for_project_ready()
    r = call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Field.RbMixFld.Handler.OnChange",
        "properties": [{"name": "title", "value": "x"}],
    })
    e = assert_error(r, "non-procedure property on a handler FQN")
    assert_error_quality(e, suggests=["procedure", "create_metadata", "delete_metadata"],
                         ctx="only the procedure rebind is supported on a handler FQN")


def _seed_button_and_command(btn, cmd):
    """Seed a form command + a button bound to it (the button needs an existing command)."""
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd}),
        "seed form command " + cmd)
    wait_for_project_ready()
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "command", "value": cmd}]}),
        "seed button %s bound to %s" % (btn, cmd))
    wait_for_project_ready()


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_button_command_roundtrip():
    # Create a button bound to command Cmd1, create a second command Cmd2, then RE-POINT the button at
    # Cmd2 via modify_metadata.
    _seed_button_and_command("RbBtn", "RbCmd1")
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.RbCmd2"}),
        "seed the second command")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button.RbBtn",
        "properties": [{"name": "command", "value": "RbCmd2"}],
    })
    assert_ok(r, "re-point the button at RbCmd2")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert "command" in (r.structured.get("applied") or []), "command must be applied: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the rebind must force-export the .form to disk: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_button_to_missing_command_is_error():
    _seed_button_and_command("RbMissBtn", "RbMissCmd1")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button.RbMissBtn",
        "properties": [{"name": "command", "value": "NoSuchCmd_zz"}],
    })
    e = assert_error(r, "re-point a button at a missing command")
    assert_error_quality(e, names=["NoSuchCmd_zz"], suggests=["not found", "create_metadata"],
                         ctx="a missing form command is a clean, actionable error")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_rebind_button_command_mixed_with_other_property_rejected():
    # A 'command' rebind cannot be combined with an ordinary property change in one call.
    _seed_button_and_command("RbMixBtn", "RbMixCmd")
    # The SEEDING dirties the tree (the .form is force-exported), so snapshot after it and
    # assert the rejected mixed call changed NOTHING on top (same rationale as the mixed-move
    # test above: the rebind branch rejects the mix before any BM mutation).
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button.RbMixBtn",
        "properties": [{"name": "command", "value": "RbMixCmd"},
                       {"name": "title", "value": "x", "language": "en"}],
    })
    e = assert_error(r, "command rebind mixed with a property change")
    assert_error_quality(e, suggests=["cannot be combined", "separate call"],
                         ctx="a button command rebind cannot be mixed with a property change")
    assert_tree_unchanged(before, "a rejected mixed rebind must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# XDTO PACKAGE MEMBER editing (issue #183 stream 1) — an ObjectType-nested Property
# is addressed by 'XDTOPackage.<P>.ObjectType.<T>.Property.<N>' and takes the
# XDTO-specific vocabulary (type/lowerBound/upperBound/nillable/fixed/default) via
# XdtoWriter, not the generic mdclass reflection path. On disk the change lands in
# the package's own Package.xdto (confirmed live: <property name="Amount"
# type="xs:decimal" lowerBound="0" nillable="true"/>), sibling to the
# XDTOPackage's own .mdo (which carries only <namespace>).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_xdto_object_type_property():
    pkg, obj, prop = "E2EXdtoMod", "Doc", "Amount"
    pkg_fqn = "XDTOPackage." + pkg
    ns = "http://example.org/e2e/%s" % pkg
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": pkg_fqn, "targetNamespace": ns}), "seed the XDTO package")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": pkg_fqn + ".ObjectType." + obj}),
              "seed the ObjectType " + obj)
    wait_for_project_ready()
    prop_fqn = pkg_fqn + ".ObjectType.%s.Property.%s" % (obj, prop)
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": prop_fqn,
        "properties": [{"name": "type", "value": "string"}]}),
        "seed the Property %s (type=string)" % prop)
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": prop_fqn,
        "properties": [
            {"name": "type", "value": "decimal"},
            {"name": "lowerBound", "value": 0},
            {"name": "nillable", "value": True},
        ],
    })
    assert_ok(r, "modify the ObjectType-nested Property's type/lowerBound/nillable")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    applied = r.structured.get("applied") or []
    for f in ("type", "lowerBound", "nillable"):
        assert f in applied, "%s must be in applied: %r" % (f, r.structured)
    assert r.structured.get("persisted") is True, \
        "the XDTO member change must force-export the package content to disk: %r" % (r.structured,)

    # ON-DISK: Package.xdto now carries the changed type + the new nillable flag, and the stale
    # xs:string type is gone (replaced, not left dangling alongside the new one). Package.xdto is a
    # brand-new UNTRACKED file (this test creates the whole package), so a plain `git diff` (tracked
    # files only) would never see it -- assert_diff_contains / poll_diff_contains cover untracked
    # files too; the "must NOT contain" check reads the file directly (read_disk) for the same reason.
    xdto_path = "src/XDTOPackages/%s/Package.xdto" % pkg
    poll_diff_contains('type="xs:decimal"',
                       ctx="the changed type must land as xs:decimal in Package.xdto on disk")
    assert_diff_contains('name="%s"' % prop,
                         ctx="the property's own name attribute must be present in the .xdto diff")
    assert_diff_contains('nillable="true"',
                         ctx="the nillable=true flag must land in Package.xdto on disk")
    assert_not_contains(read_disk(xdto_path), 'type="xs:string"',
                        "the old xs:string type must be replaced, not left dangling")

    # MODEL read-back: a direct property read shows Amount's new type/nillable.
    d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [prop_fqn]})
    assert_ok(d, "get_metadata_details read-back on the modified property")
    row = next((ln for ln in d.text.splitlines() if ln.strip().startswith("| " + prop + " |")), None)
    assert row is not None, "the %s property row must be listed in the read-back: %r" % (prop, d.text[:800])
    assert_contains(row, "decimal", "the read-back row must show the new decimal type")
    assert_contains(row, "true", "the read-back row must show nillable=true")

    # Negative: an unknown type token is neither an XSD builtin nor a same-package ObjectType name.
    before_bad = tree_snapshot()
    r2 = call("modify_metadata", {
        "projectName": PROJECT, "fqn": prop_fqn,
        "properties": [{"name": "type", "value": "NoSuchType_e2e"}],
    })
    e = assert_error(r2, "unknown XDTO type token")
    assert_error_quality(e, names=["NoSuchType_e2e"], suggests=["ObjectType", "XSD"],
                         ctx="an unrecognized type token names the bad value and explains the two valid forms")
    assert_tree_unchanged(before_bad, "a rejected type set must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# Happy — form GROUP layout props that live under <extInfo> (UsualGroupExtInfo):
# the grouping `group` enum + the `united` flag are NOT on the group element but
# on its nested UsualGroupExtInfo. modify_metadata resolves / creates that extInfo
# holder reflectively and routes the eSet there (issue #235). A mixed direct +
# extInfo batch routes each property to its correct holder in one transaction.
# Fixture: Catalog.Catalog has a managed form "ItemForm".
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_group_extinfo_layout_props():
    # Set a UsualGroup's grouping (`group`) + `united` flag: both live on the group's nested
    # UsualGroupExtInfo, so the tool must create / reuse that extInfo holder and land the values there.
    _seed_form_group("ExtGrp")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.ExtGrp",
        "properties": [
            # "Vertical" (not the enum default "Horizontal", which EMF omits from disk as eIsSet==false).
            {"name": "group", "value": "Vertical"},
            {"name": "united", "value": True},
        ],
    })
    assert_ok(r, "set a UsualGroup's group + united (extInfo layout props)")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    applied = r.structured.get("applied") or []
    for f in ("group", "united"):
        assert f in applied, "%s must be in applied: %r" % (f, r.structured)
    assert r.structured.get("persisted") is True, \
        "the extInfo change must force-export the .form to disk: %r" % (r.structured,)
    # The nested <extInfo xsi:type="form:UsualGroupExtInfo"> + the grouping value land in the .form.
    poll_diff_contains("UsualGroupExtInfo",
                       ctx="the nested extInfo (form:UsualGroupExtInfo) must land in the .form on disk")
    assert_contains(diff(), "<group>Vertical</group>",
                    "the group's Vertical grouping must land under <extInfo> on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_group_mixed_direct_and_extinfo_batch():
    # A single call mixing a DIRECT feature (visible, on the group element) with an extInfo feature
    # (group, on UsualGroupExtInfo) must apply each to its correct holder in ONE transaction: both land.
    _seed_form_group("MixExtGrp")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.MixExtGrp",
        "properties": [
            {"name": "visible", "value": False},        # direct feature on the group element
            {"name": "group", "value": "Vertical"},     # extInfo feature (UsualGroupExtInfo.group); non-default so it serializes
        ],
    })
    assert_ok(r, "mixed direct + extInfo batch on a UsualGroup")
    applied = r.structured.get("applied") or []
    for f in ("visible", "group"):
        assert f in applied, "%s must be in applied: %r" % (f, r.structured)
    # The extInfo grouping prop from the mixed batch reaches the created UsualGroupExtInfo holder.
    poll_diff_contains("<group>Vertical</group>",
                       ctx="the extInfo group prop from a mixed batch must land under <extInfo>")
    assert_contains(diff(), "UsualGroupExtInfo",
                    "the mixed batch must create the UsualGroupExtInfo holder for the extInfo prop")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_group_unknown_extinfo_property_lists_assignable():
    # An unknown property on a group is rejected with the now-EXTENDED assignable set (member ∪ extInfo),
    # so the error steers the caller to the real layout props that live under <extInfo>.
    _seed_form_group("BadExtGrp")
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group.BadExtGrp",
        "properties": [{"name": "definitelyNotAGroupProp_zz", "value": "x"}],
    })
    e = assert_error(r, "unknown group property")
    assert_error_quality(e, names=["definitelyNotAGroupProp_zz"],
                         suggests=["not assignable", "Assignable properties"],
                         ctx="an unknown group property lists the assignable set incl. the extInfo props")


# ──────────────────────────────────────────────────────────────────────────────
# Happy / negative — MEMBER references: a DataProcessor's `defaultForm` (issue #262 P2b) and a
# Command's `group` (issue #262 P3). Both were previously unsettable via modify_metadata:
#   - defaultForm resolved as REFERENCE|BasicForm but the resolver only walked mdclass TOP objects /
#     children (no "Form" token), so ANY defaultForm value failed with "was not found".
#   - group was excluded from the assignable set entirely (BasicCommand.group is declared against
#     the mcore CommandGroup interface, which the generic MdObject-subtype filter missed).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_default_form_by_full_member_fqn():
    # Seed a DataProcessor + an owned form, then set defaultForm by the full
    # 'Type.Name.Form.FormName' member FQN - the exact shape the issue reporter had to hand-edit.
    dp, form = "E2EMdDefFormDp", "E2EMdDefForm"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Form.%s" % (dp, form)}),
              "seed the owned form")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "DataProcessor." + dp,
        "properties": [{"name": "defaultForm",
                        "value": "DataProcessor.%s.Form.%s" % (dp, form)}],
    })
    assert_ok(r, "set defaultForm by the full Type.Name.Form.FormName FQN")
    assert "defaultForm" in (r.structured.get("applied") or []), \
        "defaultForm must be applied: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the defaultForm change must force-export the owner .mdo: %r" % (r.structured,)
    poll_diff_contains("<defaultForm>DataProcessor.%s.Form.%s</defaultForm>" % (dp, form),
                       ctx="the defaultForm reference must land in the owner .mdo")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_default_form_by_short_name_shorthand():
    # A bare short form Name (no dots) resolves as shorthand for a form owned by the SAME
    # DataProcessor being modified.
    dp, form = "E2EMdDefFormShDp", "E2EMdDefFormSh"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Form.%s" % (dp, form)}),
              "seed the owned form")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "DataProcessor." + dp,
        "properties": [{"name": "defaultForm", "value": form}],
    })
    assert_ok(r, "set defaultForm by the short form Name")
    assert "defaultForm" in (r.structured.get("applied") or []), \
        "defaultForm must be applied: %r" % (r.structured,)
    poll_diff_contains("<defaultForm>DataProcessor.%s.Form.%s</defaultForm>" % (dp, form),
                       ctx="the short-name defaultForm must resolve to the full FQN on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_printed_default_form_value_is_writable():
    # The Current value of one form property goes back into other form properties verbatim.
    fqn = "Catalog.Catalog"
    _assert_assignable_current(fqn, "defaultObjectForm", "REFERENCE", "Catalog.Catalog.Form.ItemForm")
    printed = _assignable_row(fqn, "defaultObjectForm").split("|")[3].strip()
    for prop, value in (("defaultListForm", printed),
                        ("defaultChoiceForm", "Справочник.Catalog.Форма.ItemForm")):
        r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                     "properties": [{"name": prop, "value": value}]})
        assert_ok(r, "set %s to %s" % (prop, value))
        assert prop in (r.structured.get("applied") or []), "%s must be applied: %r" % (prop, r.structured)
        poll_diff_contains("<%s>%s</%s>" % (prop, printed, prop), ctx="%s must reach the owner .mdo" % prop)
        _assert_assignable_current(fqn, prop, "REFERENCE", printed)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_default_form_to_nonexistent_form_is_error():
    dp = "E2EMdDefFormBadDp"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    # Snapshot AFTER the (legitimate) seed dirt: the REJECTED set below must add NOTHING on top
    # (a plain assert_no_diff would false-fail on the seeded DataProcessor itself).
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "DataProcessor." + dp,
        "properties": [{"name": "defaultForm",
                        "value": "DataProcessor.%s.Form.NoSuchForm_zz" % dp}],
    })
    e = assert_error(r, "defaultForm set to a nonexistent form")
    assert_error_quality(e, names=["NoSuchForm_zz"],
                         ctx="an unresolvable defaultForm target is a clean, actionable error")
    assert_tree_unchanged(before, "a rejected defaultForm set must change nothing")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_command_group_reference():
    # Seed a DataProcessor + a command + a CommandGroup, then set the command's group by FQN.
    dp, cmd, grp = "E2EMdGroupDp", "E2EMdGroupCmd", "E2EMdCmdGroup"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Command.%s" % (dp, cmd)}),
              "seed the command")
    wait_for_project_ready()
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommandGroup." + grp}),
              "seed the command group")
    wait_for_project_ready()

    fqn = "DataProcessor.%s.Command.%s" % (dp, cmd)
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "group", "value": "CommandGroup." + grp}],
    })
    assert_ok(r, "set the command's group")
    assert "group" in (r.structured.get("applied") or []), "group must be applied: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the group change must force-export the owner .mdo: %r" % (r.structured,)
    poll_diff_contains("<group>CommandGroup.%s</group>" % grp,
                       ctx="the command's group reference must land in the owner .mdo")
    # The Commands table names the group by its FQN, not by its objectBelonging (Native).
    for full, cell in _commands_group_cells("DataProcessor." + dp, cmd).items():
        assert cell == "CommandGroup." + grp, \
            "the Commands table (full=%s) must show the configuration group, got %r" % (full, cell)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_command_group_is_assignable_and_listed():
    # get_metadata_details(assignable:true) on a command must list 'group' as a REFERENCE - it was
    # previously excluded from the assignable set entirely.
    dp, cmd = "E2EMdGroupListDp", "E2EMdGroupListCmd"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Command.%s" % (dp, cmd)}),
              "seed the command")
    wait_for_project_ready()

    text = _assignable_text("DataProcessor.%s.Command.%s" % (dp, cmd))
    assert_contains(text, "group", "the command's group must be listed as assignable")
    group_row = None
    for line in text.splitlines():
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if cells and cells[0] == "group":
            group_row = cells
            break
    assert group_row is not None, "the assignable table must have a 'group' row: %r" % (text[:600],)
    assert len(group_row) >= 2 and group_row[1] == "REFERENCE", \
        "group's row must report the REFERENCE kind, got %r: %r" % (group_row, text[:600])
    # Allowed names both forms modify_metadata takes, not the bare interface name (issue #733),
    # as inline code so a Markdown renderer does not swallow <Name> as an HTML tag.
    allowed = group_row[3] if len(group_row) >= 4 else ""
    assert "`CommandGroup.<Name>`" in allowed and "ActionsPanelTools" in allowed, \
        "group's Allowed cell must name both addressable forms, got %r" % (group_row,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_command_group_to_nonexistent_group_is_error():
    dp, cmd = "E2EMdGroupBadDp", "E2EMdGroupBadCmd"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Command.%s" % (dp, cmd)}),
              "seed the command")
    wait_for_project_ready()
    # Snapshot AFTER the seed dirt (see the defaultForm error test above for the rationale).
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "DataProcessor.%s.Command.%s" % (dp, cmd),
        "properties": [{"name": "group", "value": "CommandGroup.NoSuchGroup_e2e"}],
    })
    e = assert_error(r, "group set to a nonexistent CommandGroup")
    # ONE merged not-found hint naming BOTH addressable forms - the 'CommandGroup.<Name>' FQN of a
    # configuration group and the bare name of a platform STANDARD group - plus the standard names
    # themselves, so the caller can copy one straight out of the refusal (issue #508).
    assert_error_quality(e, names=["CommandGroup.NoSuchGroup_e2e"],
                         suggests=["CommandGroup.<Name>", "STANDARD command group",
                                   "ActionsPanelTools"],
                         ctx="an unresolvable command group is a clean, actionable error naming both forms")
    assert "not supported here" not in (e or ""), \
        "the retired 'not supported here' claim must be gone: %r" % (e,)
    assert_tree_unchanged(before, "a rejected group set must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# issue #508 — a command's `group` also takes a platform STANDARD command group
#
# A StandardCommandGroup is not an MdObject and has no FQN: it is addressed by its bare identifier,
# in English (`ActionsPanelTools`) or the platform's own Russian `nameRu` identifier (see
# _ACTIONS_PANEL_TOOLS_RU below), NOT the localized UI caption. Whichever is sent, the platform
# stores the ENGLISH name in the .mdo - which is what these tests assert on disk.
# ──────────────────────────────────────────────────────────────────────────────

#: The Russian `nameRu` identifier of the ActionsPanelTools standard command group.
_ACTIONS_PANEL_TOOLS_RU = "\u041f\u0430\u043d\u0435\u043b\u044c\u0414\u0435\u0439\u0441" \
                          "\u0442\u0432\u0438\u0439\u0421\u0435\u0440\u0432\u0438\u0441"


def _seed_command(dp, cmd):
    """Seeds a DataProcessor and one command on it, and returns the command's FQN."""
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DataProcessor." + dp}),
              "seed the owning DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": PROJECT, "fqn": "DataProcessor.%s.Command.%s" % (dp, cmd)}),
              "seed the command")
    wait_for_project_ready()
    return "DataProcessor.%s.Command.%s" % (dp, cmd)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_command_group_to_standard_group_english():
    fqn = _seed_command("E2EMdStdGrpDp", "E2EMdStdGrpCmd")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "group", "value": "ActionsPanelTools"}],
    })
    assert_ok(r, "set the command's group to a platform STANDARD group by its English name")
    assert "group" in (r.structured.get("applied") or []), \
        "group must be applied: %r" % (r.structured,)
    assert r.structured.get("persisted") is True, \
        "the group change must force-export the owner .mdo: %r" % (r.structured,)
    poll_diff_contains("<group>ActionsPanelTools</group>",
                       ctx="the platform writes a standard group by its bare English name")

    # Read back through the ASSIGNABLE surface - the one MetadataPropertyIntrospector renders.
    text = _assignable_text(fqn)
    group_row = None
    for line in text.splitlines():
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if cells and cells[0] == "group":
            group_row = cells
            break
    assert group_row is not None, "the assignable table must have a 'group' row: %r" % (text[:600],)
    assert len(group_row) >= 3 and group_row[2] == "ActionsPanelTools", \
        "the reader must show the standard group that was just written, got %r: %r" \
        % (group_row, text[:600])
    # The Commands table names it the same way, not by the ActionsPanel category every group of
    # that panel shares (issue #733).
    for full, cell in _commands_group_cells("DataProcessor.E2EMdStdGrpDp", "E2EMdStdGrpCmd").items():
        assert cell == "ActionsPanelTools", \
            "the Commands table (full=%s) must show the standard group, got %r" % (full, cell)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_command_group_to_standard_group_russian():
    fqn = _seed_command("E2EMdStdGrpRuDp", "E2EMdStdGrpRuCmd")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "group", "value": _ACTIONS_PANEL_TOOLS_RU}],
    })
    assert_ok(r, "set the command's group by the Russian nameRu identifier")
    assert "group" in (r.structured.get("applied") or []), \
        "group must be applied: %r" % (r.structured,)
    # The Russian identifier addresses the SAME group; the platform stores the English name.
    poll_diff_contains("<group>ActionsPanelTools</group>",
                       ctx="the Russian identifier must land as the English name on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_set_command_group_to_unknown_bare_name_is_error():
    fqn = _seed_command("E2EMdStdGrpBadDp", "E2EMdStdGrpBadCmd")
    # Snapshot AFTER the seed dirt (see the defaultForm error test above for the rationale).
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "group", "value": "NotAGroupAtAll"}],
    })
    e = assert_error(r, "group set to a bare name that is neither an FQN nor a standard group")
    assert_error_quality(e, names=["NotAGroupAtAll"],
                         suggests=["CommandGroup.<Name>", "STANDARD command group",
                                   "ActionsPanelTools"],
                         ctx="an unknown bare group name is refused with BOTH accepted forms")
    assert _ACTIONS_PANEL_TOOLS_RU in (e or ""), \
        "the refusal must list the Russian identifiers too - they are discoverable nowhere else: %r" % (e,)
    assert_tree_unchanged(before, "a rejected group set must change nothing")


# ──────────────────────────────────────────────────────────────────────────────
# UX — extension-adopt hint on an unresolved reference (issue #262 "Мелочь")
#
# Inside an EXTENSION project, a reference to a BASE-configuration object that has NOT been
# adopted correctly fails to resolve (the extension's own model does not see it) - but the plain
# "Cannot resolve the reference target" error gave no clue an adopt might fix it. Seed a fresh BASE
# catalog (never adopted by TESTS_PROJECT), then reference it from a `type` property set on the
# EXTENSION project: the error must keep the sentinel substring AND append the adopt hint.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_extension_unresolved_ref_gets_adopt_hint():
    not_adopted = "E2EMdP4NotAdopted"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + not_adopted}),
              "seed a base catalog that TESTS_PROJECT never adopts")
    wait_for_project_ready()
    # Seed an EXTENSION-OWN object + attribute (the fixture's extension does not adopt the base
    # catalog's members, so targeting an adopted member dies with Node-not-found before the
    # reference resolution even runs). The un-adopted BASE catalog is then referenced from the
    # extension-own attribute's type - exactly the #262 UX case.
    ext_dp = "E2EMdP4ExtDp"
    assert_ok(call("create_metadata",
                   {"projectName": TESTS_PROJECT, "fqn": "DataProcessor." + ext_dp}),
              "seed an extension-own DataProcessor")
    wait_for_project_ready()
    assert_ok(call("create_metadata",
                   {"projectName": TESTS_PROJECT,
                    "fqn": "DataProcessor.%s.Attribute.Ref1" % ext_dp}),
              "seed an extension-own attribute")
    wait_for_project_ready()
    before = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": TESTS_PROJECT,
        "fqn": "DataProcessor.%s.Attribute.Ref1" % ext_dp,
        "properties": [{"name": "type",
                        "value": {"types": [{"kind": "Ref", "ref": "Catalog." + not_adopted}]}}],
    })
    e = assert_error(r, "unresolved ref inside an extension project")
    assert_error_quality(
        e, names=["Cannot resolve the reference target"], suggests=["adopt_metadata_object"],
        ctx="an unresolved ref inside an extension must keep the sentinel AND hint at adopt_metadata_object")
    assert_tree_unchanged(before, "a rejected type set must change nothing on the base project")


# ──────────────────────────────────────────────────────────────────────────────
# Method-reference guard — a ScheduledJob.methodName / an EventSubscription.handler must
# reference an EXISTING, Exported, Server-side CommonModule method (maintainer report on PR
# #292: an AI bound a job's methodName at a function it had not created yet; EDT accepted it
# silently and update_database later failed with an opaque "no such function"). Fixture
# CommonModule.Calc.Add ("Функция Add(A, B) Экспорт" in a <server>true</server> module) is the
# live-verified happy-path target; each negative test seeds its own fresh module/job/subscription
# so it never perturbs the shared Calc/OK/Error fixtures other tests depend on.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_accepts_existing_exported_server_method():
    job = "E2EMrvJobOk"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": "Calc.Add"}],
    })
    assert_ok(r, "bind methodName to the existing exported server method Calc.Add")
    assert r.structured.get("action") == "modified", "must report modified: %r" % (r.structured,)
    assert "methodName" in (r.structured.get("applied") or []), \
        "methodName must be applied: %r" % (r.structured,)
    # The EXACT stored form, not a substring of it. A bare "Calc.Add" is accepted as INPUT and
    # normalized to the platform's three-segment form; the short form serialized verbatim is what
    # made an extension unloadable ("reference to an unknown method"). Asserting the substring
    # "Calc.Add" is what let that ship - it matches both spellings.
    poll_diff_contains("<methodName>CommonModule.Calc.Add</methodName>",
                       ctx="the methodName must land in the .mdo in the platform's stored form")
    assert "<methodName>Calc.Add</methodName>" not in diff(), \
        "the short form must never reach the .mdo: %s" % diff()[:500]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_missing_module_is_error():
    job = "E2EMrvJobNoMod"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": "E2EMrvNoSuchModule.Foo"}],
    })
    e = assert_error(r, "methodName referencing a non-existent CommonModule")
    assert_error_quality(e, names=["E2EMrvNoSuchModule"],
                         suggests=["get_metadata_objects"],
                         ctx="a missing module must be named with a discovery hint")
    assert_tree_unchanged(before, "a rejected methodName must not touch the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_missing_method_is_error():
    job = "E2EMrvJobNoMethod"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": "Calc.E2EMrvNoSuchMethod"}],
    })
    e = assert_error(r, "methodName referencing a method that does not exist in an existing module")
    # The error must name the missing method + point at the fix: create it first, THEN bind it
    # (the exact maintainer-requested order-forcing behaviour).
    assert_error_quality(e, names=["E2EMrvNoSuchMethod", "Calc"],
                         suggests=["write_module_source"],
                         ctx="a missing method must be named with a create-it-first hint")
    assert_tree_unchanged(before, "a rejected methodName must not touch the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_not_exported_is_error():
    module = "E2EMrvNoExpMod"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + module}),
              "seed a fresh (default Server-kind) CommonModule")
    wait_for_project_ready()
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, "fqn": "CommonModule." + module, "moduleType": "Module",
        "mode": "create",
        "source": "Procedure Foo()\nEndProcedure\n",
    }), "seed a NON-exported procedure")
    wait_for_project_ready()

    job = "E2EMrvJobNoExp"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": module + ".Foo"}],
    })
    e = assert_error(r, "methodName referencing a non-exported method")
    assert_error_quality(e, names=["Foo", module], suggests=["Export"],
                         ctx="a non-exported method must be rejected naming the Export fix")
    assert_tree_unchanged(before, "a rejected methodName must not touch the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_non_server_module_is_error():
    module = "E2EMrvNotSrvMod"
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": "CommonModule." + module,
        "commonModuleKind": "ClientManaged",
    }), "seed a CLIENT (non-server) CommonModule")
    wait_for_project_ready()
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, "fqn": "CommonModule." + module, "moduleType": "Module",
        "mode": "create",
        "source": "Procedure Foo() Export\nEndProcedure\n",
    }), "seed an EXPORTED procedure on the non-server module")
    wait_for_project_ready()

    job = "E2EMrvJobNotSrv"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": module + ".Foo"}],
    })
    e = assert_error(r, "methodName referencing an exported method in a non-server module")
    assert_error_quality(e, names=[module], suggests=["Server"],
                         ctx="a non-server module must be rejected naming the Server fix")
    assert_tree_unchanged(before, "a rejected methodName must not touch the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_no_dot_is_error():
    job = "E2EMrvJobNoDot"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": "JustAName"}],
    })
    e = assert_error(r, "methodName with no dot")
    assert_error_quality(e, names=["JustAName"], suggests=["Module", "Method"],
                         ctx="a value with no dot must explain the expected Module.Method shape")
    assert_tree_unchanged(before, "a rejected methodName must not touch the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_scheduled_job_method_name_empty_value_skips_the_guard():
    # An EMPTY value is NOT validated by the method-reference guard (it only fires for a
    # non-empty binding) - modify_metadata's PRE-EXISTING, unrelated generic-STRING policy is
    # that an empty value never "clears" a property (see requireValueError: "does not clear a
    # property on an empty value"). So the call still errors, but it must be THAT generic
    # error, never a method-reference one (no "Export"/"Server"/"not found in CommonModule"),
    # proving the guard was skipped rather than firing on the empty value.
    job = "E2EMrvJobEmpty"
    fqn = "ScheduledJob." + job
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "methodName", "value": ""}],
    })
    e = assert_error(r, "an empty methodName value")
    assert_error_quality(e, suggests=["non-empty"],
                         ctx="an empty value must hit the generic non-empty-value error")
    assert "CommonModule" not in e, \
        "an empty value must NOT be routed through the method-reference guard: %r" % (e,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_event_subscription_handler_accepts_existing_exported_server_method():
    sub = "E2EMrvSubOk"
    fqn = "EventSubscription." + sub
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "handler", "value": "CommonModule.Calc.Add"}],
    })
    assert_ok(r, "bind handler to the existing exported server method CommonModule.Calc.Add")
    assert "handler" in (r.structured.get("applied") or []), \
        "handler must be applied: %r" % (r.structured,)
    poll_diff_contains("Calc.Add", ctx="the handler must land in the EventSubscription .mdo on disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_event_subscription_handler_missing_method_is_error():
    sub = "E2EMrvSubNoMethod"
    fqn = "EventSubscription." + sub
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    before = tree_snapshot()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "handler", "value": "CommonModule.Calc.E2EMrvSubNoSuchMethod"}],
    })
    e = assert_error(r, "handler referencing a method that does not exist")
    assert_error_quality(e, names=["E2EMrvSubNoSuchMethod", "Calc"], suggests=["write_module_source"],
                         ctx="a missing handler method must be named with a create-it-first hint")
    assert_tree_unchanged(before, "a rejected handler must not touch the project")


# ----------------------------------------------------------------------------
# XDTO NAMESPACE CASCADE - changing a package namespace must rewrite every OTHER
# package that references the old namespace (imports + QNames), or the rename
# silently breaks the REFERENCING package, not the renamed one.
# ----------------------------------------------------------------------------

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_xdto_namespace_change_cascades_into_referencing_package():
    """The maintainer case, end-to-end: package P is authored via MCP; package Q -
    planted straight on the fixture path, because imports are not authorable through
    MCP - IMPORTS P namespace and types a property into it. Renaming P namespace
    must (a) report the propagation, (b) rewrite Q import AND the property QName
    on disk with no trace of the old namespace, and (c) rewrite P own same-package
    references. kind=write-metadata reverts the fixture afterwards."""
    old_ns = "http://e2e/casc-old"
    new_ns = "http://e2e/casc-new"
    p_fqn = "XDTOPackage.E2ECascP"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": p_fqn, "targetNamespace": old_ns})
    assert_ok(r, "seed " + p_fqn)
    r = call("create_metadata", {"projectName": PROJECT, "fqn": p_fqn + ".ObjectType.Src"})
    assert_ok(r, "seed ObjectType Src")
    r = call("create_metadata", {"projectName": PROJECT, "fqn": p_fqn + ".ObjectType.User"})
    assert_ok(r, "seed ObjectType User")
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": p_fqn + ".ObjectType.User.Property.Link",
        "properties": [{"name": "type", "value": "Src"}]})
    assert_ok(r, "seed the self-referencing property")
    wait_for_project_ready()

    # Plant the REFERENCING package Q on disk (mdo + content importing P namespace).
    q_dir = os.path.join(PROJECT_DIR, "src", "XDTOPackages", "E2ECascQ")
    os.makedirs(q_dir, exist_ok=True)
    mdo_lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<mdclass:XDTOPackage xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass" uuid="%s">' % uuid.uuid4(),
        '  <name>E2ECascQ</name>',
        '  <namespace>http://e2e/casc-q</namespace>',
        '</mdclass:XDTOPackage>',
        "",
    ]
    with open(os.path.join(q_dir, "E2ECascQ.mdo"), "w", encoding="utf-8") as f:
        f.write("\n".join(mdo_lines))
    xdto_lines = [
        '<package xmlns="http://v8.1c.ru/8.1/xdto" xmlns:xs="http://www.w3.org/2001/XMLSchema" '
        'xmlns:d3p1="%s" targetNamespace="http://e2e/casc-q">' % old_ns,
        '<import namespace="%s"/>' % old_ns,
        '<objectType name="UsesP">',
        '<property name="Link" type="d3p1:Src"/>',
        '</objectType>',
        '</package>',
        "",
    ]
    with open(os.path.join(q_dir, "Package.xdto"), "w", encoding="utf-8") as f:
        f.write("\n".join(xdto_lines))
    cfg_path = os.path.join(PROJECT_DIR, "src", "Configuration", "Configuration.mdo")
    with open(cfg_path, encoding="utf-8") as f:
        cfg = f.read()
    anchor = "<xDTOPackages>XDTOPackage.E2ECascP</xDTOPackages>"
    if anchor not in cfg:
        raise AssertionError("setup failed: %s not registered in Configuration.mdo" % p_fqn)
    with open(cfg_path, "w", encoding="utf-8") as f:
        f.write(cfg.replace(anchor,
            anchor + "\n  <xDTOPackages>XDTOPackage.E2ECascQ</xDTOPackages>", 1))
    # The planted files land OUTSIDE the Eclipse resource API. A Windows stand happens to pick
    # them up via auto-refresh, but the Linux CI runner does NOT (no native refresh hooks), so the
    # import must be DETERMINISTIC: clean_project re-imports the whole project from disk - the same
    # mechanism the harness itself uses in reset_model(). The MCP-created P was force-exported to
    # disk by its create, so it survives the re-import unchanged.
    wait_for_project_ready()
    r = clean_call({"projectName": PROJECT})
    assert_ok(r, "clean_project re-imports the planted referencing package from disk")
    wait_for_project_ready()
    # Belt-and-braces: POLL until Q's content is actually visible in the MODEL (the cascade walks
    # the model, not the disk; renaming before the import completes would see no referencer).
    import time as _time
    for _ in range(60):
        d = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["XDTOPackage.E2ECascQ"]})
        if not d.is_error and d.text and "UsesP" in d.text:
            break
        _time.sleep(2)
    else:
        raise AssertionError("setup failed: the planted E2ECascQ never became visible in the model")
    wait_for_project_ready()

    # The rename under test.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": p_fqn,
        "properties": [{"name": "namespace", "value": new_ns}]})
    assert_ok(r, "change the namespace of " + p_fqn)
    msg = (r.structured or {}).get("message", "")
    if "propagated" not in msg or "E2ECascQ" not in msg:
        raise AssertionError("the result must report the propagation to E2ECascQ: %r" % msg)

    # Ground truth on disk: Q import + property QName carry the NEW namespace only...
    # Wait on Q's OWN file, not on the diff: the new namespace lands in P's Package.xdto (its
    # targetNamespace) FIRST, so a diff-wide wait can release while Q is still being exported and the
    # read below then sees the pre-cascade content. That is a real CI failure, not a hypothetical.
    q_rel = "src/XDTOPackages/E2ECascQ/Package.xdto"
    poll_disk_contains(q_rel, "import namespace=" + chr(34) + new_ns + chr(34),
                       ctx="Q must be rewritten to the new namespace on disk")
    q_text = read_disk(q_rel)
    assert_contains(q_text, "import namespace=" + chr(34) + new_ns + chr(34),
        "Q import must point at the NEW namespace")
    if old_ns in q_text:
        raise AssertionError("no trace of the OLD namespace may remain in Q: %r" % q_text)
    # ...and P own content (targetNamespace + the self-reference QName) moved as one. P has its OWN
    # wait: the two packages are exported as separate files, so Q landing says nothing about P - a
    # CI run failed here with P still holding the old targetNamespace while Q was already rewritten.
    p_rel = "src/XDTOPackages/E2ECascP/Package.xdto"
    poll_disk_contains(p_rel, "targetNamespace=" + chr(34) + new_ns + chr(34),
                       ctx="P own targetNamespace must move on disk")
    p_text = read_disk(p_rel)
    assert_contains(p_text, "targetNamespace=" + chr(34) + new_ns + chr(34),
        "P own targetNamespace must move")
    if old_ns in p_text:
        raise AssertionError("P own self-reference must be rewritten too: %r" % p_text)


# ──────────────────────────────────────────────────────────────────────────────
# Localized properties must name a DECLARED locale — issue #298.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_rejects_a_localized_property_in_an_undeclared_locale():
    """Issue #298: modify_metadata accepted any 'language' code and stored the value under it, where
    nothing ever reads it. The fixture declares only 'en'."""
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Marchandises", "language": "fr_CA"}],
    })
    e = assert_error(r, "a localized property in an undeclared locale must be refused")
    assert_error_quality(e, names=["fr_CA"], suggests=["en"],
                         ctx="the error must name the bad code AND list what the configuration declares")
    assert_no_diff("a rejected localized write must not change the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_reports_the_locale_used_and_the_ones_still_untranslated():
    # Issue #298 parts 2-3. A second language is added, then the SAME property is translated into
    # it - proving the report is read from the object (a modify target may already carry other
    # translations), not guessed. The fixture's configuration is named in 'en' only, so that second
    # language is declared but NOT in use: it is not owed a translation, and writing into it is
    # flagged instead, so the agent asks the user before populating it.
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298FrOnModify"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298FrOnModify",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Goods", "language": "en"}],
    })
    assert_ok(r, "set the synonym in the first declared locale")
    assert r.structured.get("language") == "en", \
        "the result must echo the locale used: %r" % (r.structured,)
    assert r.structured.get("localesMissing") == [], \
        "a language the configuration is not translated into is not owed one: %r" % (r.structured,)
    assert "localeUnusedInConfiguration" not in r.structured, \
        "a write in the language the configuration DOES use must not be questioned: %r" % (r.structured,)
    wait_for_project_ready()

    r2 = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Marchandises", "language": "fr"}],
    })
    assert_ok(r2, "translate the same property into the second locale")
    assert r2.structured.get("localesMissing") == [], \
        "with every locale in USE translated the list must be empty: %r" % (r2.structured,)
    assert r2.structured.get("localeUnusedInConfiguration") is True, \
        "writing into a language the configuration does not use must be flagged: %r" % (r2.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_reports_the_locales_left_holding_the_previous_text():
    # The case the rule is really about: you RENAME a synonym in one language and the other
    # languages keep the old wording. They are not "missing" - they have a value - so only a
    # separate list can surface them.
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298StaleFr"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298StaleFr",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()

    # Both languages carry a synonym...
    for code, text in (("en", "Goods"), ("fr", "Marchandises")):
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog",
            "properties": [{"name": "synonym", "value": text, "language": code}]}),
            "seed the synonym in %s" % code)
        wait_for_project_ready()

    # ... and now only ONE of them is renamed: the other still says "Marchandises".
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Wares", "language": "en"}],
    })
    assert_ok(r, "rename the synonym in one language only")
    assert r.structured.get("localesStale") == ["fr"], \
        "the language left holding the previous text must be reported: %r" % (r.structured,)
    assert r.structured.get("localesMissing") == [], \
        "a language that HAS text is not missing one: %r" % (r.structured,)
    wait_for_project_ready()

    # Writing both in one call leaves nothing behind.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Items", "language": "en"},
                       {"name": "synonym", "value": "Articles", "language": "fr"}],
    })
    assert_ok(r, "translate both languages in the same call")
    assert "localesStale" not in r.structured, \
        "a language written by the same call is not stale: %r" % (r.structured,)
    wait_for_project_ready()

    # COMPLETING a translation is not the same as changing one: filling a language that was empty
    # leaves the others exactly as current as they were, so nothing went stale. (The attribute is
    # used here because its synonym has no text in either language yet.)
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute.Attribute",
        "properties": [{"name": "synonym", "value": "Titre", "language": "fr"}],
    })
    assert_ok(r, "fill in a language this property had no text in")
    assert "localesStale" not in r.structured, \
        "filling a missing translation must not make the others stale: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_rewriting_the_same_text_does_not_report_stale():
    # Idempotent rewrite: writing the EXACT SAME text again is not a replace - the other language's
    # translation still describes the current value, so it must not be reported stale (the old
    # behaviour flagged the other language on every rewrite, whatever the value - issue #298 review).
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298IdemStaleFr"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298IdemStaleFr",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()

    # Both languages carry a synonym...
    for code, text in (("en", "Goods"), ("fr", "Marchandises")):
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog",
            "properties": [{"name": "synonym", "value": text, "language": code}]}),
            "seed the synonym in %s" % code)
        wait_for_project_ready()

    # ... and now 'en' is written again with the IDENTICAL text: nothing actually changed, so 'fr'
    # still describes the current value and must not be flagged as stale.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Goods", "language": "en"}],
    })
    assert_ok(r, "rewrite the synonym with the identical text")
    # A positive signal FIRST: the localized-write report engine actually ran (not silently absent -
    # a broken/no-op report would also satisfy a bare "not in" check below).
    assert r.structured.get("language") == "en", \
        "the localized report must have run for this write: %r" % (r.structured,)
    assert "localesStale" not in r.structured, \
        "rewriting the SAME text must not mark the other language stale: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_putting_the_old_text_back_in_one_call_reports_nothing_stale():
    # A batch may write the same property and language more than once. What can make another
    # language out of date is where the value ENDS UP, not what it passed through: writing a new
    # name and then putting the original back leaves the property exactly as it was.
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298BackFr"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298BackFr",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()
    for code, text in (("en", "Goods"), ("fr", "Marchandises")):
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": "Catalog.Catalog",
            "properties": [{"name": "synonym", "value": text, "language": code}]}),
            "seed the synonym in %s" % code)
        wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "synonym", "value": "Wares", "language": "en"},
                       {"name": "synonym", "value": "Goods", "language": "en"}],
    })
    assert_ok(r, "change the synonym and put the original back in the same call")
    assert "localesStale" not in r.structured, \
        "the value ended where it started, so nothing behind it went stale: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_cross_property_locales_stale_are_reported_per_property():
    # Two DIFFERENT localized properties on the SAME form member: change 'title' in en and 'toolTip'
    # in fr in ONE call. Staleness is decided PER PROPERTY, so title's untouched 'fr' and toolTip's
    # untouched 'en' must BOTH surface. The old behaviour excluded every language the call touched
    # ANYWHERE (a project-wide set), which would wrongly hide both - title never touched fr, and
    # toolTip never touched en, so neither is "a language this call wrote".
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298CrossPropFr"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298CrossPropFr",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()

    fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    # Seed BOTH 'title' and 'toolTip' in BOTH languages first (get_metadata_details(assignable:true)
    # on this fqn lists 'toolTip' as its own LOCALIZED_STRING property, distinct from 'title').
    for code, title_text, tip_text in (("en", "Description", "Enter a description"),
                                        ("fr", "Description FR", "Entrez une description")):
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "title", "value": title_text, "language": code},
                           {"name": "toolTip", "value": tip_text, "language": code}]}),
            "seed title + toolTip in %s" % code)
        wait_for_project_ready()

    # One call: change 'title' in en AND 'toolTip' in fr, both to NEW values.
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "title", "value": "New description", "language": "en"},
                       {"name": "toolTip", "value": "Nouvelle description", "language": "fr"}],
    })
    assert_ok(r, "change title(en) and toolTip(fr) in the same call")
    assert r.structured.get("localesMissing") == [], \
        "every in-use language already has text for both properties: %r" % (r.structured,)
    stale = sorted(r.structured.get("localesStale") or [])
    assert stale == ["en", "fr"], \
        "title's untouched fr AND toolTip's untouched en must both be reported stale: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_without_a_localized_property_reports_no_locales():
    # The localized report belongs to a localized write: a plain scalar edit must not grow the
    # payload (its absence is what tells a caller no localized value was touched).
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog",
        "properties": [{"name": "comment", "value": "plain scalar edit"}],
    })
    assert_ok(r, "a scalar-only modify")
    assert "localesMissing" not in r.structured, \
        "a non-localized modify must not report locales: %r" % (r.structured,)
    assert "language" not in r.structured, \
        "a non-localized modify must not echo a locale: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_member_reports_the_locale_used_and_the_ones_still_untranslated():
    # A form member's title is a localized property, and that path builds its OWN result - it must
    # carry the same report as the mdclass path (issue #298).
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298FrOnFormMember"}),
              "add a second language to the configuration")
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Language.Z298FrOnFormMember",
                                       "properties": [{"name": "languageCode", "value": "fr"}]}),
              "give the second language its code")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.Description",
        "properties": [{"name": "title", "value": "Description", "language": "en"}],
    })
    assert_ok(r, "set a form field's title")
    assert r.structured.get("language") == "en",         "the form-member modify must echo the locale used: %r" % (r.structured,)
    assert r.structured.get("localesMissing") == [],         "the form-member modify must carry the report - empty, the second language is unused: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_form_member_rejects_a_title_in_an_undeclared_locale():
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Field.Description",
        "properties": [{"name": "title", "value": "Libellé", "language": "fr_CA"}],
    })
    e = assert_error(r, "a form-member title in an undeclared locale must be refused")
    assert_error_quality(e, names=["fr_CA"], suggests=["en"],
                         ctx="the form-member path must give the same actionable error")
    assert_no_diff("a rejected localized write must not change the project")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_accepts_a_locale_the_same_batch_declares():
    # One batch may set a Language's languageCode AND a localized value under that very code. The
    # undeclared-locale guard must not reject the second half of an edit whose first half declares
    # the code - the whole batch is validated before anything is written (issue #298, review).
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Language.Z298Atomic"}),
              "add the language object")
    wait_for_project_ready()

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Language.Z298Atomic",
        "properties": [
            {"name": "languageCode", "value": "fr"},
            {"name": "synonym", "value": "Francais", "language": "fr"},
        ],
    })
    assert_ok(r, "declare a language code and use it in the SAME call")
    applied = r.structured.get("applied") or []
    assert "languageCode" in applied and "synonym" in applied,         "both properties must be applied: %r" % (r.structured,)
    assert r.structured.get("language") == "fr",         "the result must echo the just-declared locale: %r" % (r.structured,)
    # The code this very batch declares is judged by the SAME rule as any other: the configuration
    # is not named in it, so the write is flagged for the agent to ask about rather than refused.
    assert r.structured.get("localeUnusedInConfiguration") is True,         "a write under the just-declared, unused locale must be flagged: %r" % (r.structured,)
    wait_for_project_ready()

    # A code that NOBODY declares - neither the model nor this batch - is still refused.
    bad = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Language.Z298Atomic",
        "properties": [
            {"name": "languageCode", "value": "fr"},
            {"name": "synonym", "value": "Deutsch", "language": "de"},
        ],
    })
    e = assert_error(bad, "a code neither declared nor pending must still be refused")
    assert_error_quality(e, names=["de"], suggests=["fr"],
                         ctx="the pending code must be listed among the available ones")
    wait_for_project_ready()

    # And the mirror case: a batch that RENAMES this language's code must not accept the code it
    # removes - after it, nothing declares 'fr' any more, so a value written under it is invisible.
    removed = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Language.Z298Atomic",
        "properties": [
            {"name": "languageCode", "value": "it"},
            {"name": "synonym", "value": "Francais", "language": "fr"},
        ],
    })
    e2 = assert_error(removed, "the code the batch removes must be refused")
    assert_error_quality(e2, names=["fr"], suggests=["it"],
                         ctx="the error must name the removed code and list the post-batch ones")


# ===== a 64-bit (ELong) property (#451) ======================================================


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_long_property_is_advertised_as_long_and_accepts_64_bit_values():
    # WebService.sessionMaxAge and HTTPService.sessionMaxAge are the ONLY long-typed properties in
    # the whole mdclass metamodel, so this fixture HTTP service is the only place the long path can
    # be exercised at all. Before the fix the property was not merely mistyped - it was unsettable:
    # the prepared value was an Integer and EMF refused the eSet outright with "The value of type
    # 'class java.lang.Integer' must be of type 'class java.lang.Long'".
    fqn = "HTTPService.ProbeService"
    assert_contains(_assignable_text(fqn), "| sessionMaxAge | LONG |",
                    "a 64-bit property must be advertised as LONG, not INTEGER")

    r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                 "properties": [{"name": "sessionMaxAge", "value": "600"}]})
    assert_ok(r, "set sessionMaxAge to an in-range value")
    assert_contains(_assignable_text(fqn), "| sessionMaxAge | LONG | 600 |",
                    "the model must read back the value that was just set")

    # A value no int can hold. The old range guard refused it as "not a valid integer", so this is
    # the assertion that pins the widened range rather than only the wrapper type.
    beyond_int = str(2 ** 31)
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                 "properties": [{"name": "sessionMaxAge", "value": beyond_int}]})
    assert_ok(r, "set sessionMaxAge beyond the 32-bit range")
    assert_contains(_assignable_text(fqn), "| sessionMaxAge | LONG | %s |" % beyond_int,
                    "a 64-bit value must survive the round-trip through the model")
    poll_disk_contains("src/HTTPServices/ProbeService/ProbeService.mdo",
                       "<sessionMaxAge>%s</sessionMaxAge>" % beyond_int,
                       ctx="the 64-bit value must reach the exported .mdo, not only the model")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_fractional_value_for_a_long_property_is_refused_actionably():
    # The widened range must not turn into "anything numeric goes": a fractional value is still not
    # a whole 64-bit number, and the error has to say which kind of number is expected.
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "HTTPService.ProbeService",
                                 "properties": [{"name": "sessionMaxAge", "value": "1.5"}]})
    assert_error(r, "a fractional value is not a whole 64-bit number")
    assert_contains(r.text, "64-bit", "the error must name the kind of number it expected")
    assert_no_diff("a refused property must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# #643 - the written object's EDT markers after a modify
# ──────────────────────────────────────────────────────────────────────────────

# `md-list-object-presentation`: a Catalog with neither an object nor a list presentation. A fresh
# Catalog carries it, and setting `objectPresentation` through modify_metadata clears it.
_PRESENTATION_CHECK = "md-list-object-presentation"
_PRESENTATION_ATTEMPTS = 4


def _modify_markers(result, owner, ctx):
    """Assert the marker contract of a modify success; return (incomplete, rows)."""
    assert_ok(result, ctx)
    incomplete, rows = assert_marker_contract(result.structured, ctx)
    strays = [row for row in rows if row.get("object") != owner]
    if strays:
        _fail("every row must belong to the written top object %s [%s]: %r" % (owner, ctx, strays))
    return incomplete, rows


def _has_check(rows, check_id):
    return [row for row in rows if row.get("checkId") == check_id]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_markers_drop_a_fixed_marker_once_validation_is_confirmed():
    """Staleness: a fresh Catalog carries `md-list-object-presentation`; once modify_metadata sets
    its objectPresentation, a confirmed-complete answer must no longer report it, and the settled
    get_project_errors must agree."""
    # Preconditions are read-only and checked BEFORE the first write: the check must run here.
    wait_for_project_ready()
    if not poll_project_error_check("Catalog.Catalog", _PRESENTATION_CHECK, timeout=60):
        raise E2ESkip("check %s does not run on this stand (no marker on Catalog.Catalog after 60s)"
                      % _PRESENTATION_CHECK)

    confirmed = 0
    for attempt in range(_PRESENTATION_ATTEMPTS):
        owner = "Catalog.E2EMarkersPres%d" % attempt
        created = call("create_metadata", {"projectName": PROJECT, "fqn": owner})
        create_incomplete, create_rows = _modify_markers(created, owner, "create %s" % owner)
        wait_for_project_ready()
        if not create_incomplete and not _has_check(create_rows, _PRESENTATION_CHECK):
            _fail("FALSE CLEAN: markersIncomplete:false on create without the %s marker a fresh "
                  "Catalog carries: %r" % (_PRESENTATION_CHECK, create_rows))
        if not poll_project_error_check(owner, _PRESENTATION_CHECK, timeout=60):
            _fail("a fresh Catalog %s must carry %s (it does on Catalog.Catalog)"
                  % (owner, _PRESENTATION_CHECK))

        r = call("modify_metadata", {"projectName": PROJECT, "fqn": owner, "properties": [
            {"name": "objectPresentation", "value": "E2E presentation %d" % attempt}]})
        incomplete, rows = _modify_markers(r, owner, "set objectPresentation on %s" % owner)
        wait_for_project_ready()
        if incomplete:
            continue
        confirmed += 1
        stale = _has_check(rows, _PRESENTATION_CHECK)
        if stale:
            _fail("STALE: a confirmed-complete answer still reports the fixed %s marker: %r"
                  % (_PRESENTATION_CHECK, stale))
        if poll_project_error_check(owner, _PRESENTATION_CHECK, timeout=0):
            _fail("the settled get_project_errors still reports the fixed %s marker on %s while "
                  "the modify answered complete" % (_PRESENTATION_CHECK, owner))
        break
    if not confirmed:
        _fail("no modify out of %d came back markersIncomplete:false - an implementation that "
              "always answers 'incomplete' must not pass" % _PRESENTATION_ATTEMPTS)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_modify_error_carries_no_marker_fields():
    fqn = "Catalog.Catalog.Attribute.E2EMarkersNoSuchAttr"
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                 "properties": [{"name": "comment", "value": "x"}]})
    e = assert_error(r, "modify a missing attribute")
    assert_error_quality(e, names=["E2EMarkersNoSuchAttr"], ctx="missing modify target")
    assert_no_marker_fields(r.structured, "an error reports no markers")
    assert_no_diff("a refused modify must not touch disk")


# ---- per-role values of an adjustable flag (#719) and a form attribute's useAlways (#661) ----

_XSI_TYPE = "{http://www.w3.org/2001/XMLSchema-instance}type"


def _use_always_paths(attr):
    """The stored notDefaultUseAlwaysAttributes of a form attribute: [(xsi:type, segments)]."""
    block = _form_attribute_block(read_disk(_ITEM_FORM), attr)
    if block is None:
        raise AssertionError("attribute %s is not in %s" % (attr, _ITEM_FORM))
    return [(entry.get(_XSI_TYPE), (entry.findtext("segments") or "").strip())
            for entry in block.findall("notDefaultUseAlwaysAttributes")]


def _poll_use_always_paths(attr, want, timeout=20, ctx=""):
    """Poll until the attribute's stored use-always paths equal `want` exactly (order included)."""
    deadline = time.time() + timeout
    last = "<never read>"
    while time.time() < deadline:
        try:
            last = _use_always_paths(attr)
            if last == want:
                return
        except (AssertionError, ET.ParseError) as e:
            last = str(e)
        time.sleep(0.5)
    raise AssertionError("expected %s to store use-always paths %r [%s]; it stores %r"
                         % (attr, want, ctx, last))


def _attribute_xml(attr):
    """The raw <attributes> fragment of `attr` in the item form, for exact-serialization checks."""
    text = read_disk(_ITEM_FORM)
    anchor = "<name>%s</name>" % attr
    start = text.rfind("<attributes>", 0, text.index(anchor))
    return text[start:text.index("</attributes>", start)]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_use_always_on_an_object_lists_only_the_unchecked_field():
    """#661: on an ordinary object the designer default is CHECKED, so EDT lists the paths NOT
    used always. useAlways takes the checkbox state; the stored list is computed by EDT's rule."""
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute.Object"
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "useAlways",
                        "value": {"Object.Code": False, "Object.Description": True}}]})
    assert_ok(r, "uncheck Use always for Object.Code")
    assert "useAlways" in (r.structured.get("applied") or []), \
        "useAlways must be reported applied: %r" % (r.structured,)
    _poll_use_always_paths("Object", [("form:DataPath", "Object.Code")],
                           ctx="only the unchecked field is listed; the checked one is the default")
    fragment = _attribute_xml("Object")
    assert re.search(r'</edit>\s*<notDefaultUseAlwaysAttributes xsi:type="form:DataPath">\s*'
                     r'<segments>Object\.Code</segments>\s*</notDefaultUseAlwaysAttributes>\s*<main>',
                     fragment), "exact serialized form between <edit> and <main>:\n%s" % fragment
    assert "Object.Description" not in fragment, \
        "a field set to its default (checked) must not be listed:\n%s" % fragment

    row = _assignable_row(fqn, "useAlways")
    assert row is not None and '{"Object.Code":false}' in row, \
        "get_metadata_details must show the effective state of the listed path: %r" % (row,)

    back = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "useAlways", "value": {"Object.Code": True}}]})
    assert_ok(back, "check Use always for Object.Code again")
    _poll_use_always_paths("Object", [], ctx="checking it again restores the default: nothing listed")
    assert "notDefaultUseAlwaysAttributes" not in _attribute_xml("Object")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_use_always_on_a_constants_set_lists_the_checked_constant():
    """#661: a ConstantsSet defaults to UNCHECKED, so the list flips: a listed constant IS used
    always. An unknown constant is refused before anything is written."""
    constant = "E2EUseAlwaysConst"
    attr = "E2EConstantsSet"
    r = call("create_metadata", {"projectName": PROJECT, "fqn": "Constant." + constant})
    assert_ok(r, "seed the constant")
    _seed_form_attribute(attr)
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "type", "value": {"types": [{"kind": "ConstantsSet"}]}}]})
    assert_ok(r, "make the attribute a constants set")
    poll_disk_contains(_ITEM_FORM, "<types>ConstantsSet</types>",
                       ctx="the constants-set type must be on disk before the checkbox is set")
    wait_for_project_ready()

    path = "%s.%s" % (attr, constant)
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "useAlways", "value": {path: True}}]})
    assert_ok(r, "check Use always for the constant")
    _poll_use_always_paths(attr, [("form:DataPath", path)],
                           ctx="a checked constant of a constants set is the listed one")
    row = _assignable_row(fqn, "useAlways")
    assert row is not None and ('{"%s":true}' % path) in row, \
        "the listed constant reads back as used always: %r" % (row,)

    snap = tree_snapshot()
    bad = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "useAlways", "value": {attr + ".E2ENoSuchConstant": True}}]})
    e = assert_error(bad, "an unknown constant must be refused")
    # EDT's data tree names the missing segment and lists the constants it does have.
    assert_error_quality(e, names=["E2ENoSuchConstant", attr], suggests=[constant])
    assert_tree_unchanged(snap, ctx="a refused useAlways must not touch the disk")

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "useAlways", "value": {path: False}}]})
    assert_ok(r, "uncheck it again")
    _poll_use_always_paths(attr, [], ctx="an unchecked constant is the constants-set default")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_use_always_refuses_a_path_of_another_attribute():
    snap = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.Object",
        "properties": [{"name": "useAlways", "value": {"List.Code": False}}]})
    e = assert_error(r, "a path not rooted at the addressed attribute must be refused")
    assert_error_quality(e, names=["List.Code", "Object"], suggests=["Object.Code"])
    assert_tree_unchanged(snap, ctx="a refused useAlways must not touch the disk")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_use_always_refuses_a_field_the_data_tree_does_not_have():
    """#661: every path is resolved in EDT's form data tree before the write; one it does not have
    is refused naming the missing segment and the fields there, never written for markers to find."""
    snap = tree_snapshot()
    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.Object",
        "properties": [{"name": "useAlways", "value": {"Object.E2ENoSuchField": False}}]})
    e = assert_error(r, "a field the data tree does not resolve must be refused")
    assert_error_quality(e, names=["E2ENoSuchField", "'Object'"], suggests=["Fields there", "Code"])
    assert_tree_unchanged(snap, ctx="a refused useAlways must not touch the disk")


def _view_fragment(attr):
    """The raw <view> element of `attr`, e.g. '<view>...</view>' or '<view/>'."""
    fragment = _attribute_xml(attr)
    m = re.search(r"<view/>|<view>.*?</view>", fragment, re.S)
    if m is None:
        raise AssertionError("attribute %s carries no <view>:\n%s" % (attr, fragment))
    return m.group(0)


def _poll_view_fragment(attr, pattern, timeout=20, ctx=""):
    deadline = time.time() + timeout
    last = "<never read>"
    while time.time() < deadline:
        try:
            last = _view_fragment(attr)
            if re.fullmatch(pattern, last, re.S):
                return last
        except (AssertionError, ValueError) as e:
            last = str(e)
        time.sleep(0.5)
    raise AssertionError("expected %s.<view> to match %r [%s]; it is %r" % (attr, pattern, ctx, last))


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_view_role_values_are_set_and_dropped():
    """#719: view takes {common?, roles?}; a role is Role.<Name> (any type-token language) or a
    bare Name, 'default' drops its value, and an unnamed role keeps its own."""
    role = "E2EViewRoleA"
    other = "E2EViewRoleB"
    attr = "MFViewRolesAttr"
    for name in (role, other):
        r = call("create_metadata", {"projectName": PROJECT, "fqn": "Role." + name})
        assert_ok(r, "seed role " + name)
    _seed_form_attribute(attr)
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": {
            "common": False,
            # Russian type token "Роль", and a bare Name.
            "roles": {"Роль." + role: True, other: False}}}]})
    assert_ok(r, "set common and two role values")
    view = _poll_view_fragment(
        attr, r"<view>\s*<for>\s*<value>true</value>\s*<role>Role\.%s</role>\s*</for>\s*"
              r"<for>\s*<role>Role\.%s</role>\s*</for>\s*</view>" % (role, other),
        ctx="common=false and a false role value are EMF defaults, so they are omitted")
    assert "<common>" not in view, "common=false must not be serialized: %s" % view

    row = _assignable_row(fqn, "view")
    want = '{"common":false,"roles":{"Role.%s":true,"Role.%s":false}}' % (role, other)
    assert row is not None and want in row, \
        "get_metadata_details must show the role values next to common: %r" % (row,)

    r = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": {"common": True,
                                                   "roles": {"Role." + role: "default"}}}]})
    assert_ok(r, "drop one role value and turn common on")
    _poll_view_fragment(
        attr, r"<view>\s*<common>true</common>\s*<for>\s*<role>Role\.%s</role>\s*</for>\s*</view>"
              % other, ctx="the dropped role is gone, the unnamed one is kept")

    snap = tree_snapshot()
    bad = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "view", "value": {"roles": {"Role.E2ENoSuchRole": True}}}]})
    e = assert_error(bad, "an unknown role must be refused")
    assert_error_quality(e, names=["Role.E2ENoSuchRole"], suggests=["Role"])
    assert_tree_unchanged(snap, ctx="a refused role value must not touch the disk")


# ──────────────────────────────────────────────────────────────────────────────
# #700: a retype resets the type-dependent properties exactly as EDT's designer does
# ──────────────────────────────────────────────────────────────────────────────
#
# EDT's designer changes a type through its own type-change task, which also resets the properties
# that depend on the type. modify_metadata runs the same task. On a Constant / BasicFeature: the choice
# form is cleared and quick choice becomes Auto; choice parameters and links go - always on a Constant,
# otherwise unless the new type has a reference; the fill value becomes Undefined; min / max become
# Undefined unless the new type has Number; a lone UUID also turns off fillFromFillingValue and
# full-text search; a lone ValueStorage or unlimited String turns indexing off. Before #700 a retype
# was a bare set: the member kept the designer's String fill value whatever its new type - a state EDT
# never writes.
#
# Each test checks the .mdo BEFORE the message, so a jar without the resets fails on the stale stored
# value rather than on the new message text alone. Two rules are unit-only
# (ModifyMetadataToolTypeChangeTest): min / max and a DefinedType's referrer reset. A fill value and
# min / max cannot be set through modify_metadata, so an attribute seeded here only ever holds
# Undefined in them and an e2e assertion on them would pass with or without the reset.

_CATALOG_MDO = "src/Catalogs/Catalog/Catalog.mdo"

# The .mdo leaves a property at its model default out, so an absent element reads as that default.
_RESET_DEFAULTS = {
    "fullTextSearch": "DontUse",
    "fillFromFillingValue": "false",
    "indexing": "DontIndex",
    "quickChoice": "Auto",
}
_RESET_VALUES = ("fillValue", "minValue", "maxValue")
_UNDEFINED = "core:UndefinedValue"
_RESET_CLAUSE = "the type change also reset the properties that depend on the type, as EDT's designer does"


def _member_props(mdo_text, collection, name):
    """{property: stored value} of the ONE <collection> member named `name` directly under the .mdo
    root: a value's xsi:type (None when absent), an enum's or a flag's text (the model default when
    absent), and the member's own type - "types" (its <types>, in order), "stringLength" and
    "precision" (None when absent). None when the member is not (yet) there."""
    root = ET.fromstring(mdo_text)
    matches = [el for el in root if _local(el) == collection and el.findtext("name") == name]
    if len(matches) != 1:
        return None
    props = dict(_RESET_DEFAULTS)
    props.update((value, None) for value in _RESET_VALUES)
    props.update(types=None, stringLength=None, precision=None)
    for child in matches[0]:
        tag = _local(child)
        if tag in _RESET_VALUES:
            props[tag] = child.get(_XSI_TYPE)
        elif tag in _RESET_DEFAULTS:
            props[tag] = (child.text or "").strip()
        elif tag == "type":
            props["types"] = tuple((t.text or "").strip() for t in child if _local(t) == "types")
            props["stringLength"] = child.findtext("stringQualifiers/length")
            props["precision"] = child.findtext("numberQualifiers/precision")
    return props


def _poll_member_props(path, collection, name, expected, ctx, timeout=15):
    """Poll `path` until the member's stored properties include every `expected` key/value; return
    them. One read decides all of them, so the verdict never mixes two exports."""
    deadline = time.time() + timeout
    last = "<never read>"
    while time.time() < deadline:
        try:
            props = _member_props(read_disk(path), collection, name)
            last = props if props is not None else "<no such member>"
        except (OSError, ET.ParseError) as e:
            props, last = None, "unreadable: %s" % e
        if props is not None and all(props.get(k) == v for k, v in expected.items()):
            return props
        time.sleep(0.5)
    _fail("%s: %s member %r expected %r, the .mdo holds %r" % (ctx, collection, name, expected, last))


def _poll_attribute_props(attr, expected, ctx):
    return _poll_member_props(_CATALOG_MDO, "attributes", attr, expected, ctx)


def _seed_designer_attribute(attr):
    """create_metadata a Catalog attribute: since #700 it carries the designer's String(10) defaults,
    an empty String fill value among them - the state a retype has to reset."""
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr}),
              "seed attribute " + attr)
    wait_for_project_ready()
    return _poll_attribute_props(attr, {"types": ("String",), "stringLength": "10",
                                        "fillValue": "core:StringValue", "fullTextSearch": "Use"},
                                 "precondition: the created attribute carries the designer's defaults")


def _modify_attribute(attr, properties, ctx):
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute." + attr,
                                 "properties": properties})
    assert_ok(r, ctx)
    return r


def _retype_attribute(attr, type_value, ctx):
    r = _modify_attribute(attr, [{"name": "type", "value": type_value}], ctx)
    assert "type" in (r.structured.get("applied") or []), "type must be applied: %r" % (r.structured,)
    return r


def _assert_reset_reported(r, clause=_RESET_CLAUSE):
    """The message names the reset. Asserted AFTER the .mdo check, so that a jar without the resets
    fails a test on the stale stored value, not on the new message text alone."""
    assert clause in (r.structured.get("message") or ""), \
        "the message must say what the type change reset: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_to_number_resets_the_designer_string_fill_value():
    attr = "E2EResetNumAttr"
    _seed_designer_attribute(attr)
    r = _retype_attribute(attr, {"types": [{"kind": "Number", "precision": 10, "scale": 2}]},
                          "retype to Number(10,2)")
    _poll_attribute_props(attr, {
        "types": ("Number",), "precision": "10", "fillValue": _UNDEFINED,
        "fullTextSearch": "Use", "fillFromFillingValue": "false", "indexing": "DontIndex", "quickChoice": "Auto",
    }, "a Number attribute must not keep the String fill value (as EDT's designer writes it)")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_to_a_reference_resets_the_fill_value_and_quick_choice():
    attr = "E2EResetRefAttr"
    _seed_designer_attribute(attr)
    _modify_attribute(attr, [{"name": "quickChoice", "value": "DontUse"}], "turn quick choice off first")
    _poll_attribute_props(attr, {"quickChoice": "DontUse"}, "precondition: quick choice off on disk")

    r = _retype_attribute(attr, {"types": [{"kind": "CatalogRef", "ref": "Catalog"}]},
                          "retype to CatalogRef.Catalog")
    _poll_attribute_props(attr, {
        "types": ("CatalogRef.Catalog",), "fillValue": _UNDEFINED, "fullTextSearch": "Use", "quickChoice": "Auto",
    }, "a retype resets quick choice to Auto and the fill value to Undefined")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_to_uuid_stops_filling_from_the_filling_value_and_full_text_search():
    attr = "E2EResetUuidAttr"
    _seed_designer_attribute(attr)
    _modify_attribute(attr, [{"name": "fillFromFillingValue", "value": True}], "turn filling on first")
    _poll_attribute_props(attr, {"fillFromFillingValue": "true", "fullTextSearch": "Use"},
                          "precondition: filling and full-text search on, on disk")

    r = _retype_attribute(attr, {"types": [{"kind": "UUID"}]}, "retype to UUID")
    _poll_attribute_props(attr, {
        "types": ("UUID",), "fillValue": _UNDEFINED, "fillFromFillingValue": "false", "fullTextSearch": "DontUse",
    }, "a UUID attribute is not filled from the filling value and takes no part in full-text search")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_to_value_storage_stops_indexing():
    attr = "E2EResetVsAttr"
    _seed_designer_attribute(attr)
    _modify_attribute(attr, [{"name": "indexing", "value": "Index"}], "index the attribute first")
    _poll_attribute_props(attr, {"indexing": "Index"}, "precondition: indexed on disk")

    r = _retype_attribute(attr, {"types": [{"kind": "ValueStorage"}]}, "retype to ValueStorage")
    _poll_attribute_props(attr, {
        "types": ("ValueStorage",), "fillValue": _UNDEFINED, "indexing": "DontIndex", "fullTextSearch": "Use",
    }, "a value storage cannot be indexed")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_to_an_unlimited_string_stops_indexing():
    attr = "E2EResetLongStrAttr"
    _seed_designer_attribute(attr)
    _modify_attribute(attr, [{"name": "indexing", "value": "Index"}], "index the attribute first")
    _poll_attribute_props(attr, {"indexing": "Index"}, "precondition: indexed on disk")

    # An unlimited String as EDT's designer writes it: string qualifiers of length 0.
    r = _retype_attribute(attr, {"types": [{"kind": "String", "length": 0}]}, "retype to an unlimited String")
    _poll_attribute_props(attr, {
        "types": ("String",), "stringLength": None,
        "fillValue": _UNDEFINED, "indexing": "DontIndex", "fullTextSearch": "Use",
    }, "an unlimited string cannot be indexed")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_of_an_edt_made_attribute_resets_its_string_fill_value():
    # The fixture's Catalog.Catalog.Attribute was made by EDT: String(10) with an empty String fill
    # value. A retype through MCP left that fill value on the new type before #700 as well.
    precondition = _member_props(read_disk(_CATALOG_MDO), "attributes", "Attribute")
    assert precondition is not None and precondition["fillValue"] == "core:StringValue", \
        "precondition: the fixture attribute carries a String fill value: %r" % (precondition,)
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute.Attribute",
                                 "properties": [{"name": "type", "value": {
                                     "types": [{"kind": "Number", "precision": 10, "scale": 2}]}}]})
    assert_ok(r, "retype the EDT-made fixture attribute to Number(10,2)")
    _poll_attribute_props("Attribute", {
        "types": ("Number",), "precision": "10", "fillValue": _UNDEFINED, "fullTextSearch": "Use",
    }, "an EDT-made attribute retyped to Number must not keep its String fill value")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_writing_the_type_an_attribute_already_has_resets_nothing():
    # EDT's designer runs its type change only for a real change. The same String(10) again keeps the
    # designer's fill value and a quick choice set before.
    attr = "E2EResetSameAttr"
    _seed_designer_attribute(attr)
    _modify_attribute(attr, [{"name": "quickChoice", "value": "DontUse"}], "turn quick choice off first")
    _poll_attribute_props(attr, {"quickChoice": "DontUse"}, "precondition: quick choice off on disk")

    r = _modify_attribute(attr, [{"name": "type", "value": {"types": [{"kind": "String", "length": 10}]}}],
                          "write the type the attribute already has")
    props = _member_props(read_disk(_CATALOG_MDO), "attributes", attr)
    assert props is not None and props["types"] == ("String",) and props["stringLength"] == "10" \
        and props["fillValue"] == "core:StringValue" and props["quickChoice"] == "DontUse", \
        "an unchanged type must keep the fill value and quick choice: %r" % (props,)
    assert _RESET_CLAUSE not in (r.structured.get("message") or ""), \
        "an unchanged type must not report a reset: %r" % (r.structured,)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_a_property_set_with_the_type_is_not_undone_by_its_reset():
    # The type goes first whatever the order of the call's properties, so the call's own quick choice
    # survives the reset a retype makes.
    attr = "E2EResetOrderAttr"
    _seed_designer_attribute(attr)
    r = _modify_attribute(attr, [
        {"name": "quickChoice", "value": "DontUse"},
        {"name": "type", "value": {"types": [{"kind": "Number", "precision": 10, "scale": 2}]}},
    ], "set quick choice and retype in one call")
    _poll_attribute_props(attr, {"types": ("Number",), "quickChoice": "DontUse", "fillValue": _UNDEFINED},
                          "the call's own quick choice wins over the reset, the fill value is still reset")
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_of_a_constant_resets_its_quick_choice():
    name = "E2EResetConst"
    path = "src/Constants/%s/%s.mdo" % (name, name)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Constant." + name}), "seed Constant")
    wait_for_project_ready()
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Constant." + name,
                                 "properties": [{"name": "quickChoice", "value": "DontUse"}]})
    assert_ok(r, "turn the constant's quick choice off first")
    poll_disk_contains(path, "<quickChoice>DontUse</quickChoice>", ctx="precondition: quick choice off on disk")

    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "Constant." + name,
                                 "properties": [{"name": "type", "value": {
                                     "types": [{"kind": "Number", "precision": 12, "scale": 3}]}}]})
    assert_ok(r, "retype the constant")
    mdo = poll_disk_contains(path, "<precision>12</precision>", ctx="the constant's new type must reach disk")
    assert "<quickChoice>" not in mdo, \
        "a retype resets a constant's quick choice to Auto, which the .mdo leaves out:\n%s" % mdo[:1500]
    _assert_reset_reported(r)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_retype_of_a_defined_type_runs_the_referrer_reset():
    # A DefinedType's retype resets the fill value of every editable object typed with it - here an
    # attribute that uses it. No fill value can be set through MCP, so the referrer already holds
    # Undefined and the reset itself is not observable here: it is pinned by the unit tests. This is a
    # smoke test of the live run over a real referrer (BM references, the write transaction, editing
    # support) and of its report.
    defined = "E2EResetDefined"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "DefinedType." + defined}),
              "seed the DefinedType")
    wait_for_project_ready()
    attr = "E2EResetDefinedAttr"
    _seed_designer_attribute(attr)
    r = _retype_attribute(attr, {"types": [{"kind": "DefinedType", "ref": defined}]}, "type the attribute with it")
    _poll_attribute_props(attr, {"types": ("DefinedType.%s" % defined,), "fillValue": _UNDEFINED},
                          "the attribute's own retype reset its fill value")
    _assert_reset_reported(r)

    r = call("modify_metadata", {"projectName": PROJECT, "fqn": "DefinedType." + defined,
                                 "properties": [{"name": "type", "value": {
                                     "types": [{"kind": "Number", "precision": 15, "scale": 2}]}}]})
    assert_ok(r, "retype the DefinedType its attribute uses")
    poll_disk_contains("src/DefinedTypes/%s/%s.mdo" % (defined, defined), "<precision>15</precision>",
                       ctx="the DefinedType's new type must reach disk")
    _assert_reset_reported(r, "the type change also reset the fill value of every editable object typed with it")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_dynamic_list_query_write_uses_shared_native_validator():
    root = "Catalog.Catalog.Form.ItemForm.Attribute.QueryGate513"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": root}), "seed plain attribute")
    wait_for_project_ready()
    form_rel = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
    poll_disk_contains(form_rel, "QueryGate513", ctx="settle seeded attribute")
    snapshot = tree_snapshot()
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": root, "properties": [
        {"name": "queryText", "value": "SELECT C.MissingField513 FROM Catalog.Catalog AS C"}]})
    error = assert_error(r, "invalid custom query must be refused before attribute conversion")
    assert_error_quality(error, names=["queryText", "MissingField513"], suggests=["Correct", "retry"])
    assert_tree_unchanged(snapshot, "invalid query must not convert the attribute or write the form")
    r = call("modify_metadata", {"projectName": PROJECT, "fqn": root, "properties": [
        {"name": "queryText", "value": "SELECT Ref AS GateValid513 FROM Catalog.Catalog"}]})
    assert_ok(r, "valid custom query uses the shared validator")
    assert r.structured.get("queryValidation")[0]["validationState"] == "VALID", r.structured
    poll_disk_contains(form_rel, "GateValid513", ctx="valid query must reach Form.form")
    read_back = call("dcs", {"projectName": PROJECT, "fqn": root + "#/queryText",
                            "action": "get", "type": "dynamicList"})
    assert_ok(read_back, "read back valid dynamic-list query")
    assert "SELECT Ref AS GateValid513 FROM Catalog.Catalog" in read_back.text


@e2e_test(tool="template_content", kind="write-metadata")
def test_text_template_edit_modes_guards_and_exact_line_endings():
    from harness import settle_or_fail
    from tools.test_text_templates import (
        _owner, _create, _details, _text_and_hash, _hash, _descriptor, _cleanup,
    )

    owner, root = _owner("Modes826")
    try:
        fqn, path = _create(owner, root, "Текст826", "TextDocument")
        russian_fqn = fqn.replace("DataProcessor.", "Обработка.").replace(".Template.", ".Макет.")

        def written(spec, expected, address=fqn):
            result = call("template_content", {"method": "modify", "projectName": PROJECT, "fqn": address, "template": spec})
            assert_ok(result, "text template edit")
            assert result.structured.get("fqn") == fqn, result.structured
            assert_contains(result.structured.get("message") or "", "Modified text template " + fqn)
            assert path.read_bytes() == expected.encode("utf-8"), "exact disk bytes after edit"
            assert _text_and_hash(_details(fqn)) == (expected, _hash(expected))
            assert _text_and_hash(_details(russian_fqn)) == (expected, _hash(expected))
            assert result.structured["template"]["contentHash"] == _hash(expected)
            return expected

        text = written({"mode": "replace", "text": "Привет\r\nneedle\r\n", "expectedSource": ""},
                       "Привет\r\nneedle\r\n", russian_fqn)
        old_hash = _hash(text)
        text = written({"mode": "append", "text": "tail needle\n", "expectedHash": old_hash},
                       text + "tail needle\n")
        text = written({"oldText": "tail", "text": "end", "expectedHash": _hash(text)},
                       text.replace("tail", "end"), russian_fqn)

        for spec, words in [
            ({"oldText": "absent826", "text": "x"}, ["0 literal matches"]),
            ({"oldText": "needle", "text": "x"}, ["2 literal matches"]),
            ({"text": "x"}, ["oldText"]),
            ({"mode": "replace", "text": "x"}, ["expectedSource"]),
            ({"mode": "append", "text": "x", "expectedHash": old_hash}, [_hash(text)]),
            ({"mode": "replace", "text": "x", "expectedSource": "stale", "overwrite": True},
             ["expectedSource"]),
        ]:
            before_tree = tree_snapshot()
            refused = call("template_content", {"method": "modify", "projectName": PROJECT, "fqn": fqn, "template": spec})
            assert_error_quality(assert_error(refused, "unsafe text edit"),
                                 names=words, suggests=["get_metadata_details"])
            assert_tree_unchanged(before_tree, "rejected edit must change no project file")
            assert path.read_bytes() == text.encode("utf-8")
            assert _text_and_hash(_details(fqn)) == (text, _hash(text))

        text = written({"mode": "replace", "text": "final\r\n",
                        "expectedSource": text.replace("\r\n", "\n")}, "final\r\n")
        text = written({"mode": "replace", "text": "forced", "overwrite": True}, "forced")
        _descriptor(root, "Текст826", "TextDocument")
        assert_ok(call("revalidate_objects", {"projectName": PROJECT, "objects": [owner]}),
                  "validate edited template owner")
        settle_or_fail("text template validation")
        errors = call("get_project_errors", {
            "projectName": PROJECT, "objectFqns": [owner], "severity": "ERRORS",
        })
        assert_ok(errors, "edited owner validation markers")
        assert errors.structured["objectsResolved"], "owner must resolve before scanning markers"
        assert_contains(errors.structured["report"], "# No Errors Found", "no errors on edited owner")
        assert errors.structured["problemsFound"] == 0
        written({"mode": "replace", "text": "", "expectedHash": _hash(text)}, "")
    finally:
        _cleanup(owner, root)


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_role_rights_success_matches_output_schema():
    """The Role success survives call() validation and writes the requested right."""
    name = "E2ESchemaRole863"
    fqn = "Role." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed schema role")
    wait_for_project_ready()
    rights_file = "src/Roles/%s/Rights.rights" % name
    ns = {"r": "http://v8.1c.ru/8.2/roles"}
    before = ET.fromstring(read_disk(rights_file))
    assert before.find("r:object[r:name='Catalog.Catalog']", ns) is None

    result = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                  "rights": [{"object": "Catalog.Catalog", "right": "Read", "value": "set"}]})
    assert_ok(result, "Role rights success must pass its advertised outputSchema")
    assert result.structured["applied"] == {"rights": 1, "templates": 0, "roleProperties": 0}, result.structured
    assert result.structured["persisted"] is True, result.structured
    written = ET.fromstring(read_disk(rights_file))
    cell = written.find("r:object[r:name='Catalog.Catalog']/r:right[r:name='Read']/r:value", ns)
    assert cell is not None and cell.text == "true", read_disk(rights_file)

    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "language": "en"})
    assert_ok(details, "read back authored Role right")
    assert_contains(details.text, "| Catalog.Catalog | Read | allowed |", "authored Role right")
    # The runner resets this in-test role and its rights resource after the test.

# Issue #888: member ValueSpecs round-trip through the same properties surface.
def _member_value888(text, property_name):
    import json
    row = next(line for line in text.splitlines() if line.startswith("| " + property_name + " |"))
    return json.loads(row.split(" | ")[2])


def _write_member888(properties, fqn="Catalog.Catalog.Attribute.Attribute"):
    result = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": properties})
    assert_ok(result, "write metadata member values")
    assert result.structured["persisted"] is True, result.structured
    return result


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_member_fill_scalar_and_type_mismatch888():
    _write_member888([{"name": "fillValue", "value": {"kind": "string", "value": "Fill888"}}])
    root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
    attribute = next(a for a in root.findall("attributes") if a.findtext("name") == "Attribute")
    assert attribute.find("fillValue").attrib["{http://www.w3.org/2001/XMLSchema-instance}type"] == "core:StringValue"
    assert attribute.findtext("fillValue/value") == "Fill888"
    details = call("get_metadata_details", {"projectName": PROJECT,
                   "objectFqns": ["Справочник.Catalog.Реквизит.Attribute"], "assignable": True})
    assert_ok(details)
    assert _member_value888(details.text, "fillValue") == {"kind": "string", "value": "Fill888"}
    before = read_disk("src/Catalogs/Catalog/Catalog.mdo")
    for value in ({"kind": "number", "value": 7}, {"kind": "fixedArray", "values": []}):
        refused = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute.Attribute",
                        "properties": [{"name": "comment", "value": "must-not-write888"},
                                       {"name": "fillValue", "value": value}]})
        error = assert_error(refused)
        assert_error_quality(error, names=["fillValue"], suggests=["matching"] if value["kind"] == "number" else ["scalar"])
        assert read_disk("src/Catalogs/Catalog/Catalog.mdo") == before


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_member_enum_fill_and_choice_values_links_and_clear888():
    # The fixture contains no enum or reference-typed catalog attribute; seed both through MCP.
    for fqn in ("Enum.E888Colors", "Enum.E888Colors.EnumValue.Красный"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}))
    assert_contains(read_disk("src/Enums/E888Colors/E888Colors.mdo"), "<name>Красный</name>")
    wait_for_project_ready()
    ref = {"kind": "ref", "ref": "Перечисление.E888Colors.ЗначениеПеречисления.Красный"}
    canonical_ref = {"kind": "ref", "ref": "Enum.E888Colors.EnumValue.Красный"}
    parameters = [{"name": "Filter.Free888", "value": {"kind": "string", "value": "Choice888"}},
                  {"name": "Отбор.Массив888", "value": {"kind": "fixedArray", "values": [
                      {"kind": "number", "value": 5}, ref, {"kind": "undefined"}]}},
                  {"name": "FormParameter888", "value": ref}]
    links = [{"name": "Filter.Free888", "field": "Справочник.Catalog.СтандартныйРеквизит.Наименование",
              "changeMode": "Clear"}]
    # Type deliberately comes LAST: the native reset must precede the explicit new values.
    _write_member888([{"name": "fillValue", "value": ref},
                      {"name": "choiceParameters", "value": parameters},
                      {"name": "choiceParameterLinks", "value": links},
                      {"name": "type", "value": {"types": [{"kind": "EnumRef", "ref": "E888Colors"}]}}])
    root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
    attribute = next(a for a in root.findall("attributes") if a.findtext("name") == "Attribute")
    assert attribute.findtext("type/types") == "EnumRef.E888Colors"
    assert attribute.findtext("fillValue/value") == canonical_ref["ref"]
    assert len(attribute.findall("choiceParameters")) == 3
    assert attribute.findall("choiceParameters")[1].find("value").attrib[
        "{http://www.w3.org/2001/XMLSchema-instance}type"] == "core:FixedArrayValue"
    assert attribute.findall("choiceParameters")[2].findtext("value/value") == canonical_ref["ref"]
    assert attribute.findall("choiceParameters")[1].findtext("value/values/value") is not None
    stored_array = attribute.findall("choiceParameters")[1].findall("value/values")
    assert len(stored_array) == 3
    assert stored_array[1].findtext("value") == canonical_ref["ref"]
    assert attribute.findtext("choiceParameterLinks/field") == "Catalog.Catalog.StandardAttribute.Description"
    details = call("get_metadata_details", {"projectName": PROJECT,
                   "objectFqns": ["Catalog.Catalog.Attribute.Attribute"], "assignable": True})
    assert_ok(details)
    expected = [parameters[0], {"name": "Отбор.Массив888", "value": {"kind": "fixedArray", "values": [
        {"kind": "number", "value": 5}, canonical_ref, {"kind": "undefined"}]}},
        {"name": "FormParameter888", "value": canonical_ref}]
    assert _member_value888(details.text, "fillValue") == canonical_ref
    assert _member_value888(details.text, "choiceParameters") == expected
    assert _member_value888(details.text, "choiceParameterLinks") == [
        {"name": "Filter.Free888", "field": "Catalog.Catalog.StandardAttribute.Description", "changeMode": "Clear"}]
    # Read-modify-write uses the exact current-value grammar.
    _write_member888([{"name": "choiceParameters", "value": expected}])
    assert len(ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo")).findall("attributes/choiceParameters")) == 3
    _write_member888([{"name": "choiceParameters", "value": []}, {"name": "choiceParameterLinks", "value": []}])
    root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
    attribute = next(a for a in root.findall("attributes") if a.findtext("name") == "Attribute")
    assert attribute.findall("choiceParameters") == [] and attribute.findall("choiceParameterLinks") == []
    details = call("get_metadata_details", {"projectName": PROJECT,
                   "objectFqns": ["Catalog.Catalog.Attribute.Attribute"], "assignable": True})
    assert_ok(details)
    assert _member_value888(details.text, "choiceParameters") == []
    assert _member_value888(details.text, "choiceParameterLinks") == []


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_member_predefined_and_empty_reference888():
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Predefined.E888Item"}))
    assert_contains(read_disk("src/Catalogs/Catalog/Catalog.mdo"), "<name>E888Item</name>")
    wait_for_project_ready()
    for suffix in ("E888Item", "EmptyRef"):
        _write_member888([{"name": "fillValue", "value": {"kind": "ref", "ref": "Справочник.Catalog." + suffix}},
                          {"name": "type", "value": {"types": [{"kind": "CatalogRef", "ref": "Catalog"}]}}])
        root = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
        attribute = next(a for a in root.findall("attributes") if a.findtext("name") == "Attribute")
        assert attribute.findtext("fillValue/value") == "Catalog.Catalog." + suffix
        details = call("get_metadata_details", {"projectName": PROJECT,
                       "objectFqns": ["Catalog.Catalog.Attribute.Attribute"], "assignable": True})
        assert_ok(details)
        assert _member_value888(details.text, "fillValue") == {"kind": "ref", "ref": "Catalog.Catalog." + suffix}


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_member_choice_bad_target_and_unsupported_fill888():
    bad = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute.Attribute",
               "properties": [{"name": "choiceParameterLinks", "value": [{"name": "Free",
                    "field": "Catalog.Catalog.Attribute.No888", "changeMode": "Clear"}]}]})
    assert_error_quality(assert_error(bad), names=["No888"], suggests=["Catalog.Catalog.StandardAttribute.Description"])
    assert_no_diff()
    for value in ({"kind": "ref", "ref": "Enum.Missing888.EnumValue.X"},
                  {"kind": "boolean", "value": "bad888"}):
        bad = call("modify_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog.Attribute.Attribute",
                   "properties": [{"name": "fillValue", "value": value}]})
        assert_error_quality(assert_error(bad), names=["fillValue"], suggests=["Use"] if value["kind"] == "ref" else ["Pass"])
        assert_no_diff()

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_member_fill_unavailable_on_tabular_attribute888():
    result = call("modify_metadata", {"projectName": PROJECT,
                  "fqn": "Document.QueryOrder.TabularSection.Items.Attribute.Quantity",
                  "properties": [{"name": "fillValue", "value": {"kind": "number", "value": 1}}]})
    assert_error_quality(assert_error(result), names=["fillValue"], suggests=["get_metadata_details"])
    assert_no_diff()

@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_constant_choice_link_uses_native_address888():
    for name in ("E888Source", "E888Target"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Constant." + name}))
        assert_contains(read_disk("src/Constants/%s/%s.mdo" % (name, name)), "<name>%s</name>" % name)
    wait_for_project_ready()
    _write_member888([{"name": "choiceParameterLinks", "value": [
        {"name": "Free888", "field": "Константа.E888Source", "changeMode": "DontChange"}]}],
        fqn="Constant.E888Target")
    root = ET.fromstring(read_disk("src/Constants/E888Target/E888Target.mdo"))
    assert root.findtext("choiceParameterLinks/field") == "Constant.E888Source"
    assert root.findtext("choiceParameterLinks/changeMode") == "DontChange"
    details = call("get_metadata_details", {"projectName": PROJECT,
                   "objectFqns": ["Constant.E888Target"], "assignable": True})
    assert_ok(details)
    assert _member_value888(details.text, "choiceParameterLinks") == [
        {"name": "Free888", "field": "Constant.E888Source", "changeMode": "DontChange"}]


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_input_choice_parameters_links_round_trip_and_clear888():
    # The catalog form's existing Attribute input is string-typed in this fixture.
    # Give its metadata source a reference type before authoring the input-field lists.
    _write_member888([{"name": "type", "value": {"types": [{"kind": "CatalogRef", "ref": "Catalog"}]}}])
    metadata = ET.fromstring(read_disk("src/Catalogs/Catalog/Catalog.mdo"))
    attribute = next(a for a in metadata.findall("attributes") if a.findtext("name") == "Attribute")
    assert attribute.findtext("type/types") == "CatalogRef.Catalog"
    wait_for_project_ready()

    field_fqn = "Catalog.Catalog.Form.ItemForm.Field.Attribute"
    form_file = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
    xsi_type = "{http://www.w3.org/2001/XMLSchema-instance}type"
    ref = {"kind": "ref", "ref": "Catalog.Catalog.EmptyRef"}
    parameters = [{"name": "FormParameter888", "value": {"kind": "string", "value": "Текст888"}},
                  {"name": "Отбор.Массив888", "value": {"kind": "fixedArray", "values": [ref, ref]}}]
    links = [{"name": "Filter.Free888", "dataPath": "Object.Description", "changeMode": "DontChange"}]

    # The form attribute keeps its programmatic Name (Object); only the standard field is Russian.
    _write_member888([{"name": "choiceParameters", "value": parameters},
                      {"name": "choiceParameterLinks", "value": [dict(links[0], dataPath="Object.Наименование")]}],
                     fqn=field_fqn)
    # Inspect the submitted export immediately, before any further MCP call.
    root = ET.fromstring(read_disk(form_file))
    field = next(item for item in root.iter("items") if item.findtext("name") == "Attribute")
    assert field.findtext("type") == "InputField"
    ext = field.find("extInfo")
    assert ext.attrib[xsi_type] == "form:InputFieldExtInfo"
    stored = ext.findall("choiceParameters")
    assert len(stored) == 2
    assert stored[0].findtext("name") == "FormParameter888"
    assert stored[0].find("value").attrib[xsi_type] == "form:FormChoiceListDesTimeValue"
    assert stored[0].find("value/value").attrib[xsi_type] == "core:StringValue"
    assert stored[0].findtext("value/value/value") == "Текст888"
    assert stored[1].findtext("name") == "Отбор.Массив888"
    assert stored[1].find("value").attrib[xsi_type] == "form:FormChoiceListDesTimeValue"
    array = stored[1].find("value/value")
    assert array.attrib[xsi_type] == "core:FixedArrayValue"
    assert len(array.findall("values")) == 2
    for item in array.findall("values"):
        assert item.attrib[xsi_type] == "form:FormChoiceListDesTimeValue"
        assert item.find("value").attrib[xsi_type] == "core:ReferenceValue"
        assert item.findtext("value/value") == ref["ref"]
    link = ext.find("choiceParameterLinks")
    assert link.findtext("name") == links[0]["name"]
    assert link.find("datapath").attrib[xsi_type] == "form:DataPath"
    assert link.findtext("datapath/segments") == "Object.Description"
    assert link.findtext("changeMode") == "DontChange"

    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [field_fqn], "assignable": True})
    assert_ok(details)
    current_parameters = _member_value888(details.text, "choiceParameters")
    current_links = _member_value888(details.text, "choiceParameterLinks")
    assert current_parameters == parameters
    assert current_links == links
    # Feed back Current, including the canonical English form data path.
    _write_member888([{"name": "choiceParameters", "value": current_parameters},
                      {"name": "choiceParameterLinks", "value": current_links}], fqn=field_fqn)
    root = ET.fromstring(read_disk(form_file))
    field = next(item for item in root.iter("items") if item.findtext("name") == "Attribute")
    assert len(field.findall("extInfo/choiceParameters")) == 2
    assert len(field.findall("extInfo/choiceParameterLinks")) == 1
    assert field.findtext("extInfo/choiceParameterLinks/datapath/segments") == "Object.Description"
    _write_member888([{"name": "choiceParameters", "value": []}, {"name": "choiceParameterLinks", "value": []}],
                     fqn=field_fqn)
    root = ET.fromstring(read_disk(form_file))
    field = next(item for item in root.iter("items") if item.findtext("name") == "Attribute")
    assert field.findall("extInfo/choiceParameters") == []
    assert field.findall("extInfo/choiceParameterLinks") == []
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [field_fqn], "assignable": True})
    assert_ok(details)
    assert _member_value888(details.text, "choiceParameters") == []
    assert _member_value888(details.text, "choiceParameterLinks") == []


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_input_choice_lists_refuse_bad_paths_values_and_non_input888():
    field_fqn = "Catalog.Catalog.Form.ItemForm.Field.Attribute"
    for fqn, property_name, value, names, suggests in (
        (field_fqn, "choiceParameterLinks", [{"name": "Free888", "dataPath": "Object.Missing888", "changeMode": "Clear"}],
         ["Object.Missing888"], ["Object.Description"]),
        (field_fqn, "choiceParameters", [{"name": "Free888", "value": {"kind": "boolean", "value": "bad888"}}],
         ["bad888", "choiceParameters"], ["true or false"]),
        ("Catalog.Catalog.Form.ItemForm.Decoration.Decoration1", "choiceParameters", [],
         ["choiceParameters", "Decoration1"], ["InputField", "get_metadata_details"]),
    ):
        result = call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                      "properties": [{"name": property_name, "value": value}]})
        assert_error_quality(assert_error(result), names=names, suggests=suggests)
        assert_no_diff("refused form choice lists must change neither the form nor its metadata")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_settings_saved_data_paths():
    attr = "SavedRows1502"
    fqn = "Catalog.Catalog.Form.ItemForm.Attribute." + attr
    _seed_form_attribute(attr)

    def put(value):
        return call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                    "properties": [{"name": "settingsSavedData", "value": value}]})

    def paths():
        block = _form_attribute_block(read_disk(_ITEM_FORM), attr)
        assert block is not None
        return [".".join(s.text for s in path.findall("segments"))
                for path in block.findall("settingsSavedData")]

    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
              "properties": [{"name": "type", "value": {"types": [{"kind": "ValueTable"}]}}]}))
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn + ".Column.Amount"}))
    assert_ok(put(attr))
    assert paths() == [attr]
    assert_ok(put([attr + ".Amount"]))
    assert paths() == [attr + ".Amount"]
    assert_contains(_assignable_row(fqn, "settingsSavedData"), '["SavedRows1502.Amount"]')
    refused = put("Other.Amount")
    assert_contains(assert_error(refused), "'settingsSavedData' path 'Other.Amount' must name 'SavedRows1502'")
    assert paths() == [attr + ".Amount"]
    assert_ok(put([]))
    assert paths() == []


def _save_form_attribute(project, root, form, path):
    name = "SavedData1502"
    fqn = form + ".Attribute." + name
    assert_ok(call("create_metadata", {"projectName": project, "fqn": fqn, "expectedNotExists": True}))
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": project, "fqn": fqn,
              "properties": [{"name": "settingsSavedData", "value": name}]}))
    block = _form_attribute_block(read_fixture_file(root, path), name)
    assert block is not None and block.findtext("settingsSavedData/segments") == name
    details = call("get_metadata_details", {"projectName": project, "objectFqns": [fqn], "assignable": True})
    assert_ok(details)
    assert_contains(details.text, '| settingsSavedData | SETTINGS_SAVED_DATA | ["SavedData1502"] |')


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_settings_saved_data_external_processor():
    reset_fixture_rel(EXT_OBJECTS_REL)
    try:
        _save_form_attribute(EXT_OBJECTS_PROJECT, EXT_OBJECTS_REL, "ExternalDataProcessor.ExtProc.Form.MainForm",
                             "src/ExternalDataProcessors/ExtProc/Forms/MainForm/Form.form")
    finally:
        reset_fixture_rel(EXT_OBJECTS_REL)
        clean_call({"projectName": EXT_OBJECTS_PROJECT})
    assert_no_diff_rel(EXT_OBJECTS_REL)
    assert_no_diff("external form settings leave the base untouched")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_settings_saved_data_extension_processor():
    owner = "DataProcessor.SavedSettings1502"
    form = owner + ".Form.Main"
    try:
        for fqn in (owner, form):
            assert_ok(call("create_metadata", {"projectName": TESTS_PROJECT, "fqn": fqn}))
            wait_for_project_ready()
        _save_form_attribute(TESTS_PROJECT, TESTS_PROJECT_REL, form,
                             "src/DataProcessors/SavedSettings1502/Forms/Main/Form.form")
    finally:
        restore_extension_fixture("extension form settings")


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_form_scale_is_a_finite_number():
    form = "Catalog.Catalog.Form.ItemForm"
    for scale in (90, 90.5):
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": form,
                                           "properties": [{"name": "scale", "value": scale}]}))
        assert_contains(read_disk(_ITEM_FORM), "<scale>" + str(scale))
        card = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [form], "assignable": True})
        assert_ok(card)
        assert_contains(card.text, "| scale | DOUBLE | " + str(float(scale)) + " |")
        assert_not_contains(card.text, "| scale | STRING |")
    before = read_disk(_ITEM_FORM)
    error = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": form,
                              "properties": [{"name": "scale", "value": "bad"}]}))
    assert_error_quality(error, names=["scale", "bad"], suggests=["finite number"])
    assert read_disk(_ITEM_FORM) == before


@e2e_test(tool="modify_metadata", kind="write-metadata")
def test_journal_column_references_take_member_addresses():
    journal = "DocumentJournal.PaymentJournal"
    column = journal + ".Column.Amount"
    for fqn in ("Document.Payment", "Document.Payment.Attribute.Amount", journal, column):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
    path = "src/DocumentJournals/PaymentJournal/PaymentJournal.mdo"
    for address in ("Документ.Payment.Реквизит.Amount", "Document.Payment.Attribute.Amount"):
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": column,
                                           "properties": [{"name": "references", "value": [address]}]}))
        assert_contains(read_disk(path), "Document.Payment.Attribute.Amount")
        result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [column], "assignable": True})
        assert_ok(result)
        assert_contains(result.text, '| references | MANY_REFERENCE | ["Document.Payment.Attribute.Amount"] | DocumentAttribute |')
        assert_not_contains(result.text, "| references | MANY_REFERENCE | Amount |")
    before = read_disk(path)
    error = assert_error(call("modify_metadata", {"projectName": PROJECT, "fqn": column,
                         "properties": [{"name": "references", "value": ["Document.Payment"]}]}))
    assert_error_quality(error, names=["Document.Payment", "references"], suggests=["DocumentAttribute"])
    assert read_disk(path) == before
