"""
e2e tests for list_modules (kind: read).

list_modules lists BSL modules in a project, each by its module address: the owner's
canonical English fqn and the moduleType (`| fqn | moduleType |` table). It is a
MARKDOWN-response tool, so the payload lives in r.text (not r.structured). Real behaviour:
  - Required param: projectName only. Missing -> "projectName is required".
  - Non-existent project -> "Project not found: <name>".
  - metadataType is an effective enum; an UNKNOWN type -> "Unknown metadata type: <x>.
    Supported: ...".
  - fqn scopes the listing to one object (its forms' and commands' modules included); the
    type token is bilingual, the Name is the programmatic Name; an unknown object is refused.
  - nameFilter is a case-insensitive substring of the row label "<fqn> <moduleType>"; a
    non-matching value is NOT an error, it yields "No modules found.".
  - No row names a file path, except a file that is no addressable module (outsideMetadata).
  - The objectName parameter is retired: passing it is refused as an unknown argument.

Fixture (TestConfiguration) modules used by the assertions:
  CommonModule.Error / CommonModule.OK / CommonModule.Calc / CommonModule.Вычисление (Module)
  Configuration (ManagedApplicationModule)
Catalog.Catalog / CommonForm.Form have .mdo but no .bsl, so they do not appear until a
test writes their module.

A read tool must never mutate the project: every read-only test ends with assert_no_diff().
"""

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    PROJECT,
)

ERROR_ROW = "| CommonModule.Error | Module |"
OK_ROW = "| CommonModule.OK | Module |"
HEADER = "| fqn | moduleType |"


def _no_paths(text, ctx):
    """No row names a file: the fixture has no module outside the metadata tree."""
    assert_not_contains(text, ".bsl", ctx + ": modules are named by address, not by file")
    assert_not_contains(text, "src/", ctx + ": modules are named by address, not by file")
    for gone in ("Module Path", "Parent Type", "Parent Name", "FormModule"):
        assert_not_contains(text, gone, ctx + ": the retired column or label " + gone)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="list_modules", kind="read")
def test_default_all_lists_a_real_module_and_does_not_mutate():
    # Default metadataType=all -> filesystem scan. The Error and OK common modules are
    # committed in the fixture, so their rows MUST appear by address.
    r = call("list_modules", {"projectName": PROJECT})
    assert_ok(r, "list_modules all")
    assert_contains(r.text, HEADER, "the table names modules by fqn + moduleType")
    assert_contains(r.text, ERROR_ROW, "default 'all' scan must list the committed Error module")
    assert_contains(r.text, OK_ROW, "default 'all' scan must list the committed OK module")
    assert_contains(r.text, "| Configuration | ManagedApplicationModule |",
                    "the configuration's module is addressed by 'Configuration' and its kind")
    _no_paths(r.text, "list_modules all")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_filter_commonmodules_lists_both_by_address():
    r = call("list_modules", {"projectName": PROJECT, "metadataType": "commonModules"})
    assert_ok(r, "list_modules commonModules")
    assert_contains(r.text, ERROR_ROW, "commonModules filter must list Error")
    assert_contains(r.text, OK_ROW, "commonModules filter must list OK")
    assert_not_contains(r.text, "| Configuration |", "commonModules filter must drop the configuration module")
    _no_paths(r.text, "list_modules commonModules")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_fqn_scope_narrows_to_one_object():
    # fqn=CommonModule.OK must keep the OK module and drop the Error module.
    r = call("list_modules", {"projectName": PROJECT, "fqn": "CommonModule.OK"})
    assert_ok(r, "list_modules fqn=CommonModule.OK")
    assert_contains(r.text, OK_ROW, "fqn=CommonModule.OK must keep the OK module")
    assert_not_contains(r.text, ERROR_ROW, "fqn=CommonModule.OK must exclude the Error module")
    assert_contains(r.text, "**Total:** 1 modules", "exactly the one module of the object")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_fqn_scope_accepts_russian_type_token():
    # The type token is bilingual, the answer canonical English; the Name is the programmatic one.
    r = call("list_modules", {"projectName": PROJECT,
                              "fqn": "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435"})
    assert_ok(r, "list_modules fqn=ОбщийМодуль.Вычисление")
    assert_contains(r.text, "| CommonModule.\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435 | Module |",
                    "the Russian type token resolves and the row is canonical English")
    assert_contains(r.text, "**Total:** 1 modules", "exactly the one module of the object")
    _no_paths(r.text, "list_modules Russian fqn")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_namefilter_substring_excludes_nonmatching_modules():
    # nameFilter is a case-insensitive substring of the row label "<fqn> <moduleType>".
    r = call("list_modules", {"projectName": PROJECT, "nameFilter": "commonmodule.ok"})
    assert_ok(r, "list_modules nameFilter=commonmodule.ok")
    assert_contains(r.text, OK_ROW, "nameFilter must keep the OK module")
    assert_not_contains(r.text, ERROR_ROW, "nameFilter must exclude the Error module")
    by_kind = call("list_modules", {"projectName": PROJECT, "nameFilter": "managedapplicationmodule"})
    assert_ok(by_kind, "list_modules nameFilter on the kind")
    assert_contains(by_kind.text, "| Configuration | ManagedApplicationModule |",
                    "nameFilter matches the moduleType part of the label")
    assert_not_contains(by_kind.text, OK_ROW, "a kind filter drops the common modules")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_namefilter_no_match_reports_empty_not_error():
    # A filter that matches nothing is NOT an error: the tool reports an empty result.
    r = call("list_modules", {"projectName": PROJECT, "nameFilter": "NoSuchModule_zzz"})
    assert_ok(r, "list_modules nameFilter no-match is a success with empty result")
    assert_contains(r.text, "No modules found.", "a non-matching nameFilter must yield an empty-result notice")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="list_modules", kind="write")
def test_common_form_row_round_trips_into_read_module_source():
    """A common form's module is CommonForm.<Name> + Module: the row list_modules prints is the address
    read_module_source takes. The fixture's CommonForm.Form has no module file, so it is written first."""
    source = "&AtClient\nProcedure E2ECommonFormRoundTrip()\nEndProcedure\n"
    w = call("write_module_source", {"projectName": PROJECT, "fqn": "CommonForm.Form", "mode": "create",
                                     "source": source, "awaitMarkers": False})
    assert_ok(w, "create the common form's module")
    r = call("list_modules", {"projectName": PROJECT, "metadataType": "commonForms"})
    assert_ok(r, "list_modules commonForms")
    assert_contains(r.text, "| CommonForm.Form | Module |", "a common form's module is CommonForm.X + Module")
    _no_paths(r.text, "list_modules commonForms")
    row = [line for line in r.text.splitlines() if line.startswith("| CommonForm.Form |")][0]
    fqn, module_type = [cell.strip() for cell in row.strip("|").split("|")]
    read = call("read_module_source", {"projectName": PROJECT, "fqn": fqn, "moduleType": module_type})
    assert_ok(read, "read the listed common form module by its row")
    assert_contains(read.text, "E2ECommonFormRoundTrip", "the row addresses the module just written")
    assert_contains(read.text, "fqn: CommonForm.Form\nmoduleType: Module\n", "the read echoes the same pair")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (mandatory)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="list_modules", kind="read")
def test_missing_projectname_errors_clearly():
    # Required param omitted -> "projectName is required".
    r = call("list_modules", {})
    e = assert_error(r, "missing required projectName")
    # "projectName is required" now carries an actionable discovery hint pointing at the
    # sibling tool that enumerates valid project names (the shared requireArgument guard maps
    # canonical, enumerable params to their discovery tool).
    assert_error_quality(e, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_nonexistent_project_errors_clearly():
    # A project name that does not exist -> "Project not found: <name>".
    bad = "NoSuchProject_zzz"
    r = call("list_modules", {"projectName": bad})
    e = assert_error(r, "non-existent project")
    assert_contains(e, "not found", "error must say the project was not found")
    # The shared ProjectContext.notFoundMessage names the bad value AND points at the sibling
    # tool that enumerates valid project names, so the not-found error is actionable.
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_unknown_metadatatype_errors_with_supported_list():
    # metadataType is an effective enum; an unknown value hits the switch default
    # -> "Unknown metadata type: <x>. Supported: all, documents, catalogs,
    # commonModules, ...". This error names the bad value AND lists the valid
    # enum members, which IS an actionable next step.
    bad = "nosuchtype"
    r = call("list_modules", {"projectName": PROJECT, "metadataType": bad})
    e = assert_error(r, "unknown metadataType enum value")
    assert_error_quality(e, names=[bad], suggests=["commonModules"],
                         ctx="unknown metadataType")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_unknown_fqn_is_refused_actionably():
    bad = "Catalog.NoSuchObject_zzz"
    r = call("list_modules", {"projectName": PROJECT, "fqn": bad})
    e = assert_error(r, "an fqn naming no object")
    assert_error_quality(e, names=["NoSuchObject_zzz"], suggests=["get_metadata_objects"],
                         ctx="unknown fqn")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_retired_objectname_is_refused():
    r = call("list_modules", {"projectName": PROJECT, "objectName": "OK"})
    e = assert_error(r, "the retired objectName argument")
    assert_error_quality(e, names=["objectName"], suggests=["fqn"], ctx="retired objectName")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="list_modules", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_list_modules
    contract_list_modules(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")


@e2e_test(tool="list_modules", kind="read")
def test_extension_scope_list_modules():
    from harness import TESTS_PROJECT, TESTS_PROJECT_REL, assert_no_diff_rel
    result = call("list_modules", {"projectName": TESTS_PROJECT, "fqn": "CommonModule.Calc"})
    assert_ok(result)
    assert_contains(result.text, "**Extension scope:** This extension's modules (possibly just interceptors) only. "
                    "For adopted objects, also read the base project '" + PROJECT + "'.")
    assert_contains(result.text, "**Total:** 1 modules")
    assert_contains(result.text, "| CommonModule.Calc | Module |")
    assert_not_contains(result.text, "No matching modules in this extension.")
    assert_not_contains(result.text, "No modules found.")
    assert_no_diff_rel(TESTS_PROJECT_REL)
    assert_no_diff()


@e2e_test(tool="list_modules", kind="read")
def test_module_pages_follow_the_filtered_order():
    args = {"projectName": PROJECT, "metadataType": "commonModules", "nameFilter": "Cascade", "limit": 1}
    first = call("list_modules", args)
    assert_ok(first)
    assert_contains(first.text, "**Total:** 2 modules (showing 1-1 of 2; next page: offset=1)")
    assert_contains(first.text, "| CommonModule.CascadeEn | Module |")
    assert_not_contains(first.text, "CommonModule.CascadeUser")
    last = call("list_modules", dict(args, offset=1))
    assert_ok(last)
    assert_contains(last.text, "**Total:** 2 modules (showing 2-2 of 2)")
    assert_contains(last.text, "| CommonModule.CascadeUser | Module |")
    assert_not_contains(last.text, "CommonModule.CascadeEn")
    assert_not_contains(last.text, "next page:")
    assert_no_diff()
