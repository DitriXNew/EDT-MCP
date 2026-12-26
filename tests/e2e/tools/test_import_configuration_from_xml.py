"""
e2e tests for import_configuration_from_xml (kind: action).

THE TOOL (ImportConfigurationFromXmlTool, getResponseType() == MARKDOWN):
Wraps EDT's "Import -> Configuration from XML Files" CLI API
(com._1c.g5.v8.dt.cli.api.workspace.IImportConfigurationFilesApi, via reflection).
It reads a directory of XML source files and creates a NEW EDT project in the
workspace from them. The reverse of export_configuration_to_xml.

Required params (JsonSchemaBuilder): importPath, projectName. importPath and location are
'<root>/<relative path>' under an Allowed root (passed via rooted()); answers print them in
that root form, never as the folder.
Optional params: platformVersion, baseProjectName, projectNature (a dump-kind check),
xmlVersion (deprecated platformVersion alias). Blank strings are treated as omitted.

THE HAPPY PATH IS A REAL IMPORT (issue #647):
This file used to say a real import could not be tested here, because it needs a
valid XML dump and creates workspace state the git-fixture protocol cannot undo.
Neither half holds: export_configuration_to_xml MANUFACTURES the dump from
TestConfiguration into an OS temp directory, and delete_project removes the
imported project again — the same create-then-delete shape test_create_project.py
and test_delete_project.py already use. The fixture is only READ (the import
creates a SEPARATE project), and every test still asserts assert_no_diff().

The happy path exists because the REPORTED STATE is the thing under test. The CLI
import API leaves the new project behind a blocked start latch, so EDT never
starts it and list_projects reports it 'not_available' forever; the tool now
refreshes it, asks EDT to start it and waits, then states what it observed in
the front matter (state: ready / state: importing + projectReady). The latch is
NOT released on that path (releasing it would arm a second, competing start);
it is released only if the refresh or the start request itself fails, so EDT's
own watchdog can still start the project. A pre-fix server answers success with
NO state at all and the project never leaves 'not_available' — so this test
fails on it.

execute() validation order (each returns ToolResult.error -> isError, and each
happens BEFORE the CLI API is invoked, so every test below is non-destructive):
  1. requireArguments(importPath, projectName) -> "<name> is required"
       (checked in order: importPath first, then projectName)
  2. not '<root>/<relative path>'     -> "importPath '...' must be '<root>/<relative path>' ..."
  3. !Files.exists(importPath)        -> "importPath does not exist: <root form>"
  4. !Files.isDirectory(importPath)   -> "importPath is not a directory: <root form>"
  5. workspace project already exists -> "Project already exists in workspace:
       <name>. Import requires a new project name."
  6. an import of the SAME projectName is already running -> "An import into
       project `<name>` is already in progress (started N seconds ago)..." and
       the running job's id (the claim is taken together with the job)
  Everything after that runs in the background job, which re-checks that the
  project has not appeared, resolves the CLI API ("IImportConfigurationFilesApi
  is not available...") and only then calls importProject(...).

Every test asserts assert_no_diff() on TestConfiguration: a rejected/validating
call must never touch the committed fixture on disk.
"""

import os
import shutil
import tempfile
import uuid

from harness import (
    export_call, export_output_settled, import_xml_call,
    follow_pending, outcome_unknown, E2ECallTimeout, _JOB_ID_RE,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_names_no_location,
    assert_no_diff,
    default_project_dir,
    settle_or_fail,
    e2e_test,
    calls_aborted,
    PROJECT,
    PROJECT_DIR,
    EXT_OBJECTS_PROJECT,
    REPO_ROOT,
    allowed_roots,
    rooted,
)

# A real, existing DIRECTORY on disk (valid importPath shape) that is NOT a
# config XML dump. Using the repo root keeps the test self-contained and
# deterministic; it lets us reach the existing-project guard with a path that
# Files.exists()+isDirectory() both accept.
_EXISTING_DIR = REPO_ROOT
# A real, existing FILE (exists() true, isDirectory() false) to hit the
# "not a directory" branch. CLAUDE.md is committed at the repo root.
_EXISTING_FILE = os.path.join(REPO_ROOT, "CLAUDE.md")
# A path that does not exist at all.
_MISSING_PATH = os.path.join(REPO_ROOT, "no_such_import_dir_e2e_zzz")
# The throwaway project the round-trip imports into (never the committed fixture).
_ROUND_TRIP_PROJECT = "ZZImportRoundTrip"
_ZERO_WAIT_PROJECT = "ZZImportZeroWait"
_WAIT_PROJECT = "ZZImportBadWait"
_DUPLICATE_PROJECT = "ZZImportDuplicate"


def _ensure_absent(project_name):
    """Best-effort pre/post clean so a leftover project from a crashed run cannot make the
    round-trip trip over the tool's own "project already exists" guard. Ignores the result."""
    call("delete_project", {"projectName": project_name, "deleteContent": True, "confirm": True})


def _project_state(list_projects_markdown, project_name):
    """The `state` cell list_projects prints for one project, or None when it has no row.

    Parsed the same way harness._all_edt_projects_ready parses the table: a leading "|", the
    name in the first cell and the state in the second.
    """
    for line in list_projects_markdown.splitlines():
        line = line.strip()
        if not line.startswith("|") or set(line) <= set("|- "):
            continue
        cells = [c.strip() for c in line.strip("|").split("|")]
        if len(cells) >= 2 and cells[0] == project_name:
            return cells[1].strip().lower()
    return None


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_xml_import_into_an_external_location():
    name = "ZZXmlLocation" + uuid.uuid4().hex[:8]
    with tempfile.TemporaryDirectory(prefix="edt_xml_location_") as root:
        dump = os.path.join(root, "dump")
        folder = os.path.join(root, name)
        try:
            settle_or_fail("export the XML source for the location test")
            assert_ok(export_call({"projectName": PROJECT, "outputPath": rooted(dump)}),
                      "export the fixture to XML")
            assert os.path.isfile(os.path.join(dump, "Configuration.xml"))
            result = import_xml_call({"importPath": rooted(dump), "projectName": name,
                                                             "location": rooted(folder)})
            assert_ok(result, "import the fixture XML at an explicit location")
            assert_contains(result.text, "- Placement: external")
            assert_contains(result.text, "dumpKind: configuration", "the answer names the kind of the dump")
            assert_contains(result.text, "# Configuration imported from XML files", "the heading names the kind")
            assert_not_contains(result.text, "- Path: ", "the answer has no project folder line")
            assert_contains(result.text, "deleteExternalContent=true")
            assert os.path.isfile(os.path.join(folder, ".project"))
            assert os.path.isfile(os.path.join(folder, "src", "Configuration", "Configuration.mdo"))
            settle_or_fail("verify the project imported at its explicit location")
            projects = call("list_projects", {"format": "json"})
            assert_ok(projects, "verify the imported project independently")
            row = next(row for row in projects.structured["projects"] if row["name"] == name)
            assert "path" not in row and row["state"] == "ready", row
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
    assert_no_diff("external XML import must leave the fixture unchanged")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_xml_import_rejects_a_location_name_mismatch():
    suffix = uuid.uuid4().hex[:8]
    name, other = "ZZXmlLocation" + suffix, "ZZXmlFolder" + suffix
    with tempfile.TemporaryDirectory(prefix="edt_xml_mismatch_") as root:
        folder = os.path.join(root, other)
        try:
            error = assert_error(import_xml_call({"importPath": rooted(_EXISTING_DIR), "projectName": name,
                                       "location": rooted(folder)}), "XML import project name mismatch")
            # The location is named by its root, never by the absolute folder.
            assert_error_quality(error, names=[name, other, rooted(folder)],
                                 suggests=["Make projectName and the last folder equal"])
            assert_not_contains(error, folder, "the refusal must not print the absolute folder")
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
    assert_no_diff("a refused XML import must leave the fixture unchanged")


# ──────────────────────────────────────────────────────────────────────────────
# POSITIVE: the real import round-trip, then the existing-project guard
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="import_configuration_from_xml", kind="write-metadata")
def test_import_round_trip_leaves_a_project_edt_has_started():
    """Export the fixture to XML, import it as a NEW project, and require that EDT has
    actually STARTED the result.

    The assertion that matters is the reported state. A pre-fix server returns success with
    no `state`/`projectReady` in the front matter at all, and the imported project stays
    'not_available' in list_projects indefinitely (the CLI import API parks a blocked start
    latch on it and nothing releases it), so both halves below fail on it.

    Cleanup is unconditional: the throwaway project and the temp dump are removed in finally,
    so the test is repeatable and leaves no workspace residue.
    """
    _ensure_absent(_ROUND_TRIP_PROJECT)
    dump_dir = tempfile.mkdtemp(prefix="edt_import_e2e_")
    try:
        # This test is about the IMPORT. The previous test may leave EDT recomputing derived data
        # (a clean or a model reset), and an export started in that window is the #1058 race. The
        # export race itself is pinned by test_export_configuration_to_xml.py, so settle here
        # instead of letting an unrelated export failure masquerade as an import failure.
        settle_or_fail("the export of the fixture for the import round trip")
        ex = export_call({"projectName": PROJECT, "outputPath": rooted(dump_dir)})
        assert_ok(ex, "export the fixture configuration to XML")
        assert os.listdir(dump_dir), "export must produce the XML dump the import reads"

        im = import_xml_call({"importPath": rooted(dump_dir), "projectName": _ROUND_TRIP_PROJECT})
        assert_ok(im, "import the dumped XML into a new project")
        assert_contains(im.text, "project: " + _ROUND_TRIP_PROJECT,
                        "front matter must echo the created project")
        assert_contains(im.text, "placement: workspace", "the answer says where the folder lies")
        assert_contains(im.text, "dumpKind: configuration", "the answer names the kind of the dump")
        assert_contains(im.text, "# Configuration imported from XML files", "the heading names the kind")
        assert_contains(im.text, "importPath: " + rooted(dump_dir), "the source is named in root form")
        assert_not_contains(im.text, dump_dir, "the answer must not print the absolute source folder")
        assert_names_no_location(im.text, default_project_dir(_ROUND_TRIP_PROJECT),
                                 "the answer names no project folder")
        # The honest-state contract: the answer says which of the two states it observed.
        assert_contains(im.text, "projectReady:",
                        "the answer must state whether EDT started the project")
        assert ("state: ready" in im.text) or ("state: importing" in im.text), \
            "front matter must carry state: ready or state: importing, got:\n" + im.text
        if "state: ready" in im.text:
            assert_contains(im.text, "projectReady: true",
                            "a ready project must be reported as ready")
        else:
            assert_contains(im.text, "projectReady: false",
                            "a project still starting must not be reported as ready")
        # Settle on BOTH branches, not just the 'importing' one: the tool's `ready` means the
        # project CONTEXT is started (isStarted + a DtProject exists), while list_projects reports
        # `building` until EDT has finished the derived data. Going straight to the assertion below
        # on the ready branch would be a race, not a check. settle_or_fail, not the bare wait: a
        # wait that ran out would otherwise be dropped on the floor and the assertion below would
        # then fail on a `building` row with no diagnostics about WHY EDT never settled.
        settle_or_fail("the list_projects ground-truth check of the imported project")

        # GROUND TRUTH, independent of the import's own answer: list_projects must report the
        # imported project as an EDT project in state 'ready' - i.e. EDT really started it.
        lp = call("list_projects", {})
        assert_contains(lp.text, _ROUND_TRIP_PROJECT,
                        "the imported project must appear in list_projects")
        state = _project_state(lp.text, _ROUND_TRIP_PROJECT)
        assert state == "ready", \
            "the imported project must reach state 'ready', got %r:\n%s" % (state, lp.text)
    finally:
        _ensure_absent(_ROUND_TRIP_PROJECT)
        if export_output_settled(dump_dir):
            shutil.rmtree(dump_dir, ignore_errors=True)

    assert_no_diff("the round-trip only READS the fixture; the import creates a separate project")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_existing_project_name_is_refused_before_any_import():
    """Valid-shaped args (a real directory + a real project name), but the
    project name is TestConfiguration which ALREADY exists in the workspace.

    This is the deepest validation reachable without triggering a real import:
    the tool resolves the workspace, sees the project exists, and returns the
    "Project already exists" error -> the import API is NEVER invoked. It proves
    the tool refuses to clobber an existing project (a no-op/broken tool that
    skipped this guard would proceed to import and corrupt state).

    The on-disk fixture must be untouched (assert_no_diff): this rejected call
    creates nothing.
    """
    r = import_xml_call({
        "importPath": rooted(_EXISTING_DIR),
        "projectName": PROJECT,
    })
    e = assert_error(r, "import into an already-existing project name")
    # Message names the conflicting project value AND tells the caller what to do
    # ("requires a new project name") -> genuinely actionable.
    assert_error_quality(
        e,
        names=[PROJECT],
        suggests=["new project name"],
        ctx="existing-project guard names the project and the fix",
    )
    # Belt-and-braces on the exact contract wording (the guard, not a generic fail).
    assert_contains(e, "already exists",
                    "must be the existing-project guard, not a generic error")
    assert_no_diff("a rejected import must not touch the committed fixture")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_missing_both_required_params_errors_on_importpath_first():
    """No args at all. requireArguments checks importPath FIRST, so the error
    must name importPath (a broken guard that checked the wrong param, or none,
    would name projectName / fail generically)."""
    r = import_xml_call({})
    e = assert_error(r, "no required params supplied")
    # AUDIT: "importPath is required" names the param but offers no next step
    # (no pointer to export_configuration_to_xml as the source of a dump dir) ->
    # suggests=[] is intentional. Fix-card: make the required-arg guard actionable.
    assert_error_quality(e, names=["importPath"], suggests=[],
                         ctx="missing importPath named first (check order)")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_missing_projectname_errors_clearly():
    """importPath present, projectName omitted -> the SECOND required-arg guard
    fires and names projectName specifically (proves both required params are
    enforced, not just the first)."""
    r = import_xml_call({
        "importPath": rooted(_EXISTING_DIR),
    })
    e = assert_error(r, "missing projectName with importPath present")
    # AUDIT: "projectName is required" names the param but is not actionable
    # (no list_projects pointer) -> suggests=[] intentional. Fix-card.
    assert_error_quality(e, names=["projectName"], suggests=[],
                         ctx="missing projectName named (second required guard)")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_nonexistent_importpath_errors_and_names_path():
    """Both required params present, but importPath points at a path that does
    not exist -> Files.exists()==false branch. The error must echo the resolved
    (absolute) path so the caller can see exactly what was looked up."""
    r = import_xml_call({
        "importPath": rooted(_MISSING_PATH),
        "projectName": "ImportTargetProject_e2e_zzz",
    })
    e = assert_error(r, "non-existent importPath")
    # The answer names the path by its root: the leaf survives, the absolute folder must not.
    # AUDIT: "importPath does not exist: <abs>" names the bad path but does not
    # suggest a remedy (e.g. run export_configuration_to_xml first to produce a
    # dump) -> suggests=[]. Fix-card: make the path errors actionable.
    assert_error_quality(e, names=["no_such_import_dir_e2e_zzz"], suggests=[],
                         ctx="non-existent importPath echoes the path")
    assert_contains(e, "does not exist",
                    "must be the existence guard, not a generic error")
    assert_not_contains(e, _MISSING_PATH, "the error must not print the absolute path")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_unrooted_importpath_is_refused_naming_the_roots():
    """importPath is '<root>/<relative path>': an absolute path and a bare name that is no
    root are refused before any import, naming the root names and never a root's folder."""
    names = [n for n, _ in allowed_roots()]
    cases = ((_EXISTING_DIR, ["must be '<root>/<relative path>'"]),
             ("no_such_root_e2e/dump", ["no_such_root_e2e/dump", "does not start with a configured root name"]))
    for value, expected in cases:
        e = assert_error(import_xml_call({"importPath": value, "projectName": "ImportTargetProject_e2e_zzz"}),
                         "unrooted importPath %r" % value)
        assert_error_quality(e, names=["importPath"] + expected + names,
                             suggests=["'<root>/<relative path>'"], ctx="unrooted importPath")
        for _, folder in allowed_roots():
            assert_not_contains(e, folder, "the refusal must not print a root's folder")
    projects = call("list_projects", {})
    assert_ok(projects, "verify the refused imports created no project")
    assert _project_state(projects.text, "ImportTargetProject_e2e_zzz") is None, projects.text
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_importpath_is_a_file_not_directory_errors_clearly():
    """importPath exists but is a FILE, not a directory -> the isDirectory()
    branch (distinct from the existence branch above). Confirms the tool
    distinguishes "missing" from "present-but-wrong-kind" (a real, committed
    file is used so the existence check passes and we reach this branch)."""
    r = import_xml_call({
        "importPath": rooted(_EXISTING_FILE),
        "projectName": "ImportTargetProject_e2e_zzz",
    })
    e = assert_error(r, "importPath is a file, not a directory")
    # AUDIT: "importPath is not a directory: <abs>" names the path but is not
    # actionable (no "point importPath at the directory of XML files" hint) ->
    # suggests=[]. Fix-card.
    assert_error_quality(e, names=["CLAUDE.md"], suggests=[],
                         ctx="file-not-directory branch echoes the path")
    assert_contains(e, "not a directory",
                    "must be the directory-kind guard, distinct from existence")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_existence_check_precedes_directory_check():
    """Ordering guard: a non-existent path must surface the EXISTENCE error,
    never the directory-kind error. Files.exists() is checked before
    Files.isDirectory(), so a missing path can only ever produce "does not
    exist". This pins the validation order (a refactor that reordered the two
    checks would regress here)."""
    r = import_xml_call({
        "importPath": rooted(_MISSING_PATH),
        "projectName": "ImportTargetProject_e2e_zzz",
    })
    e = assert_error(r, "ordering: existence before directory-kind")
    assert_contains(e, "does not exist",
                    "missing path must hit the existence branch first")
    # And must NOT mislabel a missing path as "present but not a directory".
    assert_not_contains(e, "is not a directory",
                        "a missing path must not surface the directory-kind error")
    assert_no_diff("a rejected call must not touch the fixture")


# ──────────────────────────────────────────────────────────────────────────────
# ISSUE #669: CLI version/base slots and the nature assertion
# ──────────────────────────────────────────────────────────────────────────────
_VERSION_PROJECT = "ZZImportXmlVersion669"
_NATURE_PROJECT = "ZZImportXmlNature669"
_EXTENSION_NATURE = "com._1c.g5.v8.dt.core.V8ExtensionNature"


def _project_dir(project):
    """The imported project's folder: an import without projectPath uses the workspace default."""
    return default_project_dir(project)


def _assert_runtime_reaches_manifest(version_key):
    """The requested runtime reaches PROJECT.PMF; neither the nature nor a version becomes a base.

    Use the fixture's supported runtime. xmlVersion alone catches the original bug:
    that alias used to occupy the base-project slot even when auto-detection agrees.
    """
    with open(os.path.join(PROJECT_DIR, "DT-INF", "PROJECT.PMF"), encoding="utf-8-sig") as stream:
        runtimes = [line.partition(":")[2].strip() for line in stream
                    if line.startswith("Runtime-Version:")]
    assert len(runtimes) == 1 and runtimes[0], "fixture must declare one Runtime-Version"
    runtime = runtimes[0]
    _ensure_absent(_VERSION_PROJECT)
    dump_dir = tempfile.mkdtemp(prefix="edt_import_version_669_")
    try:
        ex = export_call({"projectName": PROJECT, "outputPath": rooted(dump_dir)})
        assert_ok(ex, "export the fixture for the CLI argument regression")
        assert os.path.isfile(os.path.join(dump_dir, "Configuration.xml")), \
            "export must produce the root XML file"

        im = import_xml_call({
            "importPath": rooted(dump_dir),
            "projectName": _VERSION_PROJECT,
            version_key: runtime,
        })
        assert_ok(im, "import with the fixture's runtime through " + version_key)
        manifest = os.path.join(_project_dir(_VERSION_PROJECT), "DT-INF", "PROJECT.PMF")
        # One disk read at the reported path; EDT creates this manifest synchronously.
        with open(manifest, encoding="utf-8-sig") as stream:
            lines = stream.read().splitlines()
        runtimes = [line.partition(":")[2].strip() for line in lines
                    if line.startswith("Runtime-Version:")]
        assert runtimes == [runtime], "%s must be the manifest runtime: %r" % (version_key, lines)
        assert not any(line.startswith("Base-Project:") for line in lines), \
            "a main configuration import must have no Base-Project line: %r" % lines

        settle_or_fail("the imported version-regression project")
        projects = call("list_projects", {})
        assert_ok(projects, "read back the imported project's state")
        assert _project_state(projects.text, _VERSION_PROJECT) == "ready", projects.text
    finally:
        # A timed-out import may still be reading its dump; leave it alone for the operator.
        if not calls_aborted():
            _ensure_absent(_VERSION_PROJECT)
            if export_output_settled(dump_dir):
                shutil.rmtree(dump_dir)
    assert_no_diff("the version regression imports a separate project and only reads the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_platform_version_reaches_project_manifest_without_a_base_project():
    """Pin the canonical runtime argument using platform support already installed on the stand."""
    _assert_runtime_reaches_manifest("platformVersion")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_deprecated_xml_version_reaches_manifest_without_a_base_project():
    """Red on master: the deprecated alias must never become a Base-Project manifest entry."""
    _assert_runtime_reaches_manifest("xmlVersion")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_project_nature_mismatch_is_refused_before_project_creation():
    """A main-configuration dump cannot be forced into an extension by projectNature."""
    _ensure_absent(_NATURE_PROJECT)
    dump_dir = tempfile.mkdtemp(prefix="edt_import_nature_669_")
    try:
        ex = export_call({"projectName": PROJECT, "outputPath": rooted(dump_dir)})
        assert_ok(ex, "export the fixture for the nature check")
        result = import_xml_call({
            "importPath": rooted(dump_dir),
            "projectName": _NATURE_PROJECT,
            "projectNature": _EXTENSION_NATURE,
        })
        error = assert_error(result, "reject a nature that disagrees with Configuration.xml")
        assert_error_quality(error, names=[_EXTENSION_NATURE], suggests=["Omit projectNature"],
                             ctx="the nature refusal names the value and the fix")
        assert_contains(error, "main configuration dump", "identify the actual dump kind")
        projects = call("list_projects", {})
        assert_ok(projects, "verify the refused import created no project")
        assert _project_state(projects.text, _NATURE_PROJECT) is None, projects.text
    finally:
        if not calls_aborted():
            _ensure_absent(_NATURE_PROJECT)
            if export_output_settled(dump_dir):
                shutil.rmtree(dump_dir)
    assert_no_diff("a refused nature check must not touch the fixture")


_EMPTY_DUMP_PROJECT = "ZZImportXmlEmpty1539"


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_a_folder_that_holds_no_dump_is_refused_before_project_creation():
    """An empty folder, or the parent of a dump, has neither Configuration.xml nor an external-object root:
    refused, and no external-objects project is created."""
    _ensure_absent(_EMPTY_DUMP_PROJECT)
    parent = tempfile.mkdtemp(prefix="edt_import_empty_1539_")
    try:
        empty = import_xml_call({"importPath": rooted(parent), "projectName": _EMPTY_DUMP_PROJECT})
        error = assert_error(empty, "refuse an empty folder")
        assert_contains(error, "importPath holds neither Configuration.xml nor an external-object XML file directly in it:",
                        "the same missing-root refusal applies at admission and before import")
        assert_not_contains(empty.text, "dumpKind: externalObjects", "empty folders cannot import as external objects")
        assert_not_contains(empty.text, "status: success", "empty folders cannot succeed")
        assert_error_quality(error, names=["neither Configuration.xml nor an external-object XML file directly in it"],
                             suggests=["Pass the folder that holds Configuration.xml"],
                             ctx="an empty folder is not imported as external objects")
        os.makedirs(os.path.join(parent, "Sales"))
        with open(os.path.join(parent, "Sales", "Configuration.xml"), "w", encoding="utf-8") as root:
            root.write("<MetaDataObject/>")
        nested = import_xml_call({"importPath": rooted(parent), "projectName": _EMPTY_DUMP_PROJECT})
        error = assert_error(nested, "refuse the parent of a dump")
        assert_contains(error, "Subdirectories with a Configuration.xml: Sales.", "name the dump one level down")
        projects = call("list_projects", {})
        assert_ok(projects, "verify the refused import created no project")
        assert _project_state(projects.text, _EMPTY_DUMP_PROJECT) is None, projects.text
    finally:
        if not calls_aborted():
            _ensure_absent(_EMPTY_DUMP_PROJECT)
        shutil.rmtree(parent, ignore_errors=True)
    assert_no_diff("a refused import must not touch the fixture")


_EXT_ROUND_TRIP_PROJECT = "ZZImportXmlExt1539"


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_an_external_objects_export_root_is_refused_and_its_folder_imports_as_external_objects():
    """EDT imports external objects from the .xml files directly in importPath. The root export_configuration_to_xml
    writes for an external-objects project keeps them one level down, so it is refused with the folder to pass, and
    that folder imports as an external-objects project."""
    _ensure_absent(_EXT_ROUND_TRIP_PROJECT)
    dump_dir = tempfile.mkdtemp(prefix="edt_import_ext_1539_")
    try:
        settle_or_fail("the export of the external-objects fixture for the import round trip")
        ex = export_call({"projectName": EXT_OBJECTS_PROJECT, "outputPath": rooted(dump_dir)})
        assert_ok(ex, "export the external-objects fixture to XML")
        assert os.path.isfile(os.path.join(dump_dir, "ExternalDataProcessors", "ExtProc.xml")), os.listdir(dump_dir)
        root = import_xml_call({"importPath": rooted(dump_dir), "projectName": _EXT_ROUND_TRIP_PROJECT})
        error = assert_error(root, "refuse the export root of an external-objects project")
        assert_error_quality(error, names=["neither Configuration.xml nor an external-object XML file directly in it"],
                             suggests=["pass importPath with /ExternalDataProcessors or /ExternalReports"],
                             ctx="the refusal names the folders one level down")
        im = import_xml_call({"importPath": rooted(os.path.join(dump_dir, "ExternalDataProcessors")),
                              "projectName": _EXT_ROUND_TRIP_PROJECT})
        assert_ok(im, "import the external data processors folder")
        assert_contains(im.text, "project: " + _EXT_ROUND_TRIP_PROJECT, "front matter echoes the created project")
        assert_contains(im.text, "dumpKind: externalObjects", "the answer names the kind of the dump")
        assert_contains(im.text, "# External objects imported from XML files", "the heading names the kind")
        settle_or_fail("the list_projects check of the imported external-objects project")
        lp = call("list_projects", {})
        assert_ok(lp, "list the projects after the import")
        rows = [line for line in lp.text.splitlines() if line.startswith("| " + _EXT_ROUND_TRIP_PROJECT + " |")]
        assert len(rows) == 1, lp.text
        assert "V8ExternalObjectsNature" in rows[0], "the folder imports as an external-objects project: " + rows[0]
    finally:
        if not calls_aborted():
            _ensure_absent(_EXT_ROUND_TRIP_PROJECT)
            if export_output_settled(dump_dir):
                shutil.rmtree(dump_dir, ignore_errors=True)
    assert_no_diff("the round trip only reads the external-objects fixture")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_unsupported_derived_runtime_is_refused_before_import():
    name = "ZZImportRuntime" + uuid.uuid4().hex[:8]
    with tempfile.TemporaryDirectory(prefix="edt_xml_format_") as folder:
        args = {"importPath": rooted(folder), "projectName": name}
        # Probe the registry before writing a dump. Even a supported runtime cannot import an empty folder.
        probe = assert_error(import_xml_call(dict(args, platformVersion="8.3.10")), "runtime probe")
        prefix = "platformVersion '8.3.10' is not supported by this EDT; supported: "
        if probe.startswith(prefix):
            supported, separator, _ = probe[len(prefix):].partition(". Omit platformVersion")
            assert separator and supported, probe
            version = "2.4"
            want = ("Runtime derived from importPath '8.3.10' is not supported by this EDT; supported: "
                    + supported + ". Install support for this runtime in EDT or pass a supported platformVersion.")
        else:
            assert_contains(probe, "neither Configuration.xml nor an external-object XML file", "supported runtime")
            version = "unknown-format"
            want = ("EDT has no runtime mapping for the XML format in importPath. "
                    "Use a supported export format or pass a supported platformVersion.")
        with open(os.path.join(folder, "Configuration.xml"), "w", encoding="utf-8") as root:
            root.write(f'<MetaDataObject xmlns="http://v8.1c.ru/8.3/MDClasses" version="{version}">'
                       '<Configuration/></MetaDataObject>')
        try:
            result = import_xml_call(args)
            err = assert_error(result, "unsupported derived runtime")
            assert err == want, err
            assert_not_contains(result.text, "monitor", "no platform installation failure")
            assert result.structured == {"success": False, "error": want}, result.structured
            assert result.structured["success"] is False
            projects = call("list_projects", {})
            assert_ok(projects, "check that the import created no project")
            assert _project_state(projects.text, name) is None, projects.text
        finally:
            if not calls_aborted():
                _ensure_absent(name)
    assert_no_diff("runtime refusal leaves the fixture untouched")


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_conflicting_platform_version_and_deprecated_alias_are_refused():
    result = import_xml_call({
        "importPath": rooted(_EXISTING_DIR),
        "projectName": _VERSION_PROJECT,
        "platformVersion": "8.3.27",
        "xmlVersion": "8.3.24",
    })
    error = assert_error(result, "conflicting version arguments")
    assert_error_quality(error, names=["8.3.27", "8.3.24"], suggests=["Pass platformVersion only"],
                         ctx="conflicting aliases identify both values and the canonical argument")
    assert_no_diff("a refused version conflict must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="write-metadata")
def test_import_configuration_from_xml_zero_wait_returns_a_job_that_ends_ready():
    """waitSeconds 0 must answer Pending with a jobId while the import really runs, then the job
    ends done and list_projects - independent of the job's own answer - reports the project ready."""
    from harness import PENDING_PREFIX
    dump_dir = tempfile.mkdtemp(prefix="edt_import_job_e2e_")
    try:
        settle_or_fail("the export of the fixture for the zero-wait import")
        assert_ok(export_call({"projectName": PROJECT, "outputPath": rooted(dump_dir)}),
                  "export the fixture configuration to XML")
        for attempt in range(1, 6):
            _ensure_absent(_ZERO_WAIT_PROJECT)
            initial = call("import_configuration_from_xml", {
                "importPath": rooted(dump_dir), "projectName": _ZERO_WAIT_PROJECT, "waitSeconds": 0})
            observed_running = (initial.text.startswith(PENDING_PREFIX)
                                and "# Background job: running" in initial.text)
            print("zero-wait import attempt=%d/5 observed=%s" % (
                attempt, "pending, running" if observed_running else "finished inline (retry required)"))
            terminal = follow_pending(initial, "zero-wait import")
            if terminal.is_error and outcome_unknown(terminal):
                raise E2ECallTimeout("Import outcome is unknown: " + terminal.text)
            assert_ok(terminal, "the zero-wait import must end in success")
            assert_contains(terminal.text, "status: success", "terminal domain success")
            assert_contains(terminal.text, "project: " + _ZERO_WAIT_PROJECT, "terminal project identity")
            assert_contains(terminal.text, "dumpKind: configuration", "the job's answer names the kind of the dump")
            settle_or_fail("the list_projects ground-truth check of the zero-wait import")
            state = _project_state(call("list_projects", {}).text, _ZERO_WAIT_PROJECT)
            assert state == "ready", "a finished job is not proof, list_projects must say ready, got %r" % state
            if observed_running:
                assert_contains(initial.text, "get_job_status", "polling hint")
                assert_contains(initial.text, "import_configuration_from_xml", "owner and no-repeat advice")
                assert_no_diff("the import only READS the fixture")
                return
        raise AssertionError("the import finished inline on all 5 attempts; no running job was observed")
    finally:
        if not calls_aborted():
            _ensure_absent(_ZERO_WAIT_PROJECT)
            if export_output_settled(dump_dir):
                shutil.rmtree(dump_dir, ignore_errors=True)


@e2e_test(tool="import_configuration_from_xml", kind="action")
def test_import_configuration_from_xml_invalid_wait_seconds_is_refused_before_any_import():
    for bad in (-1, 46, 0.5, True, "invalid"):
        error = assert_error(import_xml_call({
            "importPath": rooted(_EXISTING_DIR), "projectName": _WAIT_PROJECT, "waitSeconds": bad}),
            "invalid import waitSeconds")
        if isinstance(bad, int) and not isinstance(bad, bool):
            assert_error_quality(error, names=["waitSeconds", str(bad)], suggests=["0", "45"])
        else:
            assert_error_quality(error, names=["waitSeconds"],
                                 ctx="a wrongly typed wait names the parameter")
        projects = call("list_projects", {})
        assert_ok(projects, "verify the refused import created no project")
        assert _project_state(projects.text, _WAIT_PROJECT) is None, projects.text
    assert_no_diff("a refused import must not touch the fixture")


@e2e_test(tool="import_configuration_from_xml", kind="write-metadata")
def test_import_configuration_from_xml_second_import_of_the_same_name_names_the_running_job():
    from harness import PENDING_PREFIX
    dump_dir = tempfile.mkdtemp(prefix="edt_import_dup_e2e_")
    try:
        settle_or_fail("the export of the fixture for the duplicate-import test")
        assert_ok(export_call({"projectName": PROJECT, "outputPath": rooted(dump_dir)}),
                  "export the fixture configuration to XML")
        for attempt in range(1, 4):
            _ensure_absent(_DUPLICATE_PROJECT)
            arguments = {"importPath": rooted(dump_dir), "projectName": _DUPLICATE_PROJECT, "waitSeconds": 0}
            first = call("import_configuration_from_xml", arguments)
            if not first.text.startswith(PENDING_PREFIX):
                follow_pending(first, "duplicate-import test, first call")
                continue
            job_id = _JOB_ID_RE.search(first.text).group(1).strip()
            second = call("import_configuration_from_xml", arguments)
            terminal = follow_pending(first, "duplicate-import test, first call")
            if terminal.is_error and outcome_unknown(terminal):
                raise E2ECallTimeout("Import outcome is unknown: " + terminal.text)
            assert_ok(terminal, "the first import must still end in success")
            error = assert_error(second, "the second import of the same name")
            if "is already in progress" not in error:
                print("duplicate-import attempt=%d/3: the second call was refused without 'is already in progress': %s"
                      % (attempt, error))
                continue
            assert_error_quality(error, names=[_DUPLICATE_PROJECT, job_id],
                                 suggests=["get_job_status", "do not retry the import"])
            return
        raise AssertionError("the second import never met a running first import in 3 attempts")
    finally:
        if not calls_aborted():
            _ensure_absent(_DUPLICATE_PROJECT)
            if export_output_settled(dump_dir):
                shutil.rmtree(dump_dir, ignore_errors=True)
