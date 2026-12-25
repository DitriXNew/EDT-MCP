"""
e2e tests for read_method_source (kind: read).

What the tool does
------------------
Reads procedures/functions out of a BSL module by name, instead of returning
the whole file. Params (see getInputSchema / execute):
  - projectName : EDT project name (required)
  - fqn         : the object that owns the module, e.g. 'CommonModule.Calc' (required)
  - moduleType  : the module of that object; omitted when the object has one module kind
  - methodName  : procedure/function name, CASE-INSENSITIVE (findMethod uses
                  equalsIgnoreCase) -> the single-method answer below
  - methodNames : up to 50 names read in one call -> one front matter for the module,
                  then one '### <Name>' section per found method in request order
  At least one of methodName / methodNames is required.
There is NO line/column/position parameter — addressing is purely by method
NAME. So the generic "position with no symbol / out-of-range line/column"
negatives do not apply to this tool; the negative matrix below is adapted to
its real surface (bad project / bad module address / bad method name / each missing
required arg).

ResponseType = MARKDOWN, so the happy payload is in r.text (r.structured is None).
A successful read is a YAML front-matter block (FrontMatter) followed by a
```bsl fenced code block carrying the EXACT source lines of the method:

    ---
    projectName: TestConfiguration
    fqn: CommonModule.Calc
    moduleType: Module
    contentHash: "<16 hex>"
    method: Add
    type: Function
    export: true
    startLine: 1
    endLine: 3
    totalLines: 7
    ---
    ```bsl
    Функция Add(A, B) Экспорт
    \tВозврат A + B;
    КонецФункции
    ```

Error contract — TWO DISTINCT shapes (verified in the Java)
-----------------------------------------------------------
1. is_error TRUE (ToolResult.error -> {"success":false,...}; the protocol handler
   diverts these to a structured JSON error so is_error is set):
     - missing projectName / fqn   -> "<name> is required"; then neither methodName
       nor methodNames -> "methodName is required (or pass methodNames, ...)"
     - non-existent project        -> "Project not found: <projectName>"
     - unknown owner               -> "No metadata object '<fqn>' ... get_metadata_objects ..."
     - the retired modulePath      -> refused naming fqn and moduleType
2. Missing methods also return is_error TRUE, with the requested names and the
   available-method list as the recovery hint.

The Calc module fixture (TestConfiguration/src/CommonModules/Calc/Module.bsl,
committed, 7 lines):
    1: Функция Add(A, B) Экспорт      -> Function Add, exported, body line 2
    2: \tВозврат A + B;
    3: КонецФункции
    4: (blank)
    5: Процедура Test() Экспорт       -> Procedure Test, exported, calls Add
    6: \tРезультат = Add(1, 2);
    7: КонецПроцедуры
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

# The committed code fixture: CommonModule.Calc, its only module.
CALC_FQN = "CommonModule.Calc"
# How answers and messages name that module.
CALC_LABEL = "CommonModule.Calc Module"
OVERLAP_LABEL = CALC_LABEL


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="read_method_source", kind="read")
def test_reads_function_add_body_and_metadata():
    """Read the Function 'Add' by name. Assert the REAL extracted body lines AND
    the real front-matter metadata (type=Function, export=true, method=Add). Each
    assertion is fixture-specific: a broken tool (no-op, wrong method extracted,
    whole-file dump, dropped export flag) would FAIL at least one.

    Mutation thinking:
      - body line 'Возврат A + B;' proves it returned Add's actual source, not a
        stub and not Test's body (which has 'Результат = Add(1, 2);').
      - 'КонецПроцедуры' is Test's closer; asserting it is ABSENT proves the tool
        sliced just Add (lines 1-3), not the whole file.
      - 'type: Function' + 'export: true' prove the signature metadata is real."""
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
        "methodName": "Add",
    })
    assert_ok(r, "read_method_source Add")

    # MARKDOWN tool -> payload in r.text, never structuredContent.
    assert r.structured is None, \
        "read_method_source is a MARKDOWN tool; structuredContent must be None"

    # Front-matter metadata (FrontMatter block) — real, method-specific values.
    assert_contains(r.text, "method: Add",
                    "front-matter must name the resolved method Add")
    assert_contains(r.text, "type: Function",
                    "Add is a Функция -> type Function")
    assert_contains(r.text, "export: true",
                    "Add is declared Экспорт -> export true")
    assert_contains(r.text, "fqn: CommonModule.Calc\nmoduleType: Module\n",
                    "front-matter must name the module by its address")
    assert_not_contains(r.text, ".bsl", "the answer names no file")
    assert_not_contains(r.text, "module:", "the retired module key is gone")

    # The fenced code block must carry Add's EXACT source lines.
    assert_contains(r.text, "Функция Add(A, B) Экспорт",
                    "must return Add's real signature line")
    assert_contains(r.text, "Возврат A + B;",
                    "must return Add's real body line, not a stub")

    # Slicing guard: Add is lines 1-3 only. Test's closer must NOT leak in —
    # proves the tool extracted just the method, not the whole module.
    assert_not_contains(r.text, "КонецПроцедуры",
                        "Test's closer must not appear -> Add was sliced, not whole file")
    assert_not_contains(r.text, "Результат = Add(1, 2);",
                        "Test's body must not appear in Add's extraction")

    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_emits_whole_module_content_hash_matching_read_module_source():
    """The front-matter carries a contentHash — the WHOLE-module token (not just this
    method) — so a method read round-trips into write_module_source's expectedHash.

    Mutation thinking: the token MUST equal what read_module_source emits for the same
    file (both hash the canonical module text). If read_method_source hashed only the
    method fragment, or used a different canonical form, the two tokens would differ and
    the cross-tool round-trip would silently break — this asserts they are identical."""
    import re
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN, "methodName": "Add",
    })
    assert_ok(r, "read_method_source Add for contentHash")
    assert_contains(r.text, "contentHash", "front-matter must carry a contentHash")
    m = re.search(r'contentHash:\s*"?([0-9a-f]{16})"?', r.text or "")
    if not m:
        from harness import E2EAssertion
        raise E2EAssertion("contentHash is not a 16-hex token:\n%s" % (r.text or "")[:300])
    # Must equal the module-level token, proving it's the whole-module hash.
    mod = call("read_module_source", {"projectName": PROJECT, "fqn": CALC_FQN})
    mm = re.search(r'contentHash:\s*"?([0-9a-f]{16})"?', mod.text or "")
    assert mm and mm.group(1) == m.group(1), \
        "read_method_source contentHash must equal read_module_source's whole-module token"
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_reads_procedure_test_body_and_metadata():
    """Read the Procedure 'Test' by name -> the OTHER method in the same module.
    Asserting Test's real body ('Результат = Add(1, 2);') and type=Procedure proves
    the tool resolves by NAME (not always returning the first method) and reports
    the correct Procedure-vs-Function kind. Add's body must be absent."""
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
        "methodName": "Test",
    })
    assert_ok(r, "read_method_source Test")

    assert_contains(r.text, "method: Test",
                    "front-matter must name the resolved method Test")
    assert_contains(r.text, "type: Procedure",
                    "Test is a Процедура -> type Procedure (not Function)")
    assert_contains(r.text, "export: true",
                    "Test is declared Экспорт -> export true")

    assert_contains(r.text, "Процедура Test() Экспорт",
                    "must return Test's real signature line")
    assert_contains(r.text, "Результат = Add(1, 2);",
                    "must return Test's real body line (the call to Add)")

    # Resolved Test, not Add: Add's body line must NOT be present.
    assert_not_contains(r.text, "Возврат A + B;",
                        "Add's body must not appear -> the tool resolved Test by name")

    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_method_name_is_case_insensitive():
    """findMethod uses equalsIgnoreCase, so the lower-case 'add' must resolve to the
    Function Add and return its real body. A tool doing a case-SENSITIVE match would
    instead fall into the not-found listing path (no 'Возврат A + B;'), so asserting
    the real body here proves the documented case-insensitive contract.

    We assert on the BODY line (not the front-matter 'method:' value), because the
    front-matter method name differs between the EMF path (canonical 'Add') and the
    text-fallback path (echoes 'add'); the body line is invariant across both."""
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
        "methodName": "add",  # lower-case on purpose
    })
    assert_ok(r, "read_method_source case-insensitive 'add'")
    assert_contains(r.text, "Возврат A + B;",
                    "lower-case 'add' must resolve to Function Add (case-insensitive)")
    # Not the not-found listing path: the listing would NOT contain the body line,
    # so its presence already proves resolution; also assert the file body opener.
    assert_contains(r.text, "Функция Add(A, B) Экспорт",
                    "case-insensitive resolution must return Add's signature")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX — method not found (isError with available methods)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="read_method_source", kind="read")
def test_unknown_method_is_error_listing_available_methods():
    """Missing methods are errors with real sibling methods as the recovery hint."""
    bad_method = "NoSuchMethod_e2e"
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
        "methodName": bad_method,
    })
    assert r.is_error, "unknown method must return isError"
    assert_contains(r.error_text(), bad_method,
                    "the not-found report must name the method the caller asked for")
    assert_contains(r.error_text(), "not found",
                    "the report must state the method was not found")
    # The listing must enumerate the REAL sibling methods of Calc — the actionable
    # next step. Both fixture methods must appear.
    assert_contains(r.error_text(), "Available methods",
                    "the report must offer the available-methods listing")
    assert_contains(r.error_text(), "Add",
                    "the available-methods listing must include the real method Add")
    assert_contains(r.error_text(), "Test",
                    "the available-methods listing must include the real method Test")
    # Mutation guard: it must NOT have silently returned a method body.
    assert_not_contains(r.text, "Возврат A + B;",
                        "an unknown method must NOT return Add's body")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX — ToolResult.error paths (is_error TRUE)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="read_method_source", kind="read")
def test_unknown_owner_errors_and_names_it():
    """An owner that does not exist is refused naming it and the tool that lists objects."""
    bad_owner = "CommonModule.NoSuchModule_e2e"
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": bad_owner,
        "methodName": "Add",
    })
    e = assert_error(r, "unknown owner")
    assert_error_quality(e, names=[bad_owner], suggests=["get_metadata_objects"],
                         ctx="an unknown owner names the value and the discovery tool")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_russian_type_and_kind_tokens_read_the_same_method():
    """Russian type/kind tokens and the omitted kind of a single-kind owner address one module;
    the answer is the canonical English pair and the same text for every spelling."""
    answers = []
    for address in ({"fqn": CALC_FQN}, {"fqn": CALC_FQN, "moduleType": "Module"},
                    {"fqn": "ОбщийМодуль.Calc", "moduleType": "Модуль"}):
        r = call("read_method_source", {"projectName": PROJECT, **address, "methodName": "Add"})
        assert_ok(r, "read Add by %r" % (address,))
        assert_contains(r.text, "fqn: CommonModule.Calc\nmoduleType: Module\n", "the canonical pair")
        answers.append(r.text)
    assert answers[0] == answers[1] == answers[2], "every spelling must read the same answer:\n%s" % answers
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_module_type_refusals_name_the_owners_kinds():
    """Several kinds without moduleType, and a kind the owner lacks, are refused listing its kinds."""
    several = call("read_method_source", {"projectName": PROJECT, "fqn": "Configuration", "methodName": "X"})
    e = assert_error(several, "Configuration without moduleType")
    assert_error_quality(e, names=["Configuration", "ManagedApplicationModule"], suggests=["Pass moduleType"])
    foreign = call("read_method_source", {"projectName": PROJECT, "fqn": CALC_FQN, "moduleType": "ObjectModule",
                                          "methodName": "Add"})
    e = assert_error(foreign, "a kind a common module does not have")
    assert_error_quality(e, names=["'CommonModule.Calc' has no ObjectModule"], suggests=["its modules: Module"])
    assert_not_contains(foreign.text or "", "Возврат A + B;", "a refused read returns no method")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_retired_module_path_is_refused():
    r = call("read_method_source", {"projectName": PROJECT, "modulePath": "CommonModules/Calc/Module.bsl",
                                    "methodName": "Add"})
    e = assert_error(r, "the retired modulePath")
    assert_error_quality(e, names=["modulePath"], suggests=["fqn", "moduleType"],
                         ctx="a retired path argument names the address to pass")
    assert_not_contains(r.text or "", "Возврат A + B;", "a refused read returns no method")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Valid-shaped args but the project does not exist -> ProjectContext.exists()
    is false (in readMethodViaEmf, before any module load) ->
    ToolResult.error(ProjectContext.notFoundMessage(name)) -> is_error TRUE. The
    message both names the bad value AND points at list_projects (the migrated,
    actionable wording shared by every project-not-found site)."""
    bad_project = "NoSuchProject_ZZZ_e2e"
    r = call("read_method_source", {
        "projectName": bad_project,
        "fqn": CALC_FQN,
        "methodName": "Add",
    })
    e = assert_error(r, "non-existent project")
    # Actionable: names the bad project AND points at list_projects (the sibling
    # that enumerates valid projects) — the shared ProjectContext.notFoundMessage.
    assert_error_quality(e, names=[bad_project], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_missing_projectname_errors_clearly():
    """projectName omitted. requireArguments checks projectName FIRST ->
    ToolResult.error("projectName is required") -> is_error TRUE."""
    r = call("read_method_source", {
        "fqn": CALC_FQN,
        "methodName": "Add",
    })
    e = assert_error(r, "missing projectName")
    # AUDIT: names the missing param but offers no next step (no list_projects hint).
    # suggests=[] is intentional -> fix-card.
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_missing_fqn_errors_clearly():
    """fqn omitted (projectName present, so its guard passes first) -> "fqn is required"
    with owner examples -> is_error. Distinct guard from the projectName case."""
    r = call("read_method_source", {
        "projectName": PROJECT,
        "methodName": "Add",
    })
    e = assert_error(r, "missing fqn")
    assert_error_quality(e, names=["fqn is required"], suggests=["get_metadata_objects"],
                         ctx="missing fqn names the param and an owner example")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_missing_methodname_errors_clearly():
    """methodName omitted (projectName + fqn present, so they pass first) ->
    the THIRD requireArguments guard fires -> "methodName is required" -> is_error.
    This is the last of the three required args; asserting it proves the full
    required-arg chain is enforced, not just the first one or two."""
    r = call("read_method_source", {
        "projectName": PROJECT,
        "fqn": CALC_FQN,
    })
    e = assert_error(r, "missing methodName")
    # AUDIT: names the missing param but offers no read_method_source-specific hint
    # (e.g. 'use get_module_structure to list method names'). suggests=[]
    # intentional -> fix-card.
    assert_error_quality(e, names=["methodName"], suggests=[],
                         ctx="missing methodName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# methodNames — several methods of one module in one call (#889)
# ──────────────────────────────────────────────────────────────────────────────
_HASH_RE = r'contentHash:\s*"?([0-9a-f]{16})"?'


def _module_hash():
    import re
    mod = call("read_module_source", {"projectName": PROJECT, "fqn": CALC_FQN})
    assert_ok(mod, "read_module_source Calc for the module token")
    m = re.search(_HASH_RE, mod.text or "")
    assert m, "read_module_source must emit a 16-hex contentHash:\n%s" % (mod.text or "")[:300]
    return m.group(1)


@e2e_test(tool="read_method_source", kind="read")
def test_method_names_reads_add_and_test_in_one_call_with_one_hash():
    """methodNames=[Add, Test] returns ONE front matter for the module and one section per
    method, in request order. Mutation thinking:
      - two '---' header blocks would mean the tool concatenated two single answers;
      - 'methodsFound: 2' and both bodies prove both methods were located;
      - the request [Test, Add] is the REVERSE of the module order, so Test's section
        coming first pins request order (a module-order renderer would put Add first);
      - the one contentHash must equal read_module_source's whole-module token."""
    import re
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN, "methodNames": ["Test", "Add"],
    })
    assert_ok(r, "read_method_source methodNames [Test, Add]")
    text = r.text or ""
    assert r.structured is None, "read_method_source is a MARKDOWN tool"
    assert text.startswith("---\n"), "the answer must open with the one front matter:\n%s" % text[:200]
    assert text.count("\n---\n") == 1, "exactly one front-matter block expected:\n%s" % text[:600]
    assert_contains(text, "methodsFound: 2", "both methods were found")
    assert_not_contains(text, "methodsNotFound", "nothing is missing")
    assert_not_contains(text, "\nmethod: ", "the sectioned answer has no single-method key")
    hashes = re.findall(_HASH_RE, text)
    assert len(hashes) == 1, "one contentHash for the whole call, got %r" % hashes
    assert hashes[0] == _module_hash(), "contentHash must equal read_module_source's token"
    test_at = text.find("### Test")
    add_at = text.find("### Add")
    assert 0 <= test_at < add_at, "sections must follow the REQUEST order (Test, then Add):\n%s" % text
    assert_contains(text, "Процедура Test() Экспорт", "Test's real signature")
    assert_contains(text, "Результат = Add(1, 2);", "Test's real body")
    assert_contains(text, "Функция Add(A, B) Экспорт", "Add's real signature")
    assert_contains(text, "Возврат A + B;", "Add's real body")
    assert_contains(text, "Procedure · export · lines 5-7", "Test's summary line")
    assert_contains(text, "Function · export · lines 1-3", "Add's summary line")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_method_names_partial_miss_lists_not_found_and_returns_found():
    """One real and one missing name: the found method is rendered, the missing one is
    named in methodsNotFound, and the call is NOT the all-missing listing."""
    missing = "NoSuchMethod_e2e"
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN, "methodNames": [missing, "Test"],
    })
    assert_ok(r, "partial miss is a success")
    assert_contains(r.text, "methodsFound: 1", "one method found")
    assert_contains(r.text, 'methodsNotFound: ["%s"]' % missing,
                    "the missing name is reported as a double-quoted YAML string")
    assert_contains(r.text, "### Test", "the found method still gets its section")
    assert_contains(r.text, "Результат = Add(1, 2);", "Test's real body")
    assert_not_contains(r.text, "Available methods", "a partial miss is not the not-found listing")
    assert_not_contains(r.text, "Возврат A + B;", "Add was not requested")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_method_names_all_missing_lists_available_methods():
    """Every requested name missing: the existing not-found listing, naming EVERY requested
    name and listing the module's real methods in an error response."""
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN,
        "methodNames": ["Nope1_e2e", "Nope2_e2e"],
    })
    assert r.is_error, "all-missing must return isError"
    assert_contains(r.error_text(), "Error: Methods 'Nope1_e2e', 'Nope2_e2e' not found in " + CALC_LABEL,
                    "the listing names every requested name")
    assert_contains(r.error_text(), "Available methods", "the listing offers the module's methods")
    assert_contains(r.error_text(), "- Add", "Add is listed")
    assert_contains(r.error_text(), "- Test", "Test is listed")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_neither_name_parameter_errors_naming_both():
    """Neither methodName nor methodNames: a structured error naming both parameters and the
    discovery tool. An empty methodNames array counts as absent."""
    for extra in ({}, {"methodNames": []}):
        args = {"projectName": PROJECT, "fqn": CALC_FQN}
        args.update(extra)
        r = call("read_method_source", args)
        e = assert_error(r, "no method name at all %r" % (extra,))
        assert_error_quality(e, names=["methodName", "methodNames"], suggests=["get_module_structure"],
                             ctx="the refusal names both name parameters")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_more_than_fifty_method_names_is_refused():
    """methodNames is capped at 50 entries; a longer list is refused (never truncated)."""
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN,
        "methodNames": ["M%d" % i for i in range(51)],
    })
    e = assert_error(r, "51 names")
    assert_error_quality(e, names=["methodNames", "50"], suggests=["read_module_source"],
                         ctx="the cap refusal names the limit and a way forward")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_legacy_method_name_shape_is_unchanged():
    """methodName alone keeps the historical single-method answer byte for byte (front matter
    with method/type/export/startLine/endLine, then the fence). Pinned against the committed
    Calc fixture; only the hash value is matched by pattern."""
    import re
    r = call("read_method_source", {
        "projectName": PROJECT, "fqn": CALC_FQN, "methodName": "Add",
    })
    assert_ok(r, "read_method_source methodName=Add")
    expected = (r'---\nprojectName: TestConfiguration\nfqn: CommonModule\.Calc\nmoduleType: Module\n'
                r'contentHash: "?[0-9a-f]{16}"?\nmethod: Add\ntype: Function\nexport: true\n'
                r'startLine: 1\nendLine: 3\ndeclarationLine: 1\ntotalLines: 7\n---\n'
                r'```bsl\nФункция Add\(A, B\) Экспорт\n\tВозврат A \+ B;\nКонецФункции\n```\n')
    assert re.match(expected, r.text or ""), "legacy shape changed:\n%s" % (r.text or "")[:600]
    assert_not_contains(r.text, "methodsFound", "methodName alone must not switch to sections")
    assert_not_contains(r.text, "### ", "methodName alone must not switch to sections")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_read_method_source
    contract_read_method_source(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")


@e2e_test(tool="read_method_source", kind="write-metadata")
def test_overlapping_preprocessors_recover_source_and_list_text_only_methods_on_miss():
    from harness import read_disk
    from tools.test_get_module_structure import OVERLAP_PATH, OVERLAP_SOURCE, temporary_module_source

    args = {"projectName": PROJECT, "fqn": CALC_FQN}
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, OVERLAP_SOURCE, skip_syntax_check=True):
        result = call("read_method_source", {**args, "methodNames": ["остаток", "Tail"]})
        assert_ok(result, "read methods after overlapping preprocessors")
        assert_contains(result.text, "methodsFound: 2")
        assert_contains(result.text, "### Остаток\nFunction · export · lines 14-16 · region Хвост")
        assert_contains(result.text, "Функция Остаток() Экспорт\nВозврат 42;\nКонецФункции")
        assert_contains(result.text, "### Tail\nProcedure · lines 17-18 · region Хвост")
        assert result.text.count("Span recovered from saved source text because EDT's parse of the module is incomplete.") == 2, result.text

        missing = call("read_method_source", {**args, "methodName": "Missing959"})
        message = assert_error(missing, "unknown method in an incomplete module")
        assert_error_quality(message, names=["Missing959", OVERLAP_LABEL],
            suggests=["Available methods", "- Остаток", "- Tail"])
        assert_contains(message, "- Остаток")
        assert_contains(message, "- Tail")
    assert_no_diff("restored the original Calc module after reading recovered source")


@e2e_test(tool="read_method_source", kind="write-metadata")
def test_extension_markers_inside_expressions_read_each_method_to_its_terminator():
    from harness import read_disk
    from tools.test_get_module_structure import OVERLAP_PATH, MARKER_SOURCE, temporary_module_source

    args = {"projectName": PROJECT, "fqn": CALC_FQN}
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, MARKER_SOURCE, skip_syntax_check=True):
        single = call("read_method_source", {**args, "methodName": "Расш_ЭтоЗавершен"})
        assert_ok(single, "read the method EDT ends at the marker")
        assert_contains(single.text, "startLine: 1\n")
        assert_contains(single.text, "endLine: 10\n")
        assert_contains(single.text, "\tИЛИ Состояние = 4;\nКонецФункции\n```")
        assert_contains(single.text, "Span recovered from saved source text because EDT's parse of the module is incomplete.")

        multi = call("read_method_source", {**args, "methodNames": ["БезМаркеров", "Расш_ЭтоЗавершен", "Расш_Вызвать"]})
        assert_ok(multi, "read several methods of a module with markers")
        assert_contains(multi.text, "methodsFound: 3")
        assert_contains(multi.text, "### Расш_ЭтоЗавершен\nFunction · lines 1-10 · declared at 3\n")
        assert_contains(multi.text, "### Расш_Вызвать\nProcedure · lines 12-22 · declared at 13\n")
        assert_contains(multi.text, "\tБ);\nКонецПроцедуры\n```")
        assert_contains(multi.text, "### БезМаркеров\nProcedure · export · lines 24-25\n")
    assert_no_diff("restored the original Calc module after reading methods with markers")


@e2e_test(tool="read_method_source", kind="write-metadata")
def test_a_dropped_method_the_text_cannot_delimit_is_refused_without_borrowed_bounds():
    from harness import read_disk
    from tools.test_get_module_structure import OVERLAP_PATH, UNDELIMITED_SOURCE, temporary_module_source

    args = {"projectName": PROJECT, "fqn": CALC_FQN}
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, UNDELIMITED_SOURCE, skip_syntax_check=True):
        single = call("read_method_source", {**args, "methodName": "цель"})
        message = assert_error(single, "a dropped method whose terminator shares a line")
        assert_error_quality(message, names=["Цель", OVERLAP_LABEL], suggests=["To read it", "syntax error"])
        assert_contains(message, "is declared in saved source at line 5, but its bounds cannot be read")
        assert_contains(message, " at line 6, which a line scan cannot delimit.")
        assert_not_contains(message, "СекретныйЛитерал42")
        assert_not_contains(message, "СекретныйКомментарий42")
        assert_not_contains(message, "Б = 1;")

        multi = call("read_method_source", {**args, "methodNames": ["Сломанная", "Цель"]})
        assert_ok(multi, "the readable method is returned beside the undelimited one")
        assert_contains(multi.text, "methodsFound: 1")
        assert_contains(multi.text, "### Сломанная\n")
        assert_contains(multi.text, "> Method 'Цель' in " + OVERLAP_LABEL + " is declared in saved source at line 5")
        assert_not_contains(multi.text, "### Цель")
        assert_not_contains(multi.text, "СекретныйЛитерал42")
    assert_no_diff("restored the original Calc module after reading an undelimited method")


@e2e_test(tool="read_method_source", kind="write-metadata")
def test_an_inline_terminator_does_not_extend_a_method_edt_ends_correctly():
    from harness import read_disk
    from tools.test_get_module_structure import OVERLAP_PATH, temporary_module_source

    # Цель ends on line 1; the next terminator belongs to Другая, which shares that line.
    source = ("Процедура Цель() КонецПроцедуры Процедура Другая()\n"
              "КонецПроцедуры\n"
              "\n"
              "Процедура Сломанная()\n"
              "\tХ = ;\n"
              "КонецПроцедуры\n")
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, source, skip_syntax_check=True):
        result = call("read_method_source", {"projectName": PROJECT, "fqn": CALC_FQN,
                                             "methodName": "Цель"})
        assert_ok(result, "read a method whose terminator shares its line with the next declaration")
        assert_contains(result.text, "startLine: 1\n")
        assert_contains(result.text, "endLine: 1\n")
        assert_contains(result.text, "Процедура Другая()\n```")
        assert_not_contains(result.text, "Span recovered from saved source text")
    assert_no_diff("restored the original Calc module after reading an inline terminator")
