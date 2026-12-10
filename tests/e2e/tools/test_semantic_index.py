"""Core-only contract: the optional semantic-search provider is not installed."""
import os
from harness import call, assert_error_quality, assert_no_diff, assert_ok, e2e_test

@e2e_test(tool="semantic_index", kind="read")
def test_optional_feature_not_installed():
    result = call("semantic_index", {"action": "status"})
    if os.environ.get("EDT_MCP_SEMANTIC_FIXTURE_E2E") == "1" or os.environ.get("EDT_MCP_SEMANTIC_NO_FOLDERS_E2E") == "1":
        assert_ok(result, "optional semantic index status")
        assert "# Semantic index" in result.text, result.text
        assert "Index:" in result.text, result.text
        assert "semantic\\_index" not in result.text, result.text
    else:
        assert result.is_error, result.text
        assert_error_quality(result.error_text(), names=["Semantic search is not installed"],
                             suggests=["Install", "EDT 2026.2+"])
    assert_no_diff()

@e2e_test(tool="semantic_index", kind="read")
def test_invalid_enum_is_actionable():
    result = call("semantic_index", {"action": "wrong"})
    assert result.is_error, result.text
    assert_error_quality(result.error_text(), names=["action", "wrong"], suggests=["must be one of"])
    assert_no_diff()
