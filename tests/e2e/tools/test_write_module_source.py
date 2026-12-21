"""
e2e tests for write_module_source (kind: write).

EXEMPLAR — write tool. Covers all six write modes with the effect proven the
strongest way per mode, plus the negative matrix:
  * append       -> on-disk git diff + read_module_source read-back.
  * replace      -> on-disk git diff + read-back (needs overwrite over the
                    empty-but-existing OK module; the lost-update guard otherwise
                    rejects a blind full replace — see the reject test).
  * searchReplace-> seed content, swap a unique fragment, prove the swap by disk
                    diff + read-back (old value gone, surrounding code intact).
  * negatives    -> rejected write must not touch disk; missing required param;
                    stale searchReplace (oldSource absent); blind replace without
                    a precondition — each with an error-quality assertion.

Fixture target: CommonModule.OK (its file CommonModules/OK/Module.bsl is empty in the
committed baseline). Modules are addressed by fqn + moduleType (moduleType omitted for a
single-kind owner); answers name the module by that pair, never by a file.
The orchestrator resets the fixture before every test, so each starts empty.

ADOPTED OBJECTS (#711, at the end): a write into the module of an object adopted into the
extension fixture records that module's state Extended in the owner's .mdo, proven on disk; a
Checked state and a root without its extension block are left as they are, and the write answers
a success that names them; the extension's own modules and base modules stay untouched.
"""

import json
import os
import re
import shutil
import tempfile
import time

from harness import (
    clean_call,
    export_call, export_output_settled,
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_not_contains,
    assert_diff_contains, assert_diff_paths, assert_no_diff, e2e_test, settle_or_fail,
    calls_aborted, read_disk, PROJECT_DIR, PROJECT_REL,
    poll_disk_contains_all, read_fixture_file, restore_extension_fixture,
    E2EAssertion, E2ECallTimeout, E2ESkip, PROJECT, REPO_ROOT, TESTS_PROJECT, TESTS_PROJECT_REL,
    module_address,
    module_file,
    rooted,
)

# The target module: its file for the disk checks, its address for the calls.
MODULE = module_file("CommonModules/OK/Module.bsl", "CommonModule.OK", "Module")
FQN = "CommonModule.OK"


def _syntax_errors_rows(result):
    match = re.search(r"^syntaxErrors: (.*)$", result.text or "", re.MULTILINE)
    if not match:
        raise E2EAssertion("missing synchronous syntaxErrors report:\n" + (result.text or ""))
    rows = json.loads(match.group(1))
    if not isinstance(rows, list):
        raise E2EAssertion("syntaxErrors must be a list of position objects: %r" % rows)
    for row in rows:
        if set(row) != {"line", "column", "message"}:
            raise E2EAssertion("unexpected syntax error shape: %r" % row)
        if row["line"] < 1 or row["column"] < 1 or not row["message"]:
            raise E2EAssertion("invalid syntax error position/message: %r" % row)
    return rows


def _syntax_errors_replace(source, selection=None, **extra):
    args = {"projectName": PROJECT, "fqn": FQN, "mode": "replace", "overwrite": True,
            "source": source, "awaitMarkers": False, "rejectOnNewMarkers": "none"}
    if selection is not None:
        args["syntaxErrors"] = selection
    args.update(extra)
    result = call("write_module_source", args)
    assert_ok(result, "write module for synchronous parser report")
    _assert_module_disk_text(source, "synchronous syntax diagnostics keep the actual write")
    return result


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_searchreplace_reports_expression_error_both_dialects():
    for start, statement, end in (
        ("Function Double(Amount)", "Return Amount * 2;", "EndFunction"),
        ("\u0424\u0443\u043d\u043a\u0446\u0438\u044f \u0423\u0434\u0432\u043e\u0438\u0442\u044c(\u041a\u043e\u043b\u0438\u0447\u0435\u0441\u0442\u0432\u043e)",
         "\u0412\u043e\u0437\u0432\u0440\u0430\u0442 \u041a\u043e\u043b\u0438\u0447\u0435\u0441\u0442\u0432\u043e * 2;",
         "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438"),
    ):
        valid = start + "\n    " + statement + "\n" + end + "\n"
        seeded = _syntax_errors_replace(valid, "none")
        bad_statement = statement.replace("* 2;", "* ;")
        result = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                      "mode": "searchReplace", "oldSource": statement, "source": bad_statement,
                      "expectedHash": _HASH_RE.search(seeded.text).group(1),
                      "awaitMarkers": False, "rejectOnNewMarkers": "none"})
        assert_ok(result, "an expression syntax error is reported without blocking the write")
        _assert_module_disk_text(valid.replace(statement, bad_statement), "bad expression persisted")
        rows = _syntax_errors_rows(result)
        if len(rows) != 1 or rows[0]["line"] != 2 or rows[0]["column"] != 5 + bad_statement.index(";"):
            raise E2EAssertion("expected one parser error at the semicolon: %r" % rows)
        assert_contains(result.text, "1 new syntax error", "the new parser error is a warning")
        assert_contains(result.text, "syntaxCheckScope: block balance and repeated method names only",
                        "legacy syntaxCheck does not claim full syntax validity")
        assert_diff_contains(bad_statement, "bad expression is visible in the git diff")
        assert_contains(_read_module_text(), bad_statement, "read-back confirms the written error")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_old_shifted_error_is_empty_in_new_and_present_in_all():
    broken = "Function Double(Amount)\n    Return Amount * ;\nEndFunction\n"
    _syntax_errors_replace(broken, "none")
    shifted = "// shift one\n// shift two\n" + broken
    result = _syntax_errors_replace(shifted)
    if _syntax_errors_rows(result) != []:
        raise E2EAssertion("a shifted old error was incorrectly counted as new")
    assert_not_contains(result.text, "new syntax errors", "no false warning for a line shift")
    result = _syntax_errors_replace(shifted + "// unrelated edit\n", "all")
    rows = _syntax_errors_rows(result)
    if len(rows) != 1 or rows[0]["line"] != 4:
        raise E2EAssertion("all must return the shifted old error on line 4: %r" % rows)
    assert_contains(result.text, "1 syntax error in the module", "all does not claim old errors are new")
    assert_diff_contains("// unrelated edit", "unrelated edit was actually written")
    assert_contains(_read_module_text(), "Return Amount * ;", "the pre-existing error is still present")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_second_identical_occurrence_is_new():
    line = "    Return Amount * ;\n"
    _syntax_errors_replace("Function Double(Amount)\n" + line + "EndFunction\n", "none")
    result = _syntax_errors_replace("Function Double(Amount)\n" + line + line + "EndFunction\n")
    rows = _syntax_errors_rows(result)
    if len(rows) != 1 or rows[0]["line"] != 3:
        raise E2EAssertion("only the second identical occurrence is new: %r" % rows)
    assert_diff_contains("Return Amount * ;", "the invalid statements are persisted")
    if _read_module_text().count("Return Amount * ;") != 2:
        raise E2EAssertion("both invalid statements must be readable")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_fixed_error_disappears_from_new():
    broken = "Function Double(Amount)\n    Return Amount * ;\nEndFunction\n"
    _syntax_errors_replace(broken, "none")
    result = _syntax_errors_replace(broken.replace("* ;", "* 2;"))
    if _syntax_errors_rows(result) != []:
        raise E2EAssertion("a fixed syntax error must not be returned")
    assert_diff_contains("Return Amount * 2;", "the fix was persisted")
    assert_not_contains(_read_module_text(), "Return Amount * ;", "the broken expression is gone")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_none_omits_report_and_explicitly_says_not_checked():
    result = _syntax_errors_replace("Function Double(Amount)\nReturn Amount * ;\nEndFunction\n", "none")
    assert_not_contains(result.text, "syntaxErrors:", "none omits the parser error field")
    assert_contains(result.text, "syntaxParser: notChecked", "none explicitly skips the parser")
    assert_contains(result.text, "syntaxCheckScope: block balance and repeated method names only",
                    "the response states the narrow guard scope")
    assert_diff_contains("Return Amount * ;", "opt-out still writes the supplied code")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_skip_block_checks_still_reports_parser_errors():
    result = _syntax_errors_replace("Function Double(Amount)\nReturn Amount * ;\nEndFunction\n",
                                   "all", skipSyntaxCheck=True)
    if len(_syntax_errors_rows(result)) != 1:
        raise E2EAssertion("skipSyntaxCheck must not skip the independent parser report")
    assert_contains(result.text, "syntaxCheck: skipped", "text guards were skipped")
    assert_contains(result.text, "syntaxParser: checked", "the parser was checked")
    assert_diff_contains("Return Amount * ;", "the invalid expression was written")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_syntax_errors_parser_does_not_report_semantic_errors():
    result = _syntax_errors_replace("Procedure Work()\nMissingSymbol.UnknownMethod();\nEndProcedure\n", "all")
    if _syntax_errors_rows(result) != []:
        raise E2EAssertion("unresolved references are semantic errors, outside this parser report")
    assert_diff_contains("MissingSymbol.UnknownMethod();", "semantic-only error was written")


@e2e_test(tool="write_module_source", kind="write")
def test_syntax_errors_invalid_enum_refuses_without_mutation():
    for value in ("old", "ALL", ""):
        result = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                      "mode": "append", "source": "// must not land\n", "syntaxErrors": value,
                      "awaitMarkers": False, "rejectOnNewMarkers": "none"})
        error = assert_error(result, "invalid syntaxErrors enum")
        assert_error_quality(error, names=["syntaxErrors", value], suggests=["new", "all", "none"])
        assert_no_diff()

# The opaque revision token read_module_source / read_method_source emit in their
# YAML frontmatter (16 lowercase hex chars, possibly double-quoted by the YAML escaper).
_HASH_RE = re.compile(r'contentHash:\s*"?([0-9a-f]{16})"?')


def _read_content_hash(module=MODULE):
    """Read the module and return its frontmatter contentHash token (or fail)."""
    src = call("read_module_source", {"projectName": PROJECT, **module_address(module)})
    assert_ok(src, "read for contentHash")
    m = _HASH_RE.search(src.text or "")
    if not m:
        from harness import E2EAssertion
        raise E2EAssertion("read_module_source did not emit a contentHash:\n%s" % (src.text or "")[:300])
    return m.group(1)


def _read_module_text(module=MODULE):
    """Read the complete module response for exact before/after comparisons."""
    src = call("read_module_source", {"projectName": PROJECT, **module_address(module)})
    assert_ok(src, "read complete module")
    return src.text or ""


def _assert_readback_unchanged(before, context):
    after = _read_module_text()
    if after != before:
        raise E2EAssertion("%s changed the module despite being rejected\nbefore:\n%s\nafter:\n%s"
                           % (context, before[:500], after[:500]))


def _assert_module_disk_text(expected, context):
    actual = read_disk("src/" + MODULE)
    # The module keeps its BOM; it is not part of the BSL text being compared.
    if actual.startswith("\ufeff"):
        actual = actual[1:]
    if actual != expected:
        raise E2EAssertion("%s: unexpected saved module\nexpected: %r\nactual: %r"
                           % (context, expected, actual))


def _assert_order(text, parts, context):
    previous = -1
    for part in parts:
        current = text.find(part, previous + 1)
        if current < 0:
            raise E2EAssertion("%s: missing %r in read-back\n%s" % (context, part, text[:800]))
        if current <= previous:
            raise E2EAssertion("%s: %r is out of order\n%s" % (context, part, text[:800]))
        previous = current


_TARGETED_SEED = (
    "Procedure First() Export\n"
    "EndProcedure\n\n"
    "// anchor documentation\n"
    "&AtServer\n"
    "Procedure Target() Export\n"
    "\tEndProcedureResult = 1;\n"
    "\tValue = 1;\n"
    "EndProcedure\n\n"
    "Function Last() Export\n"
    "\tReturn 3;\n"
    "EndFunction\n"
)


def _seed_targeted(source=_TARGETED_SEED):
    seeded = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": source, "overwrite": True,
    })
    assert_ok(seeded, "seed method-targeted module")
    return _read_content_hash()


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_append_lands_on_disk():
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "append", "source": "// e2e_probe_append\n",
    })
    assert_ok(r, "append happy path")
    # On-disk truth: the new line must be in the .bsl file on disk (git sees it).
    assert_diff_contains("// e2e_probe_append", "append must persist to the .bsl on disk")
    # Read-back: the model now serves the appended line too.
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after append")
    assert_contains(src.text, "// e2e_probe_append", "read-back shows the appended line")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_overlapping_region_and_if_is_written_with_a_warning():
    # The platform accepts the overlap, so the write goes through; EDT's parser does not.
    head = "#Область А\n#Если Сервер Тогда\nПроцедура П1() Экспорт\nКонецПроцедуры\n"
    overlap = head + "#КонецОбласти\nПроцедура П2() Экспорт\nКонецПроцедуры\n#КонецЕсли\n"
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                     "mode": "replace", "source": overlap, "overwrite": True})
    assert_ok(r, "an overlap the platform accepts is written")
    assert_contains(r.text, "#КонецОбласти at line 5", "the warning names the closing directive and its line")
    assert_contains(r.text, "opened at line 2", "and the still-open block")
    assert_contains(r.text, "EDT cannot parse", "and what EDT does with it")
    nested = head + "#КонецЕсли\n#КонецОбласти\nПроцедура П2() Экспорт\nКонецПроцедуры\n"
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                     "mode": "replace", "source": nested, "overwrite": True})
    assert_ok(r, "nested directives are written")
    assert_not_contains(r.text, "EDT cannot parse", "nested blocks carry no warning")


@e2e_test(tool="write_module_source", kind="write")
def test_missing_projectname_errors_clearly_and_no_write():
    r = call("write_module_source", {
        "fqn": FQN, "mode": "append", "source": "// x\n",
    })
    err = assert_error(r, "missing required projectName")
    assert_error_quality(err, names=["projectName"], ctx="missing projectName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


def _job_id(text):
    ids = [line[len("jobId: "):].strip().strip('"') for line in (text or "").splitlines()
           if line.startswith("jobId: ")]
    return ids[0] if len(ids) == 1 else None


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_wait_seconds_zero_hands_the_full_answer_to_get_job_status():
    """#1341: a write that outlives waitSeconds answers with a jobId; get_job_status delivers the full answer."""
    for attempt in range(1, 4):
        probe = "// e2e_probe_job_%d" % attempt
        r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "append",
                                         "source": probe + "\n", "waitSeconds": 0})
        assert_ok(r, "a write in job mode is accepted")
        job_id = _job_id(r.text)
        if job_id is None:
            # Finished before the first look: the inline answer is the normal one; try again for the hand-off.
            assert_contains(r.text, "status: success", "an inline answer is the normal success")
            continue
        assert_contains(r.text, "status: running", "pending answer carries the running state")
        assert_contains(r.text, "get_job_status", "pending answer says how to get the result")
        for _ in range(10):
            polled = call("get_job_status", {"jobId": job_id, "waitSeconds": 20})
            assert_ok(polled, "poll the write job")
            if polled.text.startswith("# Background job: done"):
                break
            assert_contains(polled.text, "# Background job: running", "no failed or cancelled write job")
        else:
            raise E2EAssertion("write_module_source job did not finish: " + polled.text)
        assert_contains(polled.text, "## Result", "the finished job keeps the write's answer")
        assert_contains(polled.text, "tool: write_module_source", "the answer is the tool's own")
        assert_contains(polled.text, "status: success", "the polled answer is the success")
        assert_contains(polled.text, "contentHash: ", "the polled answer carries the written revision")
        assert_contains(polled.text, "markerCount: ", "the polled answer carries the module's markers")
        assert_diff_contains(probe, "the write the job reported landed on disk")
        return
    raise E2EAssertion("every attempt finished inline: the jobId hand-off was not observed")


@e2e_test(tool="write_module_source", kind="write")
def test_invalid_wait_seconds_is_refused_and_nothing_is_written():
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "append",
                                     "source": "// e2e_probe_wait\n", "waitSeconds": 46})
    err = assert_error(r, "waitSeconds out of range")
    assert_error_quality(err, names=["waitSeconds"], ctx="the refusal names the parameter and its range")
    assert_contains(r.text, "0 to 45", "the refusal states the range")
    assert_no_diff("a refused waitSeconds writes nothing")


def _own_module_absolute(separator):
    return os.path.join(PROJECT_DIR, "src", *MODULE.split("/")).replace(os.sep, separator)


@e2e_test(tool="write_module_source", kind="write")
def test_refuses_paths_in_place_of_a_module_address():
    # Modules are named by address only. The retired path arguments are refused naming the address to
    # pass, and a path, URI or stream spelled as fqn / fromFqn is no address; nothing lands on disk.
    path_forms = [
        _own_module_absolute("/"),
        _own_module_absolute("\\"),
        "C:/no/such/dir/Module.bsl",
        "/" + MODULE,
        r"\\192.0.2.1\share\Module.bsl",
        "//192.0.2.1/share/Module.bsl",
        r"\\?\C:\no\such\Module.bsl",
        r"\\.\pipe\e2e.bsl",
        "file:///" + _own_module_absolute("/"),
        MODULE + ":e2e_stream.bsl",
        "CommonModules/../CommonModules/OK/Module.bsl",
        MODULE,
    ]
    for retired, kept in (("modulePath", {}), ("fromModulePath", {"fqn": FQN, "methodNames": ["Demo"]}),
                          ("objectName", {}), ("formName", {"fqn": "Catalog.Catalog"}),
                          ("commandName", {"fqn": "Catalog.Catalog"})):
        value = "ItemForm" if retired in ("formName", "commandName") else (
            "CommonModule.OK" if retired == "objectName" else MODULE)
        r = call("write_module_source", {"projectName": PROJECT, retired: value, "mode": "append",
                                         "source": "// e2e_probe_address\n", **kept})
        err = assert_error(r, "the retired %s is refused" % retired)
        assert_error_quality(err, names=[retired], suggests=["fqn"],
                             ctx="a retired argument is refused naming the address to pass")
    for form in path_forms:
        r = call("write_module_source", {"projectName": PROJECT, "fqn": form, "mode": "append",
                                         "source": "// e2e_probe_address\n"})
        err = assert_error(r, "a path spelled as fqn %r is refused" % form)
        assert_error_quality(err, suggests=["CommonModule"], ctx="a path is no module address")
    for form in (_own_module_absolute("/"), r"\\192.0.2.1\share\Module.bsl", "/" + MODULE):
        r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "append",
                                         "fromFqn": form, "methodNames": ["Demo"]})
        err = assert_error(r, "a path spelled as fromFqn %r is refused" % form)
        assert_error_quality(err, suggests=["CommonModule"], ctx="a path is no copy-source address")
    stray = os.path.join(PROJECT_DIR, "src", "CommonModules", "OK", "Module.bsl:e2e_stream.bsl")
    if os.path.exists(stray) or os.path.exists(os.path.join(PROJECT_DIR, "src", "e2e_stream.bsl")):
        raise E2EAssertion("a refused address left a file under src: " + stray)
    assert_no_diff("refused module addresses write nothing")


@e2e_test(tool="write_module_source", kind="write")
def test_module_address_refusals_write_nothing():
    """An unknown owner, a multi-kind owner without moduleType, a foreign kind and an owner without
    modules are refused naming what is wrong; nothing lands on disk."""
    for address, names, suggests in (
            ({"fqn": "CommonModule.E2ENoSuchModule"}, ["CommonModule.E2ENoSuchModule"], ["get_metadata_objects"]),
            ({"fqn": "Catalog.Catalog"}, ["Catalog.Catalog", "ObjectModule", "ManagerModule"], ["Pass moduleType"]),
            ({"fqn": FQN, "moduleType": "ObjectModule"}, ["'CommonModule.OK' has no ObjectModule"],
             ["its modules: Module"]),
            ({"fqn": "CommonTemplate.PrintForm"}, ["CommonTemplate.PrintForm"], [])):
        r = call("write_module_source", {"projectName": PROJECT, **address, "mode": "append",
                                         "source": "// e2e_probe_address\n"})
        err = assert_error(r, "a bad module address %r" % (address,))
        assert_error_quality(err, names=names, suggests=suggests, ctx="the bad address is named")
    assert_no_diff("refused module addresses write nothing")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_success_answer_names_the_module_by_its_canonical_address():
    """Russian type and kind tokens address the module; the answer is the canonical English pair and
    names no file."""
    r = call("write_module_source", {"projectName": PROJECT, "fqn": "ОбщийМодуль.OK", "moduleType": "Модуль",
                                     "mode": "append", "source": "// e2e_address_answer\n"})
    assert_ok(r, "append by Russian type and kind tokens")
    assert_contains(r.text, "tool: write_module_source\nprojectName: " + PROJECT
                    + "\nfqn: CommonModule.OK\nmoduleType: Module\nmode: append\nstatus: success",
                    "the success front matter carries the canonical pair")
    for retired in ("modulePath", ".bsl", "src/"):
        assert_not_contains(r.text, retired, "the answer names no file")
    assert_diff_contains("// e2e_address_answer", "the write landed in the OK module")


@e2e_test(tool="write_module_source", kind="write")
def test_searchreplace_stale_oldsource_errors_and_no_write():
    # Default-ish mode that requires oldSource; against an empty module the marker
    # cannot be found, so the write must be rejected and the disk left untouched.
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "searchReplace", "oldSource": "NOPE_NOT_PRESENT_XYZ", "source": "x",
    })
    err = assert_error(r, "searchReplace with absent oldSource")
    # Error must be clear and not a bare 'Error'/stack trace. (Whether it names the
    # exact oldSource value is an AUDIT point — tighten once the real message is seen.)
    assert_error_quality(err, ctx="stale oldSource produces a clear error")
    assert_no_diff("a rejected write must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Mode coverage — replace (full file) and a SUCCESSFUL searchReplace, each proven
# on disk AND by read_module_source read-back. Russian content exercises the BSL
# round-trip with non-ASCII identifiers.
# ──────────────────────────────────────────────────────────────────────────────

# A small, syntactically valid module (balanced Procedure/EndProcedure so the
# tool's built-in syntax check passes) with one easily-targeted body line.
_SEED = "Процедура Demo() Экспорт\n\tЗначение = 1;\nКонецПроцедуры\n"


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_overwrites_whole_file_and_readback_matches():
    # OK is empty-but-existing in the baseline, so a full replace needs the explicit
    # lost-update override (overwrite=true); the blind case is rejected (test below).
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(r, "replace happy path (overwrite=true)")
    # On-disk truth: the whole body now lives in the .bsl on disk.
    assert_diff_contains("Значение = 1;", "replace must persist the new body to disk")
    # Read-back: the model serves exactly the replaced content. A no-op replace would
    # leave the module empty and fail both checks below.
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after replace")
    assert_contains(src.text, "Процедура Demo() Экспорт", "read-back shows the replaced procedure header")
    assert_contains(src.text, "Значение = 1;", "read-back shows the replaced body line")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_searchreplace_swaps_found_fragment_and_readback_matches():
    # Seed known content first (replace needs overwrite over the empty-existing OK).
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content for searchReplace")

    # Swap a fragment that occurs exactly once. searchReplace must find it and replace
    # only that occurrence (it is surgical, not a full rewrite).
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "searchReplace", "oldSource": "Значение = 1;", "source": "Значение = 42;",
    })
    assert_ok(r, "searchReplace happy path (oldSource found exactly once)")
    # On-disk + read-back: the fragment was swapped and the old value is gone.
    assert_diff_contains("Значение = 42;", "searchReplace must persist the swapped fragment to disk")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after searchReplace")
    assert_contains(src.text, "Значение = 42;", "read-back shows the replaced value")
    assert_not_contains(src.text, "Значение = 1;", "read-back must not retain the old value")
    # Surgical: the surrounding procedure is untouched.
    assert_contains(src.text, "Процедура Demo() Экспорт", "searchReplace preserves the rest of the module")


@e2e_test(tool="write_module_source", kind="write")
def test_replace_over_existing_without_precondition_is_rejected_and_no_write():
    # OK exists (empty) in the baseline. A blind full replace — no overwrite, no
    # expectedSource — must be rejected by the lost-update guard and leave disk intact.
    # (The guard itself is owned by write-replace-mode-precondition; here we prove the
    # tool actually enforces it and steers the caller to the right next step.)
    #
    # The guard only applies to an EXISTING module (creating a new one is unconditional), so
    # "the module is there" is this test's premise, not an assumption. Prove it first: when
    # EDT's view of the file is stale — the fixture is restored by git, behind the workbench's
    # back — the tool legitimately treats the write as a CREATE and succeeds, and the bare
    # assertion below would report that as "the guard is broken", which is the wrong bug.
    existing = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(existing, "the blind-replace guard needs the module to exist first (%s)" % MODULE)

    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": "// blind overwrite attempt\n",
    })
    err = assert_error(r, "blind replace over an existing module")
    # Message names the safe alternatives. NB the JSON error channel HTML-escapes '=',
    # so assert on the bare tokens 'expectedSource' / 'overwrite', never 'overwrite=true'.
    assert_error_quality(err, suggests=["expectedSource", "overwrite"],
                         ctx="blind replace steers to expectedSource / overwrite / searchReplace")
    assert_no_diff("a rejected replace must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Lost-update + ambiguity guards — both the ACCEPT and the REJECT branches.
# These tests seed content first (a real write), so they verify "no further change"
# via read-back, NOT assert_no_diff (the seed already dirtied the tree).
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_with_matching_expectedsource_succeeds():
    # Optimistic-lock HAPPY path: a guarded replace whose expectedSource equals the
    # current content proceeds without overwrite=true. Proves the guard ACCEPTS a
    # correct precondition (complements the reject test above).
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content")
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replace",
        "source": "Процедура Renewed() Экспорт\nКонецПроцедуры\n", "expectedSource": _SEED,
    })
    assert_ok(r, "replace with a matching expectedSource must be accepted")
    assert_diff_contains("Процедура Renewed()", "the guarded replace must persist to disk")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_contains(src.text, "Процедура Renewed()", "read-back shows the guarded replacement")
    assert_not_contains(src.text, "Demo", "the previous Demo procedure was replaced")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_with_stale_expectedsource_rejected_and_keeps_content():
    # Lost-update REJECT: expectedSource no longer matches current content (a concurrent
    # edit happened) -> the replace is refused and the seeded content must survive intact.
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content")
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replace",
        "source": "// CLOBBERED_e2e\n", "expectedSource": "STALE CONTENT THAT DOES NOT MATCH",
    })
    err = assert_error(r, "replace with a stale expectedSource")
    assert_error_quality(err, suggests=["expectedSource", "match"],
                         ctx="stale expectedSource names the param + explains the concurrent edit")
    # The rejected write must NOT have clobbered the seeded content.
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_contains(src.text, "Значение = 1;",
                    "the seeded content must survive a rejected stale-precondition replace")
    assert_not_contains(src.text, "CLOBBERED_e2e",
                        "the rejected replace must not have written its payload")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_searchreplace_ambiguous_oldsource_rejected_and_keeps_content():
    # Ambiguity guard: an oldSource that matches more than once is refused (the tool
    # cannot know which occurrence to swap) and nothing is partially applied.
    dup = "Процедура Demo() Экспорт\n\tЗначение = 1;\n\tЗначение = 1;\nКонецПроцедуры\n"
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": dup, "overwrite": True,
    })
    assert_ok(seed, "seed content with a duplicated fragment")
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "searchReplace",
        "oldSource": "Значение = 1;", "source": "Значение = 9;",
    })
    err = assert_error(r, "searchReplace with an ambiguous oldSource (2 occurrences)")
    assert_error_quality(err, suggests=["multiple times", "specific"],
                         ctx="ambiguous oldSource reports the count + asks for a more specific fragment")
    # Nothing was swapped: both originals remain, the new value never appears.
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_not_contains(src.text, "Значение = 9;", "an ambiguous searchReplace must not partially apply")
    assert_contains(src.text, "Значение = 1;", "the original duplicated fragment must remain")


# ──────────────────────────────────────────────────────────────────────────────
# expectedHash — the cheap optimistic lock (contentHash round-trip from a read).
# Both branches: a matching token ACCEPTS, a stale token REJECTS without clobbering.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_with_matching_expectedhash_succeeds():
    # Round-trip: seed -> read the contentHash -> guarded replace with that exact token.
    # The token still matches the unchanged file, so the write proceeds WITHOUT
    # overwrite=true (the hash is the proof the agent saw the current state).
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content")
    token = _read_content_hash()
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replace",
        "source": "Процедура Rehashed() Экспорт\nКонецПроцедуры\n", "expectedHash": token,
    })
    assert_ok(r, "replace with a matching expectedHash must be accepted")
    assert_diff_contains("Процедура Rehashed()", "the hash-guarded replace must persist to disk")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_contains(src.text, "Процедура Rehashed()", "read-back shows the guarded replacement")
    assert_not_contains(src.text, "Demo", "the previous Demo procedure was replaced")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_with_stale_expectedhash_rejected_and_keeps_content():
    # A wrong/stale token means the file changed since the agent read it: the write is
    # refused with a re-read steer and the seeded content must survive untouched.
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content")
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replace",
        "source": "// CLOBBERED_via_hash_e2e\n", "expectedHash": "0123456789abcdef",
    })
    err = assert_error(r, "replace with a stale expectedHash")
    assert_error_quality(err, names=["expectedHash"], suggests=["read_module_source"],
                         ctx="stale expectedHash names the param + steers to re-read")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_contains(src.text, "Значение = 1;",
                    "the seeded content must survive a rejected stale-hash replace")
    assert_not_contains(src.text, "CLOBBERED_via_hash_e2e",
                        "the rejected replace must not have written its payload")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_searchreplace_with_matching_expectedhash_succeeds():
    # expectedHash is mode-agnostic: it also guards searchReplace. A matching token plus
    # a found oldSource swaps the fragment; proves the cheap guard does not block the
    # normal surgical edit.
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SEED, "overwrite": True,
    })
    assert_ok(seed, "seed content")
    token = _read_content_hash()
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "searchReplace",
        "oldSource": "Значение = 1;", "source": "Значение = 7;", "expectedHash": token,
    })
    assert_ok(r, "searchReplace with a matching expectedHash must be accepted")
    assert_diff_contains("Значение = 7;", "the hash-guarded searchReplace must persist to disk")


# ──────────────────────────────────────────────────────────────────────────────
# Method-targeted modes (#542). Every mutation is proven by read-back; every
# refusal snapshots the complete read response and proves it remains identical.

@e2e_test(tool="write_module_source", kind="write")
def test_method_targeted_modes_require_methodname_and_expectedhash():
    for mode in ("replaceMethod", "insertBefore", "insertAfter"):
        missing_name = call("write_module_source", {
            "projectName": PROJECT, "fqn": FQN, "mode": mode,
            "source": "Procedure Added()\nEndProcedure\n",
            "expectedHash": "0123456789abcdef",
        })
        name_error = assert_error(missing_name, "%s without methodName" % mode)
        assert_error_quality(name_error, names=["methodName"],
                             ctx="%s requires methodName" % mode)

        missing_hash = call("write_module_source", {
            "projectName": PROJECT, "fqn": FQN, "mode": mode,
            "methodName": "Target", "source": "Procedure Added()\nEndProcedure\n",
        })
        hash_error = assert_error(missing_hash, "%s without expectedHash" % mode)
        assert_error_quality(hash_error, names=["expectedHash"],
                             suggests=["read_module_source", "read_method_source"],
                             ctx="%s requires a hash from a read tool" % mode)
    assert_no_diff("missing targeted preconditions must not write")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_method_replaces_only_target_with_owned_preamble():
    token = _seed_targeted()
    replacement = (
        "// replacement documentation\n"
        "&AtServer\n"
        "Procedure Target() Export\n"
        "\tValue = 42;\n"
        "EndProcedure\n"
    )
    result = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token, "source": replacement,
    })
    assert_ok(result, "replaceMethod happy path")

    module = _read_module_text()
    assert_contains(module, "Procedure First() Export", "replaceMethod preserves the first neighbor")
    assert_contains(module, "Function Last() Export", "replaceMethod preserves the last neighbor")
    assert_contains(module, "// replacement documentation\n&AtServer\nProcedure Target() Export",
                    "replacement preamble stays owned by Target")
    assert_not_contains(module, "anchor documentation", "the old owned doc comment was replaced")
    assert_not_contains(module, "Value = 1;", "the old target body was replaced")

    settle_or_fail("read_method_source after replaceMethod")
    method = call("read_method_source", {
        "projectName": PROJECT, "fqn": FQN, "methodName": "Target",
    })
    assert_ok(method, "read back replaced Target method")
    assert_contains(method.text, "Value = 42;", "read_method_source sees the real replacement")

    revalidated = call("revalidate_objects", {
        "projectName": PROJECT, "objects": ["CommonModule.OK"],
    })
    assert_ok(revalidated, "revalidate CommonModule.OK after replaceMethod")
    settle_or_fail("checking project errors after replaceMethod")
    problems = call("get_project_errors", {
        "projectName": PROJECT, "severity": "ERRORS",
        "objectFqns": ["CommonModule.OK"],
    })
    assert_ok(problems, "read project errors for CommonModule.OK")
    if not isinstance(problems.structured, dict):
        raise E2EAssertion("exact get_project_errors call returned no structuredContent")
    if problems.structured.get("objectsResolved") != ["CommonModule.OK"]:
        raise E2EAssertion("CommonModule.OK did not resolve in get_project_errors: %r"
                           % (problems.structured,))
    problem_report = problems.structured.get("report", "")
    assert_contains(problem_report, "# No Errors Found",
                    "valid replaceMethod leaves CommonModule.OK error-free")
    assert_not_contains(problem_report, "# Configuration Problems",
                        "a valid replaceMethod must introduce no EDT errors")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_insert_before_lands_before_anchor_documentation_and_annotation():
    token = _seed_targeted()
    result = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "insertBefore",
        "methodName": "Target", "expectedHash": token,
        "source": "Procedure AddedBefore() Export\nEndProcedure\n",
    })
    assert_ok(result, "insertBefore happy path")
    expected = _TARGETED_SEED.replace(
        "// anchor documentation",
        "Procedure AddedBefore() Export\nEndProcedure\n\n// anchor documentation",
    )
    _assert_module_disk_text(expected, "insertBefore separates both junctions")
    assert_diff_contains("Procedure AddedBefore() Export", "insertBefore persists the method")
    module = _read_module_text()
    assert_contains(module, "EndProcedure\n\nProcedure AddedBefore() Export\nEndProcedure\n\n"
                    "// anchor documentation", "insertBefore read-back includes both separators")
    _assert_order(module, (
        "Procedure AddedBefore() Export", "EndProcedure",
        "// anchor documentation", "&AtServer", "Procedure Target() Export",
    ), "insertBefore must not split the Target preamble")
    assert_contains(module, "&AtServer\nProcedure Target() Export",
                    "the annotation remains adjacent to Target")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_insert_after_uses_real_terminator_not_endprocedureresult():
    token = _seed_targeted()
    result = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "insertAfter",
        "methodName": "Target", "expectedHash": token,
        "source": "Function AddedAfter() Export\n\tReturn 9;\nEndFunction\n",
    })
    assert_ok(result, "insertAfter happy path")
    expected = _TARGETED_SEED.replace(
        "Function Last() Export",
        "Function AddedAfter() Export\n\tReturn 9;\nEndFunction\n\nFunction Last() Export",
    )
    _assert_module_disk_text(expected, "insertAfter separates both junctions")
    assert_diff_contains("Function AddedAfter() Export", "insertAfter persists the method")
    module = _read_module_text()
    assert_contains(module, "EndProcedure\n\nFunction AddedAfter() Export\n\tReturn 9;\n"
                    "EndFunction\n\nFunction Last() Export",
                    "insertAfter read-back includes both separators")
    _assert_order(module, (
        "EndProcedureResult = 1;", "Value = 1;", "EndProcedure",
        "Function AddedAfter() Export", "EndFunction", "Function Last() Export",
    ), "insertAfter must land after the complete Target method")


@e2e_test(tool="write_module_source", kind="write")
def test_insert_modes_collapse_existing_and_source_padding():
    first = "Procedure First() Export\nEndProcedure\n"
    target = "// target documentation\n&AtServer\nProcedure Target() Export\nEndProcedure\n"
    added = "// added documentation\nProcedure Added() Export\n\nEndProcedure\n"
    expected = first + "\n" + added + "\n" + target
    for mode, anchor in (("insertBefore", "Target"), ("insertAfter", "First")):
        for padding in ("", "\n\n\n"):
            token = _seed_targeted(first + padding + target)
            result = call("write_module_source", {
                "projectName": PROJECT, "fqn": FQN, "mode": mode,
                "methodName": anchor, "expectedHash": token,
                "source": "\n \t\n" + added + "\n\n",
            })
            assert_ok(result, mode + " with surrounding blank lines")
            _assert_module_disk_text(expected, mode + " normalizes only junctions")
            assert_diff_contains("Procedure Added() Export", mode + " persists the method")


@e2e_test(tool="write_module_source", kind="write")
def test_insert_modes_do_not_pad_module_edges():
    target = "// target documentation\nProcedure Target() Export\nEndProcedure\n"
    added = "Procedure Added() Export\nEndProcedure\n"
    cases = (
        ("insertBefore", "\n\n" + target, added + "\n" + target),
        ("insertAfter", target + "\n\n", target + "\n" + added),
    )
    for mode, original, expected in cases:
        token = _seed_targeted(original)
        result = call("write_module_source", {
            "projectName": PROJECT, "fqn": FQN, "mode": mode,
            "methodName": "Target", "expectedHash": token,
            "source": "\n\n" + added + "\n\n",
        })
        assert_ok(result, mode + " at a module edge")
        _assert_module_disk_text(expected, mode + " has no outer blank lines")
        assert_diff_contains("Procedure Added() Export", mode + " persists at the module edge")


@e2e_test(tool="write_module_source", kind="write")
def test_insert_modes_keep_region_and_method_preambles():
    head, tail = "#Region Methods\n", "#EndRegion\n"
    target = "// target documentation\n&AtServer\nProcedure Target() Export\nEndProcedure\n"
    added = "// added documentation\nProcedure Added() Export\nEndProcedure\n"
    for mode, expected in (
        ("insertBefore", head + "\n" + added + "\n" + target + tail),
        ("insertAfter", head + target + "\n" + added + "\n" + tail),
    ):
        token = _seed_targeted(head + target + tail)
        result = call("write_module_source", {
            "projectName": PROJECT, "fqn": FQN, "mode": mode,
            "methodName": "Target", "expectedHash": token, "source": added,
        })
        assert_ok(result, mode + " inside a region")
        _assert_module_disk_text(expected, mode + " preserves directives and documentation")
        assert_diff_contains("Procedure Added() Export", mode + " persists inside the region")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_method_supports_russian_keywords():
    russian = "Функция Цель() Экспорт\n\tВозврат 1;\nКонецФункции\n"
    token = _seed_targeted(russian)
    result = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Цель", "expectedHash": token,
        "source": "Функция Цель() Экспорт\n\tВозврат 2;\nКонецФункции\n",
    })
    assert_ok(result, "replaceMethod with Russian Function keywords")
    module = _read_module_text()
    assert_contains(module, "Возврат 2;", "Russian replacement reached the module")
    assert_not_contains(module, "Возврат 1;", "Russian old body is gone")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_method_stale_hash_rejected_and_exact_readback_unchanged():
    stale_token = _seed_targeted()
    concurrent = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "searchReplace",
        "oldSource": "Value = 1;", "source": "Value = 2;",
        "expectedHash": stale_token,
    })
    assert_ok(concurrent, "simulate a concurrent module edit")
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": stale_token,
        "source": "Procedure Target() Export\n\tCLOBBERED = True;\nEndProcedure\n",
    })
    error = assert_error(rejected, "replaceMethod with a stale expectedHash")
    assert_error_quality(error, names=["expectedHash"], suggests=["read_module_source"],
                         ctx="stale targeted hash steers to a fresh read")
    _assert_readback_unchanged(before, "stale expectedHash refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_ambiguous_method_target_rejected_and_readback_unchanged():
    ambiguous = (
        "#If Server Then\nProcedure Target()\nEndProcedure\n"
        "#Else\nProcedure Target()\nEndProcedure\n#EndIf\n"
    )
    token = _seed_targeted(ambiguous)
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token,
        "source": "Procedure Target()\nEndProcedure\n",
    })
    error = assert_error(rejected, "ambiguous method target")
    assert_error_quality(error, names=["Target"], suggests=["ambiguous", "preprocessor"],
                         ctx="duplicate preprocessor declarations are never selected silently")
    _assert_readback_unchanged(before, "ambiguous target refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_method_source_with_zero_methods_rejected_and_unchanged():
    token = _seed_targeted()
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token, "source": "Value = 10;\n",
    })
    error = assert_error(rejected, "targeted source with zero methods")
    assert_error_quality(error, names=["source"], suggests=["exactly one"],
                         ctx="zero-method source is refused")
    _assert_readback_unchanged(before, "zero-method source refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_method_source_with_two_methods_rejected_and_unchanged():
    token = _seed_targeted()
    before = _read_module_text()
    two = "Procedure Target()\nEndProcedure\nProcedure Extra()\nEndProcedure\n"
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token, "source": two,
    })
    error = assert_error(rejected, "targeted source with two methods")
    assert_error_quality(error, names=["source"], suggests=["exactly one"],
                         ctx="two-method source is refused")
    _assert_readback_unchanged(before, "two-method source refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_method_name_mismatch_rejected_and_unchanged():
    token = _seed_targeted()
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token,
        "source": "Procedure Renamed()\nEndProcedure\n",
    })
    error = assert_error(rejected, "replaceMethod name mismatch")
    assert_error_quality(error, names=["Target", "Renamed"], suggests=["Rename is not supported"],
                         ctx="replaceMethod cannot rename")
    _assert_readback_unchanged(before, "method name mismatch refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_insert_existing_method_name_rejected_and_unchanged():
    token = _seed_targeted()
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "insertBefore",
        "methodName": "Target", "expectedHash": token,
        "source": "Function Last() Export\n\tReturn 4;\nEndFunction\n",
    })
    error = assert_error(rejected, "insert of existing method name")
    assert_error_quality(error, names=["Last"], suggests=["already exists", "unique"],
                         ctx="insert refuses a colliding method name")
    _assert_readback_unchanged(before, "existing-name insert refusal")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_repeated_insert_rejected_without_duplicate():
    token = _seed_targeted()
    source = "Procedure InsertOnce() Export\nEndProcedure\n"
    first = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "insertAfter",
        "methodName": "Target", "expectedHash": token, "source": source,
    })
    assert_ok(first, "first insertAfter")
    fresh_token = _read_content_hash()
    before = _read_module_text()
    repeated = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "insertAfter",
        "methodName": "Target", "expectedHash": fresh_token, "source": source,
    })
    error = assert_error(repeated, "repeated insertAfter")
    assert_error_quality(error, names=["InsertOnce"], suggests=["already exists"],
                         ctx="repeating an insert is idempotently refused")
    _assert_readback_unchanged(before, "repeated insert refusal")
    if before.count("Procedure InsertOnce() Export") != 1:
        raise E2EAssertion("repeated insert produced a duplicate:\n%s" % before[:800])


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_endprocedure_prefix_without_real_terminator_is_rejected():
    token = _seed_targeted()
    before = _read_module_text()
    rejected = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
        "methodName": "Target", "expectedHash": token,
        "source": "Procedure Target()\nEndProcedureResult = 1;\n",
    })
    error = assert_error(rejected, "EndProcedureResult is not a terminator")
    assert_error_quality(error, names=["source"], suggests=["complete", "terminator"],
                         ctx="terminator-prefix identifier cannot complete a method")
    _assert_readback_unchanged(before, "false terminator refusal")


# Built-in BSL syntax check (#397 / #109) — the gate must let the legal single-line
# block through while still blocking a genuine imbalance. Both directions matter:
# a false positive makes a whole module unwritable, a false negative writes broken
# BSL. Asserted over the wire because the gate's verdict is what the caller sees.
# ──────────────────────────────────────────────────────────────────────────────

_SINGLE_LINE_IF = (
    "Процедура Расш_ПередЗаписью(Отказ) Экспорт\n"
    "\tЕсли Отказ Тогда Возврат; КонецЕсли;\n"
    "\tЗначение = 1;\n"
    "КонецПроцедуры\n"
)


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_single_line_if_is_not_blocked_by_the_syntax_check():
    # The one-line Если ... Тогда ... КонецЕсли; is a whole block. It used to be
    # counted as unclosed, which then mismatched КонецПроцедуры and blocked the write.
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": _SINGLE_LINE_IF, "overwrite": True,
    })
    assert_ok(r, "a single-line Если must pass the built-in syntax check")
    assert_diff_contains("Если Отказ Тогда Возврат; КонецЕсли;",
                         "the module carrying a single-line block must reach disk")


@e2e_test(tool="write_module_source", kind="write")
def test_genuinely_unbalanced_module_is_still_blocked():
    # The gate must not have become a no-op: the second Если below is never closed,
    # even though the first one is a valid single-line block.
    broken = (
        "Процедура Тест(Отказ) Экспорт\n"
        "\tЕсли Отказ Тогда Возврат; КонецЕсли;\n"
        "\tЕсли Истина Тогда\n"
        "\t\tЗначение = 1;\n"
        "КонецПроцедуры\n"
    )
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "replace", "source": broken, "overwrite": True,
    })
    err = assert_error(r, "an unclosed Если must still block the write")
    # Actionable means it points at the offending block AND at the way out, not merely
    # that it is non-empty: name the unclosed construct and the override flag.
    assert_error_quality(err, names=["Если/If"], suggests=["skipSyntaxCheck"],
                         ctx="the block-balance error names the block and the override")
    assert_no_diff("a blocked write must not touch the project on disk")

# ──────────────────────────────────────────────────────────────────────────────
# InvalidCharacterInFile (#161): the seven characters the 1C standard forbids in a
# source file are replaced in the source the caller HANDS the tool.
#
# Every one of them is written here as a Python \uXXXX escape, never as a literal:
# an em dash and a hyphen are the same glyph to a reviewer, so a literal test could
# assert the wrong character and still read as correct.
# ──────────────────────────────────────────────────────────────────────────────


def _normalization_bytes():
    with open(os.path.join(PROJECT_DIR, "src", *MODULE.split("/")), "rb") as stream:
        return stream.read()


def _assert_kept_report(response, name, character, normalized=False):
    assert_contains(response.text, "keptInvalidCharacters: %s" % name, "retained character named")
    assert_contains(response.text, "\nwarning:", "retained data has a warning")
    match = re.search(r"(?m)^keptInvalidCharacterLines: (\[[^\n]+\])$", response.text)
    if not match:
        raise E2EAssertion("retained line numbers are not a numeric sequence: %s" % response.text[:1200])
    reported = json.loads(match.group(1))
    text = _normalization_bytes().decode("utf-8-sig")
    actual = [line for line, content in enumerate(text.splitlines(), 1) if character in content]
    if not actual or reported != actual[:20]:
        raise E2EAssertion("retained lines %s differ from disk lines %s" % (reported, actual))
    if not normalized:
        assert_not_contains(response.text, "normalizedCharacters:", "no character was normalized")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_soft_hyphen_removal_forms_a_comment_before_classifying_quoted_text():
    source = '/\u00ad/ "x\u2014"\n'
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "append", "source": source})
    assert_ok(r, "normalize the emitted comment token")
    _assert_module_disk_text('// "x-"\n', "the emitted comment is normalized on disk")
    assert_contains(r.text, 'normalizedCharacters: "EM DASH (U+2014) x1, SOFT HYPHEN (U+00AD) x1"',
                    "both characters were normalized in emitted code/comment context")
    assert_not_contains(r.text, "keptInvalidCharacters:", "comment text is not string data")
    assert_contains(_read_module_text(), '// "x-"', "independent read-back of the emitted comment")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_append_repairs_an_open_literal_using_its_incoming_state_and_emitted_pipe():
    seed = 'Procedure E2eRepair() Export\n    T = "a\n'
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "replace", "overwrite": True, "source": seed,
                                   "skipSyntaxCheck": True, "awaitMarkers": False, "rejectOnNewMarkers": "none"})
    assert_ok(r, "seed an intentionally incomplete multiline literal")
    _assert_module_disk_text(seed, "open literal reached disk before its repair")
    source = '\u00ad    |b\u2014"; // \u2014\nEndProcedure\n'
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "append", "source": source, "rejectOnNewMarkers": "none"})
    assert_ok(r, "repair without changing multiline string data")
    expected = seed + '    |b\u2014"; // -\nEndProcedure\n'
    _assert_module_disk_text(expected, "emitted continuation keeps data and normalizes the comment")
    _assert_kept_report(r, "EM DASH (U+2014) x1", "\u2014", normalized=True)
    assert_contains(r.text, 'normalizedCharacters: "EM DASH (U+2014) x1, SOFT HYPHEN (U+00AD) x1"',
                    "the prefix removal and comment change are reported")
    assert_contains(_read_module_text(), '|b\u2014"; // -', "read-back preserves the literal dash")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_method_keeps_nbsp_string_data_and_normalizes_its_comment():
    seed = "Function E2eClean(T) Export\n    Return T;\nEndFunction\n"
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "replace", "overwrite": True, "source": seed})
    assert_ok(r, "seed a method without forbidden characters")
    _assert_module_disk_text(seed, "seeded method")
    token = _read_content_hash()
    source = ("// Remove group separators \u2014 data must survive.\nFunction E2eClean(T) Export\n"
              "    Return StrReplace(T, \"\u00a0\", \"\");\nEndFunction\n")
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "replaceMethod",
                                   "methodName": "E2eClean", "expectedHash": token, "source": source})
    assert_ok(r, "replaceMethod preserves NBSP literal")
    _assert_module_disk_text(source.replace("\u2014", "-"), "normalized comment, unchanged literal")
    if '"\u00a0"'.encode("utf-8") not in _normalization_bytes():
        raise E2EAssertion("the literal's NBSP bytes were changed")
    _assert_kept_report(r, "NO-BREAK SPACE (U+00A0) x1", "\u00a0", normalized=True)
    assert_contains(r.text, "normalizedCharacters: EM DASH (U+2014) x1", "only the comment was normalized")
    assert_contains(_read_module_text(), 'StrReplace(T, "\u00a0", "")', "read-back preserves literal data")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_append_keeps_a_dash_inside_an_nstr_literal_and_reports_it():
    source = ("Function E2eMessage() Export\n"
              "    Return NStr(\"ru = 'Document \u2014 posted'\");\nEndFunction\n")
    if "\u2014" in _read_module_text():
        raise E2EAssertion("the empty fixture already contains an em dash")
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "append", "source": source})
    assert_ok(r, "append keeps NStr literal data")
    _assert_module_disk_text(source, "NStr literal is unchanged on disk")
    _assert_kept_report(r, "EM DASH (U+2014) x1", "\u2014")
    assert_contains(_read_module_text(), "Document \u2014 posted", "NStr read-back")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_search_replace_inside_a_query_continuation_keeps_the_supplied_character():
    seed = ('Function E2eQuery() Export\n    Text = "SELECT\n'
            '    |before AS Value";\n    Return Text;\nEndFunction\n')
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "replace", "overwrite": True, "source": seed})
    assert_ok(r, "seed a multiline query literal")
    _assert_module_disk_text(seed, "the query seed reached disk")
    token = _read_content_hash()
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "searchReplace",
                                   "expectedHash": token, "oldSource": "before", "source": "after\u00a0"})
    assert_ok(r, "fragment inside query data")
    _assert_module_disk_text(seed.replace("before", "after\u00a0"), "query fragment on disk")
    _assert_kept_report(r, "NO-BREAK SPACE (U+00A0) x1", "\u00a0")
    assert_contains(_read_module_text(), "after\u00a0 AS Value", "query read-back retained NBSP")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_normalization_opt_out_reports_the_comment_character_it_keeps():
    source = "// intentionally kept \u2014\n"
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "append",
                                   "normalizeInvalidCharacters": False, "source": source})
    assert_ok(r, "opt out retains a forbidden comment character")
    _assert_module_disk_text(source, "opted-out bytes on disk")
    _assert_kept_report(r, "EM DASH (U+2014) x1", "\u2014")
    assert_contains(r.text, "normalizeInvalidCharacters=false", "warning explains the opt-out")
    assert_contains(_read_module_text(), "intentionally kept \u2014", "opt-out read-back")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_all_normalizes_per_occurrence_and_refuses_only_a_total_no_op():
    seed = 'Procedure E2eNormalize() Export\n    A = 1 - 2;\n    T = "-";\nEndProcedure\n'
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN,
                                   "mode": "replace", "overwrite": True, "source": seed})
    assert_ok(r, "seed mixed code and literal occurrences")
    _assert_module_disk_text(seed, "mixed-context seed")
    token = _read_content_hash()
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "replaceAll",
                                   "expectedHash": token, "oldSource": "-", "source": "\u2013"})
    assert_ok(r, "a code no-op must not hide a change inside a literal")
    expected = seed.replace('"-"', '"\u2013"')
    _assert_module_disk_text(expected, "per-occurrence normalization")
    _assert_kept_report(r, "EN DASH (U+2013) x1", "\u2013", normalized=True)
    assert_contains(r.text, "normalizedCharacters: EN DASH (U+2013) x1", "only the code occurrence normalized")
    assert_contains(_read_module_text(), 'T = "\u2013";', "mixed-context read-back")
    before = _normalization_bytes()
    token = _read_content_hash()
    # Only the code '-' remains: normalizing this second replacement changes nothing anywhere.
    r = call("write_module_source", {"projectName": PROJECT, "fqn": FQN, "mode": "replaceAll",
                                   "expectedHash": token, "oldSource": "-", "source": "\u2013"})
    error = assert_error(r, "a total no-op must be refused")
    assert_error_quality(error, names=["source", "oldSource"], suggests=["normalizeInvalidCharacters"])
    if _normalization_bytes() != before or _read_content_hash() != token:
        raise E2EAssertion("the no-op refusal changed the saved module")

@e2e_test(tool="write_module_source", kind="write-metadata")
def test_forbidden_characters_are_normalized_and_reported():
    # A dash, a no-break space and a soft hyphen, all inside one comment line.
    dirty = "// dash \u2014 nbsp\u00A0here soft\u00ADhyphen\n"
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "append", "source": dirty,
    })
    assert_ok(r, "a source carrying forbidden characters is still written")

    # The response must SAY what it replaced - a silent fix would leave the caller
    # believing it wrote what it sent.
    assert_contains(r.text, "normalizedCharacters",
                    "the write must report the characters it replaced")
    assert_contains(r.text, "EM DASH", "the report must name the em dash")
    assert_contains(r.text, "NO-BREAK SPACE", "the report must name the no-break space")
    assert_contains(r.text, "SOFT HYPHEN", "the report must name the soft hyphen")

    # On-disk truth: the ASCII twins are there ...
    assert_diff_contains("// dash - nbsp here softhyphen",
                         "the dash became '-', the nbsp a space, the soft hyphen was dropped")
    # ... and not one of the forbidden characters survived into the file.
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after a normalized write")
    for name, ch in (("EM DASH", "\u2014"), ("NO-BREAK SPACE", "\u00A0"),
                     ("SOFT HYPHEN", "\u00AD"), ("EN DASH", "\u2013"),
                     ("MINUS SIGN", "\u2212")):
        assert_not_contains(src.text, ch, "%s must not survive the write" % name)


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_normalization_can_be_turned_off():
    # The opt-out writes the bytes through untouched - the other direction of the
    # same switch, without which this feature could not be declined.
    dirty = "// kept \u2014 verbatim\n"
    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "append", "source": dirty,
        "normalizeInvalidCharacters": False,
    })
    assert_ok(r, "normalizeInvalidCharacters=False is accepted")
    # Nothing was replaced, so nothing is reported.
    assert_not_contains(r.text, "normalizedCharacters",
                        "an untouched write must report no normalization")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after an opted-out write")
    assert_contains(src.text, "\u2014",
                    "the em dash must survive when normalization is off")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_oldsource_is_matched_against_the_file_not_normalized():
    # searchReplace matches oldSource against what is ALREADY in the file, so
    # normalizing it would stop it matching. Seed a line through the opted-out path
    # (so the file really holds an em dash), then address it by that same text.
    seeded = "// anchor \u2014 tail\n"
    seed = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "append", "source": seeded,
        "normalizeInvalidCharacters": False,
    })
    assert_ok(seed, "seed a line that really carries an em dash")

    r = call("write_module_source", {
        "projectName": PROJECT, "fqn": FQN,
        "mode": "searchReplace",
        "oldSource": "// anchor \u2014 tail",
        "source": "// replaced",
    })
    assert_ok(r, "oldSource carrying an em dash must still find its line")
    src = call("read_module_source", {"projectName": PROJECT, "fqn": FQN})
    assert_ok(src, "read-back after the swap")
    assert_contains(src.text, "// replaced", "the swap happened")
    assert_not_contains(src.text, "// anchor", "the old line is gone")


# ──────────────────────────────────────────────────────────────────────────────
# ADOPTED OBJECTS (#711): writing the module of an object ADOPTED into an extension records that
# module's state Extended in the owner's .mdo at once - the line EDT's UI records when code is added
# to an adopted module. EDT's own listener sets the state only in its model, a few seconds after the
# write, and never saves the .mdo. Nothing here asserts an export or infobase consequence of the
# line: on the stand EDT's XML dump carried an adopted module that was not Extended as well.
#
# Every test here writes into the extension fixture (TESTS_PROJECT, at TESTS_PROJECT_REL) and puts it
# back with harness.restore_extension_fixture in a finally block - except on E2ECallTimeout, where the
# timed-out call may still be writing these very files (the orchestrator aborts the run on that).
#
# WHERE A JAR WITHOUT #711 FAILS - read this before reading a red run. Each test that expects the line
# polls the owner's .mdo for it FIRST, for up to _STATE_POLL_S right after the write, and only then
# asserts the response key. On the branch the tool reads that .mdo back for the line before it
# answers, so the poll passes at once; a .mdo that never gets the line fails the WRITE instead
# (errorAfterMutation at assert_ok: the .mdo "did not carry" the line), whether the tool switched the
# state or found it Extended. On a jar without the step the POLL fails, on the .mdo line - the
# effect. A run on such a jar that passes the poll and fails only at the key is the stand pin's H0:
# EDT saved the line by itself, which falsifies the premise the step exports for - STOP and report
# it. The two tests whose state is left as it is (Checked; a root without its block) fail on such a
# jar at the key: the write answers a plain success that names nothing.
#
# The KEY's value is not pinned to `switchedToExtended`: EDT's own listener also flips the MODEL
# state after it synchronizes the written file (it just never saves the .mdo), and when it wins that
# race the tool reports `alreadyExtended` and exports the .mdo all the same. The .mdo line is the
# effect, and it is asserted on disk; which of the two values said so depends on a race - and only
# the value does: whether the write succeeds is decided by the .mdo alone, the same either way.
# ──────────────────────────────────────────────────────────────────────────────

_ADOPTED = "<objectBelonging>Adopted</objectBelonging>"
_STATE_KEY = "moduleExtensionState"
_STATE_VALUES = ("moduleExtensionState: switchedToExtended", "moduleExtensionState: alreadyExtended")
# The base common module the reporter's flow adopts: not adopted in the committed fixture.
_DRY_SIGNAL_MODULE = module_file("CommonModules/DrySignal/Module.bsl", "CommonModule.DrySignal", "Module")
_DRY_SIGNAL_MDO = "src/CommonModules/DrySignal/DrySignal.mdo"
# An interceptor of the base DrySignal.Test (the reporter's shape), inside a standard region and not empty,
# so a desktop EDT's v8codestyle checks add no markers for it.
_INTERCEPTOR = ('#Region Private\n\n&Before("Test")\nProcedure tests_TestBefore()\n\tReturn;\n'
                'EndProcedure\n\n#EndRegion\n')
# Stable substring of export_configuration_to_xml's not-installed sentinel (CLI API absent).
_DUMP_API_ABSENT = "IExportConfigurationFilesApi is not available"
# How long the owner's .mdo is polled for its state line after a write: the stand pin's window. On the
# branch the tool answers only after that export, so the poll passes at once.
_STATE_POLL_S = 60
# The extension root's own extension block, as the fixture commits it (the missing-block test removes it).
_ROOT_BLOCK_OPEN = '<extension xsi:type="mdclassExtension:ConfigurationExtension">'
# The adopted DrySignal's first extension-block line, as adopt_metadata_object writes it; a planted
# module state goes right after it (the kept-state test).
_DRY_SIGNAL_BLOCK_ANCHOR = "<extendedConfigurationObject>Checked</extendedConfigurationObject>"
# The claim round 2 of #711 removed, in each phrasing it had: no response may say it again.
_REMOVED_CLAIM = ("infobase", "left out", "leaves the module", "exports and loads", "whatever its state")
# The claims the round-2 gate of #711 found broader than EDT's bytecode: EDT's module adopter, which its UI runs to
# add a method to an extension, sets Extended without asking (its listener asks for None first), and 8.3.8's
# property-type delegate lists no module.
_OVERBROAD_CLAIM = ("like EDT,", "EDT never switches", "which EDT never", "EDT only switches", "every other module")


def _assert_no_removed_claim(text, ctx):
    """The response claims no export or infobase consequence of the module state, and nothing broader
    than EDT's bytecode."""
    for fragment in _REMOVED_CLAIM:
        assert_not_contains(text or "", fragment, "%s: no export or infobase claim" % ctx)
    for fragment in _OVERBROAD_CLAIM:
        assert_not_contains(text or "", fragment, "%s: no claim broader than EDT's bytecode" % ctx)


def _assert_module_state_key(r, ctx):
    """The response carries the module-state key with one of its two values; returns the value line."""
    text = r.text or ""
    for value in _STATE_VALUES:
        if value in text:
            return value
    raise E2EAssertion("expected the frontmatter to carry %s (switchedToExtended or alreadyExtended) [%s]; "
                       "got:\n%s" % (_STATE_KEY, ctx, text[:600]))


def _adopt(fqn, ctx):
    """Adopt a base object into the single fixture extension; the adoption must really run."""
    r = call("adopt_metadata_object", {"projectName": PROJECT, "fqn": fqn})
    assert_ok(r, ctx)
    s = r.structured
    if not isinstance(s, dict) or s.get("action") != "adopted" or s.get("extensionProject") != TESTS_PROJECT:
        raise E2EAssertion("expected %s to be adopted into %s [%s]; got %r" % (fqn, TESTS_PROJECT, ctx, s))


def _is_transient_teardown_race(err):
    """The two shapes in which EDT's shared WorkspaceOrchestrator refuses an export while a sibling
    project's teardown drains - the same signatures test_export_configuration_to_xml retries on."""
    e = (err or "").lower()
    return "assertion failed" in e or ("closing" in e and "phase" in e)


def _dump_extension(ctx):
    """Dump the extension with export_configuration_to_xml into a fresh temp dir.

    Returns the directory, or None when the CLI export API is not installed in this EDT (the tool's
    documented sentinel - asserted here, so any OTHER error fails). The caller removes the directory."""
    out_dir = tempfile.mkdtemp(prefix="edt_e2e_711_")
    args = {"projectName": TESTS_PROJECT, "outputPath": rooted(out_dir)}
    r = export_call(args)
    for _ in range(8):
        if not r.is_error or not _is_transient_teardown_race(r.error_text()):
            break
        time.sleep(3)
        r = export_call(args)
    if r.is_error:
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)
        assert_contains(r.error_text(), _DUMP_API_ABSENT,
                        "%s: the only acceptable export error is the not-installed API sentinel" % ctx)
        return None
    return out_dir


def _assert_dump_carries(out_dir, module_dir, needle, ctx):
    """The XML dump holds <module_dir>/Ext/Module.bsl containing `needle`: the module text is in the
    extension EDT exports. A no-regression check - it says nothing about the module's state."""
    path = os.path.join(out_dir, *module_dir.split("/"), "Ext", "Module.bsl")
    if not os.path.exists(path):
        raise E2EAssertion("expected the extension's XML dump to hold %s/Ext/Module.bsl [%s]"
                           % (module_dir, ctx))
    with open(path, encoding="utf-8-sig", errors="replace") as f:
        text = f.read()
    if needle not in text:
        raise E2EAssertion("expected %s in the dumped %s/Ext/Module.bsl [%s]; it holds:\n%s"
                           % (needle, module_dir, ctx, text[:400]))


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_adopted_common_module_gets_extended_module_state():
    """#711 in the reporter's flow: adopt the base CommonModule.DrySignal, write an interceptor into
    the adopted module, and the module must come out Extended - in its .mdo, then in the response.
    Then the rerun recipe the errors teach (an empty append) reports alreadyExtended and leaves the
    text as it is.

    Red on a jar without #711 at the .mdo poll: no <module>Extended</module> in DrySignal.mdo (EDT's
    listener may switch the model, but its commit never saves the .mdo).

    The XML-dump check at the end is a NO-REGRESSION check, not evidence for the step: on the stand
    EDT's dump carried an adopted module that was not Extended as well, so a jar without #711 passes
    it too. After clean_project re-imports the extension from disk, the recorded line is still in the
    .mdo - where the state is kept."""
    try:
        _adopt("CommonModule.DrySignal", "adopt the base common module DrySignal")
        # Poll for the adoption first, then read what it left: the adoption alone sets no module state.
        adopted = poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED],
                                         ctx="the adopted DrySignal has its own .mdo in the extension",
                                         fixture_rel=TESTS_PROJECT_REL)
        if "<module>Extended</module>" in adopted:
            raise E2EAssertion("precondition: adopting the object must not mark its module Extended - "
                               "this test proves the WRITE does:\n%s" % adopted[:600])

        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE),
            "mode": "replace", "source": _INTERCEPTOR,
        })
        assert_ok(r, "write an interceptor into the adopted module")
        poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED, "<module>Extended</module>"],
                               timeout=_STATE_POLL_S, ctx="the adopted module is Extended in its .mdo",
                               fixture_rel=TESTS_PROJECT_REL)
        _assert_module_state_key(r, "a write into an adopted object's module reports its module state")
        _assert_no_removed_claim(r.text, "the response to the write into the adopted module")
        written = read_fixture_file(TESTS_PROJECT_REL, "src/" + _DRY_SIGNAL_MODULE)
        assert_contains(written, "tests_TestBefore", "the interceptor text itself is on disk")

        # The rerun recipe every failure of this step names: an empty append rewrites the same text.
        again = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE),
            "mode": "append", "source": "",
        })
        assert_ok(again, "the rerun recipe: an empty append into the adopted module")
        assert_contains(again.text, "moduleExtensionState: alreadyExtended",
                        "the second write finds the module already Extended")
        if read_fixture_file(TESTS_PROJECT_REL, "src/" + _DRY_SIGNAL_MODULE) != written:
            raise E2EAssertion("an empty append must leave the module text as it was")
        poll_disk_contains_all(_DRY_SIGNAL_MDO, ["<module>Extended</module>"],
                               ctx="the line survives the second write", fixture_rel=TESTS_PROJECT_REL)

        # No-regression: the extension's XML dump carries the adopted module next to the fixture's own
        # Extended one. A jar without #711 passes this too - it is no evidence for the step.
        out_dir = _dump_extension("dump the extension after the write")
        if out_dir is not None:
            try:
                _assert_dump_carries(out_dir, "CommonModules/Calc", "tests_Test",
                                     "control: the fixture's own Extended module is dumped")
                _assert_dump_carries(out_dir, "CommonModules/DrySignal", "tests_TestBefore",
                                     "the adopted module is dumped")
            finally:
                if export_output_settled(out_dir):
                    shutil.rmtree(out_dir, ignore_errors=True)

        # A re-import from disk rebuilds the model from the files; the recorded state stays in the .mdo.
        assert_ok(clean_call({"projectName": TESTS_PROJECT}),
                  "re-import the extension from disk")
        settle_or_fail("the extension after its re-import")
        poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED, "<module>Extended</module>"],
                               ctx="the recorded module state stays in the .mdo after a re-import from disk",
                               fixture_rel=TESTS_PROJECT_REL)
    except E2ECallTimeout:
        # NO cleanup: the timed-out call may still be writing these very files.
        raise
    except BaseException:
        restore_extension_fixture("a write into an adopted common module")
        raise
    else:
        restore_extension_fixture("a write into an adopted common module")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_adopted_module_addressed_in_russian_gets_extended_module_state():
    """Bilingual: the object is adopted and the module addressed by the Russian type token, with a
    Cyrillic programmatic Name. The owner is read off the written file's path, so the spelling of
    the address must not matter. Red on a jar without #711 at the .mdo poll: no line in the .mdo."""
    try:
        _adopt("ОбщийМодуль.Вычисление", "adopt the base common module Вычисление by the Russian type token")
        mdo = "src/CommonModules/Вычисление/Вычисление.mdo"
        adopted = poll_disk_contains_all(mdo, [_ADOPTED], ctx="the adopted Вычисление has its own .mdo",
                                         fixture_rel=TESTS_PROJECT_REL)
        if "<module>Extended</module>" in adopted:
            raise E2EAssertion("precondition: adopting the object must not mark its module Extended - "
                               "this test proves the WRITE does:\n%s" % adopted[:600])
        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, "fqn": "ОбщийМодуль.Вычисление", "moduleType": "Module",
            "mode": "replace", "source": "Процедура tests_Расчет() Экспорт\nКонецПроцедуры\n",
        })
        assert_ok(r, "write into the adopted module addressed in Russian")
        poll_disk_contains_all(mdo, [_ADOPTED, "<module>Extended</module>"], timeout=_STATE_POLL_S,
                               ctx="the adopted Вычисление module is Extended in its .mdo",
                               fixture_rel=TESTS_PROJECT_REL)
        _assert_module_state_key(r, "the Russian address reports the module state too")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("a write into a module adopted by its Russian address")
        raise
    else:
        restore_extension_fixture("a write into a module adopted by its Russian address")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_adopted_catalog_object_module_gets_extended_state():
    """A second module kind, on the object the fixture already adopts: Catalog.Catalog has an
    extension block without an objectModule state. Writing its ObjectModule marks THAT state, in the
    catalog's .mdo, next to the adopted form's own <form>Extended</form>. Red on a jar without #711
    at the .mdo poll."""
    mdo = "src/Catalogs/Catalog/Catalog.mdo"
    try:
        before = read_fixture_file(TESTS_PROJECT_REL, mdo)
        if "<objectModule>" in before:
            raise E2EAssertion("precondition: the fixture's adopted catalog must not carry an objectModule "
                               "state yet - this test proves the WRITE adds it:\n%s" % before[:600])
        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog", "moduleType": "ObjectModule",
            "mode": "replace", "source": "Procedure tests_ObjectModuleProbe() Export\nEndProcedure\n",
        })
        assert_ok(r, "write the adopted catalog's object module")
        poll_disk_contains_all(mdo, [_ADOPTED, "<objectModule>Extended</objectModule>", "<form>Extended</form>"],
                               timeout=_STATE_POLL_S,
                               ctx="the catalog's objectModule state is Extended and its form's stays",
                               fixture_rel=TESTS_PROJECT_REL)
        _assert_module_state_key(r, "an adopted catalog's object module reports its state")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("a write into an adopted catalog's object module")
        raise
    else:
        restore_extension_fixture("a write into an adopted catalog's object module")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_extension_root_session_module_gets_extended_state():
    """The extension ROOT's own modules go through the same step: Configuration is adopted, and the
    fixture's ConfigurationExtension block carries no sessionModule state. Writing
    Configuration/SessionModule.bsl adds <sessionModule>Extended</sessionModule> to the extension's
    Configuration.mdo - the only path through the configuration owner. Red on a jar without #711 at
    the .mdo poll."""
    mdo = "src/Configuration/Configuration.mdo"
    try:
        before = read_fixture_file(TESTS_PROJECT_REL, mdo)
        if "<sessionModule>" in before:
            raise E2EAssertion("precondition: the fixture root must not carry a sessionModule state yet")
        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, "fqn": "Configuration", "moduleType": "SessionModule",
            "mode": "replace", "source": "Procedure tests_SessionProbe()\nEndProcedure\n",
        })
        assert_ok(r, "write the extension's session module")
        poll_disk_contains_all(mdo, ["<sessionModule>Extended</sessionModule>", "<defaultRoles>Extended</defaultRoles>"],
                               timeout=_STATE_POLL_S,
                               ctx="the root's sessionModule is Extended; its other states are kept",
                               fixture_rel=TESTS_PROJECT_REL)
        _assert_module_state_key(r, "the extension root's module reports its state")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("a write into the extension's session module")
        raise
    else:
        restore_extension_fixture("a write into the extension's session module")


def _remove_root_extension_block(mdo_rel):
    """Remove the extension ROOT's own extension block from its .mdo on disk - the shape of a root an
    earlier create_project made from a new configuration (#706) - keeping every other byte, line ends
    included. Returns the removed block, so the caller can check what was in it."""
    path = os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), *mdo_rel.split("/"))
    with open(path, encoding="utf-8", newline="") as f:
        text = f.read()
    start = text.find(_ROOT_BLOCK_OPEN)
    if start < 0:
        raise E2EAssertion("setup failed: %s carries no %s" % (mdo_rel, _ROOT_BLOCK_OPEN))
    end = text.index("</extension>", start) + len("</extension>")
    first = text.rfind("\n", 0, start) + 1
    after = text.find("\n", end) + 1
    if text[first:start].strip() or text[end:after].strip():
        raise E2EAssertion("setup failed: the root's extension block does not stand on lines of its own "
                           "in %s" % mdo_rel)
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text[:first] + text[after:])
    return text[start:end]


def _read_extension_bytes(rel):
    """The raw bytes of a file in the extension fixture - for a check that the file was left byte for byte."""
    with open(os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), *rel.split("/")), "rb") as f:
        return f.read()


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_adopted_root_without_its_extension_block_answers_a_success_with_a_note():
    """An extension root adopted with NO extension block in its .mdo - the shape of a root an earlier
    create_project made from a new configuration (#706) - has no place for a module state. A write of its
    session module is still a SUCCESS - the text is written - and says what it found: `moduleExtensionState:
    noExtensionBlock` and a note that names the root and the missing block, says that EDT's wizard and
    create_project make roots with the block while an earlier create_project did not, and gives the way out -
    recreating the extension, and no property state to set in EDT (#747 round 3: red on a jar without it at
    those assertions). The .mdo is left byte for byte: no state is
    recorded and no block is created.

    The block is removed on disk and brought into the model with clean_project, the deterministic
    re-import. That also proves live what the unit tests only mock: EDT's adopted-property service
    answers a missing block without throwing. Red on a jar without #711: a plain success without the
    key."""
    mdo = "src/Configuration/Configuration.mdo"
    module = module_file("Configuration/SessionModule.bsl", "Configuration", "SessionModule")
    ctx = "a write into the session module of an extension root without its extension block"
    try:
        block = _remove_root_extension_block(mdo)
        if "<sessionModule>" in block:
            raise E2EAssertion("precondition: the fixture root must not carry a sessionModule state yet")
        settle_or_fail("the extension before its root is re-imported without the block")
        assert_ok(clean_call({"projectName": TESTS_PROJECT}),
                  "re-import the extension root without its extension block")
        settle_or_fail("the extension after its root was re-imported without the block")
        before = _read_extension_bytes(mdo)

        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(module),
            "mode": "replace", "source": "Procedure tests_SessionProbe()\nEndProcedure\n",
        })
        if r.is_error:
            raise E2EAssertion("a root without its extension block must answer a success - the text is "
                               "written - not an error:\n%s" % (r.error_text() or "")[:600])
        text = r.text or ""
        if "moduleExtensionState: noExtensionBlock" not in text:
            why = ("another key: EDT's model of the re-imported root carries an extension block after all - "
                   "the test's premise failed, not the step" if _STATE_KEY in text
                   else "a plain success: nothing checked the module's state")
            raise E2EAssertion("expected moduleExtensionState: noExtensionBlock for a root without its "
                               "extension block (%s); got:\n%s" % (why, text[:600]))
        assert_contains(text, "the extension's root object (Configuration)", "the note names the root")
        assert_contains(text, "there is no extension block in src/Configuration/Configuration.mdo",
                        "the note names the missing block and its .mdo")
        assert_contains(text, "the module state cannot be recorded", "the note says no state could be recorded")
        assert_contains(text, "new-extension wizard", "the note says which roots carry the block")
        assert_contains(text, "and so does one that create_project creates",
                        "the note says create_project's roots carry the block too (#747 round 3)")
        assert_contains(text, "a root made by an earlier version of create_project",
                        "the note names the roots that lack the block")
        assert_contains(text, "recreate the extension with create_project", "the note gives the way out")
        assert_not_contains(text, "default language",
                            "no property state set in EDT is advised: on such a root a Checked default language is a "
                            "critical error that stops EDT from updating an infobase")
        assert_not_contains(text, "one of the root's properties",
                            "not just any of the root's properties: 'Extended configuration object' gets a block "
                            "of another class")
        _assert_no_removed_claim(text, ctx)
        assert_contains(read_fixture_file(TESTS_PROJECT_REL, "src/" + module), "tests_SessionProbe",
                        "the module text itself is on disk")
        if _read_extension_bytes(mdo) != before:
            raise E2EAssertion("the root's .mdo must be left byte for byte - no state recorded, no block "
                               "created:\n%s" % read_fixture_file(TESTS_PROJECT_REL, mdo)[:600])
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


def _plant_module_state(mdo_rel, state):
    """Plant <module>STATE</module> in an adopted common module's extension block on disk, on its own
    line right after the block's first line, keeping every other byte, line ends included - a state
    the author set in EDT. Returns the planted text."""
    path = os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), *mdo_rel.split("/"))
    with open(path, encoding="utf-8", newline="") as f:
        text = f.read()
    if text.count(_DRY_SIGNAL_BLOCK_ANCHOR) != 1:
        raise E2EAssertion("setup failed: %s carries %d x %s" % (mdo_rel, text.count(_DRY_SIGNAL_BLOCK_ANCHOR),
                                                                  _DRY_SIGNAL_BLOCK_ANCHOR))
    if "<module>" in text:
        raise E2EAssertion("precondition: the adopted module must carry no module state yet:\n%s" % text[:600])
    nl = "\r\n" if "\r\n" in text else "\n"
    start = text.index(_DRY_SIGNAL_BLOCK_ANCHOR)
    indent = text[text.rfind("\n", 0, start) + 1:start]
    end = start + len(_DRY_SIGNAL_BLOCK_ANCHOR)
    planted = text[:end] + nl + indent + "<module>%s</module>" % state + text[end:]
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(planted)
    return planted


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_adopted_module_in_state_checked_is_kept_and_named():
    """A module state the author set - Checked - is left exactly as it is, and the write answers a
    SUCCESS that names it - `moduleExtensionState: keptChecked` and a note - never an error: the text
    is written. The .mdo is left byte for byte.

    The state is planted in the adopted DrySignal's .mdo and brought into the model with clean_project,
    the deterministic re-import (EDT's own listener acts only on None, so it leaves Checked alone). Red
    on a jar without #711: a plain success without the key."""
    ctx = "a write into an adopted module whose state is Checked"
    try:
        _adopt("CommonModule.DrySignal", "adopt the base common module DrySignal")
        poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED, _DRY_SIGNAL_BLOCK_ANCHOR],
                               ctx="the adopted DrySignal has its own .mdo with its extension block",
                               fixture_rel=TESTS_PROJECT_REL)
        settle_or_fail("the extension after the adoption")
        _plant_module_state(_DRY_SIGNAL_MDO, "Checked")
        settle_or_fail("the extension before its re-import with the planted state")
        assert_ok(clean_call({"projectName": TESTS_PROJECT}),
                  "re-import the extension with the planted Checked state")
        settle_or_fail("the extension after its re-import with the planted state")
        before = _read_extension_bytes(_DRY_SIGNAL_MDO)
        if b"<module>Checked</module>" not in before:
            raise E2EAssertion("precondition: the re-imported .mdo must still carry the planted Checked state")

        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE),
            "mode": "replace", "source": _INTERCEPTOR,
        })
        assert_ok(r, "a module state left as it is is no failure: the text is written")
        text = r.text or ""
        if "moduleExtensionState: keptChecked" not in text:
            raise E2EAssertion("expected moduleExtensionState: keptChecked for a Checked module (a plain success "
                               "means nothing checked the module's state); got:\n%s" % text[:600])
        assert_contains(text, "is Checked (<module>Checked</module> in " + _DRY_SIGNAL_MDO,
                        "the note names the state and its .mdo")
        assert_contains(text, "was left as it is", "the note says the state was left as it is")
        assert_contains(text, "like EDT's own listener, this tool only switches a module's state from None to Extended",
                        "the note compares the step with EDT's listener, which asks for None first as well")
        _assert_no_removed_claim(text, ctx)
        assert_contains(read_fixture_file(TESTS_PROJECT_REL, "src/" + _DRY_SIGNAL_MODULE), "tests_TestBefore",
                        "the interceptor text itself is on disk")
        if _read_extension_bytes(_DRY_SIGNAL_MDO) != before:
            raise E2EAssertion("a state left as it is must leave the .mdo byte for byte:\n%s"
                               % read_fixture_file(TESTS_PROJECT_REL, _DRY_SIGNAL_MDO)[:600])
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture(ctx)
        raise
    else:
        restore_extension_fixture(ctx)


def _disk_shape(rel):
    """What a file of the extension fixture holds on disk right now, for the message of a rollback that was not
    done: its size, whether it starts with a BOM and its line breaks - enough to see WHO saved it and how."""
    try:
        raw = _read_extension_bytes(rel)
    except OSError as e:
        return "%s is not readable (%s)" % (rel, e)
    crlf = raw.count(b"\r\n")
    return "%s on disk: %d bytes, BOM=%s, CRLF=%d, bare LF=%d" % (
        rel, len(raw), raw.startswith(b"\xef\xbb\xbf"), crlf, raw.count(b"\n") - crlf)


def _reject_payload(r, ctx):
    """The JSON payload of a write that rejectOnNewMarkers refused."""
    assert_error(r, ctx)
    if isinstance(r.structured, dict) and "error" in r.structured:
        return r.structured
    try:
        return json.loads(r.text)
    except ValueError:
        raise E2EAssertion("%s: the refusal is not a JSON payload:\n%s" % (ctx, (r.text or "")[:600]))


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_reject_on_new_markers_in_an_adopted_module_leaves_its_state_and_keeps_a_clean_write():
    """#1067 part B with an adopted module. With a level the order is write, report, decide; the
    adopted-module step runs only for a kept write. So: a rejected write leaves the adopted .mdo without
    `<module>Extended</module>` and the module as it was, and a clean interceptor at `all` is kept and
    switched to Extended - which proves the markers the report reads BEFORE the step carry nothing the
    step would remove (a marker of a not-yet-Extended module would reject every write at `all`).

    The rollback is checked on the RAW bytes in both shapes: the first rejected write creates the module
    (the rollback deletes it), the last one edits the existing, Extended module (the rollback restores it).
    The rollback proves that the file holds exactly the bytes its own write left, so this test is red with
    `rollbackReason: moduleChanged` if anything rewrites an adopted module after a write, even with the
    same text."""
    broken = '&Before("Test")\nProcedure tests_TestBefore()\n\tA = (1 + ;\nEndProcedure\n'
    try:
        _adopt("CommonModule.DrySignal", "adopt the base common module DrySignal")
        adopted = poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED],
                                         ctx="the adopted DrySignal has its own .mdo in the extension",
                                         fixture_rel=TESTS_PROJECT_REL)
        module_path = os.path.join(REPO_ROOT, *TESTS_PROJECT_REL.split("/"), "src", *_DRY_SIGNAL_MODULE.split("/"))
        existed = os.path.exists(module_path)
        before = _read_extension_bytes("src/" + _DRY_SIGNAL_MODULE) if existed else None

        r = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE), "mode": "replace",
            "overwrite": True, "skipSyntaxCheck": True, "source": broken, "rejectOnNewMarkers": "errors",
        })
        if not r.is_error and "newMarkerCheck: undecided" in (r.text or ""):
            raise E2ESkip("EDT did not finish validating the adopted module within the budget")
        data = _reject_payload(r, "a parser error in the adopted module at rejectOnNewMarkers=errors")
        if data.get("status") != "rejected" or data.get("rollback") != "done":
            raise E2EAssertion("expected a rejected write with a done rollback (%s):\n%s"
                               % (_disk_shape("src/" + _DRY_SIGNAL_MODULE), json.dumps(data)[:800]))
        if _STATE_KEY in data:
            raise E2EAssertion("a rejected write must not run the adopted-module step:\n%s" % json.dumps(data)[:800])
        if os.path.exists(module_path) != existed or (existed and _read_extension_bytes(
                "src/" + _DRY_SIGNAL_MODULE) != before):
            raise E2EAssertion("the rejected write did not leave the adopted module as it was")
        mdo = read_fixture_file(TESTS_PROJECT_REL, _DRY_SIGNAL_MDO)
        if "<module>Extended</module>" in mdo or mdo != adopted:
            raise E2EAssertion("a rejected write changed the adopted .mdo:\n%s" % mdo[:600])

        kept = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE), "mode": "replace",
            "overwrite": True, "source": _INTERCEPTOR, "rejectOnNewMarkers": "all",
        })
        if not kept.is_error and "newMarkerCheck: undecided" in (kept.text or ""):
            raise E2ESkip("EDT did not finish validating the adopted module within the budget")
        assert_ok(kept, "a clean interceptor at rejectOnNewMarkers=all")
        assert_contains(kept.text, "newMarkerCheck: passed", "no new marker in the adopted module")
        _assert_module_state_key(kept, "a kept write runs the adopted-module step")
        poll_disk_contains_all(_DRY_SIGNAL_MDO, [_ADOPTED, "<module>Extended</module>"],
                               timeout=_STATE_POLL_S, ctx="the kept write switched the module to Extended",
                               fixture_rel=TESTS_PROJECT_REL)

        # A guarded write does not FORCE: the next one into the same adopted module, right after the write and
        # the export of its owner's .mdo, must still go through instead of being refused as a stale module.
        again = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE), "mode": "append",
            "source": "\n// e2e-1067-second-guarded-write\n", "rejectOnNewMarkers": "all",
        })
        if not again.is_error and "newMarkerCheck: undecided" in (again.text or ""):
            raise E2ESkip("EDT did not finish validating the adopted module within the budget")
        assert_ok(again, "a second guarded write into the adopted module")
        assert_contains(read_fixture_file(TESTS_PROJECT_REL, "src/" + _DRY_SIGNAL_MODULE),
                        "e2e-1067-second-guarded-write", "the second guarded write is on disk")

        # The module exists now and is Extended. A rejected write into it comes back byte for byte.
        raw = _read_extension_bytes("src/" + _DRY_SIGNAL_MODULE)
        undone = call("write_module_source", {
            "projectName": TESTS_PROJECT, **module_address(_DRY_SIGNAL_MODULE), "mode": "append",
            "skipSyntaxCheck": True, "source": "\nProcedure tests_Broken1067()\n\tA = (1 + ;\nEndProcedure\n",
            "rejectOnNewMarkers": "errors",
        })
        if not undone.is_error and "newMarkerCheck: undecided" in (undone.text or ""):
            raise E2ESkip("EDT did not finish validating the adopted module within the budget")
        data = _reject_payload(undone, "a parser error appended to the existing adopted module")
        if data.get("status") != "rejected" or data.get("rollback") != "done":
            raise E2EAssertion("expected a rejected write with a done rollback of the existing adopted "
                               "module (%d bytes before the call; %s):\n%s"
                               % (len(raw), _disk_shape("src/" + _DRY_SIGNAL_MODULE), json.dumps(data)[:800]))
        after = _read_extension_bytes("src/" + _DRY_SIGNAL_MODULE)
        if after != raw:
            raise E2EAssertion("the rejected write did not leave the existing adopted module byte for byte: %d "
                               "bytes before, %d after" % (len(raw), len(after)))
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("rejectOnNewMarkers in an adopted module")
        raise
    else:
        restore_extension_fixture("rejectOnNewMarkers in an adopted module")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_own_and_base_modules_carry_no_module_state():
    """The guard: only an ADOPTED object's module is touched. A module of the extension's OWN object
    and a module of the base configuration answer exactly as before - no key - and the own object's
    .mdo is left byte for byte. Passes on master by design; dropping the ADOPTED check turns it red."""
    own_mdo = "src/CommonModules/tests_MathHelper/tests_MathHelper.mdo"
    try:
        before = read_fixture_file(TESTS_PROJECT_REL, own_mdo)
        own = call("write_module_source", {
            "projectName": TESTS_PROJECT, "fqn": "CommonModule.tests_MathHelper",
            "mode": "append", "source": "// e2e_711_own_module\n",
        })
        assert_ok(own, "append to the extension's own common module")
        assert_not_contains(own.text, _STATE_KEY, "the extension's own module has no adopted state to report")
        if read_fixture_file(TESTS_PROJECT_REL, own_mdo) != before:
            raise E2EAssertion("a write into the extension's own module must not touch its .mdo")

        base = call("write_module_source", {
            "projectName": PROJECT, "fqn": FQN,
            "mode": "append", "source": "// e2e_711_base_module\n",
        })
        assert_ok(base, "append to a base configuration module")
        assert_not_contains(base.text, _STATE_KEY, "a base configuration module has no module state to report")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("a write into the extension's own module")
        raise
    else:
        restore_extension_fixture("a write into the extension's own module")


def _assert_case_variants_write_existing_module(canonical_name, variants):
    """Check disk immediately; the write-metadata harness restores the fixture and model."""
    relative = "src/CommonModules/%s/Module.bsl" % canonical_name
    path = os.path.join(PROJECT_DIR, *relative.split("/"))
    modules = os.path.dirname(os.path.dirname(path))
    folder = os.path.dirname(path)
    object_names = set(os.listdir(modules))
    file_names = set(os.listdir(folder))
    markers = []
    for index, variant in enumerate(variants):
        marker = "// e2e_550_existing_file_%d" % index
        mode = "append" if index == 0 else "replace"
        previous = list(markers)
        markers = markers + [marker] if mode == "append" else [marker]
        address = ({"fqn": "commonmodule.%s" % variant, "moduleType": "MODULE"} if index == 0
                   else {"fqn": "CommonModule.%s" % variant})
        result = call("write_module_source", {
            "projectName": PROJECT, **address,
            "mode": mode, "source": marker + "\n", "overwrite": mode == "replace",
        })
        assert_ok(result, "write using an object Name and kind in another case")
        # No intervening MCP call or polling may hide an early return or a write to a sibling.
        contents = read_disk(relative)
        for expected in markers:
            assert_contains(contents, expected, "the canonical existing file must contain the written source")
        if mode == "replace":
            for replaced in previous:
                assert_not_contains(contents, replaced, "replace must overwrite the canonical existing file")
        assert set(os.listdir(modules)) == object_names, "no differently-cased object folder may be created"
        assert set(os.listdir(folder)) == file_names, "no differently-cased module file may be created"
        assert_diff_contains(marker, "the write must persist on disk before the tool returns")
        assert_diff_paths([PROJECT_REL + "/" + relative], "the canonical tracked file must be changed")
        assert_contains(result.text, "fqn: CommonModule.%s\nmoduleType: Module\n" % canonical_name,
                        "the response must teach the caller the canonical module address")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_english_case_variants_write_the_real_existing_file():
    _assert_case_variants_write_existing_module("OK", ("ok", "Ok"))


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_russian_case_variants_write_the_real_existing_file():
    _assert_case_variants_write_existing_module("Вычисление", ("ВЫЧИСЛЕНИЕ", "вычисление"))


def _assert_first_module_uses_existing_object_folder(address):
    """A missing module of an existing object is created under its real folder, never a case-variant sibling."""
    relative = "src/Catalogs/Catalog/ObjectModule.bsl"
    catalogs = os.path.join(PROJECT_DIR, "src", "Catalogs")
    canonical = os.path.join(PROJECT_DIR, *relative.split("/"))
    before = set(os.listdir(catalogs))
    assert not os.path.exists(canonical), "the committed fixture must have no object module"
    marker = "// e2e_550_first_object_module"
    result = call("write_module_source", {
        "projectName": PROJECT, **address, "mode": "replace", "source": marker + "\n",
    })
    assert_ok(result, "create the first module with an object name in another case")
    # Read disk once before any other tool call; the harness owns the fixture reset.
    contents = read_disk(relative)
    assert_contains(contents, marker, "replace must create the module inside the real object folder")
    after = os.listdir(catalogs)
    assert set(after) == before, "first-module creation must not introduce another object folder"
    assert [name for name in after if name.casefold() == "catalog"] == ["Catalog"], after
    assert_contains(result.text, "fqn: Catalog.Catalog\nmoduleType: ObjectModule\n",
                    "echo the canonical creation target")
    assert_not_contains(result.text, ".bsl", "the answer names no file")
    readback = call("read_module_source", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog", "moduleType": "ObjectModule",
    })
    assert_ok(readback, "read the module from its canonical location")
    assert_contains(readback.text, marker, "the created module must be readable through EDT")


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_replace_creates_first_module_under_wrong_case_existing_object():
    _assert_first_module_uses_existing_object_folder({"fqn": "Catalog.cATALOG", "moduleType": "objectmodule"})


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_russian_tokens_create_first_module_under_real_object_folder():
    _assert_first_module_uses_existing_object_folder({
        "fqn": "Справочник.catalog", "moduleType": "МодульОбъекта",
    })


@e2e_test(tool="write_module_source", kind="write-metadata")
def test_delete_module_rechecks_hash_and_removes_only_the_blank_owned_module():
    obj = module_file("Catalogs/Catalog/ObjectModule.bsl", "Catalog.Catalog", "ObjectModule")
    mgr = module_file("Catalogs/Catalog/ManagerModule.bsl", "Catalog.Catalog", "ManagerModule")
    owner = os.path.join(PROJECT_DIR, "src", "Catalogs", "Catalog", "Catalog.mdo")
    obj_path = os.path.join(PROJECT_DIR, "src", *obj.split("/"))
    mgr_path = os.path.join(PROJECT_DIR, "src", *mgr.split("/"))
    with open(owner, "rb") as saved:
        owner_before = saved.read()

    for module, text in ((obj, ""), (mgr, "// This comment must stay.\n")):
        assert_ok(call("write_module_source", {
            "projectName": PROJECT, **module_address(module), "mode": "replace", "source": text,
        }), "seed optional catalog module")
    with open(mgr_path, "rb") as saved:
        manager_before = saved.read()

    deletion = {"projectName": PROJECT, "mode": "deleteModule"}
    assert_error(call("write_module_source", {**deletion, **module_address(obj),
                                              "expectedHash": "0000000000000000"}), "stale hash")
    assert os.path.isfile(obj_path), "stale hash must preserve the blank file"

    nonblank = call("write_module_source", {**deletion, **module_address(mgr),
                                           "expectedHash": _read_content_hash(mgr)})
    assert_error(nonblank, "comments are source too")
    assert_contains(nonblank.text, "only removes a blank module", "why the sibling is unchanged")
    assert_error(call("write_module_source", {**deletion, "fqn": FQN,
                                             "expectedHash": _read_content_hash()}), "required module kind")

    removed = call("write_module_source", {**deletion, "fqn": "Справочник.Catalog", "moduleType": "МодульОбъекта",
                                           "expectedHash": _read_content_hash(obj)})
    assert_ok(removed, "remove blank module")
    assert_contains(removed.text, "tool: write_module_source\nprojectName: " + PROJECT
                    + "\nfqn: Catalog.Catalog\nmoduleType: ObjectModule\nmode: deleteModule\nstatus: ",
                    "the deletion names the module by its canonical address")
    assert_contains(removed.text, "deletedFile: ", "the deletion reports the removed file")
    assert not os.path.exists(obj_path), "successful response must mean immediately absent on disk"
    with open(owner, "rb") as saved:
        assert saved.read() == owner_before, "the owner .mdo must stay byte identical"
    with open(mgr_path, "rb") as saved:
        assert saved.read() == manager_before, "the manager module must stay byte identical"
    listing = call("list_modules", {"projectName": PROJECT, "metadataType": "catalogs", "fqn": "Catalog.Catalog"})
    assert_ok(listing, "list modules immediately after deletion")
    assert_not_contains(listing.text, "| Catalog.Catalog | ObjectModule |",
                        "EDT should already have removed the module resource")
    assert_contains(listing.text, "| Catalog.Catalog | ManagerModule |", "other modules stay listed")
