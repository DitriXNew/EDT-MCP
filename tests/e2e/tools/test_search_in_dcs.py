"""
e2e tests for search_in_dcs (kind: read; the seeded scenarios are write-metadata).

Read tool: literal/regex full-text search over every *.dcs file under the project's src/ folder
(the Template.dcs of report / object-owned templates and of common templates). It shares the
scanner and the renderer with search_in_code, so the output modes have the same shape:
  - "full"  (default): "## Search Results for \"<q>\"" + "**Total:** N matching lines in M files"
            + per-file "### <template FQN>" sections and "**Line K:**" + ```xml``` context blocks.
  - "count":           "## Search Count for \"<q>\"" + "**Total matching lines:** N in **M** files".
  - "files":           "## Search Files for \"<q>\"" + a "| fqn | Matching lines |" table.
  - "lines":           "## Search Lines for \"<q>\"" + one ```text``` fence of
            "<template FQN>:<line>: <source line>" rows (no context).
Every hit is named by the template FQN dcs opens; objects / objectFqns scope the search by it.
A complete scan without hits renders "No matches found."; an incomplete one never does.

TestConfiguration ships NO DCS at all, so every positive scenario seeds its own reports and common
template through the supported authoring path (create_metadata + dcs upsert, as test_dcs.py does)
and then waits for the Template.dcs FILE to carry the marker: a BM write only schedules the export,
so the file appears after the call returns. The orchestrator resets the fixture after each
write-metadata test.
"""

import os
import re
import time

from harness import (
    module_address,
    module_file,
    PROJECT,
    PROJECT_DIR,
    assert_contains,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    assert_not_contains,
    assert_ok,
    call,
    diff,
    e2e_test,
    split_markdown_row,
    wait_for_project_ready,
)
from tools.test_dcs import _with_read_hash


MARKER = "E2EDCS541_MARKER_"
BSL_MARKER = "E2EBSL541_ONLY_IN_BSL"
BSL_MODULE = module_file("CommonModules/OK/Module.bsl", "CommonModule.OK", "Module")


def _seed_report(name, marker, query=None):
    """A report whose main DCS query carries ``marker``; returns the Template.dcs display path."""
    fqn = "Report." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed report " + fqn)
    wait_for_project_ready()
    assert_ok(call("dcs", {
        "projectName": PROJECT,
        "fqn": fqn,
        "action": "upsert",
        "type": "schema",
        "body": {"dataSets": [{
            "name": "DataSet1",
            "type": "query",
            "query": query if query is not None else 'SELECT "%s" AS Amount' % marker,
            "autoFillFields": False,
            "fields": [{"dataPath": "Amount"}],
        }]},
    }), "author the DCS of " + fqn)
    wait_for_project_ready()
    return _poll_dcs_with(os.path.join("src", "Reports", name), marker)


def _seed_common_template(name, marker):
    """A common DCS template whose query carries ``marker``; returns the Template.dcs display path."""
    fqn = "CommonTemplate." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT,
        "fqn": fqn,
        "properties": [{"name": "templateType", "value": "DataCompositionSchema"}],
    }), "declare " + fqn + " a DCS")
    wait_for_project_ready()
    # The retype materialized an empty schema: read it first, as every write into one must (#662).
    assert_ok(call("dcs", _with_read_hash({
        "projectName": PROJECT,
        "fqn": fqn,
        "action": "upsert",
        "type": "schema",
        "body": {"dataSets": [{
            "name": "DataSet1",
            "type": "query",
            "query": 'SELECT "%s" AS Amount' % marker,
            "autoFillFields": False,
            "fields": [{"dataPath": "Amount"}],
        }]},
    })), "author the DCS of " + fqn)
    wait_for_project_ready()
    return _poll_dcs_with(os.path.join("src", "CommonTemplates", name), marker)


def _poll_dcs_with(owner_rel, marker, timeout=30):
    """The display path (without src/) of the Template.dcs under ``owner_rel`` once it carries
    ``marker`` on disk. Polls the FILE, not the git diff: the seeding already put the owner's name
    in the diff, so a diff poll would release before the export wrote the schema."""
    owner = os.path.join(PROJECT_DIR, owner_rel)
    deadline = time.time() + timeout
    while True:
        if os.path.isdir(owner):
            for root, _dirs, files in os.walk(owner):
                if "Template.dcs" in files:
                    path = os.path.join(root, "Template.dcs")
                    try:
                        with open(path, encoding="utf-8-sig") as handle:
                            text = handle.read()
                    except OSError:
                        text = ""
                    if marker in text:
                        rel = os.path.relpath(path, os.path.join(PROJECT_DIR, "src"))
                        return rel.replace(os.sep, "/")
        if time.time() >= deadline:
            raise AssertionError("no Template.dcs under %s carried %s within %gs - the dcs write "
                                 "reported success, so the export did not reach the disk"
                                 % (owner_rel, marker, timeout))
        time.sleep(0.5)


def _fqn_of(path):
    """The template FQN of a display path: Reports/R/Templates/T/... or CommonTemplates/N/..."""
    parts = path.split("/")
    if parts[0] == "CommonTemplates":
        return "CommonTemplate." + parts[1]
    assert parts[0] == "Reports" and parts[2] == "Templates", path
    return "Report.%s.Template.%s" % (parts[1], parts[3])


def _search(query, **extra):
    args = {"projectName": PROJECT, "query": query}
    args.update(extra)
    return call("search_in_dcs", args)


def _files_rows(text):
    """{fqn: count} from the files-mode table."""
    rows = {}
    for line in text.splitlines():
        if not line.startswith("|") or line.startswith("|---") or line.startswith("| fqn"):
            continue
        cells = split_markdown_row(line)
        if len(cells) == 2 and cells[1].strip().isdigit():
            assert cells[0] not in rows, "files mode must list each file once: %s" % cells[0]
            rows[cells[0].strip()] = int(cells[1])
    return rows


def _count_totals(text):
    m = re.search(r"\*\*Total matching lines:\*\* (\d+) in \*\*(\d+)\*\* files", text)
    assert m, "count/files header missing:\n%s" % text
    return int(m.group(1)), int(m.group(2))


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS (seeded)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_query_fragments_match_after_xml_entity_decoding():
    """Search the query's parameter and comparisons after EDT escapes them on export."""
    marker = MARKER + "ENTITIES"
    query = 'SELECT "%s" AS Amount WHERE &%s > 0 AND &%s < 10' % (marker, marker, marker)
    path = _seed_report("E2EDcsSearchEntities", marker, query=query)
    with open(os.path.join(PROJECT_DIR, "src", *path.split("/")), encoding="utf-8-sig") as handle:
        exported = handle.read()
    assert_contains(exported, "&amp;" + marker, "the exported query actually contains an XML entity")
    before = diff()
    model = call("dcs", {
        "projectName": PROJECT, "fqn": "Report.E2EDcsSearchEntities#/dataSets/DataSet1/query",
        "action": "get", "type": "dataSet",
    })
    assert_ok(model, "model read-back of the seeded query")
    assert_contains(model.text, query, "the DCS model carries the exact query written to disk")

    fragment = "&" + marker + " > 0"
    full = _search(fragment, objects=[_fqn_of(path)])
    assert_ok(full, "literal search for a decoded query fragment")
    assert_contains(full.text, "**Total:** 1 matching lines in 1 files", "the query source line matches once")
    assert_contains(full.text, "&amp;" + marker, "context keeps the source XML escaping")
    assert_not_contains(full.text, "No matches found.", "escaped query text must not produce false absence")
    for mode in ("count", "files"):
        result = _search(fragment, outputMode=mode, objects=[_fqn_of(path)], limit=1)
        assert_ok(result, "decoded search in " + mode + " mode")
        assert _count_totals(result.text) == (1, 1), result.text
    regex = _search(re.escape("&" + marker) + r"\s+>\s+0", isRegex=True,
                    outputMode="count", objects=[_fqn_of(path)])
    assert_ok(regex, "regex search for a decoded query fragment")
    assert _count_totals(regex.text) == (1, 1), regex.text
    less_than = _search("&" + marker + " < 10", outputMode="count", objects=[_fqn_of(path)])
    assert_ok(less_than, "less-than comparison search")
    assert _count_totals(less_than.text) == (1, 1), less_than.text
    assert diff() == before, "reading the seeded schema must not change its files"


@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_full_mode_names_the_template_fqn_dcs_can_open():
    """The marker lives only in the seeded report's query. full mode must name the file by its
    template FQN, print no path, and that FQN must open in dcs."""
    marker = MARKER + "1"
    path = _seed_report("E2EDcsSearch1", marker)
    assert path.startswith("Reports/E2EDcsSearch1/Templates/") and path.endswith("/Template.dcs"), path
    fqn = _fqn_of(path)

    r = _search(marker)
    assert_ok(r, "full-mode search for the seeded marker")
    assert_contains(r.text, 'Search Results for "%s"' % marker, "the heading echoes the query")
    assert_contains(r.text, "**Total:** 1 matching lines in 1 files", "exactly the seeded query line")
    assert_contains(r.text, "### " + fqn + "\n\n", "the file is named by its template FQN")
    assert_not_contains(r.text, "Template.dcs", "no file path is printed")
    assert_contains(r.text, "```xml", "DCS context is fenced as xml")
    assert_contains(r.text, marker, "the matched line is in the context block")
    assert_not_contains(r.text, "No matches found.", "a real hit must not render the sentinel")

    opened = call("dcs", {"projectName": PROJECT, "fqn": fqn, "action": "get", "type": "schema"})
    assert_ok(opened, "the reported template FQN must be a dcs address")
    assert_contains(opened.text, fqn + "#/dataSets", "dcs read the very template the search named")


@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_modes_scope_limit_regex_and_case_over_several_templates():
    """Two reports and one common template carry MARKER_1/2/3. The modes must agree with each
    other, objects / objectFqns scope by the template FQN, and limit caps both detail and file
    rows, not totals."""
    p1 = _fqn_of(_seed_report("E2EDcsSearch1", MARKER + "1"))
    p2 = _fqn_of(_seed_report("E2EDcsSearch2", MARKER + "2"))
    path3 = _seed_common_template("E2EDcsSearchCommon", MARKER + "3")
    assert path3 == "CommonTemplates/E2EDcsSearchCommon/Template.dcs", path3
    p3 = _fqn_of(path3)

    files = _search(MARKER, outputMode="files")
    assert_ok(files, "files mode")
    assert_contains(files.text, "| fqn | Matching lines |", "files mode names templates by FQN")
    rows = _files_rows(files.text)
    assert set(rows) == {p1, p2, p3}, "exactly the three seeded schemas: %s" % rows
    assert p3 == "CommonTemplate.E2EDcsSearchCommon", p3
    total, matched_files = _count_totals(files.text)
    assert matched_files == 3 and total == sum(rows.values()), files.text

    page1 = _search(MARKER, outputMode="files", limit=1)
    page2 = _search(MARKER, outputMode="files", limit=2, offset=1)
    for page in (page1, page2):
        assert_ok(page, "files mode page")
        assert _count_totals(page.text) == (total, 3), page.text
    assert _files_rows(page1.text) == {p3: rows[p3]}, page1.text
    assert _files_rows(page2.text) == {p1: rows[p1], p2: rows[p2]}, page2.text
    assert_contains(page1.text, "next page: offset=1", "the first page gives a usable offset")
    assert_not_contains(page2.text, "next page", "all three files were returned")

    count = _search(MARKER, outputMode="count")
    assert_ok(count, "count mode")
    assert _count_totals(count.text) == (total, 3), "count mode agrees with files mode:\n" + count.text
    assert _count_totals(_search(MARKER, outputMode="count", limit=1).text) == (total, 3), \
        "counts never depend on limit"

    capped = _search(MARKER, limit=1)
    assert_ok(capped, "full mode capped at 1")
    assert_contains(capped.text, "(showing 1 of %d)" % total, "the truncation notice names the total")
    assert capped.text.count("**Line ") == 1, "limit=1 renders exactly one match:\n" + capped.text

    masked = _search(MARKER, outputMode="files", objects=["report.e2edcssearch2"])
    assert_ok(masked, "objects on the template FQN")
    assert set(_files_rows(masked.text)) == {p2}, "the scope keeps only the second report:\n" + masked.text
    for owner in ("Report.E2EDcsSearch2", "Отчет.E2EDcsSearch2"):
        exact = _search(MARKER, outputMode="files", objectFqns=[owner])
        assert_ok(exact, "objectFqns " + owner)
        assert set(_files_rows(exact.text)) == {p2}, "the owner FQN selects its template:\n" + exact.text
    none = _search(MARKER, outputMode="count", objects=["Reports/E2EDcsSearch2"])
    assert _count_totals(none.text) == (0, 0), "a path is not an FQN:\n" + none.text
    assert_contains(none.text, "selected none of the", "the empty scope is reported")

    regex = _search(MARKER + r"\d+", isRegex=True, outputMode="files")
    assert_ok(regex, "regex search")
    assert set(_files_rows(regex.text)) == {p1, p2, p3}, regex.text

    lower = (MARKER + "1").lower()
    assert _count_totals(_search(lower, outputMode="count").text)[0] >= 1, "case-insensitive by default"
    assert _count_totals(_search(lower, outputMode="count", caseSensitive=True).text) == (0, 0), \
        "caseSensitive=true must miss the lower-cased marker"


@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_lines_mode_prints_the_template_fqn_and_the_source_line():
    """lines mode: ONE ```text fence of "<template FQN>:<line>: <source line>" rows.
    The row's text is the exported XML line as written on disk (entities stay escaped), its number
    is that line's number in the file, and contextLines is ignored."""
    marker = MARKER + "LINES"
    path = _seed_report("E2EDcsSearchLines", marker)
    fqn = _fqn_of(path)
    with open(os.path.join(PROJECT_DIR, "src", *path.split("/")), encoding="utf-8-sig") as handle:
        disk_lines = handle.read().splitlines()
    hits = [(i + 1, line) for i, line in enumerate(disk_lines) if marker in line]
    assert len(hits) == 1, "the seeded schema carries the marker on one line: %s" % hits

    r = _search(marker, outputMode="lines", contextLines=5)
    assert_ok(r, "lines-mode search for the seeded marker")
    assert_contains(r.text, 'Search Lines for "%s"' % marker, "the lines heading echoes the query")
    assert_contains(r.text, "**Total:** 1 matching lines in 1 files", "exactly the seeded query line")
    expected = "%s:%d: %s" % (fqn, hits[0][0], hits[0][1])
    assert_contains(r.text, "```text\n" + expected + "\n```\n",
                    "one fenced row: template FQN, line number, verbatim source line")
    assert_not_contains(r.text, "**Line", "lines mode has no per-match blocks")
    assert_not_contains(r.text, "```xml", "lines mode is one text fence, not xml context blocks")


@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_scope_dcs_is_not_bsl_and_bsl_is_not_dcs():
    """A marker written only into a BSL module is not found by search_in_dcs, and a marker only in
    a DCS schema is not found by search_in_code - each tool proves its positive control first."""
    dcs_marker = MARKER + "SCOPE"
    _seed_report("E2EDcsSearchScope", dcs_marker)
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(BSL_MODULE),
        "mode": "append", "source": "// %s\n" % BSL_MARKER,
    }), "write the BSL-only marker")

    code_hit = call("search_in_code", {"projectName": PROJECT, "query": BSL_MARKER, "outputMode": "count"})
    assert_ok(code_hit, "positive control: search_in_code sees the BSL marker")
    assert _count_totals(code_hit.text) == (1, 1), code_hit.text
    dcs_hit = _search(dcs_marker, outputMode="count")
    assert_ok(dcs_hit, "positive control: search_in_dcs sees the DCS marker")
    assert _count_totals(dcs_hit.text) == (1, 1), dcs_hit.text

    dcs_miss = _search(BSL_MARKER)
    assert_ok(dcs_miss, "search_in_dcs for the BSL-only marker")
    assert_contains(dcs_miss.text, "No matches found.", "BSL modules are outside search_in_dcs")
    code_miss = call("search_in_code", {"projectName": PROJECT, "query": dcs_marker})
    assert_ok(code_miss, "search_in_code for the DCS-only marker")
    assert_contains(code_miss.text, "No matches found.", "DCS schemas are outside search_in_code")


# ──────────────────────────────────────────────────────────────────────────────
# READ-ONLY PATHS (pristine fixture: it carries no *.dcs at all)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="search_in_dcs", kind="read")
def test_a_complete_scan_without_hits_says_no_matches():
    r = _search(MARKER + "ABSENT")
    assert_ok(r, "search an absent marker")
    assert_contains(r.text, "**Total:** 0 matching lines in 0 files", "nothing matched")
    assert_contains(r.text, "No matches found.", "a complete empty scan renders the sentinel")
    assert_not_contains(r.text, "INCOMPLETE", "a complete scan is not reported as incomplete")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="search_in_dcs", kind="read")
def test_invalid_regex_is_an_actionable_error():
    r = _search("Sum(", isRegex=True)
    err = assert_error(r, "invalid regex")
    assert_error_quality(err, names=["Sum("], suggests=["isRegex=false"], ctx="invalid regex")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_dcs", kind="read")
def test_unknown_project_is_named():
    r = call("search_in_dcs", {"projectName": "NoSuchProject541", "query": "x"})
    err = assert_error(r, "unknown project")
    assert_error_quality(err, names=["NoSuchProject541"], suggests=["list_projects"], ctx="unknown project")


@e2e_test(tool="search_in_dcs", kind="read")
def test_missing_query_and_bad_output_mode_are_rejected():
    err = assert_error(call("search_in_dcs", {"projectName": PROJECT}), "missing query")
    assert_error_quality(err, names=["query"], ctx="missing query names the parameter")
    err = assert_error(_search("x", outputMode="sideways"), "bad outputMode")
    assert_error_quality(err, names=["outputMode"], suggests=["full", "lines", "count", "files"],
                         ctx="bad outputMode")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_dcs", kind="read")
def test_objects_with_object_fqns_is_an_actionable_error():
    err = assert_error(_search("x", objects=["Stock"], objectFqns=["Report.Stock"]), "both object filters")
    assert_error_quality(err, names=["objects", "objectFqns"], suggests=["Use either"])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="search_in_dcs", kind="read")
def test_oversized_regex_is_rejected_before_scanning():
    result = call("search_in_dcs", {"projectName": PROJECT, "query": "a" * 2001, "isRegex": True})
    error = assert_error(result, "regex length")
    assert_error_quality(error, names=["2000"], suggests=["isRegex=false"])
    assert_no_diff("oversized regex must not touch the fixture")


@e2e_test(tool="search_in_dcs", kind="read")
def test_the_old_file_mask_parameter_is_refused():
    """fileMask is gone: ignoring it would search every schema as the answer for the mask."""
    e = assert_error(call("search_in_dcs", {"projectName": PROJECT, "query": "Ref",
                                            "fileMask": "Reports/*"}),
                     "the retired fileMask parameter")
    assert_error_quality(e, names=["fileMask"], suggests=["objectFqns"], ctx="retired fileMask")
    assert_no_diff("a refused call must not touch the project on disk")


def _seed_owned_template(owner, name, marker):
    """A second DCS template of ``owner``, retyped to a schema, its query carrying ``marker``."""
    fqn = owner + ".Template." + name
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "seed " + fqn)
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
              "properties": [{"name": "templateType", "value": "DataCompositionSchema"}]}), "declare " + fqn + " a DCS")
    wait_for_project_ready()
    assert_ok(call("dcs", _with_read_hash({
        "projectName": PROJECT,
        "fqn": fqn,
        "action": "upsert",
        "type": "schema",
        "body": {"dataSets": [{
            "name": "DataSet1",
            "type": "query",
            "query": 'SELECT "%s" AS Amount' % marker,
            "autoFillFields": False,
            "fields": [{"dataPath": "Amount"}],
        }]},
    })), "author the DCS of " + fqn)
    wait_for_project_ready()
    return fqn


@e2e_test(tool="search_in_dcs", kind="write-metadata")
def test_object_fqns_naming_one_template_excludes_its_sibling():
    """objectFqns is the address and its descendants: one of a report's two templates selects that template
    only - never its sibling, as the problems tools' owner widening would."""
    owner = "Report.E2EDcsTwoTemplates"
    main = _fqn_of(_seed_report("E2EDcsTwoTemplates", MARKER + "MAIN"))
    extra = _seed_owned_template(owner, "Extra", MARKER + "EXTRA")
    _poll_dcs_with(os.path.join("src", "Reports", "E2EDcsTwoTemplates", "Templates", "Extra"), MARKER + "EXTRA")
    assert main != extra, main
    both = _search(MARKER, outputMode="files", objectFqns=[owner])
    assert_ok(both, "objectFqns on the owner")
    assert set(_files_rows(both.text)) == {main, extra}, "the owner selects both templates:\n" + both.text
    for selected, sibling in ((main, extra), (extra, main)):
        one = _search(MARKER, outputMode="files", objectFqns=[selected])
        assert_ok(one, "objectFqns " + selected)
        assert set(_files_rows(one.text)) == {selected}, \
            "%s selects itself, not %s:\n%s" % (selected, sibling, one.text)
