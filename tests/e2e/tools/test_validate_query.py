"""
e2e tests for validate_query.

validate_query parses 1C:Enterprise query (QL) text in the context of a real
EDT project and reports syntax/semantic issues. It is a READ tool: it loads a
throwaway in-memory Xtext resource, validates, and unloads it — it must NEVER
mutate the project on disk. Tests that seed metadata use write-metadata isolation.

Response type is JSON (ValidateQueryTool.getResponseType() == JSON), so the
semantic payload lands in Result.structured ({valid, dcsMode, errorCount,
warningCount, infoCount, issues}); Result.text is only a bounded digest.
Tool-level failures (ToolResult.error) surface as is_error with the real
message in structuredContent.error (Result.error_text() reads it).

Fixture: TestConfiguration contains the metadata object Catalog.Catalog, so a
query against it must validate clean; a deliberately broken query must validate
DIRTY — that contrast is what proves the tool actually parses rather than
rubber-stamping.
"""

import xml.etree.ElementTree as ET

from harness import (
    dirty_calc_address,
    module_address,
    rewrite_module,
    module_file,
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_no_diff, assert_no_diff_rel, FIXTURE_REL_BY_PROJECT,
    e2e_test, PROJECT, TESTS_PROJECT, assert_diff_contains, read_disk, time,
    calls_aborted, follow_pending, read_fixture_file, restore_extension_fixture, settle_or_fail,
)


# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="validate_query", kind="read")
def test_dirty_editor_is_excluded_from_saved_queries():
    result = follow_pending(call("validate_query", dirty_calc_address()))
    assert_ok(result, "dirty Calc saved queries")
    data = result.structured
    assert data["foundCount"] == 0 and data["queries"] == [], data
    assert data["note"] == (f"An open editor has unsaved changes in /{PROJECT}/src/CommonModules/Calc/Module.bsl"
                            "; this answer shows the saved file. Save the editor to read its text."), data
    assert_no_diff()


@e2e_test(tool="validate_query", kind="read")
def test_deep_function_nesting_is_refused_before_native_parsing_fast():
    for function, select in (("ISNULL", "SELECT"), ("ЕСТЬNULL", "ВЫБРАТЬ")):
        query = select + " " + (function + "(") * 42 + "&S" + ",0)" * 42
        started = time.monotonic()
        result = call("validate_query", {
            "projectName": PROJECT, "queryText": query, "dcsMode": True,
        })
        elapsed = time.monotonic() - started
        error = assert_error(result, "deep functions must be refused before EDT parses them")
        assert_error_quality(error, names=["depth 42", "limit 16"],
                             suggests=["temporary tables", "intermediate fields"])
        assert result.structured["validationComplete"] is False, result.structured
        assert elapsed < 3.0, "lexical refusal took %.3f s" % elapsed
    assert_no_diff("depth refusal must not change the fixture")


@e2e_test(tool="validate_query", kind="read")
def test_valid_query_against_fixture_catalog_is_clean():
    # Catalog.Catalog is a real metadata object in TestConfiguration, so this
    # well-formed query must parse AND resolve with zero errors.
    r = call("validate_query", {
        "projectName": PROJECT,
        "queryText": "SELECT Ref FROM Catalog.Catalog",
    })
    assert_ok(r, "valid query against an existing catalog")

    # The semantic verdict lives in structuredContent (JSON response type).
    assert r.structured is not None, \
        "JSON tool must populate structuredContent; got: %r" % (r.text,)
    # Load-bearing: a clean query must report valid=True with no errors. If the
    # tool were broken (always-invalid, no-op, wrong payload) this fails.
    assert r.structured.get("valid") is True, \
        "expected valid=True for a correct query, got: %r" % (r.structured,)
    assert r.structured.get("errorCount") == 0, \
        "expected errorCount=0 for a correct query, got: %r" % (r.structured,)
    assert r.structured.get("issues") == [], \
        "expected no issues for a correct query, got: %r" % (r.structured,)

    # The digest text mirrors the structured keys (proves the JSON wiring, not
    # a stale 'Done' placeholder).
    assert_contains(r.text, "valid", "success digest must reflect the result keys")

    status = call("get_server_status", {})
    assert_ok(status, "check running jobs after fast validation")
    jobs = status.structured["runningJobs"]
    assert isinstance(jobs, list), jobs
    assert not any(job.get("tool") == "validate_query" for job in jobs), jobs

    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_extension_union_scope_resolves_inherited_field():
    r = call("validate_query", {
        "projectName": TESTS_PROJECT,
        "queryText": "ВЫБРАТЬ Ссылка, Наименование ИЗ Справочник.Catalog",
    })
    assert_ok(r, "extension union scope must resolve inherited fields")
    assert r.structured is not None, \
        "extension validation must return structuredContent; got: %r" % (r.text,)
    assert r.structured.get("validationState") == "VALID", r.structured
    assert r.structured.get("validationComplete") is True, r.structured
    assert r.structured.get("valid") is True, \
        "the inherited field must be valid in the union scope: %r" % (r.structured,)
    assert r.structured.get("issues") == [], \
        "the inherited field must produce no issues: %r" % (r.structured,)
    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_extension_union_scope_resolves_extension_owned_object():
    r = call("validate_query", {
        "projectName": TESTS_PROJECT,
        "queryText": "ВЫБРАТЬ Ссылка, ExtValue ИЗ Справочник.tests_ExtOnly",
        "includeFields": True,
    })
    assert_ok(r, "extension union scope must resolve extension-owned objects")
    assert r.structured is not None, \
        "extension validation must return structuredContent; got: %r" % (r.text,)
    assert r.structured.get("validationState") == "VALID", r.structured
    assert r.structured.get("validationComplete") is True, r.structured
    assert r.structured.get("unresolvedSources") == [], r.structured
    assert any(field.get("name") == "ExtValue"
               for source in r.structured.get("sources", [])
               for field in source.get("availableFields", [])), r.structured
    assert r.structured.get("valid") is True, \
        "the extension-owned object must be valid in the union scope: %r" % (r.structured,)
    assert r.structured.get("issues") == [], \
        "the extension-owned object must produce no issues: %r" % (r.structured,)
    assert r.structured.get("validationScope") == \
        ("Project '%s' (extension; base configuration '%s' requested, availability not verified)"
         % (TESTS_PROJECT, PROJECT)), \
        "validation must qualify the requested base scope: %r" % (r.structured,)
    assert_no_diff("validate_query is read-only; nothing may change on disk")
    assert_no_diff_rel(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT])


@e2e_test(tool="validate_query", kind="read")
def test_extension_union_resolves_own_and_adopted_fields_together_in_both_dialects():
    queries = (
        "SELECT E.Ref, E.ExtValue, B.Description "
        "FROM Catalog.tests_ExtOnly AS E "
        "LEFT JOIN Catalog.Catalog AS B ON E.ExtValue = B.Description",
        "ВЫБРАТЬ E.Ссылка, E.ExtValue, B.Наименование "
        "ИЗ Справочник.tests_ExtOnly КАК E "
        "ЛЕВОЕ СОЕДИНЕНИЕ Справочник.Catalog КАК B ПО E.ExtValue = B.Наименование",
    )
    for dcs_mode in (False, True):
        for query in queries:
            r = call("validate_query", {
                "projectName": TESTS_PROJECT, "queryText": query, "dcsMode": dcs_mode,
            })
            assert_ok(r, "extension-owned and inherited fields in the same query")
            assert r.structured is not None, "missing structuredContent: %r" % (r.text,)
            assert r.structured.get("validationState") == "VALID", r.structured
            assert r.structured.get("validationComplete") is True, r.structured
            assert r.structured.get("unresolvedSources") == [], r.structured
            assert r.structured.get("valid") is True, r.structured
            assert r.structured.get("issues") == [], r.structured
            assert r.structured.get("dcsMode") is dcs_mode, r.structured
    assert_no_diff()
    assert_no_diff_rel(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT])


@e2e_test(tool="validate_query", kind="read")
def test_extension_projected_reference_members_in_both_modes():
    source = " FROM Catalog.Catalog AS K"
    placement = " AS R INTO T" + source
    first = "SELECT K.Ref" + placement
    read = ";\nSELECT T.R.Description, T.R.Attribute FROM T AS T"
    union = first + " UNION ALL SELECT B.Ref FROM Catalog.Catalog AS B"
    russian = (" КАК С ПОМЕСТИТЬ ВТ ИЗ Справочник.Catalog КАК К;\n"
               "ВЫБРАТЬ ВТ.С.Наименование, ВТ.С.Attribute ИЗ ВТ КАК ВТ")
    queries = (
        first + read,
        "SELECT T.R.Description, T.R.Attribute FROM (SELECT K.Ref AS R" + source + ") AS T",
        first + ";\nSELECT T.R AS R INTO T2 FROM T AS T;\nSELECT T2.R.Attribute FROM T2 AS T2",
        union + read,
        "SELECT CASE WHEN TRUE THEN K.Ref ELSE VALUE(Catalog.Catalog.EmptyRef) END" + placement + read,
        "SELECT ISNULL(K.Ref, UNDEFINED)" + placement + read,
        "SELECT E.Ref AS R INTO T FROM Catalog.tests_ExtOnly AS E UNION ALL SELECT K.Ref" + source
        + ";\nSELECT T.R.Attribute, T.R.ExtValue FROM T AS T",
        first + ";\nSELECT T.R.Ref.Attribute FROM T AS T",
        first + ";\nSELECT T.R.Ref AS P INTO T2 FROM T AS T;\nSELECT T2.P.Attribute FROM T2 AS T2",
        first + ';\nSELECT T.R FROM T AS T WHERE T.R.Attribute = ""',
        "ВЫБРАТЬ К.Ссылка" + russian,
        "ВЫБРАТЬ ВЫБОР КОГДА ИСТИНА ТОГДА К.Ссылка ИНАЧЕ ЗНАЧЕНИЕ(Справочник.Catalog.ПустаяСсылка) КОНЕЦ" + russian,
        "ВЫБРАТЬ ЕСТЬNULL(К.Ссылка, НЕОПРЕДЕЛЕНО)" + russian,
        "ВЫБРАТЬ П.С.Наименование, П.С.Attribute ИЗ (ВЫБРАТЬ К.Ссылка КАК С ИЗ Справочник.Catalog КАК К) КАК П",
    )
    for mode in (False, True):
        for query in queries:
            r = call("validate_query", {"projectName": TESTS_PROJECT, "queryText": query, "dcsMode": mode})
            assert_ok(r, query)
            result = r.structured
            assert isinstance(result, dict) and result["dcsMode"] is mode, (query, result)
            assert result["validationState"] == "VALID" and result["valid"] is True, (query, result)
            assert result["validationComplete"] is True and result["errorCount"] == 0, (query, result)
            assert result["sources"] and result["unresolvedSources"] == [], (query, result)
        for wrong in ("NoSuch1444", "ExtValue"):
            query = first + ";\nSELECT T.R.Attribute, T.R." + wrong + " FROM T AS T"
            r = call("validate_query", {"projectName": TESTS_PROJECT, "queryText": query, "dcsMode": mode})
            assert_ok(r, query)
            result = r.structured
            assert isinstance(result, dict) and result["dcsMode"] is mode, result
            assert result["validationState"] == "INVALID" and result["valid"] is False, result
            assert result["validationComplete"] is True and result["errorCount"] == 1, result
            errors = [issue for issue in result["issues"] if issue["severity"] == "ERROR"]
            assert len(errors) == 1 and errors[0]["code"] == "Field not found", result
            assert errors[0]["origin"] == "validator" and errors[0]["line"] == 2, result
            assert "T.R." + wrong in errors[0]["message"], result
    assert_no_diff()
    assert_no_diff_rel(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT])


def _seed_projected_catalog(name, length):
    owner = "Catalog." + name
    path = f"src/Catalogs/{name}/{name}.mdo"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": owner}), owner)
    assert ET.fromstring(read_disk(path)).findtext("name") == name, owner
    settle_or_fail("creating attributes on " + owner)
    for attr, spec in (("NextItem", {"kind": "CatalogRef", "ref": name}),
                       ("Note", {"kind": "String", "length": length})):
        fqn = owner + ".Attribute." + attr
        selector = f"attributes[name='{attr}']"
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
        assert ET.fromstring(read_disk(path)).find(selector) is not None, fqn
        settle_or_fail("setting the type of " + fqn)
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "type", "value": {"types": [spec]}}],
        }), fqn)
        stored = ET.fromstring(read_disk(path)).find(selector + "/type")
        assert stored is not None, fqn
        if attr == "NextItem":
            assert stored.findtext("types") == "CatalogRef." + name, fqn
        else:
            assert stored.findtext("types") == "String", fqn
            assert stored.find("stringQualifiers") is not None, fqn
            assert int(stored.findtext("stringQualifiers/length", "0")) == length, fqn
        settle_or_fail("recomputing fields after typing " + fqn)

    adoption = call("adopt_metadata_object", {
        "projectName": PROJECT, "extensionProjectName": TESTS_PROJECT, "fqn": owner,
    })
    assert_ok(adoption, owner)
    adopted = ET.fromstring(read_fixture_file(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT], path))
    assert adopted.findtext("name") == name and adopted.findtext("objectBelonging") == "Adopted", owner
    assert adopted.findall("attributes") == [], owner
    assert adoption.structured["action"] == "adopted", adoption.structured
    settle_or_fail("reading the adopted " + owner)
    details = call("get_metadata_details", {"projectName": TESTS_PROJECT, "objectFqns": [owner]})
    assert_ok(details, owner)
    assert_contains(details.text, "**Origin:** core (adopted)", owner)


def _projected_verdict(project, mode, query):
    response = follow_pending(call("validate_query", {
        "projectName": project, "queryText": query, "dcsMode": mode,
    }), query)
    assert_ok(response, query)
    data = response.structured
    assert isinstance(data, dict) and data["dcsMode"] is mode, (project, query, data)
    assert data["validationComplete"] is True and data["sources"], (project, query, data)
    assert data["unresolvedSources"] == [], (project, query, data)
    return data["validationState"], sorted((i["severity"], i["code"]) for i in data["issues"])


@e2e_test(tool="validate_query", kind="write-metadata")
def test_extension_inherited_reference_chain_and_composite_qualifiers():
    short, unlimited = "E2EShort1444", "E2ELong1444"
    try:
        _seed_projected_catalog(short, 100)
        _seed_projected_catalog(unlimited, 0)
        # Both EDT releases spell the native DISTINCT code this way.
        distinct = ("INVALID", [("ERROR", "Unlimitid type with distinct")])
        cases = (
            ("SELECT T.R.NextItem.Note FROM T AS T", ("VALID", [])),
            ("SELECT T.R.NextItem AS P INTO T2 FROM T AS T;\nSELECT T2.P.Note FROM T2 AS T2", ("VALID", [])),
            ("SELECT DISTINCT T.R.Note FROM T AS T", distinct),
            ("SELECT DISTINCT T.R.NextItem.Note FROM T AS T", distinct),
        )
        for mode in (False, True):
            for first, second in ((short, unlimited), (unlimited, short)):
                union = (f"SELECT A.Ref AS R INTO T FROM Catalog.{first} AS A "
                         f"UNION ALL SELECT B.Ref FROM Catalog.{second} AS B;\n")
                for suffix, expected in cases:
                    query = union + suffix
                    base = _projected_verdict(PROJECT, mode, query)
                    assert base == expected, (mode, query, base)
                    extension = _projected_verdict(TESTS_PROJECT, mode, query)
                    assert extension == base, (mode, query, extension, base)
    finally:
        # The runner resets the base and handles outstanding calls on timeout.
        if not calls_aborted():
            restore_extension_fixture("projected catalog reference validation")


@e2e_test(tool="validate_query", kind="write-metadata")
def test_extension_adopted_named_reference_members():
    register = "InformationRegister.QueryPrices"
    register_path = "src/InformationRegisters/QueryPrices/QueryPrices.mdo"
    catalog_path = "src/Catalogs/Catalog/Catalog.mdo"
    defined, chart = "E2EItem1598", "E2EChart1598"
    dimension, middle = "Код1598", "E2ENext1598"

    def extension_xml(path):
        return ET.fromstring(read_fixture_file(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT], path))

    def seed(fqn, path, kind, ref, selector="."):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), fqn)
        node = ET.fromstring(read_disk(path)).find(selector)
        assert node is not None and node.findtext("name") == fqn.split(".")[-1], fqn
        settle_or_fail("typing " + fqn)
        assert_ok(call("modify_metadata", {
            "projectName": PROJECT, "fqn": fqn,
            "properties": [{"name": "type", "value": {"types": [{"kind": kind, "ref": ref}]}}],
        }), fqn)
        node = ET.fromstring(read_disk(path)).find(selector)
        assert node.findtext("type/types") == kind + "." + ref, fqn
        settle_or_fail("inferring fields for " + fqn)

    def adopt(fqn, path, selector="."):
        result = call("adopt_metadata_object", {
            "projectName": PROJECT, "extensionProjectName": TESTS_PROJECT, "fqn": fqn,
        })
        assert_ok(result, fqn)
        node = extension_xml(path).find(selector)
        assert node is not None and node.findtext("objectBelonging") == "Adopted", fqn
        original = ET.fromstring(read_disk(path)).find(selector)
        assert node.get("extendedConfigurationObject") == original.attrib["uuid"], fqn
        settle_or_fail("resolving adopted " + fqn)

    try:
        for kind, folder, name in (("DefinedType", "DefinedTypes", defined),
                                   ("ChartOfCharacteristicTypes", "ChartsOfCharacteristicTypes", chart)):
            path = f"src/{folder}/{name}/{name}.mdo"
            seed(kind + "." + name, path, "CatalogRef", "Catalog")
            adopt(kind + "." + name, path)
        for name, kind, target in ((dimension, "DefinedType", defined), ("Inherited1598", "DefinedType", defined),
                                   ("Value1598", "Characteristic", chart)):
            seed(register + ".Dimension." + name, register_path, kind, target, f"dimensions[name='{name}']")
        middle_fqn = "Catalog.Catalog.Attribute." + middle
        middle_node = f"attributes[name='{middle}']"
        seed(middle_fqn, catalog_path, "DefinedType", defined, middle_node)
        adopt(middle_fqn, catalog_path, middle_node)
        adopt(register, register_path)
        for name in (dimension, "Value1598"):
            adopt(register + ".Dimension." + name, register_path, f"dimensions[name='{name}']")
        assert extension_xml(register_path).find("dimensions[name='Inherited1598']") is None
        assert extension_xml(catalog_path).find("attributes[name='Attribute']") is None
        own = "tests_Only1598"
        assert_ok(call("create_metadata", {
            "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog.Attribute." + own,
        }), own)
        assert extension_xml(catalog_path).find(f"attributes[name='{own}']") is not None
        settle_or_fail("resolving extension fields")
        own_item = "tests_OwnItem1598"
        assert_ok(call("create_metadata", {
            "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog.Attribute." + own_item,
        }), own_item)
        settle_or_fail("typing " + own_item)
        assert_ok(call("modify_metadata", {
            "projectName": TESTS_PROJECT, "fqn": "Catalog.Catalog.Attribute." + own_item,
            "properties": [{"name": "type", "value": {"types": [{"kind": "DefinedType", "ref": defined}]}}],
        }), own_item)
        settle_or_fail("inferring fields for " + own_item)

        source = " FROM InformationRegister.QueryPrices AS R"
        item = "R." + dimension
        for mode in (False, True):
            for query in (
                f"SELECT {item}.Attribute, {item}.DeletionMark" + source,
                f"ВЫБРАТЬ Р.{dimension}.Наименование, Р.{dimension}.ПометкаУдаления ИЗ РегистрСведений.QueryPrices КАК Р",
                f"SELECT {item}.{middle}.Attribute" + source,
                f"SELECT CAST({item} AS Catalog.Catalog).Attribute" + source,
                "SELECT R.Inherited1598.Attribute" + source,
                "SELECT R.Value1598.Attribute" + source,
            ):
                for project in (PROJECT, TESTS_PROJECT):
                    verdict = _projected_verdict(project, mode, query)
                    assert verdict == ("VALID", []), (project, mode, query, verdict)
            query = f"SELECT {item}.{own}" + source
            assert _projected_verdict(TESTS_PROJECT, mode, query) == ("VALID", []), query
            query = f"SELECT C.{own_item}.Attribute, C.{own_item}.DeletionMark FROM Catalog.Catalog AS C"
            assert _projected_verdict(TESTS_PROJECT, mode, query) == ("VALID", []), query
            for receiver in (item, "R.Value1598", item + "." + middle):
                query = f"SELECT {item}.Attribute, {receiver}.NoSuch1598" + source
                response = follow_pending(call("validate_query", {
                    "projectName": TESTS_PROJECT, "queryText": query, "dcsMode": mode,
                }), query)
                assert_ok(response, query)
                data = response.structured
                assert data["validationComplete"] and data["validationState"] == "INVALID", data
                assert data["valid"] is False and data["errorCount"] == 1, data
                errors = [issue for issue in data["issues"] if issue["severity"] == "ERROR"]
                assert [(issue["code"], issue["offset"]) for issue in errors] == [
                    ("Field not found", query.index("NoSuch1598"))], data
    finally:
        # The runner restores the base and owns cleanup after a timeout.
        if not calls_aborted():
            restore_extension_fixture("adopted query type validation")


@e2e_test(tool="validate_query", kind="read")
def test_extension_owned_object_still_rejects_unknown_field():
    r = call("validate_query", {
        "projectName": TESTS_PROJECT,
        "queryText": "SELECT E.ExtValue, E.NoSuchField713 FROM Catalog.tests_ExtOnly AS E",
    })
    assert_ok(r, "semantic errors are returned as validation issues")
    assert r.structured is not None, "missing structuredContent: %r" % (r.text,)
    assert r.structured.get("validationState") == "INVALID", r.structured
    assert r.structured.get("validationComplete") is True, r.structured
    assert r.structured.get("valid") is False, r.structured
    errors = [issue for issue in r.structured.get("issues", []) if issue.get("severity") == "ERROR"]
    assert len(errors) == 1, "only the unknown field must fail: %r" % (r.structured,)
    assert_contains(errors[0].get("message", ""), "NoSuchField713")
    assert_no_diff()
    assert_no_diff_rel(FIXTURE_REL_BY_PROJECT[TESTS_PROJECT])


@e2e_test(tool="validate_query", kind="read")
def test_extension_union_scope_rejects_unknown_borrowed_field():
    r = call("validate_query", {
        "projectName": TESTS_PROJECT,
        "queryText": "ВЫБРАТЬ НетТакогоПоля ИЗ Справочник.Catalog",
    })
    assert_ok(r, "extension union scope must still run semantic validation")
    assert r.structured is not None, \
        "extension validation must return structuredContent; got: %r" % (r.text,)
    assert r.structured.get("valid") is False, \
        "an unknown field must be invalid in the union scope: %r" % (r.structured,)
    issues = r.structured.get("issues") or []
    # The issue CODE, not the message: the message is EDT's localized text ("Поле ... не найдено"
    # under a Russian EDT, #935), while the code is the validator's stable identifier.
    assert any(issue.get("code") == "Field not found" for issue in issues), \
        "the unknown field must produce a 'Field not found' issue: %r" % (issues,)
    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_broken_query_is_reported_invalid_with_issues():
    # A query with a syntax error ("SELCT" + an empty FROM source) must be
    # detected: the call itself SUCCEEDS (reporting problems is the tool's job),
    # but the verdict must be invalid with at least one ERROR issue. This is the
    # mutation-sensitive counterpart to the clean case: a tool that always
    # answered valid=True would pass the happy test but FAIL here.
    r = call("validate_query", {
        "projectName": PROJECT,
        "queryText": "SELCT FROM",
    })
    assert_ok(r, "validate_query must succeed even when the query is malformed")

    assert r.structured is not None, \
        "JSON tool must populate structuredContent; got: %r" % (r.text,)
    assert r.structured.get("valid") is False, \
        "expected valid=False for a malformed query, got: %r" % (r.structured,)
    assert r.structured.get("errorCount", 0) >= 1, \
        "expected at least one error for a malformed query, got: %r" % (r.structured,)
    issues = r.structured.get("issues") or []
    assert any(i.get("severity") == "ERROR" for i in issues), \
        "expected an ERROR-severity issue for a malformed query, got: %r" % (issues,)

    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_validate_query_valid_query_omits_available_fields_by_default():
    r = call("validate_query", {
        "projectName": PROJECT,
        "queryText": "SELECT Ref FROM Catalog.Catalog",
    })
    assert_ok(r, "valid query")
    assert r.structured.get("valid") is True, r.structured
    sources = r.structured.get("sources")
    assert sources and sources[0].get("resolution") == "RESOLVED", r.structured
    assert all("availableFields" not in source for source in sources), r.structured
    # offset is read from the live AST; it must survive resource unload.
    assert all(isinstance(source.get("offset"), int) and source["offset"] >= 0
               for source in sources), r.structured
    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_validate_query_include_fields_true_lists_fields_for_valid_query():
    r = call("validate_query", {
        "projectName": PROJECT,
        "queryText": "SELECT Ref FROM Catalog.Catalog",
        "includeFields": True,
    })
    assert_ok(r, "valid query with includeFields")
    assert r.structured.get("valid") is True, r.structured
    sources = r.structured.get("sources")
    assert sources and sources[0].get("availableFields"), r.structured
    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_validate_query_invalid_query_keeps_available_fields_and_false_suppresses_them():
    query = "SELECT T.NoSuchField913 FROM Catalog.Catalog AS T"
    r = call("validate_query", {"projectName": PROJECT, "queryText": query})
    assert_ok(r, "invalid query")
    assert r.structured.get("valid") is False, r.structured
    sources = r.structured.get("sources")
    assert sources and sources[0].get("availableFields"), \
        "an invalid query keeps availableFields to help fix the typo: %r" % (r.structured,)

    r = call("validate_query", {"projectName": PROJECT, "queryText": query, "includeFields": False})
    assert_ok(r, "invalid query with includeFields=false")
    assert r.structured.get("valid") is False, r.structured
    assert all("availableFields" not in source for source in r.structured.get("sources", [])), r.structured
    assert_no_diff("validate_query is read-only; nothing may change on disk")


@e2e_test(tool="validate_query", kind="read")
def test_dcs_mode_flag_is_reflected_in_result():
    # The dcsMode flag is echoed back in the payload; passing it true must be
    # reflected as dcsMode=true (proves the boolean argument is read & honoured,
    # not silently dropped).
    r = call("validate_query", {
        "projectName": PROJECT,
        "queryText": "SELECT Ref FROM Catalog.Catalog",
        "dcsMode": True,
    })
    assert_ok(r, "valid query in DCS mode")
    assert r.structured is not None, \
        "JSON tool must populate structuredContent; got: %r" % (r.text,)
    assert r.structured.get("dcsMode") is True, \
        "dcsMode=true must round-trip into the result, got: %r" % (r.structured,)
    assert_no_diff("validate_query is read-only; nothing may change on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="validate_query", kind="read")
def test_missing_projectname_errors_clearly():
    # projectName is required (JsonUtils.requireArguments). Omitting it must be a
    # machine-detectable error that names the missing parameter.
    r = call("validate_query", {
        "queryText": "SELECT Ref FROM Catalog.Catalog",
    })
    err = assert_error(r, "missing required projectName")
    # AUDIT: the message is exactly "projectName is required" — it names the
    # parameter but gives NO actionable next step (no mention of list_projects
    # or how to discover a valid project name). suggests=[] until the tool's
    # required-arg error is enriched with a next-step hint. -> fix-card.
    assert_error_quality(err, names=["projectName"], suggests=[],
                         ctx="missing projectName names the parameter")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="validate_query", kind="read")
def test_missing_querytext_errors_clearly():
    # Neither queryText nor fqn is an actionable XOR error.
    r = call("validate_query", {
        "projectName": PROJECT,
    })
    err = assert_error(r, "missing required queryText")
    assert_error_quality(err, names=["queryText", "fqn"], suggests=["exactly one", "list_modules"],
                         ctx="missing input mode names both choices")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="validate_query", kind="write-metadata")
def test_stored_module_queries_map_diagnostics_and_skip_dynamic_in_both_languages():
    # Runtime-only modules keep deliberate QL errors and their markers out of the shared baseline.
    cases = [
        ("E2EQueriesEn538", "QueryLiterals538", "qUERYlITERALS538", 14,
         'Function QueryLiterals538(Condition) Export\n'
         '\tQueryText = "SELECT\n\t| C.MissingField538\n\t|FROM Catalog.Catalog AS C";\n'
         '\tDynamicText = "SELECT C.Ref FROM Catalog.Catalog AS C" + Condition;\n'
         '\tCaption = "Select file";\n'
         '\tQuotedAlias = "SELECT ""value"" AS Label";\n'
         '\tQuotedFrom = "SELECT ""value"" FROM Catalog.Catalog";\n'
         '\tReturn New Structure("Query,Dynamic,Caption,QuotedAlias,QuotedFrom", QueryText, DynamicText, Caption, QuotedAlias, QuotedFrom);\n'
         'EndFunction\n'),
        ("E2EЗапросы538", "Запросы538", "зАПРОСЫ538", 17,
         'Функция Запросы538(Условие) Экспорт\n'
         '\tТекстЗапроса = "ВЫБРАТЬ\n\t| C.MissingField538\n\t|ИЗ Справочник.Catalog КАК C";\n'
         '\tДинамическийТекст = "ВЫБРАТЬ C.Ссылка ИЗ Справочник.Catalog КАК C" + Условие;\n'
         '\tЗаголовок = "Выбрать файл";\n'
         '\tСтрокаСМеткой = "ВЫБРАТЬ ""значение"" КАК Метка";\n'
         '\tСтрокаИзТаблицы = "ВЫБРАТЬ ""значение"" ИЗ Справочник.Catalog";\n'
         '\tВозврат Новый Структура("Запрос,Динамический,Заголовок,СМеткой,ИзТаблицы", ТекстЗапроса, ДинамическийТекст, Заголовок, СтрокаСМеткой, СтрокаИзТаблицы);\n'
         'КонецФункции\n'),
    ]
    for module, expected_method, requested_method, column, source in cases:
        fqn = "CommonModule." + module
        # The Russian case addresses its module with the Russian type token; the answer is canonical English.
        address = fqn if module.startswith("E2EQueries") else "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c." + module
        path = module_file("CommonModules/%s/Module.bsl" % module, "CommonModule." + module, "Module")
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}),
                  "seed dedicated query module")
        assert_diff_contains("<name>%s</name>" % module, "the dedicated module must be exported")
        listed = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "commonModules", "nameFilter": module})
        assert_ok(listed, "dedicated module model read-back")
        assert_contains(listed.text, "| " + module + " |", "the created module must exist in the model")
        assert_ok(call("write_module_source", {"projectName": PROJECT, **module_address(path),
                  "mode": "create", "source": source}), "write stored query fixture")
        saved = read_disk("src/" + path)
        # EDT stores BSL with a BOM and CRLF; the text itself must match exactly.
        assert saved.lstrip("﻿").replace("\r\n", "\n") == source, \
            "the exact query fixture must reach disk"
        for scope in [{}, {"method": requested_method}, {"method": requested_method, "dcsMode": True}]:
            r = call("validate_query", {"projectName": PROJECT, "fqn": address, **scope})
            assert_ok(r, "stored bilingual module queries")
            payload = r.structured
            assert "note" not in payload, payload
            assert payload and payload["foundCount"] == 3 and payload["skippedCount"] == 2, payload
            assert payload["fqn"] == fqn and payload["moduleType"] == "Module", payload
            assert "modulePath" not in payload and ".bsl" not in r.text, payload
            query = payload["queries"][0]
            assert query["method"] == expected_method and query["line"] == 2, query
            assert query["column"] == column, query
            assert query["validationState"] == "INVALID" and query["dcsMode"] is scope.get("dcsMode", False), query
            issues = [i for i in query["issues"] if "MissingField538" in i.get("message", "")]
            assert issues and all(i.get("line") == 3 and i.get("queryLine") == 2 for i in issues), query
            skipped = payload["skipped"][0]
            assert skipped["reason"] == "dynamic" and skipped["line"] == 5, skipped
            assert skipped["method"] == expected_method, skipped
            caption = payload["skipped"][1]
            assert caption["reason"] == "no query structure" and caption["line"] == 6, caption
            quoted = payload["queries"][1:]
            assert len(quoted) == 2 and [q["line"] for q in quoted] == [7, 8], quoted
            for projection in quoted:
                assert projection["method"] == expected_method and projection["valid"] is True, projection
                assert projection["validationState"] == "VALID" and projection["validationComplete"] is True, projection
                assert projection["errorCount"] == 0 and projection["dcsMode"] is scope.get("dcsMode", False), projection
            assert read_disk("src/" + path) == saved, "validation must leave the saved module unchanged"


@e2e_test(tool="validate_query", kind="write-metadata")
def test_stored_module_with_regions_is_scanned_where_edt_accepts_a_missing_semicolon():
    # #921: the last statement of a block may omit ';' before #КонецОбласти/#EndRegion/#КонецЕсли. EDT accepts
    # it; the raw grammar does not, and the module mode used to refuse such a module "at the #КонецОбласти line".
    cases = [
        ("E2EОбласти921", "Запросы921", 5, [5, 15],
         '#Область ПрограммныйИнтерфейс\n\n'
         'Процедура Запросы921() Экспорт\n'
         '\t#Область ТекстЗапроса\n'
         '\tТекст = "ВЫБРАТЬ\n\t|\tC.Ссылка КАК Ссылка\n\t|ИЗ Справочник.Catalog КАК C"\n'
         '\t#КонецОбласти\n'
         'КонецПроцедуры\n\n'
         '#КонецОбласти\n\n'
         'Процедура Условная921()\n'
         '\t#Если Сервер Тогда\n'
         '\tТ = "ВЫБРАТЬ 2 КАК Ч"\n'
         '\t#КонецЕсли\n'
         'КонецПроцедуры\n'),
        ("E2ERegions921", "Queries921", 4, [4],
         '#Region Public\n'
         'Procedure Queries921() Export\n'
         '\t#Region QueryText\n'
         '\tText = "SELECT\n\t|\tC.Ref AS Ref\n\t|FROM Catalog.Catalog AS C"\n'
         '\t#EndRegion\n'
         'EndProcedure\n'
         '#EndRegion\n'),
    ]
    for module, method, first_line, lines, source in cases:
        path = module_file("CommonModules/%s/Module.bsl" % module, "CommonModule." + module, "Module")
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + module}),
                  "seed dedicated region module")
        assert_diff_contains("<name>%s</name>" % module, "the dedicated module must be exported")
        assert_ok(call("write_module_source", {"projectName": PROJECT, **module_address(path),
                  "mode": "create", "source": source}), "write the region fixture")
        saved = read_disk("src/" + path)
        assert saved.lstrip("﻿").replace("\r\n", "\n") == source, "the exact region fixture must reach disk"
        for scope in [{}, {"method": method.upper()}]:
            r = call("validate_query", {"projectName": PROJECT, "fqn": "CommonModule." + module, **scope})
            assert_ok(r, "a module EDT accepts must be scanned, not refused at the region line")
            payload = r.structured
            expected = lines if not scope else [first_line]
            assert payload["foundCount"] == len(expected) and payload["skippedCount"] == 0, payload
            assert [q["line"] for q in payload["queries"]] == expected, payload
            for query in payload["queries"]:
                assert query["validationState"] == "VALID" and query["valid"] is True, query
            assert payload["queries"][0]["method"] == method, payload
        assert read_disk("src/" + path) == saved, "validation must leave the saved module unchanged"

    # Control: a statement AFTER the region still needs the ';' (EDT reports it too), and the refusal says it is
    # the module's BSL, not a query, at the region line.
    path = module_file("CommonModules/E2EОбласти921/Module.bsl", "CommonModule.E2EОбласти921", "Module")
    broken = ('Процедура Запросы921() Экспорт\n'
              '\t#Область ТекстЗапроса\n'
              '\tТекст = "ВЫБРАТЬ 1 КАК Ч"\n'
              '\t#КонецОбласти\n'
              '\tСообщить(Текст);\n'
              'КонецПроцедуры\n')
    assert_ok(rewrite_module(module_address(path), broken, skipSyntaxCheck=True), "write the broken control")
    err = assert_error(call("validate_query", {"projectName": PROJECT, "fqn": "CommonModule.E2EОбласти921"}),
                       "a syntax error EDT reports must still refuse the module")
    assert_error_quality(err, names=["syntax error at line 4", "not a query"], suggests=["queryText"])
    assert err.count("queryText") == 1 and ".." not in err, "the fallback must be named once: %s" % err


@e2e_test(tool="validate_query", kind="read")
def test_module_input_contract_and_resolution_errors_are_actionable():
    calc = "CommonModule.Calc"
    for args, names, hints in [
        ({"queryText": "SELECT 1", "fqn": calc}, ["queryText", "fqn"], ["exactly one"]),
        ({"method": "QueryLiterals538"}, ["method", "fqn"], ["moduleType"]),
        ({"method": "QueryLiterals538", "queryText": "SELECT 1"}, ["method", "fqn"], ["remove method"]),
        ({"moduleType": "Module", "queryText": "SELECT 1"}, ["moduleType", "fqn"], ["remove moduleType"]),
        ({"method": " ", "fqn": calc}, ["method"], ["get_module_structure"]),
        ({"fqn": "CommonModule.Missing538"}, ["Missing538"], ["get_metadata_objects"]),
        ({"fqn": "Catalog.Catalog"}, ["Catalog.Catalog"], ["moduleType"]),
        ({"fqn": calc, "method": "Missing538"}, ["Missing538"], ["get_module_structure"]),
        ({"modulePath": "CommonModules/Calc/Module.bsl"}, ["modulePath"], ["fqn", "moduleType"]),
    ]:
        r = call("validate_query", {"projectName": PROJECT, **args})
        err = assert_error(r, "module input contract")
        assert_error_quality(err, names=names, suggests=hints)
    assert_no_diff("rejected module calls leave the fixture unchanged")


@e2e_test(tool="validate_query", kind="read")
def test_method_without_query_literals_returns_empty_with_querytext_hint():
    r = call("validate_query", {"projectName": PROJECT, "fqn": "CommonModule.Calc", "method": "Add"})
    assert_ok(r, "method with no query literals")
    assert r.structured["queries"] == [] and r.structured["skipped"] == [], r.structured
    assert r.structured["foundCount"] == 0 and r.structured["skippedCount"] == 0, r.structured
    assert "no query literal found" in r.structured["message"] and "queryText" in r.structured["message"], r.structured
    assert_no_diff()


@e2e_test(tool="validate_query", kind="read")
def test_nonexistent_project_errors_clearly():
    # A projectName that does not exist must fail with an error that NAMES the
    # bad value (ProjectContext.exists() == false -> "Project not found: <name>").
    bogus = "NoSuchProject_ZZZ"
    r = call("validate_query", {
        "projectName": bogus,
        "queryText": "SELECT Ref FROM Catalog.Catalog",
    })
    err = assert_error(r, "non-existent project")
    # AUDIT: message is "Project not found: <name>" — it names the bad value but
    # does NOT point at a recovery path (e.g. "use list_projects to find a valid
    # project"). suggests=[] until the message becomes actionable. -> fix-card.
    assert_error_quality(err, names=[bogus], suggests=[],
                         ctx="non-existent project names the bad value")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="validate_query", kind="read")
def test_native_dbview_matrix_has_authoritative_bilingual_verdicts():
    cases = [
        ("Catalog.Catalog", "Ref", "Справочник.Catalog", "Ссылка"),
        ("Document.QueryOrder.Items", "Quantity", "Документ.QueryOrder.Items", "Quantity"),
        ("AccumulationRegister.QueryStock.Balance()", "QuantityBalance",
         "РегистрНакопления.QueryStock.Остатки()", "QuantityОстаток"),
        ("AccumulationRegister.QueryStock.Turnovers()", "QuantityTurnover",
         "РегистрНакопления.QueryStock.Обороты()", "QuantityОборот"),
        ("AccumulationRegister.QueryStock.BalanceAndTurnovers()", "QuantityClosingBalance",
         "РегистрНакопления.QueryStock.ОстаткиИОбороты()", "QuantityКонечныйОстаток"),
        ("InformationRegister.QueryPrices.SliceLast()", "Price",
         "РегистрСведений.QueryPrices.СрезПоследних()", "Price"),
    ]
    for en_source, en_field, ru_source, ru_field in cases:
        for source, field, select, from_kw, as_kw in [
            (en_source, en_field, "SELECT", "FROM", "AS"),
            (ru_source, ru_field, "ВЫБРАТЬ", "ИЗ", "КАК"),
        ]:
            for requested, expected in [(field, "VALID"), ("MissingField513", "INVALID")]:
                query = "%s T.%s %s %s %s T" % (select, requested, from_kw, source, as_kw)
                r = call("validate_query", {"projectName": PROJECT, "queryText": query,
                                            "includeFields": True})
                assert_ok(r, query)
                payload = r.structured
                assert payload and payload.get("validationState") == expected, (query, payload)
                assert payload.get("valid") is (expected == "VALID"), (query, payload)
                assert payload.get("validationComplete") is True, (query, payload)
                sources = payload.get("sources")
                assert len(sources) == 1 and sources[0]["resolution"] == "RESOLVED", payload
                fields = sources[0].get("availableFields")
                assert any(field in (f.get("name"), f.get("nameRu")) for f in fields), (query, payload)
                if expected == "INVALID":
                    assert payload.get("errorCount", 0) > 0, payload
                    assert any(i.get("origin") == "validator" and "MissingField513" in i.get("message", "")
                               for i in payload.get("issues", [])), payload
    assert_no_diff("the complete native DBView matrix must leave the fixture clean")


@e2e_test(tool="validate_query", kind="read")
def test_future_source_is_partial_and_independent_error_still_wins():
    for query in ["SELECT F.Ref FROM Catalog.Future513 AS F",
                  "SELECT Ref FROM Catalog.Future513",
                  "ВЫБРАТЬ F.Ссылка ИЗ Справочник.Future513 КАК F"]:
        r = call("validate_query", {"projectName": PROJECT, "queryText": query})
        assert_ok(r, "unavailable future source")
        payload = r.structured
        assert payload.get("validationState") == "PARTIAL", payload
        assert payload.get("valid") is False and payload.get("validationComplete") is False, payload
        assert payload.get("errorCount") == 0, payload
        assert any("Future513" in s.get("source", "") and s.get("reason")
                   for s in payload.get("unresolvedSources", [])), payload
    r = call("validate_query", {"projectName": PROJECT, "queryText":
        "SELECT C.MissingField513, F.Ref FROM Catalog.Catalog AS C "
        "LEFT JOIN Catalog.Future513 AS F ON TRUE"})
    assert_ok(r, "independent error alongside an unresolved source")
    assert r.structured.get("validationState") == "INVALID", r.structured
    assert r.structured.get("validationComplete") is False, r.structured
    assert_no_diff()


@e2e_test(tool="validate_query", kind="read")
def test_fixture_query_corpus_does_not_produce_false_refusals():
    # Exercises parser/scope constructs against deterministic fixture objects, without executing QL.
    corpus = [
        ("SELECT 1 AS Amount", True),
        ("SELECT Ref FROM Catalog.Catalog WHERE Description LIKE &Pattern", False),
        ("SELECT C.Ref, C.Description FROM Catalog.Catalog AS C ORDER BY Description", False),
        ("SELECT COUNT(*) AS Total FROM Document.QueryOrder.Items", False),
        ("SELECT T.QuantityBalance FROM AccumulationRegister.QueryStock.Balance(, Item = &Item) AS T", False),
        ("SELECT T.Price FROM InformationRegister.QueryPrices.SliceLast(, Item = &Item) AS T", False),
        ("SELECT T.Ref FROM (SELECT Ref FROM Catalog.Catalog) AS T", False),
        ("SELECT Ref INTO Temp FROM Catalog.Catalog; SELECT Ref FROM Temp", False),
    ]
    refusals = []
    for query, dcs_mode in corpus:
        r = call("validate_query", {"projectName": PROJECT, "queryText": query, "dcsMode": dcs_mode})
        assert_ok(r, "fixture corpus validation")
        if r.structured.get("validationState") != "VALID":
            refusals.append((query, r.structured))
    assert not refusals, "false refusals in %d fixture queries: %r" % (len(corpus), refusals)
    assert_no_diff()


@e2e_test(tool="validate_query", kind="read")
def test_plain_queries_reject_only_real_dcs_brace_tokens():
    for prefix, clause in (("SELECT T.Ref FROM Catalog.Catalog AS T ", "{WHERE T.Code AS Code}"),
                           ("ВЫБРАТЬ Т.Ссылка ИЗ Справочник.Catalog КАК Т ", "{ГДЕ Т.Код КАК Код}")):
        args = dict(projectName=PROJECT, queryText=prefix + clause)
        plain = follow_pending(call("validate_query", args))
        assert_ok(plain, "plain query verdict")
        data = plain.structured
        assert data["dcsMode"] is False and data["valid"] is False and data["validationState"] == "INVALID", data
        assert [issue for issue in data["issues"] if issue.get("code") == "dcs-braces"] == [
            dict(severity="ERROR", origin="validator", code="dcs-braces", line=1, column=len(prefix) + 1,
                 offset=len(prefix), message="DCS braces require dcsMode=true. Remove the braces for a plain query.")], data
        dcs = follow_pending(call("validate_query", dict(args, dcsMode=True)))
        assert_ok(dcs, "DCS query verdict")
        verdict = dcs.structured
        assert verdict["dcsMode"] is True and verdict["valid"] is True, verdict
        assert all(issue.get("code") != "dcs-braces" for issue in verdict["issues"]), verdict
    quoted = follow_pending(call("validate_query", dict(projectName=PROJECT, queryText='SELECT "{" AS Txt // {')))
    assert_ok(quoted, "quoted and commented braces")
    assert quoted.structured["valid"] is True and quoted.structured["errorCount"] == 0, quoted.structured
    assert_no_diff()
