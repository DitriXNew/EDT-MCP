"""
e2e tests for import_project_from_file (kind: action).

THE TOOL (ImportProjectFromFileTool, getResponseType() == MARKDOWN):
Creates a NEW EDT project from a 1C binary file - .cf (configuration), .cfe (extension,
baseProjectName required), .epf / .erf (external data processor / report, baseProjectName
optional). EDT cannot read these files, so the tool converts the file to XML with the thick
client of an installed 1C:Enterprise platform, imports the XML through EDT's CLI import API
and starts the project. The work runs as a background job: a call that does not finish
within waitSeconds answers "**Pending:**" with a jobId for get_job_status.

THE FIXTURE FILES (tests/ImportFiles) were produced by the 1C platform from the committed
fixture projects: TestConfiguration.cf from TestConfiguration, tests.cfe from the extension
fixture, ExtProc.epf / ExtReport.erf from the ExternalObjects fixture. The happy paths import
them as NEW projects and delete those again; the fixtures themselves are only read.

WHAT NEEDS A PLATFORM:
The conversion needs a registered 1C:Enterprise platform with the thick client, which headless
CI does not have. The happy paths and the damaged-file case therefore run only with
EDT_MCP_LIVE_INFOBASE=1 (the stand), and skip otherwise; without a platform the tool must
instead refuse at once, which test_without_a_platform_the_call_is_refused_at_once pins on CI.
On an EDT that HAS a platform that test is admitted to the conversion of a damaged probe file,
checks that nothing was created and skips, naming the reason (issue #935).

execute() validation, each a ToolResult.error BEFORE any job starts (CI-safe):
  1. filePath / projectName required
  2. waitSeconds outside 0..45
  3. filePath missing / a directory / an unsupported extension
  4. projectName illegal / taken / its workspace folder exists / an import of it running
  5. baseProjectName: refused for .cf, required for .cfe, must be an open CONFIGURATION project
  6. no installed platform fits (or none matches platformVersion)

Every test asserts assert_no_diff(): nothing here may touch the committed fixture.
"""

import os
import re
import tempfile
import time
import uuid

from harness import (
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_names_no_location,
    assert_no_diff,
    assert_no_diff_rel,
    default_project_dir,
    settle_or_fail,
    requires_live_infobase,
    e2e_test,
    failed_job,
    E2ESkip,
    LIVE_INFOBASE,
    PROJECT,
    TESTS_PROJECT,
    EXT_OBJECTS_REL,
    TESTS_PROJECT_REL,
    REPO_ROOT,
    allowed_roots,
    rooted,
)

TOOL = "import_project_from_file"

_FILES = os.path.join(REPO_ROOT, "tests", "ImportFiles")
_CF = os.path.join(_FILES, "TestConfiguration.cf")
_CFE = os.path.join(_FILES, "tests.cfe")
_EPF = os.path.join(_FILES, "ExtProc.epf")
_ERF = os.path.join(_FILES, "ExtReport.erf")

# Throwaway projects the happy paths create (never a committed fixture).
_CF_PROJECT = "ZZImportFileCf"
_CFE_PROJECT = "ZZImportFileCfe"
_EPF_PROJECT = "ZZImportFileEpf"
_ERF_PROJECT = "ZZImportFileErf"
_BROKEN_PROJECT = "ZZImportFileBroken"
_REFUSED_PROJECT = "ZZImportFileRefused"

# How long one import may take end to end on the stand, polling included.
_JOB_BUDGET_S = 900
# How long a started project may stay `building` in list_projects before it counts as broken.
_READY_BUDGET_S = 180


def _ensure_absent(project_name):
    """Best-effort clean so a leftover from a crashed run cannot trip the taken-name guard."""
    call("delete_project", {"projectName": project_name, "deleteContent": True, "confirm": True})


def _project_state(list_projects_markdown, project_name):
    """The `state` cell list_projects prints for one project, or None when it has no row."""
    for line in list_projects_markdown.splitlines():
        line = line.strip()
        if not line.startswith("|") or set(line) <= set("|- "):
            continue
        cells = [c.strip() for c in line.strip("|").split("|")]
        if len(cells) >= 2 and cells[0] == project_name:
            return cells[1].strip().lower()
    return None


def _import_to_completion(arguments):
    """Run one import and follow its job to the end.

    Returns (finished, text): finished is True for a successful import and the text is its
    Markdown answer; False with the error text otherwise.
    """
    return _import_to_completion_from(call(TOOL, arguments))


def _import_to_completion_from(r):
    """Follow the import whose first answer is `r` to the end; see _import_to_completion."""
    if r.is_error:
        return False, r.error_text()
    text = r.text or ""
    if not text.startswith("**Pending:**"):
        return True, text
    match = re.search(r'jobId="([0-9a-f-]+)"', text)
    assert match, "a pending answer must carry the jobId to poll:\n" + text
    job_id = match.group(1)
    deadline = time.time() + _JOB_BUDGET_S
    while time.time() < deadline:
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": 45})
        if failed_job(status):
            return False, status.error_text()
        assert_ok(status, "poll the import job")
        body = status.text or ""
        if body.startswith("# Background job: done"):
            return True, body
        if body.startswith("# Background job: cancelled"):
            return False, body
    raise AssertionError("the import job %s did not finish within %ss" % (job_id, _JOB_BUDGET_S))


def _assert_ready_in_list_projects(project_name):
    """Ground truth independent of the tool's own answer: EDT really started the project.

    Polled, not read once: the answer itself allows a short `building` after the start, and the
    suite settle skips a row list_projects marks as no EDT project - external objects are one."""
    settle_or_fail("the list_projects check of imported project " + project_name)
    deadline = time.time() + _READY_BUDGET_S
    while True:
        text = call("list_projects", {}).text or ""
        state = _project_state(text, project_name)
        if state == "ready" or time.time() >= deadline:
            break
        time.sleep(2)
    assert state == "ready", \
        "imported project %s must reach state 'ready' within %ss, got %r:\n%s" % (
            project_name, _READY_BUDGET_S, state, text)


def _assert_fixtures_untouched(ctx):
    assert_no_diff(ctx)
    assert_no_diff_rel(TESTS_PROJECT_REL, ctx)
    assert_no_diff_rel(EXT_OBJECTS_REL, ctx)


# ──────────────────────────────────────────────────────────────────────────────
# POSITIVE: real imports of each file kind (need a platform: the stand)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool=TOOL, kind="action")
def test_cf_file_becomes_a_started_configuration_project():
    """A .cf becomes a configuration project whose model holds the fixture's objects.

    Anti-cheat: the answer's kind and configuration name are read back from EDT, list_projects
    must report the project ready, and get_metadata_objects must find the fixture's catalog in
    the NEW project - an import that created an empty project fails the last check."""
    requires_live_infobase("the .cf conversion needs an installed 1C:Enterprise platform")
    _ensure_absent(_CF_PROJECT)
    try:
        finished, text = _import_to_completion({"filePath": rooted(_CF), "projectName": _CF_PROJECT})
        assert finished, "the .cf import must succeed:\n" + text
        assert_contains(text, "| Project | %s |" % _CF_PROJECT, "the answer names the new project")
        assert_contains(text, "| Project kind | configuration |", "EDT made a configuration project")
        assert_contains(text, "| Configuration name | TestConfiguration |",
                        "the configuration read back is the one in the file")
        assert_contains(text, "| Source kind | configuration (.cf) |", "the source kind is echoed")
        _assert_ready_in_list_projects(_CF_PROJECT)
        objects = call("get_metadata_objects",
                       {"projectName": _CF_PROJECT, "metadataType": "CommonModule"})
        assert_ok(objects, "read the imported configuration's common modules")
        assert_contains(objects.text, "CascadeUser",
                        "the imported model must hold the fixture's common modules")
    finally:
        _ensure_absent(_CF_PROJECT)
    _assert_fixtures_untouched("the .cf import creates a separate project")


@e2e_test(tool=TOOL, kind="action")
def test_cfe_file_becomes_an_extension_linked_to_its_base():
    """A .cfe becomes an extension project LINKED to the base - read back, not echoed - and
    keeps the extension's own name even though the tool loads it under a temporary one."""
    requires_live_infobase("the .cfe conversion needs an installed 1C:Enterprise platform")
    _ensure_absent(_CFE_PROJECT)
    try:
        finished, text = _import_to_completion(
            {"filePath": rooted(_CFE), "projectName": _CFE_PROJECT, "baseProjectName": PROJECT})
        assert finished, "the .cfe import must succeed:\n" + text
        assert_contains(text, "| Project kind | extension |", "EDT made an extension project")
        assert_contains(text, "| Base project | %s |" % PROJECT, "the extension is linked to its base")
        assert_contains(text, "| Configuration name | tests |",
                        "the extension keeps its own name, not the temporary load name")
        assert_not_contains(text, "McpImport", "the temporary extension name must not leak")
        _assert_ready_in_list_projects(_CFE_PROJECT)
    finally:
        _ensure_absent(_CFE_PROJECT)
    _assert_fixtures_untouched("the .cfe import creates a separate project")


@e2e_test(tool=TOOL, kind="action")
def test_epf_file_becomes_a_standalone_external_objects_project():
    """An .epf without a base becomes an external-objects project holding that processor."""
    requires_live_infobase("the .epf conversion needs an installed 1C:Enterprise platform")
    _ensure_absent(_EPF_PROJECT)
    try:
        finished, text = _import_to_completion({"filePath": rooted(_EPF), "projectName": _EPF_PROJECT})
        assert finished, "the .epf import must succeed:\n" + text
        assert_contains(text, "| Project kind | external objects |", "EDT made an external-objects project")
        assert_contains(text, "| External objects | ExternalDataProcessor.ExtProc |",
                        "the processor read back from the new project")
        assert_contains(text, "| Base project | none |", "no base was asked for, none is linked")
        assert_contains(text, "| Placement | workspace |", "the answer says where the folder lies")
        assert_names_no_location(text, default_project_dir(_EPF_PROJECT), "the answer names no project folder")
        _assert_ready_in_list_projects(_EPF_PROJECT)
    finally:
        _ensure_absent(_EPF_PROJECT)
    _assert_fixtures_untouched("the .epf import creates a separate project")


@e2e_test(tool=TOOL, kind="action")
def test_epf_import_into_an_external_location():
    requires_live_infobase("the .epf conversion needs an installed 1C:Enterprise platform")
    name = "ZZBinaryLocation" + uuid.uuid4().hex[:8]
    with tempfile.TemporaryDirectory(prefix="edt_binary_location_") as root:
        folder = os.path.join(root, name)
        os.mkdir(folder)
        try:
            finished, text = _import_to_completion({"filePath": rooted(_EPF), "projectName": name,
                                                    "location": rooted(folder)})
            assert finished, "the .epf import at an explicit location must succeed:\n" + text
            assert_contains(text, "| Placement | external |")
            assert_not_contains(text, "| Path |", "the answer has no project folder row")
            assert_contains(text, "deleteExternalContent=true")
            assert os.path.isfile(os.path.join(folder, ".project"))
            assert os.path.isfile(os.path.join(folder, "src", "ExternalDataProcessors", "ExtProc",
                                              "ExtProc.mdo"))
            _assert_ready_in_list_projects(name)
            projects = call("list_projects", {"format": "json"})
            assert_ok(projects, "look up the new project independently")
            row = next(row for row in projects.structured["projects"] if row["name"] == name)
            assert "path" not in row, row
            assert_names_no_location(projects.text, folder, "list_projects names no project folder")
            assert not os.path.exists(default_project_dir(name))
        finally:
            projects = call("list_projects", {"format": "json"})
            assert_ok(projects, "find the imported project for cleanup")
            default_folder = default_project_dir(name)
            for row in projects.structured["projects"]:
                if row["name"] == name:
                    assert_ok(call("delete_project", {"projectName": name, "confirm": True,
                                                      "deleteContent": os.path.isdir(default_folder)}),
                              "clean up the throwaway project")
    _assert_fixtures_untouched("external binary import must leave the fixtures unchanged")


@e2e_test(tool=TOOL, kind="action")
def test_binary_import_rejects_a_location_name_mismatch():
    suffix = uuid.uuid4().hex[:8]
    name, other = "ZZBinaryLocation" + suffix, "ZZBinaryFolder" + suffix
    with tempfile.TemporaryDirectory(prefix="edt_binary_mismatch_") as root:
        folder = os.path.join(root, other)
        try:
            result = call(TOOL, {"filePath": rooted(_EPF), "projectName": name, "location": rooted(folder)})
            if not result.is_error:
                _import_to_completion_from(result)
            error = assert_error(result, "binary import project name mismatch must fail before starting a job")
            # The folder is named by its Allowed root, never as an absolute path.
            assert_error_quality(error, names=[name, other, rooted(folder)],
                                 suggests=["Make projectName and the last folder equal"])
            assert_names_no_location(error, folder, "the refusal prints no absolute folder")
            assert not os.path.exists(folder)
            projects = call("list_projects", {"format": "json"})
            assert_ok(projects, "check that the mismatch left no project")
            assert all(row["name"] not in (name, other) for row in projects.structured["projects"])
        finally:
            projects = call("list_projects", {"format": "json"})
            assert_ok(projects, "find any throwaway projects for cleanup")
            for row in projects.structured["projects"]:
                if row["name"] in (name, other):
                    default_folder = default_project_dir(row["name"])
                    assert_ok(call("delete_project", {"projectName": row["name"], "confirm": True,
                                                      "deleteContent": os.path.isdir(default_folder)}),
                              "clean up a throwaway project")
    _assert_fixtures_untouched("a refused binary import must leave the fixtures unchanged")


@e2e_test(tool=TOOL, kind="action")
def test_erf_file_with_a_base_is_linked_to_it():
    """An .erf with a base becomes an external-objects project linked to that base."""
    requires_live_infobase("the .erf conversion needs an installed 1C:Enterprise platform")
    _ensure_absent(_ERF_PROJECT)
    try:
        finished, text = _import_to_completion(
            {"filePath": rooted(_ERF), "projectName": _ERF_PROJECT, "baseProjectName": PROJECT,
             "waitSeconds": 0})
        assert finished, "the .erf import must succeed:\n" + text
        assert_contains(text, "| External objects | ExternalReport.ExtReport |",
                        "the report read back from the new project")
        assert_contains(text, "| Base project | %s |" % PROJECT, "the report is linked to its base")
        _assert_ready_in_list_projects(_ERF_PROJECT)
    finally:
        _ensure_absent(_ERF_PROJECT)
    _assert_fixtures_untouched("the .erf import creates a separate project")


@e2e_test(tool=TOOL, kind="action")
def test_a_damaged_file_fails_the_conversion_and_creates_nothing():
    """A file the platform cannot read fails in the conversion, BEFORE anything is created.
    The ground truth is list_projects: no row for the project."""
    requires_live_infobase("the conversion needs an installed 1C:Enterprise platform")
    _ensure_absent(_BROKEN_PROJECT)
    fd, broken = tempfile.mkstemp(prefix="edt_import_e2e_", suffix=".epf")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(b"this is not a 1C external data processor")
        finished, text = _import_to_completion({"filePath": rooted(broken), "projectName": _BROKEN_PROJECT})
        assert not finished, "a damaged file must not import:\n" + text
        assert_contains(text, "No project was created", "the failure says nothing was left behind")
        lp = call("list_projects", {})
        assert _project_state(lp.text, _BROKEN_PROJECT) is None, \
            "a failed conversion must not leave a project:\n" + lp.text
    finally:
        os.remove(broken)
        _ensure_absent(_BROKEN_PROJECT)
    _assert_fixtures_untouched("a failed conversion touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_a_platform_version_that_matches_nothing_is_refused_naming_it():
    """platformVersion is resolved before any job starts; an unmatched one is refused at once and
    named, with or without a platform on the machine."""
    r = call(TOOL, {"filePath": rooted(_CF), "projectName": _REFUSED_PROJECT, "platformVersion": "0.0.1"})
    e = assert_error(r, "an unmatched platformVersion")
    assert_error_quality(e, names=["0.0.1"], suggests=["platformVersion"],
                         ctx="the refusal names the value and the parameter")
    lp = call("list_projects", {})
    assert _project_state(lp.text, _REFUSED_PROJECT) is None, "a refusal creates nothing"
    _assert_fixtures_untouched("a refused call touches nothing")


_NO_PLATFORM_REFUSAL = "No installed 1C:Enterprise platform"
# The conversion's own failure: only an installed platform that actually ran can produce it.
_PLATFORM_RAN = "The 1C:Enterprise platform failed while"


def platform_precondition(first_answer_is_error, first_answer_text):
    """Which side of the platform precondition the first answer to a platform-free probe shows.

    "refused" - EDT has no installed platform: the tool refused before any job (the CI case);
    "admitted" - EDT resolved an installed platform and the call reached the conversion (a job is
    running or done, or the platform itself failed on the file), so this EDT cannot show the
    refusal; "other" - an error that is neither, which the caller must fail on.
    The tool's own resolution decides it - the same one every real import goes through."""
    if not first_answer_is_error:
        return "admitted"
    text = first_answer_text or ""
    if _NO_PLATFORM_REFUSAL in text:
        return "refused"
    return "admitted" if _PLATFORM_RAN in text else "other"


@e2e_test(tool=TOOL, kind="action")
def test_without_a_platform_the_call_is_refused_at_once():
    """Headless CI has no 1C platform: the call must be refused before any job, naming the
    missing platform and the XML route instead of hanging or creating anything.

    The probe file is DAMAGED on purpose. Whether a platform is installed is the tool's own
    answer, not a guess: without one the call is refused at once; with one it is admitted and the
    damaged file then fails in the conversion, so a stand that has a platform creates nothing and
    reports a skip instead of importing a project under the refusal's name."""
    if LIVE_INFOBASE:
        raise E2ESkip("a platform IS registered on the live stand; the happy paths cover it")
    _ensure_absent(_REFUSED_PROJECT)
    fd, damaged = tempfile.mkstemp(prefix="edt_import_e2e_", suffix=".cf")
    side = None
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(b"this is not a 1C configuration file")
        r = call(TOOL, {"filePath": rooted(damaged), "projectName": _REFUSED_PROJECT})
        side = platform_precondition(r.is_error, r.error_text() if r.is_error else r.text)
        if side == "admitted":
            finished, text = _import_to_completion_from(r)
            assert not finished, "a damaged file must not import:\n" + text
            assert_contains(text, "No project was created", "the failure says nothing was left behind")
            lp = call("list_projects", {})
            assert _project_state(lp.text, _REFUSED_PROJECT) is None, \
                "the admitted damaged file must not leave a project:\n" + lp.text
            _assert_fixtures_untouched("an admitted damaged file touches nothing")
            raise E2ESkip("this EDT has an installed 1C:Enterprise platform (the call was admitted "
                          "to the conversion), so the no-platform refusal cannot be shown here; it "
                          "is pinned on CI, which has no platform")
        e = assert_error(r, "no installed platform")
        assert side == "refused", "expected the no-platform refusal, got:\n" + e
        assert_error_quality(e, names=["platform"], suggests=["import_configuration_from_xml"],
                             ctx="the refusal names what is missing and the route without it")
        assert_contains(e, "No project was created", "the refusal says nothing was created")
        lp = call("list_projects", {})
        assert _project_state(lp.text, _REFUSED_PROJECT) is None, "a refusal creates nothing"
    finally:
        os.remove(damaged)
        if side == "admitted":
            _ensure_absent(_REFUSED_PROJECT)
    _assert_fixtures_untouched("a refused call touches nothing")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (CI-safe: every refusal comes before the platform is asked)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool=TOOL, kind="action")
def test_missing_file_path_is_refused():
    r = call(TOOL, {"projectName": _REFUSED_PROJECT})
    e = assert_error(r, "no filePath")
    assert_error_quality(e, names=["filePath"], suggests=[".cf"],
                         ctx="the refusal names the parameter and what it takes")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_an_absolute_file_path_is_refused_naming_the_allowed_roots():
    r = call(TOOL, {"filePath": _CF, "projectName": _REFUSED_PROJECT})
    e = assert_error(r, "an absolute filePath")
    assert_error_quality(e, names=["filePath"] + [n for n, _ in allowed_roots()],
                         suggests=["must be '<root>/<relative path>'"],
                         ctx="the refusal states the shape and lists the root names")
    assert_not_contains(e, "jobId", "a refusal starts no job")
    lp = call("list_projects", {})
    assert _project_state(lp.text, _REFUSED_PROJECT) is None, "a refusal creates nothing"
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_missing_project_name_is_refused_without_sending_to_list_projects():
    """The name is of a NEW project, so pointing at list_projects would be the wrong advice."""
    r = call(TOOL, {"filePath": rooted(_CF)})
    e = assert_error(r, "no projectName")
    assert_error_quality(e, names=["projectName"], suggests=["NEW project"],
                         ctx="the refusal says the name is for a new project")
    assert_not_contains(e, "list_projects", "a new name is not discovered with list_projects")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_missing_file_is_refused_naming_it():
    missing = os.path.join(REPO_ROOT, "tests", "ImportFiles", "no_such_file_e2e_zzz.cf")
    r = call(TOOL, {"filePath": rooted(missing), "projectName": _REFUSED_PROJECT})
    e = assert_error(r, "a missing file")
    assert_error_quality(e, names=["no_such_file_e2e_zzz.cf"], suggests=[".cf"],
                         ctx="the refusal echoes the path")
    assert_contains(e, "does not exist", "the existence guard, not a later one")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_a_directory_is_refused_and_pointed_at_the_xml_tool():
    r = call(TOOL, {"filePath": rooted(_FILES), "projectName": _REFUSED_PROJECT})
    e = assert_error(r, "a directory instead of a file")
    assert_error_quality(e, names=["ImportFiles"], suggests=["import_configuration_from_xml"],
                         ctx="a directory of XML belongs to the XML tool")
    assert_contains(e, "is not a file", "the file-kind guard")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_an_unsupported_extension_is_refused_listing_the_supported_ones():
    r = call(TOOL, {"filePath": rooted(os.path.join(REPO_ROOT, "CLAUDE.md")), "projectName": _REFUSED_PROJECT})
    e = assert_error(r, "an .md file")
    assert_error_quality(e, names=["CLAUDE.md"], suggests=[".cf, .cfe, .epf, .erf"],
                         ctx="the refusal lists what is supported")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_an_existing_project_name_is_refused():
    r = call(TOOL, {"filePath": rooted(_CF), "projectName": PROJECT})
    e = assert_error(r, "the fixture's own name")
    assert_error_quality(e, names=[PROJECT], suggests=["new project name"],
                         ctx="the taken-name guard names the project and the fix")
    assert_contains(e, "already exists", "the taken-name guard, not a generic failure")
    assert_no_diff("a refused call must not touch the fixture it names")


@e2e_test(tool=TOOL, kind="action")
def test_an_illegal_project_name_is_refused():
    r = call(TOOL, {"filePath": rooted(_CF), "projectName": "bad/name"})
    e = assert_error(r, "a project name with a slash")
    assert_error_quality(e, names=["bad/name"], suggests=["another name"],
                         ctx="the refusal names the value")
    assert_contains(e, "not a legal project name", "the name guard")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_a_cfe_without_a_base_is_refused():
    r = call(TOOL, {"filePath": rooted(_CFE), "projectName": _REFUSED_PROJECT})
    e = assert_error(r, "a .cfe with no base")
    assert_error_quality(e, names=["baseProjectName"], suggests=["list_projects"],
                         ctx="an extension needs the project it extends")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_a_cf_with_a_base_is_refused():
    r = call(TOOL, {"filePath": rooted(_CF), "projectName": _REFUSED_PROJECT, "baseProjectName": PROJECT})
    e = assert_error(r, "a .cf with a base")
    assert_error_quality(e, names=["baseProjectName"], suggests=["Omit baseProjectName"],
                         ctx="a configuration depends on nothing")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_an_unknown_base_is_refused():
    r = call(TOOL, {"filePath": rooted(_EPF), "projectName": _REFUSED_PROJECT,
                    "baseProjectName": "NoSuchBaseProject_e2e_zzz"})
    e = assert_error(r, "an unknown base")
    assert_error_quality(e, names=["NoSuchBaseProject_e2e_zzz"], suggests=["list_projects"],
                         ctx="the not-found refusal names the value and the discovery tool")
    assert_no_diff("a refused call touches nothing")


@e2e_test(tool=TOOL, kind="action")
def test_an_extension_is_refused_as_a_base():
    """The base must be a CONFIGURATION project; the extension fixture is not one."""
    r = call(TOOL, {"filePath": rooted(_CFE), "projectName": _REFUSED_PROJECT,
                    "baseProjectName": TESTS_PROJECT})
    e = assert_error(r, "an extension as the base")
    assert_error_quality(e, names=[TESTS_PROJECT], suggests=["configuration project"],
                         ctx="the refusal names the project and what the base must be")
    _assert_fixtures_untouched("a refused call must not touch the extension it names")


@e2e_test(tool=TOOL, kind="action")
def test_wait_seconds_out_of_range_is_refused():
    r = call(TOOL, {"filePath": rooted(_CF), "projectName": _REFUSED_PROJECT, "waitSeconds": 46})
    e = assert_error(r, "waitSeconds above the maximum")
    assert_error_quality(e, names=["waitSeconds"], suggests=["0 to 45"],
                         ctx="the refusal names the range")
    assert_no_diff("a refused call touches nothing")
