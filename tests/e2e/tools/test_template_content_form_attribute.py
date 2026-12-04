"""#1092: form SpreadsheetData persistence and value properties on both spreadsheet targets.

Immediate disk assertions precede another MCP call. Reload then proves BM persistence.
An independently serialized resource exercises the reader without the new writer as its seed.
"""

from pathlib import Path
from xml.etree import ElementTree as ET

from harness import (
    call, assert_ok, assert_error, assert_error_quality, assert_no_diff,
    read_disk, read_fixture_file, tree_snapshot, assert_tree_unchanged,
    wait_for_project_ready, restore_extension_fixture, E2ECallTimeout,
    e2e_test, PROJECT, PROJECT_DIR, TESTS_PROJECT, TESTS_PROJECT_REL,
    SUPPORTED_PROJECT, SUPPORTED_REL, EXT_OBJECTS_PROJECT, EXT_OBJECTS_REL, assert_no_diff_rel,
)

S = "{http://v8.1c.ru/8.2/data/spreadsheet}"
V = "{http://v8.1c.ru/8.1/data/core}"
NUMBER = {"types": [{"kind": "Number", "precision": 15, "scale": 0, "nonNegative": True}]}
FIXED = {"types": [{"kind": "Number", "precision": 15, "scale": 2, "nonNegative": False}]}


def _read_file(path, fixture=None):
    return read_disk(path) if fixture is None else read_fixture_file(fixture, path)


def _seed(form, directory, project=PROJECT, create=True):
    if create:
        assert_ok(call("create_metadata", {"projectName": project, "fqn": form}), "seed managed form")
    attr = form + ".Attribute.Sheet1092"
    assert_ok(call("create_metadata", {"projectName": project, "fqn": attr}), "seed form attribute")
    assert_ok(call("modify_metadata", {"projectName": project, "fqn": attr, "properties": [
        {"name": "valueType", "value": {"types": [{"kind": "SpreadsheetDocument"}]}}]}),
        "select SpreadsheetDocument and its native ext-info")
    wait_for_project_ready()
    return attr, directory + "/Attributes/Sheet1092/ExtInfo/SpreadsheetData.mxlx"


def _modify(fqn, payload, project=PROJECT):
    result = call("template_content", {"method": "modify", "projectName": project,
                                      "fqn": fqn, "template": payload})
    assert_ok(result, "author spreadsheet values")
    assert result.structured["persisted"] is True, result.structured
    assert result.structured["fqn"] == fqn, result.structured
    return result


def _read(fqn, project=PROJECT, **kwargs):
    result = call("template_content", dict(method="read", projectName=project, fqn=fqn, **kwargs))
    assert_ok(result, "inspect spreadsheet values")
    assert "writtenProjects" not in result.structured and "persisted" not in result.structured, result.structured
    return result.structured["template"]


def _disk_format(xml, row, col):
    root = ET.fromstring(xml)
    for item in root.findall(S + "rowsItem"):
        if int(item.findtext(S + "index", "0")) != row:
            continue
        previous = -1
        for cell in item.findall(S + "row/" + S + "c"):
            previous = int(cell.findtext(S + "i", str(previous + 1)))
            if previous == col:
                index = int(cell.findtext(S + "c/" + S + "f", "0"))
                assert index > 0, (row, col, xml)
                return root.findall(S + "format")[index - 1]
    raise AssertionError("Missing serialized cell (%d,%d): %s" % (row, col, xml))


def _assert_number_on_disk(xml, col, scale, sign, protection):
    fmt = _disk_format(xml, 0, col)
    assert fmt.findtext(S + "containsValue") == "true", ET.tostring(fmt)
    assert fmt.findtext(S + "protection") == protection, ET.tostring(fmt)
    td = fmt.find(S + "valueType")
    assert td is not None, ET.tostring(fmt)
    assert td.findtext(V + "Type") == "xs:decimal", ET.tostring(td)
    q = td.find(V + "NumberQualifiers")
    assert q is not None, ET.tostring(td)
    assert q.findtext(V + "Digits") == "15", ET.tostring(q)
    assert q.findtext(V + "FractionDigits") == str(scale), ET.tostring(q)
    assert q.findtext(V + "AllowedSign") == sign, ET.tostring(q)


def _roundtrip(form, directory, project=PROJECT, fixture=None, create=True):
    attr, path = _seed(form, directory, project, create)
    before = tree_snapshot(fixture_rel=fixture)
    empty = _read(attr, project)
    assert empty["cells"] == [] and empty["areas"] == [], empty
    assert_tree_unchanged(before, "reading missing SpreadsheetData must create nothing", fixture_rel=fixture)
    _modify(attr, {"cells": [
        {"row": 0, "col": col, "containsValue": True, "valueType": NUMBER,
         "format": {"en": "N=0", "#": "N=neutral"}, "protection": True} for col in (0, 1)
    ] + [
        {"row": 1, "col": 0, "valueType": {"types": [{"kind": "String", "length": 42, "fixed": False}]}},
        {"row": 1, "col": 1, "valueType": {"types": [{"kind": "Date", "fractions": "Time"}]}},
        {"row": 2, "col": 0, "valueType": {"types": [{"kind": "Boolean"}]}},
        {"row": 3, "col": 0, "text": "Control1092"},
    ], "areas": [{"name": "Sum", "fromRow": 0, "fromCol": 0, "toRow": 0, "toCol": 0},
                 {"name": "Empty", "fromRow": 10, "fromCol": 10, "toRow": 10, "toCol": 10}],
       "merges": [{"fromRow": 3, "fromCol": 0, "toRow": 3, "toCol": 1}]}, project)
    # No MCP call between the mutation and its disk oracle.
    initial = _read_file(path, fixture)
    _assert_number_on_disk(initial, 0, 0, "Nonnegative", "true")
    _assert_number_on_disk(initial, 1, 0, "Nonnegative", "true")
    _modify(attr, {"cells": [{"row": 0, "col": 0, "valueType": FIXED,
                             "format": "N=2", "protection": False}]}, project)
    changed = _read_file(path, fixture)
    _assert_number_on_disk(changed, 0, 2, "Any", "false")
    _assert_number_on_disk(changed, 1, 0, "Nonnegative", "true")
    assert "Control1092" in changed, changed
    assert len(ET.fromstring(changed).findall(S + "merge")) == 1, changed
    assert_ok(call("clean_project", {"projectName": project}), "reload authored spreadsheet from disk")
    wait_for_project_ready()
    before = tree_snapshot(fixture_rel=fixture)
    result = _read(attr, project)
    values = {(cell["row"], cell["col"]): cell for cell in result["cells"]}
    assert values[0, 0]["valueType"] == FIXED, values
    assert values[0, 0]["format"] == {"en": "N=2", "#": "N=neutral"}, values
    assert values[0, 0]["protection"] is False and values[0, 0]["containsValue"] is True, values
    assert values[0, 1]["valueType"] == NUMBER and values[0, 1]["protection"] is True, values
    assert values[1, 0]["valueType"] == {"types": [{"kind": "String", "length": 42, "fixed": False}]}, values
    assert values[1, 1]["valueType"] == {"types": [{"kind": "Date", "fractions": "Time"}]}, values
    assert values[2, 0]["valueType"] == {"types": [{"kind": "Boolean"}]}, values
    assert _read(attr, project, areaName="sum")["cells"][0]["valueType"] == FIXED
    blank = _read(attr, project, areaName="Empty")["cells"]
    assert len(blank) == 1 and (blank[0]["row"], blank[0]["col"]) == (10, 10), blank
    assert _read_file(path, fixture) == changed, "read after reload must preserve bytes"
    assert_tree_unchanged(before, "read and named area inspection must be read-only", fixture_rel=fixture)


@e2e_test(tool="template_content", kind="write-metadata")
def test_owned_form_spreadsheet_values_survive_reload():
    _roundtrip("Catalog.Catalog.Form.E2ESheet1092", "src/Catalogs/Catalog/Forms/E2ESheet1092")


@e2e_test(tool="template_content", kind="write-metadata")
def test_common_form_spreadsheet_values_survive_reload():
    _roundtrip("CommonForm.E2ESheet1092", "src/CommonForms/E2ESheet1092")


@e2e_test(tool="template_content", kind="write-metadata")
def test_form_spreadsheet_is_created_without_a_preliminary_read_or_editor():
    attr, path = _seed("CommonForm.E2EDirectSheet1092", "src/CommonForms/E2EDirectSheet1092")
    file = Path(PROJECT_DIR, path)
    assert not file.exists(), "new SpreadsheetDocument attribute must have no SpreadsheetData resource"
    _modify(attr, {"cells": [{"row": 0, "col": 0, "containsValue": True,
                             "valueType": FIXED, "protection": False}]})
    assert file.is_file(), "the first write must create SpreadsheetData.mxlx before returning"
    xml = read_disk(path)
    _assert_number_on_disk(xml, 0, 2, "Any", "false")
    assert_ok(call("clean_project", {"projectName": PROJECT}), "reload directly created spreadsheet")
    wait_for_project_ready()
    before = tree_snapshot()
    cell = _read(attr)["cells"][0]
    assert cell["valueType"] == FIXED and cell["containsValue"] is True, cell
    assert cell["protection"] is False, cell
    assert read_disk(path) == xml, "read must preserve the directly created resource"
    assert_tree_unchanged(before, "directly created SpreadsheetData read must change nothing")


@e2e_test(tool="template_content", kind="write-metadata")
def test_duplicate_primitive_cell_types_are_atomic_for_forms_and_templates():
    attr, path = _seed("CommonForm.E2EDuplicate1092", "src/CommonForms/E2EDuplicate1092")
    assert not Path(PROJECT_DIR, path).exists(), "duplicate refusals must start without SpreadsheetData"
    template = "Catalog.Catalog.Template.E2EDuplicate1092"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": template}), "seed duplicate type template")
    wait_for_project_ready()
    _modify(template, {"cells": [{"row": 0, "col": 0, "containsValue": True,
                                 "valueType": FIXED, "protection": False}]})
    _assert_number_on_disk(read_disk("src/Catalogs/Catalog/Templates/E2EDuplicate1092/Template.mxlx"),
                           0, 2, "Any", "false")
    for fqn in (attr, template):
        model_before = _read(fqn)["cells"]
        before = tree_snapshot()
        for english, russian, qualifiers in (
            ("Number", "\u0427\u0438\u0441\u043b\u043e", ({"precision": 10}, {"precision": 15})),
            ("String", "\u0421\u0442\u0440\u043e\u043a\u0430", ({"length": 10}, {"length": 80})),
            ("Date", "\u0414\u0430\u0442\u0430", ({"fractions": "Date"}, {"fractions": "Time"})),
            ("Boolean", "\u0411\u0443\u043b\u0435\u0432\u043e", ({}, {})),
        ):
            aliases = [(english, english), (english, russian), (russian, english), (russian, russian),
                       (english.lower(), " " + russian.upper() + " ")]
            if english == "Boolean":
                aliases.append(("bool", russian))
            for first, second in aliases:
                types = [dict(kind=first, **qualifiers[0]), dict(kind=second, **qualifiers[1])]
                error = assert_error(call("template_content", dict(method="modify", projectName=PROJECT, fqn=fqn,
                    template={"cells": [{"row": 0, "col": 0, "text": "must rollback"},
                                        {"row": 0, "col": 1, "valueType": {"types": types}}]})),
                    "refuse duplicate primitive kinds before any cell is applied")
                assert_error_quality(error, names=["cells[1].valueType", second],
                                     suggests=["use each primitive kind only once"])
                assert "type.types[1]" in error and "Duplicate" in error, error
                assert_tree_unchanged(before, "duplicate types must preserve every file")
        assert _read(fqn)["cells"] == model_before, "duplicate refusal must preserve the model"
        assert_tree_unchanged(before, "read after refused duplicates must create nothing")
    assert not Path(PROJECT_DIR, path).exists(), "refusals must roll back new SpreadsheetData attachment"


@e2e_test(tool="template_content", kind="write-metadata")
def test_extension_local_and_adopted_forms_keep_the_base_unchanged():
    base = tree_snapshot()
    try:
        _roundtrip("Catalog.Catalog.Form.E2ESheet1092", "src/Catalogs/Catalog/Forms/E2ESheet1092",
                   TESTS_PROJECT, TESTS_PROJECT_REL)
        _roundtrip("Catalog.Catalog.Form.ItemForm", "src/Catalogs/Catalog/Forms/ItemForm",
                   TESTS_PROJECT, TESTS_PROJECT_REL, create=False)
        assert_tree_unchanged(base, "extension spreadsheets must not alter base forms")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("form spreadsheet failure")
        raise
    else:
        restore_extension_fixture("form spreadsheet success")


@e2e_test(tool="template_content", kind="write-metadata")
def test_reader_loads_independent_resource_and_writer_copies_its_shared_format():
    attr, path = _seed("Catalog.Catalog.Form.E2EIndependent1092",
                       "src/Catalogs/Catalog/Forms/E2EIndependent1092")
    # Independent XML seed: no call to the spreadsheet writer has occurred in this test.
    xml = '''<?xml version="1.0" encoding="UTF-8"?>
<document xmlns="http://v8.1c.ru/8.2/data/spreadsheet"
 xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:xs="http://www.w3.org/2001/XMLSchema">
 <languageSettings><currentLanguage>en</currentLanguage><defaultLanguage>en</defaultLanguage>
 <languageInfo><id>en</id><code>English</code><description>English</description></languageInfo></languageSettings>
 <columns><size>2</size></columns><rowsItem><index>0</index><row>
 <c><i>0</i><c><f>1</f></c></c><c><i>1</i><c><f>1</f></c></c></row></rowsItem><height>1</height>
 <format><containsValue>true</containsValue><protection>true</protection><valueType><v8:Type>xs:decimal</v8:Type>
 <v8:NumberQualifiers><v8:Digits>15</v8:Digits><v8:FractionDigits>0</v8:FractionDigits>
 <v8:AllowedSign>Nonnegative</v8:AllowedSign></v8:NumberQualifiers></valueType></format></document>'''
    file = Path(PROJECT_DIR, path)
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(xml, encoding="utf-8")
    assert_ok(call("clean_project", {"projectName": PROJECT}), "load independent SpreadsheetData")
    wait_for_project_ready()
    before = tree_snapshot()
    cells = _read(attr)["cells"]
    assert [cell["valueType"] for cell in cells] == [NUMBER, NUMBER], cells
    assert_tree_unchanged(before, "independent resource read must not materialize or rewrite")
    _modify(attr, {"cells": [{"row": 0, "col": 0, "valueType": FIXED, "protection": False}]})
    changed = read_disk(path)
    _assert_number_on_disk(changed, 0, 2, "Any", "false")
    _assert_number_on_disk(changed, 1, 0, "Nonnegative", "true")
    assert_ok(call("clean_project", {"projectName": PROJECT}), "reload independent edited spreadsheet")
    wait_for_project_ready()
    cells = _read(attr)["cells"]
    assert [cell["valueType"] for cell in cells] == [FIXED, NUMBER], cells


@e2e_test(tool="template_content", kind="write-metadata")
def test_template_value_keys_use_the_same_contract():
    fqn = "Catalog.Catalog.Template.E2EValues1092"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed spreadsheet template")
    wait_for_project_ready()
    _modify(fqn, {"cells": [{"row": 0, "col": 0, "containsValue": True, "valueType": FIXED,
                             "format": "N=2", "protection": False}]})
    path = "src/Catalogs/Catalog/Templates/E2EValues1092/Template.mxlx"
    _assert_number_on_disk(read_disk(path), 0, 2, "Any", "false")
    assert_ok(call("clean_project", {"projectName": PROJECT}), "reload template values")
    wait_for_project_ready()
    cell = _read(fqn)["cells"][0]
    assert cell["valueType"] == FIXED and cell["format"] == {"en": "N=2"}, cell
    assert cell["containsValue"] is True and cell["protection"] is False, cell


@e2e_test(tool="template_content", kind="read")
def test_invalid_form_targets_are_actionable_and_leave_no_diff():
    for fqn, advice in (
        ("CommonForm.Form.Attribute.Missing1092", "get_metadata_details"),
        ("Catalog.Catalog.Form.ItemForm.Attribute.Object", "modify_metadata"),
        ("Catalog.Catalog.Form.ItemForm.Field.Code", "top-level form Attribute"),
        ("Catalog.Catalog.Form.ItemForm.Attribute.Object.Column.X", "top-level form Attribute"),
    ):
        for method in ("read", "modify"):
            args = dict(method=method, projectName=PROJECT, fqn=fqn)
            if method == "modify":
                args["template"] = {"cells": [{"row": 0, "col": 0, "containsValue": True}]}
            error = assert_error(call("template_content", args), "refuse invalid spreadsheet target")
            assert_error_quality(error, names=[fqn], suggests=[advice])
    assert_no_diff("invalid form spreadsheet targets must change nothing")


@e2e_test(tool="template_content", kind="write-metadata")
def test_invalid_value_properties_are_atomic():
    attr, _ = _seed("Catalog.Catalog.Form.E2ERefusal1092", "src/Catalogs/Catalog/Forms/E2ERefusal1092")
    before = tree_snapshot()
    for bad in ({"containsValue": "yes"}, {"protection": 1}, {"format": True},
                {"format": {"unknown1092": "N=2"}}, {"valueType": {"types": [{"kind": "ValueTable"}]}},
                {"valueType": {"types": [{"kind": "Number", "precision": 15, "scale": 16}]}},
                {"valueType": {"types": [{"kind": "String", "length": -1}]}},
                {"valueType": {"types": [{"kind": "Date", "fractions": "Wrong1092"}]}},
                {"unknown1092": True}):
        error = assert_error(call("template_content", dict(method="modify", projectName=PROJECT, fqn=attr,
            template={"cells": [{"row": 0, "col": 0, "text": "must rollback"},
                                dict(row=0, col=1, **bad)]})), "refuse invalid value properties")
        qualified = bad.get("valueType", {}).get("types", [{}])[0].get("kind") in ("Number", "String", "Date")
        schema_rejected = "containsValue" in bad or "protection" in bad
        # The wire validator names the allowed shape and the inputSchema recovery step before execution.
        # The contract requires an actionable correction, not the literal word "use".
        advice = "inputSchema" if schema_rejected else "Expected" if qualified else "use"
        assert_error_quality(error, names=["cells[1]"], suggests=[advice])
        if "containsValue" in bad or "protection" in bad:
            assert "true or false" in error, error
        assert_tree_unchanged(before, "refusal must roll back resource creation and all cells")


@e2e_test(tool="template_content", kind="read")
def test_form_spreadsheet_respects_vendor_lock_and_external_project_scope():
    fqn = "Catalog.Locked.Form.Any1092.Attribute.Sheet"
    error = assert_error(call("template_content", dict(method="modify", projectName=SUPPORTED_PROJECT, fqn=fqn,
        template={"cells": [{"row": 0, "col": 0, "containsValue": True}]})), "vendor lock on form owner")
    assert_error_quality(error, names=["Locked"], suggests=["support"])
    assert_no_diff_rel(SUPPORTED_REL, "spreadsheet route must not bypass vendor support")
    foreign = "Catalog.Catalog.Form.ItemForm.Attribute.Sheet"
    error = assert_error(call("template_content", dict(method="read", projectName=EXT_OBJECTS_PROJECT, fqn=foreign)),
                         "external project must not resolve a form in its base configuration")
    assert_error_quality(error, names=[foreign], suggests=["project"])
    assert_no_diff_rel(EXT_OBJECTS_REL, "cross-project spreadsheet refusal")
    assert_no_diff("cross-project spreadsheet refusal must preserve the base")


def _ownership_targets(suffix):
    attr, path = _seed("CommonForm.E2EOwnership" + suffix, "src/CommonForms/E2EOwnership" + suffix)
    template = "Catalog.Catalog.Template.E2EOwnership" + suffix
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": template}), "seed ownership template")
    wait_for_project_ready()
    return ((attr, path), (template, "src/Catalogs/Catalog/Templates/E2EOwnership" + suffix + "/Template.mxlx"))


def _format_translations(fmt):
    # Native MXLX calls Format.dataFormat "format", nested inside the pooled "format" element.
    return {item.findtext(V + "lang"): item.findtext(V + "content", "")
            for item in fmt.findall(S + "format/" + V + "item")}


def _disk_inherited_format(xml, source):
    root = ET.fromstring(xml)
    if source == "document":
        owner, key = root, "defaultFormatIndex"
    else:
        assert source in ("row", "column"), source
        container = root if source == "row" else root.find(S + "columns")
        assert container is not None, xml
        items = container.findall(S + ("rowsItem" if source == "row" else "columnsItem"))
        owner = next((item.find(S + source) for item in items
                      if int(item.findtext(S + "index", "0")) == 0), None)
        key = "formatIndex"
    assert owner is not None, (source, xml)
    index = int(owner.findtext(S + key, "0"))
    formats = root.findall(S + "format")
    assert 0 < index <= len(formats), (source, index, xml)
    # The native serializer renumbers the pool; follow the owner's exported reference.
    return formats[index - 1]


def _inherited_format_xml(source):
    columns = ("<columnsItem><index>0</index><column><formatIndex>1</formatIndex></column></columnsItem>"
               if source == "column" else "")
    row = "<formatIndex>1</formatIndex>" if source == "row" else ""
    default = "<defaultFormatIndex>1</defaultFormatIndex>" if source == "document" else ""
    return ('''<?xml version="1.0" encoding="UTF-8"?>
<document xmlns="http://v8.1c.ru/8.2/data/spreadsheet"
 xmlns:v8="http://v8.1c.ru/8.1/data/core" xmlns:xs="http://www.w3.org/2001/XMLSchema">
 <languageSettings><currentLanguage>en</currentLanguage><defaultLanguage>en</defaultLanguage>
 <languageInfo><id>en</id><code>English</code><description>English</description></languageInfo></languageSettings>
 <columns><size>2</size>''' + columns + "</columns><rowsItem><index>0</index><row>" + row + '''
 <c><i>0</i><c/></c><c><i>1</i><c/></c></row></rowsItem>
 <rowsItem><index>1</index><row><c><i>0</i><c/></c><c><i>1</i><c/></c></row></rowsItem><height>2</height>
 <format><containsValue>true</containsValue><protection>true</protection><format>
 <v8:item><v8:lang>en</v8:lang><v8:content>N=old</v8:content></v8:item>
 <v8:item><v8:lang>de</v8:lang><v8:content>N=other</v8:content></v8:item>
 </format><valueType><v8:Type>xs:decimal</v8:Type>
 <v8:NumberQualifiers><v8:Digits>15</v8:Digits><v8:FractionDigits>2</v8:FractionDigits>
 <v8:AllowedSign>Any</v8:AllowedSign></v8:NumberQualifiers></valueType></format>''' + default + "</document>")


@e2e_test(tool="template_content", kind="write-metadata")
def test_inherited_format_patch_keeps_other_translations_on_both_targets():
    for fqn, path in _ownership_targets("Inheritance1092"):
        for source in ("document", "column", "row"):
            # Import an independent native-format resource: the writer cannot seed its own oracle.
            file = Path(PROJECT_DIR, path)
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(_inherited_format_xml(source), encoding="utf-8")
            assert_ok(call("clean_project", {"projectName": PROJECT}), "load inherited " + source + " format")
            wait_for_project_ready()
            initial_cells = _read(fqn)["cells"]
            initial = initial_cells[0]
            assert initial["format"] == {"en": "N=old", "de": "N=other"}, initial
            assert initial["valueOverrides"]["format"] is False, initial
            neighbor_address = (1, 0) if source == "column" else (0, 1)
            neighbor = next(cell for cell in initial_cells
                            if (cell["row"], cell["col"]) == neighbor_address)
            assert neighbor["format"] == {"en": "N=old", "de": "N=other"}, neighbor
            _modify(fqn, {"cells": [{"row": 0, "col": 0, "format": {"en": "N=new"}}]})
            xml = read_disk(path)
            own = _disk_format(xml, 0, 0)
            assert _format_translations(own) == {"en": "N=new", "de": "N=other"}, ET.tostring(own)
            for key in ("containsValue", "protection", "valueType"):
                assert own.find(S + key) is None, ET.tostring(own)
            inherited = _disk_inherited_format(xml, source)
            assert _format_translations(inherited) == {"en": "N=old", "de": "N=other"}, ET.tostring(inherited)
            assert inherited.findtext(S + "containsValue") == "true", ET.tostring(inherited)
            assert inherited.findtext(S + "protection") == "true", ET.tostring(inherited)
            assert inherited.findtext(S + "valueType/" + V + "NumberQualifiers/" + V + "FractionDigits") == "2"
            assert_ok(call("clean_project", {"projectName": PROJECT}), "reload inherited format patch")
            wait_for_project_ready()
            before = tree_snapshot()
            cells = _read(fqn)["cells"]
            cell = cells[0]
            assert cell["format"] == {"en": "N=new", "de": "N=other"}, cell
            assert cell["containsValue"] is True and cell["protection"] is True, cell
            assert cell["valueType"] == FIXED, cell
            assert cell["valueOverrides"] == dict(containsValue=False, protection=False, valueType=False, format=True)
            assert next(item for item in cells if (item["row"], item["col"]) == neighbor_address) == neighbor
            assert_tree_unchanged(before, "read inherited format must preserve every file")


@e2e_test(tool="template_content", kind="write-metadata")
def test_covered_value_patches_refuse_then_anchor_and_unmerge_roundtrip_on_both_targets():
    region = dict(fromRow=0, fromCol=0, toRow=0, toCol=1)
    for fqn, path in _ownership_targets("Merge1092"):
        _modify(fqn, {"cells": [{"row": 0, "col": 0, "containsValue": True,
                                 "valueType": NUMBER, "protection": True, "format": {"en": "N=0"}},
                                {"row": 0, "col": 1, "text": "covered1092"}], "merges": [region]})
        xml = read_disk(path)
        _assert_number_on_disk(xml, 0, 0, "Nonnegative", "true")
        assert len(ET.fromstring(xml).findall(S + "merge")) == 1, xml
        model_before = _read(fqn)["cells"]
        before = tree_snapshot()
        for patch in ({"containsValue": False}, {"valueType": FIXED}, {"format": "N=2"},
                      {"protection": False}, {"replace": True}):
            error = assert_error(call("template_content", dict(method="modify", projectName=PROJECT, fqn=fqn,
                template={"cells": [{"row": 1, "col": 0, "text": "must rollback"},
                                    dict(row=0, col=1, **patch)]})), "refuse hidden covered value write")
            assert_error_quality(error, names=["cells[1]", "row 0, col 1"], suggests=["anchor at row 0, col 0"])
            assert_tree_unchanged(before, "covered value refusal must preserve every file")
        assert _read(fqn)["cells"] == model_before, "covered refusal must preserve the model"
        _modify(fqn, {"cells": [{"row": 0, "col": 0, "valueType": FIXED, "protection": False,
                                 "containsValue": True, "format": "N=2"}]})
        xml = read_disk(path)
        _assert_number_on_disk(xml, 0, 2, "Any", "false")
        assert _format_translations(_disk_format(xml, 0, 0)) == {"en": "N=2"}, xml
        assert_ok(call("clean_project", {"projectName": PROJECT}), "reload anchor patch")
        wait_for_project_ready()
        cells = _read(fqn)["cells"]
        assert len(cells) == 2, cells
        for key in ("containsValue", "valueType", "format", "protection", "valueOverrides"):
            assert cells[0][key] == cells[1][key], cells
        assert cells[1]["valueAnchor"] == {"row": 0, "col": 0}, cells
        assert cells[0]["valueType"] == FIXED and cells[0]["protection"] is False, cells
        assert cells[1]["text"] == "covered1092", cells
        _modify(fqn, {"unmerges": [region], "cells": [{"row": 0, "col": 1, "containsValue": True,
                    "valueType": NUMBER, "protection": True, "format": "N=0"}]})
        xml = read_disk(path)
        assert ET.fromstring(xml).findall(S + "merge") == [], xml
        _assert_number_on_disk(xml, 0, 2, "Any", "false")
        _assert_number_on_disk(xml, 1, 0, "Nonnegative", "true")
        assert_ok(call("clean_project", {"projectName": PROJECT}), "reload freed coordinate patch")
        wait_for_project_ready()
        before = tree_snapshot()
        cells = _read(fqn)["cells"]
        assert cells[0]["valueType"] == FIXED and cells[1]["valueType"] == NUMBER, cells
        assert cells[0]["protection"] is False and cells[1]["protection"] is True, cells
        assert cells[0]["format"] == {"en": "N=2"} and cells[1]["format"] == {"en": "N=0"}, cells
        assert "valueAnchor" not in cells[1] and cells[1]["text"] == "covered1092", cells
        assert_tree_unchanged(before, "reading anchor and freed values must preserve every file")
