"""
e2e tests for search_in_code (kind: read).

Read tool: literal/regex full-text search across all .bsl modules of a project.
getResponseType() == MARKDOWN, so the payload is in r.text (NOT r.structured).
It asks EDT's text index which modules can hold the text (fullScan=true: takes every module),
matches their lines against a compiled Pattern, and renders markdown. outputMode selects the shape:
  - "full"  (default): "## Search Results for \"<q>\"" + "**Total:** N matching lines in M files"
            + per-file "### <fqn> <moduleType>" sections with "**Line K [<method>]:**" + ```bsl``` context blocks.
  - "count":           "## Search Count for \"<q>\"" + "**Total matching lines:** N in **M** files".
  - "files":           "## Search Files for \"<q>\"" + a "| fqn | moduleType | Matching lines | Methods |" table.
  - "lines":           "## Search Lines for \"<q>\"" + the "**Total:**" line of full mode + ONE
            ```text``` fence of "<fqn> <moduleType>:<line> [<method>]: <matched line verbatim>" rows (no per-file
            headings, no context: contextLines is ignored; limit caps the rows as in full).
<method> is "Function X", "Procedure X" or "module body"; it is left out where the text does not delimit it.
A query with no hits renders the literal sentinel "No matches found.".

Read-only scenarios end with assert_no_diff(). Metadata-seeded scenarios compare a
post-setup tree_snapshot(): search must never mutate files, including untracked seeds.
The orchestrator restores disk and model after every write-metadata scenario.

Fixture truth used (TestConfiguration/src, English Names — verified on disk):
  - CommonModules/Error/Module.bsl  -> a single line, the literal word "Error".
  - CommonModules/OK/Module.bsl     -> EMPTY (no lines, no matches ever).
  - Configuration/ManagedApplicationModule.bsl -> real BSL with the literal comment
    "// TEST DEBUG", procedures BeforeStart/OnStart, EndProcedure, and the string
    "Debug e2e OK". This file lives under Configuration/, which has NO metadataType
    folder, so the commonModules / catalogs metadata filters EXCLUDE it.
  Other .bsl files exist (CommonModules/Calc, plus the rename-cascade modules
  CascadeEn / CascadeUser / Вычисление) but they use Russian keywords and custom
  identifiers, so they contribute ZERO matches to the English-token / literal counts
  asserted below. The totals therefore stay exactly knowable and remain discriminating
  signals (a broken search can't fake them).

Real execute() error paths targeted by the negative matrix (SearchInCodeTool.java):
  - missing projectName / query -> JsonUtils.requireArguments -> "<name> is required".
  - non-existent project         -> "Project not found: <name>".
  - invalid outputMode enum      -> "outputMode must be 'full', 'lines', 'count', or 'files'".
  - unknown metadataType         -> "Unknown metadataType '<t>'. Supported: ...".
  - isRegex=true without fullScan -> "isRegex=true requires fullScan=true: ...".
  - invalid regex + isRegex=true -> "Invalid regex pattern '<q>': <detail>".
"""

import os
import re
import tempfile
import threading
import time
import uuid

from pathlib import Path

from harness import (
    clean_call,
    follow_pending,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    EXT_OBJECTS_PROJECT,
    PROJECT,
    PROJECT_DIR,
    SUPPORTED_PROJECT,
    TESTS_PROJECT,
    read_disk,
    tree_snapshot,
    assert_tree_unchanged,
    poll_disk_path_gone,
    wait_for_project_ready,
    CALL_TIMEOUT,
    E2ECallTimeout,
    close_raw_session,
    open_raw_session,
    quietly,
    raw_request,
    raw_tool_call,
    rpc_message,
    wait_until,
)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="search_in_code", kind="read")
def test_full_mode_finds_literal_token_in_real_file():
    """Default (full) mode: the literal "// TEST DEBUG" comment exists on exactly one
    line of Configuration/ManagedApplicationModule.bsl and NOWHERE else in the fixture.
    A working search must render that file's section, the exact line number block, and
    the surrounding context. A no-op/broken search would render "No matches found."."""
    r = call("search_in_code", {"projectName": PROJECT, "query": "// TEST DEBUG"})
    assert_ok(r, "search literal '// TEST DEBUG'")

    # Header echoes the query -> proves the query reached the formatter.
    assert_contains(r.text, 'Search Results for "// TEST DEBUG"',
                    "full-mode header must echo the query")
    # The match lives in this module -> its "### <fqn> <moduleType>" section must be present.
    assert_contains(r.text, "### Configuration ManagedApplicationModule",
                    "the module actually containing the token must be named by its address")
    assert_not_contains(r.text, ".bsl", "no file path is printed")
    # The context block carries the matched source line verbatim (numbered, in a code
    # fence). A no-op tool that returns an empty result cannot produce this.
    assert_contains(r.text, "// TEST DEBUG",
                    "the matched source line must appear in the context block")
    # The comment stands directly above OnStart, so it belongs to that method.
    assert_contains(r.text, "**Line 5 [Procedure OnStart]:**", "the match heading names the enclosing method")
    # The fixture's only other files (Error, empty OK) do NOT contain this comment;
    # exactly one match in one file is the precise, broken-proof signal.
    assert_contains(r.text, "**Total:** 1 matching lines in 1 files",
                    "the literal occurs exactly once in exactly one fixture file")
    # Sentinel must be ABSENT on a real hit (guards against an always-empty result).
    assert_not_contains(r.text, "No matches found.",
                        "a real hit must not render the no-match sentinel")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_count_mode_reports_exact_totals_for_known_token():
    """count mode is a distinct branch (no context, no per-file sections). The literal
    "EndProcedure" appears once each in BeforeStart and OnStart of the managed-app
    module -> exactly 2 matches in 1 file across the whole fixture (Error/OK don't
    contain it). Asserting the exact totals proves the count branch actually counted."""
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "EndProcedure", "outputMode": "count"})
    assert_ok(r, "count mode for 'EndProcedure'")

    # count-specific header distinguishes this branch from 'full'/'files'.
    assert_contains(r.text, 'Search Count for "EndProcedure"',
                    "count mode must use the count header")
    # Exact totals: 2 occurrences (two EndProcedure lines), all in 1 file.
    assert_contains(r.text, "**Total matching lines:** 2 in **1** files",
                    "count must report the exact fixture totals for EndProcedure")
    # count mode must NOT emit per-line context blocks (that's the 'full' branch).
    assert_not_contains(r.text, "```bsl",
                        "count mode must not render context code fences")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_files_mode_lists_matching_file_with_count():
    """files mode renders a "| fqn | moduleType | Matching lines |" table, one row per matching file with
    its per-file count. The literal word "Error" matches the single line of
    CommonModules/Error/Module.bsl (and nowhere else) -> exactly that file, count 1."""
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "Error", "outputMode": "files",
              "caseSensitive": True})
    assert_ok(r, "files mode for 'Error'")

    assert_contains(r.text, 'Search Files for "Error"',
                    "files mode must use the files header")
    # The table row must name the file that contains the token, with its count.
    assert_contains(r.text, "| fqn | moduleType | Matching lines | Methods |",
                    "the address pair, count and methods columns")
    assert_contains(r.text, "| CommonModule.Error | Module | 1 | module body |",
                    "files mode must list the module that contains the token, outside any method")
    # The OK module is empty -> it can never appear as a matching file.
    assert_not_contains(r.text, "CommonModule.OK",
                        "the empty OK module must never be reported as a match")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_files_mode_limit_and_alias_fetch_the_complete_tail():
    args = {"projectName": PROJECT, "query": r"A \+ B|// TEST DEBUG",
            "isRegex": True, "fullScan": True, "outputMode": "files"}
    first = call("search_in_code", {**args, "limit": 1})
    alias = call("search_in_code", {**args, "maxResults": 1})
    tail = call("search_in_code", {**args, "limit": 2, "maxResults": 1, "offset": 1})
    for page in (first, alias, tail):
        assert_ok(page, "files mode page")
        assert_contains(page.text, "**Total matching lines:** 3 in **3** files",
                        "all pages keep the scan totals")
    assert first.text == alias.text, "maxResults remains an alias for limit"
    assert_contains(first.text, "next page: offset=1", "the first page offers an exact offset")
    assert_contains(first.text, "| CommonModule.Calc | Module | 1 | Add |", "first module and its Russian method")
    assert_not_contains(first.text, "CommonModule.DrySignal", "limit=1")
    assert_not_contains(first.text, "| Configuration |", "limit=1")
    assert_not_contains(tail.text, "CommonModule.Calc", "the previous module was skipped")
    assert_contains(tail.text, "| CommonModule.DrySignal | Module | 1 |", "second module")
    assert_contains(tail.text, "| Configuration | ManagedApplicationModule | 1 | OnStart |", "last module")
    assert_not_contains(tail.text, "next page", "the final page has no continuation")
    assert_no_diff("paging must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_metadatatype_filter_scopes_search_to_folder():
    """metadataType=commonModules restricts the walk to CommonModules/*. The literal
    "// TEST DEBUG" lives ONLY in Configuration/ManagedApplicationModule.bsl, which is
    OUTSIDE CommonModules -> the filter must exclude it, yielding the no-match sentinel.
    A broken/ignored filter would still find the comment and report a hit."""
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "// TEST DEBUG",
              "metadataType": "commonModules"})
    assert_ok(r, "metadataType=commonModules excludes Configuration module")

    # The token exists in the project but NOT under CommonModules -> filtered out.
    assert_contains(r.text, "No matches found.",
                    "the commonModules filter must exclude the Configuration module")
    # The Configuration file's section must NOT leak through the filter.
    assert_not_contains(r.text, "### Configuration ManagedApplicationModule",
                        "a respected metadata filter must not report out-of-scope files")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_case_sensitive_flag_changes_results():
    """caseSensitive is a real branch. The fixture contains "Procedure"/"EndProcedure"
    (capital P) but never the all-lowercase token "endprocedure". With the default
    case-insensitive search that lowercase query matches; with caseSensitive=true it
    must NOT. The two calls must disagree -> proves the flag is honoured, not dropped."""
    insensitive = call("search_in_code",
                       {"projectName": PROJECT, "query": "endprocedure",
                        "outputMode": "count"})
    assert_ok(insensitive, "case-insensitive 'endprocedure'")
    # Default (insensitive) folds case -> the capitalised EndProcedure lines match.
    assert_contains(insensitive.text, "**Total matching lines:** 2 in **1** files",
                    "case-insensitive 'endprocedure' must match the EndProcedure lines")

    sensitive = call("search_in_code",
                     {"projectName": PROJECT, "query": "endprocedure",
                      "outputMode": "count", "caseSensitive": True})
    assert_ok(sensitive, "case-sensitive 'endprocedure'")
    # With case sensitivity on, the all-lowercase query has zero matches.
    assert_contains(sensitive.text, "**Total matching lines:** 0 in **0** files",
                    "case-sensitive 'endprocedure' must NOT match capitalised tokens")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_regex_mode_matches_pattern():
    """isRegex=true compiles the query as a regex instead of a literal. The pattern
    "End\\w+" matches the "EndProcedure" tokens (2 occurrences). The SAME pattern run
    as a LITERAL (isRegex omitted) would search for the four characters 'End\\w+',
    which never appear -> the two runs must disagree, proving regex mode is active."""
    as_regex = call("search_in_code",
                    {"projectName": PROJECT, "query": r"End\w+",
                     "isRegex": True, "fullScan": True, "outputMode": "count"})
    assert_ok(as_regex, "regex 'End\\w+'")
    # Regex matches both EndProcedure lines.
    assert_contains(as_regex.text, "**Total matching lines:** 2 in **1** files",
                    "regex 'End\\w+' must match the EndProcedure tokens")

    as_literal = call("search_in_code",
                      {"projectName": PROJECT, "query": r"End\w+",
                       "outputMode": "count"})
    assert_ok(as_literal, "literal 'End\\w+'")
    # As a literal the backslash-w sequence is absent from the fixture -> zero matches.
    assert_contains(as_literal.text, "**Total matching lines:** 0 in **0** files",
                    "literal 'End\\w+' must NOT match (the literal chars are absent)")
    assert_no_diff("a read tool must not touch the project on disk")


MANAGED_APP = "Configuration ManagedApplicationModule"


def _lines_block(text):
    """The rows of the single ```text fence of a lines-mode answer."""
    start = text.index("```text\n") + len("```text\n")
    end = text.index("\n```", start)
    return text[start:end].split("\n")


@e2e_test(tool="search_in_code", kind="read")
def test_lines_mode_prints_address_line_text_without_file_headings():
    """lines mode renders ONE fence of "<fqn> <moduleType>:<line> [<method>]: <matched line verbatim>" rows.
    The literal "A + B" is on line 2 of the CommonModule.Calc module, written with a leading
    TAB ("\\tВозврат A + B;"): the row must carry that tab byte-for-byte. No "### " file
    heading and no "**Line" block may appear - those are the full-mode shape."""
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "A + B", "outputMode": "lines"})
    assert_ok(r, "lines mode for 'A + B'")

    assert_contains(r.text, 'Search Lines for "A + B"', "lines mode must use the lines header")
    rows = _lines_block(r.text)
    assert "CommonModule.Calc Module:2 [Function Add]: \tВозврат A + B;" in rows, \
        "the Calc row must be fqn moduleType:line [method]: + the verbatim source line:\n" + r.text
    assert_contains(r.text, "**Total:** %d matching lines in %d files" % (len(rows), len(rows)),
                    "every match of this one-per-file literal is a row (no limit reached)")
    assert_not_contains(r.text, "### ", "lines mode has no per-file headings")
    assert_not_contains(r.text, "**Line", "lines mode has no per-match blocks")
    assert_not_contains(r.text, "```bsl", "lines mode is one text fence, not bsl context blocks")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_lines_mode_ignores_context_lines():
    """contextLines is ignored in lines mode: "EndProcedure" is on lines 4 and 11 of the
    managed-app module, and with contextLines=5 the answer is still exactly those two rows -
    no neighbouring line (e.g. line 3's TODO comment) and the same text as contextLines=0."""
    wide = call("search_in_code",
                {"projectName": PROJECT, "query": "EndProcedure", "outputMode": "lines",
                 "contextLines": 5})
    assert_ok(wide, "lines mode with contextLines=5")
    assert _lines_block(wide.text) == [MANAGED_APP + ":4 [Procedure BeforeStart]: EndProcedure",
                                      MANAGED_APP + ":11 [Procedure OnStart]: EndProcedure"], wide.text
    assert_not_contains(wide.text, "TODO", "a context neighbour must not leak into lines mode")

    narrow = call("search_in_code",
                  {"projectName": PROJECT, "query": "EndProcedure", "outputMode": "lines",
                   "contextLines": 0})
    assert_ok(narrow, "lines mode with contextLines=0")
    assert narrow.text == wide.text, "contextLines must not change a lines-mode answer"
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_lines_mode_respects_limit_and_prints_the_showing_notice():
    """limit caps the rows as in full mode while the totals stay exact: limit=1 on the two
    EndProcedure lines prints one row and "(showing 1-1 of 2; next page: offset=1)"."""
    r = follow_pending(call("search_in_code",
                            {"projectName": PROJECT, "query": "EndProcedure", "outputMode": "lines",
                             "limit": 1}))
    assert_ok(r, "lines mode capped at 1")
    assert_contains(r.text, "**Total:** 2 matching lines in 1 files (showing 1-1 of 2; next page: offset=1)",
                    "the truncation notice names the exact total")
    assert _lines_block(r.text) == [MANAGED_APP + ":4 [Procedure BeforeStart]: EndProcedure"], r.text
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_oversized_context_keeps_the_match_and_the_correct_continuation():
    name = "E2EWideSearch"
    fqn = "CommonModule." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed wide module")
    source = "// HugeNeedle " + "x" * 110000 + "\n// PageNeedle first\n// gap\n// PageNeedle second\n"
    write = call("write_module_source", {"projectName": PROJECT, "fqn": fqn, "moduleType": "Module",
                                         "mode": "create", "source": source})
    assert_ok(follow_pending(write, "write wide context", writes=True), "seed wide context")
    assert_contains(read_disk(f"src/CommonModules/{name}/Module.bsl"), source.rstrip(), "wide block on disk")
    assert wait_for_project_ready(), "index the wide module"
    args = {"projectName": PROJECT, "objects": [fqn], "query": "PageNeedle", "outputMode": "full",
            "contextLines": 1}
    first = follow_pending(call("search_in_code", args))
    assert_ok(first, "context cannot fit")
    assert_contains(first.text, "(showing 1-1 of 2; next page: offset=1)", "one complete match")
    assert_contains(first.text, "Context omitted to fit the matching line.", "compact fallback")
    assert_contains(first.text, f"{fqn} Module:2 [module body]: // PageNeedle first\n", "actual first hit")
    assert_not_contains(first.text, "PageNeedle second", "next hit belongs on the next page")
    assert_not_contains(first.text, "[OUTPUT TRUNCATED]", "the complete hit fits")
    tail = follow_pending(call("search_in_code", dict(args, offset=1)))
    assert_ok(tail, "continuation")
    assert_contains(tail.text, "(showing 2-2 of 2)", "last page")
    assert_contains(tail.text, "4: // PageNeedle second\n", "full context resumes")
    assert_not_contains(tail.text, "PageNeedle first", "no repeated match")
    for mode in ("full", "lines"):
        huge = follow_pending(call("search_in_code", dict(args, query="HugeNeedle|PageNeedle",
                                                         isRegex=True, fullScan=True, outputMode=mode)))
        assert_ok(huge, mode)
        assert_contains(huge.text, f"Matching line at {fqn} Module:1 exceeds the output budget.", mode)
        assert_contains(huge.text, "No match was shown at offset=0.", mode)
        assert_not_contains(huge.text, "next page", mode)
        assert_not_contains(huge.text, "[OUTPUT TRUNCATED]", mode)


@e2e_test(tool="search_in_code", kind="read")
def test_matching_line_pages_and_file_intersection():
    args = {"projectName": PROJECT, "query": "EndProcedure", "offset": 1, "limit": 1}
    for mode in ("full", "lines"):
        r = follow_pending(call("search_in_code", dict(args, outputMode=mode)))
        assert_ok(r, mode)
        assert_contains(r.text, "**Total:** 2 matching lines in 1 files (showing 2-2 of 2)", mode)
        assert_not_contains(r.text, "[Procedure BeforeStart]", mode)
        if mode == "lines":
            assert _lines_block(r.text) == [MANAGED_APP + ":11 [Procedure OnStart]: EndProcedure"], r.text
        else:
            assert_contains(r.text, "**Line 11 [Procedure OnStart]:**", mode)
            assert_contains(r.text, "10: \tMessage(Greeting", mode)

    args = {"projectName": PROJECT, "query": "EndProcedure|^Error$", "isRegex": True, "fullScan": True,
            "allOf": ["beforestart", "Debug.*OK"], "outputMode": "files"}
    kept = follow_pending(call("search_in_code", args))
    assert_ok(kept, "only the application module has both extra patterns")
    assert_contains(kept.text, "**Total matching lines:** 2 in **1** files", "query hits only")
    assert_contains(kept.text, "| Configuration | ManagedApplicationModule | 2 |", "matched file")
    assert_not_contains(kept.text, "CommonModule.Error", "file missing required patterns")
    invalid = follow_pending(call("search_in_code", dict(args, allOf=["("])))
    assert_error_quality(assert_error(invalid, "bad allOf"), names=["allOf"], suggests=["isRegex=false"])
    assert_no_diff()


@e2e_test(tool="search_in_code", kind="read")
def test_valid_query_with_no_hits_renders_sentinel():
    """A well-formed query that genuinely matches nothing must render the explicit
    "No matches found." sentinel with zero totals — NOT an error. This documents the
    valid empty-result contract (the fixture has no such token)."""
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "ZZ_NoSuchToken_e2e_QQ"})
    assert_ok(r, "valid query with zero hits is not an error")
    assert_contains(r.text, "**Total:** 0 matching lines in 0 files",
                    "a zero-hit search must report zero totals")
    assert_contains(r.text, "No matches found.",
                    "a zero-hit search must render the explicit sentinel")
    assert_no_diff("a read tool must not touch the project on disk")


def _searches_agree(project, query, **more):
    """The answer of a search through EDT's text index; it must be the answer of a full scan, byte for byte."""
    args = dict(more, projectName=project, query=query)
    indexed = follow_pending(call("search_in_code", args))
    assert_ok(indexed, "search for %r in %s" % (query, project))
    assert_not_contains(indexed.text, "**Note:**", "the index of %s answers for %r" % (project, query))
    full = follow_pending(call("search_in_code", dict(args, fullScan=True)))
    assert_ok(full, "full scan for %r in %s" % (query, project))
    assert indexed.text == full.text, \
        "the index and the full scan disagree on %r in %s:\n%s\n---\n%s" % (query, project, indexed.text, full.text)
    return indexed


def _write_module(fqn, source, **mode):
    assert_ok(follow_pending(call("write_module_source", dict(mode, projectName=PROJECT, fqn=fqn, moduleType="Module",
                                                              source=source)), "write " + fqn, writes=True),
              "write " + fqn)


# One line per rule the index could get wrong: both languages in any case, wildcard characters of its query
# language, quotes, letters whose case rules differ from a plain lower case, and an empty module body around them.
_INDEXED_LINES = (
    "// Проверка Заполнения Реквизитов ЁЖ",
    "// Straße İşlem ılık ſign Σίσυφος µ",
    "// a*b ?(c, d) \\e {f} [g] ~h @i #j &k <l>",
    "\tMessage(\"He said \"\"hello\"\" | world\");",
)


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_the_text_index_finds_what_a_full_scan_finds():
    """#1501: a module the index does not name is never read, so the index must name every module with a match."""
    fqn = "CommonModule.E2EIndexedText"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed the module")
    # EDT stores a line longer than 31,768 bytes in blocks; LongNeedleAcrossBlocks is laid over the first border.
    long_line = "// " + "x" * 31740 + "LongNeedleAcrossBlocks" + "y" * 40000 + "ДлиннаяИглаВКонце"
    source = "\n".join(("Procedure P() Export", *_INDEXED_LINES, long_line, "EndProcedure", ""))
    _write_module(fqn, source, mode="create")
    assert wait_for_project_ready(), "EDT must finish, so that the index and not the list of changes is asked"
    hits = {"проверка ЗАПОЛНЕНИЯ": 1, "заполнения реквизитов ёж": 1, "straße": 1, "işlem": 1, "ilik": 1, "IŞLEM": 1,
            "sign": 1, "ΣΊΣΥΦΟΣ": 1, "\u03bc": 1, "a*b": 1, "?(c, d)": 1, "\\e {f} [g]": 1, "~h @i #j &k <l>": 1,
            "a.b": 0, "a*d": 0, "\"\"hello\"\" |": 1, "\tMessage(": 1, "LongNeedleAcrossBlocks": 1, "NeedleAcr": 1,
            "ДлиннаяИглаВКонце": 1, "zz_absent_1501": 0}
    for query, expected in hits.items():
        found = _searches_agree(PROJECT, query, objects=[fqn], outputMode="count")
        assert_contains(found.text, "**Total matching lines:** %d in" % expected, repr(query))
    for query in ("Процедура", "procedure", "=", "e"):
        for mode in ("full", "lines", "files", "count"):
            _searches_agree(PROJECT, query, outputMode=mode)
    _searches_agree(PROJECT, "ЗАПОЛНЕНИЯ", caseSensitive=True, outputMode="count")
    _searches_agree(PROJECT, "Заполнения", caseSensitive=True, outputMode="count", metadataType="commonModules")
    _searches_agree(PROJECT, "Message", allOf=["hello"], outputMode="files")


@e2e_test(tool="search_in_code", kind="read")
def test_the_text_index_covers_every_kind_of_project():
    """An extension and a configuration on support have an index of their own; so has a project of external objects."""
    for project, query in ((TESTS_PROJECT, "Процедура"), (SUPPORTED_PROJECT, "Procedure"),
                           (EXT_OBJECTS_PROJECT, "Procedure")):
        for text in (query, query.upper(), "Export", "zz_absent_1501"):
            _searches_agree(project, text, outputMode="lines")
    assert_no_diff("a read tool must not touch the projects on disk")


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_a_search_right_after_a_write_sees_the_new_text():
    """#1501: EDT indexes a module some time after it was saved; until then the module itself is read."""
    fqn = "CommonModule.E2EFreshText"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed the module")
    _write_module(fqn, "// E2EFreshMarker_start\n", mode="create")
    assert wait_for_project_ready(), "start from a complete index"
    previous = "E2EFreshMarker_start"
    for round_number in range(12):
        marker = "E2EFreshMarker_%d_%s" % (round_number, uuid.uuid4().hex[:8])
        _write_module(fqn, marker, mode="searchReplace", oldSource=previous)
        for text, expected in ((marker, 1), (previous, 0)):
            found = follow_pending(call("search_in_code",
                                        {"projectName": PROJECT, "query": text, "outputMode": "count"}))
            assert_ok(found, "search right after write %d" % round_number)
            assert_contains(found.text, "**Total matching lines:** %d in" % expected,
                            "write %d, %s text" % (round_number, "new" if expected else "old"))
        if round_number % 3 == 2:
            assert wait_for_project_ready(), "let EDT index the change, so that the next search asks the index"
            _searches_agree(PROJECT, marker, outputMode="lines")
        previous = marker


def _replace_keeping_time(path, data, stat):
    """Puts data in place at once, with the old time stamp: a refresh then sees no change."""
    fd, staged = tempfile.mkstemp(dir=str(Path(PROJECT_DIR).parent))
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    os.utime(staged, ns=(stat.st_atime_ns, stat.st_mtime_ns))
    os.replace(staged, str(path))


@e2e_test(tool="search_in_code", kind="write")
def test_a_module_the_index_does_not_name_is_not_read():
    """#1501: the index, not the scan, picks the modules. A change of the same size with the old time stamp is seen
    neither by the workspace nor by EDT's index, so only a full scan finds the new text: the index left the module
    out. Every other check of the index would also pass if both searches read every module."""
    path = Path(PROJECT_DIR, "src", "Configuration", "ManagedApplicationModule.bsl")
    original = path.read_bytes()
    stat = path.stat()
    changed = original.replace(b"// TEST DEBUG", b"// TEST DEBUX")
    assert changed != original and len(changed) == len(original), "the fixture holds the marker once"
    assert wait_for_project_ready(), "EDT must finish, so that the index and not the list of changes is asked"
    # The second search compares a module the first one met as changed, so the index knows its stamp after it.
    for _ in range(2):
        _searches_agree(PROJECT, "TEST DEBUG", outputMode="count")
    try:
        _replace_keeping_time(path, changed, stat)
        indexed = follow_pending(call("search_in_code", {"projectName": PROJECT, "query": "TEST DEBUX",
                                                       "outputMode": "count"}))
        assert_ok(indexed, "search through the index")
        assert_not_contains(indexed.text, "**Note:**", "the index answers")
        assert_contains(indexed.text, "**Total matching lines:** 0 in", "the index left the module out")
        full = follow_pending(call("search_in_code", {"projectName": PROJECT, "query": "TEST DEBUX",
                                                    "outputMode": "count", "fullScan": True}))
        assert_ok(full, "full scan")
        assert_contains(full.text, "**Total matching lines:** 1 in", "a full scan reads the saved file")
    finally:
        _replace_keeping_time(path, original, stat)
    assert path.read_bytes() == original and path.stat().st_mtime_ns == stat.st_mtime_ns
    assert_no_diff("the module is back as it was")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (mandatory)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="search_in_code", kind="read")
def test_missing_project_name_errors_clearly():
    """Required projectName omitted -> JsonUtils.requireArguments -> "projectName is
    required". (query is supplied so projectName is the first failing required arg.)"""
    r = call("search_in_code", {"query": "Error"})
    e = assert_error(r, "missing projectName")
    # Names the missing param.
    # AUDIT: "projectName is required" names the param but offers no next step (no
    # mention of list_projects to discover a valid project) -> suggests=[]. Fix-card.
    assert_error_quality(e, names=["projectName"], suggests=[])
    assert_no_diff("an invalid call must not touch the project on disk")


# #1023: these tests seed dedicated metadata through MCP; the orchestrator owns model resets.
# Searches are checked against a post-setup disk snapshot. Model-owned seeds are removed in
# finally; the stale/orphan-file scenario leaves its seeds to the orchestrator's fixture reset.
def _text_search(query, **options):
    args = {"projectName": PROJECT, "query": query, "includeTextTemplates": True}
    args.update(options)
    result = call("search_in_code", args)
    assert_ok(result, "text template search")
    return result.text


def _text_owner(name):
    fqn = "Report." + name
    root = "src/Reports/" + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed search report")
    assert "<name>%s</name>" % name in read_disk(root + "/" + name + ".mdo")
    return fqn, root


def _text_template(owner, root, name, text):
    fqn = owner + ".Template." + name
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "templateType", "value": "TextDocument"}],
    }), "seed searchable text template")
    path = root + "/Templates/" + name + "/Template.txt"
    assert read_disk(path) == "", "new TextDocument exports an empty Template.txt"
    written = call("template_content", {
        "method": "modify", "projectName": PROJECT, "fqn": fqn,
        "template": {"mode": "replace", "text": text, "expectedSource": ""},
    })
    # The export bytes must already be present before another MCP round trip.
    assert read_disk(path) == text, "seed text must be persisted exactly"
    assert_ok(written, "seed query text")
    details = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [fqn], "assignable": True,
    })
    assert_ok(details, "seed template model read-back")
    assert_contains(details.text, "TextDocument", "seed model type")
    return fqn


def _remove_text_owner(owner, root):
    assert_ok(call("delete_metadata", {
        "projectName": PROJECT, "fqn": owner, "confirm": True,
    }), "remove search-owned report")
    assert "<reports>%s</reports>" % owner not in read_disk("src/Configuration/Configuration.mdo")
    poll_disk_path_gone(root, ctx="search-owned template files removed")
    absent = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [owner]})
    assert_ok(absent, "removed report has an in-band object error")
    assert_contains(absent.text, "not found", "removed report is absent in the model")
    assert_no_diff("search seed and all its metadata references removed")


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_opt_in_bilingual_coordinates_filters_and_readable_fqns():
    owner, root = _text_owner("E2EПоиск1023")
    try:
        fqn = _text_template(owner, root, "Запрос", "SELECT Temp1023\nВЫБРАТЬ ВТ1023.Поле\n")
        before = tree_snapshot()
        plain = _text_search("ВТ1023.Поле", includeTextTemplates=False)
        assert_contains(plain, "**Total:** 0 matching lines in 0 files", "default still excludes templates")
        for scope in ({"objects": [".Template."]}, {"objects": [".template.запрос"]}, {"objects": [fqn]},
                      {"objectFqns": [owner]}, {"objectFqns": ["Отчет.E2EПоиск1023"]}):
            text = _text_search("вт1023.поле", metadataType="reports", outputMode="lines", **scope)
            assert_contains(text, "**Total:** 1 matching lines in 1 files", "case-insensitive Cyrillic literal")
            assert_contains(text, fqn + ":2:9 [text template]: ВЫБРАТЬ ВТ1023.Поле", "source coordinates")
            assert_contains(text, "get_metadata_details", "a template hit names the tool that reads it")
        modules_only = _text_search("вт1023.поле", moduleTypes=["Module"], outputMode="count")
        assert_contains(modules_only, "**Total matching lines:** 0 in **0** files", "moduleTypes excludes templates")
        english = _text_search("SELECT", objects=[fqn], caseSensitive=True, outputMode="count")
        assert_contains(english, "**Total matching lines:** 1 in **1** files", "English literal is found")
        dialect = _text_search("SELECT", objects=[fqn], outputMode="count")
        assert_contains(dialect, "**Total matching lines:** 1 in **1** files", "no ru/en keyword expansion")
        for options in ({"caseSensitive": True, "query": "вт1023.поле"},
                        {"metadataType": "dataProcessors", "query": "ВТ1023.Поле"},
                        {"query": "ВТ1023.*"}):
            query = options.pop("query")
            result = _text_search(query, objects=[fqn], **options)
            assert_contains(result, "**Total:** 0 matching lines in 0 files", "literal/case/type scope")
        source = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(source, "the hit's fqn is readable with get_metadata_details")
        assert_contains(source.text, "ВЫБРАТЬ ВТ1023.Поле", "read back matching template line")
        assert_tree_unchanged(before, "template searches and source read change nothing")
    finally:
        _remove_text_owner(owner, root)


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_long_html_tail_snippet_and_all_output_modes():
    owner, root = _text_owner("E2EHtml1023")
    try:
        source = "<html>" + "x" * 200000 + "Needle1023</html>"
        fqn = _text_template(owner, root, "Html", source)
        before = tree_snapshot()
        for mode in ("full", "lines"):
            text = _text_search("Needle1023", objects=[fqn], outputMode=mode, contextLines=5)
            assert_contains(text, "**Total:** 1 matching lines in 1 files", "tail hit is counted")
            assert_contains(text, fqn, "tail hit is named by the template fqn")
            assert_contains(text, "200007", "tail hit uses its absolute column")
            assert_contains(text, "Needle1023</html>", "snippet reaches the tail")
            assert_not_contains(text, "x" * 301, "no full long line or oversized snippet")
            fences = re.findall(r"(?m)^(`{3,})(?:text)?$", text)
            assert fences, "details must contain a fenced snippet"
            assert len(text) < 1500, "contextLines cannot inflate the template snippet"
        for mode in ("files", "count"):
            text = _text_search("Needle1023", objects=[fqn], outputMode=mode)
            assert_contains(text, "**Total matching lines:** 1 in **1** files", "exact template totals")
            if mode == "files":
                assert_contains(text, "| " + fqn + " |  | 1 | text template |", "template row and source kind")
        assert_tree_unchanged(before, "all search modes change nothing")
    finally:
        _remove_text_owner(owner, root)


@e2e_test(tool="search_in_code", kind="read")
def test_text_templates_regex_combination_is_refused_actionably():
    result = call("search_in_code", {
        "projectName": PROJECT, "query": "Needle.*", "includeTextTemplates": True, "isRegex": True,
    })
    error = assert_error(result, "regex plus templates is not allowed")
    assert_error_quality(error, names=["includeTextTemplates=true", "isRegex"],
                         suggests=["set isRegex=false", "includeTextTemplates=false"])
    assert_no_diff("invalid option combination changes nothing")


@e2e_test(tool="search_in_code", kind="read")
def test_text_templates_common_scope_requires_explicit_opt_in():
    for mode in ("full", "lines", "count", "files"):
        for spelling in ("commonTemplates", "COMMONTEMPLATES"):
            for flag in ({}, {"includeTextTemplates": False}):
                result = call("search_in_code", {
                    "projectName": PROJECT, "query": "CommonNeedle1023",
                    "metadataType": spelling, "outputMode": mode, **flag,
                })
                error = assert_error(result, "common template scope without opt-in")
                assert_error_quality(error, names=[spelling],
                                     suggests=["includeTextTemplates=true", "isRegex=false"])
    assert_no_diff("every rejected common-template request changes nothing")


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_require_current_text_document_metadata_before_reading():
    owner, root = _text_owner("E2EMetadata1023")
    # Raw Stale/Orphan files are outside the model's TextDocument ownership. Let the
    # write-metadata runner reset disk AND model, even on failure, instead of requiring
    # delete_metadata to remove unmanaged files along with the report's metadata.
    good = _text_template(owner, root, "Current", "MetadataNeedle1023")
    stale_fqn = owner + ".Template.Stale"
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": stale_fqn,
        "properties": [{"name": "templateType", "value": "SpreadsheetDocument"}],
    }), "seed a non-text template")
    assert "<name>Stale</name>" in read_disk(root + "/" + owner.split(".")[1] + ".mdo")
    details = call("get_metadata_details", {
        "projectName": PROJECT, "objectFqns": [stale_fqn], "assignable": True,
    })
    assert_ok(details, "non-text template model read-back")
    assert_contains(details.text, "SpreadsheetDocument", "stale file belongs to a non-text template")
    # Independent saved-file seeds: neither has searchable TextDocument metadata.
    for name in ("Stale", "Orphan"):
        disk = Path(PROJECT_DIR, root, "Templates", name, "Template.txt")
        disk.parent.mkdir(parents=True, exist_ok=True)
        disk.write_text("MetadataNeedle1023", encoding="utf-8")
    assert_ok(clean_call({"projectName": PROJECT}), "refresh independently seeded resources")
    wait_for_project_ready()
    before = tree_snapshot()
    for mode in ("full", "lines", "count", "files"):
        text = _text_search("MetadataNeedle1023", objectFqns=[owner], outputMode=mode)
        total = "**Total:** 1 matching lines in 1 files" if mode in ("full", "lines") else (
            "**Total matching lines:** 1 in **1** files")
        assert_contains(text, total, "only the current TextDocument participates")
        assert_not_contains(text, "INCOMPLETE", "known non-target files are excluded")
        assert_not_contains(text, ".Template.Stale", "non-text stale file cannot match")
        assert_not_contains(text, ".Template.Orphan", "orphan file cannot match")
        if mode != "count":
            assert_contains(text, good, "the valid owner's template still matches")
    assert_tree_unchanged(before, "metadata eligibility checks and searches do not change files")


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_malformed_bytes_are_incomplete_and_bom_keeps_column_one():
    owner, root = _text_owner("E2EDecode1023")
    source = "DecodeNeedle1023"
    disk = None
    try:
        fqn = _text_template(owner, root, "Bytes", source)
        disk = Path(PROJECT_DIR, root, "Templates", "Bytes", "Template.txt")
        disk.write_bytes(b"\xef\xbb\xbfDecodeNeedle1023\xc3\x28")
        before = tree_snapshot()
        for query in (source, "\ufffd"):
            for mode in ("full", "lines", "count", "files"):
                text = _text_search(query, objects=[fqn], outputMode=mode)
                total = "**Total:** 0 matching lines in 0 files" if mode in ("full", "lines") else (
                    "**Total matching lines:** 0 in **0** files")
                assert_contains(text, total, "malformed file contributes no partial or fabricated hits")
                assert_contains(text, "INCOMPLETE", "decode failure is explicit in every mode")
                assert_contains(text, "1 file(s) could not be read", "existing read-failure reporting")
                assert_not_contains(text, "No matches found.", "decode failure cannot prove absence")
        assert_tree_unchanged(before, "strict decoding does not repair or replace bytes on disk")
        disk.write_bytes(b"\xef\xbb\xbfDecodeNeedle1023")
        before = tree_snapshot()
        text = _text_search(source, objects=[fqn], outputMode="lines")
        assert_contains(text, fqn + ":1:1 [text template]: " + source, "BOM is not a source column")
        assert_not_contains(text, "INCOMPLETE", "valid BOM text is complete")
        assert_tree_unchanged(before, "BOM search leaves saved bytes unchanged")
    finally:
        if disk is not None:
            disk.write_text(source, encoding="utf-8")
        _remove_text_owner(owner, root)


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_file_byte_limit_is_inclusive_and_skips_are_explicit():
    owner, root = _text_owner("E2EFileLimit1023")
    try:
        size = 256 * 1024
        exact = _text_template(owner, root, "Exact", "x" * (size - 10) + "Needle1023")
        huge = _text_template(owner, root, "Huge", "я" * (size // 2) + "Needle1023")
        before = tree_snapshot()
        # Needle1023 is ten ASCII bytes; Exact is exactly 256 KiB, Huge exceeds it in UTF-8.
        text = _text_search("Needle1023", objects=[exact], outputMode="count")
        assert_contains(text, "**Total matching lines:** 1 in **1** files", "inclusive 256 KiB boundary")
        assert_not_contains(text, "INCOMPLETE", "the exact boundary must be searched")
        for mode in ("full", "lines", "count", "files"):
            text = _text_search("Needle1023", objects=[huge], outputMode=mode)
            assert_contains(text, "INCOMPLETE", "an unread template cannot prove absence")
            assert_contains(text, "1 template(s) skipped by the 256 KiB/file limit", "specific size skip")
            assert_not_contains(text, "No matches found.", "no false absence sentinel")
        assert_tree_unchanged(before, "limit refusal changes nothing")
    finally:
        _remove_text_owner(owner, root)


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_total_read_budget_keeps_counts_honest_and_filters_narrow_it():
    owner, root = _text_owner("E2ETotalLimit1023")
    try:
        size = 256 * 1024
        fqns = [_text_template(owner, root, "Query%02d" % index,
                                "x" * (size - 10) + "Needle1023") for index in range(17)]
        before = tree_snapshot()
        for mode in ("full", "lines", "count", "files"):
            text = _text_search("Needle1023", objectFqns=[owner], outputMode=mode, limit=1)
            total = "**Total:** 16 matching lines in 16 files" if mode in ("full", "lines") else (
                "**Total matching lines:** 16 in **16** files")
            assert_contains(text, total, "4 MiB covers exactly sixteen full templates even with limit=1")
            assert_contains(text, "INCOMPLETE", "seventeenth template is skipped")
            assert_contains(text, "1 template(s) skipped by the 4 MiB total read limit", "specific budget skip")
        text = _text_search("Needle1023", objects=[fqns[-1]], outputMode="count")
        assert_contains(text, "**Total matching lines:** 1 in **1** files", "narrowing the scope searches the file")
        assert_not_contains(text, "INCOMPLETE", "filtered-out templates consume no read budget")
        assert_tree_unchanged(before, "budgeted search changes nothing")
    finally:
        _remove_text_owner(owner, root)


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_text_templates_common_template_scope_and_file_kind():
    fqn = "CommonTemplate.E2ECommonQuery1023"
    root = "src/CommonTemplates/E2ECommonQuery1023"
    assert_ok(call("create_metadata", {
        "projectName": PROJECT, "fqn": fqn,
        "properties": [{"name": "templateType", "value": "TextDocument"}],
    }), "seed common text template")
    try:
        source = "SELECT CommonNeedle1023\n"
        result = call("template_content", {
            "method": "modify", "projectName": PROJECT, "fqn": fqn,
            "template": {"mode": "replace", "text": source, "expectedSource": ""},
        })
        assert read_disk(root + "/Template.txt") == source
        assert_ok(result, "persist common query")
        details = call("get_metadata_details", {
            "projectName": PROJECT, "objectFqns": [fqn], "assignable": True,
        })
        assert_ok(details, "common template model read-back")
        assert_contains(details.text, "TextDocument", "common template model type")
        before = tree_snapshot()
        text = _text_search("CommonNeedle1023", metadataType="commonTemplates", outputMode="files")
        assert_contains(text, "**Total matching lines:** 1 in **1** files", "common template hit")
        assert_contains(text, "| " + fqn + " |  | 1 | text template |", "common template fqn and source kind")
        assert_tree_unchanged(before, "common template search changes nothing")
    finally:
        assert_ok(call("delete_metadata", {
            "projectName": PROJECT, "fqn": fqn, "confirm": True,
        }), "remove common search template")
        assert "<commonTemplates>%s</commonTemplates>" % fqn not in read_disk("src/Configuration/Configuration.mdo")
        poll_disk_path_gone(root, ctx="common query resources removed")
        absent = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [fqn]})
        assert_ok(absent, "removed common template has an in-band object error")
        assert_contains(absent.text, "not found", "common template is absent in the model")
        assert_no_diff("common template search seed removed")


@e2e_test(tool="search_in_code", kind="read")
def test_missing_query_errors_clearly():
    """Required query omitted -> JsonUtils.requireArguments -> "query is required".
    projectName is valid here, so the query guard is what fires."""
    r = call("search_in_code", {"projectName": PROJECT})
    e = assert_error(r, "missing query")
    # Names the missing param.
    # AUDIT: "query is required" names the param but gives no usage hint / example of
    # a valid query -> suggests=[]. Fix-card: make the required-arg guard actionable.
    assert_error_quality(e, names=["query"], suggests=[])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Valid-shaped args but the project does not exist -> ProjectContext.exists()
    false -> "Project not found: <name>"."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("search_in_code", {"projectName": bad, "query": "Error"})
    e = assert_error(r, "non-existent project")
    # Names the bad project value.
    # AUDIT: "Project not found: <name>" names the value but is not actionable — it
    # does not point at list_projects (the sibling that enumerates valid projects)
    # -> suggests=[]. Fix-card to add a next-step hint.
    assert_error_quality(e, names=[bad], suggests=[])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_invalid_output_mode_enum_errors_actionably():
    """outputMode is an enum; an out-of-set value -> "outputMode must be 'full',
    'lines', 'count', or 'files'". This error IS actionable: it enumerates the valid values."""
    bad = "verbose_e2e"
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "Error", "outputMode": bad})
    e = assert_error(r, "invalid outputMode enum")
    # The message lists the valid alternatives ('count' is one) -> genuinely actionable.
    # NOTE: the guard message does not echo the bad value itself, so names targets the
    # parameter name "outputMode" (which IS present) rather than the rejected literal.
    # AUDIT: the error does not echo the rejected value ('verbose_e2e'); a better
    # message would name what was passed. Flagged; the enumerated valid set keeps it
    # actionable so the assertion is not weakened.
    assert_error_quality(e, names=["outputMode"], suggests=["lines", "count", "files"])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_unknown_metadata_type_errors_actionably():
    """metadataType resolves to a folder prefix; an unknown value -> resolveMetadataFolder
    returns null -> "Unknown metadataType '<t>'. Supported: ...". Actionable: it both
    names the bad value and lists the supported types."""
    bad = "bogusKind_e2e"
    r = call("search_in_code",
             {"projectName": PROJECT, "query": "Error", "metadataType": bad})
    e = assert_error(r, "unknown metadataType")
    # Names the bad value AND lists a valid alternative ('commonModules') -> actionable.
    assert_error_quality(e, names=[bad], suggests=["commonModules"])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_a_regex_without_a_full_scan_is_refused():
    """The text index finds literals only, so the call names the parameter that lifts the limit and searches nothing."""
    e = assert_error(call("search_in_code", {"projectName": PROJECT, "query": r"End\w+", "isRegex": True}),
                     "regex without fullScan")
    assert_error_quality(e, names=["isRegex=true", "fullScan=true"], suggests=["Add fullScan=true", "isRegex=false"])
    assert_no_diff("a refused call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_invalid_regex_pattern_errors_with_detail():
    """isRegex=true with a malformed pattern -> Pattern.compile throws
    PatternSyntaxException -> "Invalid regex pattern '<q>': <detail>". An unclosed
    group "(" is a classic compile error. The literal-search path would never error
    on this, so this case only fires because isRegex=true is honoured."""
    bad = "(unclosed_e2e"
    r = call("search_in_code",
             {"projectName": PROJECT, "query": bad, "isRegex": True, "fullScan": True})
    e = assert_error(r, "invalid regex pattern")
    # Names the offending pattern.
    # AUDIT: the message includes the underlying java.util.regex detail (e.g. "Unclosed
    # group") which IS a usable hint, but it does not suggest setting isRegex=false to
    # search literally -> suggests=[]. Fix-card: add that next-step hint.
    assert_error_quality(e, names=[bad], suggests=[])
    assert_no_diff("an invalid call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# BACKGROUND JOB MODE (#1138): waitSeconds -> jobId -> get_job_status
# ──────────────────────────────────────────────────────────────────────────────
_JOB_STATE_RE = re.compile(r"^# Background job: (\S+)", re.MULTILINE)
_JOB_ID_RE = re.compile(r"background job `([0-9a-f-]{36})`")
_JOB_RESULT_MARKER = "\n## Result\n\n"


def _poll_search_job(job_id, ctx):
    """Poll get_job_status until the job is terminal (bounded by CALL_TIMEOUT)."""
    deadline = time.monotonic() + CALL_TIMEOUT
    while True:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 20})
        assert_ok(status, ctx + ": poll the search job")
        state = _JOB_STATE_RE.search(status.text)
        if not state or state.group(1) != "running":
            return status
        if time.monotonic() >= deadline:
            raise E2ECallTimeout("%s: search job %s still running: %s" % (ctx, job_id, status.text))


@e2e_test(tool="search_in_code", kind="read")
def test_search_in_code_wait_zero_returns_job_then_same_result():
    """waitSeconds=0 returns at once: the scan runs as a background job and the answer carries a
    jobId. The terminal job's Result is byte-identical to a normal inline call of the same query,
    in count and files modes. The round trip must really see the pending answer (a retry loop
    absorbs a scan that wins the race), otherwise the test would prove nothing."""
    for mode in ("count", "files"):
        args = {"projectName": PROJECT, "query": "e", "outputMode": mode}
        pending = None
        for _ in range(20):
            r = call("search_in_code", dict(args, waitSeconds=0))
            assert_ok(r, "waitSeconds=0 in %s mode" % mode)
            if r.text.startswith("**Pending:**"):
                pending = r
                break
        assert pending is not None, \
            "no pending answer in 20 zero-wait calls (%s mode); the job path was never observed" % mode
        found = _JOB_ID_RE.search(pending.text)
        assert found, "a pending answer must name its jobId: %s" % pending.text
        assert_contains(pending.text, "get_job_status", "polling hint (%s)" % mode)
        status = _poll_search_job(found.group(1), mode)
        state = _JOB_STATE_RE.search(status.text)
        assert state and state.group(1) == "done" and _JOB_RESULT_MARKER in status.text, \
            "the search job must end done with a Result: %s" % status.text
        via_job = status.text.split(_JOB_RESULT_MARKER, 1)[1]
        inline = call("search_in_code", args)
        assert_ok(inline, "inline %s call" % mode)
        assert via_job == inline.text, \
            "job Result differs from the inline answer (%s mode):\n%s\n---\n%s" % (mode, via_job, inline.text)
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_search_in_code_default_wait_small_project_is_inline():
    """Without waitSeconds a scan of the small fixture finishes inside the default wait: the
    answer is the ordinary markdown, with no pending text and no job."""
    r = call("search_in_code", {"projectName": PROJECT, "query": "EndProcedure", "outputMode": "count"})
    assert_ok(r, "default wait")
    assert_contains(r.text, "**Total matching lines:** 2 in **1** files", "the inline count answer")
    assert_not_contains(r.text, "Pending", "a quick search must not return a job")
    assert_not_contains(r.text, "jobId", "a quick search must not return a job")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_search_in_code_invalid_wait_seconds_errors_actionably():
    """waitSeconds outside 0..25 is an input error returned at once: it names the parameter and
    the bad value and states the range."""
    for bad in (26, -1):
        r = call("search_in_code", {"projectName": PROJECT, "query": "Error", "waitSeconds": bad})
        e = assert_error(r, "waitSeconds=%s" % bad)
        assert_error_quality(e, names=["waitSeconds", str(bad)], suggests=["0 to 25"])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_code", kind="read")
def test_oversized_regex_is_rejected_before_scanning():
    result = call("search_in_code", {"projectName": PROJECT, "query": "a" * 2001, "isRegex": True, "fullScan": True})
    error = assert_error(result, "regex length")
    assert_error_quality(error, names=["2000"], suggests=["isRegex=false"])
    assert_no_diff("oversized regex must not touch the fixture")


def _running_search_jobs():
    status = call("get_server_status", {})
    assert_ok(status, "get_server_status, to see the running search jobs")
    return [job.get("jobId") for job in (status.structured or {}).get("runningJobs") or []
            if job.get("tool") == "search_in_code"]


@e2e_test(tool="search_in_code", kind="write-metadata")
def test_a_client_cancellation_during_the_inline_wait_cancels_the_search_job():
    """#1370: the client never got the job id, so cancelling the call cancels its job as cancel_job does."""
    module = "E2ESlowSearch1370"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + module}),
              "create the module the slow regex scans")
    assert_ok(call("write_module_source", {"projectName": PROJECT, "fqn": "CommonModule." + module, "moduleType": "Module",
                                           "mode": "create", "source": "// " + "a" * 28 + "\nProcedure P() Export\nEndProcedure\n"}),
              "write the line the regex backtracks on until its 5 s budget")
    wait_for_project_ready()
    assert not _running_search_jobs(), "the test needs no other search job running"
    request_id = "e2e-1370-" + uuid.uuid4().hex
    sessions, outcome, jobs = [], {}, []

    def run_call():
        try:
            answer = raw_tool_call(request_id, "search_in_code",
                                   {"projectName": PROJECT, "query": "(.*a){12}x", "isRegex": True, "fullScan": True,
                                    "objects": [module], "waitSeconds": 25}, session=own, timeout=60)
            outcome["status"], outcome["body"] = answer.status, answer.text
        except Exception as e:  # noqa: BLE001 - reported below
            outcome["error"] = repr(e)

    def search_job_started():
        jobs[:] = _running_search_jobs()
        return bool(jobs)

    caller = threading.Thread(target=run_call, name="e2e-1370-search", daemon=True)
    try:
        own = open_raw_session("e2e-search-cancellation", opened=sessions)
        caller.start()
        wait_until("the search job to run", search_job_started, 4)
        raw_request(rpc_message("notifications/cancelled", {"requestId": request_id, "reason": "e2e #1370"}),
                    session=own)
        caller.join(10)
        assert not caller.is_alive() and outcome.get("body") == "", \
            "the cancelled call ends with no response: %r" % (outcome,)
        wait_until("the cancelled search job to leave runningJobs", lambda: jobs[0] not in _running_search_jobs(), 3)
        status = call("get_job_status", {"jobId": jobs[0], "waitSeconds": 10})
        assert_ok(status, "read the cancelled search job")
        assert_contains(status.text, "| status | cancelled |",
                        "the job is cancelled, not run out to its regex budget")
    finally:
        quietly(lambda: caller.join(30))
        for session in sessions:
            quietly(lambda session=session: close_raw_session(session))


@e2e_test(tool="search_in_code", kind="read")
def test_the_old_file_mask_parameter_is_refused():
    """fileMask is gone: ignoring it would search the whole project as the answer for the mask."""
    e = assert_error(call("search_in_code", {"projectName": PROJECT, "query": "Procedure",
                                             "fileMask": "CommonModules/*"}),
                     "the retired fileMask parameter")
    assert_error_quality(e, names=["fileMask"], suggests=["objectFqns"], ctx="retired fileMask")
    assert_no_diff("a refused call must not touch the project on disk")
