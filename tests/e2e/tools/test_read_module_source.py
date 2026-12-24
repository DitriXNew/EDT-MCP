"""
e2e tests for read_module_source (kind: read).

read_module_source reads a module named by its address: fqn (the object that owns it) and
moduleType (omitted when the object has one module kind). It returns YAML frontmatter
(projectName, fqn, moduleType, contentHash, totalLines; plus startLine/endLine for non-empty
files) followed by the source in a fenced bsl block. Response type is MARKDOWN, so the payload
lands in Result.text. The answer names the module by its canonical English pair, never by a file.

A read tool must never mutate the project on disk: every test below ends with
assert_no_diff() as the non-destructive guardrail (SKILL §4).

Happy-path fixtures (committed baseline of TestConfiguration):
  - CommonModule.Error          -> single token "Error"
  - CommonModule.OK             -> EMPTY (totalLines == 0)
  - CommonModule.Вычисление     -> Функция Маркер() Экспорт / Возврат 1;
  - Configuration               -> ManagedApplicationModule (several kinds: moduleType required)

Negative matrix targets the tool's REAL errors:
  - missing projectName / fqn   -> "<param> is required"
  - non-existent project        -> "Project not found: <name>. Use list_projects ..."
  - unknown owner               -> "No metadata object '<fqn>' ... get_metadata_objects lists the objects."
  - several kinds, none named   -> "'<fqn>' has several modules: ... Pass moduleType."
  - a kind the owner lacks      -> "'<fqn>' has no <kind>; its modules: ..."
  - kind appended to the fqn    -> "... ends with a module kind ... pass fqn '<owner>' and moduleType ..."
  - existing object, no module  -> "Module '<fqn> <kind>' has no source file yet ... write_module_source mode=create"
  - a template                  -> refused: read it with get_metadata_details, edit it with template_content
  - the retired modulePath      -> refused as an unknown argument, naming fqn + moduleType
  - startLine past the end      -> "startLine <n> is past the end of the module: totalLines is <m> ..."
"""

import re

from harness import (
    call, assert_ok, assert_error, assert_error_quality, E2EAssertion,
    assert_contains, assert_not_contains, assert_no_diff, e2e_test, PROJECT,
)

ERROR_FQN = "CommonModule.Error"
EMPTY_FQN = "CommonModule.OK"
RU_NAME = "Вычисление"
RU_COMMON_MODULE = "ОбщийМодуль"
RU_MODULE = "Модуль"
RU_MANAGED_APP_MODULE = "МодульУправляемогоПриложения"
_HASH = re.compile(r'contentHash:\s*"?([0-9a-f]{16})"?')


def _no_path(text, ctx):
    """The answer names the module by its address only: no file, no retired key."""
    assert_not_contains(text or "", ".bsl", ctx + ": the answer names no file")
    assert_not_contains(text or "", "src/", ctx + ": the answer names no file")
    assert_not_contains(text or "", "module:", ctx + ": the retired module key is gone")
    assert_not_contains(text or "", "modulePath", ctx + ": the retired modulePath is gone")


# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="read_module_source", kind="read")
def test_reads_module_content_and_does_not_mutate():
    """Full-file read of a non-empty module returns its real source + frontmatter naming the pair.

    Mutation thinking: if the tool returned a no-op / wrong file / empty body,
    the 'Error' token or the module address would be absent and this would FAIL.
    """
    r = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN})
    assert_ok(r, "read non-empty module")
    assert_contains(r.text, "fqn: CommonModule.Error\nmoduleType: Module\n",
                    "frontmatter must name the module read by its pair")
    assert_contains(r.text, "```bsl\nError\n```", "fenced body must contain the module's real source")
    assert_contains(r.text, "totalLines", "frontmatter must report totalLines")
    _no_path(r.text, "a module read")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_emits_content_hash_for_lost_update_round_trip():
    """The frontmatter carries a contentHash token for the optimistic-lock round-trip, stable across
    reads; the omitted and the explicit moduleType of a single-kind owner read the same module."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN})
    assert_ok(r, "read for contentHash")
    m = _HASH.search(r.text or "")
    if not m:
        raise E2EAssertion("contentHash is not a 16-hex token:\n%s" % (r.text or "")[:300])
    r2 = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN, "moduleType": "Module"})
    assert_ok(r2, "read with the explicit moduleType")
    m2 = _HASH.search(r2.text or "")
    assert m2 and m2.group(1) == m.group(1), "contentHash must be stable across reads of an unchanged file"
    assert r2.text == r.text, "an omitted moduleType on a single-kind owner reads that one module"
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_reads_empty_module_reports_zero_lines():
    """An empty module reads back with totalLines: 0 (the documented contract)."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": EMPTY_FQN})
    assert_ok(r, "read empty module")
    assert_contains(r.text, "fqn: CommonModule.OK\nmoduleType: Module\n", "frontmatter must name the empty module")
    assert_contains(r.text, "totalLines: 0", "empty file must report totalLines: 0")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_line_range_clamps_to_first_line():
    """A startLine/endLine range returns the requested window with matching frontmatter."""
    r = call("read_module_source", {
        "projectName": PROJECT, "fqn": ERROR_FQN,
        "startLine": 1, "endLine": 1,
    })
    assert_ok(r, "read line range 1..1")
    assert_contains(r.text, "startLine: 1", "frontmatter must echo the requested startLine")
    assert_contains(r.text, "endLine: 1", "frontmatter must echo the requested endLine")
    assert_contains(r.text, "Error", "the single source line must be present in the window")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_start_line_past_the_end_is_refused_with_the_line_count():
    """A startLine past the last line is refused with totalLines, not answered with the last line."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN, "startLine": 900})
    err = assert_error(r, "startLine past the end")
    assert_error_quality(err, names=["startLine 900", "totalLines is 1"], suggests=["omit it"],
                         ctx="a startLine past the end names the line count")
    assert_not_contains(r.text or "", "```bsl", "a refused read must return no module text")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_russian_type_and_kind_tokens_answer_canonical_english():
    """Type and kind tokens are bilingual; the Name is the programmatic Cyrillic Name; the answer is
    canonical English and the same text as the English call."""
    english = call("read_module_source", {"projectName": PROJECT, "fqn": "CommonModule." + RU_NAME})
    assert_ok(english, "read by English tokens")
    russian = call("read_module_source", {"projectName": PROJECT, "fqn": RU_COMMON_MODULE + "." + RU_NAME,
                                          "moduleType": RU_MODULE})
    assert_ok(russian, "read by Russian tokens")
    assert_contains(russian.text, "fqn: CommonModule." + RU_NAME + "\nmoduleType: Module\n",
                    "Russian tokens are answered in canonical English")
    assert_contains(russian.text, "Функция Маркер() Экспорт", "the real Russian module is read")
    assert russian.text == english.text, "both spellings address the same module:\n%s\n%s" % (russian.text,
                                                                                               english.text)
    _no_path(russian.text, "a Russian-token read")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_configuration_module_accepts_its_kind_in_both_languages():
    """Configuration has several module kinds: the kind is named, English or Russian."""
    for kind in ("ManagedApplicationModule", RU_MANAGED_APP_MODULE):
        r = call("read_module_source", {"projectName": PROJECT, "fqn": "Configuration", "moduleType": kind})
        assert_ok(r, "read the managed application module as " + kind)
        assert_contains(r.text, "fqn: Configuration\nmoduleType: ManagedApplicationModule\n",
                        "the configuration module is answered by its canonical pair")
        _no_path(r.text, "a configuration module read")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_english_object_name_resolves_in_upper_and_lower_case():
    """#550: both cases must read the existing Error module's source; the answer carries the Name as
    the model spells it."""
    for name in ("ERROR", "error"):
        result = call("read_module_source", {"projectName": PROJECT, "fqn": "CommonModule." + name})
        assert_ok(result, "read English object name in another case")
        assert_contains(result.text, "fqn: CommonModule.Error\n", "echo the canonical Name")
        assert_contains(result.text, "```bsl\nError\n```", "the real file's source must be returned")
    assert_no_diff("case-insensitive reads must leave the fixture unchanged")


@e2e_test(tool="read_module_source", kind="read")
def test_russian_object_name_resolves_in_upper_and_lower_case():
    """The programmatic Cyrillic Name is case-insensitive, independently of synonyms."""
    for name in ("ВЫЧИСЛЕНИЕ", "вычисление"):
        result = call("read_module_source", {"projectName": PROJECT, "fqn": "CommonModule." + name})
        assert_ok(result, "read Russian object name in another case")
        assert_contains(result.text, "fqn: CommonModule.Вычисление\n", "echo the canonical Cyrillic Name")
        assert_contains(result.text, "Функция Маркер() Экспорт", "the real Russian module must be read")
        assert_contains(result.text, "Возврат 1;", "the real method body must be read")
    assert_no_diff("case-insensitive Russian reads must leave the fixture unchanged")


@e2e_test(tool="read_module_source", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_read_module_source
    contract_read_module_source(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="read_module_source", kind="read")
def test_missing_projectname_errors_clearly():
    """Missing required projectName -> clear, value-naming error; no disk change."""
    r = call("read_module_source", {"fqn": ERROR_FQN})
    err = assert_error(r, "missing required projectName")
    # AUDIT: this message names the param but offers NO next step, so suggests=[] is intentional.
    assert_error_quality(err, names=["projectName is required"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_missing_fqn_errors_with_example():
    """Missing fqn -> the error names the param and shows owner examples."""
    r = call("read_module_source", {"projectName": PROJECT})
    err = assert_error(r, "missing required fqn")
    assert_error_quality(err, names=["fqn is required"], suggests=["get_metadata_objects"],
                         ctx="missing fqn names the param and shows an owner example")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_nonexistent_project_errors_clearly():
    """A non-existent projectName -> error names the bad project and list_projects."""
    bad = "NoSuchProject_ZZZ"
    r = call("read_module_source", {"projectName": bad, "fqn": ERROR_FQN})
    err = assert_error(r, "non-existent project")
    assert_error_quality(err, names=[bad, "Project not found"], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_unknown_owner_is_refused_actionably():
    """An object that does not exist -> the error names it and the tool that lists objects."""
    bad = "CommonModule.DoesNotExist_zzz"
    r = call("read_module_source", {"projectName": PROJECT, "fqn": bad})
    err = assert_error(r, "unknown owner")
    assert_error_quality(err, names=[bad], suggests=["get_metadata_objects"],
                         ctx="an unknown owner names the value and the discovery tool")
    assert_not_contains(r.text or "", "```bsl", "a refused read must return no module text")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_several_kinds_without_module_type_are_refused():
    """Configuration has several modules: without moduleType the refusal lists them."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": "Configuration"})
    err = assert_error(r, "a multi-kind owner without moduleType")
    assert_error_quality(err, names=["Configuration", "ManagedApplicationModule", "SessionModule"],
                         suggests=["Pass moduleType"], ctx="the refusal lists the owner's kinds")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_foreign_kind_is_refused_with_the_owners_kinds():
    """A common module has only Module: ObjectModule is refused naming the kinds it has."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN, "moduleType": "ObjectModule"})
    err = assert_error(r, "a kind the owner does not have")
    assert_error_quality(err, names=["'" + ERROR_FQN + "' has no ObjectModule"], suggests=["its modules: Module"],
                         ctx="a foreign kind is refused listing the owner's kinds")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_kind_appended_to_the_fqn_is_refused_with_the_split():
    """'CommonModule.Error.Module' carries the kind inside fqn: the refusal shows the two values."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": ERROR_FQN + ".Module"})
    err = assert_error(r, "a kind appended to fqn")
    assert_error_quality(err, names=[ERROR_FQN + ".Module"],
                         suggests=["fqn '" + ERROR_FQN + "' and moduleType 'Module'"],
                         ctx="the refusal separates the owner and the kind")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_unwritten_module_of_an_existing_object_points_at_write_module_source():
    """Catalog.Catalog exists but has no ManagerModule: the answer says the module was never written and
    how to create it, by address and without a file path."""
    r = call("read_module_source", {"projectName": PROJECT, "fqn": "Catalog.Catalog",
                                    "moduleType": "ManagerModule"})
    err = assert_error(r, "an existing object's unwritten module")
    assert_error_quality(err, names=["Catalog.Catalog ManagerModule", "has no source file yet"],
                         suggests=["write_module_source mode=create"],
                         ctx="an unwritten module names the create route")
    _no_path(err, "an unwritten module")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_template_is_refused_with_the_template_tools():
    """Templates are not modules: a template address names the tools that read and edit it."""
    for fqn in ("CommonTemplate.PrintForm", "Catalog.Catalog.Template.Invoice"):
        r = call("read_module_source", {"projectName": PROJECT, "fqn": fqn})
        err = assert_error(r, "a template address " + fqn)
        assert_error_quality(err, names=[fqn], suggests=["get_metadata_details", "template_content"],
                             ctx="a template is refused naming the template tools")
        assert_not_contains(r.text or "", "```bsl", "a refused read must return no text")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_retired_module_path_is_refused():
    """modulePath is gone: passing it - alone, or beside fqn, or as a traversal - is refused as a
    retired argument naming the module address, and no module text is returned."""
    for arguments in ({"projectName": PROJECT, "modulePath": "CommonModules/Error/Module.bsl"},
                      {"projectName": PROJECT, "fqn": ERROR_FQN, "modulePath": "CommonModules/Error/Module.bsl"},
                      {"projectName": PROJECT, "modulePath": "../.project"}):
        r = call("read_module_source", arguments)
        err = assert_error(r, "the retired modulePath")
        assert_error_quality(err, names=["modulePath"], suggests=["fqn", "moduleType"],
                             ctx="a retired path argument names the address to pass")
        assert_not_contains(r.text or "", "```bsl", "a refused read must return no module text")
    assert_no_diff("refused reads must leave the fixture unchanged")


@e2e_test(tool="read_module_source", kind="read")
def test_path_spellings_in_fqn_are_refused_as_malformed():
    """A path, traversal or URI passed as fqn is no address: refused by spelling, naming the form."""
    for bad in ("CommonModules/Error/Module.bsl", "../.project", "CommonModules\\..\\..\\.project",
                "file:///C:/x/Module.bsl"):
        r = call("read_module_source", {"projectName": PROJECT, "fqn": bad})
        err = assert_error(r, "a path spelled as fqn: " + bad)
        # Either "<value> is not a metadata object address" or "Unknown metadata type '<head>'":
        # both show the CommonModule owner form.
        assert_error_quality(err, suggests=["CommonModule"],
                             ctx="a path in fqn is refused with the address form")
        assert_not_contains(err, "No such file", "a path in fqn is never opened as a file")
        assert_not_contains(r.text or "", "```bsl", "a refused read must return no module text")
    assert_no_diff("refused reads must leave the fixture unchanged")
