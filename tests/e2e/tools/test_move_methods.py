"""Black-box checks of the common-module move, including the saved files the plan authorizes (#1637)."""

from harness import (
    PROJECT, TESTS_PROJECT, TESTS_PROJECT_REL,
    assert_contains, assert_error, assert_error_quality, assert_no_diff, assert_not_contains,
    assert_ok, assert_tree_unchanged, call, e2e_test, follow_pending, module_address, module_file,
    problem_table_rows, read_disk, read_fixture_file, restore_extension_fixture, settle_or_fail,
    tree_snapshot, _module_revision,
)


SOURCE = module_file("CommonModules/E2E1637Старый/Module.bsl", "CommonModule.E2E1637Старый", "Module")
TARGET = module_file("CommonModules/E2E1637New/Module.bsl", "CommonModule.E2E1637New", "Module")
USER = module_file("CommonModules/E2E1637User/Module.bsl", "CommonModule.E2E1637User", "Module")
# These three optional modules have no source file in the committed catalog.
OBJECT = module_file("Catalogs/Catalog/ObjectModule.bsl", "Catalog.Catalog", "ObjectModule")
MANAGER = module_file("Catalogs/Catalog/ManagerModule.bsl", "Catalog.Catalog", "ManagerModule")
FORM = module_file("Catalogs/Catalog/Forms/ItemForm/Module.bsl", "Catalog.Catalog.Form.ItemForm", "Module")
EXT_USER = module_file("CommonModules/tests_MathHelper/Module.bsl", "CommonModule.tests_MathHelper", "Module")
METHOD = "E2E1637Пуск"
READ = "E2E1637Read"
ARGS = {"projectName": PROJECT, "fromFqn": "ОбщийМодуль.E2E1637Старый", "toFqn": TARGET.fqn,
        "methodNames": [METHOD]}
FIRST = "// Keep the public documentation.\nПроцедура E2E1637Пуск() Экспорт\nКонецПроцедуры\n"
SECOND = "Function E2E1637Read() Export\n\tReturn 7;\nEndFunction\n"
REMAINING = "Procedure E2E1637Keep() Export\n\te2e1637пуск();\nEndProcedure\n"
CALL = "E2E1637Старый.E2E1637Пуск();"
NEW_CALL = "E2E1637New.E2E1637Пуск();"


def _move(args):
    return follow_pending(call("move_methods", args), "move_methods", writes=args.get("confirm") is True)


def _answer(args, status):
    result = _move(args)
    assert_ok(result, status)
    payload = result.structured
    assert isinstance(payload, dict) and payload.get("success") is True, payload
    assert payload.get("status") == status, payload
    return payload


def _preview(args):
    payload = _answer(args, "preview")
    assert payload["complete"] is True and payload["canConfirm"] is True, payload
    assert payload["blockers"] == [] and payload["totalMetadata"] == 0, payload
    assert isinstance(payload["contentHash"], str) and payload["contentHash"], payload
    return payload


def _common(*modules):
    for module in modules:
        name = module.fqn.split(".")[1]
        created = call("create_metadata", {"projectName": PROJECT, "fqn": module.fqn, "commonModuleKind": "Server"})
        assert_ok(created, "create " + module.fqn)
        descriptor = read_disk("src/CommonModules/%s/%s.mdo" % (name, name))
        assert_contains(descriptor, "<name>%s</name>" % name, "on-disk common-module owner")
        assert_contains(descriptor, "<server>true</server>", "server context")
    settle_or_fail("creating the common modules for a move")
    details = call("get_metadata_details", {"projectName": PROJECT, "objectFqns": [m.fqn for m in modules]})
    assert_ok(details, "read the new common modules back from EDT")
    for module in modules:
        assert_contains(details.text, module.fqn.split(".")[1], "the model resolves each new common module")


def _seed(module, text, project=PROJECT, mode="create"):
    seeded = follow_pending(call("write_module_source", {
        "projectName": project, **module_address(module), "mode": mode, "source": text,
        "awaitMarkers": False, "rejectOnNewMarkers": "none",
    }), "seed " + module.fqn, writes=True)
    assert_ok(seeded, "seed " + module.fqn)
    saved = _disk(module, project)
    if mode == "create":
        assert saved == text, (module, saved)
    else:
        assert saved.endswith(text), (module, saved)
    return saved


def _disk(module, project=PROJECT):
    path = "src/" + module
    text = read_disk(path) if project == PROJECT else read_fixture_file(TESTS_PROJECT_REL, path)
    return text.removeprefix("\ufeff")


def _receipt(payload, expected):
    modules = payload["modules"]
    assert len(modules) == len(expected), modules
    for (project, module), status in expected.items():
        rows = [r for r in modules if (r["projectName"], r["fqn"], r["moduleType"]) ==
                (project, module.fqn, module.module_type)]
        assert len(rows) == 1 and rows[0]["status"] == status, (module, modules)
        revision = _module_revision({"projectName": project, **module_address(module)})
        assert revision and rows[0]["contentHash"] == revision[0], (rows, revision)


def _check_model(module, present, absent=()):
    structure = call("get_module_structure", {"projectName": PROJECT, **module_address(module)})
    assert_ok(structure, "EDT structure of " + module.fqn)
    assert_contains(structure.text, "### Methods", "methods read back through the model")
    for name in present:
        assert_contains(structure.text, name, "expected declaration in " + module.fqn)
    for name in absent:
        assert_not_contains(structure.text, name, "unexpected declaration in " + module.fqn)


def _errors(modules, when):
    """The error rows of these modules. EDT reports "ready" before the checks of a new module end, so check first."""
    owners = sorted({".".join(m.fqn.split(".")[:2]) for m in modules})
    checked = follow_pending(call("revalidate_objects", {"projectName": PROJECT, "objects": owners,
                                                          "waitSeconds": 45}), when)
    assert_ok(checked, when)
    assert_contains(checked.text, "## Validated (%d)" % len(owners), when)
    errors = call("get_project_errors", {"projectName": PROJECT, "severity": "ERRORS",
                                          "modules": [module_address(m) for m in modules]})
    assert_ok(errors, when)
    return problem_table_rows(errors.text)


@e2e_test(tool="move_methods", kind="write-metadata")
def test_two_methods_and_every_kind_of_caller_are_moved_only_after_a_current_preview():
    _common(SOURCE, TARGET, USER)
    _seed(SOURCE, FIRST + SECOND + REMAINING)
    existing = "Procedure E2E1637Existing() Export\n\t" + CALL + "\nEndProcedure\n"
    _seed(TARGET, existing)
    # A full page of genuine calls, then another one on the same line as both text-only occurrences.
    ordinary = "Procedure E2E1637Use() Export\n" + ("\t" + CALL + "\n") * 50
    same_line = '\tA = "E2E1637Старый.E2E1637Пуск"; ' + CALL + " // " + CALL + "\nEndProcedure\n"
    _seed(USER, ordinary + same_line)
    # A server module is undefined in the thick client, so the usual guard keeps these two modules free of errors.
    obj = ("#If Server Or ExternalConnection Then\nProcedure E2E1637Object()\n\tA = e2e1637старый.E2E1637READ();\n"
           "EndProcedure\n#EndIf\n")
    manager = ("#Если Сервер Или ВнешнееСоединение Тогда\nПроцедура E2E1637Менеджер()\n\tE2E1637Старый.e2e1637пуск();\n"
               "КонецПроцедуры\n#КонецЕсли\n")
    form = "&AtServer\nProcedure E2E1637Form()\n\t" + CALL + "\nEndProcedure\n"
    for module, content in ((OBJECT, obj), (MANAGER, manager), (FORM, form)):
        _seed(module, content)
    settle_or_fail("settle callers before preview")
    modules = [SOURCE, TARGET, USER, OBJECT, MANAGER, FORM]
    existing_errors = _errors(modules, "check the callers before the move")
    assert existing_errors == [], existing_errors
    before = tree_snapshot()
    args = {**ARGS, "methodNames": [METHOD.lower(), READ], "limit": 50}
    page = _preview({**args, "waitSeconds": 0})
    assert page["projects"] == [PROJECT] and TESTS_PROJECT in page["skippedProjects"], page
    assert (page["total"], page["totalCalls"], page["totalText"], page["nextOffset"]) == (58, 56, 2, 50), page
    token = page["contentHash"]
    tail = _preview({**args, "expectedHash": token, "offset": page["nextOffset"]})
    assert tail["contentHash"] == token and tail["total"] == 58 and "nextOffset" not in tail, tail
    rows = page["calls"] + tail["calls"]
    assert [r["index"] for r in rows] == list(range(56)), rows
    assert all(r["projectName"] == PROJECT and r["skippable"] is True for r in rows), rows
    locations = [(r["fqn"], r["moduleType"], r["line"], r["oldText"], r["newText"]) for r in rows]
    expected = [
        (SOURCE.fqn, "Module", 8, "e2e1637пуск", "E2E1637New.e2e1637пуск"),
        (TARGET.fqn, "Module", 2, CALL[:-3], NEW_CALL[:-3]),
        (OBJECT.fqn, "ObjectModule", 3, "e2e1637старый.E2E1637READ", "E2E1637New.E2E1637READ"),
        (MANAGER.fqn, "ManagerModule", 3, "E2E1637Старый.e2e1637пуск", "E2E1637New.e2e1637пуск"),
        (FORM.fqn, "Module", 3, CALL[:-3], NEW_CALL[:-3]),
    ] + [(USER.fqn, "Module", line, CALL[:-3], NEW_CALL[:-3]) for line in range(2, 53)]
    assert sorted(locations) == sorted(expected), locations
    assert [(r["fqn"], r["line"], r["reason"]) for r in tail["textOnly"]] == [
        (USER.fqn, 52, "String literal"), (USER.fqn, 52, "Comment")], tail
    assert_tree_unchanged(before, "neither preview page may write anything")

    # The call sites stay identical. Only a check against the whole saved caller can catch this.
    manager = _seed(MANAGER, "// edit between preview and confirm\n", mode="append")
    settle_or_fail("change one caller between preview and confirm")
    edited = tree_snapshot()
    stale = _move({**args, "confirm": True, "expectedHash": token})
    assert_error_quality(assert_error(stale, "stale caller"),
                         names=["expectedHash", MANAGER.fqn, "ManagerModule"],
                         suggests=["Nothing was written", "Preview"])
    assert_tree_unchanged(edited, "no other module may change on a stale caller")
    current = _preview(args)
    assert current["contentHash"] != token, current
    result = _answer({**args, "confirm": True, "expectedHash": current["contentHash"]}, "applied")
    assert result["totalCalls"] == 56 and result["disabledIndices"] == [], result
    assert _disk(SOURCE) == REMAINING.replace("e2e1637пуск()", "E2E1637New.e2e1637пуск()")
    assert _disk(TARGET) == FIRST + "\n" + SECOND + "\n" + existing.replace(CALL, NEW_CALL)
    assert _disk(USER) == ordinary.replace(CALL, NEW_CALL) + same_line.replace(CALL, NEW_CALL, 1)
    assert _disk(OBJECT) == obj.replace("e2e1637старый.", "E2E1637New.")
    assert _disk(MANAGER) == manager.replace("E2E1637Старый.", "E2E1637New.")
    assert _disk(FORM) == form.replace(CALL, NEW_CALL)
    settle_or_fail("validate saved method move")
    _receipt(result, {(PROJECT, m): "changed" for m in modules})
    _check_model(SOURCE, ["E2E1637Keep"], [METHOD, READ])
    _check_model(TARGET, ["E2E1637Existing", METHOD, READ])
    after = _errors(modules, "validate every changed BSL module")
    assert after == [], after


@e2e_test(tool="move_methods", kind="write-metadata")
def test_callers_only_respects_shadowing_selected_exclusions_and_extension_scope():
    _common(SOURCE, TARGET, USER)
    _seed(SOURCE, REMAINING)
    _seed(TARGET, FIRST)
    caller = ("Procedure E2E1637Local(E2E1637Старый)\n\t" + CALL + "\nEndProcedure\n"
              "Procedure E2E1637Var()\n\tVar E2E1637Старый;\n\t" + CALL + "\nEndProcedure\n"
              "Procedure E2E1637Use()\n\t" + CALL + " " + CALL + "\nEndProcedure\n")
    _seed(USER, caller)
    # Unguarded: the server module is undefined in the thick client before and after the move, which changes nothing.
    manager = "Procedure E2E1637Manager()\n\t" + CALL + "\nEndProcedure\n"
    _seed(MANAGER, manager)
    try:
        extra = "Procedure tests_E2E1637Caller()\n\t" + CALL + "\nEndProcedure\n"
        extension = _seed(EXT_USER, extra, TESTS_PROJECT, "append")
        settle_or_fail("prepare extension and manual move")
        args = {**ARGS, "callersOnly": True}
        before = tree_snapshot()
        ext_before = tree_snapshot(fixture_rel=TESTS_PROJECT_REL)
        base = _preview(args)
        assert base["totalCalls"] == 4 and TESTS_PROJECT in base["skippedProjects"], base
        args["scope"] = "projectAndExtensions"
        all_projects = _preview(args)
        assert TESTS_PROJECT in all_projects["projects"] and all_projects["totalCalls"] == 5, all_projects
        rows = all_projects["calls"]
        assert [(r["fqn"], r["line"]) for r in rows if r["projectName"] == PROJECT] == [
            (SOURCE.fqn, 2), (MANAGER.fqn, 2), (USER.fqn, 9), (USER.fqn, 9)], rows
        assert [r["fqn"] for r in rows if r["projectName"] == TESTS_PROJECT] == [EXT_USER.fqn], rows
        assert [r["line"] for r in all_projects["textOnly"] if r["fqn"] == USER.fqn] == [2, 6], all_projects
        assert_tree_unchanged(before, "manual previews do not write the base")
        assert_tree_unchanged(ext_before, "manual previews do not write the extension", fixture_rel=TESTS_PROJECT_REL)
        disabled = [r["index"] for r in rows if r["fqn"] == USER.fqn][1]
        result = _answer({**args, "confirm": True, "expectedHash": all_projects["contentHash"],
                          "disableIndices": str(disabled), "waitSeconds": 0}, "applied")
        assert result["disabledIndices"] == [disabled], result
        assert _disk(USER) == caller.replace(CALL + " " + CALL, NEW_CALL + " " + CALL)
        assert _disk(SOURCE) == REMAINING.replace("e2e1637пуск()", "E2E1637New.e2e1637пуск()")
        assert _disk(TARGET) == FIRST
        assert _disk(MANAGER) == manager.replace(CALL, NEW_CALL)
        assert _disk(EXT_USER, TESTS_PROJECT) == extension.replace(CALL, NEW_CALL)
        _receipt(result, {(PROJECT, SOURCE): "changed", (PROJECT, TARGET): "unchanged",
                          (PROJECT, MANAGER): "changed", (PROJECT, USER): "changed", (TESTS_PROJECT, EXT_USER): "changed"})
        _check_model(TARGET, [METHOD])
    finally:
        restore_extension_fixture("move_methods on the extension caller")


@e2e_test(tool="move_methods", kind="write-metadata")
def test_an_unsafe_body_a_conditional_declaration_and_a_collision_cannot_be_confirmed():
    _common(SOURCE, TARGET)
    private = "Procedure E2E1637Private()\nEndProcedure\n"
    calls_private = "Procedure E2E1637Depends() Export\n\tE2E1637Private();\nEndProcedure\n"
    _seed(SOURCE, private + calls_private + FIRST + "#If Server Then\n" + SECOND + "#EndIf\n")
    _seed(TARGET, FIRST)
    settle_or_fail("check rejected declarations")
    before = tree_snapshot()
    for name, why in (("E2E1637Depends", "non-exported"), (READ, "#If"), (METHOD, "already declares")):
        result = _answer({**ARGS, "methodNames": [name]}, "preview")
        assert result["canConfirm"] is False and "contentHash" not in result, result
        reasons = "\n".join(result["blockers"])
        assert_contains(reasons, name, "name the blocked method")
        assert_contains(reasons, why, "explain why the move is unsafe")
    assert_tree_unchanged(before, "unsafe moves keep both declarations")
    _check_model(SOURCE, [METHOD, READ, "E2E1637Depends"])
    _check_model(TARGET, [METHOD], [READ, "E2E1637Depends"])


@e2e_test(tool="move_methods", kind="read")
def test_invalid_addresses_names_and_confirmation_options_never_write():
    for key in ARGS:
        missing = {k: v for k, v in ARGS.items() if k != key}
        assert_error_quality(assert_error(_move(missing), "missing " + key), names=[key], suggests=["required"])
    probes = [
        ({"projectName": "E2E1637AbsentProject"}, "E2E1637AbsentProject", "list_projects"),
        ({"fromFqn": "Catalog.Catalog"}, "fromFqn", "common module"),
        ({"fromFqn": "CommonModule.Calc", "toFqn": "CommonModule.Calc"}, "toFqn", "distinct"),
        ({"methodNames": []}, "methodNames", "array"),
        ({"methodNames": [READ, READ.lower()]}, READ, "once"),
        ({"methodNames": ["E2E%d" % i for i in range(101)]}, "methodNames", "100"),
        ({"methodNames": ["Bad.Method"]}, "methodNames", "identifiers"),
        ({"scope": "all"}, "scope", "projectAndExtensions"),
        ({"limit": 0}, "limit", "at least 1"),
        ({"waitSeconds": -1}, "waitSeconds", "from 0 to 45"),
        ({"confirm": True}, "expectedHash", "preview"),
        ({"disableIndices": "1"}, "disableIndices", "confirm"),
        ({"confirm": True, "expectedHash": "0123456789abcdef", "offset": 1}, "offset", "entire plan"),
    ]
    for override, field, hint in probes:
        error = assert_error(_move({**ARGS, **override}), "invalid " + field)
        assert_error_quality(error, names=[field], suggests=[hint])
    assert_no_diff("every refusal must preserve the fixture")
