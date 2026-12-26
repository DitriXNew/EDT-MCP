"""
e2e tests for get_metadata_details (kind: read).

The tool resolves an array of FQNs against a project's configuration and renders
their properties as MARKDOWN (ResponseType.MARKDOWN -> assert on Result.text, not
Result.structured). It is a pure read: it must never touch the project on disk.

Two distinct error channels exist and are tested separately:

  * WHOLE-CALL errors (server sets isError via ToolResult.error): a missing
    `projectName`, a missing/empty `objectFqns`, or a non-existent project.
    These are the `assert_error` + `assert_error_quality` negative matrix.

  * PER-OBJECT resolution failures are NOT whole-call errors. A bad/non-existent
    FQN does NOT set isError; the call SUCCEEDS and the bad FQN is reported in a
    dedicated `## Errors` markdown table (FQN | Status | Reason) in the success
    body (GetMetadataDetailsTool.formatFailures / describeResolutionFailure). We
    assert that in-band channel explicitly: it is the tool's real contract, and a
    regression that promoted a per-object miss to a whole-call failure (or that
    silently dropped the failures table) must make these tests FAIL.

`projectName` and `objectFqns` are required. The controlled-mismatch view excludes
`full` and `assignable` and requires an extension project.
"""

import json
import os
import re
import xml.etree.ElementTree as ET

from harness import (
    clean_call,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    assert_no_diff_rel,
    calls_aborted,
    diff,
    poll_disk_contains_all,
    poll_disk_count,
    read_disk,
    read_fixture_file,
    restore_extension_fixture,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
    TESTS_PROJECT,
    TESTS_PROJECT_REL,
)


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_subscription_shows_event_handler_and_bounded_source_by_default():
    name = "E2ESubscriptionDetails"
    fqn = "EventSubscription." + name
    catalogs = ["E2ESource%02d" % i for i in range(1, 22)]
    for catalog in catalogs:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + catalog}), catalog)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
    wait_for_project_ready()
    items = [{"kind": "CatalogObject", "ref": catalog} for catalog in catalogs]
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": [
        {"name": "source", "value": {"types": items}},
        {"name": "event", "value": "BeforeWrite"},
        {"name": "handler", "value": "CommonModule.Calc.Add"}]}), "bind " + fqn)
    root = ET.fromstring(read_disk("src/EventSubscriptions/%s/%s.mdo" % (name, name)))
    sources = [element.text for element in root.findall("source/types")]
    assert sources == ["CatalogObject." + catalog for catalog in catalogs], sources
    assert root.findtext("event") == "BeforeWrite"
    assert root.findtext("handler") == "CommonModule.Calc.Add"
    wait_for_project_ready()

    args = {"projectName": PROJECT, "objectFqns": [fqn]}
    basic = call("get_metadata_details", args)
    assert_ok(basic)
    assert_contains(basic.text, "| source | " + ", ".join(sources[:20])
                    + ", ... (1 more) [truncated: 21 in total. Use full: true for all types] |\n"
                    "| event | BeforeWrite |\n| handler | CommonModule.Calc.Add |\n")
    assert_not_contains(basic.text, sources[-1])
    full = call("get_metadata_details", dict(args, full=True))
    assert_ok(full)
    assert_contains(full.text, "| source | " + ", ".join(sources) + " |\n")


@e2e_test(tool="get_metadata_details", kind="read")
def test_full_details_show_generated_type_ids_of_owner_and_tabular_section():
    document = ET.fromstring(read_disk("src/Documents/QueryOrder/QueryOrder.mdo"))
    section = document.find("tabularSections")
    for address in ("Document.QueryOrder", "Документ.QueryOrder"):
        full = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address], "full": True})
        assert_ok(full)
        assert_contains(full.text, "| Object | Type | typeId | valueTypeId |")
        for fqn, element in (("Document.QueryOrder", document),
                             ("Document.QueryOrder.TabularSection.Items", section)):
            for produced in element.find("producedTypes"):
                assert_contains(full.text, "| %s | %s | %s | %s |" %
                                (fqn, produced.tag, produced.attrib["typeId"], produced.attrib["valueTypeId"]))
        compact = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
        assert_ok(compact)
        assert_not_contains(compact.text, "| typeId | valueTypeId |")
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="read")
def test_controlled_mismatches_requires_extension_and_its_own_view():
    args = {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog"], "controlledMismatches": True}
    result = call("get_metadata_details", args)
    assert_error_quality(assert_error(result), names=[PROJECT], suggests=["list_projects"])
    for flag in ("full", "assignable"):
        result = call("get_metadata_details", {**args, flag: True})
        assert_error_quality(assert_error(result), names=["controlledMismatches", flag], suggests=["false", "omitted"])
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_adopted_type_cells_and_mismatch_report_use_current_base_qualifiers():
    fqn = "Catalog.Catalog.Attribute.Attribute"
    mdo = "src/Catalogs/Catalog/Catalog.mdo"

    def update_base(precision):
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "type", "value": {"types": [
                {"kind": "Number", "precision": precision, "scale": 2}]}}]}))
        root = ET.fromstring(read_disk(mdo))
        assert root.findtext("attributes/type/numberQualifiers/precision") == str(precision)

    try:
        update_base(10)
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn,
                                                "extensionProjectName": TESTS_PROJECT}))
        before = read_fixture_file(TESTS_PROJECT_REL, mdo)
        adopted = ET.fromstring(before).find("attributes")
        assert adopted.findtext("extension/typeExtension/numberQualifiers/precision") == "10"
        update_base(15)

        for address in (fqn, "Справочник.Catalog.Реквизит.Attribute"):
            for mode in ({"assignable": True}, {"full": True}):
                details = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [address], **mode})
                assert_ok(details)
                assert_contains(details.text, "Number(10, 2, Signed) (Checked)")
                assert_contains(details.text, "Base: Number(15, 2, Signed) [MISMATCH]")
        owner = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": ["Catalog.Catalog"]})
        assert_ok(owner)
        assert_contains(owner.text, "Base: Number(15, 2, Signed) [MISMATCH]")

        args = {"projectName": TESTS_PROJECT, "objectFqns": ["Справочник.Catalog"], "controlledMismatches": True}
        report = call("get_metadata_details", args)
        assert_ok(report)
        row = next(line for line in report.text.splitlines() if line.startswith("| " + fqn + " | type |"))
        assert_contains(row, "Number(10, 2, Signed) (Checked)")
        assert_contains(row, "| Number(15, 2, Signed) | MISMATCH |")
        least = call("get_metadata_details", {**args, "limit": -2147483648})
        assert_ok(least)
        rows = [line for line in least.text.splitlines() if line.startswith("| Catalog.Catalog")]
        assert len(rows) == 1, "a given limit is at least one row: %r" % rows
        later = call("get_metadata_details", {**args, "objectFqns": [fqn], "offset": 1, "limit": 1})
        assert_ok(later)
        assert_contains(later.text, "no rows at offset 1")
        assert_not_contains(later.text, "| " + fqn + " | type |")
        assert read_fixture_file(TESTS_PROJECT_REL, mdo) == before, "comparison must leave the adopted model export alone"
    finally:
        if not calls_aborted():
            restore_extension_fixture("adopted type comparison")
            assert_no_diff_rel(TESTS_PROJECT_REL)


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_http_service_url_templates_show_template_strings_methods_and_handlers_1054():
    svc = "E2EUrlTplDetails"
    base = "HTTPService.%s" % svc
    mdo = "src/HTTPServices/%s/%s.mdo" % (svc, svc)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": base}))
    wait_for_project_ready()
    for tmpl in ("Register", "Bare"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "%s.URLTemplate.%s" % (base, tmpl)}))
        wait_for_project_ready()
    method_fqn = "%s.URLTemplate.Register.Method.Post" % base
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": method_fqn}))
    wait_for_project_ready()

    # The template string, HTTP method and handler are set through the generic property surface.
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "%s.URLTemplate.Register" % base,
                                       "properties": [{"name": "template", "value": "/files/register"}]}))
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "%s.URLTemplate.Bare" % base,
                                       "properties": [{"name": "template", "value": "/results/{FileId}"}]}))
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": method_fqn,
                                       "properties": [{"name": "httpMethod", "value": "POST"},
                                                      {"name": "handler", "value": "RegisterPOST"}]}))

    # On-disk truth first: the export is asynchronous, so poll one snapshot holding all three values.
    text = poll_disk_contains_all(mdo, ["<template>/files/register</template>", "<httpMethod>POST</httpMethod>",
                                        "<handler>RegisterPOST</handler>"], ctx="url template and method export")
    root = ET.fromstring(text)
    assert root.findtext("urlTemplates[name='Register']/template") == "/files/register"
    assert root.findtext("urlTemplates[name='Register']/methods/httpMethod") == "POST"
    assert root.findtext("urlTemplates[name='Register']/methods/handler") == "RegisterPOST"

    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [base], "full": True})
    assert_ok(details)
    assert_contains(details.text, "| Name | Synonym | Template | FQN |")
    assert_contains(details.text, "| Register |  | /files/register | %s.UrlTemplate.Register |" % base)
    assert_contains(details.text, "| Bare |  | /results/{FileId} | %s.UrlTemplate.Bare |" % base)
    assert_contains(details.text, "| Url Template | Method | HTTP Method | Handler | FQN |")
    assert_contains(details.text,
                    "| Register | Post | POST | RegisterPOST | %s.UrlTemplate.Register.Method.Post |" % base)
    # A template without methods is listed explicitly, not silently dropped.
    assert_contains(details.text, "| Bare | (no methods) | - | - | - |")
    assert_not_contains(details.text, "| Name | Synonym | Type |")

    compact = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [base]})
    assert_ok(compact)
    assert_contains(compact.text, "| Register |  | /files/register |")
    assert_contains(compact.text, "| Register | Post | POST | RegisterPOST |")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_form_type_cell_caps_names_without_changing_assignable_value():
    names = ["E2ECellType%02d" % i for i in range(1, 12)]
    for name in names:
        created = call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + name})
        assert_ok(created, "seed a distinct reference type")
        assert_contains(read_disk("src/Catalogs/%s/%s.mdo" % (name, name)),
                        "<name>%s</name>" % name, "catalog declaration persisted")
    wait_for_project_ready()
    form_fqn = "Catalog.Catalog.Form.ItemForm"
    attribute_fqn = form_fqn + ".Attribute.E2ECappedTypes"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": attribute_fqn}),
              "seed the form attribute")
    assert_contains(read_disk("src/Catalogs/Catalog/Forms/ItemForm/Form.form"),
                    "<name>E2ECappedTypes</name>", "attribute persisted")
    changed = call("modify_metadata", {
        "projectName": PROJECT, "fqn": attribute_fqn,
        "properties": [{"name": "type", "value": {"types": [
            {"kind": "CatalogRef", "ref": name} for name in names]}}],
    })
    assert_ok(changed, "set eleven distinct reference types")
    stored = read_disk("src/Catalogs/Catalog/Forms/ItemForm/Form.form")
    for name in names:
        assert_contains(stored, "<types>CatalogRef.%s</types>" % name,
                        "all types persist despite the display cap")
    rendered = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [form_fqn]})
    assert_ok(rendered, "render the form type cell")
    row = next((line for line in rendered.text.splitlines()
                if line.startswith("| E2ECappedTypes |")), "")
    assert_contains(row, "CatalogRef.E2ECellType10 \u2026 (+1 more)", "ten visible types and exact tail")
    assert_not_contains(row, names[10], "eleventh type is omitted only from the cell")
    assignable = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [attribute_fqn], "assignable": True})
    assert_ok(assignable, "read back the full assignable type")
    for name in names:
        assert_contains(assignable.text, name, "the complete type value remains available")


# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_basic_details_for_catalog_and_no_mutation():
    # Catalog.Catalog is a real fixture object (TestConfiguration/src/Catalogs/Catalog).
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog"],
    })
    assert_ok(r, "get_metadata_details Catalog.Catalog (basic)")
    assert_contains(r.text, "Catalog: Catalog", "main header for the resolved Catalog object")
    assert_contains(r.text, "### Basic Properties", "basic-properties section must render")
    assert_contains(r.text, "| name | Catalog |\n| synonym | Catalog |")
    assert_not_contains(r.text, "| Name | Catalog |")
    assert_not_contains(r.text, "| Synonym | Catalog |")
    assert_contains(r.text, "| Name | Synonym | Type |", "collection headers keep their display labels")
    # Every object footers its ORIGIN. In a BASE configuration that is always "core"
    # (extension-adopted/own labels are exercised in test_extension_coverage). A
    # regression that dropped the origin footer, or mislabelled a base object, fails.
    assert_contains(r.text, "**Origin:** core", "a base object must be tagged Origin: core")
    # A resolved object must NOT appear in the failures table.
    if "## Errors" in r.text:
        raise AssertionError("Catalog.Catalog should resolve, but a ## Errors section was emitted:\n" + r.text[:400])
    assert_no_diff("get_metadata_details is read-only; must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_full_mode_emits_more_than_basic():
    # full:true triggers the dynamic-reflection dump on top of the basic header.
    # The full-only section "### All Properties" (verified live against the real
    # tool) appears in full mode and is ABSENT from basic mode. A no-op full flag
    # would make both outputs identical and fail this.
    common = {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog"]}
    r_basic = call("get_metadata_details", dict(common, full=False))
    r_full = call("get_metadata_details", dict(common, full=True))
    assert_ok(r_basic, "get_metadata_details Catalog.Catalog (basic)")
    assert_ok(r_full, "get_metadata_details Catalog.Catalog (full)")
    assert_contains(r_full.text, "Catalog: Catalog", "full mode still renders the main header")
    # Full-only reflected section (real header is "### All Properties", plus the
    # "### Attributes" table). Basic mode must NOT emit it.
    assert_contains(r_full.text, "### All Properties", "full mode must add the reflected properties section")
    assert_not_contains(r_basic.text, "### All Properties", "basic mode must NOT emit the full-only section")
    assert_no_diff("full-mode read must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_russian_type_token_resolves_to_same_object():
    # The FQN type token is bilingual: "Справочник" (Russian for Catalog) must
    # resolve to the SAME object as "Catalog" (the object Name itself is never
    # translated -- it stays "Catalog"). MetadataTypeUtils.toEnglishSingular maps
    # the Russian type token before lookup. Справочник = "Справочник".
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Справочник.Catalog"],
    })
    assert_ok(r, "get_metadata_details with Russian type token")
    # Renders as the English type + the (untranslated) Name -> "Catalog: Catalog".
    assert_contains(r.text, "Catalog: Catalog", "Russian type token must resolve to the Catalog object")
    if "## Errors" in r.text:
        raise AssertionError("Russian type token should resolve, but got a ## Errors section:\n" + r.text[:400])
    assert_no_diff("bilingual read must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_multiple_fqns_one_valid_one_missing_split_into_two_channels():
    # A batch with one resolvable and one non-existent FQN must render the good one
    # as data AND list the bad one in the ## Errors table -- a SUCCESS, not a
    # whole-call error. This is the tool's two-channel contract: a per-object miss
    # never poisons the whole call.
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog", "Catalog.NoSuchCatalog"],
    })
    assert_ok(r, "batch with one valid + one missing FQN must still succeed")
    assert_contains(r.text, "Catalog: Catalog", "the valid object renders as data")
    assert_contains(r.text, "## Errors", "the missing object goes into the failures section")
    assert_contains(r.text, "Catalog.NoSuchCatalog", "the failures table must name the bad FQN")
    assert_contains(r.text, "Object not found", "the failure reason for a non-existent object")
    assert_no_diff("read with a partial miss must not change the project")


# Every fixture kind in all four type spellings: English singular/plural, Russian
# singular/plural (the platform's Метаданные collection name; issue #1354).
_FOUR_SPELLINGS = (
    ("AccumulationRegister", "AccumulationRegisters", "РегистрНакопления", "РегистрыНакопления", "QueryStock"),
    ("Catalog", "Catalogs", "Справочник", "Справочники", "Catalog"),
    ("CommonAttribute", "CommonAttributes", "ОбщийРеквизит", "ОбщиеРеквизиты", "CommonAttribute"),
    ("CommonForm", "CommonForms", "ОбщаяФорма", "ОбщиеФормы", "Form"),
    ("CommonModule", "CommonModules", "ОбщийМодуль", "ОбщиеМодули", "Calc"),
    ("CommonTemplate", "CommonTemplates", "ОбщийМакет", "ОбщиеМакеты", "PrintForm"),
    ("Document", "Documents", "Документ", "Документы", "QueryOrder"),
    ("HTTPService", "HTTPServices", "HTTPСервис", "HTTPСервисы", "ProbeService"),
    ("InformationRegister", "InformationRegisters", "РегистрСведений", "РегистрыСведений", "QueryPrices"),
    ("SessionParameter", "SessionParameters", "ПараметрСеанса", "ПараметрыСеанса", "SessionParameter"),
    ("Subsystem", "Subsystems", "Подсистема", "Подсистемы", "Subsystem"),
)


def _main_heading(text):
    # The object's own heading: the first one after the report title (a form renders "# Form Structure: ...").
    headings = [line for line in text.splitlines() if line.startswith("#")]
    return headings[1] if len(headings) > 1 else None


@e2e_test(tool="get_metadata_details", kind="read")
def test_every_fixture_kind_resolves_in_all_four_type_spellings():
    # The Russian plural used to answer "Object not found" for most kinds (#1354).
    for spellings in _FOUR_SPELLINGS:
        name = spellings[-1]
        reference = call("get_metadata_details", {
            "projectName": PROJECT, "objectFqns": [spellings[0] + "." + name]})
        assert_ok(reference, "English singular " + spellings[0])
        heading = _main_heading(reference.text)
        assert heading and name in heading, "no main heading for %s.%s:\n%s" % (
            spellings[0], name, reference.text[:400])
        for token in spellings[1:-1]:
            fqn = token + "." + name
            r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
            assert_ok(r, "type spelling " + fqn)
            assert_not_contains(r.text, "## Errors", "the spelling must resolve: " + fqn)
            assert _main_heading(r.text) == heading, "%s rendered %r, expected %r" % (
                fqn, _main_heading(r.text), heading)
    assert_no_diff("bilingual type spellings are reads and must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_unknown_type_token_is_named_not_reported_as_a_missing_object():
    bad = "ПланыСчетовX.Main"
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [bad]})
    assert_ok(r, "an unknown type token is a per-object failure, not a whole-call error")
    assert_contains(r.text, "## Errors", "the unknown type token goes into the failures section")
    assert_contains(r.text, "Unknown metadata type 'ПланыСчетовX'", "the reason must name the bad type token")
    assert_not_contains(r.text, "Object not found",
                        "an unknown TYPE must not send the caller looking for a missing object")
    assert_no_diff("a refused type token must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# In-band per-object failure channel (call SUCCEEDS, failure reported as data)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_nonexistent_object_reported_in_errors_table_not_as_whole_call_error():
    bad = "Catalog.DefinitelyDoesNotExist"
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [bad],
    })
    # Contract: a single non-existent FQN is a per-object failure, NOT isError.
    assert_ok(r, "a non-existent FQN is reported in-band, not as a whole-call error")
    assert_contains(r.text, "## Errors", "non-existent FQN must produce the ## Errors section")
    assert_contains(r.text, bad, "the failures table must name the missing FQN")
    assert_contains(r.text, "Object not found", "the reason must say the object was not found")
    # The reason is actionable: it names the discovery tool (get_metadata_objects) to
    # obtain a valid FQN, matching the sibling tools' "Object not found" guidance.
    assert_contains(r.text, "get_metadata_objects", "the reason must point at a discovery next-step")
    assert_no_diff("a lookup miss must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_malformed_fqn_without_dot_reported_with_format_hint():
    bad = "JustAName"  # no "Type.Name" separator -> resolveObject returns null
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [bad],
    })
    assert_ok(r, "a malformed FQN is reported in-band, not as a whole-call error")
    assert_contains(r.text, "## Errors", "malformed FQN must produce the ## Errors section")
    assert_contains(r.text, bad, "the failures table must name the malformed FQN")
    # This reason IS actionable: it states the expected format and an example.
    assert_contains(r.text, "Type.Name", "the reason must state the expected FQN format")
    assert_no_diff("a malformed FQN must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# Whole-call error matrix (server sets isError)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_missing_project_name_is_error():
    r = call("get_metadata_details", {
        # projectName omitted on purpose
        "objectFqns": ["Catalog.Catalog"],
    })
    e = assert_error(r, "missing required projectName")
    # JsonUtils.requireArgument -> "projectName is required".
    assert_error_quality(e, names=["projectName"], suggests=["required"])
    # AUDIT: "projectName is required" names the missing param and says it is
    # required, but does not point at a discovery tool (list_projects) to obtain a
    # valid value. Weakly actionable. Fix-card: mention list_projects.
    assert_no_diff("a rejected call must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_missing_object_fqns_is_error():
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        # objectFqns omitted on purpose
    })
    e = assert_error(r, "missing required objectFqns")
    # GetMetadataDetailsTool: "objectFqns is required (array of FQNs like 'Catalog.Products')".
    # The message names the param AND shows the expected shape -> actionable.
    assert_error_quality(e, names=["objectFqns"], suggests=["required", "Catalog.Products"])
    assert_no_diff("a rejected call must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_empty_object_fqns_array_is_error():
    # An explicitly empty array is the same failure as omitting it: extractArrayArgument
    # yields null/empty -> the "objectFqns is required" guard fires.
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [],
    })
    e = assert_error(r, "empty objectFqns array")
    assert_error_quality(e, names=["objectFqns"], suggests=["required"])
    assert_no_diff("a rejected call must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_project_name_with_a_separator_is_not_found():
    """No project can have such a name; the answer is the one an unknown project gets."""
    bogus = "bad/name"
    r = call("get_metadata_details", {"projectName": bogus, "objectFqns": ["Catalog.Catalog"]})
    e = assert_error(r, "a project name with a separator")
    assert_error_quality(e, names=["Project not found: " + bogus], suggests=["list_projects"])
    assert_no_diff("a rejected call must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_nonexistent_project_is_error():
    bogus = "NoSuchProject_zzz"
    r = call("get_metadata_details", {
        "projectName": bogus,
        "objectFqns": ["Catalog.Catalog"],
    })
    e = assert_error(r, "non-existent project")
    # ProjectContext.exists() == false -> ProjectContext.notFoundMessage: "Project not
    # found: <name>. Use list_projects to see available projects." Names the value AND
    # points at the discovery tool.
    assert_error_quality(e, names=[bogus], suggests=["not found", "list_projects"])
    assert_no_diff("a rejected call must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# FORM structure — a form FQN renders the form's ENRICHED structure
# (folds get_form_structure; FormStructureReader.render adds visibility / dataPath /
# per-kind extras to the items outline, Main / SavedData flags to the Attributes table,
# and a new Event handlers section)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_form_fqn_renders_structure():
    # A managed-form FQN (Type.Object.Form.FormName) renders its ENRICHED STRUCTURE: items
    # outline (now with visibility / dataPath / per-kind extras), an Attributes table (now
    # carrying Main / SavedData flags) and a NEW Event handlers section -- the enrichment folded
    # into get_metadata_details by FormStructureReader.render. Seed an attribute + command,
    # then read the whole form back by its FQN.
    r1 = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Attribute.GMDFAttr"})
    assert_ok(r1, "seed form attribute")
    wait_for_project_ready()
    r2 = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command.GMDFCmd"})
    assert_ok(r2, "seed form command")
    wait_for_project_ready()
    r = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": ["Catalog.Catalog.Form.ItemForm"]})
    assert_ok(r, "get_metadata_details on a managed-form FQN")
    assert_contains(r.text, "Form Structure", "must render the form-structure heading")
    assert_contains(r.text, "## Attributes", "must render the Attributes section")
    assert_contains(r.text, "GMDFAttr", "must list the seeded form attribute")
    assert_contains(r.text, "GMDFCmd", "must list the seeded form command")
    # Enriched markers (render). The auto-generated ItemForm binds its fields to the
    # object (e.g. Object.Code / Object.Description), so the items outline now exposes their
    # dataPath. A no-op enrichment (the former plain render) would lack all three. Because the
    # dataPath marker depends on the auto-generated form actually binding a field, also assert a
    # marker the enriched render ALWAYS emits for any form (the enriched Attributes header row).
    assert_contains(r.text, "dataPath", "the enriched items outline must expose item dataPath")
    # The Attributes table gained the Main / SavedData flag columns: assert the enriched header row
    # rather than bare "Main" / "SavedData" substrings (which could match anywhere in the body).
    assert_contains(r.text, "| Main | SavedData |", "the enriched Attributes header must carry Main / SavedData columns")
    # A new, always-rendered Event handlers section (empty-section convention emits the header
    # even when the form has no handlers).
    assert_contains(r.text, "Event handlers", "the enriched structure must add an Event handlers section")


@e2e_test(tool="get_metadata_details", kind="read")
def test_common_form_fqn_renders_structure():
    # A CommonForm FQN (2-part) also renders its structure (no mutation: pure read of an existing form).
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": ["CommonForm.Form"]})
    assert_ok(r, "get_metadata_details on a CommonForm FQN")
    assert_contains(r.text, "# Form Structure: CommonForm.Form\n", "a CommonForm header keeps its canonical FQN")
    assert_contains(r.text, "## Items", "must render the Items section")
    # The enriched renderer (FormStructureReader.render) always emits the Event handlers section
    # header, even for a form that declares no handlers (empty-section convention).
    assert_contains(r.text, "Event handlers", "the enriched structure must add an Event handlers section")


@e2e_test(tool="get_metadata_details", kind="read")
def test_owned_form_headers_use_canonical_fqns_in_both_languages():
    for fqn in ("Catalog.Catalog.Form.ItemForm", "Справочник.Catalog.Форма.ItemForm"):
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(r, "owned form addressed in either language")
        assert_contains(r.text, "# Form Structure: Catalog.Catalog.Form.ItemForm\n",
                        "owned form header must use the canonical Form kind")
        assert_not_contains(r.text, "# Form Structure: Catalog.Catalog.forms.",
                            "internal EMF collection names must not leak into the header")
    assert_no_diff("form header formatting is read-only")


# ──────────────────────────────────────────────────────────────────────────────
# FORM-ROOT assignable schema — the editable form:Form object's own properties
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_on_form_root_lists_root_properties():
    fqn = "Catalog.Catalog.Form.ItemForm"
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [fqn],
        "assignable": True,
    })
    assert_ok(r, "assignable schema for the managed-form model root")
    assert_not_contains(r.text, "## Errors",
                        "a valid form root must not fall through to mdclass resolution")
    assert_contains(r.text, "## Assignable properties: " + fqn,
                    "assignable mode must render the form-root schema heading")
    for property_name in ("title", "autoTitle", "windowOpeningMode",
                          "saveDataInSettings", "autoSaveDataInSettings"):
        assert_contains(r.text, "| %s |" % property_name,
                        "the form root must expose %s" % property_name)
    assert_no_diff("reading a form root's assignable schema must not touch Form.form")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_names_the_form_root_properties_at_the_model_default():
    """Below the table, the properties whose Current is only the model default are named: they are
    not written to Form.form. A property the file does write is never named, and the Current cell
    keeps the bare value, since it is sent back to modify_metadata as it is."""
    fqn = "Catalog.Catalog.Form.ItemForm"
    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
    assert_ok(r, "assignable schema for the managed-form model root")
    marker = "At the model default (not written to the source file): "
    # The form's metadata object has its own table first (issue #995); this test reads the content root's.
    content_heading = "## Form content root assignable properties: " + fqn
    assert_contains(r.text, content_heading, "the content root's table has its own heading")
    root_section = r.text[r.text.index(content_heading):]
    lines = [l for l in root_section.splitlines() if l.startswith(marker)]
    assert len(lines) == 1, "the form root must name its defaulted properties once: %s" % r.text[:1500]
    named = [n.strip() for n in lines[0][len(marker):].rstrip(".").split(",") if n.strip()]
    assert named, "the fixture form leaves properties at their default: %r" % lines[0]
    written = {child.tag for child in ET.fromstring(read_disk(
        "src/Catalogs/Catalog/Forms/ItemForm/Form.form"))}
    assert "autoTitle" in written and "windowOpeningMode" in written, written
    # On 8.5.1+ EDT reads the <showTitle> element into showTitle851, leaving the boolean unset.
    written.discard("showTitle")
    wrongly = [n for n in named if n in written]
    assert not wrongly, "a property written to Form.form is not a default: %r" % (wrongly,)
    assert_not_contains(r.text, "(default)", "the Current cell must keep the bare value")
    assert_no_diff("reading a form root's assignable schema must not touch Form.form")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_on_form_field_lists_color_and_font_kinds():
    # Issue #660: a form item's Color / Font properties - direct and on its extInfo - are listed
    # with kinds COLOR / FONT and the value shape in the Allowed column - each shape as inline
    # code, so a Markdown renderer does not drop its <Name> as an HTML tag (issue #760).
    fqn = "Catalog.Catalog.Form.ItemForm.Field.Description"
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [fqn],
        "assignable": True,
    })
    assert_ok(r, "assignable schema for a form field")
    rows = {}
    for line in r.text.splitlines():
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if len(cells) >= 4:
            rows[cells[0]] = cells
    expected = {"titleTextColor": "COLOR", "titleBackColor": "COLOR", "titleFont": "FONT",
                "textColor": "COLOR", "backColor": "COLOR", "borderColor": "COLOR", "font": "FONT"}
    for name, kind in expected.items():
        assert name in rows, "%s must be listed as assignable on the input field: %s" % (
            name, r.text[:600])
        assert rows[name][1] == kind, "%s must have kind %s: %r" % (name, kind, rows[name])
    assert rows["titleTextColor"][3].startswith("`{color:{red,green,blue}}`"), \
        "a COLOR row must show the color value shape: %r" % (rows["titleTextColor"],)
    assert rows["titleFont"][3].startswith("`{font:{faceName?"), \
        "a FONT row must show the font value shape: %r" % (rows["titleFont"],)
    assert_no_diff("reading a form field's assignable schema must not touch Form.form")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_on_common_form_keeps_mdclass_and_adds_content_root():
    fqn = "CommonForm.Form"
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [fqn],
        "assignable": True,
    })
    assert_ok(r, "additive assignable schema for a common form")
    mdclass_heading = "## Assignable properties: " + fqn
    content_heading = "## Form content root assignable properties: " + fqn
    assert_contains(r.text, mdclass_heading,
                    "the common form must retain its mdclass assignable table")
    assert_contains(r.text, "| usePurposes | MANY_ENUM |",
                    "the mdclass table must retain the issue #510 many-enum property")
    assert_contains(r.text, "PersonalComputer, MobileDevice",
                    "the mdclass table must retain every usePurposes literal")
    assert_contains(r.text, content_heading,
                    "the form content root must be added under a distinct heading")
    assert_contains(r.text, "| autoTitle |",
                    "the additive content-root table must expose root properties")
    assert r.text.index(mdclass_heading) < r.text.index(content_heading), \
        "the mdclass table must precede the additive content-root table"
    assert_no_diff("reading a common form's two assignable surfaces must be side-effect free")


# ──────────────────────────────────────────────────────────────────────────────
# FORM-MEMBER assignable schema — a form GROUP FQN (assignable:true) lists the
# layout props nested in <extInfo> (issue #235). A form member is NOT an mdclass
# node, so the assignable view used to fail with "Object not found"; it now routes
# the FQN through modify_metadata's form resolver and renders the element's own
# features UNION its extInfo's layout props (the general reflective extInfo path).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_assignable_on_form_group_lists_extinfo_layout_props():
    # Seed a UsualGroup on the fixture form, then read its assignable schema.
    grp = "GMDAsgGrp"
    r0 = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group." + grp})
    assert_ok(r0, "seed form group " + grp)
    wait_for_project_ready()

    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog.Form.ItemForm.Group." + grp],
        "assignable": True,
    })
    assert_ok(r, "assignable schema for a form-group FQN")
    # Regression guard for the reported bug: a valid form-group FQN must resolve via the form
    # resolver, NOT be rejected as an unresolvable mdclass node.
    assert_not_contains(r.text, "Object not found",
        "a valid form-group FQN must not fail as 'Object not found'")
    if "## Errors" in r.text:
        raise AssertionError(
            "the form group should resolve, but a ## Errors section was emitted:\n" + r.text[:400])
    assert_contains(r.text, "Assignable properties",
        "assignable mode must render the schema heading for a form member")
    # The UsualGroupExtInfo layout props live INSIDE <extInfo>; the general reflective extInfo path
    # now surfaces them. `group` (the grouping layout enum) and `united` are the canonical two
    # from the issue. Assert the table CELLS (| group |) so the FQN heading's "Group" cannot match.
    assert_contains(r.text, "| group |",
        "the extInfo layout 'group' enum must be listed as assignable")
    assert_contains(r.text, "| united |",
        "the extInfo 'united' layout flag must be listed as assignable")
    # (No assert_no_diff here: the test intentionally SEEDS the group, so the tree is dirty; the
    # pure-read nature of the assignable view is covered by the mdclass assignable read tests.)


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_assignable_on_a_form_member_addressed_with_a_foreign_kind_is_refused():
    # Issue #343: the kind segment is part of the address. Reading '...Button.<a group>' used to
    # render the GROUP's schema under a Button heading; it must now fail, and the failure must name
    # the kind the element really has instead of implying it does not exist.
    grp = "GMDKindGrp"
    r0 = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Group." + grp})
    assert_ok(r0, "seed form group " + grp)
    wait_for_project_ready()

    for kind in ("Button", "Field", "Grroup"):
        r = call("get_metadata_details", {
            "projectName": PROJECT,
            "objectFqns": ["Catalog.Catalog.Form.ItemForm.%s.%s" % (kind, grp)],
            "assignable": True,
        })
        # A per-object miss is NOT a whole-call failure: the tool must still answer OK and report
        # the miss in its Errors table (asserting only on r.text would pass on an MCP-level error).
        assert_ok(r, "assignable read addressed with the foreign kind '%s'" % kind)
        assert_not_contains(r.text, "the element does not exist",
            "the reason must not claim nonexistence about an element that exists (kind '%s')" % kind)
        assert_contains(r.text, "it is a Group",
            "the failure for kind '%s' must name the kind the element really has" % kind)
        assert_contains(r.text, "Catalog.Catalog.Form.ItemForm.Group." + grp,
            "the failure for kind '%s' must spell the corrected address" % kind)
        assert_not_contains(r.text, "Assignable properties",
            "a wrongly-addressed member must not render a schema (kind '%s')" % kind)

    # The element's OWN kind still renders.
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog.Form.ItemForm.Group." + grp],
        "assignable": True,
    })
    assert_ok(r, "assignable schema by the element's own kind")
    assert_contains(r.text, "Assignable properties",
        "the correctly-addressed member must still render its schema")


@e2e_test(tool="get_metadata_details", kind="read")
def test_form_member_fqn_in_the_default_view_never_renders_the_owner():
    # The DEFAULT view once resolved the object from the first two FQN segments only, so a form-member
    # address rendered the OWNING catalog. Issue #343 requires a foreign kind to be refused.
    for fqn in ("Catalog.Catalog.Form.ItemForm.Button.Description",   # foreign kind
                "Catalog.Catalog.Form.ItemForm.Fielld.Description"):  # misspelt kind
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(r, "a form-member FQN in the default view: " + fqn)
        assert_contains(r.text, "| %s | ERROR |" % fqn, "a wrong kind must be reported, not answered")
        assert_contains(r.text, "Catalog.Catalog.Form.ItemForm.Field.Description",
            "the refusal must spell the element's real address: " + fqn)
        # '**Origin:**' is emitted only when an OBJECT's details were actually rendered.
        assert_not_contains(r.text, "**Origin:**",
            "the owning object's details must not be rendered for a member FQN: " + fqn)

    # The right kind renders the element itself (#1641), in both languages of the tokens.
    for fqn in ("Catalog.Catalog.Form.ItemForm.Field.Description",
                "Справочник.Catalog.Форма.ItemForm.Поле.Description"):
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(r, "one form element by its own FQN: " + fqn)
        assert_not_contains(r.text, "## Errors", "an existing element must not be refused: " + fqn)
        assert_contains(r.text, "# Form Element: Catalog.Catalog.Form.ItemForm.Field.Description\n")
        assert_contains(r.text, "- Description (type: FormField", "the element's own outline line")
        assert_contains(r.text, "dataPath: Object.Description", "the line carries the bound data path")
        assert_contains(r.text, "## Properties", "the element's set properties")
        assert_not_contains(r.text, "- Code (type: FormField", "a sibling is not part of the element")
        assert_not_contains(r.text, "**Origin:**", "the owner must not be rendered")

    # A handler that is not bound is an error that says so; assignable has nothing to add for one.
    handler = "Catalog.Catalog.Form.ItemForm.Field.Description.Handler.OnChange"
    for assignable in (False, True):
        h = call("get_metadata_details", {
            "projectName": PROJECT, "objectFqns": [handler], "assignable": assignable})
        assert_ok(h, "a form-handler FQN")
        assert_contains(h.text, "| %s | ERROR |" % handler, "a missing handler must be reported")
        assert_contains(h.text, "has no settable schema" if assignable else "no handler is bound to 'OnChange'")
        assert_not_contains(h.text, "assignable=true",
            "the assignable view never renders handlers - it must not be recommended for one")
    assert_no_diff("a read must not touch the project on disk")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_a_created_form_handler_reads_back_by_its_own_fqn_1641():
    form = "Catalog.Catalog.Form.ItemForm"
    bindings = (
        (form + ".Field.Description.Handler.OnChange", "GMD1641OnChange",
         "| Description | %s | GMD1641OnChange |", "Поле.Description.Обработчик.ПриИзменении", "OnChange"),
        (form + ".Handler.OnOpen", "GMD1641OnOpen",
         "| (form) | %s | GMD1641OnOpen |", "Обработчик.ПриОткрытии", "OnOpen"),
    )
    for fqn, procedure, _, _, _ in bindings:
        assert_ok(call("create_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "procedure", "value": procedure}]}), "bind " + fqn)
        wait_for_project_ready()
    for fqn, _, row, russian_tail, event in bindings:
        for address in (fqn, "Справочник.Catalog.Форма.ItemForm." + russian_tail):
            r = call("get_metadata_details", {
                "projectName": PROJECT, "objectFqns": [address], "language": "en"})
            assert_ok(r, "read one binding by its own FQN: " + address)
            assert_not_contains(r.text, "## Errors", "the created handler must be found: " + address)
            assert_contains(r.text, row % event, "the row names the element, the event and the procedure")
            assert r.text.count("| GMD1641") == 1, "only the addressed binding may be listed: " + r.text
    # The group that holds the field lists the binding too, and so does the whole form.
    field = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [form + ".Field.Description"], "language": "en"})
    assert_contains(field.text, "| Description | OnChange | GMD1641OnChange |")
    assert_not_contains(field.text, "GMD1641OnOpen", "a handler of the form root is not the field's")


def _form_page(offset=None, limit=None, fqns=("Catalog.Catalog.Form.ItemForm",)):
    arguments = {"projectName": PROJECT, "objectFqns": list(fqns)}
    if offset is not None:
        arguments["offset"] = offset
    if limit is not None:
        arguments["limit"] = limit
    result = call("get_metadata_details", arguments)
    assert_ok(result, "form page at %r" % offset)
    assert len(result.text) <= 100000, "a page must stay under the answer cap: %d" % len(result.text)
    return result.text


@e2e_test(tool="get_metadata_details", kind="read")
def test_form_elements_are_paged_by_limit_and_offset_1641():
    # '- Name (type: X' is a listed element; '- Name (continued)' an enclosing one from an earlier page.
    listed = re.compile(r"^ *- (\S+) \(type: ", re.M)
    whole = _form_page()
    names = listed.findall(whole)
    assert len(names) > 3, "the fixture form must have several elements: " + whole[:2000]
    assert_not_contains(whole, "**Elements:**", "a form that fits is not paged")

    seen, text = [], _form_page(limit=2)
    assert_contains(text, "**Elements:** %d (showing 1-2 of %d; next page: offset=2)" % (len(names), len(names)))
    for section in ("## Attributes", "## Commands", "## Event handlers"):
        assert_contains(text, section, "the first page has every short section")
    while True:
        seen += listed.findall(text)
        if "Next page: `" not in text:
            break
        following = json.loads(text.split("Next page: `", 1)[1].split("`", 1)[0])
        assert following["objectFqns"] == ["Catalog.Catalog.Form.ItemForm"], following
        assert following["limit"] == 2, following
        text = _form_page(**{key: following[key] for key in ("offset", "limit")})
    assert seen == names, "the pages list every element once, in order: %r != %r" % (seen, names)

    past = _form_page(offset=len(names))
    assert_contains(past, "**Elements:** %d (no elements at offset %d)" % (len(names), len(names)))
    assert_contains(past, "First page: `", "an offset past the end says where to start")
    for least in (0, -2147483648):
        assert_contains(_form_page(limit=least, offset=-1), "(showing 1-1 of %d;" % len(names),
                        "a given limit is at least one")
    assert_no_diff("paging is read-only")


def _seed_big_form(groups, fields):
    """Rewrites the fixture's item form with groups of fields, one handler and one command, on disk."""
    rel = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"
    text = read_disk(rel)
    items, number = [], 1000
    for i in range(groups):
        items.append("  <items xsi:type=\"form:FormGroup\">\n    <name>Group%d</name>\n    <id>%d</id>" % (i, number))
        number += 1
        for j in range(fields):
            name = "Field%dx%d" % (i, j)
            handler = ("\n      <handlers>\n        <event>OnChange</event>\n        <name>LastOnChange</name>"
                       "\n      </handlers>") if (i, j) == (groups - 1, fields - 1) else ""
            items.append(
                "    <items xsi:type=\"form:FormField\">\n      <name>%s</name>\n      <id>%d</id>\n"
                "      <title>\n        <key>en</key>\n        <value>%s</value>\n      </title>\n"
                "      <visible>true</visible>\n      <enabled>true</enabled>\n"
                "      <userVisible>\n        <common>true</common>\n      </userVisible>%s\n"
                "      <dataPath xsi:type=\"form:DataPath\">\n        <segments>Object.Description</segments>\n"
                "      </dataPath>\n      <contextMenu>\n        <name>%sContextMenu</name>\n        <id>%d</id>\n"
                "        <autoFill>true</autoFill>\n      </contextMenu>\n"
                "      <type>InputField</type>\n      <editMode>EnterOnInput</editMode>\n"
                "      <extInfo xsi:type=\"form:InputFieldExtInfo\"/>\n    </items>"
                % (name, number, "Title of %s %s" % (name, "long " * 8), handler, name, number + 1))
            number += 2
        items.append(
            "    <type>UsualGroup</type>\n    <extInfo xsi:type=\"form:UsualGroupExtInfo\">\n"
            "      <group>Vertical</group>\n    </extInfo>\n  </items>")
    marker = "  <autoCommandBar>\n"
    assert text.count(marker) == 1, "the fixture form's shape changed"
    text = text.replace(marker, "\n".join(items) + "\n" + marker)
    command = "  <commandInterface>\n"
    assert text.count(command) == 1, "the fixture form's shape changed"
    text = text.replace(command, "  <formCommands>\n    <name>Cmd1641</name>\n    <id>1</id>\n"
        "    <use>\n      <common>true</common>\n    </use>\n  </formCommands>\n" + command)
    with open(os.path.join(PROJECT_DIR, rel), "w", encoding="utf-8", newline="\n") as stream:
        stream.write(text)
    assert_ok(clean_call({"projectName": PROJECT}), "re-import the big form")
    wait_for_project_ready()


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_a_big_form_is_read_to_its_end_1641():
    _seed_big_form(30, 30)
    form = "Catalog.Catalog.Form.ItemForm"
    # Failed addresses in any number stay named, and leave the form its place.
    missing = ["Catalog.NoSuch1649x%d" % i for i in range(700)]
    text = _form_page(fqns=[form] + missing)
    assert_contains(text, "# Form Structure: " + form)
    assert [fqn for fqn in missing if "| %s | ERROR |" % fqn not in text] == [], "every failed address is named"

    text = _form_page(fqns=(form, "Catalog.Catalog", "Catalog.NoSuch1641"))
    assert_contains(text, "## Catalog: Catalog", "a big form must not push the next object out")
    assert_contains(text, "| Catalog.NoSuch1641 | ERROR |", "nor the errors")
    assert_contains(text, "| Field29x29 | OnChange | LastOnChange |", "nor its own handlers")
    assert_contains(text, "Next page: `", "the rest is announced")

    # An element of a later page keeps its parent: '- Group7 (continued)' or the group's own line.
    line = re.compile(r"^( *)- (\S+) \((type: |continued)")
    parents, page, pages = {}, _form_page(), 0
    while True:
        pages += 1
        if pages == 1:
            for part in ("| Cmd1641 |", "| Object |", "| Field29x29 | OnChange | LastOnChange |"):
                assert_contains(page, part, "the first page has every short section whole")
        path = []
        for match in filter(None, map(line.match, page.splitlines())):
            depth = len(match.group(1)) // 2
            assert depth <= len(path), "the page shows no parent for %r" % match.group(0)
            path = path[:depth] + [match.group(2)]
            if match.group(3) != "continued":
                assert match.group(2) not in parents, "listed twice: " + match.group(2)
                parents[match.group(2)] = path[-2] if depth else None
        if "Next page: `" not in page:
            break
        page = _form_page(offset=json.loads(page.split("Next page: `", 1)[1].split("`", 1)[0])["offset"])
    assert pages > 1, "the seeded form must not fit one answer"
    seeded = {name: parent for name, parent in parents.items() if name.startswith(("Group", "Field"))}
    expected = {"Group%d" % i: None for i in range(30)}
    expected.update({"Field%dx%d" % (i, j): "Group%d" % i for i in range(30) for j in range(30)})
    assert seeded == expected, "every element once under its own group: %d of %d" % (len(seeded), len(expected))

    group = _form_page(fqns=(form + ".Group.Group29",))
    assert_contains(group, "**Inside:** (form)")
    assert_contains(group, "  - Field29x0 (type: FormField", "a group is read with everything inside it")
    assert_contains(group, "| Field29x29 | OnChange | LastOnChange |", "and with the handlers bound there")
    assert_not_contains(group, "Field28x", "and without its siblings")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_an_extension_form_handler_reads_back_with_its_call_type_1641():
    form = "Catalog.Catalog.Form.ItemForm"
    handler = form + ".Field.Description.Handler.OnChange"
    try:
        assert_ok(call("adopt_metadata_object", {
            "projectName": PROJECT, "fqn": form, "extensionProjectName": TESTS_PROJECT}), "adopt the form")
        wait_for_project_ready()
        assert_ok(call("create_metadata", {
            "projectName": TESTS_PROJECT, "fqn": handler, "callType": "After",
            "properties": [{"name": "procedure", "value": "GMD1641After"}]}), "bind an extension handler")
        wait_for_project_ready()
        for address in (handler, "Справочник.Catalog.Форма.ItemForm.Поле.Description.Обработчик.ПриИзменении"):
            r = call("get_metadata_details", {
                "projectName": TESTS_PROJECT, "objectFqns": [address], "language": "en"})
            assert_ok(r, "read the extension binding: " + address)
            assert_contains(r.text, "| Description | OnChange | GMD1641After (After) |",
                "the binding carries its call type")
    finally:
        if not calls_aborted():
            restore_extension_fixture("an extension form handler")


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_reaches_a_designer_child_by_its_inherited_kind_only():
    # The other half of issue #343: the designer's own children carry no kind token of their own,
    # but a token addresses its EClass AND its subclasses - an AutoCommandBar IS a Group. So the
    # form-root command bar keeps exactly ONE supported address, and a foreign token is refused
    # ("no token denotes it" must not degrade into "every token fits").
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["Catalog.Catalog.Form.ItemForm.Group.FormCommandBar"],
        "assignable": True,
    })
    assert_ok(r, "assignable schema for the auto command bar via its inherited kind 'Group'")
    assert_contains(r.text, "Assignable properties",
        "the auto command bar must stay readable via 'Group'")

    for kind in ("Field", "Button", "Decoration", "Table", "Grroup"):
        r = call("get_metadata_details", {
            "projectName": PROJECT,
            "objectFqns": ["Catalog.Catalog.Form.ItemForm.%s.FormCommandBar" % kind],
            "assignable": True,
        })
        assert_ok(r, "assignable read of the command bar via the foreign kind '%s'" % kind)
        assert_not_contains(r.text, "Assignable properties",
            "a designer child must not answer to the foreign kind '%s'" % kind)
    assert_no_diff("an assignable read must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# TEMPLATE Data Composition Schema (СКД) structure — a template FQN whose content is a
# DataCompositionSchema renders the schema's STRUCTURE (issue #267): data sources, data sets
# (with the FULL query text in a fenced block + a fields table), calculated fields, parameters,
# and (not needed by this scenario) the default settings variant.
# A template whose content is NOT a DataCompositionSchema (a SpreadsheetDocument print form) is
# UNCHANGED: it still renders the generic object's basic info, never the DCS structure.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_dcs_template_fqn_renders_schema_structure():
    # Seed a fresh Report (the fixture ships none) and author its Data Composition Schema via the
    # dedicated `dcs` tool — a query data set with an explicit query text + field, a calculated
    # field, and an untyped parameter. The first write find-or-creates the report's main DCS
    # template under the platform-default name (ОсновнаяСхемаКомпоновкиДанных).
    report = "GMDDcsReport"
    fqn = "Report." + report
    r0 = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r0, "seed report " + fqn)
    wait_for_project_ready()

    query_marker = "GMDDcsSource"                     # a query-only table alias
    query = "SELECT " + query_marker + ".Ref AS Ref FROM Catalog.Catalog AS " + query_marker
    field_path = "GMDDcsFieldRef"                      # authored dataset field dataPath
    calc_path = "GMDDcsMargin"                         # calculated field dataPath
    calc_expr = "GMDDcsRevenue - GMDDcsCost"           # calculated field expression
    parameter = "GMDDcsParam"                          # schema parameter name

    r1 = call("dcs", {
        "projectName": PROJECT,
        "fqn": fqn,
        "action": "upsert",
        "type": "schema",
        "body": {
            "dataSets": [{
                "name": "DataSet1",
                "type": "query",
                "query": query,
                "autoFillFields": False,
                "fields": [{"dataPath": field_path, "title": "GMDFieldTitle"}],
            }, {
                "name": "Combined", "type": "union",
                "items": [{"name": "Retail", "type": "query", "autoFillFields": False,
                           "query": "SELECT 1 AS Amount", "fields": [{"dataPath": "Amount", "field": "Amount"}]}],
            }],
            "calculatedFields": [{"dataPath": calc_path, "expression": calc_expr, "title": "Margin"}],
            "parameters": [{"name": parameter, "title": "GMDParamTitle"}],
        },
    })
    assert_ok(r1, "author dataSet + calculatedField + parameter on the fresh report")
    wait_for_project_ready()

    # The Cyrillic default DCS template name the platform pre-fills for a report's main schema
    # (matches EDT's own designer default).
    template_name = "ОсновнаяСхема" \
        "КомпоновкиДанных"
    template_fqn = fqn + ".Template." + template_name

    r2 = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": [template_fqn],
    })
    assert_ok(r2, "get_metadata_details on the report's DCS template FQN")
    if "## Errors" in r2.text:
        raise AssertionError(
            "the DCS template FQN should resolve, but a ## Errors section was emitted:\n" + r2.text[:600])
    assert_contains(r2.text, "Data Composition Schema", "must render the DCS structure heading")
    assert_contains(r2.text, "## Data sets", "must render the Data sets section")
    # The FULL query text lands verbatim inside a fenced code block, not a mangled table cell.
    assert_contains(r2.text, "```sql", "the query text must be in a fenced code block")
    assert_contains(r2.text, query, "the FULL query text must be present verbatim")
    assert_contains(r2.text, field_path, "the authored dataset field's dataPath must be listed")
    part = template_fqn + "#/dataSets/Combined/items/Retail"
    assert_contains(r2.text, "| Retail | " + part + " | " + part + "/query |")
    assert_not_contains(r2.text, "/items/items/")
    assert_contains(r2.text, "## Calculated fields", "must render the Calculated fields section")
    assert_contains(r2.text, calc_path, "the calculated field's dataPath must be listed")
    assert_contains(r2.text, calc_expr, "the calculated field's expression must be listed")
    assert_contains(r2.text, "## Parameters", "must render the Parameters section")
    assert_contains(r2.text, parameter, "the schema parameter's name must be listed")
    # (No assert_no_diff: the test intentionally seeds a Report and authors its DCS content, so the
    # tree is dirty by design — kind="write-metadata" resets it after the test.)


@e2e_test(tool="get_metadata_details", kind="read")
def test_non_dcs_template_fqn_renders_basic_info_unchanged():
    # A template FQN whose content is NOT a DataCompositionSchema (the real fixture common template
    # CommonTemplate.PrintForm is a SpreadsheetDocument print form, per test_get_template_screenshot.py)
    # must behave EXACTLY as before #267: no DCS structure, just the generic object's basic info.
    r = call("get_metadata_details", {
        "projectName": PROJECT,
        "objectFqns": ["CommonTemplate.PrintForm"],
    })
    assert_ok(r, "get_metadata_details on a non-DCS common template")
    if "## Errors" in r.text:
        raise AssertionError(
            "CommonTemplate.PrintForm should resolve, but a ## Errors section was emitted:\n" + r.text[:400])
    assert_not_contains(r.text, "Data Composition Schema",
        "a non-DCS template must NOT render the DCS structure heading")
    assert_contains(r.text, "PrintForm", "the template's own name must still appear")
    assert_no_diff("a non-DCS template read must not change the project")


# ──────────────────────────────────────────────────────────────────────────────
# TYPE-SPECIFIC PROPERTIES (issue #288) — a ScheduledJob / CommonModule / an
# InformationRegister dimension's Indexing render in the DEFAULT (non-full) view.
# modify_metadata already WRITES these; before this fix, get_metadata_details rendered
# only Name/Synonym for the first two and never showed a dimension's Indexing at all -
# reading them back was impossible. The fixture ships no ScheduledJob and no
# InformationRegister, and its CommonModules (Calc/Error/OK) are reused by many other
# e2e tests, so - mirroring the DCS-template test's "seed a FRESH object rather than
# perturb a shared fixture" pattern - each test here seeds its OWN top object via
# create_metadata (kind="write-metadata" resets the tree afterward).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_scheduled_job_properties_rendered_in_basic_view():
    job = "GMDJob"
    fqn = "ScheduledJob." + job
    r0 = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r0, "seed " + fqn)
    wait_for_project_ready()

    r1 = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [
            {"name": "methodName", "value": "Calc.Add"},
            {"name": "use", "value": True},
            {"name": "restartCountOnFailure", "value": 3},
            {"name": "restartIntervalOnFailure", "value": 60},
            {"name": "key", "value": "GMDJobKey"},
        ],
    })
    assert_ok(r1, "set ScheduledJob execution properties")
    wait_for_project_ready()

    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(r, "get_metadata_details on the seeded ScheduledJob")
    if "## Errors" in r.text:
        raise AssertionError(fqn + " should resolve, but a ## Errors section was emitted:\n" + r.text[:400])
    # The type-specific Properties table (issue #288) - the details view used to show only
    # Name/Synonym for a ScheduledJob; modify_metadata already wrote these back.
    assert_contains(r.text, "### Properties", "must render the type-specific Properties section")
    assert_contains(r.text, "| methodName | CommonModule.Calc.Add |", "the stored methodName must round-trip")
    assert_contains(r.text, "| use | Yes |", "use=true must render as Yes")
    assert_contains(r.text, "| restartCountOnFailure | 3 |", "the written restart count must round-trip")
    assert_contains(r.text, "| restartIntervalOnFailure | 60 |",
        "the written restart interval must round-trip")
    assert_contains(r.text, "| key | GMDJobKey |", "the written key must round-trip")
    # Schedule is rendered as presence ("set"/"-") via eIsSet, never a raw dump. Whether a
    # create_metadata-seeded job counts as having an explicitly-set schedule is platform-dependent,
    # so assert only that the row is present with one of the two presence tokens (never an object dump).
    assert_contains(r.text, "| schedule |", "the schedule row (presence) must be rendered")
    assert_not_contains(r.text, "@", "the schedule cell must never be a raw object dump")
    # Full mode must ALSO keep the type-specific table (the universal reflective dump omits the
    # transient Schedule reference, so full mode would otherwise lose information - see issue #288).
    r_full = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "full": True})
    assert_ok(r_full, "get_metadata_details on the seeded ScheduledJob (full)")
    assert_contains(r_full.text, "### Properties",
        "full mode must still render the type-specific Properties table (no info loss)")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_common_module_properties_rendered_in_basic_view():
    # A FRESH module (not the shared CommonModule.Calc/Error/OK fixture many other tests depend on).
    module = "GMDMod"
    fqn = "CommonModule." + module
    r0 = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r0, "seed " + fqn)
    wait_for_project_ready()

    r1 = call("modify_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [
            {"name": "server", "value": True},
            {"name": "serverCall", "value": False},
            {"name": "global", "value": True},
            # The EMF enum LITERAL (as modify_metadata's validator reports: "Allowed: DontUse,
            # DuringRequest, DuringSession") - NOT the Java constant name DURING_SESSION.
            {"name": "returnValuesReuse", "value": "DuringSession"},
        ],
    })
    assert_ok(r1, "set CommonModule context-availability flags")
    wait_for_project_ready()

    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
    assert_ok(r, "get_metadata_details on the seeded CommonModule")
    if "## Errors" in r.text:
        raise AssertionError(fqn + " should resolve, but a ## Errors section was emitted:\n" + r.text[:400])
    assert_contains(r.text, "### Properties", "must render the type-specific Properties section")
    assert_contains(r.text, "| server | Yes |", "server=true must round-trip as Yes")
    # false is a real, meaningful value here - it must render as No, never be omitted from the table.
    assert_contains(r.text, "| serverCall | No |", "serverCall=false must round-trip as No, not be omitted")
    assert_contains(r.text, "| global | Yes |", "global=true must round-trip as Yes")
    assert_contains(r.text, "| returnValuesReuse | DuringSession |")
    assert_not_contains(r.text, "| Server Call |")
    assert_not_contains(r.text, "| Return Values Reuse |")
    # Never a raw Java object dump of the enum (would contain '@' + a hashcode).
    assert_not_contains(r.text, "@", "the enum cell must never be a raw object dump")
    # Full mode must ALSO render the type-specific table (no information loss vs basic - issue #288).
    r_full = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "full": True})
    assert_ok(r_full, "get_metadata_details on the seeded CommonModule (full)")
    assert_contains(r_full.text, "### Properties",
        "full mode must still render the type-specific Properties table (no info loss)")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_information_register_dimension_indexing_rendered():
    # No InformationRegister ships in the baseline fixture (test_create_metadata.py's
    # test_create_register_then_resource_member: "No register in the baseline") -> seed one + a
    # Dimension member, mirroring test_create_dimension_member_on_register.
    reg = "GMDReg"
    reg_fqn = "InformationRegister." + reg
    r0 = call("create_metadata", {"projectName": PROJECT, "fqn": reg_fqn})
    assert_ok(r0, "seed " + reg_fqn)
    wait_for_project_ready()

    dim = "GMDDim"
    r1 = call("create_metadata", {
        "projectName": PROJECT, "fqn": "%s.Dimension.%s" % (reg_fqn, dim)})
    assert_ok(r1, "seed Dimension member on the register")
    wait_for_project_ready()

    # Read BEFORE setting a non-default Indexing - the section must already render (dimensions
    # exist), just with whatever the platform default is.
    r_before = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [reg_fqn]})
    assert_ok(r_before, "get_metadata_details on the register before setting Indexing")
    assert_contains(r_before.text, "### Dimension Indexing",
        "the Dimension Indexing section must render as soon as a dimension exists")
    assert_contains(r_before.text, dim, "the seeded dimension must be listed by name")

    r2 = call("modify_metadata", {
        "projectName": PROJECT, "fqn": "%s.Dimension.%s" % (reg_fqn, dim),
        # The Java enum constant name (case-insensitive match against either the EMF literal or the
        # constant name, per MetadataPropertyIntrospector.resolveEnumLiteral).
        "properties": [{"name": "indexing", "value": "INDEX"}],
    })
    assert_ok(r2, "set the dimension's indexing")
    wait_for_project_ready()

    r_after = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [reg_fqn]})
    assert_ok(r_after, "get_metadata_details on the register after setting Indexing")
    assert_contains(r_after.text, "### Dimension Indexing", "the section must still render")
    assert_contains(r_after.text, dim, "the seeded dimension must still be listed by name")
    # The write must be OBSERVABLE: the rendered Indexing cell for this dimension must differ from
    # its pre-write rendering (avoids hard-coding the exact enum literal string, which is an internal
    # EMF codegen detail this test should not need to know).
    if r_before.text == r_after.text:
        raise AssertionError(
            "setting the dimension's indexing must change the rendered details, but the "
            "before/after output is byte-identical:\n" + r_after.text[:600])
    # Indexing is emitted in BOTH modes (the shared attributes-table Indexing column never
    # recognizes a register dimension in either mode, so this dedicated table always renders).
    r_full = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [reg_fqn], "full": True})
    assert_ok(r_full, "get_metadata_details on the register (full)")
    assert_contains(r_full.text, "### Dimension Indexing", "the section must also render in full mode")
    assert_contains(r_full.text, dim, "the seeded dimension must be listed in full mode too")


# XDTO PACKAGE structure (issue #183 stream 1) — a package FQN renders its
# ObjectType summaries (XdtoStructureReader, folded into the
# generic render as a "## XDTO content" section, alongside the Basic Properties
# section every top object gets). The fixture ships no XDTOPackage, so seed one.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_get_metadata_details_renders_xdto_structure():
    pkg, obj, prop = "E2EXdtoDet", "Card", "Title"
    pkg_fqn = "XDTOPackage." + pkg
    r0 = call("create_metadata", {"projectName": PROJECT, "fqn": pkg_fqn})
    assert_ok(r0, "seed the XDTO package " + pkg)
    wait_for_project_ready()
    r1 = call("create_metadata", {"projectName": PROJECT, "fqn": pkg_fqn + ".ObjectType." + obj})
    assert_ok(r1, "seed the ObjectType " + obj)
    wait_for_project_ready()
    r2 = call("create_metadata", {
        "projectName": PROJECT, "fqn": pkg_fqn + ".ObjectType.%s.Property.%s" % (obj, prop),
        "properties": [{"name": "type", "value": "string"}]})
    assert_ok(r2, "seed the Property " + prop)
    wait_for_project_ready()

    r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [pkg_fqn]})
    assert_ok(r, "get_metadata_details on the XDTOPackage FQN")
    if "## Errors" in r.text:
        raise AssertionError(
            "the freshly seeded XDTO package should resolve, but a ## Errors section was emitted:\n"
            + r.text[:400])
    assert_contains(r.text, "XDTO content", "the XDTO content section must render")
    assert_contains(r.text, "#### " + obj, "the ObjectType must be enumerated as its own heading")
    assert_contains(r.text, "**Properties:** 1", "package view summarizes the nested collection")
    assert_not_contains(r.text, "| " + prop + " |", "package view must not expand nested properties")
    member = _xdto_details(pkg_fqn + ".ObjectType." + obj)
    row = next((ln for ln in member.splitlines() if ln.strip().startswith("| " + prop + " |")), None)
    assert row is not None, \
        "the direct type read must list the nested property: %r" % (member[:800])
    assert_contains(row, "string", "the property row must show its XSD string type")
    # (No assert_no_diff: the test intentionally seeds a fresh XDTO package + members, so the tree
    # is dirty by design -- kind="write-metadata" resets it after the test.)


# EXCHANGE PLAN content (issue #908) — the `### Content` section lists each member's address and
# its autoRecord flag, the pair modify_metadata's content[] writes; it used to print only the
# element class name. The fixture ships no ExchangePlan, so seed one with two members.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_get_metadata_details_renders_exchange_plan_content():
    plan_fqn = "ExchangePlan.E2EDetXPNode"
    allowed, denied = "Catalog.E2EDetXPCat", "Document.E2EDetXPDoc"
    for fqn in (allowed, denied, plan_fqn):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
        wait_for_project_ready()
    written = call("modify_metadata", {
        "projectName": PROJECT, "fqn": plan_fqn,
        "content": [{"metadata": allowed, "autoRecord": "Allow"},
                    {"metadata": denied, "autoRecord": "Deny"}],
    })
    assert_ok(written, "write the exchange plan content")
    # On disk first: both members are stored, only the Allow one carries the (non-default) flag.
    mdo = "src/ExchangePlans/E2EDetXPNode/E2EDetXPNode.mdo"
    poll_disk_contains_all(mdo, ["<mdObject>%s</mdObject>" % allowed, "<mdObject>%s</mdObject>" % denied],
                           ctx="both members are stored in the exchange plan .mdo")
    poll_disk_count(mdo, "<autoRecord>Allow</autoRecord>", 1,
                    ctx="exactly one member carries the non-default autoRecord=Allow on disk")

    for full in (False, True):
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [plan_fqn], "full": full})
        assert_ok(r, "get_metadata_details on the exchange plan (full=%s)" % full)
        if "## Errors" in r.text:
            raise AssertionError("the seeded exchange plan should resolve:\n" + r.text[:400])
        assert_contains(r.text, "### Content\n\n| Object | AutoRecord |\n|---|---|\n"
                        "| %s | Allow |\n| %s | Deny |\n" % (allowed, denied),
                        "the Content table lists both members with their flags in content order "
                        "(full=%s)" % full)
        assert_not_contains(r.text, "ExchangePlanContentItem",
                            "the element class name must not stand in for the content (full=%s)" % full)
    # (No assert_no_diff: the objects are seeded on purpose - kind="write-metadata" resets them.)


# ──────────────────────────────────────────────────────────────────────────────
# NESTED SUBSYSTEM chain (issue #708) — the nested subsystem, never its parent.
# The default view resolved an object from the first two FQN segments only, so the
# chain of a NESTED subsystem rendered its PARENT: a confident answer about
# something else. The fixture's only subsystem is Subsystem.Subsystem.
# ──────────────────────────────────────────────────────────────────────────────

# "Подсистема" - the Russian type token, written as escapes.
_RU_SUBSYSTEM = "\u041f\u043e\u0434\u0441\u0438\u0441\u0442\u0435\u043c\u0430"


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_nested_subsystem_chain_renders_the_nested_subsystem_not_its_parent():
    child = "E2EDetailsNested"
    fqn = "Subsystem.Subsystem.Subsystem." + child
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
              "seed the nested subsystem " + fqn)
    path = "src/Subsystems/Subsystem/Subsystems/%s/%s.mdo" % (child, child)
    base_uuid = ET.fromstring(read_disk(path)).attrib["uuid"]
    wait_for_project_ready()

    addresses = (fqn, "%s.Subsystem.%s.%s" % (_RU_SUBSYSTEM, _RU_SUBSYSTEM, child))
    for address in addresses:
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
        assert_ok(r, "get_metadata_details on the nested chain " + address)
        if "## Errors" in r.text:
            raise AssertionError(address + " should resolve, but a ## Errors section was emitted:\n"
                                 + r.text[:400])
        assert_contains(r.text, "## Subsystem: " + child,
                        "the NESTED subsystem must be rendered for its chain: " + address)
        assert_contains(r.text, "| name | %s |" % child, "its own name row: " + address)
        assert_not_contains(r.text, "## Subsystem: Subsystem",
                            "the parent must not be rendered for the child's address: " + address)
        assert_not_contains(r.text, "**Adopted copies:**")

    try:
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn,
                                                "extensionProjectName": TESTS_PROJECT}))
        copy = ET.fromstring(read_fixture_file(TESTS_PROJECT_REL, path))
        assert copy.findtext("objectBelonging") == "Adopted"
        assert copy.attrib["extendedConfigurationObject"] == base_uuid
        wait_for_project_ready()
        for address in addresses:
            result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
            assert_ok(result)
            assert_contains(result.text, "## Subsystem: " + child)
            assert_contains(result.text, "**Origin:** core\n**Adopted copies:** Read this object separately in "
                            + TESTS_PROJECT + ".")
            assert_not_contains(result.text, "## Subsystem: Subsystem")
            assert_not_contains(result.text, "Extension coverage incomplete")
    finally:
        if not calls_aborted():
            restore_extension_fixture("nested subsystem adoption footer")
            assert_no_diff_rel(TESTS_PROJECT_REL)


@e2e_test(tool="get_metadata_details", kind="read")
def test_missing_nested_subsystem_chain_is_an_errors_row_not_its_parent():
    # A chain to a child that does not exist, and a chain cut short after the existing parent: both
    # used to render the parent Subsystem.Subsystem from their first two segments.
    for bad, reason in (("Subsystem.Subsystem.Subsystem.NoSuchNested_e2e", "Subsystem not found"),
                        ("Subsystem.Subsystem.Subsystem", "Not a subsystem address")):
        r = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [bad]})
        # A per-object miss stays in-band: the call succeeds and the FQN lands in ## Errors.
        assert_ok(r, "a miss is reported in-band, not as a whole-call error: " + bad)
        assert_contains(r.text, "## Errors", "a miss must produce the ## Errors section: " + bad)
        assert_contains(r.text, bad, "the failures table must name the address")
        assert_contains(r.text, reason, "the reason must say what is wrong with " + bad)
        assert_contains(r.text, "list_subsystems",
                        "the reason must point at the tool that lists nested subsystems: " + bad)
        # '**Origin:**' is emitted only when an OBJECT's details were rendered - here, the parent's.
        assert_not_contains(r.text, "**Origin:**",
                            "the existing parent must not be rendered for " + bad)
    assert_no_diff("a lookup miss must not change the project")


@e2e_test(tool="get_metadata_details", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_get_metadata_details
    contract_get_metadata_details(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")

@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_member_values_show_feedable_current_values888():
    for fqn in ("Catalog.Catalog.Attribute.Attribute", "Справочник.Catalog.Реквизит.Attribute"):
        result = call("get_metadata_details", {"projectName": PROJECT,
                      "objectFqns": [fqn], "assignable": True})
        assert_ok(result)
        assert_contains(result.text, '| fillValue | MEMBER_VALUES | {"kind":"string","value":""} |')
        assert_contains(result.text, '| choiceParameters | MEMBER_VALUES | [] |')
        assert_contains(result.text, '| choiceParameterLinks | MEMBER_VALUES | [] |')
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="read")
def test_assignable_input_choice_lists_use_the_form_path_grammar888():
    for fqn in ("Catalog.Catalog.Form.ItemForm.Field.Attribute", "Справочник.Catalog.Форма.ItemForm.Поле.Attribute"):
        result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], "assignable": True})
        assert_ok(result)
        assert_contains(result.text, '| choiceParameters | FORM_CHOICE_VALUES | [] |')
        assert_contains(result.text, '| choiceParameterLinks | FORM_CHOICE_VALUES | [] |')
        assert_contains(result.text, 'name,dataPath,changeMode:')
        assert_no_diff("reading input-field lists must leave the fixture clean")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_type_qualifiers915_in_assignable_and_owner_tables():
    owner = "InformationRegister.Квалификаторы915"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner}))
    mdo = "src/InformationRegisters/Квалификаторы915/Квалификаторы915.mdo"
    assert_contains(read_disk(mdo), "<name>Квалификаторы915</name>")
    members = (
        ("Dimension.Строка", [{"kind": "String", "length": 400}],
         "String(400, Variable)", ("<length>400</length>",)),
        ("Resource.Сумма", [{"kind": "Number", "precision": 15, "scale": 2, "nonNegative": True}],
         "Number(15, 2, Nonnegative)", ("<precision>15</precision>", "<scale>2</scale>",
                                       "<nonNegative>true</nonNegative>")),
        ("Attribute.Составной", [{"kind": "String", "length": 12, "fixed": True},
                                 {"kind": "Number", "precision": 9, "scale": 3},
                                 {"kind": "Date", "fractions": "Time"}],
         "String(12, Fixed), Number(9, 3, Signed), Date(Time)",
         ("<length>12</length>", "<fixed>true</fixed>", "<precision>9</precision>",
          "<scale>3</scale>", "<dateFractions>Time</dateFractions>")),
        ("Attribute.БезОграничения", [{"kind": "String", "length": 0}],
         "String(unlimited)", ("<name>БезОграничения</name>",)),
    )
    for member, types, expected, disk_values in members:
        fqn = owner + "." + member
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
        assert_contains(read_disk(mdo), "<name>" + member.split(".")[1] + "</name>")
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                  "properties": [{"name": "type", "value": {"types": types}}]}), "set qualifiers on " + fqn)
        disk = read_disk(mdo)
        for value in disk_values:
            assert_contains(disk, value, "qualifiers persisted before model read-back: " + fqn)
        for address in (fqn, fqn.replace("InformationRegister", "РегистрСведений")
                       .replace(".Dimension.", ".Измерение.").replace(".Resource.", ".Ресурс.")
                       .replace(".Attribute.", ".Реквизит.")):
            result = call("get_metadata_details", {"projectName": PROJECT,
                          "objectFqns": [address], "assignable": True})
            assert_ok(result)
            assert_not_contains(result.text, "## Errors", "Russian names and type tokens must resolve")
            assert_contains(result.text, "| type | TYPE_DESCRIPTION | " + expected + " |",
                            "assignable current value retains qualifiers: " + address)
    for address in (owner, owner.replace("InformationRegister", "РегистрСведений")):
        for full in (False, True):
            result = call("get_metadata_details", {"projectName": PROJECT,
                          "objectFqns": [address], "full": full})
            assert_ok(result)
            assert_not_contains(result.text, "## Errors")
            for member, types, expected, disk_values in members:
                row = next((line for line in result.text.splitlines()
                            if line.startswith("| " + member.split(".")[1] + " |")), None)
                assert row is not None, "owner table must list " + member + ": " + result.text
                assert_contains(row, expected, "owner table retains the member's qualifiers")


# Read-only XDTO addressing (#1073). Seeding uses disk import because the writer grammar
# deliberately does not accept dotted type Names or create ValueTypes.
def _seed_xdto_details_members(large=False, wide=False):
    pkg = "E2EXdtoRead1073"
    fqn = "XDTOPackage." + pkg
    created = call("create_metadata", {"projectName": PROJECT, "fqn": fqn,
                   "targetNamespace": "urn:e2e:xdto1073",
                   "properties": [{"name": "synonym", "value": "Display XDTO package", "language": "en"}]})
    assert_ok(created, "seed XDTO package for member reads")
    assert_contains(read_disk("src/XDTOPackages/%s/%s.mdo" % (pkg, pkg)),
                    "<name>%s</name>" % pkg, "creation must export its own metadata before another call")
    wait_for_project_ready()
    lines = ['<package xmlns="http://v8.1c.ru/8.1/xdto" '
             'xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:e2e:xdto1073">']
    if large:
        for i in range(120):
            lines.append('<objectType name="Earlier%03d">' % i)
            for j in range(10):
                lines.append('<property name="LongProperty%s%d" type="xs:string"/>' % ("x" * 100, j))
            lines.append('</objectType>')
    if wide:
        lines.append('<objectType name="Wide.Property.Card" open="true">')
        for i in range(1100):
            lines.append('<property name="Field%04d%s" type="xs:string"/>' % (i, "x" * 100))
        lines.append('</objectType>')
    name = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a."
    name += "\u041e\u0440\u0433\u0430\u043d\u0438\u0437\u0430\u0446\u0438\u0438"
    lines += [
        '<objectType name="%s" open="true">' % name,
        '<property name="Tax.Id" type="xs:string" lowerBound="0" upperBound="-1" nillable="true"/>',
        '<property name="Title" type="xs:string"/>',
        '</objectType>',
        '<objectType name="Sibling"/>',
        '<property name="Version.Number" type="xs:string"/>',
    ]
    if wide:
        lines.append('<valueType name="Wide.Status" base="xs:string">')
        for i in range(1100):
            lines.append('<enumeration>Value%04d%s</enumeration>' % (i, "x" * 100))
        lines.append('</valueType>')
    lines += ['<valueType name="Status.Code" base="xs:string"/>', '</package>']
    rel = "src/XDTOPackages/%s/Package.xdto" % pkg
    with open(os.path.join(PROJECT_DIR, rel), "w", encoding="utf-8") as stream:
        stream.write("\n".join(lines) + "\n")
    assert_contains(read_disk(rel), '<objectType name="%s"' % name, "dotted Name exists on disk")
    assert_ok(clean_call({"projectName": PROJECT}), "re-import seeded XDTO content")
    wait_for_project_ready()
    return fqn, name, rel


def _xdto_details(fqn, **paging):
    response = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn], **paging})
    assert_ok(response, "read XDTO address " + fqn)
    assert_not_contains(response.text, "## Errors", "existing XDTO address must resolve: " + fqn)
    return response.text


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_get_metadata_details_xdto_members_dotted_names_and_errors():
    pkg, name, rel = _seed_xdto_details_members()
    before_content, before_diff = read_disk(rel), diff()
    for prefix in (pkg, pkg.replace("XDTOPackage", "\u041f\u0430\u043a\u0435\u0442XDTO", 1)):
        for full in (False, True):
            text = _xdto_details(prefix + ".ObjectType." + name, full=full)
            assert_contains(text, "#### " + name + " (open=true)")
            assert_contains(text, "| Tax.Id | string [http://www.w3.org/2001/XMLSchema] | [0..*] | true |")
            assert_not_contains(text, "#### Sibling", "single type must not return package siblings")
            assert_not_contains(text, "Basic Properties", "single type must not return package metadata")
    quoted = _xdto_details(pkg + '.ObjectType."' + name + '".Property."Tax.Id"')
    assert_contains(quoted, "| Tax.Id |")
    assert_not_contains(quoted, "| Title |")
    nested = _xdto_details(pkg + ".ObjectType." + name + ".Property.Tax.Id")
    assert_contains(nested, "| Tax.Id | string [http://www.w3.org/2001/XMLSchema] |")
    assert_not_contains(nested, "| Title |", "one property excludes sibling properties")
    global_property = _xdto_details(pkg + ".Property.Version.Number")
    assert_contains(global_property, "| Version.Number | string [http://www.w3.org/2001/XMLSchema] |")
    value = _xdto_details(pkg + ".ValueType.Status.Code")
    assert_contains(value, "- **Status.Code** (base: string [http://www.w3.org/2001/XMLSchema])")
    assert_not_contains(value, "| Tax.Id |")
    for tail in ("ObjectType.NoSuch", "ObjectType.Sibling.Property.NoSuch", "ValueType.NoSuch",
                 "Property.NoSuch", "ObjectType.sibling", "Unknown.Name", "ObjectType."):
        address = pkg + "." + tail
        result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
        assert_ok(result, "per-object misses remain in-band errors")
        assert_contains(result.text, "| %s | ERROR |" % address)
        assert_contains(result.text, "XDTO member not found")
        assert_contains(result.text, "limit/offset", "failure must explain how to find valid Names")
        assert_not_contains(result.text, "#### " + name)
    synonym = "XDTOPackage.Display XDTO package.ObjectType.Sibling"
    result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [synonym]})
    assert_ok(result)
    assert_contains(result.text, "XDTO package not found")
    assert_contains(result.text, "get_metadata_objects")
    assert read_disk(rel) == before_content, "XDTO reads must leave the seeded content bytes unchanged"
    assert diff() == before_diff, "XDTO reads must not add any fixture changes after setup"


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_get_metadata_details_xdto_large_package_pagination():
    pkg, name, rel = _seed_xdto_details_members(large=True)
    before_content, before_diff = read_disk(rel), diff()
    direct = _xdto_details(pkg + ".ObjectType." + name)
    assert_contains(direct, "#### " + name)
    assert_contains(direct, "| Tax.Id |")
    assert_not_contains(direct, "#### Earlier000")
    assert_not_contains(direct, "[OUTPUT TRUNCATED]")
    first = _xdto_details(pkg, limit=1, offset=0)
    assert_contains(first, "showing 1-1 of 124; next page: offset=1")
    assert_contains(first, "#### Earlier000")
    assert_not_contains(first, "#### Earlier001")
    assert_not_contains(first, "#### " + name)
    later = _xdto_details(pkg, limit=1, offset=120)
    assert_contains(later, "showing 121-121 of 124; next page: offset=121")
    assert_contains(later, "#### " + name)
    assert_contains(later, "**Properties:** 2")
    assert_not_contains(later, "| Tax.Id |", "package pages show type summaries")
    assert_not_contains(later, "#### Earlier000")
    final = _xdto_details(pkg, limit=1, offset=123)
    assert_contains(final, "**Status.Code**")
    assert_not_contains(final, "next page:")
    assert_not_contains(final, "#### " + name)
    one_property = _xdto_details(pkg + ".ObjectType." + name, limit=1, offset=1)
    assert_contains(one_property, "| Title |")
    assert_not_contains(one_property, "| Tax.Id |")
    empty = _xdto_details(pkg, limit=1, offset=2147483647)
    assert_contains(empty, "no rows at offset 2147483647")
    assert_not_contains(empty, "#### Earlier000")
    for least in (0, -2147483648):
        clamped = _xdto_details(pkg, limit=least, offset=-1)
        assert_contains(clamped, "showing 1-1 of 124")
        assert_contains(clamped, "#### Earlier000")
    assert read_disk(rel) == before_content, "paging must not rewrite the seeded package"
    assert diff() == before_diff, "paging must leave the post-setup fixture diff unchanged"


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_get_metadata_details_xdto_wide_types_use_summaries_and_member_pages():
    pkg, _, rel = _seed_xdto_details_members(wide=True)
    before_content, before_diff = read_disk(rel), diff()
    assert_contains(before_content, '<property name="Field1099%s"' % ("x" * 100))
    assert_contains(before_content, '<enumeration>Value1099%s</enumeration>' % ("x" * 100))
    for full in (False, True):
        for offset, kind, name, label, marker in (
                (0, "ObjectType", "Wide.Property.Card", "Properties", "Field"),
                (4, "ValueType", "Wide.Status", "Enumerations", "Value")):
            summary = _xdto_details(pkg, limit=1, offset=offset, full=full)
            assert_contains(summary, "**%s:** 1100" % label)
            assert_not_contains(summary, marker + "0000", "summary must not expand a nested collection")
            assert_not_contains(summary, "[OUTPUT TRUNCATED]", "limit=1 must fit even for a wide type")
            assert len(summary) < 10000, "summary size must be independent of the nested row count"
            arguments = json.loads(summary.split('Read with `', 1)[1].split('`', 1)[0])
            address = pkg + '.' + kind + '."' + name + '"'
            assert arguments == {"objectFqns": [address], "limit": 100, "offset": 0}, arguments
            for row_offset in (0, 550, 1099):
                page = _xdto_details(address, limit=1, offset=row_offset, full=full)
                assert_contains(page, marker + "%04d" % row_offset + "x" * 100)
                assert_not_contains(page, marker + "%04d" % (row_offset + 1) + "x" * 100)
                assert_contains(page, "**Total:** 1100")
                assert_not_contains(page, "[OUTPUT TRUNCATED]")
            capped = _xdto_details(address, limit=1000, offset=0, full=full)
            assert_contains(capped, "[OUTPUT TRUNCATED]", "oversized direct pages keep the safety cap")
            notice = capped.split("[OUTPUT TRUNCATED]", 1)[1]
            assert_contains(notice, json.dumps([address], ensure_ascii=False, separators=(",", ":")))
            assert_contains(notice, "objectFqns", "truncation advice must name a supported parameter")
            assert_not_contains(notice, "'fqn'", "this tool has no fqn input parameter")
            assert_not_contains(notice, "modulePath")
    assert read_disk(rel) == before_content, "summary and member reads must preserve the imported bytes"
    assert diff() == before_diff, "reads must not change the fixture after setup"


@e2e_test(tool="get_metadata_details", kind="read")
def test_get_metadata_details_xdto_missing_package():
    address = "XDTOPackage.NoSuch1073.ObjectType.Message"
    result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
    assert_ok(result)
    assert_contains(result.text, "| %s | ERROR |" % address)
    assert_contains(result.text, "XDTO package not found: 'XDTOPackage.NoSuch1073'")
    assert_contains(result.text, "get_metadata_objects")
    assert_not_contains(result.text, "## XDTO content")
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_functional_option_command_round_trip():
    owner = "DataProcessor.Importer1582"
    command = owner + ".Command.Open1582"
    option = "FunctionalOption.Import1582"
    for fqn in (owner, command, option):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
    for address in ("Обработка.Importer1582.Команда.Open1582", command):
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": option,
                  "properties": [{"name": "content", "value": [owner, address]}]}))
        assert_contains(read_disk("src/FunctionalOptions/Import1582/Import1582.mdo"), command)
        for mode in ("full", "assignable"):
            result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [option], mode: True})
            assert_ok(result)
            assert_contains(result.text, command)
            assert_not_contains(result.text, "DataProcessorCommand.Open1582")
            assert_not_contains(result.text, "Template.null")
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": option,
                  "properties": [{"name": "content", "value": []}]}))
        assert_not_contains(read_disk("src/FunctionalOptions/Import1582/Import1582.mdo"), command)


@e2e_test(tool="get_metadata_details", kind="read")
def test_object_right_distinguishes_extension_defaults_and_explicit_denial():
    args = {"projectName": TESTS_PROJECT, "objectFqns": ["Справочник.tests_ExtOnly"]}
    for right, expected, wrong in [
            ("Чтение", "Read | allowed | set rights for new objects", "explicit row"),
            ("Delete", "Delete | denied | explicit row", "set rights for new objects")]:
        result = call("get_metadata_details", dict(args, right=right))
        assert_ok(result, right)
        assert_contains(result.text, "## Roles for Catalog.tests_ExtOnly", "canonical target")
        assert_contains(result.text, "**Roles:** 1", "project roles")
        assert_contains(result.text, "| Role.tests_DefaultRole | " + expected + " | no |", right)
        assert_not_contains(result.text, wrong, right)
    past = call("get_metadata_details", dict(args, right="Read", offset=1))
    assert_ok(past, "offset past the last role")
    assert_contains(past.text, "No roles at offset=1. Use a smaller offset.", "empty page")
    assert_not_contains(past.text, "Role.tests_DefaultRole", "no repeated row")
    assert_no_diff_rel(TESTS_PROJECT_REL)
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="read")
def test_object_right_rejects_multiple_targets_and_invalid_right():
    args = {"projectName": PROJECT, "objectFqns": ["Catalog.Catalog"]}
    invalid = call("get_metadata_details", dict(args, right="UnknownGrant"))
    assert_error_quality(assert_error(invalid, "unknown right"), names=["UnknownGrant"], suggests=["Read"])
    multiple = call("get_metadata_details", dict(args, right="Read", objectFqns=["Catalog.Catalog", "CommonModule.Calc"]))
    assert_error_quality(assert_error(multiple, "one target"), names=["Read"], suggests=["one objectFqns entry"])
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="read")
def test_base_card_identifies_adopters():
    for address in ("Catalog.Catalog", "Справочник.Catalog"):
        result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [address]})
        assert_ok(result)
        assert_contains(result.text, "## Catalog: Catalog")
        assert_contains(result.text, "**Origin:** core")
        assert_contains(result.text, "**Adopted copies:** Read this object separately in " + TESTS_PROJECT + ".")
        assert_not_contains(result.text, "Extension coverage incomplete")
    mixed = call("get_metadata_details", {"projectName": PROJECT,
                 "objectFqns": ["CommonModule.Error", "Справочник.Catalog", "ОбщийМодуль.Calc"]})
    assert_ok(mixed)
    note = "**Adopted copies:** Read this object separately in " + TESTS_PROJECT + "."
    assert mixed.text.count(note) == 2, mixed.text
    before, between, _ = mixed.text.split(note)
    assert_contains(before, "## CommonModule: Error")
    assert_contains(before, "## Catalog: Catalog")
    assert_contains(between, "## CommonModule: Calc")
    assert_not_contains(mixed.text, "## Errors")
    assert_not_contains(mixed.text, "Extension coverage incomplete")
    assert_no_diff()


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_assignable_reference_arrays_ids_and_retype_choices():
    form = "CommonForm.ScaleProbe"
    group = form + ".Group.Header"
    attr = form + ".Attribute.Code"
    option = "FunctionalOption.OptionProbe"
    template = "CommonTemplate.RetypeProbe"
    for fqn in (form, group, attr, option, template):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
    values = ["Catalog.Catalog", "Document.QueryOrder"]
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": option,
              "properties": [{"name": "content", "value": values}]}))
    assert_contains(read_disk("src/FunctionalOptions/OptionProbe/OptionProbe.mdo"), values[1])
    result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [group, attr, option, template],
                                            "assignable": True})
    assert_ok(result)
    for fqn in (group, attr):
        assert_contains(result.text, "## Assignable properties: " + fqn)
    assert_not_contains(result.text, "| id | INTEGER |")
    assert_contains(result.text, '| content | MANY_REFERENCE | ["Catalog.Catalog","Document.QueryOrder"] |')
    assert_not_contains(result.text, "| Catalog, QueryOrder |")
    assert_contains(result.text, "| TextDocument, SpreadsheetDocument, DataCompositionSchema |")
    assert_not_contains(result.text, "AddIn")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_full_journal_column_names_the_document():
    journal = "DocumentJournal.OrderJournal"
    for fqn in ("Document.OrderProbe", "Document.OrderProbe.Attribute.Price", journal, journal + ".Column.Price"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}))
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": journal + ".Column.Price",
              "properties": [{"name": "references", "value": ["Document.OrderProbe.Attribute.Price"]}]}))
    assert_contains(read_disk("src/DocumentJournals/OrderJournal/OrderJournal.mdo"), "Document.OrderProbe.Attribute.Price")
    result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [journal], "full": True})
    assert_ok(result)
    assert_contains(result.text, "| Name | Synonym | References |")
    assert_contains(result.text, "| Document.OrderProbe.Attribute.Price |")
    assert_not_contains(result.text, "| DocumentAttribute.Price |")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_external_table_addresses_and_full_hint():
    source = "ExternalDataSource.StockProbe"
    for fqn in (source, source + ".Table.Goods", source + ".Cube.Sales", source + ".Cube.Sales.DimensionTable.Items"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
    basic = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [source]})
    assert_ok(basic)
    assert_contains(basic.text, "More properties: use 'full: true'.")
    full = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [source, source + ".Cube.Sales"],
                                         "full": True})
    assert_ok(full)
    for part in (".Table.Goods", ".Cube.Sales", ".Cube.Sales.DimensionTable.Items"):
        assert_contains(full.text, "| " + source + part + " |")
        assert_not_contains(full.text, "| " + part[1:] + " |")
    assert_not_contains(full.text, "More properties: use 'full: true'.")


@e2e_test(tool="get_metadata_details", kind="write-metadata")
def test_feature_names_and_web_service_procedures():
    service = "WebService.PriceProbe"
    operation = service + ".Operation.GetPrice"
    for fqn in (service, operation, service + ".Operation.Unset"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}))
        wait_for_project_ready()
    ns = "http://www.w3.org/2001/XMLSchema"
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": operation, "properties": [
        {"name": "procedureName", "value": "PriceHandler"},
        {"name": "xdtoReturningValueType", "value": "{" + ns + "}decimal"}]}))
    assert_contains(read_disk("src/WebServices/PriceProbe/PriceProbe.mdo"), "PriceHandler")
    for full in (False, True):
        result = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [service], "full": full})
        assert_ok(result)
        assert_contains(result.text, "| Name | Synonym | Procedure | Return type |")
        assert_contains(result.text, "| PriceHandler | decimal [" + ns + "] |")
        assert_contains(result.text, "| Unset |  | (not set) |")
        assert_not_contains(result.text, "| GetPrice |  | - |")
    catalog = "Catalog.Catalog"
    card = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [catalog], "full": True})
    assert_ok(card)
    assert_not_contains(card.text, "| Data Lock Control Mode |")
    assert_contains(card.text, "| dataLockControlMode |")
    name = next(row.split("|")[1].strip() for row in card.text.splitlines() if row.startswith("| codeLength |"))
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": catalog,
                                       "properties": [{"name": name, "value": 17}]}))
    assert_contains(read_disk("src/Catalogs/Catalog/Catalog.mdo"), "<codeLength>17</codeLength>")
