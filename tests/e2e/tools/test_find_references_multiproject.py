"""#1095: exact manager/metadata/register-records call sites in the base/extension fixtures.

Setup writes metadata, so these tests require model isolation despite testing a reader.
The first find runs before source/model read-back to preserve a useful cold-index trace.
A warning never substitutes for an expected settled call site.
"""

import re

from harness import (
    module_address,
    module_file,
    call, assert_ok, assert_contains, assert_not_contains, assert_no_diff, assert_no_diff_rel,
    read_disk, read_fixture_file, tree_snapshot, assert_tree_unchanged,
    restore_extension_fixture, wait_for_named_projects_ready, e2e_test,
    PROJECT, TESTS_PROJECT, TESTS_PROJECT_REL, EXT_OBJECTS_PROJECT,
)


COMMON = module_file("CommonModules/E2E1095Refs/Module.bsl", "CommonModule.E2E1095Refs", "Module")
FORM = module_file("Catalogs/Catalog/Forms/ItemForm/Module.bsl", "Catalog.Catalog.Form.ItemForm", "Module")
EXT_COMMON = module_file("CommonModules/tests_E2E1095Refs/Module.bsl", "CommonModule.tests_E2E1095Refs", "Module")
DOCUMENT = module_file("Documents/tests_E2E1095Doc/ObjectModule.bsl", "Document.tests_E2E1095Doc", "ObjectModule")
# How find_references names each module row: its fqn + moduleType, another project in parentheses.
COMMON_ROW = "CommonModule.E2E1095Refs Module"
FORM_ROW = "Catalog.Catalog.Form.ItemForm Module"
EXT_COMMON_ROW = "CommonModule.tests_E2E1095Refs Module (project " + TESTS_PROJECT + ")"
DOCUMENT_ROW = "Document.tests_E2E1095Doc ObjectModule"
REGISTER = "AccumulationRegister.tests_E2E1095Stock"
REGISTER_RU_NAME = "tests_\u041e\u0441\u0442\u0430\u0442\u043a\u04381095"
REGISTER_RU = "AccumulationRegister." + REGISTER_RU_NAME
RECORDS_RU = "\u0414\u0432\u0438\u0436\u0435\u043d\u0438\u044f"

# Escaped real BSL tokens keep the Python source encoding-independent.
REG_RU = "\u0420\u0435\u0433\u0438\u0441\u0442\u0440\u044b\u0421\u0432\u0435\u0434\u0435\u043d\u0438\u0439"
SLICE_RU = "\u0421\u0440\u0435\u0437\u041f\u043e\u0441\u043b\u0435\u0434\u043d\u0438\u0445"
CAT_RU = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a\u0438"
EMPTY_RU = "\u041f\u0443\u0441\u0442\u0430\u044f\u0421\u0441\u044b\u043b\u043a\u0430"
META_RU = "\u041c\u0435\u0442\u0430\u0434\u0430\u043d\u043d\u044b\u0435"
INFO_RU = "\u0420\u0435\u0433\u0438\u0441\u0442\u0440\u0421\u0432\u0435\u0434\u0435\u043d\u0438\u0439"
CAT_TYPE_RU = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a"


def _source(form=False):
    return ("&AtServer\n" if form else "") + (
        "Procedure E2E1095Probe() Export\n"
        "    RuPrices = " + REG_RU + ".QueryPrices." + SLICE_RU + "();\n"
        "    EnPrices = InformationRegisters.QueryPrices.SliceLast();\n"
        "    RuCatalog = " + CAT_RU + ".Catalog." + EMPTY_RU + "();\n"
        "    EnCatalog = Catalogs.Catalog.EmptyRef();\n"
        "    EnMetadata = Metadata.InformationRegisters.QueryPrices;\n"
        "    RuMetadata = " + META_RU + "." + REG_RU + ".QueryPrices;\n"
        "    // InformationRegisters.QueryPrices and Catalogs.Catalog are comments only.\n"
        "EndProcedure\n"
    )


def _create(project, fqn, folder, **options):
    result = call("create_metadata", dict(projectName=project, fqn=fqn, **options))
    assert_ok(result, "seed " + project + "/" + fqn)
    name = fqn.split(".")[1]
    rel = "src/%s/%s/%s.mdo" % (folder, name, name)
    disk = read_disk(rel) if project == PROJECT else read_fixture_file(TESTS_PROJECT_REL, rel)
    assert_contains(disk, "<name>%s</name>" % name, "seed persisted before another MCP call")


def _write(project, path, source):
    result = call("write_module_source", {
        "projectName": project, **module_address(path), "mode": "replace", "overwrite": True, "source": source,
    })
    assert_ok(result, "seed source " + project + "/" + path)
    disk = read_disk("src/" + path) if project == PROJECT else read_fixture_file(TESTS_PROJECT_REL, "src/" + path)
    assert disk.removeprefix("\ufeff") == source, "seeded bytes differ at %s/%s: %r" % (project, path, disk)


def _lines(source, name):
    return {i for i, text in enumerate(source.splitlines(), 1) if name in text and not text.lstrip().startswith("//")}


def _find(project, fqn, expected):
    result = call("find_references", {"projectName": project, "objectFqn": fqn, "limit": 500})
    assert_ok(result, "#1095 settled scan " + project + "/" + fqn)
    # Print the unmodified report, including missing rows, before an assertion aborts the test.
    print("#1095 REPORT %s/%s\n%s" % (project, fqn, result.text), flush=True)
    assert_not_contains(result.text, "**Scan incomplete:**", "a warning cannot replace seeded references")
    assert_not_contains(result.text, "**Search stopped early:**", "the tiny fixture must fit the budget")
    assert_not_contains(result.text, ".bsl [", "BSL rows name the module address, never a file path")
    for module, lines in expected.items():
        rows = [row for row in result.text.splitlines() if row.startswith("- " + module + " [")]
        assert len(rows) == 1, "expected one exact module row for %s, got %r\n%s" % (module, rows, result.text)
        actual = [int(value) for value in re.findall(r"Line (\d+)", rows[0])]
        assert actual == sorted(lines), "missing, extra or duplicated lines at %s: %r != %r\n%s" % (
            module, actual, sorted(lines), result.text)
    return result


def _readback(project, path, source):
    result = call("read_module_source", {"projectName": project, **module_address(path)})
    assert_ok(result, "model read-back " + project + "/" + path)
    for line in source.splitlines():
        if line.strip():
            assert_contains(result.text, line.strip(), "seed is visible in the module model")


def _settle():
    wait_for_named_projects_ready({PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT}, ctx="#1095 seeded modules")


@e2e_test(tool="find_references", kind="write-metadata")
def test_find_references_multiproject_manager_and_metadata_lines():
    """RU/EN managers and Metadata.* in common/form modules, plus an adopted extension target."""
    common, form = _source(), _source(form=True)
    ext_source = "Procedure E2E1095Adopted() Export\n    Ref = Catalogs.Catalog.EmptyRef();\nEndProcedure\n"
    try:
        _create(PROJECT, "CommonModule.E2E1095Refs", "CommonModules", commonModuleKind="Server")
        _create(TESTS_PROJECT, "CommonModule.tests_E2E1095Refs", "CommonModules", commonModuleKind="Server")
        _write(PROJECT, COMMON, common)
        _write(PROJECT, FORM, form)
        _write(TESTS_PROJECT, EXT_COMMON, ext_source)
        _settle()
        base_before, ext_before = tree_snapshot(), tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        register_sites = {COMMON_ROW: _lines(common, "QueryPrices"), FORM_ROW: _lines(form, "QueryPrices")}
        catalog_sites = {COMMON_ROW: _lines(common, ".Catalog."), FORM_ROW: _lines(form, ".Catalog."),
                         EXT_COMMON_ROW: {2}}
        # First scans precede any BSL/model reads; later bilingual scans also provide warm controls.
        _find(PROJECT, "InformationRegister.QueryPrices", register_sites)
        _find(PROJECT, "Catalog.Catalog", catalog_sites)
        _find(PROJECT, INFO_RU + ".QueryPrices", register_sites)
        _find(PROJECT, CAT_TYPE_RU + ".Catalog", catalog_sites)
        _readback(PROJECT, COMMON, common)
        _readback(PROJECT, FORM, form)
        _readback(TESTS_PROJECT, EXT_COMMON, ext_source)
        assert_tree_unchanged(base_before, "find/read must preserve seeded base bytes")
        assert_tree_unchanged(ext_before, "find/read must preserve seeded extension bytes",
                              fixture_rel=TESTS_PROJECT_REL)
    finally:
        restore_extension_fixture("#1095 manager/metadata probes")
        assert_no_diff("base restored after #1095 setup")
        assert_no_diff_rel(TESTS_PROJECT_REL, "extension restored after #1095 setup")


@e2e_test(tool="find_references", kind="write-metadata")
def test_find_references_multiproject_extension_register_records_lines():
    """Both collection dialects resolve extension-owned EN/RU registers, with no text-only rows."""
    source = ("Procedure E2E1095Records() Export\n"
              "    Records = RegisterRecords.tests_E2E1095Stock;\n"
              "    RuRecords = " + RECORDS_RU + ".tests_E2E1095Stock;\n"
              "    NamedRecords = RegisterRecords." + REGISTER_RU_NAME + ";\n"
              "    RuNamedRecords = " + RECORDS_RU + "." + REGISTER_RU_NAME + ";\n"
              '    TextOnly = "RegisterRecords.tests_E2E1095Stock";\n'
              "    // RegisterRecords.tests_E2E1095Stock is a comment only.\n"
              "EndProcedure\n")
    try:
        _create(TESTS_PROJECT, REGISTER, "AccumulationRegisters")
        _create(TESTS_PROJECT, REGISTER_RU, "AccumulationRegisters")
        _create(TESTS_PROJECT, "Document.tests_E2E1095Doc", "Documents")
        linked = call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": "Document.tests_E2E1095Doc",
            "content": [{"op": "add", "metadata": REGISTER}, {"op": "add", "metadata": REGISTER_RU}],
        })
        assert_ok(linked, "attach the extension register to the extension document")
        disk = read_fixture_file(TESTS_PROJECT_REL, "src/Documents/tests_E2E1095Doc/tests_E2E1095Doc.mdo")
        assert_contains(disk, "<registerRecords>%s</registerRecords>" % REGISTER, "register link persisted")
        assert_contains(disk, "<registerRecords>%s</registerRecords>" % REGISTER_RU, "RU register link persisted")
        _write(TESTS_PROJECT, DOCUMENT, source)
        _settle()
        before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        _find(TESTS_PROJECT, REGISTER, {DOCUMENT_ROW: {2, 3}})
        _find(TESTS_PROJECT, REGISTER_RU, {DOCUMENT_ROW: {4, 5}})
        _readback(TESTS_PROJECT, DOCUMENT, source)
        details = call("get_metadata_details", {
            "projectName": TESTS_PROJECT, "objectFqns": ["Document.tests_E2E1095Doc"], "full": True,
        })
        assert_ok(details, "read the document's register link from the model")
        assert_contains(details.text, "tests_E2E1095Stock", "model has the configured register")
        assert_contains(details.text, REGISTER_RU_NAME, "model has the configured RU register")
        assert_tree_unchanged(before, "find/read must preserve extension seed", fixture_rel=TESTS_PROJECT_REL)
        assert_no_diff("extension-only probe must preserve the base")
    finally:
        restore_extension_fixture("#1095 extension RegisterRecords probe")
        assert_no_diff()
        assert_no_diff_rel(TESTS_PROJECT_REL)
