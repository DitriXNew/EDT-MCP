"""
e2e tests for import_existing_project (kind: action).

THE TOOL (ImportExistingProjectTool, getResponseType() == MARKDOWN):
Registers an EXISTING EDT project folder (.project, DT-INF/PROJECT.PMF, src/) in the workspace
IN PLACE - File > Import > Existing Projects into Workspace - and waits for EDT to start it.
The project name comes from .project; nothing is copied, renamed or deleted.

THE FIXTURES. The committed fixtures are already loaded in the workspace, so they are never
imported again. Each test copies a small fixture (tests/ExternalObjects, tests/tests) into a
throw-away folder made with tempfile.mkdtemp - NOT under tests/*, which the harness cleans with
git clean - gives the copy a unique project name and imports that. Python and EDT run in one
container on the stand, so the temp folder is visible to both. The throw-away project is
unregistered with delete_project(deleteContent=false) and the folder removed in finally.

The folder is passed as '<root>/<relative path>' (harness.rooted); answers print it the same way.

Refusals (each decided BEFORE anything is created, so each test also proves the workspace did not
change): an absolute path, a '..' escape, an unknown root, missing path, a file, no .project, no PROJECT.PMF, no 1C nature, a taken
name, an already imported folder, a missing Base-Project.

Every test asserts assert_no_diff(): nothing here may touch the committed fixtures.
"""

import hashlib
import os
import re
import shutil
import tempfile
import uuid

from harness import (
    default_project_dir,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_names_no_location,
    assert_no_diff,
    settle_or_fail,
    follow_pending,
    e2e_test,
    PROJECT,
    PROJECT_DIR,
    REPO_ROOT,
    EXT_OBJECTS_REL,
    TESTS_PROJECT_REL,
    allowed_roots,
    rooted,
)

TOOL = "import_existing_project"


# Files EDT may legitimately ADD to a project folder while it is registered. Anything else new,
# and any change to or loss of a file that existed before the import, fails the test.
# .settings/: EDT writes per-project Eclipse preferences when it opens a project.
_EDT_MAY_ADD_PREFIXES = (".settings/",)


def _tree_snapshot(folder):
    """Map of every file under folder (relative POSIX path) to the SHA-256 of its content."""
    snapshot = {}
    for current, _dirs, files in os.walk(folder):
        for filename in files:
            full = os.path.join(current, filename)
            rel = os.path.relpath(full, folder).replace(os.sep, "/")
            with open(full, "rb") as handle:
                snapshot[rel] = hashlib.sha256(handle.read()).hexdigest()
    return snapshot


def _assert_tree_kept(before, folder, ctx):
    """Every file copied before the import is still there, byte for byte; no unexpected new file."""
    after = _tree_snapshot(folder)
    lost = sorted(set(before) - set(after))
    changed = sorted(rel for rel in before if rel in after and before[rel] != after[rel])
    added = sorted(rel for rel in set(after) - set(before)
                   if not rel.startswith(_EDT_MAY_ADD_PREFIXES))
    assert not lost, "files lost %s: %s" % (ctx, lost)
    assert not changed, "files changed %s: %s" % (ctx, changed)
    assert not added, "unexpected new files %s (allowed prefixes: %s): %s" % (
        ctx, _EDT_MAY_ADD_PREFIXES, added)


def _unique_name():
    return "ZZImportExisting" + uuid.uuid4().hex[:8]


def _clone(source_rel, name, base=None, strip=()):
    """Copy a fixture project into a fresh temp folder under a new project name.

    @param base replacement Base-Project for PROJECT.PMF, or None to keep the fixture's
    @param strip relative paths inside the copy to remove (to build an invalid folder)
    @return (temp root, project folder); the caller removes the temp root
    """
    root = tempfile.mkdtemp(prefix="edt_impex_")
    folder = os.path.join(root, name)
    shutil.copytree(os.path.join(REPO_ROOT, *source_rel.split("/")), folder,
                    ignore=shutil.ignore_patterns(".git*"))
    descriptor = os.path.join(folder, ".project")
    with open(descriptor, encoding="utf-8") as handle:
        text = handle.read()
    text = re.sub(r"<name>[^<]*</name>", "<name>%s</name>" % name, text, count=1)
    with open(descriptor, "w", encoding="utf-8") as handle:
        handle.write(text)
    if base is not None:
        manifest = os.path.join(folder, "DT-INF", "PROJECT.PMF")
        with open(manifest, encoding="utf-8") as handle:
            text = handle.read()
        text = re.sub(r"(?m)^Base-Project:.*$", "Base-Project: " + base, text)
        with open(manifest, "w", encoding="utf-8") as handle:
            handle.write(text)
    for rel in strip:
        target = os.path.join(folder, *rel.split("/"))
        if os.path.isdir(target):
            shutil.rmtree(target)
        elif os.path.exists(target):
            os.remove(target)
    return root, folder


def _cleanup(name, root):
    """Unregister the throw-away project (files kept), then remove its temp folder."""
    call("delete_project", {"projectName": name, "deleteContent": False, "confirm": True})
    shutil.rmtree(root, ignore_errors=True)


def _row(list_projects_text, name):
    """The cells of the list_projects row for `name`, or None."""
    for line in list_projects_text.splitlines():
        line = line.strip()
        if not line.startswith("|") or set(line) <= set("|- "):
            continue
        cells = [c.strip() for c in line.strip("|").split("|")]
        if cells and cells[0] == name:
            return cells
    return None


def _assert_in_place(answer, name, folder, before):
    """What still shows an in-place import without a reported folder: the answer says the folder
    it registered lies outside the workspace, its files are where the test put them, and nothing
    appeared in the workspace default folder of that name."""
    assert_contains(answer.text, "outsideWorkspace: true", "the registered folder lies outside the workspace")
    assert os.path.isfile(os.path.join(folder, ".project")), "the project files stay in the imported folder"
    if before is not None:
        _assert_tree_kept(before, folder, "after the import")
    assert not os.path.exists(default_project_dir(name)), \
        "nothing is copied into the workspace folder %s" % default_project_dir(name)


def _assert_not_in_workspace(name, ctx):
    assert _row(call("list_projects", {}).text, name) is None, \
        "a refused import must leave no project %s [%s]" % (name, ctx)


@e2e_test(tool=TOOL, kind="action")
def test_a_project_folder_is_imported_in_place_and_unregistered_without_losing_files():
    name = _unique_name()
    root, folder = _clone(EXT_OBJECTS_REL, name)
    before = _tree_snapshot(folder)
    assert len(before) > 2, "the copied project must hold more than its descriptors: %s" % sorted(before)
    try:
        result = call(TOOL, {"path": rooted(folder)})
        assert_ok(result, "import the copied project folder")
        assert_contains(result.text, "project: " + name, "front matter names the project")
        # The answer names the folder by its root; the rest keeps the OS separators.
        assert_contains(result.text, rooted(folder),
                        "the answer names the folder it registered by its Allowed root")
        assert_names_no_location(result.text, folder, "the answer never prints the absolute folder")
        assert_contains(result.text, "kind: external objects", "the kind comes from the natures")
        assert_contains(result.text, "baseProject: " + PROJECT, "the declared base is reported")
        assert ("state: ready" in result.text) or ("state: importing" in result.text), \
            "front matter must state what EDT was observed doing:\n" + result.text
        settle_or_fail("the list_projects ground-truth check of the imported project")

        # Ground truth independent of the tool's own answer: the workspace holds the project, and
        # it stays in place - outside the workspace, nothing copied into its default folder.
        row = _row(call("list_projects", {}).text, name)
        assert row is not None, "the imported project must appear in list_projects"
        assert row[1].lower() == "ready", "the imported project must reach ready, row: %r" % row
        _assert_in_place(result, name, folder, before)

        # A second import of the same folder is refused and says why.
        again = call(TOOL, {"path": rooted(folder)})
        error = assert_error(again, "import the same folder twice")
        assert_error_quality(error, names=[name], suggests=["already imported"])

        # delete_project with deleteContent=true on a folder outside the workspace is refused
        # until deleteExternalContent=true is passed (#1084), and the refusal names the folder.
        refused = call("delete_project", {"projectName": name, "deleteContent": True})
        refusal = assert_error(refused, "content delete of an external folder without the opt-in")
        assert_error_quality(refusal, names=[os.path.basename(folder)], suggests=["deleteExternalContent"])
        assert os.path.isdir(folder), "a refused delete deletes nothing"

        # With the opt-in, the preview must name the folder it would erase, and say that it lies
        # outside the workspace: this is the guard for a git clone.
        preview = call("delete_project", {"projectName": name, "deleteContent": True,
                                          "deleteExternalContent": True})
        assert_ok(preview, "preview of a content delete")
        # result.text of a JSON tool is only a "OK - keys: ..." summary; the sentence is in the
        # structured payload.
        assert isinstance(preview.structured, dict), "the preview must carry a structured payload"
        message = str(preview.structured.get("message", ""))
        assert_contains(message, "The folder of project '%s' will be erased" % name,
                        "the preview names the project whose folder would be erased")
        assert_contains(message, "OUTSIDE", "the preview warns that the folder is outside the workspace")
        assert os.path.isdir(folder), "a preview deletes nothing"

        gone = call("delete_project", {"projectName": name, "deleteContent": False, "confirm": True})
        assert_ok(gone, "unregister the project, keeping its files")
        assert os.path.isfile(os.path.join(folder, ".project")), \
            "deleteContent=false must keep the project folder"
        _assert_not_in_workspace(name, "after unregistering")
        _assert_tree_kept(before, folder, "after unregistering with deleteContent=false")
    finally:
        _cleanup(name, root)
    assert_no_diff("importing a copy changes no fixture")


def _clone_that_skips_checks(name):
    root, folder = _clone(EXT_OBJECTS_REL, name)
    os.makedirs(os.path.join(folder, ".settings"), exist_ok=True)
    with open(os.path.join(folder, ".settings", "com.e1c.g5.v8.dt.check.prefs"), "w", encoding="utf-8") as handle:
        handle.write("disableMassiveChecks=true\neclipse.preferences.version=1\n")
    return root, folder


@e2e_test(tool=TOOL, kind="action")
def test_a_project_that_skips_massive_checks_is_never_reported_as_clean():
    """No tool may claim a result of checks that EDT skips; a named object is checked all the same."""
    name = _unique_name()
    processor = "ExternalDataProcessor.ExtProc"
    cause = "the setting 'Disable massive checks computation' is on in project(s) %s" % name
    root, folder = _clone_that_skips_checks(name)
    try:
        assert_ok(call(TOOL, {"path": rooted(folder)}), "import the copy with the setting on")
        settle_or_fail("the calls on the imported project")

        for tool, arguments in (("get_project_errors", {}), ("get_problem_summary", {}),
                                ("get_problem_summary", {"groupBy": "check"})):
            report = call(tool, dict(arguments, projectName=name))
            assert_ok(report, tool)
            assert_contains(report.text, "Checks skipped: " + cause, "%s %s names the switch" % (tool, arguments))
        exact = call("get_project_errors", {"projectName": name, "objectFqns": [processor]})
        assert_ok(exact, "get_project_errors by address")
        assert_contains(exact.structured["report"], "Checks skipped: " + cause, "the exact-address report too")

        full = call("revalidate_objects", {"projectName": name, "waitSeconds": 45})
        assert_ok(full, "full revalidation")
        assert_contains(full.text, "Nothing was re-checked: " + cause, "full mode claims no validation")
        named = call("revalidate_objects", {"projectName": name, "objects": [processor], "waitSeconds": 45})
        assert_ok(named, "revalidation of a named object")
        assert_contains(named.text, "checks: namedObjectsOnly", "EDT lets the named object through")
        assert_contains(named.text, "## Validated (1)", "the named object was checked")

        written = call("write_module_source", {
            "projectName": name, "fqn": processor, "moduleType": "ObjectModule", "mode": "create",
            "source": "\nProcedure SkippedCheck() Export\nEndProcedure\n"})
        assert_ok(written, "a write in a project that skips its checks")
        assert_contains(written.text, "EDT does not check the written module: " + cause, "the write says so")
        assert_contains(written.text, "markersIncompleteReason: checksDisabled", "and flags it")
        assert_not_contains(written.text, "newMarkerCount: 0", "unknown is not zero")
    finally:
        _cleanup(name, root)
    settle_or_fail("the imported project is gone")
    clean = call("get_project_errors", {"projectName": PROJECT})
    assert_ok(clean, "get_project_errors with the checks on")
    assert_not_contains(clean.text, "Checks skipped", "a project whose checks run gets no line")
    assert_no_diff("the committed fixtures are untouched")


@e2e_test(tool="find_references", kind="action")
def test_find_references_names_a_dependent_project_that_skips_massive_checks():
    """EDT reads "Disable massive checks computation" when it starts a project, so a copy imported with the
    setting on makes a mixed scope without touching the setting of a committed fixture."""
    query = {"projectName": PROJECT, "objectFqn": "Catalog.Catalog"}
    setting = "Disable massive checks computation"
    name = _unique_name()
    root, folder = _clone_that_skips_checks(name)
    try:
        assert_ok(call(TOOL, {"path": rooted(folder)}), "import the copy with the setting on")
        settle_or_fail("the scan of a scope that holds the imported project")
        report = call("find_references", query)
        assert_ok(report, "find_references with a project that skips its checks in scope")
        assert_contains(report.text, "**Total references found:**", "the search itself still completes")
        assert_contains(report.text, "**Scan incomplete:** the setting '%s' is on in project(s) %s, so EDT"
                        % (setting, name), "only the imported project is named")
        preview = call("delete_metadata", {"projectName": PROJECT, "fqn": "Catalog.Catalog"})
        assert_ok(preview, "the delete preview of an object in the same scope")
        assert_contains(preview.structured["message"], "BSL references may be missing: the setting '%s' is on in "
                        "project(s) %s" % (setting, name), "the preview discloses the gap")
        assert preview.structured["bslReferenceScanComplete"] is False, preview.structured
    finally:
        _cleanup(name, root)
    settle_or_fail("the scan after the imported project is gone")
    clean = call("find_references", query)
    assert_ok(clean, "find_references with every project's checks on")
    assert_contains(clean.text, "**Total references found:**", "the control scan completes")
    assert_not_contains(clean.text, setting, "a scope with the setting off gets no warning")
    assert_no_diff("reading the setting changes no fixture")


@e2e_test(tool=TOOL, kind="action")
def test_a_path_that_is_not_an_importable_project_folder_is_refused():
    name = _unique_name()
    root, folder = _clone(EXT_OBJECTS_REL, name)
    broken = {}
    try:
        broken["no_pmf"] = _clone(EXT_OBJECTS_REL, _unique_name(), strip=("DT-INF",))
        # A folder whose .project declares no 1C nature is a plain Eclipse project.
        plain_root, plain = _clone(EXT_OBJECTS_REL, _unique_name())
        broken["plain"] = (plain_root, plain)
        descriptor = os.path.join(plain, ".project")
        with open(descriptor, encoding="utf-8") as handle:
            text = handle.read()
        text = re.sub(r"\s*<nature>com\._1c[^<]*</nature>", "", text)
        with open(descriptor, "w", encoding="utf-8") as handle:
            handle.write(text)
        no_descriptor_root, no_descriptor = _clone(EXT_OBJECTS_REL, _unique_name(), strip=(".project",))
        broken["no_project"] = (no_descriptor_root, no_descriptor)
        a_file = os.path.join(folder, ".project")

        names = [n for n, _ in allowed_roots()]
        first_root = rooted(folder).split("/", 1)[0]
        location_refusals = [
            ("an absolute path", {"path": folder}, ["must be '<root>/<relative path>'"]),
            ("a '..' escape", {"path": first_root + "/../outside"}, ["must not contain '..'"]),
            ("an unknown root", {"path": "zzNoSuchRoot/" + name}, ["does not start with a configured root name"]),
        ]
        for label, args, fragments in location_refusals:
            error = assert_error(call(TOOL, args), label)
            assert_error_quality(error, names=["path"] + names, suggests=fragments, ctx=label)
            assert_names_no_location(error, folder, "%s: the refusal prints no absolute folder" % label)
        cases = [
            ("missing path", {"path": rooted(os.path.join(root, "does_not_exist"))}, ["does not exist"]),
            ("a file", {"path": rooted(a_file)}, ["not a directory"]),
            ("the parent of a project", {"path": rooted(root)}, [".project"]),
            ("no .project", {"path": rooted(no_descriptor)}, [".project"]),
            ("no PROJECT.PMF", {"path": rooted(broken["no_pmf"][1])}, ["PROJECT.PMF"]),
            ("no 1C nature", {"path": rooted(plain)}, ["nature"]),
        ]
        for label, args, fragments in cases:
            error = assert_error(call(TOOL, args), label)
            assert_error_quality(error, suggests=fragments, ctx=label)
        assert_not_contains(call("list_projects", {}).text, "ZZImportExisting",
                            "no refused import may leave a project behind")
        error = assert_error(call(TOOL, {}), "the path argument is required")
        assert_error_quality(error, names=["path"], ctx="missing argument")
    finally:
        shutil.rmtree(root, ignore_errors=True)
        for pair in broken.values():
            shutil.rmtree(pair[0], ignore_errors=True)
    assert_no_diff("refused imports change no fixture")


@e2e_test(tool=TOOL, kind="action")
def test_a_taken_name_and_an_already_loaded_folder_are_refused():
    # A copy whose .project says TestConfiguration: the name is taken by the loaded fixture.
    root, folder = _clone(EXT_OBJECTS_REL, PROJECT)
    try:
        error = assert_error(call(TOOL, {"path": rooted(folder)}), "import under a taken name")
        assert_error_quality(error, names=[PROJECT], suggests=["already exists", "does not rename"])
        assert_contains(error, "in another folder", "the refusal says the existing project lives elsewhere")
        assert_names_no_location(error, PROJECT_DIR, "the refusal names no existing project's folder")
    finally:
        shutil.rmtree(root, ignore_errors=True)
    # The loaded fixture's own folder is reported as already imported, not as a conflict.
    error = assert_error(call(TOOL, {"path": rooted(PROJECT_DIR)}), "import a folder that is already a project")
    assert_error_quality(error, names=[PROJECT], suggests=["already imported"])
    assert_no_diff("refused imports change no fixture")


@e2e_test(tool=TOOL, kind="action")
def test_an_extension_whose_base_is_not_in_the_workspace_is_refused_naming_the_base():
    name = _unique_name()
    missing_base = "ZZNoSuchBase" + uuid.uuid4().hex[:6]
    root, folder = _clone(TESTS_PROJECT_REL, name, base=missing_base)
    try:
        error = assert_error(call(TOOL, {"path": rooted(folder)}), "import an extension without its base")
        assert_error_quality(error, names=[missing_base, name], suggests=["import the base project"])
        _assert_not_in_workspace(name, "the refused extension")
    finally:
        _cleanup(name, root)
    assert_no_diff("a refused import changes no fixture")


@e2e_test(tool=TOOL, kind="action")
def test_zero_wait_hands_the_registration_to_a_job_that_ends_with_the_import_answer():
    """waitSeconds 0 never waits: the answer is either the finished import, or status: running with the
    jobId and whether the project is registered yet - registered or not, it says how to follow it.
    get_job_status drives the job to the same answer an inline call gives, and list_projects confirms the
    project independently of that answer."""
    name = _unique_name()
    root, folder = _clone(EXT_OBJECTS_REL, name)
    try:
        started = call(TOOL, {"path": rooted(folder), "waitSeconds": 0})
        assert_ok(started, "zero-wait import of the copied project folder")
        if "\nstatus: running\n" in started.text:
            assert_contains(started.text, "jobId: ", "the job hand-off names its jobId")
            assert_contains(started.text, "projectRegistered: ", "the hand-off says whether it is registered yet")
            assert_contains(started.text, "get_job_status", "the hand-off says how to follow the job")
            if "projectRegistered: true" in started.text:
                assert_contains(started.text, "IS registered", "a registered project is said to stay registered")
                assert_contains(started.text, "list_projects", "and how to check its readiness")
        finished = follow_pending(started, "zero-wait import")
        assert_ok(finished, "the zero-wait import must end in success")
        assert_contains(finished.text, "project: " + name, "the job's answer names the project")
        assert ("state: ready" in finished.text) or ("state: importing" in finished.text), \
            "the job's answer must state what EDT was observed doing:\n" + finished.text
        settle_or_fail("the list_projects ground-truth check of the zero-wait import")
        row = _row(call("list_projects", {}).text, name)
        assert row is not None, "the job registered the project: list_projects must show it"
        _assert_in_place(finished, name, folder, None)
    finally:
        _cleanup(name, root)
    assert_no_diff("a background import of a copy changes no fixture")


@e2e_test(tool=TOOL, kind="action")
def test_out_of_range_wait_seconds_is_refused_before_anything_is_registered():
    """waitSeconds is validated first (0..45, like every job-mode tool): the error names the parameter,
    the value and the range, and no project is registered."""
    name = _unique_name()
    root, folder = _clone(EXT_OBJECTS_REL, name)
    try:
        error = assert_error(call(TOOL, {"path": rooted(folder), "waitSeconds": 46}), "out-of-range waitSeconds")
        assert_error_quality(error, names=["waitSeconds", "46"], suggests=["0 to 45"],
                             ctx="out-of-range waitSeconds names the parameter, the value and the range")
        _assert_not_in_workspace(name, "the refused waitSeconds")
    finally:
        shutil.rmtree(root, ignore_errors=True)
    assert_no_diff("a refused import changes no fixture")
