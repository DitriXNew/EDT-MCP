"""
e2e tests for get_module_structure (kind: read).

get_module_structure parses a BSL module and returns a MARKDOWN structure
report (methods table, regions, totals). Response type is MARKDOWN, so the
payload lands in Result.text on success; error payloads go through
ToolResult.error(...).toJson() and are delivered as structured isError
(JsonUtils.requireArgument / GetModuleStructureTool.execute).

The module is named by its address: fqn (the owning object) and moduleType (omitted
when the object has one module kind); the report heading is
"## Module Structure: <fqn> <moduleType>" with the canonical English pair.

Happy paths assert the real report content AND the non-destructive guardrail
(a read tool must never touch the project on disk). The negative matrix covers
the tool's REAL error paths: unknown owner, several kinds without moduleType, a
foreign kind, the retired modulePath, non-existent project, and each missing
required parameter (projectName, fqn).
"""

from contextlib import contextmanager
import re

from harness import (
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_not_contains, assert_no_diff, e2e_test, read_disk, module_address,
    module_file, PROJECT,
)

# The Calc module: its file (for the disk checks) and its address (for the calls and the answers).
OVERLAP_PATH = module_file("CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module")
OVERLAP_FQN = "CommonModule.Calc"
OVERLAP_LABEL = "CommonModule.Calc Module"
OVERLAP_SOURCE = """Procedure Head()
EndProcedure
#Если Сервер Тогда
Процедура П1()
КонецПроцедуры
#Область Несовместимый
Процедура П2()
КонецПроцедуры
#КонецЕсли
Процедура П3()
КонецПроцедуры
#КонецОбласти
#Область Хвост
Функция Остаток() Экспорт
Возврат 42;
КонецФункции
Procedure Tail()
EndProcedure
#КонецОбласти
"""

# A module the platform accepts and EDT's parser does not: extension markers inside an expression
# and inside an argument list, then a method without markers.
MARKER_SOURCE = """// Комментарий метода.
&ИзменениеИКонтроль("ЭтоЗавершен")
Функция Расш_ЭтоЗавершен(Состояние)
	Возврат Состояние = 1
	ИЛИ Состояние = 2
	#Вставка
	ИЛИ Состояние = 3
	#КонецВставки
	ИЛИ Состояние = 4;
КонецФункции

&ИзменениеИКонтроль("Вызвать")
Процедура Расш_Вызвать()
	Выполнить(А,
	#Удаление
	Истина,
	#КонецУдаления
	#Вставка
	Ложь,
	#КонецВставки
	Б);
КонецПроцедуры

Процедура БезМаркеров() Экспорт
КонецПроцедуры
"""


@contextmanager
def temporary_module_source(path, original, source, *, skip_syntax_check=False):
    args = {"projectName": PROJECT, **module_address(path), "mode": "replace"}
    disk_path = "src/" + path
    assert_ok(call("write_module_source", {**args, "expectedSource": original, "source": source,
        "skipSyntaxCheck": skip_syntax_check}), "install temporary BSL fixture")
    try:
        assert read_disk(disk_path).removeprefix("\ufeff") == source
        yield
    finally:
        assert_ok(call("write_module_source", {**args, "expectedSource": source,
            "source": original}), "restore temporary BSL fixture")
        assert read_disk(disk_path).removeprefix("\ufeff") == original


@e2e_test(tool="get_module_structure", kind="write-metadata")
def test_overlapping_preprocessors_report_incomplete_structure_and_recover_methods():
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, OVERLAP_SOURCE, skip_syntax_check=True):
        result = call("get_module_structure", {"projectName": PROJECT, "fqn": OVERLAP_FQN})
        assert_ok(result, "read overlapping preprocessor module structure")
        assert_contains(result.text, "**Incomplete EDT parse.**")
        assert_contains(result.text, "EDT model methods: 4. Saved text declarations: 6.")
        assert re.search(r"First syntax error at line 9: .+\. EDT could not reliably parse past", result.text), result.text
        assert_contains(result.text, "| Function | Остаток _(recovered from text)_ | Yes | - | 14-16 | Хвост |")
        assert_contains(result.text, "| Procedure | Tail _(recovered from text)_ | - | - | 17-18 | Хвост |")
        assert_contains(result.text, "**Total:** 5 procedures, 1 functions | **Lines:** 19")
    assert_no_diff("restored the original Calc module after reading its incomplete structure")


# A stray terminator makes EDT drop Цель; its own terminator shares line 6 with Другая's declaration, so a line
# scan would pair Цель with Другая's terminator on line 8. No diagnostic may quote line 6's literal or comment.
UNDELIMITED_SOURCE = ("Процедура Сломанная()\n"
                      "\tА = 1;\n"
                      "КонецПроцедуры\n"
                      "КонецПроцедуры\n"
                      "Процедура Цель()\n"
                      "КонецПроцедуры Процедура Другая(П = \"СекретныйЛитерал42\") // СекретныйКомментарий42\n"
                      "\tБ = 1;\n"
                      "КонецПроцедуры\n")


@e2e_test(tool="get_module_structure", kind="write-metadata")
def test_a_recovered_method_the_text_cannot_delimit_has_no_borrowed_end():
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, UNDELIMITED_SOURCE, skip_syntax_check=True):
        result = call("get_module_structure", {"projectName": PROJECT, "fqn": OVERLAP_FQN})
        assert_ok(result, "read the structure of a module whose dropped method the text cannot delimit")
        assert_contains(result.text, "**Incomplete EDT parse.**")
        assert_contains(result.text, "| Procedure | Цель _(recovered from text, end line unknown)_ | - | - | 5-? | - |")
        assert_not_contains(result.text, "5-8")
        assert_contains(result.text, "Methods recovered from text have no end line: the module has ")
        assert_contains(result.text, " at line 6, which a line scan cannot delimit.")
        assert_not_contains(result.text, "СекретныйЛитерал42")
        assert_not_contains(result.text, "СекретныйКомментарий42")
    assert_no_diff("restored the original Calc module after reading an undelimited structure")


@e2e_test(tool="get_module_structure", kind="write-metadata")
def test_extension_markers_inside_expressions_keep_every_method_whole():
    original = read_disk("src/" + OVERLAP_PATH).removeprefix("\ufeff")
    with temporary_module_source(OVERLAP_PATH, original, MARKER_SOURCE, skip_syntax_check=True):
        result = call("get_module_structure", {"projectName": PROJECT, "fqn": OVERLAP_FQN})
        assert_ok(result, "read the structure of a module with markers inside expressions")
        assert_contains(result.text, "**Incomplete EDT parse.**")
        # Each method ends on its own terminator, the first one's end read from the saved text.
        assert re.search(r"\| Расш_ЭтоЗавершен _\((?:end line from saved text|recovered from text)\)_ \| - "
                         r"\| &ИзменениеИКонтроль \| 2-10 \|", result.text), result.text
        assert re.search(r"\| Расш_Вызвать(?: _\([^)]*\)_)? \| - \| &ИзменениеИКонтроль \| 12-22 \|", result.text), result.text
        assert re.search(r"\| БезМаркеров(?: _\([^)]*\)_)? \| Yes \| - \| 24-25 \|", result.text), result.text
        assert_contains(result.text, "**Total:** 2 procedures, 1 functions")
    assert_no_diff("restored the original Calc module after reading its marker structure")

# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_module_structure", kind="read")
def test_structure_of_real_module_and_does_not_mutate():
    # CommonModule.Error is a real fixture object with one module kind: moduleType is omitted.
    r = call("get_module_structure", {
        "projectName": PROJECT,
        "fqn": "CommonModule.Error",
    })
    assert_ok(r, "structure of CommonModule.Error")
    # The report header names the module by its pair and is emitted ONLY on a
    # successful parse. A broken/no-op tool would not produce this exact line.
    assert_contains(r.text, "## Module Structure: CommonModule.Error Module\n",
                    "report header must name the parsed module by its address")
    assert_not_contains(r.text, ".bsl", "the report names no file")
    assert_not_contains(r.text, "src/", "the report names no file")
    # The totals line is part of every successful report (procCount/funcCount/lines).
    assert_contains(r.text, "**Total:**", "report must include the procedure/function totals line")
    assert_no_diff("get_module_structure is a read tool and must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_structure_of_empty_module_succeeds():
    # CommonModule.OK is an EMPTY (valid) module.
    # A valid-but-empty module must parse and report cleanly, NOT error.
    r = call("get_module_structure", {
        "projectName": PROJECT,
        "fqn": "CommonModule.OK",
        "moduleType": "Module",
    })
    assert_ok(r, "structure of the empty CommonModule.OK")
    assert_contains(r.text, "## Module Structure: CommonModule.OK Module",
                    "report header must name the empty module")
    # With no methods the tool emits this exact sentinel (appendMethodsTable is
    # skipped). Asserts the empty-module branch is actually exercised.
    assert_contains(r.text, "No methods found in this module.",
                    "empty module must report the no-methods sentinel")
    assert_no_diff("a read on an empty module must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# responseFormat contract: concise (default) is leaner than detailed
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_module_structure", kind="read")
def test_responseFormat_concise_is_leaner_than_detailed():
    # Same module, two formats. CommonModule.Calc has methods (Add, Test),
    # so both outputs carry a "### Methods" table and detailed carries the Parameters
    # column. (The Error module is a single token with NO methods, so it has no methods
    # table — wrong fixture for this contract test.)
    args = {"projectName": PROJECT, "fqn": OVERLAP_FQN}

    # Default call (no responseFormat) must behave as concise.
    concise = call("get_module_structure", args)
    assert_ok(concise, "default (concise) structure of CommonModule.Calc")
    detailed = call("get_module_structure", dict(args, responseFormat="detailed"))
    assert_ok(detailed, "detailed structure of CommonModule.Calc")

    # Essential fields concise KEEPS (and the default still emits them).
    assert_contains(concise.text, "## Module Structure: " + OVERLAP_LABEL,
                    "concise must keep the report header")
    assert_contains(concise.text, "**Total:**", "concise must keep the totals line")
    assert_contains(concise.text, "### Methods", "concise must keep the methods table")

    # detailed carries the verbose Parameters signature column; concise drops it.
    assert_contains(detailed.text, "| Parameters |",
                    "detailed must include the verbose Parameters column")
    assert_not_contains(concise.text, "| Parameters |",
                        "concise must omit the verbose Parameters column")

    # Net effect: the default (concise) output is strictly shorter (fewer tokens).
    if len(concise.text) >= len(detailed.text):
        raise AssertionError(
            "expected concise output to be leaner than detailed, but concise=%d >= detailed=%d chars"
            % (len(concise.text), len(detailed.text)))
    assert_no_diff("reading a module in either format must not change the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_module_structure", kind="read")
def test_unknown_owner_errors_clearly():
    bad = "CommonModule.DoesNotExistModule"
    r = call("get_module_structure", {
        "projectName": PROJECT,
        "fqn": bad,
    })
    e = assert_error(r, "unknown owner")
    # Names the object asked for and the tool that lists the real ones.
    assert_error_quality(e, names=[bad], suggests=["get_metadata_objects"])
    assert_no_diff("a failed read must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_several_kinds_without_module_type_are_refused():
    r = call("get_module_structure", {"projectName": PROJECT, "fqn": "Configuration"})
    e = assert_error(r, "Configuration without moduleType")
    assert_error_quality(e, names=["Configuration", "ManagedApplicationModule", "SessionModule"],
                         suggests=["Pass moduleType"])
    assert_no_diff("a rejected call must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_foreign_kind_is_refused():
    r = call("get_module_structure", {"projectName": PROJECT, "fqn": "CommonModule.Error",
                                      "moduleType": "ManagerModule"})
    e = assert_error(r, "a kind a common module does not have")
    assert_error_quality(e, names=["'CommonModule.Error' has no ManagerModule"], suggests=["its modules: Module"])
    assert_no_diff("a rejected call must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_russian_type_and_kind_tokens_report_canonical_english():
    """Russian type and kind tokens address the same module; the heading is canonical English."""
    r = call("get_module_structure", {"projectName": PROJECT,
                                      "fqn": "ОбщийМодуль.Вычисление", "moduleType": "Модуль"})
    assert_ok(r, "structure by Russian tokens")
    assert_contains(r.text, "## Module Structure: CommonModule.Вычисление Module\n",
                    "Russian tokens are reported in canonical English")
    assert_contains(r.text, "Маркер", "the real Russian module's method is reported")
    config = call("get_module_structure", {"projectName": PROJECT, "fqn": "Конфигурация",
                                           "moduleType": "МодульУправляемогоПриложения"})
    assert_ok(config, "the managed application module by Russian tokens")
    assert_contains(config.text, "## Module Structure: Configuration ManagedApplicationModule",
                    "the configuration module is reported by its canonical pair")
    assert_no_diff("a read must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_retired_module_path_is_refused():
    r = call("get_module_structure", {"projectName": PROJECT, "modulePath": OVERLAP_PATH})
    e = assert_error(r, "the retired modulePath")
    assert_error_quality(e, names=["modulePath"], suggests=["fqn", "moduleType"])
    assert_not_contains(r.text or "", "### Methods", "a refused call returns no structure")
    assert_no_diff("a rejected call must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_nonexistent_project_errors_clearly():
    bad_project = "NoSuchProjectXYZ"
    r = call("get_module_structure", {
        "projectName": bad_project,
        "fqn": "CommonModule.Error",
    })
    e = assert_error(r, "non-existent project")
    # Real message: "Project not found: NoSuchProjectXYZ. Use list_projects to
    # see available projects." (GetModuleStructureTool.getStructureInternal goes
    # through the shared ProjectContext.notFoundMessage). It names the bad project
    # AND points at the sibling discovery tool (list_projects) as the next step.
    assert_error_quality(e, names=[bad_project], suggests=["list_projects"])
    assert_no_diff("a failed read must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_missing_fqn_errors_clearly():
    r = call("get_module_structure", {
        "projectName": PROJECT,
        # fqn omitted — required parameter.
    })
    e = assert_error(r, "missing required fqn")
    # Names the missing param and gives owner examples.
    assert_error_quality(e,
        names=["fqn is required"],
        suggests=["get_metadata_objects"])
    assert_no_diff("a rejected call must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_missing_project_name_errors_clearly():
    r = call("get_module_structure", {
        # projectName omitted — required parameter.
        "fqn": "CommonModule.Error",
    })
    e = assert_error(r, "missing required projectName")
    # Real message: "projectName is required" (JsonUtils.requireArgument). It
    # names the missing param but gives no next step / sibling tool.
    # AUDIT: "projectName is required" is not actionable — it should suggest
    # list_projects to discover a valid project name. suggests=[] kept empty
    # deliberately rather than weakening the assertion.
    assert_error_quality(e, names=["projectName"], suggests=[])
    assert_no_diff("a rejected call must not change the project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_object_names_in_another_case_resolve_the_real_ast():
    for fqn, kind, heading, method in (("CommonModule.cALC", "module", "CommonModule.Calc Module", "Add"),
                                       ("CommonModule.ВЫЧИСЛЕНИЕ", "MODULE", "CommonModule.Вычисление Module",
                                        "Маркер")):
        result = call("get_module_structure", {"projectName": PROJECT, "fqn": fqn, "moduleType": kind})
        assert_ok(result, "structure with a differently-cased object Name and kind")
        assert_contains(result.text, "## Module Structure: " + heading, "the heading carries the canonical pair")
        assert_contains(result.text, "### Methods", "the real module's methods table must be returned")
        assert_contains(result.text, method, "the real module's method must be in the AST report")
    assert_no_diff("case-insensitive structure lookup must leave the fixture unchanged")


@e2e_test(tool="get_module_structure", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_get_module_structure
    contract_get_module_structure(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")
