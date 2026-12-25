"""Kinds of rename text matches, the default text policy and preview paging (#1632).

A catalog whose name is an ordinary word of the comments: by default the rename must replace the name
where a query or a type reads it, and leave the word alone. The disposable objects are restored through
the harness.
"""

from contextlib import contextmanager

from harness import (
    PROJECT,
    assert_contains,
    assert_not_contains,
    assert_ok,
    assert_tree_unchanged,
    call,
    e2e_test,
    module_address,
    module_file,
    poll_disk_contains,
    rename_call,
    reset_model,
    settle_or_fail,
    tree_snapshot,
)
from tools.test_rename_metadata_object import _frontmatter_value
from tools.test_rename_preview_job import _is_text, _rows, _settle


_TARGET = "E2E1632Stores"
_RENAMED = "E2E1632Shops"
_USER = "E2E1632User"
_PATH = module_file("CommonModules/%s/Module.bsl" % _USER, "CommonModule." + _USER, "Module")
_REFERENCE = "    X = Catalogs.%s.EmptyRef();" % _TARGET
_QUERY = "    |WHERE VALUE(Catalog.%s.EmptyRef) = Undefined\";" % _TARGET
_TYPE_COMMENT = "// Store - CatalogRef.%s - the target." % _TARGET
_WORD_COMMENTS = ["// %s the push token a device reports." % _TARGET,
                  "    // a field that %s a colour" % _TARGET.lower()]
_SOURCE = "\n".join([
    _WORD_COMMENTS[0], _TYPE_COMMENT, "Procedure Probe() Export", _REFERENCE,
    "    Q = New Query(\"SELECT 1 AS One", _QUERY, _WORD_COMMENTS[1], "EndProcedure", ""])


@contextmanager
def _seed_catalog():
    try:
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog." + _TARGET}),
                  "create the disposable catalog")
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + _USER,
                                           "commonModuleKind": "Server"}), "create the disposable user module")
        settle_or_fail("write the disposable user module")
        assert_ok(call("write_module_source", {
            "projectName": PROJECT, **module_address(_PATH), "mode": "create", "source": _SOURCE,
        }), "seed the user module")
        poll_disk_contains("src/" + _PATH, "EndProcedure", timeout=30,
                           ctx="the seeded module must be exported before preview")
        settle_or_fail("build the disposable rename fixture")
        yield
    finally:
        reset_model()


def _arguments(**options):
    return dict({"projectName": PROJECT, "objectFqn": "Catalog." + _TARGET, "newName": _RENAMED,
                 "maxResults": 0}, **options)


def _settled(**options):
    """A preview whose plan stands still and knows the seeded reference."""
    def preview():
        result = rename_call(_arguments(**options))
        assert_ok(result, "preview the disposable catalog")
        return result.text

    return _settle(preview, lambda text: any(
        row["kind"] == "reference" and "Catalogs." + _TARGET in row["source"] for row in _rows(text)))


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_default_replaces_the_name_in_a_query_and_leaves_the_ordinary_word_of_a_comment():
    with _seed_catalog():
        preview = _settled()
        kinds = {row["source"].strip("`").strip(): (row["kind"], row["default"])
                 for row in _rows(preview) if _is_text(row)}
        assert kinds[_TYPE_COMMENT] == ("text-qualified", "\u2705"), kinds
        assert kinds[_QUERY.strip()] == ("text-qualified", "\u2705"), kinds
        for comment in _WORD_COMMENTS:
            assert kinds[comment.strip()] == ("text-word", "\u274c"), kinds
        for key, value in (("textOccurrences", "qualified"), ("textQualified", "2"), ("textCode", "0"),
                           ("textWord", "2"), ("textLeftAlone", "2")):
            assert _frontmatter_value(preview, key) == value, "%s must be %s:\n%s" % (key, value, preview)
        assert_contains(preview, "> Left alone: 2 text match(es)", "the preview must name what it leaves alone")

        confirm = rename_call(_arguments(confirm=True))
        assert_ok(confirm, "confirm with the default text policy")
        assert_contains(confirm.text, "textReplaced: 2\n", "count the replaced text matches")
        assert_contains(confirm.text, "textLeftAlone: 2\n", "count the text matches left alone")
        assert_contains(confirm.text, "replaced 2 (text-qualified 2); left alone 2 (text-word 2)",
                        "name the kinds of both")
        disk = poll_disk_contains("src/" + _PATH, "Catalogs.%s.EmptyRef" % _RENAMED, timeout=30,
                                  ctx="the reference must be renamed")
        assert_contains(disk, _QUERY.replace(_TARGET, _RENAMED), "the query must name the renamed catalog")
        assert_contains(disk, _TYPE_COMMENT.replace(_TARGET, _RENAMED), "the type of a comment must follow")
        for comment in _WORD_COMMENTS:
            assert_contains(disk, comment, "an ordinary word of a comment must stay as it was")


@e2e_test(tool="rename_metadata_object", kind="write-metadata")
def test_preview_pages_cover_the_whole_plan_under_one_hash():
    with _seed_catalog():
        whole = _settled(textOccurrences="include")
        total = int(_frontmatter_value(whole, "totalChanges"))
        assert total >= 6, "the seed must need several pages: " + whole
        assert_not_contains(whole, "nextOffset:", "a whole plan has no next page")
        before = tree_snapshot()
        rows, offset = [], 0
        while offset is not None:
            page = rename_call(_arguments(textOccurrences="include", maxResults=2, offset=offset))
            assert_ok(page, "read the page at %d" % offset)
            assert _frontmatter_value(page.text, "contentHash") == _frontmatter_value(whole, "contentHash"), (
                "the hash must cover the plan, not the page")
            listed = _rows(page.text)
            assert len(listed) == min(2, total - offset), "a page lists maxResults rows:\n" + page.text
            rows.extend(listed)
            following = offset + len(listed)
            if following < total:
                assert_contains(page.text, "nextOffset: %d\n" % following, "the answer must say how to go on")
                offset = following
            else:
                assert_not_contains(page.text, "nextOffset:", "the last page has no next one")
                offset = None
        assert rows == _rows(whole), "the pages must list the plan once and in order"
        assert_tree_unchanged(before, "a preview is read-only")
