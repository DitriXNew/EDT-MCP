"""
e2e tests for the search_in_code scope (kind: read): objects, objectFqns and moduleTypes.

`objects` is a loose case-insensitive substring of the hit's `fqn.moduleType`; `objectFqns` is an
exact, model-resolved owner FQN (English or Russian type token); `moduleTypes` keeps only modules
of the listed kinds. The two object filters are mutually exclusive. When the scope selects no
module at all, the result says so instead of a bare zero, naming a module the way hits are named.

Fixture truth (TestConfiguration/src, verified on disk):
  - CommonModule.Вычисление Module   -> "Функция Маркер() Экспорт" (the only "Маркер" line).
  - CommonModule.Error Module        -> the single literal word "Error" (the only case-sensitive
    "Error" in the fixture's .bsl files).
  - Configuration ManagedApplicationModule -> the only two "EndProcedure" lines.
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


def _search(query, **more):
    args = {"projectName": PROJECT, "query": query}
    args.update(more)
    r = call("search_in_code", args)
    assert_ok(r, "search_in_code query=%r scope=%r" % (query, more))
    return r


@e2e_test(tool="search_in_code", kind="read")
def test_objects_substring_selects_the_module_in_both_languages():
    """A loose Cyrillic substring selects CommonModule.Вычисление, case-insensitively."""
    r = _search("Маркер", objects=["вычисление"])
    assert_contains(r.text, "**Total:** 1 matching lines in 1 files", "the module's one line is found")
    assert_contains(r.text, "### CommonModule.Вычисление Module", "the hit is named by its address")
    assert_not_contains(r.text, "No matches found.", "a real hit must not render the sentinel")
    r = _search("Error", objects=["commonmodule.error"], caseSensitive=True, outputMode="files")
    assert_contains(r.text, "| CommonModule.Error | Module | 1 |", "the English substring selects the module")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_object_fqns_are_exact_and_bilingual():
    """An exact FQN with an English or a Russian type token selects the same module; a prefix
    that is not a whole FQN selects nothing and is refused by name."""
    for fqn in ("CommonModule.Вычисление", "ОбщийМодуль.Вычисление"):
        r = _search("Маркер", objectFqns=[fqn], outputMode="count")
        assert_contains(r.text, "**Total matching lines:** 1 in **1** files", "exact FQN %s" % fqn)
    r = call("search_in_code", {"projectName": PROJECT, "query": "Маркер",
                                "objectFqns": ["CommonModule.Вычисл"], "outputMode": "count"})
    err = assert_error(r, "a prefix is not an exact FQN: nothing can be scanned")
    assert_error_quality(err, names=["CommonModule.Вычисл"], suggests=["objects", "get_metadata_objects"],
                         ctx="the unknown FQN is named with the loose filter as the way out")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_module_types_keep_only_the_listed_kinds():
    """moduleTypes accepts English and Russian kind tokens and keeps only those modules."""
    for kind in ("ManagedApplicationModule", "МодульУправляемогоПриложения"):
        r = _search("EndProcedure", moduleTypes=[kind], outputMode="count")
        assert_contains(r.text, "**Total matching lines:** 2 in **1** files", "kind %s" % kind)
    r = _search("EndProcedure", moduleTypes=["ManagerModule"], outputMode="count")
    assert_contains(r.text, "**Total matching lines:** 0 in **0** files", "another kind excludes the module")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_scope_that_selects_no_module_says_so():
    """A scope that rejects every module says that nothing was searched and shows how modules
    are named, instead of a bare zero that reads as 'the text is absent'."""
    r = _search("Error", objects=["NoSuchModule1374"])
    assert_contains(r.text, "**Total:** 0 matching lines in 0 files", "nothing can match")
    assert_contains(r.text, "selected none of the", "the result must say the scope selected no module")
    assert_contains(r.text, "so nothing was searched (files are named like `",
                    "the warning must show the naming the scope is matched against")
    assert_not_contains(r.text, ".bsl", "no file path is printed")
    assert_contains(r.text, "No matches found.", "the sentinel stays")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_scope_input_errors_are_actionable():
    """objects with objectFqns, and an unknown kind, are refused before any scan."""
    r = call("search_in_code", {"projectName": PROJECT, "query": "Error",
                                "objects": ["Error"], "objectFqns": ["CommonModule.Error"]})
    e = assert_error(r, "objects together with objectFqns")
    assert_error_quality(e, names=["objects", "objectFqns"], suggests=["Use either"])
    r = call("search_in_code", {"projectName": PROJECT, "query": "Error", "moduleTypes": ["NoSuchKind1374"]})
    e = assert_error(r, "unknown moduleTypes value")
    assert_error_quality(e, names=["NoSuchKind1374"], suggests=["ManagerModule"])
    assert_no_diff("an invalid call must not touch the project on disk")
