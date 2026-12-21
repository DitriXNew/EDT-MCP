"""
e2e tests for write_module_source block edits (#1430).

Whole-module overwrite is off by default, so a module that holds code changes in blocks: line modes
(replaceLines / insertLines / deleteLines, 1-based lines of the module as read, under expectedHash), and an
``edits`` array of several block edits of one module applied as one write. A text or line edit stays inside
one method or outside all methods; searchReplace's oldSource is capped. Every accepted edit is proven by the
exact bytes on disk plus a read-back; every refusal by the module read back unchanged.

Fixture target: CommonModule.OK, blank in the committed baseline; the harness resets it before each test.
"""

import json
import re

from harness import (
    call, assert_ok, assert_error, assert_error_quality, assert_contains, assert_not_contains,
    assert_diff_contains, e2e_test, read_disk, module_file, module_address, rewrite_module, E2EAssertion, PROJECT,
    _post,
)

MODULE = module_file("CommonModules/OK/Module.bsl", "CommonModule.OK", "Module")
ADDRESS = {"projectName": PROJECT, **module_address(MODULE)}
_HASH_RE = re.compile(r'contentHash:\s*"?([0-9a-f]{16})"?')

SEED = ("Var Counter;\n"
        "\n"
        "Procedure A()\n"
        "\tValue = 1;\n"
        "EndProcedure\n"
        "\n"
        "Function B()\n"
        "\tReturn 2;\n"
        "EndFunction\n")

RU_SEED = ("\u041f\u0435\u0440\u0435\u043c \u0421\u0447\u0435\u0442\u0447\u0438\u043a;\n"
           "\n"
           "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u0410()\n"
           "\t\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 1; // \u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n"
           "\t\u0422\u0435\u043a\u0441\u0442 = \"\u0412\u042b\u0411\u0420\u0410\u0422\u042c\n"
           "\t|\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u041a\u0410\u041a \u041f\";\n"
           "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b\n"
           "\n"
           "\u0424\u0443\u043d\u043a\u0446\u0438\u044f \u0411()\n"
           "\t\u0412\u043e\u0437\u0432\u0440\u0430\u0442 2;\n"
           "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n")


def _seed(source=SEED):
    assert_ok(call("write_module_source", {**ADDRESS, "mode": "create", "source": source}), "seed the blank module")
    _assert_disk(source, "the seed reached disk")
    return _hash()


def _hash():
    read = call("read_module_source", ADDRESS)
    assert_ok(read, "read the module for its contentHash")
    match = _HASH_RE.search(read.text or "")
    if not match:
        raise E2EAssertion("read_module_source answered no contentHash:\n%s" % (read.text or "")[:300])
    return match.group(1)


def _disk():
    return read_disk("src/" + MODULE).lstrip("\ufeff").replace("\r\n", "\n")


def _assert_disk(expected, ctx):
    actual = _disk()
    if actual != expected:
        raise E2EAssertion("%s\nexpected: %r\nactual:   %r" % (ctx, expected, actual))


def _refused(arguments, ctx, names=(), suggests=()):
    """The write is refused with an actionable error and the module is left byte for byte."""
    before = _disk()
    err = assert_error(call("write_module_source", {**ADDRESS, **arguments}), ctx)
    assert_error_quality(err, names=list(names), suggests=list(suggests), ctx=ctx)
    if _disk() != before:
        raise E2EAssertion("%s: a refused write changed the module" % ctx)
    return err


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_edits_apply_several_block_edits_as_one_write():
    token = _seed()
    edits = [
        {"mode": "replaceLines", "startLine": 8, "endLine": 8, "source": "\tReturn 3;"},
        {"mode": "searchReplace", "oldSource": "Value = 1;", "source": "Value = 5;"},
        {"mode": "insertLines", "afterLine": 1, "source": "Var Total;"},
        {"mode": "append", "source": "\nProcedure C()\nEndProcedure\n"},
    ]
    r = call("write_module_source", {**ADDRESS, "expectedHash": token, "edits": edits})
    assert_ok(r, "a batch of four block edits")
    _assert_disk("Var Counter;\nVar Total;\n\nProcedure A()\n\tValue = 5;\nEndProcedure\n\n"
                 "Function B()\n\tReturn 3;\nEndFunction\n\nProcedure C()\nEndProcedure\n",
                 "every edit landed at its position in the module as read")
    assert_contains(r.text, "\nmode: edits\n", "the answer names the batch mode")
    assert_contains(r.text, "0 replaceLines: lines 8-8 -> 9-9", "the answer maps each edit to its new lines")
    assert_contains(r.text, "2 insertLines: inserted after line 1 -> 2-2", "an insertion is reported by its anchor")
    read = call("read_module_source", ADDRESS)
    assert_ok(read, "read-back after the batch")
    assert_contains(read.text, "Return 3;", "the model serves the batch result")
    assert_diff_contains("Var Total;", "the batch reached the git diff")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_line_modes_reach_the_first_and_the_last_line():
    token = _seed()
    r = call("write_module_source", {**ADDRESS, "mode": "insertLines", "afterLine": 0,
                                     "source": "// header", "expectedHash": token})
    assert_ok(r, "insertLines at the top")
    _assert_disk("// header\n" + SEED, "afterLine 0 inserts above the first line")
    r = call("write_module_source", {**ADDRESS, "mode": "deleteLines", "startLine": 1, "endLine": 1,
                                     "expectedHash": _hash()})
    assert_ok(r, "deleteLines of the first line")
    _assert_disk(SEED, "the first line was deleted")
    r = call("write_module_source", {**ADDRESS, "mode": "replaceLines", "startLine": 9, "endLine": 9,
                                     "source": "EndFunction // B", "expectedHash": _hash()})
    assert_ok(r, "replaceLines of the last line")
    _assert_disk(SEED.replace("EndFunction\n", "EndFunction // B\n"), "the last line was replaced")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_failing_edit_writes_nothing_and_names_its_index():
    token = _seed()
    _refused({"expectedHash": token, "edits": [
        {"mode": "replaceLines", "startLine": 4, "endLine": 4, "source": "\tValue = 7;"},
        {"mode": "replaceMethod", "methodName": "Missing", "source": "Procedure Missing()\nEndProcedure\n"},
    ]}, "a batch whose second edit fails", names=["edits[1]", "Missing"])
    _refused({"expectedHash": token, "edits": [
        {"mode": "replaceLines", "startLine": 4, "endLine": 4, "source": "\tValue = 7;"},
        {"mode": "searchReplace", "oldSource": "Value = 1;", "source": "Value = 8;"},
    ]}, "two edits of the same line", names=["edits[0]", "edits[1]", "overlap"])
    _refused({"edits": [{"mode": "append", "source": "// x\n"}]}, "edits without expectedHash",
             names=["expectedHash"], suggests=["read_module_source"])


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_an_edit_across_a_method_boundary_is_refused_in_both_dialects():
    token = _seed()
    _refused({"mode": "searchReplace", "expectedHash": token,
              "oldSource": "\tValue = 1;\nEndProcedure\n\nFunction B()\n\tReturn 2;",
              "source": "\tValue = 1;\n\tReturn 2;"},
             "a searchReplace that spans two methods", names=["crosses the boundary of method A, B"],
             suggests=["deleteMethods", "replaceMethod"])
    _refused({"mode": "replaceLines", "startLine": 2, "endLine": 2, "expectedHash": token,
              "source": "Procedure Extra()\nEndProcedure"},
             "a line edit that adds a method", names=["adds Procedure extra"], suggests=["insertBefore", "append"])
    # Keywords inside a comment, a string literal and a query text are not declarations.
    token = _seed_ru()
    r = call("write_module_source", {**ADDRESS, "mode": "replaceLines", "startLine": 4, "endLine": 6,
                                     "expectedHash": token,
                                     "source": "\t\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u0435 = 2; "
                                               "// \u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b"})
    assert_ok(r, "a Russian line edit inside one method, over keyword-looking text")
    assert_not_contains(_disk(), "\u0412\u042b\u0411\u0420\u0410\u0422\u042c", "the query text was replaced")
    _refused({"mode": "replaceLines", "startLine": 2, "endLine": 2, "expectedHash": _hash(),
              "source": "\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430 \u041b\u0438\u0448\u043d\u044f\u044f()\n"
                        "\u041a\u043e\u043d\u0435\u0446\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u044b"},
             "a Russian line edit that adds a method", names=["method declarations"], suggests=["append"])


def _seed_ru():
    assert_ok(rewrite_module(module_address(MODULE), RU_SEED), "seed the Russian module")
    _assert_disk(RU_SEED, "the Russian seed reached disk")
    return _hash()


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_long_old_source_is_refused_naming_replace_lines():
    token = _seed()
    _refused({"mode": "searchReplace", "expectedHash": token, "oldSource": "Value = 1;" + " " * 500,
              "source": "Value = 2;"}, "a 510-character oldSource", names=["500"], suggests=["replaceLines"])


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_create_writes_only_a_blank_module():
    _seed()
    _refused({"mode": "create", "source": "// clobber\n"}, "create over code",
             names=["already holds code"], suggests=["edits", "expectedHash"])


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_a_batch_empties_a_module():
    token = _seed()
    r = call("write_module_source", {**ADDRESS, "expectedHash": token, "edits": [
        {"mode": "deleteMethods", "methodNames": ["A", "B"]},
        {"mode": "deleteLines", "startLine": 1, "endLine": 1},
    ]})
    assert_ok(r, "delete every method and the remaining lines in one call")
    if _disk().strip():
        raise E2EAssertion("the module is not blank: %r" % _disk())
    assert_ok(call("write_module_source", {**ADDRESS, "mode": "create", "source": "// rewritten\n"}),
              "create writes the emptied module")
    _assert_disk("// rewritten\n", "the emptied module was written again")


@e2e_test(tool="write_module_source", kind="read")
def test_the_default_schema_offers_blocks_not_whole_module_overwrite():
    listed = call("get_tool_guide", {"toolName": "write_module_source"})
    assert_ok(listed, "the write tool's guide")
    assert_contains(listed.text, "replaceLines", "the guide teaches the line modes")
    assert_contains(listed.text, "edits", "the guide teaches the batch")
    schema = _write_schema()
    properties = schema.get("properties", {})
    if "replace" in properties.get("mode", {}).get("enum", []):
        raise E2EAssertion("mode=replace is offered while whole-module overwrite is off: %s"
                           % json.dumps(properties.get("mode"))[:400])
    for name in ("startLine", "endLine", "afterLine", "edits"):
        if name not in properties:
            raise E2EAssertion("the schema lacks %s: %s" % (name, sorted(properties)))
    for retired in ("overwrite", "expectedSource"):
        if retired in properties:
            raise E2EAssertion("the deprecated %s is offered while whole-module overwrite is off" % retired)


def _write_schema():
    params = {}
    while True:
        page = _post("tools/list", params).get("result", {})
        for tool in page.get("tools", []) or []:
            if tool.get("name") == "write_module_source":
                return tool.get("inputSchema", {})
        if not page.get("nextCursor"):
            raise E2EAssertion("tools/list has no write_module_source")
        params = {"cursor": page["nextCursor"]}
