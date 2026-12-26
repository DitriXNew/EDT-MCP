"""
e2e tests for go_to_definition (kind: read).

What the tool does
------------------
Semantic "Go to Definition" — the inverse of find_references. Given a SYMBOL it
finds where that symbol is DEFINED and returns the definition location + (by
default) its source. ResponseType is MARKDOWN, so the payload lives in r.text and
r.structured is always None. The result is a FrontMatter block (key: value lines)
optionally followed by a fenced ```bsl source block.

REAL input schema (verified against GoToDefinitionTool.getInputSchema / execute) —
there is NO line/column/position parameter; the tool resolves by NAME, not cursor
coordinates:
  - projectName  (required)
  - symbol       (required) — three accepted forms:
        * "ModuleName.MethodName"  (qualified method, e.g. "Calc.Add")
        * "MethodName"             (unqualified — REQUIRES fqn [+ moduleType])
        * "Type.Object"            (metadata FQN, e.g. "Catalog.Catalog";
                                    Russian type token supported)
  - fqn + moduleType (optional) — the declaring module, needed only for an unqualified method name
  - includeSource(optional bool, default true) — emit the ```bsl block or not

Code fixture (committed): CommonModule.Calc at
TestConfiguration/src/CommonModules/Calc/Module.bsl, no BOM, LF, tab-indented:
  1: Функция Add(A, B) Экспорт      <- Function "Add", EXPORTED, params A,B
  2: \tВозврат A + B;
  3: КонецФункции
  4: (blank)
  5: Процедура Test() Экспорт       <- Procedure "Test", EXPORTED, calls Add
  6: \tРезультат = Add(1, 2);
  7: КонецПроцедуры
So go_to_definition("Calc.Add") -> the Function Add definition (line 1 body),
go_to_definition("Calc.Test") -> the Procedure Test definition, and the
unqualified form go_to_definition("Add", fqn="CommonModule.Calc")
resolves the same Add. Metadata-FQN fixture: Catalog.Catalog (a Catalog with NO
.bsl modules, only a form).

Missing methods and unresolved symbols return isError with actionable hints.

Outcomes that ARE real ToolResult.error (is_error == true):
  - missing required projectName / symbol      -> "<name> is required"
  - unqualified symbol w/o fqn                 -> "fqn is required for an
                                                   unqualified method name like '<symbol>'…"
  - project not found                          -> "Project not found: <name>"
  - unknown owner for an unqualified method    -> refused by name, pointing at get_metadata_objects
  - a retired modulePath                       -> refused, naming fqn + moduleType
"""

from harness import (
    module_address,
    module_file,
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

CALC_MODULE_PATH = module_file("CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module")  # for the file-addressed read/write helpers
CALC = "CommonModule.Calc"
CALC_RU = "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.Calc"
CALC_LABEL = "CommonModule.Calc Module"
CALC_ANSWER = "fqn: CommonModule.Calc\nmoduleType: Module\n"

@e2e_test(tool="go_to_definition", kind="write-metadata")
def test_adopted_calc_resolves_a_private_base_method_by_bare_and_qualified_name():
    from harness import assert_no_diff_rel, read_disk, TESTS_PROJECT_REL
    from tools.test_get_module_structure import temporary_module_source

    original = read_disk("src/" + CALC_MODULE_PATH).removeprefix("\ufeff")
    private_source = original.replace("Функция Add(A, B) Экспорт", "Функция Add(A, B)", 1)
    assert private_source != original, "expected the exported base Calc.Add fixture"
    extension = {"projectName": PROJECT + ".tests"}

    # The adopted Calc module's tests_Test already calls Add.
    with temporary_module_source(CALC_MODULE_PATH, original, private_source):
        local = call("go_to_definition", {**extension, "symbol": "tests_Test", "fqn": CALC})
        assert_ok(local, "local extension method still resolves from the extension")
        assert_contains(local.text, "projectName: " + PROJECT + ".tests\n")
        assert_contains(local.text, "Результат = Add(1, 2);")

        bare = call("go_to_definition", {**extension, "symbol": "aDd", "fqn": CALC_RU})
        assert_ok(bare, "bare reference to non-exported base Calc.Add")
        for field in ("projectName: " + PROJECT + "\n", CALC_ANSWER + "method: Add",
                      "export: false", "startLine: 1", "endLine: 3", "Declared in the base configuration."):
            assert_contains(bare.text, field)
        assert_contains(bare.text, "Функция Add(A, B)\n\tВозврат A + B;\nКонецФункции")

        qualified = call("go_to_definition", {**extension, "symbol": "Calc.Add", "includeSource": False})
        assert_ok(qualified, "qualified reference to non-exported base Calc.Add")
        assert_contains(qualified.text, "projectName: " + PROJECT + "\n")
        assert_contains(qualified.text, "qualifiedName: Calc.Add")
        assert_contains(qualified.text, "export: false")
        assert_contains(qualified.text, "Declared in the base configuration.")
        assert_not_contains(qualified.text, "```bsl")

        missing = call("go_to_definition", {**extension, "symbol": "Calc.Missing960"})
        message = assert_error(missing, "missing from adopted module and base")
        assert_error_quality(message, names=["Missing960", CALC_LABEL], suggests=["Available methods"])
        assert_contains(message, "- tests_Test")
        assert_contains(message, "Base configuration")
        assert_contains(message, "- Add")
        assert_contains(message, "- Test\n")
    assert_no_diff("restored base Calc")
    assert_no_diff_rel(TESTS_PROJECT_REL, "navigation left the extension fixture unchanged")


@e2e_test(tool="go_to_definition", kind="write-metadata")
def test_a_dropped_method_the_text_cannot_delimit_is_refused_without_borrowed_bounds():
    from harness import read_disk
    from tools.test_get_module_structure import UNDELIMITED_SOURCE, temporary_module_source

    original = read_disk("src/" + CALC_MODULE_PATH).removeprefix("\ufeff")
    with temporary_module_source(CALC_MODULE_PATH, original, UNDELIMITED_SOURCE, skip_syntax_check=True):
        result = call("go_to_definition", {"projectName": PROJECT, "symbol": "Цель", "fqn": CALC})
        message = assert_error(result, "a dropped method whose terminator shares a line")
        assert_error_quality(message, names=["Цель", CALC_LABEL], suggests=["To read it"])
        assert_contains(message, "is declared in saved source at line 5, but its bounds cannot be read")
        assert_not_contains(message, "endLine")
        assert_not_contains(message, "СекретныйЛитерал42")
        assert_not_contains(message, "СекретныйКомментарий42")
    assert_no_diff("restored the original Calc module after an undelimited definition lookup")


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="go_to_definition", kind="read")
def test_qualified_function_add_resolves_definition_with_source():
    """Qualified "Calc.Add" resolves the CommonModule.Calc Function Add and returns
    its real definition: the module path, the method name, type=Function,
    export=true, and the actual source body. Every asserted token is
    fixture-specific so a broken resolver (no-op, wrong module, wrong method, source
    dropped) FAILS at least one assertion."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Calc.Add",
    })
    assert_ok(r, "go_to_definition Calc.Add")

    # MARKDOWN tool -> data in r.text, never r.structured.
    assert r.structured is None, \
        "go_to_definition is a MARKDOWN tool; structuredContent must be None"

    # FrontMatter proves WHERE it resolved and WHAT it resolved to.
    assert_contains(r.text, "projectName: " + PROJECT + "\n" + CALC_ANSWER + "method: Add\n",
                    "must report the Calc module address it resolved into")
    assert_not_contains(r.text, ".bsl", "a module is named by its address, never by a path")
    assert_contains(r.text, "method: Add",
                    "must report the resolved method name Add")
    assert_contains(r.text, "type: Function",
                    "Add is a Функция -> type Function (not Procedure)")
    assert_contains(r.text, "export: true",
                    "Add is Экспорт -> export true")
    # qualifiedName is emitted because the symbol carried a module prefix.
    assert_contains(r.text, "qualifiedName: Calc.Add",
                    "qualified prefix must round-trip into qualifiedName")

    # The source block carries the REAL Add body (line 1 signature + line 2 return).
    # Proves includeSource defaults on AND the right line range was read.
    assert_contains(r.text, "Функция Add(A, B) Экспорт",
                    "source must contain the real Add signature line")
    assert_contains(r.text, "Возврат A + B;",
                    "source must contain the real Add body line")

    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_qualified_procedure_test_resolves_as_procedure():
    """Qualified "Calc.Test" resolves the Procedure Test (NOT the Function Add).
    type=Procedure and the body containing the Add call (line 6) distinguish this
    from Add — a resolver that ignored the method name and always returned the
    first method would return Add and FAIL here."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Calc.Test",
    })
    assert_ok(r, "go_to_definition Calc.Test")
    assert_contains(r.text, "method: Test",
                    "must resolve the Test method, not Add")
    assert_contains(r.text, "type: Procedure",
                    "Test is a Процедура -> type Procedure")
    # The Test body calls Add -> the call line proves the correct method range.
    assert_contains(r.text, "Результат = Add(1, 2);",
                    "Test's body (the Add call on line 6) must be in the source")
    # Mutation guard: must NOT bleed the Add function body into Test's definition.
    assert_not_contains(r.text, "method: Add",
                        "resolving Test must not also report method Add")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_intercepted_method_ends_with_the_read_method_source_footer():
    """#1369: the extension intercepts Calc.Test with &ChangeAndValidate. go_to_definition ends with
    the same footer read_method_source gives, from the base and from the extension project;
    the unintercepted Calc.Add carries none."""
    footer = ("\n> **Intercepted by extension** `" + PROJECT + ".tests`: `tests_Test` via "
              "`&ChangeAndValidate`\n")
    method = call("read_method_source", {"projectName": PROJECT, **module_address(CALC_MODULE_PATH),
                                         "methodName": "Test"})
    assert_ok(method, "read_method_source Calc.Test")
    assert method.text.endswith(footer), "the reference footer: " + method.text
    for project in (PROJECT, PROJECT + ".tests"):
        r = call("go_to_definition", {"projectName": project, "symbol": "Calc.Test"})
        assert_ok(r, "go_to_definition Calc.Test from " + project)
        assert r.text.endswith("Результат = Add(1, 2);\nКонецПроцедуры\n```\n" + footer), (
            "the footer follows the body from " + project + ": " + r.text)
    assert_contains(r.text, "> Declared in the base configuration.", "the extension answer keeps its notice")
    plain = call("go_to_definition", {"projectName": PROJECT, "symbol": "Calc.Add"})
    assert_ok(plain, "go_to_definition Calc.Add")
    assert_not_contains(plain.text, "Intercepted by extension", "Add is not intercepted")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_unqualified_method_with_modulepath_resolves_same_definition():
    """Unqualified "Add" + fqn resolves the SAME Function Add as the
    qualified form. With no module prefix, qualifiedPrefix is null -> no
    qualifiedName line is emitted (the distinguishing difference vs the qualified
    happy path). A resolver that ignored fqn could not find Add and would
    fall into the symbol-not-found branch instead."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Add",
        "fqn": CALC,
    })
    assert_ok(r, "go_to_definition unqualified Add + fqn")
    assert_contains(r.text, CALC_ANSWER + "method: Add",
                    "unqualified Add must resolve via the fqn context")
    russian = call("go_to_definition", {"projectName": PROJECT, "symbol": "Add", "fqn": CALC_RU,
                                        "moduleType": "\u041c\u043e\u0434\u0443\u043b\u044c"})
    assert_ok(russian, "go_to_definition unqualified Add + Russian type and kind tokens")
    assert russian.text == r.text, "the Russian tokens must address the same module:\n%s\n%s" % (russian.text, r.text)
    assert_contains(r.text, "type: Function",
                    "the resolved Add is a Function")
    assert_contains(r.text, "Возврат A + B;",
                    "the resolved Add must carry its real body")
    # Unqualified -> no qualified prefix -> qualifiedName must be ABSENT.
    assert_not_contains(r.text, "qualifiedName:",
                        "an unqualified resolution emits no qualifiedName")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_include_source_false_omits_bsl_block_but_keeps_metadata():
    """includeSource=false must drop the ```bsl source block while still returning
    the definition metadata. Asserting the body line is ABSENT but the metadata is
    PRESENT proves the flag actually gates the source (a tool that ignored the flag
    would still emit the body and FAIL)."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Calc.Add",
        "includeSource": "false",
    })
    assert_ok(r, "go_to_definition Calc.Add includeSource=false")
    # Metadata still present.
    assert_contains(r.text, "method: Add",
                    "metadata must remain even with source suppressed")
    assert_contains(r.text, "type: Function",
                    "type metadata must remain even with source suppressed")
    # Source body must be gone (the fenced block + the return line).
    assert_not_contains(r.text, "Возврат A + B;",
                        "includeSource=false must omit the source body")
    assert_not_contains(r.text, "```bsl",
                        "includeSource=false must omit the fenced bsl block")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_metadata_fqn_resolves_object_definition():
    """A metadata FQN "Catalog.Catalog" resolves the Catalog object (NOT a method).
    The fixture Catalog has NO .bsl modules, so the tool reports kind=MetadataObject
    + name=Catalog + the explicit "No BSL modules found" marker. This exercises the
    metadata branch (resolveTwoPartSymbol step 2) distinct from the method branch."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Catalog.Catalog",
    })
    assert_ok(r, "go_to_definition Catalog.Catalog (metadata FQN)")
    assert_contains(r.text, "kind: MetadataObject",
                    "a metadata FQN must resolve as a MetadataObject, not a method")
    assert_contains(r.text, "type: Catalog",
                    "the resolved metadata type must be Catalog")
    assert_contains(r.text, "name: Catalog",
                    "the resolved object name must be Catalog")
    # Fixture Catalog has only a form, no .bsl -> the explicit empty-modules marker.
    assert_contains(r.text, "No BSL modules found",
                    "Catalog.Catalog has no .bsl modules -> the empty marker")
    # Mutation guard: a metadata object is not a method -> no method frontmatter.
    assert_not_contains(r.text, "method:",
                        "a metadata object resolution must not emit method metadata")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_russian_type_token_metadata_fqn_normalizes():
    """Bilingual addressing (CLAUDE.md): the metadata TYPE token may be Russian.
    "Справочник.Catalog" (Справочник == Catalog) must normalize via
    MetadataTypeUtils.normalizeFqn and resolve the SAME Catalog object. A tool that
    only accepted the English token would fall through to symbol-not-found here. The
    object NAME ("Catalog") is the programmatic Name and is identical in both
    dialects."""
    # "Справочник" is the Russian type token for Catalog. Kept literal so the test
    # reads in the dialect a 1C user would actually type.
    russian_fqn = "Справочник.Catalog"
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": russian_fqn,
    })
    assert_ok(r, "go_to_definition with Russian type token")
    assert_contains(r.text, "kind: MetadataObject",
                    "Russian type token must still resolve a MetadataObject")
    assert_contains(r.text, "name: Catalog",
                    "Russian-token resolution must yield the same Catalog object")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (mandatory) — real ToolResult.error (is_error == true)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="go_to_definition", kind="read")
def test_missing_symbol_errors_actionably():
    """Required `symbol` omitted -> requireArguments returns "symbol is required".
    Machine-detectable error that names the missing param."""
    r = call("go_to_definition", {"projectName": PROJECT})
    e = assert_error(r, "missing symbol")
    assert_error_quality(e, names=["symbol"], suggests=["ModuleName.MethodName", "Catalog.Products"],
                         ctx="missing symbol names the required param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_missing_projectname_errors_clearly():
    """`symbol` present but required `projectName` omitted -> "projectName is
    required". (symbol must be present, else the requireArguments order reports
    symbol first — projectName is the FIRST required name, so omitting it alone
    fires the projectName guard.)"""
    r = call("go_to_definition", {"symbol": "Calc.Add"})
    e = assert_error(r, "missing projectName")
    assert_error_quality(e, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName names the required param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_unqualified_symbol_without_fqn_errors_actionably():
    """XOR/conditional guard: an unqualified method name (no dot) with NO fqn
    cannot be located. execute() short-circuits with "fqn is required for an unqualified
    method name like 'Add'..." naming the offending symbol and the module address to pass."""
    r = call("go_to_definition", {"projectName": PROJECT, "symbol": "Add"})
    e = assert_error(r, "unqualified symbol without fqn")
    assert_error_quality(e, names=["Add", "fqn is required"], suggests=["CommonModule.Calc", "moduleType"],
                         ctx="unqualified-no-fqn names value and the fix")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_retired_module_path_is_refused():
    """The retired path parameter is refused, not silently ignored, and names the module address."""
    r = call("go_to_definition", {"projectName": PROJECT, "symbol": "Add", "modulePath": CALC_MODULE_PATH})
    e = assert_error(r, "retired modulePath")
    assert_error_quality(e, names=["modulePath"], suggests=["fqn", "moduleType"],
                         ctx="the retired path names the module address")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Valid-shaped args but the project does not exist -> ProjectContext.exists() is
    false -> the migrated ProjectContext.notFoundMessage: "Project not found: <name>.
    Use list_projects to see available projects." Names the bad value AND is
    actionable — it points at list_projects, the sibling that enumerates valid names."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("go_to_definition", {"projectName": bad, "symbol": "Calc.Add"})
    e = assert_error(r, "non-existent project")
    # Names the bad project and is actionable: the message tells you to call
    # list_projects to discover valid names.
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_unqualified_method_with_unknown_owner_errors():
    """Unqualified method + an fqn whose object does not exist: the address is refused by
    name before any module is read, pointing at the tool that lists the objects."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Add",
        "fqn": "CommonModule.NoSuchModule_e2e",
    })
    e = assert_error(r, "unqualified method + non-existent owner")
    assert_error_quality(e, names=["NoSuchModule_e2e"], suggests=["get_metadata_objects"],
                         ctx="unknown owner names the missing object")
    assert_no_diff("an invalid call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX — missing methods retain the available-method hint.
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="go_to_definition", kind="read")
def test_method_not_found_in_real_module_is_error_with_hint():
    """A missing method must be machine-detectable and list real sibling methods."""
    r = call("go_to_definition", {
        "projectName": PROJECT,
        "symbol": "Calc.NoSuchMethod_e2e",
    })
    message = assert_error(r, "missing method in a real module")
    # The diagnostic names the missing method and the module it searched.
    assert_contains(message, "NoSuchMethod_e2e",
                    "diagnostic must name the missing method")
    assert_contains(message, "not found in",
                    "diagnostic must say the method was not found")
    assert_contains(message, CALC_LABEL,
                    "diagnostic must name the module it searched")
    assert_not_contains(message, ".bsl", "the module is named by its address, never by a path")
    # Actionable list of the REAL siblings present in the module.
    assert_contains(message, "Available methods",
                    "diagnostic must list the available methods")
    assert_contains(message, "- Add",
                    "the available-methods list must include the real method Add")
    assert_contains(message, "- Test",
                    "the available-methods list must include the real method Test")
    assert_no_diff("a failed lookup must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_unknown_two_part_symbol_is_error_with_not_found_hint():
    """An unresolved symbol is an error retaining its usage hint."""
    bad = "NoSuchModule_e2e.Foo"
    r = call("go_to_definition", {"projectName": PROJECT, "symbol": bad})
    message = assert_error(r, "unresolved two-part symbol")
    # Names the unresolved symbol so a human knows exactly what failed.
    assert_contains(message, "Symbol not found",
                    "body must state the symbol was not found")
    assert_contains(message, bad,
                    "body must name the unresolved symbol")
    # The body is at least actionable for a human: it lists supported metadata types
    # and a module-address usage tip (the resolver's helpful fallback).
    assert_contains(message, "fqn='Document.SalesOrder', moduleType='ObjectModule'",
                    "the not-found body must include the actionable fqn + moduleType tip")
    assert_no_diff("a failed lookup must not touch the project on disk")


@e2e_test(tool="go_to_definition", kind="read")
def test_unadopted_module_names_base_project():
    for module in ("CascadeEn", "Вычисление"):
        result = call("go_to_definition", {"projectName": PROJECT + ".tests", "symbol": module + ".Missing"})
        message = assert_error(result)
        assert_contains(message, "**Extension scope:** This extension's symbols only. "
                        "For adopted objects, also read the base project '" + PROJECT + "'.")
        assert_not_contains(message, "This is an external-objects project")
    assert_no_diff()
