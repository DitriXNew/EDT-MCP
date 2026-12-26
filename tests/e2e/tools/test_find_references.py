"""
e2e tests for find_references (kind: read).

What the tool does
------------------
find_references finds every place a top-level *metadata OBJECT* (addressed by its
FQN, e.g. 'Catalog.Catalog', 'CommonModule.Calc') is used: in other metadata
objects (Configuration containment, form attributes/items, produced-type usages,
input-by-string, etc.) AND in BSL code. ResponseType is MARKDOWN, so the payload
is in r.text (r.structured is None for the success path; the structured-error
diversion still populates r.structured on isError).

IMPORTANT — this is an OBJECT-level reference finder, NOT a method/symbol finder.
The required params are projectName + objectFqn (plus an optional `limit`,
default 100, clamped to 500). It does NOT take a line/column position; it does
NOT find references to a single BSL method. So 'find references to the Add()
call' is out of scope for THIS tool (that is go_to_definition / call-hierarchy
territory) — here we exercise the object FQN contract.

Output shape (verified live against the committed TestConfiguration fixture):
  # References to <normalizedFqn>

  **Total references found:** <N>

  [**Scan incomplete:** <why>]          (optional paragraph: a search-scope project is not
                                        ready, adopted copies could not be searched, or EDT
                                        skips its checks in the scope; the count may be low)

  - <metadata path> [ - <feature>]      (one per metadata reference, sorted)
  ...
  ### BSL Modules                       (only when BSL refs exist)
  - <fqn> <moduleType>[ (project P)] [Line X; Line Y]

Fixture truth (committed; values confirmed by calling the live tool):
  - Catalog.Catalog -> 9 references, including the Configuration containment
    'Configuration - Catalogs - catalogs' and form-item data-path usages like
    'Catalog.Catalog.Form.ItemForm.Form - Items.Code.Data path - Type: types'.
  - CommonModule.Calc -> 3 references, including its Configuration containment
    and the pre-existing extension usage, rendered project-qualified as
    'CommonModule.tests_SampleTests Module (project TestConfiguration.tests)'.
  - CommonModule.OK -> 2 references (same Configuration containment shape).
  - Subsystem.Subsystem -> 1 reference: 'Configuration - Subsystems - subsystems'.
  Measured: extension BSL usages of an adopted copy are surfaced against the base object;
  its extension-Configuration containment is not, because BM back-references use the base target.
  No shared-fixture change is needed: the Calc extension usage predates this feature and proves it.
  Every object in this tiny fixture is at least referenced by its Configuration
  containment, so there is no genuine 0-reference object to exercise the
  "No references found." branch — that branch is therefore NOT asserted here
  (we do not fabricate a fixture for it). See AUDIT note below.

Bilingual contract (CLAUDE.md): the metadata TYPE token is dialect-aware and
normalized to English before resolution; the object NAME is the programmatic
Name and is unchanged. Verified live:
  - 'Справочник.Catalog' (Russian token) resolves to the SAME object and the
    heading is normalized to the English 'Catalog.Catalog'.
  - 'Catalogs.Catalog' (English PLURAL token) also resolves to 'Catalog.Catalog'.
  - 'ОбщийМодуль.OK' (Russian CommonModule token) resolves to 'CommonModule.OK'.
  - For a NON-existent Russian-token FQN the error message shows the NORMALIZED
    English FQN (the token is normalized before the not-found check).

Real execute()/findReferences error paths exercised below (live-confirmed text):
  - projectName missing        -> "projectName is required"
  - objectFqn missing          -> "objectFqn is required"
  - project not found          -> "Project not found: <name>. Use list_projects
                                  to see available projects." (shared
                                  ProjectContext.notFoundMessage — actionable)
  - object not found (2 parts) -> "Object not found: <fqn>"
  - sub-object FQN (>2 parts)  -> "Object not found: <fqn>. find_references only
                                  supports top-level metadata objects (...). Sub-objects
                                  such as attributes, forms, commands and tabular
                                  sections are not supported (...)."  (the rich,
                                  actionable variant)
"""

import re
import time

from harness import (
    module_address,
    module_file,
    clean_call,
    rename_call,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    settle_or_fail,
    PROJECT,
    TESTS_PROJECT,
    EXT_OBJECTS_PROJECT,
    wait_for_project_ready,
    wait_for_named_projects_ready,
)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="find_references", kind="read")
def test_catalog_references_real_usages_and_does_not_mutate():
    """Find references to the real fixture object Catalog.Catalog and assert the
    fixture-specific reference set. Each assertion is tied to a concrete usage in
    the committed fixture, so a broken tool (no-op, wrong target, dropped category,
    miscounted) would FAIL at least one of them."""
    r = call("find_references", {
        "projectName": PROJECT,
        "objectFqn": "Catalog.Catalog",
    })
    assert_ok(r, "find_references on Catalog.Catalog")

    # MARKDOWN tool -> success payload lives in r.text, never r.structured.
    assert r.structured is None, \
        "find_references is a MARKDOWN tool; structuredContent must be None on success"

    # Heading echoes the resolved FQN.
    assert_contains(r.text, "# References to Catalog.Catalog",
                    "heading must carry the resolved object FQN")

    # Exact count is fixture-deterministic (9 real references). A miscount or a
    # broken collector changes this number, so asserting the literal total is a
    # strong mutation guard (not a vague 'non-empty').
    assert_contains(r.text, "**Total references found:** 9",
                    "Catalog.Catalog has exactly 9 references in the fixture")

    # The Configuration containment reference (every top object has it). Proves the
    # back-reference collector ran and the path/feature formatting is correct.
    assert_contains(r.text, "Configuration - Catalogs - catalogs",
                    "the Configuration containment reference must be listed")

    # A form-item produced-type usage: proves the tool follows produced types and
    # walks into the owned ItemForm, formatting the inner EDT-style path + feature.
    assert_contains(r.text, "Catalog.Catalog.Form.ItemForm.Form - Items.Code.Data path - Type: types",
                    "the ItemForm Code data-path produced-type usage must be listed")

    # An input-by-string usage (a non-form, non-BSL metadata reference category).
    assert_contains(r.text, "Catalog.Catalog - Input by string - Code",
                    "the input-by-string Code reference must be listed")

    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_common_module_references_configuration_containment():
    """A CommonModule object resolves and its references are found. CommonModule.Calc
    has two metadata references and one indexed BSL usage of its adopted extension
    copy -> exactly 3 references. This proves object resolution, adopted-target
    augmentation and extension source scoping for a *different* metadata type than
    Catalog, with its own deterministic count."""
    r = call("find_references", {
        "projectName": PROJECT,
        "objectFqn": "CommonModule.Calc",
    })
    assert_ok(r, "find_references on CommonModule.Calc")
    assert_contains(r.text, "# References to CommonModule.Calc",
                    "heading must carry the CommonModule FQN")
    assert_contains(r.text, "**Total references found:** 3",
                    "CommonModule.Calc has exactly 3 references in the fixture")
    assert_contains(r.text, "Configuration - Common modules - commonModules",
                    "the Configuration commonModules containment reference must be listed")
    # This extension usage predates adopted-target support and needs no purpose-built fixture.
    # It is the sole regression proof that searching the BASE Calc surfaces BSL references
    # resolved to the extension's ADOPTED Calc copy.
    # The row is qualified with its owning PROJECT because an adopted copy keeps the base module's
    # relative path: without that qualifier a base row and an extension row sharing a line collapse
    # into one (relative path plus line is the whole deduplication key).
    assert_contains(r.text, "- " + "CommonModule.tests_SampleTests Module (project TestConfiguration.tests)" + " [Line ",
                    "the extension BSL usage of the adopted Calc module must be listed, "
                    "qualified with the extension project it lives in")
    assert_not_contains(r.text, ".bsl", "a BSL row names the module address, never a file path")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_subsystem_single_configuration_reference():
    """Subsystem.Subsystem is referenced exactly once (the Configuration owns it).
    Asserting the single, specific reference proves the count and the
    Subsystems-category path formatting are both correct."""
    r = call("find_references", {
        "projectName": PROJECT,
        "objectFqn": "Subsystem.Subsystem",
    })
    assert_ok(r, "find_references on Subsystem.Subsystem")
    assert_contains(r.text, "# References to Subsystem.Subsystem",
                    "heading must carry the Subsystem FQN")
    assert_contains(r.text, "**Total references found:** 1",
                    "Subsystem.Subsystem has exactly 1 reference in the fixture")
    assert_contains(r.text, "Configuration - Subsystems - subsystems",
                    "the single Configuration subsystems reference must be listed")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_russian_type_token_normalizes_and_yields_same_object():
    """Bilingual addressing (CLAUDE.md): the metadata TYPE token may be Russian.
    'Справочник' is the Russian token for Catalog; 'Справочник.Catalog' must
    resolve to the SAME object and the heading must normalize back to the English
    'Catalog.Catalog' (the object NAME 'Catalog' is the programmatic Name and is
    unchanged). A tool that only accepted the English token would error here, and
    a tool that failed to normalize the heading would print the Russian token."""
    russian_fqn = "Справочник.Catalog"
    r = call("find_references", {
        "projectName": PROJECT,
        "objectFqn": russian_fqn,
    })
    assert_ok(r, "find_references with Russian type token")
    # normalizeFqn rewrites the Russian token to English in the heading.
    assert_contains(r.text, "# References to Catalog.Catalog",
                    "Russian type token must normalize to the English FQN heading")
    # The Russian token must NOT leak into the rendered output.
    assert_not_contains(r.text, "Справочник",
                        "the Russian type token must be normalized away, not echoed")
    # Same underlying object -> same deterministic reference set.
    assert_contains(r.text, "**Total references found:** 9",
                    "Russian-token resolution must yield the identical 9-reference set")
    assert_contains(r.text, "Configuration - Catalogs - catalogs",
                    "Russian-token resolution must yield the identical references")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_plural_english_type_token_resolves_same_object():
    """The English type token is also accepted in its PLURAL form: 'Catalogs.Catalog'
    must resolve to the same 'Catalog.Catalog' object (MetadataTypeUtils handles
    singular/plural). Heading normalizes to the singular English FQN. This guards
    the singular/plural branch of the resolver, distinct from the ru/en branch."""
    r = call("find_references", {
        "projectName": PROJECT,
        "objectFqn": "Catalogs.Catalog",
    })
    assert_ok(r, "find_references with English plural type token")
    assert_contains(r.text, "# References to Catalog.Catalog",
                    "plural type token must normalize to the singular FQN heading")
    assert_contains(r.text, "**Total references found:** 9",
                    "plural-token resolution must yield the identical 9-reference set")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (mandatory)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="find_references", kind="read")
def test_missing_projectname_errors_and_names_param():
    """Required projectName omitted -> the shared requireArgument guard fires FIRST
    (projectName is checked before objectFqn) -> "projectName is required"."""
    r = call("find_references", {"objectFqn": "Catalog.Catalog"})
    e = assert_error(r, "missing projectName")
    # The shared required-arg guard maps projectName -> list_projects, so the error names the
    # missing param AND points at the tool that enumerates valid project names.
    assert_error_quality(e, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName names the param + steers to list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_missing_objectfqn_errors_and_names_param():
    """projectName present but the required objectFqn omitted -> the SECOND guard
    fires -> "objectFqn is required" (projectName must be present, else its guard
    wins first)."""
    r = call("find_references", {"projectName": PROJECT})
    e = assert_error(r, "missing objectFqn")
    # The shared required-arg guard maps objectFqn -> get_metadata_objects, so the error names
    # the missing param AND points at the tool that enumerates object FQNs.
    assert_error_quality(e, names=["objectFqn"], suggests=["get_metadata_objects"],
                         ctx="missing objectFqn names the param + steers to get_metadata_objects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_project_name_with_a_separator_is_not_found():
    """No project can have such a name; the answer is the one an unknown project gets."""
    bogus = "bad/name"
    r = call("find_references", {"projectName": bogus, "objectFqn": "Catalog.Catalog"})
    e = assert_error(r, "a project name with a separator")
    assert_error_quality(e, names=["Project not found: " + bogus], suggests=["list_projects"])
    assert_no_diff("a rejected call must not change the project")


@e2e_test(tool="find_references", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Valid-shaped args but the project does not exist -> ProjectContext.exists()
    is false -> the shared ProjectContext.notFoundMessage:
    "Project not found: <name>. Use list_projects to see available projects."
    The error both names the bad value AND points at list_projects (the sibling
    tool that enumerates valid project names), so it is actionable."""
    bad = "NoSuchProject_ZZZ_e2e"
    started = time.monotonic()
    r = call("find_references", {"projectName": bad, "objectFqn": "Catalog.Catalog"})
    elapsed = time.monotonic() - started
    e = assert_error(r, "non-existent project")
    # #800: the pre-scan readiness wait (up to 10 s) must not stand in front of this instant error;
    # a missing project can never become ready.
    assert elapsed < 8.0, "a non-existent project must error without the 10 s settle: %.1f s" % elapsed
    # Names the bad project AND is actionable: the migrated message carries the
    # list_projects discovery tail.
    assert_error_quality(e, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_nonexistent_object_errors_and_names_value():
    """Correct type token + correct 2-part FQN shape, but no such Catalog exists ->
    MetadataTypeUtils.findObject returns null and the FQN has only 2 parts ->
    "Object not found: <fqn>"."""
    bad = "Catalog.NoSuchCatalog_e2e"
    r = call("find_references", {"projectName": PROJECT, "objectFqn": bad})
    e = assert_error(r, "non-existent object")
    # AUDIT: names the bad FQN but offers no next step (no get_metadata_objects /
    # list hint to discover valid object names). suggests=[] -> fix-card.
    assert_error_quality(e, names=[bad], suggests=[],
                         ctx="non-existent object names the bad value")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_bad_type_token_errors_and_names_value():
    """An unrecognized type token ('NotAType') is named as an unknown metadata
    type, in either dialect, not reported as a missing object - so the caller
    fixes the type instead of looking for an object."""
    for bad, token in (("NotAType.Whatever", "NotAType"), ("НеТип.Чтото", "НеТип")):
        r = call("find_references", {"projectName": PROJECT, "objectFqn": bad})
        e = assert_error(r, "unrecognized type token")
        assert_error_quality(e, names=[bad], suggests=[],
                             ctx="bad type token names the bad value")
        assert_contains(e, f"Unknown metadata type '{token}'", "the reason names the bad type token")
        assert_not_contains(e, "Object not found", "an unknown TYPE is not a missing object")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_no_dot_fqn_errors_and_names_value():
    """A degenerate FQN with no dot ('JustAName') splits to <2 parts -> findObject
    returns null -> "Object not found: JustAName". Confirms the malformed (no type
    prefix) shape is rejected with the value named."""
    bad = "JustAName"
    r = call("find_references", {"projectName": PROJECT, "objectFqn": bad})
    e = assert_error(r, "no-dot FQN")
    assert_error_quality(e, names=[bad], suggests=[],
                         ctx="no-dot FQN names the bad value")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_subobject_fqn_4parts_errors_actionably():
    """A 4-part sub-object FQN ('Catalog.Catalog.Attribute.Attribute') uses a REAL
    existing parent object but addresses a sub-object (an attribute). The tool only
    supports top-level objects -> the RICH, actionable error variant fires (more
    than 2 dot parts): it names the bad FQN AND explains that only top-level objects
    are supported, with concrete examples. This is a GOOD error -> assert its quality
    in full (not weakened)."""
    bad = "Catalog.Catalog.Attribute.Attribute"
    r = call("find_references", {"projectName": PROJECT, "objectFqn": bad})
    e = assert_error(r, "sub-object FQN (4 parts)")
    # Names the bad value AND is actionable: states the supported scope ("top-level
    # metadata objects") and that sub-objects/attributes are unsupported.
    assert_error_quality(e, names=[bad],
                         suggests=["top-level metadata objects", "attributes"],
                         ctx="sub-object FQN names value and explains the supported scope")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_subobject_fqn_3parts_errors_actionably():
    """Boundary: a 3-part FQN ('Catalog.Catalog.Attribute') is the smallest input
    that trips the >2-dot-parts branch -> the same RICH sub-object error. Uses a
    real existing parent so the rejection is about the sub-object SHAPE, not a
    missing parent. Guards the exact '> 2' boundary of the dot-part check."""
    bad = "Catalog.Catalog.Attribute"
    r = call("find_references", {"projectName": PROJECT, "objectFqn": bad})
    e = assert_error(r, "sub-object FQN (3 parts, boundary)")
    assert_error_quality(e, names=[bad],
                         suggests=["top-level metadata objects", "attributes"],
                         ctx="3-part sub-object FQN trips the rich error at the boundary")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_russian_token_nonexistent_object_normalizes_value_in_error():
    """Bilingual + negative: a Russian-token FQN for a NON-existent object
    ('Справочник.NoSuchCat_e2e') is normalized BEFORE the not-found check, so the
    error names the NORMALIZED English FQN 'Catalog.NoSuchCat_e2e' (NOT the raw
    Russian input). This documents the real observed contract: normalization
    happens first, then resolution fails. Asserting the normalized value also
    proves the error is not echoing the raw input blindly."""
    normalized = "Catalog.NoSuchCat_e2e"
    r = call("find_references", {"projectName": PROJECT, "objectFqn": "Справочник.NoSuchCat_e2e"})
    e = assert_error(r, "non-existent object via Russian token")
    # The error must name the normalized English FQN; the Russian token must NOT
    # appear (it was normalized away before the not-found message was built).
    assert_error_quality(e, names=[normalized], suggests=[],
                         ctx="Russian-token not-found error names the normalized FQN")
    assert_not_contains(e, "Справочник",
                        "the not-found error must show the normalized token, not the Russian one")
    assert_no_diff("an invalid call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# THE LIMIT BOUNDS THE SEARCH (#931)
# ──────────────────────────────────────────────────────────────────────────────
# `limit` used to be a limit*10 cap on what was kept, inside a walk that always ran to the end, and
# the report never said that anything was cut. Now the search stops one reference past `limit`
# (the proof that more exist), shows the first `limit`, and says so instead of claiming a total.
# The fixture is tiny, so these pin the bound and its marker, not the wall clock.

STOPPED_AT = "**Search stopped early:** more than %d reference(s) exist; the search stopped at limit=%d"


def _rows(text):
    """Every rendered reference row: metadata rows and BSL module rows both start with '- '."""
    return [line for line in (text or "").splitlines() if line.startswith("- ")]


@e2e_test(tool="find_references", kind="read")
def test_limit_bounds_the_search_and_marks_the_result_incomplete():
    """Catalog.Catalog has 9 references. limit=1 shows exactly one row, names it as SHOWN rather
    than as a total, and says the search stopped at the limit with more references left."""
    r = call("find_references", {"projectName": PROJECT, "objectFqn": "Catalog.Catalog", "limit": 1})
    assert_ok(r, "find_references with limit=1")
    assert_contains(r.text,
                    "**References shown:** 1 (showing first 1, limit reached; pass a higher limit for more)",
                    "the count line must name what is shown and that the limit was reached")
    assert_contains(r.text, STOPPED_AT % (1, 1), "the stop paragraph must say more references exist")
    assert_not_contains(r.text, "**Total references found:**",
                        "a search stopped at the limit must not claim a total")
    rows = _rows(r.text)
    assert len(rows) == 1, "limit=1 must render exactly one reference row: %r" % rows
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_limit_one_below_the_total_stops_and_limit_equal_to_it_completes():
    """The boundary of 'one past the limit': with 9 references, limit=8 finds the 9th and stops,
    limit=9 finds no 10th and reports the complete total with no stop marker."""
    below = call("find_references", {"projectName": PROJECT, "objectFqn": "Catalog.Catalog", "limit": 8})
    assert_ok(below, "find_references with limit=8")
    assert_contains(below.text, "**References shown:** 8 (", "limit=8 shows 8 of the 9 references")
    assert_contains(below.text, STOPPED_AT % (8, 8), "the 9th reference proves that more exist")
    assert len(_rows(below.text)) == 8, _rows(below.text)

    equal = call("find_references", {"projectName": PROJECT, "objectFqn": "Catalog.Catalog", "limit": 9})
    assert_ok(equal, "find_references with limit=9")
    assert_contains(equal.text, "**Total references found:** 9",
                    "a limit equal to the total leaves the search complete")
    assert_not_contains(equal.text, "**Search stopped early:**",
                        "a complete search carries no stop marker")
    assert len(_rows(equal.text)) == 9, _rows(equal.text)
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_limit_stops_in_the_bsl_step_before_the_extension_usage():
    """CommonModule.Calc has two metadata references, then one BSL usage of its adopted copy in the
    extension. The metadata references are collected first, so limit=2 stops on that extension
    usage: it proves more exist but is not shown. limit=3 shows it, qualified with its project."""
    stopped = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc", "limit": 2})
    assert_ok(stopped, "find_references CommonModule.Calc limit=2")
    assert_contains(stopped.text, "**References shown:** 2 (", "limit=2 shows the two metadata references")
    assert_contains(stopped.text, STOPPED_AT % (2, 2), "the extension usage proves that more exist")
    assert_not_contains(stopped.text, "CommonModule.tests_SampleTests",
                        "the reference past the limit is not shown")

    complete = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc", "limit": 3})
    assert_ok(complete, "find_references CommonModule.Calc limit=3")
    assert_contains(complete.text, "**Total references found:** 3", "limit=3 is the whole set")
    assert_contains(complete.text, "CommonModule.tests_SampleTests Module (project TestConfiguration.tests)",
                    "the extension BSL usage is found within the limit")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_limit_bounds_a_search_on_the_extension_project_with_a_russian_type_token():
    """The extension project itself, addressed with the Russian CommonModule token: its own module
    tests_MathHelper has 3 references: its Configuration containment, its own context definition and
    a BSL call in tests_SampleTests. limit=1 stops after one row; the default limit shows all three."""
    stopped = call("find_references", {"projectName": TESTS_PROJECT,
                                       "objectFqn": "ОбщийМодуль.tests_MathHelper", "limit": 1})
    assert_ok(stopped, "find_references on the extension project with limit=1")
    assert_contains(stopped.text, "# References to CommonModule.tests_MathHelper",
                    "the Russian type token normalizes to the English heading")
    assert_contains(stopped.text, "**References shown:** 1 (", "limit=1 shows one reference")
    assert_contains(stopped.text, STOPPED_AT % (1, 1), "the stop paragraph is the same on an extension")
    assert len(_rows(stopped.text)) == 1, _rows(stopped.text)

    complete = call("find_references", {"projectName": TESTS_PROJECT,
                                        "objectFqn": "ОбщийМодуль.tests_MathHelper"})
    assert_ok(complete, "find_references on the extension project with the default limit")
    assert_contains(complete.text, "**Total references found:** 3", "the extension module has 3 references")
    assert_contains(complete.text, "- CommonModule.tests_SampleTests Module [Line ",
                    "the BSL call in tests_SampleTests is listed; its own project is not named")
    assert_not_contains(complete.text, "**Search stopped early:**", "the default limit leaves it complete")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="action")
def test_scan_right_after_clean_project_is_complete_or_says_so():
    """A clean must not lead to a silent omission of the adopted Calc reference (#800)."""
    cleaned = clean_call({"projectName": PROJECT})
    assert_ok(cleaned, "clean before the immediate reference scan")
    result = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc"})
    assert_ok(result, "reference scan immediately after clean")
    count = re.search(r"\*\*Total references found:\*\* (\d+)", result.text or "")
    assert count, "find_references must preserve its parseable count line"
    note = "**Scan incomplete:**" in result.text
    assert int(count.group(1)) == 3 or note, "a silent count below 3 is the #800 defect: %s" % result.text
    fixtures = {PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT}
    if note:
        paragraph = result.text.split("**Scan incomplete:**", 1)[1].split("\n\n", 1)[0]
        assert any(name in paragraph for name in fixtures), paragraph
        assert "were not searched" in paragraph, paragraph

    failures = []
    assert wait_for_project_ready(failure_details=failures), "fixture readiness failed: %s" % failures
    listed = call("list_projects", {"format": "json"})
    assert_ok(listed, "cross-check the markdown readiness gate")
    states = {row["name"]: row["state"] for row in listed.structured["projects"]}
    assert fixtures <= states.keys(), states
    assert all(states[name] != "building" for name in fixtures), \
        "the markdown readiness gate returned while a fixture was building: %r" % states
    states = wait_for_named_projects_ready(fixtures, ctx="complete adopted-target reference scan")
    assert all(states.get(name) == "ready" for name in fixtures), states
    settled = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc"})
    assert_ok(settled, "reference scan after the complete search scope settled")
    count = re.search(r"\*\*Total references found:\*\* (\d+)", settled.text or "")
    assert count and int(count.group(1)) == 3, settled.text
    assert_not_contains(settled.text, "**Scan incomplete:**", "ready scope has no incomplete-scan note")
    assert_no_diff("clean and reference scans must preserve the fixture source files")


@e2e_test(tool="find_references", kind="action")
def test_scan_of_a_scope_without_extensions_right_after_clean_is_complete_or_says_so():
    """The extension's own scope has no extension project: a not-ready answer still names the gap (#1095)."""
    cleaned = clean_call({"projectName": TESTS_PROJECT})
    assert_ok(cleaned, "clean the extension before the immediate reference scan")
    fqn = "CommonModule.tests_MathHelper"
    result = call("find_references", {"projectName": TESTS_PROJECT, "objectFqn": fqn})
    assert_ok(result, "reference scan immediately after the extension clean")
    count = re.search(r"\*\*Total references found:\*\* (\d+)", result.text or "")
    assert count, "find_references must preserve its parseable count line: %s" % result.text
    note = "**Scan incomplete:**" in result.text
    assert int(count.group(1)) == 3 or note, "a silent count below 3 hides the unready index: %s" % result.text
    if note:
        paragraph = result.text.split("**Scan incomplete:**", 1)[1].split("\n\n", 1)[0]
        assert "still not ready: " + TESTS_PROJECT + " (" in paragraph, paragraph
        assert "reach the BSL code index only after EDT checks a module" in paragraph, paragraph
        assert "Adopted copies" not in paragraph, "the extension's scope has no extension: " + paragraph

    wait_for_named_projects_ready({PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT},
                                  ctx="settled extension reference scan")
    settled = call("find_references", {"projectName": TESTS_PROJECT, "objectFqn": fqn})
    assert_ok(settled, "reference scan after the extension settled")
    assert_contains(settled.text, "**Total references found:** 3", "the settled extension scan is complete")
    assert_contains(settled.text, "- CommonModule.tests_SampleTests Module [Line ", "the BSL caller is listed")
    assert_not_contains(settled.text, "**Scan incomplete:**", "a ready scope has no incomplete-scan note")
    assert_no_diff("clean and reference scans must preserve the base fixture")


@e2e_test(tool="find_references", kind="write-metadata")
def test_scheduled_job_method_name_is_a_reference_to_its_common_module():
    """#1368: ScheduledJob.methodName is a string, not a BM cross-reference. A job bound to
    CommonModule.Calc.Add is listed next to Calc's three references; a job bound to nothing is not."""
    bound_job, idle_job = "E2EFindRefsJob1368", "E2EFindRefsIdle1368"
    for job in (bound_job, idle_job):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "ScheduledJob." + job}),
                  "create ScheduledJob." + job)
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "ScheduledJob." + bound_job,
                                       "properties": [{"name": "methodName", "value": "CommonModule.Calc.Add"}]}),
              "bind the job to Calc.Add")
    wait_for_project_ready()
    r = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc"})
    assert_ok(r, "find_references on CommonModule.Calc with a bound scheduled job")
    assert_contains(r.text, "**Total references found:** 4", "Calc's 3 references plus the job")
    assert_contains(r.text, "- ScheduledJob." + bound_job + " - Method name\n",
                    "the bound job is a metadata reference to the module")
    assert_contains(r.text, "CommonModule.tests_SampleTests Module (project TestConfiguration.tests)",
                    "the existing BSL reference is unchanged")
    assert_not_contains(r.text, idle_job, "a job with no method name references nothing")


@e2e_test(tool="find_references", kind="read")
def test_scope_narrows_the_search_and_never_claims_a_total():
    """CommonModule.Calc has two metadata references and one BSL usage: scope=metadata lists only the two,
    scope=code only the one, and each says what it did not search. scope=all is the default search."""
    calc = {"projectName": PROJECT, "objectFqn": "CommonModule.Calc"}
    usage = "- CommonModule.tests_SampleTests Module (project TestConfiguration.tests) [Line "

    metadata = call("find_references", dict(calc, scope="metadata"))
    assert_ok(metadata, "find_references scope=metadata")
    assert_contains(metadata.text, "**Metadata references found:** 2\n", "only the metadata references")
    assert_contains(metadata.text, "**Partial search:** scope=metadata, so BSL code was not searched",
                    "the answer says that the code was not searched")
    assert_contains(metadata.text, "Configuration - Common modules - commonModules", "a metadata reference")
    assert_not_contains(metadata.text, "### BSL Modules", "the code step is skipped")

    code = call("find_references", dict(calc, scope="code"))
    assert_ok(code, "find_references scope=code")
    assert_contains(code.text, "**Code references found:** 1\n", "only the BSL usage")
    assert_contains(code.text, "**Partial search:** scope=code, so metadata objects and event subscriptions "
                    "were not searched", "the answer says that the metadata was not searched")
    assert_contains(code.text, usage, "the BSL usage keeps its line")
    assert_not_contains(code.text, "Configuration - Common modules", "the metadata steps are skipped")
    for narrowed in (metadata, code):
        assert_not_contains(narrowed.text, "**Total references found:**", "a part is not the total")

    full = call("find_references", dict(calc, scope="all"))
    assert_ok(full, "find_references scope=all")
    assert_contains(full.text, "**Total references found:** 3", "scope=all is the full search")
    assert_not_contains(full.text, "**Partial search:**", "a full search leaves nothing out")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_unknown_scope_is_refused():
    r = call("find_references", {"projectName": PROJECT, "objectFqn": "Catalog.Catalog", "scope": "bsl"})
    e = assert_error(r, "unknown scope")
    assert_error_quality(e, names=["scope", "bsl"], suggests=["all", "metadata", "code"],
                         ctx="an unknown scope names the value and the allowed ones")
    assert_no_diff("an invalid call must not touch the project on disk")


SUBSCRIPTIONS_SECTION = "### Event subscriptions that cover this object by a type set\n"


@e2e_test(tool="find_references", kind="write-metadata")
def test_subscriptions_on_the_whole_kind_are_listed_apart_from_the_references():
    """A subscription on every catalog fires for Catalog.Catalog without naming it: it is listed with its
    handler after the references and is not counted. A source that names the catalog is a counted reference
    and is not listed twice; a subscription on every document is not listed at all."""
    kind_wide, named, other = "E2EFindRefsAnyCatalog", "E2EFindRefsNamed", "E2EFindRefsAnyDocument"
    for name, item in ((kind_wide, {"kind": "CatalogObject"}),
                       (named, {"kind": "CatalogObject", "ref": "Catalog"}),
                       (other, {"kind": "DocumentObject"})):
        fqn = "EventSubscription." + name
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "create " + fqn)
        wait_for_project_ready()
        assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": [
            {"name": "source", "value": {"types": [item]}},
            {"name": "event", "value": "BeforeWrite"},
            {"name": "handler", "value": "CommonModule.Calc.Add"}]}), "set the source and handler of " + fqn)
    wait_for_project_ready()

    for fqn in ("Catalog.Catalog", "Справочник.Catalog"):
        r = call("find_references", {"projectName": PROJECT, "objectFqn": fqn})
        assert_ok(r, "find_references on " + fqn + " with subscriptions")
        assert_contains(r.text, "**Total references found:** 10", "the 9 references plus the source that names it")
        assert_contains(r.text, SUBSCRIPTIONS_SECTION, "the covering subscription gets its own section")
        references, section = r.text.split(SUBSCRIPTIONS_SECTION)
        direct = [row for row in _rows(references) if row.startswith("- EventSubscription." + named + " - ")]
        assert len(direct) == 1, direct
        assert direct[0].endswith(" - Type: types; event BeforeWrite; handler CommonModule.Calc.Add"), direct
        assert_not_contains(references, kind_wide, "the kind-wide source is not a reference")
        rows = _rows(section)
        assert len(rows) == 1, "only the kind-wide subscription covers the catalog: %r" % rows
        assert rows[0].startswith("- EventSubscription." + kind_wide + " - source CatalogObject - event "), rows
        assert " - handler " in rows[0] and rows[0].endswith("Calc.Add"), rows

    r = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.OK"})
    assert_ok(r, "find_references on an object no source can cover")
    assert_not_contains(r.text, SUBSCRIPTIONS_SECTION, "no covering subscription, no section")


@e2e_test(tool="find_references", kind="write-metadata")
def test_subscription_and_role_rows_say_what_they_bind():
    """A subscription bound to Calc names its handler method, event and source on its row; a role row names the
    rights the role sets on the catalog. Both are read with scope=metadata, the cheap route for such questions."""
    subscription, role = "E2EFindRefsHandlerRow", "E2EFindRefsRightsRow"
    fqn = "EventSubscription." + subscription
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": fqn}), "create " + fqn)
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn, "properties": [
        {"name": "source", "value": {"types": [{"kind": "CatalogObject"}]}},
        {"name": "handler", "value": "CommonModule.Calc.Add"}]}), "set the source and handler of " + fqn)
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "Role." + role}), "create Role." + role)
    wait_for_project_ready()
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": "Role." + role, "rights": [
        {"object": "Catalog.Catalog", "right": "Read", "value": "set"}]}), "grant Read on Catalog.Catalog")
    wait_for_project_ready()

    calc = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc", "scope": "metadata"})
    assert_ok(calc, "find_references on CommonModule.Calc with a bound subscription")
    handler = [row for row in _rows(calc.text) if row.startswith("- " + fqn + " - Handler")]
    assert len(handler) == 1, "one row for the bound subscription: %r" % _rows(calc.text)
    assert handler[0].startswith("- " + fqn + " - Handler: Calc.Add; event "), handler
    assert handler[0].endswith("; source CatalogObject"), handler

    catalog = call("find_references", {"projectName": PROJECT, "objectFqn": "Catalog.Catalog", "scope": "metadata"})
    assert_ok(catalog, "find_references on Catalog.Catalog with a granting role")
    rights = [row for row in _rows(catalog.text) if "Role." + role in row]
    assert len(rights) == 1, "one row for the role: %r" % _rows(catalog.text)
    assert rights[0].endswith(" - rights: Read"), rights


def _references_until(project, fqn, needle, timeout=60):
    """find_references until `needle` is listed: a freshly written caller reaches the index asynchronously."""
    deadline = time.monotonic() + timeout
    while True:
        r = call("find_references", {"projectName": project, "objectFqn": fqn})
        assert_ok(r, "find_references %s on %s" % (fqn, project))
        if needle in r.text or time.monotonic() > deadline:
            return r
        time.sleep(2)


@e2e_test(tool="find_references", kind="write-metadata")
def test_adopted_object_from_the_extension_lists_base_callers_and_names_the_copy():
    """#1373: Calc is adopted by the extension. Asked from the extension, the BSL step runs from the base
    project, so a base caller is listed with its project; both answers name the adoption."""
    user = "E2ECalcUser1373"
    path = module_file("CommonModules/%s/Module.bsl" % user, "CommonModule." + user, "Module")
    assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + user}),
              "create the base caller module")
    assert_ok(call("write_module_source", {"projectName": PROJECT, **module_address(path), "mode": "create",
                                           "source": "Procedure Use() Export\n\tCalc.Add(1, 2);\nEndProcedure\n"}),
              "write the base caller")
    wait_for_named_projects_ready({PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT}, ctx="#1373 base caller")
    own_row = "CommonModule." + user + " Module [Line 2]"
    base_row = "CommonModule." + user + " Module (project " + PROJECT + ") [Line 2]"
    ext = _references_until(TESTS_PROJECT, "CommonModule.Calc", base_row)
    assert_contains(ext.text, "- " + base_row + "\n", "the base caller is listed, marked with its project")
    assert_contains(ext.text, "- CommonModule.tests_SampleTests Module [Line 68]\n",
                    "the extension's own caller carries no project")
    assert_contains(ext.text, "rows marked (project " + PROJECT + ") are callers in the base",
                    "the adoption note explains the project marker")
    assert_contains(ext.text, "**Adopted object:** CommonModule.Calc in " + TESTS_PROJECT
                    + " is an adopted copy of the object in base project " + PROJECT + ".",
                    "the extension answer names the adopted copy and the base")
    assert_contains(ext.text, "- Configuration - Common modules - commonModules",
                    "the extension's own metadata references are kept")

    base = _references_until(PROJECT, "CommonModule.Calc", "- " + own_row)
    assert_contains(base.text, "- " + own_row + "\n", "from the base the caller carries no project")
    assert_contains(base.text, "- CommonModule.tests_SampleTests Module (project " + TESTS_PROJECT + ") [Line 68]\n",
                    "from the base the extension caller carries its project")
    assert_not_contains(base.text, ".bsl", "BSL rows name module addresses, never file paths")
    assert_contains(base.text, "**Adopted copies:** CommonModule.Calc is adopted by " + TESTS_PROJECT + ";",
                    "the base answer names the adopting extension")
    assert_not_contains(base.text, "**Adopted object:**", "the base object is not an adopted copy")

    own = call("find_references", {"projectName": TESTS_PROJECT, "objectFqn": "CommonModule.tests_MathHelper"})
    assert_ok(own, "find_references on the extension's own module")
    assert_not_contains(own.text, "**Adopted", "an extension's own object is unchanged")


@e2e_test(tool="find_references", kind="write-metadata")
def test_a_caller_written_or_renamed_just_before_is_listed_at_once():
    """#1617: one call right after the write and one right after a rename, no polling: the new caller is listed,
    or the answer says that the scan is incomplete."""
    def rows(fqn, ctx):
        r = call("find_references", {"projectName": PROJECT, "objectFqn": fqn, "scope": "code"})
        assert_ok(r, ctx)
        listed = re.search(r"CommonModule\.E2EFindUser1617 Module \[([^\]]*)\]", r.text)
        return listed.group(1) if listed else "", "**Scan incomplete:**" in r.text

    user = module_file("CommonModules/E2EFindUser1617/Module.bsl", "CommonModule.E2EFindUser1617", "Module")
    for name in ("E2EЦель1617", "E2EFindUser1617"):
        assert_ok(call("create_metadata", {"projectName": PROJECT, "fqn": "CommonModule." + name}), "create " + name)
    target = module_file("CommonModules/E2EЦель1617/Module.bsl", "CommonModule.E2EЦель1617", "Module")
    assert_ok(call("write_module_source", {
        "projectName": PROJECT, **module_address(target), "mode": "create",
        "source": "Процедура Выполнить1() Экспорт\nКонецПроцедуры\n"}), "write the target")
    for count in range(1, 4):
        assert_ok(call("write_module_source", {
            "projectName": PROJECT, **module_address(user), "mode": "create" if count == 1 else "append",
            "source": "Procedure Use%d() Export\n\tE2EЦель1617.Выполнить1();\nEndProcedure\n" % count,
            "awaitMarkers": False}), "write caller %d" % count)
        lines, incomplete = rows("ОбщийМодуль.E2EЦель1617" if count % 2 else "CommonModule.E2EЦель1617",
                                 "search right after write %d" % count)
        assert incomplete or lines.count("Line") == count, \
            "write %d: rows [%s] and no Scan incomplete note" % (count, lines)

    assert_ok(rename_call({"projectName": PROJECT, "objectFqn": "CommonModule.E2EЦель1617",
                           "newName": "E2ETarget1617", "confirm": True, "awaitMarkers": False}), "rename the target")
    lines, incomplete = rows("CommonModule.E2ETarget1617", "search right after the rename")
    assert incomplete or lines.count("Line") == 3, "rename: rows [%s] and no Scan incomplete note" % lines


# ──────────────────────────────────────────────────────────────────────────────
# THE SEARCH AS A BACKGROUND JOB (#1651)
# ──────────────────────────────────────────────────────────────────────────────

_RUNNING_RE = re.compile(r"\*\*Search still running:\*\* it continues in background job `([0-9a-f-]{36})`")


@e2e_test(tool="find_references", kind="read")
def test_wait_zero_answers_a_job_that_delivers_the_inline_answer():
    """waitSeconds=0 answers what is found so far and a jobId; get_job_status then delivers the same text an
    inline call answers. The loop absorbs a search that wins the race, so the running answer is really seen."""
    args = {"projectName": PROJECT, "objectFqn": "CommonModule.Calc"}
    running = None
    for _ in range(20):
        r = call("find_references", dict(args, waitSeconds=0))
        assert_ok(r, "waitSeconds=0")
        found = _RUNNING_RE.search(r.text)
        if found:
            running = r.text
            break
    assert running is not None, "no running answer in 20 zero-wait calls; the job was never observed"
    assert_contains(running, "**References found so far:** ", "the running answer counts what it has")
    assert_not_contains(running, "**Total references found:**", "a running search claims no total")
    assert_contains(running, "Poll `get_job_status` with `jobId=\"%s\"`" % found.group(1), "how to get the answer")
    status = call("get_job_status", {"jobId": found.group(1), "waitSeconds": 40})
    assert_ok(status, "poll the reference search")
    assert_contains(status.text, "# Background job: done", "the small fixture is searched within the wait")
    inline = call("find_references", args)
    assert_ok(inline, "inline call")
    assert_contains(inline.text, "**Total references found:** 3", "the inline answer is complete")
    assert status.text.split("\n## Result\n\n", 1)[1] == inline.text, \
        "the job answers other text than the call:\n%s\n---\n%s" % (status.text, inline.text)
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="find_references", kind="read")
def test_wait_seconds_outside_the_range_is_refused():
    for bad in (46, -1):
        r = call("find_references", {"projectName": PROJECT, "objectFqn": "CommonModule.Calc", "waitSeconds": bad})
        e = assert_error(r, "waitSeconds=%s" % bad)
        assert_error_quality(e, names=["waitSeconds", str(bad)], suggests=["0 to 45"])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="find_references", kind="write-metadata")
def test_an_extension_without_its_base_leaves_no_search_incomplete():
    """#1468: an extension whose base project is gone stays ready in EDT and names no base. It is no gap of a
    search in another project, and a search for its own object covers the extension alone."""
    base, short = "E2E1468Base", "E2E1468Ext"
    orphan = base + "." + short

    def remove(name):
        call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})

    remove(orphan)
    remove(base)
    try:
        assert_ok(call("create_project", {"projectKind": "configuration", "name": base}), "create the base")
        assert_ok(call("create_project", {"projectKind": "extension", "name": short, "baseProjectName": base,
                                          "prefix": "e_"}), "create the extension")
        wait_for_named_projects_ready({base, orphan}, ctx="the scratch pair")
        assert_ok(call("create_metadata", {"projectName": orphan, "fqn": "CommonModule.e_Own1468"}),
                  "the extension's own module")
        assert_ok(call("delete_project", {"projectName": base, "deleteContent": True, "confirm": True}),
                  "delete the base and leave the extension")
        states = wait_for_named_projects_ready({orphan, PROJECT, TESTS_PROJECT}, ctx="the orphan extension")
        assert states.get(orphan) == "ready" and base not in states, states
        caller = "- CommonModule.tests_SampleTests Module%s [Line %d]"
        for project, fqn, callers in (
                (orphan, "CommonModule.e_Own1468", []),
                (PROJECT, "CommonModule.Calc", [caller % (" (project " + TESTS_PROJECT + ")", 68)]),
                (TESTS_PROJECT, "CommonModule.tests_MathHelper", [caller % ("", 62)]),
                (TESTS_PROJECT, "ОбщийМодуль.Calc", [caller % ("", 68)])):
            where = "%s in %s" % (fqn, project)
            name = fqn.split(".")[1]
            rows = ["- Configuration - Common modules - commonModules",
                    "- CommonModule.%s - Context def.%s.Source - source" % (name, name)] + callers
            r = call("find_references", {"projectName": project, "objectFqn": fqn})
            assert_ok(r, where)
            assert_not_contains(r.text, "**Scan incomplete:**", where)
            assert_contains(r.text, "**Total references found:** %d\n" % len(rows), where)
            assert sorted(_rows(r.text)) == sorted(rows), "%s: %s" % (where, r.text)
    finally:
        remove(orphan)
        remove(base)
        settle_or_fail("the scratch projects of #1468 are removed")
    assert_no_diff("the scratch projects must not touch the fixture")
