"""
e2e tests for get_metadata_objects (kind: read).

Read tool: returns a MARKDOWN table (Name, Synonym, Comment, Type, ObjectModule,
ManagerModule) of the configuration's metadata objects, with optional filtering by
metadataType / nameFilter / textFilter. ResponseType is MARKDOWN, so the payload is in r.text
(NOT r.structured).

Happy paths assert that real fixture objects appear in the table; every test ends
with assert_no_diff() because a read tool must never mutate the project on disk.

Negative matrix targets the tool's REAL execute() error paths:
  - missing required projectName  -> "projectName is required"  (JsonUtils.requireArgument)
  - non-existent project          -> "Project not found: <name>"
  - invalid metadataType value    -> names the value and lists every accepted configuration type

issue #289: metadataType now ALSO accepts a standard type-name token (the FQN form, as
used elsewhere in the API - English or Russian, singular or plural, e.g. "CommonModule",
"Справочник"), resolved via the shared MetadataTypeUtils resolver, IN ADDITION TO the
legacy plural category tokens (documents/catalogs/.../scheduledJobs) which stay
supported for back-compat. Separately, an AI naturally sending an undeclared
types=["ScheduledJob"] array (instead of the declared metadataType) is now caught and
rejected with an actionable error instead of being silently ignored.

The configuration listing is driven by MetadataTypeUtils rather than a local collector
whitelist, so both `all` and a named filter cover every standard configuration type.

Fixture inventory used (TestConfiguration, English Names):
  Catalog.Catalog, CommonModule.Error, CommonModule.OK,
  CommonForm.Form, CommonTemplate.PrintForm, HTTPService.ProbeService,
  Subsystem.Subsystem, CommonAttribute.CommonAttribute, SessionParameter.SessionParameter.
  CommonTemplate.PrintForm has the English Synonym "Print Form".
"""

from harness import (
    clean_call,
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_not_contains, assert_no_diff, e2e_test, PROJECT, TESTS_PROJECT,
    assert_no_diff_rel, TESTS_PROJECT_REL, read_disk,
    wait_for_project_ready, settle_or_fail,
)


# ──────────────────────────────────────────────────────────────────────────────
# Happy paths
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_objects", kind="write-metadata")
def test_member_search_follows_referenced_metadata_owners():
    source = "ExternalDataSource.E2ESearchSource"
    table = source + ".Table.T"
    cube = source + ".Cube.C"
    dimension = cube + ".DimensionTable.DT"
    field = table + ".Field.SalePrice"
    nested = dimension + ".Field.DimensionPrice"
    child = "Subsystem.Subsystem.Subsystem.E2ESearchChild"
    root = "src/ExternalDataSources/E2ESearchSource"
    for fqn, path in [
            (source, root + "/E2ESearchSource.mdo"),
            (table, root + "/Tables/T/T.mdo"),
            (field, root + "/Tables/T/T.mdo"),
            (cube, root + "/Cubes/C/C.mdo"),
            (dimension, root + "/Cubes/C/DimensionTables/DT/DT.mdo"),
            (nested, root + "/Cubes/C/DimensionTables/DT/DT.mdo"),
            (child, "src/Subsystems/Subsystem/Subsystems/E2ESearchChild/E2ESearchChild.mdo")]:
        assert wait_for_project_ready(), "before creating " + fqn
        created = call("create_metadata", {"projectName": PROJECT, "fqn": fqn})
        assert_ok(created, fqn)
        assert_contains(read_disk(path), "<name>" + fqn.rsplit(".", 1)[1] + "</name>", fqn)
    assert wait_for_project_ready(), "index the referenced owners"
    for kind, address in [("ExternalDataSource", field), ("ВнешнийИсточникДанных", nested),
                          ("Подсистема", child)]:
        result = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": kind,
                      "searchMembers": True, "textFilter": address.rsplit(".", 1)[1]})
        assert_ok(result, address)
        assert_contains(result.text, "**Total:** 1 matches", address)
        assert_contains(result.text, "| " + address + " | Name |", "full owner chain")
        assert_not_contains(result.text, "No metadata matches found.", address)
        assert_not_contains(result.text, "**Incomplete:**", address)


@e2e_test(tool="get_metadata_objects", kind="read")
def test_search_member_and_form_item_addresses():
    args = {"projectName": PROJECT, "metadataType": "Справочник", "textFilter": "attribute",
            "searchMembers": True, "limit": 1}
    first = call("get_metadata_objects", args)
    assert_ok(first, "member matches")
    assert_contains(first.text, "| Catalog.Catalog.Attribute.Attribute | Name |", "metadata attribute")
    assert_contains(first.text, "**Incomplete:** page limit reached", "one extra hit proves another page")
    assert_contains(first.text, "Form models opened: 1. The total is unknown.", "scan coverage")
    assert_contains(first.text, "Narrow with metadataType or nameFilter", "recovery")
    assert_contains(first.text, "**Found so far:** 2 matches (showing 1-1 of at least 2; next page: offset=1)",
                    "the lookahead is a lower bound")
    assert_not_contains(first.text, "**Total:**", "no exact count on an unfinished walk")
    assert_contains(first.text, "next page: offset=1", "more hits in the form")
    assert_not_contains(first.text, ".Form.ItemForm.Field.Attribute", "later page")
    second = call("get_metadata_objects", dict(args, offset=1))
    assert_ok(second, "form items")
    assert_contains(second.text, "| Catalog.Catalog.Form.ItemForm.Field.Attribute | Name |", "form field")
    assert_not_contains(second.text, "Catalog.Catalog.Attribute.Attribute", "previous page")
    scoped = dict(args, nameFilter="cat", nameMatch="prefix", includeFormItems=False)
    metadata = call("get_metadata_objects", scoped)
    assert_ok(metadata, "owner-filtered metadata without form contents")
    assert_contains(metadata.text, "**Total:** 1 matches", "only the attribute remains")
    assert_contains(metadata.text, "| Catalog.Catalog.Attribute.Attribute | Name |", "matching owner")
    assert_not_contains(metadata.text, ".Form.ItemForm.Field.", "items excluded")
    assert_not_contains(metadata.text, "**Incomplete:**", "complete metadata-only scan")
    excluded = call("get_metadata_objects", dict(scoped, nameFilter="talog"))
    assert_ok(excluded, "owner prefix does not match")
    assert_contains(excluded.text, "**Total:** 0 matches", "wrong owner prefix")
    assert_not_contains(excluded.text, "Catalog.Catalog.Attribute.Attribute", "rejected owner")
    assert_no_diff()


@e2e_test(tool="get_metadata_objects", kind="read")
def test_extension_origins_and_name_prefix():
    args = {"projectName": TESTS_PROJECT, "metadataType": "Catalog"}
    for origin, counts, present, absent in [
            ("own", "1 objects (adopted 0, own 1)", "tests_ExtOnly", "Catalog"),
            ("adopted", "1 objects (adopted 1, own 0)", "Catalog", "tests_ExtOnly")]:
        result = call("get_metadata_objects", dict(args, origin=origin))
        assert_ok(result, origin)
        assert_contains(result.text, "**Total:** " + counts, origin)
        assert_contains(result.text, "\n| " + present + " |", origin)
        assert_not_contains(result.text, "\n| " + absent + " |", origin)
    both = call("get_metadata_objects", args)
    assert_ok(both, "both origins")
    assert_contains(both.text, "**Total:** 2 objects (adopted 1, own 1)", "extension total")
    for fragment, total in [("TeStS_", 1), ("Ext", 0)]:
        result = call("get_metadata_objects", dict(args, nameFilter=fragment, nameMatch="prefix"))
        assert_ok(result, fragment)
        assert_contains(result.text, f"**Total:** {total} objects", fragment)
    assert_no_diff_rel(TESTS_PROJECT_REL)
    assert_no_diff()


@e2e_test(tool="get_metadata_objects", kind="read")
def test_invalid_member_and_origin_filters():
    for args, bad, fix in [({"origin": "base"}, "base", "adopted"),
                           ({"nameMatch": "exact"}, "exact", "prefix"),
                           ({"nameMatch": "prefix"}, "prefix", "nameFilter"),
                           ({"includeFormItems": False}, "includeFormItems", "searchMembers"),
                           ({"searchMembers": True}, "searchMembers", "textFilter")]:
        result = call("get_metadata_objects", dict(args, projectName=PROJECT))
        assert_error_quality(assert_error(result, bad), names=[bad], suggests=[fix])
    assert_no_diff()


@e2e_test(tool="get_metadata_objects", kind="read")
def test_lists_catalog_and_does_not_mutate():
    # Default metadataType ('all') must enumerate the configuration; the fixture's
    # Catalog "Catalog" is a real object that MUST appear with its Catalog type.
    r = call("get_metadata_objects", {"projectName": PROJECT})
    assert_ok(r, "get_metadata_objects all")
    # Name column value — present iff the tool actually walked config.getCatalogs().
    assert_contains(r.text, "Catalog", "the 'all' listing must include the fixture Catalog")
    # Type token proves the row was built (not just an echo of our project name).
    assert_contains(r.text, "CommonModule",
                    "the 'all' listing must include common modules with their Type")
    for metadata_type in (
            "CommonForm", "CommonTemplate", "HTTPService", "SessionParameter", "Subsystem"):
        assert_contains(r.text, metadata_type,
                        f"the 'all' listing must include the fixture {metadata_type} kind")
    # A BASE configuration keeps the original columns: the Origin column (and its
    # extension-only labels) is appended ONLY for an extension project, so a base
    # listing must NOT carry it (extension-origin coverage: test_extension_coverage).
    assert_not_contains(r.text, "| Origin |",
                        "a base configuration listing must not gain the extension Origin column")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="write-metadata")
def test_lists_xdto_packages_the_xdto_tools_need_the_fqn_of():
    # An XDTO package had no listing route at all, so the advice the XDTO tools give
    # ("check the name with get_metadata_objects") could not be followed (issue #321).
    # The fixture ships none, so one is seeded here.
    pkg = "GMOXdtoPkg"
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "XDTOPackage." + pkg}),
              "seed an XDTO package to list")
    wait_for_project_ready()

    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "xdtoPackages"})
    assert_ok(r, "get_metadata_objects xdtoPackages")
    assert_contains(r.text, pkg, "the xdtoPackages filter must list the seeded package")
    assert_contains(r.text, "XDTOPackage", "the row must carry the XDTOPackage type token")
    assert_not_contains(r.text, "Catalog |",
                        "the xdtoPackages filter must not leak other categories")

    # The type NAME resolves to the same category - that is the token an agent sends.
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "XDTOPackage"})
    assert_ok(r, "the type-name token must resolve to the same category")
    assert_contains(r.text, pkg, "the type-name token must list the seeded package")

    # And the default 'all' listing must include it too, so a caller who does not know
    # the category still sees the package.
    r = call("get_metadata_objects", {"projectName": PROJECT})
    assert_ok(r, "the 'all' listing")
    assert_contains(r.text, pkg, "the 'all' listing must include XDTO packages")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_filter_commonmodules_returns_both_fixture_modules():
    # metadataType=commonModules must return ONLY common modules. "Error" and "OK" are two
    # stable fixture probes; both Names must appear -> proves the collector ran and the filter
    # selected the right family without asserting the fixture's full common-module inventory.
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "commonModules"})
    assert_ok(r, "get_metadata_objects commonModules")
    assert_contains(r.text, "Error", "commonModules filter must list CommonModule 'Error'")
    assert_contains(r.text, "OK", "commonModules filter must list CommonModule 'OK'")
    assert_contains(r.text, "| Calc | Calc |  | CommonModule | Yes | - |")
    assert_not_contains(r.text, "| Calc | Calc |  | CommonModule | - | - |")
    # The filter narrative is echoed in the markdown header — proves filtering applied.
    assert_contains(r.text, "commonModules", "header should report the active filter")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_namefilter_narrows_results():
    # nameFilter is a case-insensitive partial match. "rror" matches CommonModule
    # "Error" but NOT "OK" -> if filtering were broken (ignored), "OK" would leak in.
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "commonModules", "nameFilter": "rror"})
    assert_ok(r, "get_metadata_objects nameFilter=rror")
    assert_contains(r.text, "Error", "nameFilter 'rror' must keep CommonModule 'Error'")
    # Mutation guard: a broken (ignored) filter would still emit the 'OK' module row.
    # The 'OK' Name appears in the table only as its own row's first cell; assert the
    # row marker for OK is absent. The OK module has an empty module file -> its row,
    # if present, reads "| OK |". Its absence is the discriminating signal.
    assert "| OK " not in r.text, \
        "nameFilter 'rror' must EXCLUDE CommonModule 'OK' (filter must actually filter)"
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_textfilter_matches_fixture_synonym_in_selected_language():
    # CommonTemplate.PrintForm has Name="PrintForm" but Synonym(en)="Print Form" in the
    # checked-in fixture. The space makes this a synonym-only match, not a Name match.
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "commonTemplates",
              "textFilter": "print form", "language": "en"})
    assert_ok(r, "get_metadata_objects textFilter=print form language=en")
    assert_contains(r.text, "| PrintForm | Print Form |",
                    "textFilter must match the fixture's effective-language synonym")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_filter_by_english_type_name_token_returns_only_that_type():
    # issue #289 fix: metadataType now ALSO accepts a standard type-name token (the FQN
    # form, e.g. "CommonModule"), not just the legacy category token ("commonModules").
    # Must behave identically to test_filter_commonmodules_returns_both_fixture_modules -
    # both resolve to the same internal category via MetadataTypeUtils.
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "CommonModule"})
    assert_ok(r, "get_metadata_objects metadataType=CommonModule (type-name token)")
    assert_contains(r.text, "Error", "type-name filter must list CommonModule 'Error'")
    assert_contains(r.text, "OK", "type-name filter must list CommonModule 'OK'")
    # Mutation guard: a broken (ignored) filter would leak in the fixture Catalog row -
    # the ONLY object in the fixture whose Name/Type is "Catalog", so its total absence
    # proves the filter narrowed to common modules only.
    assert_not_contains(r.text, "Catalog",
                        "CommonModule type-name filter must EXCLUDE the fixture Catalog")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_filter_by_russian_type_name_token_returns_only_that_type():
    # Bilingual side of the same fix: the Russian singular "Справочник" (Catalog) must
    # resolve to the same category as the English "Catalog"/"catalogs" token, via the
    # shared MetadataTypeUtils resolver (not a second hand-rolled Russian table).
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "Справочник"})
    assert_ok(r, "get_metadata_objects metadataType=Справочник (Russian type-name token)")
    assert_contains(r.text, "Catalog", "Russian type-name filter must list the fixture Catalog")
    # Mutation guard: a broken (ignored) filter would leak in CommonModule rows.
    assert_not_contains(r.text, "CommonModule",
                        "Russian type-name filter must EXCLUDE common modules")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix (mandatory)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_objects", kind="read")
def test_namefilter_still_ignores_the_synonym():
    """The other half of the additive contract: nameFilter must NOT have gained Synonym.

    Same object, same text, same language as the textFilter test above - only the parameter
    differs. "print form" occurs solely in CommonTemplate.PrintForm's Synonym, never in its
    Name, so a nameFilter hit here would mean the published Name-only contract silently
    widened. Without this the textFilter test alone would pass just as happily on a build
    that made BOTH parameters search synonyms.
    """
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "metadataType": "commonTemplates",
              "nameFilter": "print form", "language": "en"})
    assert_ok(r, "get_metadata_objects nameFilter=print form language=en")
    assert_not_contains(r.text, "| PrintForm |",
                        "nameFilter matches the programmatic Name only, never the Synonym")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_namefilter_and_textfilter_are_mutually_exclusive():
    name_value = "PrintForm"
    text_value = "Print Form"
    r = call("get_metadata_objects",
             {"projectName": PROJECT, "nameFilter": name_value,
              "textFilter": text_value, "language": "en"})
    err = assert_error(r, "nameFilter and textFilter together")
    assert_error_quality(
        err,
        names=["nameFilter", name_value, "textFilter", text_value],
        suggests=["Use either", "programmatic Name", "effective language"],
        ctx="mutually exclusive filters name both values and explain their roles",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_missing_projectname_errors_clearly():
    # Required param omitted -> JsonUtils.requireArgument -> "projectName is required".
    r = call("get_metadata_objects", {})
    err = assert_error(r, "missing required projectName")
    # AUDIT: the message names the missing param but offers NO next step (no mention
    # of list_projects to discover a valid project name). Keep suggests=[] and flag it.
    assert_error_quality(err, names=["projectName"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_nonexistent_project_errors_and_names_value():
    # Resolves to ToolResult.error("Project not found: <name>").
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("get_metadata_objects", {"projectName": bad})
    err = assert_error(r, "non-existent project")
    # AUDIT: error names the bad project but is NOT actionable — it does not point at
    # list_projects (the sibling tool that enumerates valid project names). suggests=[]
    # is deliberate; this is a fix-card to add a next-step hint to the message.
    assert_error_quality(err, names=[bad], suggests=[],
                         ctx="non-existent project names the bad value")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_invalid_metadatatype_errors_actionably():
    # An unknown token is distinct from a known type whose collection happens to be empty.
    # The error names the bad value, enumerates the generated configuration vocabulary,
    # includes `all`, and points to the guide that explains accepted spellings.
    bad = "NotAType"
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": bad})
    err = assert_error(r, "invalid metadataType value")
    assert_error_quality(err, names=[bad], suggests=["all", "Catalog", "Role",
                                                     "get_tool_guide"],
                         ctx="invalid metadataType names the value and lists valid types")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_subsystem_type_name_lists_fixture_root():
    # Configuration.getSubsystems() exposes addressable top-level roots. Nested subsystems
    # intentionally belong to list_subsystems, which can represent their tree path.
    r = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": "Subsystem"})
    assert_ok(r, "get_metadata_objects metadataType=Subsystem")
    assert_contains(r.text, "| Subsystem |",
                    "Subsystem filter must list the fixture's addressable root subsystem")
    assert_not_contains(r.text, "CommonModule",
                        "Subsystem filter must not leak objects of other types")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_windowed_formatter_contract():
    from read_host_contracts import contract_get_metadata_objects
    contract_get_metadata_objects(call, "WINDOWED")
    assert_no_diff("pinned formatter reads must not change fixture files")


@e2e_test(tool="get_metadata_objects", kind="action")
def test_listing_right_after_clean_project_lists_or_says_restarting():
    """clean_project, then IMMEDIATELY list the configuration (#1058).

    The clean restarts the project context; a read landing in that window used to die with a
    bare NullPointerException from Xtext's CurrentDescriptions (logged at ERROR). The tool must
    either wait and retry internally and return the real listing, or answer a retryable
    "project is restarting" error that names the project and says to retry.

    Anti-cheat: the success branch must carry fixture rows (a response that is empty or lost the
    objects fails); the error branch must name the project and say retry and must NOT be the
    leaked NullPointerException / "Unknown error" (the pre-fix answer). A tool that fails the
    race either way fails one of the two branches.
    """
    cleaned = clean_call({"projectName": PROJECT})
    assert_ok(cleaned, "clean before the immediate listing")
    r = call("get_metadata_objects", {"projectName": PROJECT, "limit": 1000})
    if r.is_error:
        err = r.error_text()
        assert_error_quality(err, names=[PROJECT], suggests=["retry"],
                             ctx="a read that hit the restart must say the project is restarting")
        assert_not_contains(err, "NullPointerException", "no leaked NPE")
        assert_not_contains(err, "Unknown error", "no opaque failure")
    else:
        assert_contains(r.text, "CommonModule",
                        "the listing right after a clean must still carry the fixture modules")
        assert_contains(r.text, "HTTPService", "the listing must carry the fixture HTTPService")
    assert_no_diff("a read tool must not touch the project on disk")
    settle_or_fail("leaving the project ready for the next test")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_extension_scope_get_metadata_objects():
    from harness import TESTS_PROJECT, TESTS_PROJECT_REL, assert_no_diff_rel, split_markdown_row
    result = call("get_metadata_objects", {"projectName": TESTS_PROJECT, "metadataType": "Catalog"})
    assert_ok(result)
    assert_contains(result.text, "**Extension scope:** This extension's modules (possibly just interceptors) only. "
                    "For adopted objects, also read the base project '" + PROJECT + "'.")
    rows = [split_markdown_row(line) for line in result.text.splitlines()]
    assert [row[3:] for row in rows if row and row[0] == "Catalog"] == [
        ["Catalog", "-", "-", "core (adopted)"]], result.text
    assert [row[3:] for row in rows if row and row[0] == "tests_ExtOnly"] == [
        ["Catalog", "-", "-", "extension"]], result.text
    assert_not_contains(result.text, "No metadata objects found.")
    assert_no_diff_rel(TESTS_PROJECT_REL)
    assert_no_diff()


@e2e_test(tool="get_metadata_objects", kind="write-metadata")
def test_module_flags_require_files():
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Catalog.NoSourceProbe"}))
    for kind in ("Catalog", "Справочник"):
        result = call("get_metadata_objects", {"projectName": PROJECT, "metadataType": kind,
                                               "nameFilter": "NoSourceProbe"})
        assert_ok(result)
        assert_contains(result.text, "| NoSourceProbe |")
        assert_contains(result.text, "| Catalog | - | - |")
        assert_not_contains(result.text, "| Catalog | Yes | Yes |")
