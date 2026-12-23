"""
Cross-tool EXTENSION-project smoke coverage.

The per-tool e2e files all target the BASE configuration `TestConfiguration`. A 1C
configuration EXTENSION (`TestConfiguration.tests`, V8ExtensionNature, namePrefix
`tests_`, which ADOPTS the base config) exercises a DIFFERENT EDT project type, and
a tool that silently assumes "the project is a base Configuration" breaks on it — as
`get_configuration_properties` did (it gated on `instanceof IConfigurationProject`,
which excludes an extension; fixed in commit 9a97d27). This file is the regression
guard for that whole bug class: it runs the common READ/resolution tools against the
extension project and asserts a real, discriminating result — so a future tool that
stops resolving an extension project fails here.

It is a deliberately cross-tool file (the one-file-per-tool rule's documented
exception, like test_live_roundtrip.py): the value is "do these tools work on an
EXTENSION at all", not per-tool depth (that lives in the per-tool files against the
base config). The existing extension fixture lives under tests/tests (outside the base PROJECT_REL).
One test also creates and cleans up a temporary extension; the tests never mutate
the git-tracked base project and each ends with assert_no_diff().

Extension fixture ground truth (tests/tests, English module names):
  CommonModules tests_SampleTests / tests_MathHelper / tests_FailureDemo;
  tests_MathHelper exports Function Subtract(Minuend, Subtrahend); it is called from
  tests_SampleTests.MathHelperSubtracts (an intra-extension cross-module reference).
"""

from uuid import uuid4

from harness import (
    module_address,
    module_file,
    rename_call,
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_not_contains, assert_no_diff, settle_or_fail,
    e2e_test, PROJECT, TESTS_PROJECT,
)


@e2e_test(tool="get_metadata_objects", kind="read")
def test_extension_own_common_modules_are_listed():
    """get_metadata_objects on the EXTENSION lists the extension's OWN common modules.

    Resolving an extension project's metadata is the exact step get_configuration_
    properties used to fail. A tool that rejected the extension project (or returned
    the base config's objects instead) would not show the tests_ modules here.
    """
    r = call("get_metadata_objects",
             {"projectName": TESTS_PROJECT, "metadataType": "commonModules"})
    assert_ok(r, "get_metadata_objects on the extension")
    assert_contains(r.text, "tests_SampleTests",
                    "the extension's own common module must be listed")
    assert_contains(r.text, "tests_MathHelper",
                    "the extension's helper common module must be listed")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_extension_module_structure_resolves():
    """get_module_structure resolves a method inside an EXTENSION module.

    Proves BSL-module resolution works for an extension project (path under the
    extension's src/), not just the base configuration.
    """
    r = call("get_module_structure",
             {"projectName": TESTS_PROJECT,
              "fqn": "CommonModule.tests_MathHelper"})
    assert_ok(r, "get_module_structure on an extension module")
    assert_contains(r.text, "Subtract",
                    "the extension module's exported function must be in the structure")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="find_references", kind="read")
def test_extension_intra_reference_is_found():
    """find_references on an extension's OWN object finds its intra-extension caller.

    tests_MathHelper is called from tests_SampleTests.MathHelperSubtracts — a
    cross-module reference WITHIN the extension. find_references must resolve the
    extension FQN and scan the extension's BSL for the call site. (A base-config
    object the extension only CALLS at run time but does not adopt — e.g.
    CommonModule.Calc — is correctly NOT in the extension's metadata; cross-config
    resolution of adopted/core objects is a separate, future capability.)
    """
    r = call("find_references",
             {"projectName": TESTS_PROJECT, "objectFqn": "CommonModule.tests_MathHelper"})
    assert_ok(r, "find_references on an extension-own object")
    assert_contains(r.text, "tests_SampleTests",
                    "the intra-extension caller module must be found")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_extension_module_source_reads():
    """read_module_source returns the source of an EXTENSION module (its frontmatter
    echoes the extension project name) — proving file reads work for an extension."""
    r = call("read_module_source",
             {"projectName": TESTS_PROJECT,
              "fqn": "CommonModule.tests_MathHelper"})
    assert_ok(r, "read_module_source on an extension module")
    assert_contains(r.text, "projectName: " + TESTS_PROJECT,
                    "frontmatter must echo the extension project name")
    assert_contains(r.text, "Функция Subtract",
                    "the extension module's source must be returned")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="get_metadata_objects", kind="read")
def test_nonexistent_extension_object_errors_clearly():
    """A metadata read for an FQN absent from the extension errors clearly, naming the
    value — NOT a silent empty success or a raw exception. (Mirrors the bug class: a
    tool must reject a bad extension input cleanly, not crash on the project type.)"""
    r = call("find_references",
             {"projectName": TESTS_PROJECT, "objectFqn": "CommonModule.tests_NoSuchModule"})
    err = assert_error(r, "non-existent extension object")
    assert_error_quality(err, names=["tests_NoSuchModule"], suggests=[],
                         ctx="missing extension object names the bad value")
    assert_no_diff("a rejected read must not touch the base project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Object ORIGIN (core vs extension-adopted vs extension-own)
#
# Listing an EXTENSION mixes objects ADOPTED from the base configuration (to
# override/intercept them) with the extension's OWN new objects. The Origin column
# (get_metadata_objects) / Origin field (get_metadata_details) is the ONLY signal
# that tells them apart; it is driven by MdObject.getObjectBelonging() read in the
# context of the project type (ExtensionOriginUtils). A base configuration keeps the
# original columns (no Origin) — its objects are all native, so the column would be
# pure noise; that base-side invariant is guarded in the per-tool files.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_objects", kind="read")
def test_extension_listing_marks_object_origin():
    """The extension listing gains an Origin column: an adopted base object reads
    `core (adopted)`, the extension's own object reads `extension`. A regression
    that stopped reading objectBelonging (or dropped the column) fails here."""
    r = call("get_metadata_objects", {"projectName": TESTS_PROJECT})
    assert_ok(r, "get_metadata_objects on the extension")
    assert_contains(r.text, "| Origin |", "extension listing must carry an Origin column")
    # Calc and Catalog are ADOPTED from the base config -> core (adopted).
    assert_contains(r.text, "core (adopted)",
                    "an adopted base object must be marked 'core (adopted)'")
    # tests_* are the extension's own -> extension. (The label only appears as an
    # Origin cell here, so its presence proves the own-object branch ran.)
    assert_contains(r.text, "| extension |",
                    "the extension's own object must be marked 'extension'")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_details_report_origin():
    """get_metadata_details footers each object with its Origin: an adopted base
    object is `core (adopted)`, the extension's own is `extension`."""
    r = call("get_metadata_details",
             {"projectName": TESTS_PROJECT,
              "objectFqns": ["CommonModule.Calc", "CommonModule.tests_MathHelper"]})
    assert_ok(r, "get_metadata_details on extension objects")
    assert_contains(r.text, "**Origin:** core (adopted)",
                    "the adopted CommonModule.Calc must be tagged core (adopted)")
    assert_contains(r.text, "**Origin:** extension",
                    "the extension's own tests_MathHelper must be tagged extension")
    assert_no_diff("a read tool must not touch the base project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# Method INTERCEPTION footer (both directions)
#
# The extension adopts CommonModule.Calc and annotates `tests_Test` with
# `&ChangeAndValidate("Test")`, intercepting the core method `Test`. The code tools
# surface this link from BOTH sides via the platform IModuleExtensionService:
#   - reading the CORE method/module names the intercepting extension;
#   - reading the EXTENSION method/module names the core method it intercepts.
# A regression that lost the service wiring drops the footer and fails these.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="read_method_source", kind="read")
def test_core_method_footer_names_intercepting_extension():
    """Reading the CORE method appends a footer naming the extension that intercepts
    it, the intercepting method, and the annotation kind."""
    r = call("read_method_source",
             {"projectName": PROJECT,
              "fqn": "CommonModule.Calc", "methodName": "Test"})
    assert_ok(r, "read_method_source on the intercepted core method")
    assert_contains(r.text, "Intercepted by extension",
                    "the core method footer must announce extension interception")
    assert_contains(r.text, TESTS_PROJECT,
                    "the footer must name the intercepting extension project")
    assert_contains(r.text, "tests_Test",
                    "the footer must name the intercepting extension method")
    assert_contains(r.text, "&ChangeAndValidate",
                    "the footer must name the interception annotation")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="read_method_source", kind="read")
def test_extension_method_footer_names_core_target():
    """Reading the EXTENSION method appends a footer naming the core method it
    intercepts and the annotation kind."""
    r = call("read_method_source",
             {"projectName": TESTS_PROJECT,
              "fqn": "CommonModule.Calc", "methodName": "tests_Test"})
    assert_ok(r, "read_method_source on the intercepting extension method")
    assert_contains(r.text, "intercepts core method",
                    "the extension method footer must announce what it intercepts")
    assert_contains(r.text, "&ChangeAndValidate",
                    "the footer must name the interception annotation")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="get_module_structure", kind="read")
def test_core_module_structure_lists_interception():
    """get_module_structure on the CORE module appends an 'Extension interception'
    section linking its methods to the extension interceptors."""
    r = call("get_module_structure",
             {"projectName": PROJECT, "fqn": "CommonModule.Calc"})
    assert_ok(r, "get_module_structure on the intercepted core module")
    assert_contains(r.text, "Extension interception",
                    "the core module structure must carry an interception section")
    assert_contains(r.text, "tests_Test",
                    "the interception section must name the extension interceptor")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="read_module_source", kind="read")
def test_extension_module_source_shows_interception():
    """read_module_source on the EXTENSION module appends an 'Extension interception'
    section. (The footer touches the BSL model, which read_module_source resolves on
    the UI thread like the sibling code tools; this guards that path.)"""
    r = call("read_module_source",
             {"projectName": TESTS_PROJECT, "fqn": "CommonModule.Calc"})
    assert_ok(r, "read_module_source on the intercepting extension module")
    assert_contains(r.text, "Extension interception",
                    "the extension module source must carry an interception section")
    assert_contains(r.text, "intercepts core method",
                    "the section must state what the extension method intercepts")
    assert_no_diff("a read tool must not touch the base project on disk")


@e2e_test(tool="get_module_structure", kind="action")
def test_base_module_footers_include_an_extension_created_after_first_read():
    """Issue #1012: the base module is unchanged and the workspace is not restarted.

    The old, wizard-made extension remains visible. An extension just created and
    adopted through MCP must appear in both module footers as it does in the
    individual method footer. The per-method read establishes actual eligibility.
    """
    path = module_file("CommonModules/Calc/Module.bsl", "CommonModule.Calc", "Module")
    base_args = {"projectName": PROJECT, **module_address(path)}
    method_args = dict(base_args, methodName="Test")
    tools = ("get_module_structure", "read_module_source")
    name = "InterceptionE2E_" + uuid4().hex[:10]
    extension = PROJECT + "." + name
    existing = "`" + TESTS_PROJECT + "`: `tests_Test` via `&ChangeAndValidate`"
    fresh = "`" + extension + "`: `e2e_AfterTest` via `&После`"

    for tool in tools:
        initial = call(tool, base_args)
        assert_ok(initial, tool + " with the existing extension")
        assert_contains(initial.text, existing, "existing interceptor in " + tool)
        assert_not_contains(initial.text, fresh, "new extension not yet created")

    created = call("create_project", {
        "projectKind": "extension", "name": name, "baseProjectName": PROJECT, "prefix": "e2e_",
    })
    assert_ok(created, "create the extension after the initial base reads")
    try:
        assert created.structured["project"] == extension, created.text
        settle_or_fail("the dynamically created interception extension")
        adopted = call("adopt_metadata_object", {
            "projectName": PROJECT, "extensionProjectName": extension, "fqn": "CommonModule.Calc",
        })
        assert_ok(adopted, "adopt the same base common module into the new extension")
        assert adopted.structured.get("action") == "adopted", adopted.text
        written = call("write_module_source", {
            "projectName": extension, **module_address(path), "mode": "create",
            "source": '&После("Test")\nПроцедура e2e_AfterTest()\nКонецПроцедуры\n',
        })
        assert_ok(written, "write the interceptor into the new extension")
        settle_or_fail("the new interception module after its source was written")

        method = call("read_method_source", method_args)
        assert_ok(method, "resolve the individual base method's interceptors")
        for link in (existing, fresh):
            assert_contains(method.text, link, "eligibility established by the method footer")
        for tool in tools:
            updated = call(tool, base_args)
            assert_ok(updated, tool + " with both extensions")
            for link in (existing, fresh):
                assert_contains(updated.text, "`Test` <- intercepted by extension " + link, tool + " base footer")
        assert_no_diff("the fixture's base module and metadata must stay unchanged")
    finally:
        removed = call("delete_project", {
            "projectName": extension, "deleteContent": True, "confirm": True,
        })
        assert_ok(removed, "remove only the dynamically created extension")


# ──────────────────────────────────────────────────────────────────────────────
# Adopted/overridden FORM (and attribute) marking in get_metadata_details
#
# An extension's adopted object lists, alongside the base members it adopts, which
# of them it OVERRIDES. get_metadata_details adds an Origin column to the Forms /
# Attributes tables when the object or any member is ADOPTED, marking an overridden
# member `core (adopted)` vs the extension's own `extension`. The `| Origin |` column
# header distinguishes this from the object-level `**Origin:**` line, which on an
# adopted copy also says that it lists only what the extension adopted or added.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_adopted_form_marked_overridden():
    """get_metadata_details(full) on the extension's adopted Catalog marks its overridden
    ItemForm with an Origin column reading `core (adopted)` — surfacing that the FORM is
    overridden by the extension (the owner's 'эта форма перехвачена' ask)."""
    r = call("get_metadata_details",
             {"projectName": TESTS_PROJECT, "objectFqns": ["Catalog.Catalog"], "full": True})
    assert_ok(r, "get_metadata_details on the adopted Catalog (full)")
    assert_contains(r.text, "ItemForm", "the adopted catalog's overridden form must be listed")
    # The TABLE Origin column (distinct from the object-level **Origin:** line) proves the
    # per-member marking ran; a base config (no adopted members) would not emit it.
    assert_contains(r.text, "| Origin |", "the Forms table must gain an Origin column for adopted members")
    assert_contains(r.text, "core (adopted)", "the overridden form must be marked core (adopted)")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_metadata_details", kind="read")
def test_extension_adopted_copy_footer_points_to_the_base():
    """get_metadata_details on the extension's adopted Catalog says, on its Origin line, that
    the copy lists only what the extension adopted or added, and names the base project
    where the rest is read: the extension holds ItemForm only, while the base Catalog also
    has an attribute and a template that this view does not show."""
    r = call("get_metadata_details",
             {"projectName": TESTS_PROJECT, "objectFqns": ["Catalog.Catalog"]})
    assert_ok(r, "get_metadata_details on the adopted Catalog")
    assert_contains(r.text,
                    "**Origin:** core (adopted) - an adopted copy: it lists only the members "
                    "this extension adopted or added; read the object in the base project "
                    f"'{PROJECT}' for the rest.",
                    "the adopted copy's Origin line must point to the base project")
    assert_contains(r.text, "ItemForm", "the adopted catalog's form must be listed")
    assert_contains(r.text, "| Name | Synonym | Form Type | Origin |",
                    "the Forms table of an adopted copy must carry the Origin column")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# rename_metadata_object CAN rename an ADOPTED object
#
# An adopted object's link to the base object is held by UUID in a separate field
# (extendedConfigurationObject; keepMappingToExtendedConfigurationObjectsByIDs is on),
# NOT by name — so renaming the extension's adopted copy keeps the adoption intact,
# exactly as the EDT UI rename does. The tool must therefore NOT refuse adopted objects.
# We assert the PREVIEW (confirm omitted) builds a refactoring rather than erroring;
# preview does not mutate the project on disk.
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="rename_metadata_object", kind="write")
def test_rename_adopted_object_preview_succeeds():
    """Previewing a rename of an ADOPTED object succeeds (builds a refactoring preview),
    proving the tool does NOT refuse adopted objects — their base link is by UUID, not by
    name, so the rename is valid. confirm is omitted, so nothing is mutated on disk."""
    r = rename_call(
             {"projectName": TESTS_PROJECT, "objectFqn": "CommonModule.Calc", "newName": "CalcRenamed"})
    assert_ok(r, "rename preview of an adopted object")
    assert_contains(r.text, "action: preview", "the response must be a refactoring preview")
    # It must NOT be the old adoption-refusal error.
    low = r.text.lower()
    if "adopted object must keep" in low or "breaks the adoption" in low:
        raise AssertionError("the tool must no longer refuse adopted objects; got: " + r.text)
    assert_no_diff("a rename preview must not touch the project on disk")
