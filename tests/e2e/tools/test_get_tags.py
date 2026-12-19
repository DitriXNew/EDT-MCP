"""
e2e tests for get_tags (kind: read).

Read tool: returns a MARKDOWN report of all user-defined tags in a project
(table of #, Name, Color, Description, Objects + a "Total tags" footer). Tags are
a TagService/TagStorage feature, NOT part of the 1C metadata model. ResponseType
is MARKDOWN, so the payload lives in r.text (NOT r.structured).

The TestConfiguration fixture defines NO tags (TagStorage is empty). For an
empty-state tool the HAPPY path is the valid EMPTY result: GetTagsTool.getTags
short-circuits to the literal banner "No tags defined in project: <name>" when
storage.getTags() is empty. That banner is a real, well-formed happy response and
we assert it exactly (and assert the table footer is ABSENT, so a broken tool that
emitted a spurious table would fail). A read tool must never touch disk, so every
test ends with assert_no_diff().

Negative matrix targets GetTagsTool.execute()'s REAL error paths. The tool has a
SINGLE parameter (projectName, required) — no XOR, no enum, no conditional-required
params — so the matrix is exactly:
  - missing required projectName -> JsonUtils.requireArgument -> "projectName is required"
  - non-existent project         -> ProjectStateChecker.buildingErrorOrNull guards only the
                                     transient BUILDING state, so a non-existent name falls
                                     through to the ProjectContext branch:
                                     "Project not found: <name>. Use list_projects to see
                                     available projects." (names the bad value AND points at
                                     the discovery tool).

Fixture inventory (TestConfiguration, English Names): Catalog.Catalog,
CommonModule.Error, CommonModule.OK, CommonForm.Form, Subsystem.Subsystem,
CommonAttribute.CommonAttribute, SessionParameter.SessionParameter — none of which
carry tags, confirming the empty-state happy path.
"""

import os

from harness import (
    call, assert_ok, assert_error, assert_error_quality,
    assert_contains, assert_not_contains, assert_no_diff, e2e_test, PROJECT, PROJECT_DIR,
)


# ──────────────────────────────────────────────────────────────────────────────
# Happy path (valid EMPTY result — the fixture defines no tags)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_tags", kind="read")
def test_empty_state_returns_no_tags_banner_and_does_not_mutate():
    # The fixture's TagStorage is empty -> the tool MUST return the empty-state
    # banner that names the project. This is a real happy case (a valid response
    # shape), not an error.
    r = call("get_tags", {"projectName": PROJECT})
    assert_ok(r, "get_tags on a tag-free project")
    # Exact banner from GetTagsTool.getTags() when storage.getTags().isEmpty().
    # Includes the project name -> proves the tool resolved the project and walked
    # storage (not a canned constant): a no-op/broken tool returning "" or the
    # wrong project would fail here.
    assert_contains(r.text, "No tags defined in project: " + PROJECT,
                    "empty TagStorage must yield the named no-tags banner")
    # Mutation guard: a broken tool that fabricated rows would emit the table
    # header / footer. With zero tags neither may appear.
    assert_not_contains(r.text, "Total tags:",
                        "an empty project must NOT render a tag-count footer")
    assert_not_contains(r.text, "| Color ",
                        "an empty project must NOT render the tags table header")
    assert_no_diff("a read tool must not touch the project on disk")


@e2e_test(tool="get_tags", kind="read")
def test_unparseable_tag_file_is_reported_and_left_alone():
    """#1375: a merge conflict in the tag file, written outside EDT (a command-line git pull), is
    reported instead of answering a plain "no tags"; the tool leaves the file as it is, and once the
    file is gone the answer is the ordinary empty banner again."""
    path = os.path.join(PROJECT_DIR, ".settings", "metadata-tags.yaml")
    conflicted = ("assignments:\n<<<<<<< HEAD\n  Catalog.Catalog:\n  - Review\n=======\n"
                  "  Catalog.Catalog:\n  - Done\n>>>>>>> branch\ntags:\n- name: Review\n")
    try:
        with open(path, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(conflicted)
        r = call("get_tags", {"projectName": PROJECT})
        assert_ok(r, "get_tags over a conflicted tag file")
        assert_contains(r.text, "could not be parsed", "the answer says the tag file is broken")
        assert_contains(r.text, "tag edits are refused", "the answer says edits are refused")
        assert_not_contains(r.text, "Total tags:", "no table is rendered from a file that did not parse")
        with open(path, encoding="utf-8", newline="") as handle:
            assert handle.read() == conflicted, "a read tool must leave the conflicted file byte-identical"
        by_tags = call("get_objects_by_tags", {"projectName": PROJECT, "tags": ["Review"]})
        assert_ok(by_tags, "get_objects_by_tags over a conflicted tag file")
        assert_contains(by_tags.text, "could not be parsed", "get_objects_by_tags reports the broken file too")
    finally:
        if os.path.exists(path):
            os.remove(path)
    r = call("get_tags", {"projectName": PROJECT})
    assert_ok(r, "get_tags after the file is removed")
    assert_contains(r.text, "No tags defined in project: " + PROJECT, "the empty banner is back")
    assert_not_contains(r.text, "could not be parsed", "the warning goes with the file")
    assert_no_diff("the test removes the file it wrote")


# ──────────────────────────────────────────────────────────────────────────────
# Negative matrix (mandatory)
# ──────────────────────────────────────────────────────────────────────────────

@e2e_test(tool="get_tags", kind="read")
def test_missing_projectname_errors_clearly():
    # projectName omitted: checkReadyOrError(null) short-circuits to null, then
    # JsonUtils.requireArgument(params, "projectName") -> ToolResult.error(
    # "projectName is required").toJson(). The error names the missing param.
    r = call("get_tags", {})
    err = assert_error(r, "missing required projectName")
    # AUDIT: the message names the missing parameter but gives NO next step — it
    # does not point at list_projects (the sibling that enumerates valid project
    # names). suggests=[] is deliberate; this is a fix-card to add a next-step hint.
    assert_error_quality(err, names=["projectName"], suggests=[],
                         ctx="missing projectName names the param")
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_tags", kind="read")
def test_nonexistent_project_errors():
    # A non-empty but non-existent project name. execute() now guards only the
    # transient BUILDING state (ProjectStateChecker.buildingErrorOrNull), so a name
    # whose IProject does not exist falls through to the ProjectContext branch and
    # the message NAMES the bad value: "Project not found: <name>".
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("get_tags", {"projectName": bad})
    err = assert_error(r, "non-existent project")
    # The error both names the offending value AND points at the discovery tool: the
    # shared ProjectContext.notFoundMessage emits "Project not found: <name>. Use
    # list_projects to see available projects." so the caller gets a concrete next step.
    assert_error_quality(err, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project: names the bad value and suggests list_projects")
    assert_no_diff("an invalid call must not touch the project on disk")
