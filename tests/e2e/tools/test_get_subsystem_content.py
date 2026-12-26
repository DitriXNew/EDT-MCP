"""
e2e tests for get_subsystem_content (kind: read).

The tool returns MARKDOWN (getResponseType() == MARKDOWN), so the payload is in
r.text (NOT r.structured). It resolves a subsystem by FQN and renders its
properties, content objects and child subsystems.

Fixture truth (TestConfiguration/src/Subsystems/Subsystem/Subsystem.mdo):
  - one subsystem, name "Subsystem", synonym(en) "Subsystem"
  - includeInCommandInterface=true, includeHelpInContents=true
  - NO content objects, NO child subsystems
FQN to address it: "Subsystem.Subsystem".

Real error paths in GetSubsystemContentTool.execute / getSubsystemContentInternal:
  - missing projectName     -> "projectName is required"
  - missing subsystemFqn    -> "subsystemFqn is required (e.g. 'Subsystem.Sales')"
  - project not found        -> "Project not found: <name>"
  - subsystem not resolvable -> "Subsystem not found: <fqn>. A top-level subsystem
    is addressed as 'Subsystem.<Name>' and a nested one by its whole chain from a
    top-level subsystem, with a type token before every name
    ('Subsystem.<Parent>.Subsystem.<Child>', any depth; the tokens may be English or
    Russian) - list_subsystems lists the existing ones in exactly that form."
    (covers both a non-existent subsystem AND a malformed FQN — wrong type token /
    missing name, because SubsystemUtils.resolveByFqn returns null for all of them).
    It is the text modify_metadata gives for the same address (#708): one shared
    "subsystem not found", SubsystemUtils.notFoundMessage.
"""

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_no_diff,
    e2e_test,
    PROJECT,
)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_subsystem_content", kind="read")
def test_renders_fixture_subsystem_and_does_not_mutate():
    """Happy path: address the real fixture subsystem by FQN and assert the
    rendered markdown carries its real, fixture-specific content."""
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
        "subsystemFqn": "Subsystem.Subsystem",
    })
    assert_ok(r, "get_subsystem_content on Subsystem.Subsystem")

    # MARKDOWN tool -> data is in r.text.
    # Header line is "# Subsystem: <Name> (<synonym>)" -> name from the .mdo.
    assert_contains(r.text, "# Subsystem: Subsystem",
                    "markdown header must carry the real subsystem name")
    # Properties table renders the FQN we passed and the synonym from the .mdo.
    assert_contains(r.text, "Subsystem.Subsystem",
                    "properties table must echo the requested FQN")
    # Every row but FQN is labelled by its model feature name, the name modify_metadata takes.
    assert_contains(r.text,
                    "| Property | Value |\n|----------|-------|\n"
                    "| FQN | Subsystem.Subsystem |\n"
                    "| name | Subsystem |\n"
                    "| synonym | Subsystem |\n"
                    "| includeInCommandInterface | Yes |\n"
                    "| includeHelpInContents | Yes |\n"
                    "| useOneCommand | No |\n\n",
                    "the properties table must carry the .mdo values under feature names")
    for old in ("Include In Command Interface", "Include Help In Contents", "Use One Command",
                "| Name | Subsystem |", "| Synonym | Subsystem |"):
        assert_not_contains(r.text, old, "a humanised label must not come back")
    # The fixture subsystem has no content -> the tool emits this explicit marker.
    assert_contains(r.text, "No objects in this subsystem",
                    "empty-content fixture must render the no-objects marker")

    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_subsystem_content", kind="read")
def test_recursive_flag_renders_recursive_content_heading():
    """recursive=true is a real branch: the Content heading switches to
    '## Content (recursive)'. Assert the branch is honoured (not ignored)."""
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
        "subsystemFqn": "Subsystem.Subsystem",
        "recursive": True,
    })
    assert_ok(r, "get_subsystem_content recursive=true")
    # Only the recursive branch appends " (recursive)" to the Content heading;
    # a tool that drops the flag would render the plain "## Content" heading instead.
    assert_not_contains(r.text, "pass a smaller 'limit'")
    assert_contains(r.text, "## Content (recursive)",
                    "recursive=true must switch the Content heading")
    assert_no_diff("a read tool must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_subsystem_content", kind="read")
def test_missing_project_name_errors_clearly():
    """Missing required projectName."""
    r = call("get_subsystem_content", {
        "subsystemFqn": "Subsystem.Subsystem",
    })
    e = assert_error(r, "missing projectName")
    # Message names the missing parameter.
    # AUDIT: "projectName is required" names the param but offers no next step
    # (no sibling tool such as list_projects to discover a valid project) ->
    # suggests=[] intentionally. Fix-card: make the required-arg guard actionable.
    assert_error_quality(e, names=["projectName"], suggests=[])
    assert_no_diff()


@e2e_test(tool="get_subsystem_content", kind="read")
def test_missing_subsystem_fqn_errors_clearly():
    """Missing required subsystemFqn."""
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
    })
    e = assert_error(r, "missing subsystemFqn")
    # This guard appends a usage hint with a concrete example FQN form, so it IS
    # actionable: it names the param and shows the expected shape "Subsystem.".
    assert_error_quality(e, names=["subsystemFqn"], suggests=["Subsystem."])
    assert_no_diff()


@e2e_test(tool="get_subsystem_content", kind="read")
def test_nonexistent_project_errors_clearly():
    """Valid-shaped args but the project does not exist."""
    bad = "NoSuchProject_e2e"
    r = call("get_subsystem_content", {
        "projectName": bad,
        "subsystemFqn": "Subsystem.Subsystem",
    })
    e = assert_error(r, "non-existent project")
    # Message names the bad project value AND is actionable: ProjectContext.notFoundMessage
    # appends "Use list_projects to see available projects."
    assert_error_quality(e, names=[bad], suggests=["list_projects"])
    assert_no_diff()


@e2e_test(tool="get_subsystem_content", kind="read")
def test_nonexistent_subsystem_errors_clearly():
    """Well-formed FQN, correct type token, but no such subsystem exists."""
    bad = "Subsystem.NoSuchSubsystem_e2e"
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
        "subsystemFqn": bad,
    })
    e = assert_error(r, "non-existent subsystem")
    # Message must name the bad FQN and point at the discovery tool.
    assert_error_quality(e, names=[bad], suggests=["list_subsystems"])
    assert_no_diff()


@e2e_test(tool="get_subsystem_content", kind="read")
def test_a_missing_nested_chain_teaches_how_subsystems_are_addressed():
    """A nested chain under the fixture subsystem that names no subsystem is refused BY NAME with
    the "subsystem not found" modify_metadata gives for the same address (#708): the chain form at
    any depth and list_subsystems, which lists the existing ones in that form. The old text claimed
    the type token MUST be 'Subsystem' - false, the Russian token resolves too - and named no chain."""
    bad = "Subsystem.Subsystem.Subsystem.E2ENoSuchNestedSub"
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
        "subsystemFqn": bad,
    })
    e = assert_error(r, "a nested chain that names no subsystem")
    assert_error_quality(e, names=[bad],
                         suggests=["Subsystem not found", "'Subsystem.<Parent>.Subsystem.<Child>'",
                                   "any depth", "list_subsystems lists the existing ones"],
                         ctx="the refusal names the address and teaches the chain")
    assert_not_contains(e, "type token must be",
                        "the refusal must not claim the type token has to be English")
    assert_no_diff("a read tool must not touch the project")


@e2e_test(tool="get_subsystem_content", kind="read")
def test_malformed_fqn_wrong_type_token_errors_clearly():
    """A non-subsystem type token (Catalog.Catalog is a real object, but the wrong
    KIND): parseSubsystemPath rejects the token -> resolveByFqn returns null ->
    'Subsystem not found'. Confirms the tool does not silently accept a catalog FQN."""
    bad = "Catalog.Catalog"
    r = call("get_subsystem_content", {
        "projectName": PROJECT,
        "subsystemFqn": bad,
    })
    e = assert_error(r, "wrong type token in FQN")
    # The bad FQN value must appear in the message, and the message must point at
    # the discovery tool so a wrong-type-token FQN has an actionable next step.
    assert_error_quality(e, names=[bad], suggests=["list_subsystems"])
    assert_no_diff()


@e2e_test(tool="get_subsystem_content", kind="write-metadata")
def test_adopted_subsystem_names_base():
    from harness import (TESTS_PROJECT, TESTS_PROJECT_REL, restore_extension_fixture,
                         E2ECallTimeout, wait_for_project_ready, read_fixture_file)
    try:
        assert_ok(call("adopt_metadata_object", {"projectName": PROJECT, "fqn": "Subsystem.Subsystem",
                                                 "extensionProjectName": TESTS_PROJECT}))
        wait_for_project_ready()
        assert_ok(call("modify_metadata", {"projectName": TESTS_PROJECT, "fqn": "Subsystem.Subsystem",
                  "properties": [{"name": "content", "value": ["Catalog.tests_ExtOnly"]}]}))
        disk = read_fixture_file(TESTS_PROJECT_REL, "src/Subsystems/Subsystem/Subsystem.mdo")
        assert_contains(disk, "<content>Catalog.tests_ExtOnly</content>")
        result = call("get_subsystem_content", {"projectName": TESTS_PROJECT, "subsystemFqn": "Subsystem.Subsystem",
                                                "language": "en"})
        assert_ok(result)
        assert_contains(result.text, "**Extension scope:** This extension's additions to the adopted subsystem only. "
                        "For adopted objects, also read the base project '" + PROJECT + "'.")
        assert_contains(result.text, "| FQN | Subsystem.Subsystem |")
        assert_contains(result.text, "## Content — 1 objects")
        assert_contains(result.text, "| Catalog | tests_ExtOnly | Extension-owned catalog | Catalog.tests_ExtOnly |")
        assert_not_contains(result.text, "*No objects in this subsystem.*")
    except E2ECallTimeout:
        raise
    except BaseException:
        restore_extension_fixture("subsystem scope")
        raise
    else:
        restore_extension_fixture("subsystem scope")


@e2e_test(tool="get_subsystem_content", kind="write-metadata")
def test_large_subsystem_cut_names_valid_arguments():
    from harness import read_disk
    fqn = "Subsystem.Subsystem"
    comment = "SizeProbe" + "x" * 100_000
    assert_ok(call("modify_metadata", {"projectName": PROJECT, "fqn": fqn,
                                       "properties": [{"name": "comment", "value": comment}]}))
    assert_contains(read_disk("src/Subsystems/Subsystem/Subsystem.mdo"), "<comment>" + comment + "</comment>")
    result = call("get_subsystem_content", {"projectName": PROJECT, "subsystemFqn": fqn, "recursive": True})
    assert_ok(result)
    assert_contains(result.text, "| comment | SizeProbe")
    assert_contains(result.text, "[OUTPUT TRUNCATED]")
    assert_contains(result.text, "use recursive:false and read each child by its own subsystemFqn.")
    assert_not_contains(result.text, "pass a smaller 'limit'")
    assert_not_contains(result.text, "modulePath")
    assert len(result.text) <= 100_000
