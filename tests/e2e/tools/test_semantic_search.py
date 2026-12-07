"""Core-only contract: the optional semantic-search provider is not installed."""
from harness import call, assert_error_quality, assert_no_diff, e2e_test, PROJECT

@e2e_test(tool="semantic_search", kind="read")
def test_optional_feature_not_installed():
    result = call("semantic_search", {"projectName": PROJECT, "query": "find methods"})
    assert result.is_error, result.text
    assert_error_quality(result.error_text(), names=["Semantic search is not installed"],
                         suggests=["Install", "EDT 2026.2+"])
    assert_no_diff()

@e2e_test(tool="semantic_search", kind="read")
def test_invalid_enum_is_actionable():
    result = call("semantic_search", {"projectName": PROJECT, "query": "q", "visibility": "wrong"})
    assert result.is_error, result.text
    assert_error_quality(result.error_text(), names=["visibility", "wrong"], suggests=["use one of"])
    assert_no_diff()
