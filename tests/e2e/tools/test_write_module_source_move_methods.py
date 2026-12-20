"""
e2e tests for moving methods between modules with write_module_source (#978).

A move is two calls and the method text never travels through the agent. Modules are named by
address (fqn + moduleType; moduleType omitted for a single-kind owner):
  1. copy  - fqn = target, fromFqn = source, methodNames = the methods;
             the response carries fromFqn, fromModuleType and fromContentHash, the source's token
             for the text copied;
  2. delete - fqn = source, mode=deleteMethods, the same methodNames,
             expectedHash = fromContentHash, so it deletes exactly what was copied.

Fixture modules (the orchestrator resets the fixture before every test; the path constants are for
the disk checks and carry the call's fqn + moduleType, stated by module_file()):
  CommonModules/Calc       - Add(A, B) and Test(), where Test calls Add unqualified;
  CommonModules/DrySignal  - the same two methods;
  CommonModules/Вычисление - Маркер();
  CommonModules/OK         - empty.
"""

import os
import re

from harness import (
    module_address,
    module_file,
    call, assert_ok, assert_error, assert_error_quality, assert_contains, assert_not_contains,
    read_disk, tree_snapshot, assert_tree_unchanged, wait_for_project_ready,
    e2e_test, E2EAssertion, PROJECT, PROJECT_DIR, REPO_ROOT, TESTS_PROJECT, TESTS_PROJECT_REL,
)

CALC = module_file("CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module")
DRY = module_file("CommonModules/DrySignal/Module.bsl", "CommonModule.DrySignal", "Module")
RUSSIAN = module_file("CommonModules/\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435/Module.bsl", "CommonModule.\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435", "Module")
MARKER = "\u041c\u0430\u0440\u043a\u0435\u0440"
OK = module_file("CommonModules/OK/Module.bsl", "CommonModule.OK", "Module")

_HASH_RE = r'%s:\s*"?([0-9a-f]{16})"?'


def _field(result, key, ctx):
    assert_ok(result, ctx)
    m = re.search(_HASH_RE % key, result.text or "")
    if not m:
        raise E2EAssertion("%s: the response carries no %s:\n%s" % (ctx, key, (result.text or "")[:600]))
    return m.group(1)


def _read_hash(module, ctx):
    return _field(call("read_module_source", {"projectName": PROJECT, **module_address(module)}), "contentHash", ctx)


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_move_copies_into_a_new_module_and_deletes_with_the_source_token():
    name = "E2E978Target"
    target = module_file("CommonModules/%s/Module.bsl" % name, "CommonModule." + name, "Module")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + name}),
              "seed the target common module")
    wait_for_project_ready()
    calc_before = read_disk("src/" + CALC)
    calc_hash = _read_hash(CALC, "read the source")
    # A common module created by create_metadata may or may not have its Module.bsl yet: replace creates it,
    # append adds to an existing one - the copy supports both.
    mode = "append" if os.path.exists(os.path.join(PROJECT_DIR, "src", *target.split("/"))) else "replace"
    copied = call("write_module_source", {
        "projectName": PROJECT, **module_address(target), "mode": mode,
        **module_address(CALC, copy_source=True), "methodNames": ["Add"],
    })
    from_hash = _field(copied, "fromContentHash", "the copy answers fromContentHash")
    if from_hash != calc_hash:
        raise E2EAssertion("fromContentHash %s is not the source's read_module_source token %s" % (from_hash, calc_hash))
    assert_contains(copied.text, "copiedMethods", "the copy names the methods")
    assert_contains(copied.text, "fqn: CommonModule.%s\nmoduleType: Module\n" % name, "the target by address")
    assert_contains(copied.text, "fromFqn: CommonModule.Calc\nfromModuleType: Module\n", "the source by address")
    assert_not_contains(copied.text, "fromProjectName", "a same-project copy names no source project")
    assert_contains(copied.text, "To finish a move, call mode=deleteMethods with fqn=CommonModule.Calc "
                    "moduleType=Module with the same methodNames and expectedHash=" + from_hash + ".",
                    "the move hint addresses the source module")
    for retired in ("modulePath", "fromModulePath", ".bsl", "src/"):
        assert_not_contains(copied.text, retired, "the copy answer names no file")
    disk = read_disk("src/" + target)
    assert_contains(disk, "Add(A, B)", "the method is in the target on disk")
    assert_not_contains(disk, "Test()", "only the named method is copied")
    if read_disk("src/" + CALC) != calc_before:
        raise E2EAssertion("the copy changed its source module")
    if _field(copied, "contentHash", "the copy answers the target's contentHash") != _read_hash(target, "read target"):
        raise E2EAssertion("the copy's contentHash is not the target's read_module_source token")

    deleted = call("write_module_source", {
        "projectName": PROJECT, **module_address(CALC), "mode": "deleteMethods",
        "methodNames": ["Add"], "expectedHash": from_hash,
    })
    assert_ok(deleted, "delete with expectedHash=fromContentHash")
    assert_contains(deleted.text, "deletedMethods", "the deletion names the methods")
    assert_contains(deleted.text, "still called", "Test still calls Add: the deletion warns")
    calc_after = read_disk("src/" + CALC)
    assert_not_contains(calc_after, "Add(A, B)", "the method is gone from the source")
    assert_contains(calc_after, "Test()", "the other method stays")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_repeated_copy_is_refused_and_changes_nothing():
    first = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), **module_address(DRY, copy_source=True), "methodNames": ["Add"],
    })
    assert_ok(first, "the first copy (append is the default)")
    assert_contains(read_disk("src/" + OK), "Add(A, B)", "the copy is on disk")
    before = tree_snapshot()
    again = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), **module_address(DRY, copy_source=True), "methodNames": ["Add"],
    })
    err = assert_error(again, "the same copy again")
    assert_error_quality(err, names=["Add"], suggests=["deleteMethods"], ctx="a repeated copy names the method")
    assert_tree_unchanged(before, "a refused copy must not touch the project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_russian_method_is_copied_by_its_russian_name():
    copied = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), **module_address(RUSSIAN, copy_source=True), "methodNames": [MARKER.lower()],
    })
    assert_ok(copied, "copy by the Russian name, other letter case")
    assert_contains(copied.text, MARKER, "copiedMethods names the method as declared")
    assert_contains(read_disk("src/" + OK), MARKER + "()", "the Russian method is in the target")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_copy_with_a_missing_name_writes_nothing():
    before = tree_snapshot()
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), **module_address(CALC, copy_source=True), "methodNames": ["Add", "E2E978Nope"],
    })
    err = assert_error(r, "one of the names does not exist")
    assert_error_quality(err, names=["E2E978Nope"], ctx="the missing name is named")
    assert_contains(err, "Nothing was written", "all or nothing")
    assert_tree_unchanged(before, "the refused copy must not write the found method either")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_method_inside_an_if_block_is_not_copied():
    seed = "Procedure Outside() Export\nEndProcedure\n\n#If Server Then\nProcedure E2E978Inside() Export\nEndProcedure\n#EndIf\n"
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), "mode": "replace", "overwrite": True, "source": seed,
    }), "seed a module with a method inside #If")
    before = tree_snapshot()
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(DRY), **module_address(OK, copy_source=True), "methodNames": ["E2E978Inside"],
    })
    err = assert_error(r, "copy of a method inside #If")
    assert_error_quality(err, names=["E2E978Inside", "#If"], ctx="the condition would be dropped")
    assert_tree_unchanged(before, "the refused copy must not touch the project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_the_deletion_is_refused_once_the_source_changed_after_the_copy():
    copied = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), **module_address(DRY, copy_source=True), "methodNames": ["Add"],
    })
    token = _field(copied, "fromContentHash", "the copy")
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(DRY), "mode": "append", "source": "// e2e_978_later\n",
    }), "the source changes after the copy")
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(DRY), "mode": "deleteMethods",
        "methodNames": ["Add"], "expectedHash": token,
    })
    err = assert_error(r, "delete with the copy's stale token")
    assert_error_quality(err, names=["expectedHash"], ctx="the stale token is named")
    assert_contains(read_disk("src/" + DRY), "Add(A, B)", "the refused deletion left the method in place")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_deleting_every_method_leaves_an_empty_module():
    seeded = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), "mode": "replace", "overwrite": True,
        "source": "Procedure E2E978Only() Export\nEndProcedure\n",
    })
    token = _field(seeded, "contentHash", "seed one method")
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), "mode": "deleteMethods",
        "methodNames": ["E2E978Only"], "expectedHash": token,
    })
    assert_ok(r, "delete the only method")
    assert_contains(r.text, "linesAfter: 0", "the response says the module has no lines")
    disk = read_disk("src/" + OK).lstrip("\ufeff")
    if disk != "":
        raise E2EAssertion("the module must be empty after deleting every method, got %r" % disk[:80])
    if _field(r, "contentHash", "the deletion") != _read_hash(OK, "read the empty module"):
        raise E2EAssertion("the deletion's contentHash is not the read tool's for the empty module")


# ---- #1400: fromProjectName copies from a module of another open project ----

# A plain (not adopted) module of the extension fixture TESTS_PROJECT, and the adopted Calc there, whose
# tests_Test intercepts the base Calc.Test with &ChangeAndValidate.
EXT_HELPER = module_file("CommonModules/tests_MathHelper/Module.bsl", "CommonModule.tests_MathHelper", "Module")


def _read_ext_disk(module):
    with open(os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), "src", *module.split("/")), encoding="utf-8") as f:
        return f.read()


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_copy_reads_the_methods_from_the_base_configuration_into_an_extension():
    calc_before = read_disk("src/" + CALC)
    calc_hash = _read_hash(CALC, "read the base source")
    copied = call("write_module_source", {
        "projectName": TESTS_PROJECT, **module_address(EXT_HELPER),
        "fromProjectName": PROJECT, **module_address(CALC, copy_source=True), "methodNames": ["Add"],
    })
    from_hash = _field(copied, "fromContentHash", "the cross-project copy answers fromContentHash")
    if from_hash != calc_hash:
        raise E2EAssertion("fromContentHash %s is not the base source's token %s" % (from_hash, calc_hash))
    assert_contains(copied.text, "fromProjectName: " + PROJECT, "the answer names the source project")
    assert_contains(copied.text, "To finish a move, call mode=deleteMethods with fqn=CommonModule.Calc "
                    "moduleType=Module and projectName=" + PROJECT + " with the same methodNames and expectedHash="
                    + from_hash + ".", "finishing the move names the source module and project")
    disk = _read_ext_disk(EXT_HELPER)
    assert_contains(disk, "Add(A, B)", "the base method is in the extension module on disk")
    assert_contains(disk, "Subtract(", "the extension module keeps its own method")
    if read_disk("src/" + CALC) != calc_before:
        raise E2EAssertion("the copy changed its source module in the other project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_copy_of_an_interception_outside_the_same_module_of_another_extension_is_refused():
    # The adopted Calc's tests_Test carries &ChangeAndValidate("Test"): it names a method of the extended
    # module, so it is copied only into the same module of ANOTHER extension. The fixture has one extension,
    # so the accepted copy is pinned by WriteModuleSourceMoveMethodsTest; here both refusals are: another
    # module, and the same module of a project that is no extension.
    before = tree_snapshot()
    for module, ctx, cause in ((OK, "another module", "is another module than"),
                               (CALC, "the same module of the base configuration",
                                "project '%s' is not a configuration extension" % PROJECT)):
        r = call("write_module_source", {
            "projectName": PROJECT, **module_address(module),
            "fromProjectName": TESTS_PROJECT, **module_address(CALC, copy_source=True), "methodNames": ["tests_Test"],
        })
        err = assert_error(r, "copy of an interception method into " + ctx)
        assert_error_quality(err, names=["tests_Test", "ChangeAndValidate"], ctx="the annotation is named")
        assert_contains(err, "copied only into the same module of another extension", "where it can go")
        assert_contains(err, cause, "why not here")
        assert_contains(err, "Nothing was written", "all or nothing")
    assert_tree_unchanged(before, "the refused copies must not touch the base project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_copy_from_a_missing_project_is_refused_and_writes_nothing():
    before = tree_snapshot()
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK),
        "fromProjectName": "E2E1400NoSuchProject", **module_address(CALC, copy_source=True), "methodNames": ["Add"],
    })
    err = assert_error(r, "fromProjectName names no project")
    assert_error_quality(err, names=["E2E1400NoSuchProject"], suggests=["list_projects"],
                         ctx="the missing project is named")
    assert_tree_unchanged(before, "the refused copy must not touch the project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_source_path_in_place_of_the_source_address_is_refused():
    """The retired fromModulePath - even one escaping the source project - and a path spelled as
    fromFqn are refused; nothing is written."""
    before = tree_snapshot()
    escaping = "../../%s/src/%s" % (PROJECT, CALC)
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK),
        "fromProjectName": TESTS_PROJECT, "fromModulePath": escaping, "methodNames": ["Add"],
    })
    err = assert_error(r, "the retired fromModulePath")
    assert_error_quality(err, names=["fromModulePath"], suggests=["fromFqn"], ctx="the retired argument is refused")
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK),
        "fromProjectName": TESTS_PROJECT, "fromFqn": escaping, "methodNames": ["Add"],
    })
    err = assert_error(r, "a path spelled as fromFqn")
    assert_error_quality(err, suggests=["CommonModule"], ctx="a path is no address")
    assert_tree_unchanged(before, "the refused copies must not touch the project")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_copy_source_address_refusals_name_the_source_kinds():
    """fromFqn resolves like fqn: an unknown source object, a multi-kind source without
    fromModuleType and a foreign kind are refused before anything is written."""
    before = tree_snapshot()
    for source, names in (({"fromFqn": "CommonModule.E2ENoSuchSource"}, ["CommonModule.E2ENoSuchSource"]),
                          ({"fromFqn": "Configuration"}, ["Configuration", "ManagedApplicationModule"]),
                          ({"fromFqn": "CommonModule.Calc", "fromModuleType": "ObjectModule"},
                           ["CommonModule.Calc", "ObjectModule"])):
        r = call("write_module_source", {"projectName": PROJECT, **module_address(OK), **source,
                                         "methodNames": ["Add"]})
        err = assert_error(r, "a bad copy source %r" % (source,))
        assert_error_quality(err, names=names, ctx="the bad source is named")
    assert_tree_unchanged(before, "the refused copies must not touch the project")
    copied = call("write_module_source", {"projectName": PROJECT, **module_address(OK),
                                          "fromFqn": "ОбщийМодуль.DrySignal", "fromModuleType": "Модуль",
                                          "methodNames": ["Add"]})
    assert_ok(copied, "a copy source addressed by Russian type and kind tokens")
    assert_contains(copied.text, "fromFqn: CommonModule.DrySignal\nfromModuleType: Module\n",
                    "the source is answered in canonical English")
    assert_contains(read_disk("src/" + OK), "Add(A, B)", "the method is copied")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_from_project_name_without_from_fqn_is_refused():
    before = tree_snapshot()
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK), "mode": "append", "source": "// e2e 1400\n",
        "fromProjectName": TESTS_PROJECT,
    })
    err = assert_error(r, "fromProjectName without fromFqn")
    assert_error_quality(err, names=["fromProjectName", "fromFqn"], ctx="the pairing is named")
    assert_tree_unchanged(before, "the refused call must not append its source")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_an_empty_from_project_name_is_refused_not_read_as_the_same_project():
    before = tree_snapshot()
    r = call("write_module_source", {
        "projectName": PROJECT, **module_address(OK),
        "fromProjectName": "", **module_address(CALC, copy_source=True), "methodNames": ["Add"],
    })
    err = assert_error(r, "an empty fromProjectName")
    assert_error_quality(err, names=["fromProjectName"], ctx="the empty parameter is named")
    assert_tree_unchanged(before, "the refused copy must not touch the project")
