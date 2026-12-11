"""Wire contracts for core-only, unconfigured and configured semantic search.

For the configured fixture run, launch EDT headless with provider=none and
DOC_DIRS / TEST_DIRS pointing to tests/fixtures/semantic-search/{documentation,tests},
then set EDT_MCP_SEMANTIC_FIXTURE_E2E=1 on the runner. The configured case starts and awaits its own index.
Run only this tool file with --filter semantic_search in those optional-feature modes.
No folder path is sent through MCP.
"""
import os
import re
import time

from harness import call, assert_error_quality, assert_no_diff, assert_ok, e2e_test, PROJECT, E2ESkip


@e2e_test(tool="semantic_search", kind="read")
def test_optional_feature_not_installed():
    if os.environ.get("EDT_MCP_SEMANTIC_FIXTURE_E2E") == "1" or os.environ.get("EDT_MCP_SEMANTIC_NO_FOLDERS_E2E") == "1":
        raise E2ESkip("core-only contract; optional-feature mode explicitly selected")
    result = call("semantic_search", {"query": "find methods"})
    assert result.is_error, result.text
    assert_error_quality(result.error_text(), names=["Semantic search is not installed"],
                         suggests=["Install", "EDT 2026.2+"])
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_invalid_enum_is_actionable():
    for param, value in (("visibility", "wrong"), ("sources", ["wrong"])):
        result = call("semantic_search", {"query": "q", param: value})
        assert result.is_error, result.text
        assert_error_quality(result.error_text(), names=[param, "wrong"], suggests=["must be one of"])
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_invalid_top_is_actionable():
    for value in (0, 101):
        result = call("semantic_search", {"query": "q", "top": value})
        assert result.is_error, result.text
        assert_error_quality(result.error_text(), names=["top", str(value)], suggests=["1..100"])
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_invalid_hybrid_flag_is_actionable():
    result = call("semantic_search", {"query": "q", "hybrid": "maybe"})
    assert result.is_error, result.text
    assert_error_quality(result.error_text(), names=["hybrid", "maybe"])
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_comma_separated_enums_and_boolean_alias_reach_provider_lookup():
    result = call("semantic_search", {
        "query": "q", "sources": "methods,tests",
        "moduleKinds": "common,form", "includeDeprecated": "yes", "hybrid": True,
    })
    if os.environ.get("EDT_MCP_SEMANTIC_FIXTURE_E2E") == "1" or os.environ.get("EDT_MCP_SEMANTIC_NO_FOLDERS_E2E") == "1":
        assert_ok(result, "optional-feature search")
        assert "**Found:**" in result.text, result.text
    else:
        assert result.is_error, result.text
        assert "Semantic search is not installed" in result.error_text(), result.text
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_no_documentation_folders():
    if os.environ.get("EDT_MCP_SEMANTIC_NO_FOLDERS_E2E") != "1":
        raise E2ESkip("requires optional feature with empty folder preferences and EDT_MCP_SEMANTIC_NO_FOLDERS_E2E=1")
    result = call("semantic_search", {"query": "q", "sources": ["documentation"]})
    assert_ok(result, "documentation-only query without configured folders")
    assert "no documentation folders configured" in result.text, result.text
    assert "**Found:** 0" in result.text, result.text
    assert_no_diff()


@e2e_test(tool="semantic_search", kind="read")
def test_configured_folders_and_method_only_filters():
    if os.environ.get("EDT_MCP_SEMANTIC_FIXTURE_E2E") != "1":
        raise E2ESkip("requires indexed tests/fixtures/semantic-search folders and EDT_MCP_SEMANTIC_FIXTURE_E2E=1")
    start = call("semantic_index", {"action": "start"})
    assert_ok(start, "start semantic fixture index")
    match = re.search(r"\*\*jobId:\*\* `([^`]+)`", start.text)
    assert match, start.text
    deadline = time.monotonic() + 500
    while True:
        status = call("get_job_status", {"jobId": match.group(1), "waitSeconds": 30})
        assert_ok(status, "poll semantic fixture index")
        if status.text.startswith("# Background job: done"):
            break
        assert status.text.startswith("# Background job: running") and time.monotonic() < deadline, status.text
    base = {"query": "quartzfication", "moduleKinds": ["form"],
            "visibility": "internalApi", "includeDeprecated": False}
    for source, filename, title, excerpt in (
        ("documentation", "guide.md", "Indexing acceptance", "quartzfication workflow checks inventory"),
        ("tests", "acceptance.feature", "Quartzfication workflow", "quartzfication checks every warehouse"),
    ):
        result = call("semantic_search", {**base, "sources": [source]})
        assert_ok(result, source)
        assert "**Found:** 1" in result.text, result.text
        rows = [line for line in result.text.splitlines() if line.startswith("| " + source + " |") and filename in line]
        assert len(rows) == 1, result.text
        assert title in rows[0] and excerpt in rows[0], rows[0]
        if "Dense (KNN)" in result.text:
            assert "KNN score:" in rows[0], rows[0]
        if "the query model is starting" in result.text:
            assert result.text.startswith("Ranking: keyword-only for this call"), result.text
        assert ("1-2" if source == "documentation" else "4-9") in rows[0], rows[0]
        if source == "tests":
            assert "@smoke" in rows[0], rows[0]
            assert "Given an inventory" not in rows[0], rows[0]
        unrestricted = call("semantic_search", {**base, "sources": [source], "projects": []})
        assert_ok(unrestricted, "empty projects means all")
        assert "**Found:** 1" in unrestricted.text, unrestricted.text
        for projects in ([PROJECT], PROJECT):
            filtered = call("semantic_search", {**base, "sources": [source], "projects": projects})
            assert_ok(filtered, f"project-filtered external folder search ({projects!r})")
            assert "**Found:** 0" in filtered.text, filtered.text
    unknown = call("semantic_search", {"query": "q", "projects": ["__unknown_semantic_project__"]})
    assert unknown.is_error, unknown.text
    assert "__unknown_semantic_project__" in unknown.error_text() and PROJECT in unknown.error_text(), unknown.text
    assert_no_diff()
