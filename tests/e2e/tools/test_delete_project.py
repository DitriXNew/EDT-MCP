"""
e2e tests for delete_project (kind: action) — DESTRUCTIVE workspace project removal.

THE TOOL (DeleteProjectTool, getResponseType() == JSON):
Removes an EDT project from the workspace, optionally deleting its files from disk
(deleteContent). The inverse of import_configuration_from_xml. Destructive, so it is
guarded by a confirm-preview (mirroring delete_metadata): a bare call PREVIEWS
(action='preview', confirmationRequired=true) without removing anything; only confirm=true
performs the removal (action='deleted').

This file carries the import/export ROUND-TRIP happy path that the import/export tool tests
deliberately omit (they cannot create + clean up a real project): here delete_project IS the
cleanup, so the full cycle is exercised end to end —
    export TestConfiguration -> XML  ->  import as a NEW project  ->  verify it deployed
    ->  delete_project (preview, then confirm)  ->  verify it is gone.
The new project and the temp export dir are removed in a finally block, so the test is
repeatable and leaves no workspace residue. assert_no_diff guards the committed fixture
(TestConfiguration is only READ by the export; the import creates a SEPARATE project).
"""

import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import uuid
from contextlib import contextmanager
from pathlib import Path

from harness import (
    clean_call,
    export_call, export_output_settled, import_xml_call,
    call,
    follow_pending,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_not_contains,
    assert_names_no_location,
    assert_no_diff,
    default_project_dir,
    wait_for_project_ready,
    e2e_test,
    PROJECT,
    TESTS_PROJECT,
    ALL_FIXTURE_PROJECTS,
    settle_or_fail,
    wait_for_named_projects_ready,
    REPO_ROOT,
    EXT_OBJECTS_REL,
    rooted,
)

# A new project name unlikely to collide with anything in the workspace.
NEW_PROJECT = "RoundTripImport_e2e"
# A temp directory (outside the git fixture) for the XML dump.
EXPORT_DIR = os.path.join(tempfile.gettempdir(), "edt_roundtrip_e2e_xml")


def _ensure_absent(project_name):
    """Best-effort pre/post clean: remove a leftover project from a prior crashed run so the
    import's 'project already exists' guard cannot mask the round-trip. Ignores the result."""
    call("delete_project", {"projectName": project_name, "deleteContent": True, "confirm": True})


# ──────────────────────────────────────────────────────────────────────────────
# CONTRACT / NEGATIVE
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="delete_project", kind="action")
def test_missing_projectname_errors_with_hint():
    """No projectName -> the shared required-arg guard fires and steers to list_projects."""
    r = call("delete_project", {})
    e = assert_error(r, "missing projectName")
    assert_error_quality(e, names=["projectName"], suggests=["list_projects"],
                         ctx="missing projectName names the param + steers to list_projects")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="delete_project", kind="action")
def test_nonexistent_project_errors_with_hint():
    """A project that does not exist -> 'Project not found: <name>' with a list_projects hint,
    even with confirm=true (the existence guard precedes the deletion)."""
    bad = "NoSuchProject_dp_zzz"
    r = call("delete_project", {"projectName": bad, "deleteContent": True, "confirm": True})
    e = assert_error(r, "nonexistent project")
    assert_error_quality(e, names=[bad], suggests=["list_projects"], ctx="nonexistent project")
    assert_no_diff("a rejected call must not touch the fixture")


@e2e_test(tool="delete_project", kind="action")
def test_preview_does_not_remove_the_fixture_project():
    """A bare (no-confirm) call on the REAL fixture project must PREVIEW, not delete it — the
    safety property. The fixture must still be present afterwards."""
    r = call("delete_project", {"projectName": PROJECT})
    assert_ok(r, "delete_project preview on the fixture project")
    s = r.structured
    assert s is not None and s.get("action") == "preview", \
        "a no-confirm call must return action='preview', got %r" % (s,)
    assert s.get("confirmationRequired") is True, "preview must set confirmationRequired=true"
    # CRITICAL: the previewed project must still exist (the preview must not delete it).
    lp = call("list_projects", {})
    assert_contains(lp.text, PROJECT, "a preview must NOT remove the project")
    assert_no_diff("a preview must not touch the project on disk")


def _project_registered(name):
    result = call("list_projects", {"format": "json"})
    assert_ok(result, "read workspace registrations")
    return any(row["name"] == name for row in result.structured["projects"])


@contextmanager
def _external_disposable_project():
    """Import a renamed fixture COPY in the harness temp sandbox, never a tests/* folder."""
    name = "ZZDeleteExternal" + uuid.uuid4().hex[:8]
    root = Path(tempfile.mkdtemp(prefix="edt_delete_external_"))
    folder = root / name
    try:
        shutil.copytree(Path(REPO_ROOT) / EXT_OBJECTS_REL, folder,
                        ignore=shutil.ignore_patterns(".git*"))
        descriptor = folder / ".project"
        descriptor.write_text(re.sub(r"<name>[^<]*</name>", "<name>%s</name>" % name,
                                     descriptor.read_text(encoding="utf-8"), count=1), encoding="utf-8")
        subprocess.run(["git", "-c", "init.templateDir=", "init", "--quiet", str(folder)], check=True)
        (folder / ".git" / "e2e-marker").write_bytes(b"disposable git metadata sentinel\n")
        (folder / "untracked.txt").write_bytes(b"untracked user content must survive refusal\n")
        before = {str(path.relative_to(folder)): hashlib.sha256(path.read_bytes()).hexdigest()
                  for path in folder.rglob("*") if path.is_file()}
        imported = call("import_existing_project", {"path": rooted(folder)})
        assert_ok(imported, "import disposable external project in place")
        assert_contains(imported.text, "outsideWorkspace: true", "test folder must really be external")
        wait_for_named_projects_ready([name], ctx="disposable external deletion precondition")
        assert _project_registered(name), "import must create the disposable workspace registration"
        yield name, folder, before
    finally:
        # Cleanup only this unique registration, retaining files even after a failed assertion.
        if _project_registered(name):
            assert_ok(call("delete_project", {"projectName": name, "deleteContent": False, "confirm": True}),
                      "unregister the disposable external project in cleanup")
            assert not _project_registered(name), "cleanup must remove the disposable registration"
        shutil.rmtree(root)


def _assert_external_files_kept(folder, before):
    """Check the copied files, Git sentinel and untracked content before another MCP round trip."""
    assert folder.is_dir(), "external project folder must still exist: %s" % folder
    for relative, digest in before.items():
        path = folder / relative
        assert path.is_file(), "file lost from external project: %s" % path
        assert hashlib.sha256(path.read_bytes()).hexdigest() == digest, "file changed: %s" % path


@e2e_test(tool="delete_project", kind="action")
def test_external_content_refuses_preview_and_confirm_then_unregister_keeps_all_files():
    with _external_disposable_project() as (name, folder, before):
        for confirm in (False, True):
            for explicit_false in (False, True):
                args = {"projectName": name, "deleteContent": True, "confirm": confirm}
                if explicit_false:
                    args["deleteExternalContent"] = False
                result = call("delete_project", args)
                error = assert_error(result, "external content requires explicit opt-in even for preview")
                assert_error_quality(error, names=["the folder of project '%s'" % name],
                                     suggests=["deleteContent=false", "deleteExternalContent=true"],
                                     ctx="external deletion guard")
                assert_names_no_location(error, str(folder), "the refusal names the project, not its folder")
                for required in ("entire folder", ".git", "deleteContent=false", "deleteExternalContent=true"):
                    assert_contains(error, required, "refusal must disclose scope and both recovery choices")
                _assert_external_files_kept(folder, before)
                assert _project_registered(name), "a refused deletion must retain the registration"
        unregistered = call("delete_project", {"projectName": name, "deleteContent": False, "confirm": True})
        assert_ok(unregistered, "unregister external project without deleting any files")
        _assert_external_files_kept(folder, before)
        assert unregistered.structured["action"] == "deleted", unregistered.structured
        assert not _project_registered(name), "deleteContent=false must remove the registration"
    assert_no_diff("external refusal and unregister must preserve committed fixtures")


@e2e_test(tool="delete_project", kind="action")
def test_external_content_explicit_opt_in_previews_then_erases_only_disposable_folder():
    with _external_disposable_project() as (name, folder, before):
        args = {"projectName": name, "deleteContent": True, "deleteExternalContent": True}
        preview = call("delete_project", args)
        assert_ok(preview, "preview explicitly authorized disposable external deletion")
        assert preview.structured["action"] == "preview", preview.structured
        for warning in ("The folder of project '%s' will be erased" % name, "OUTSIDE the workspace", ".git"):
            assert_contains(preview.structured["message"], warning, "preview must retain the location warning")
        assert_names_no_location(preview.text, str(folder), "the preview names the project, not its folder")
        _assert_external_files_kept(folder, before)
        assert _project_registered(name), "explicit opt-in alone must not delete the project"
        deleted = call("delete_project", dict(args, confirm=True))
        assert_ok(deleted, "erase only the disposable external folder with both deletion flags")
        assert not folder.exists(), "content deletion must erase the disposable folder before another call"
        assert deleted.structured["action"] == "deleted", deleted.structured
        assert not _project_registered(name), "explicit content deletion must remove the registration"
    assert_no_diff("explicit deletion of the disposable copy must preserve committed fixtures")


@e2e_test(tool="delete_project", kind="action")
def test_confirm_with_wait_zero_returns_a_job_that_delivers_the_final_answer():
    with _external_disposable_project() as (name, folder, before):
        pending = call("delete_project", {"projectName": name, "deleteContent": False, "confirm": True,
                                          "waitSeconds": 0})
        assert_ok(pending, "submit the deletion without waiting")
        answer = pending.structured
        assert answer.get("status") == "running" and answer.get("jobId"), answer
        assert "action" not in answer, "an unfinished deletion must not report an action: %r" % answer
        finished = follow_pending(pending, "retrieve the background deletion")
        assert_ok(finished, "the deletion job must finish successfully")
        assert finished.structured["action"] == "deleted", finished.structured
        assert finished.structured["project"] == name, finished.structured
        assert finished.structured["state"] in ("released", "releasing", "unverified"), finished.structured
        assert not {"jobId", "status"} & set(finished.structured), finished.structured
        assert not _project_registered(name), "the finished job must have removed the registration"
        _assert_external_files_kept(folder, before)
    assert_no_diff("a background deletion must preserve committed fixtures")


# ──────────────────────────────────────────────────────────────────────────────
# ROUND-TRIP: export -> import -> verify -> delete -> verify gone
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="delete_project", kind="write-metadata")
def test_export_import_roundtrip_then_delete_project():
    """Full export/import/delete round-trip. Dumps the fixture config to XML, imports it as a
    NEW project, verifies the project deployed, then removes it via delete_project (preview,
    then confirm) and verifies it is gone. A no-op import (project never appears) or a no-op
    delete (project still present) FAILS the test. Self-cleans in finally for repeatability."""
    _ensure_absent(NEW_PROJECT)
    if export_output_settled(EXPORT_DIR):
        shutil.rmtree(EXPORT_DIR, ignore_errors=True)
    try:
        # 1) Export the fixture configuration to a temp XML directory.
        ex = export_call({"projectName": PROJECT, "outputPath": rooted(EXPORT_DIR)})
        assert_ok(ex, "export the fixture configuration to XML")
        assert os.path.isdir(EXPORT_DIR) and os.listdir(EXPORT_DIR), \
            "export must produce XML files in the output directory"

        # 2) Import those XML files into a NEW project (the real import happy path).
        im = import_xml_call({"importPath": rooted(EXPORT_DIR), "projectName": NEW_PROJECT})
        assert_ok(im, "import the dumped XML into a new project")

        # 3) Verify the new project deployed: it appears in list_projects (wait for indexing).
        wait_for_project_ready()
        lp = call("list_projects", {})
        assert_contains(lp.text, NEW_PROJECT,
                        "the imported project must appear in list_projects (import really created it)")

        # 4) delete_project: a preview must NOT remove it, then confirm removes it.
        prev = call("delete_project", {"projectName": NEW_PROJECT, "deleteContent": True})
        assert_ok(prev, "delete_project preview")
        assert prev.structured and prev.structured.get("action") == "preview", \
            "no-confirm delete must be a preview"
        lp_after_prev = call("list_projects", {})
        assert_contains(lp_after_prev.text, NEW_PROJECT, "a preview must not delete the project")
        # Imported without a location, so EDT placed it in the workspace folder under its name.
        project_path = Path(default_project_dir(NEW_PROJECT))
        assert project_path.is_dir(), "the imported project must exist on disk before deletion"
        assert_names_no_location(prev.text, str(project_path), "the preview names no project folder")

        dele = call("delete_project",
                    {"projectName": NEW_PROJECT, "deleteContent": True, "confirm": True})
        assert_ok(dele, "delete the imported project (confirm)")
        assert dele.structured and dele.structured.get("action") == "deleted", \
            "confirm delete must report action='deleted'"
        assert not project_path.exists(), "confirmed deletion must remove the project directory before another call"

        # 5) Verify it is gone.
        wait_for_project_ready()
        lp_gone = call("list_projects", {})
        assert_not_contains(lp_gone.text, NEW_PROJECT,
                            "the imported project must be GONE from list_projects after delete")
    finally:
        # Belt-and-braces: a mid-test failure must still leave no project / temp residue.
        _ensure_absent(NEW_PROJECT)
        if export_output_settled(EXPORT_DIR):
            shutil.rmtree(EXPORT_DIR, ignore_errors=True)

    assert_no_diff("the round-trip must not touch the committed fixture (TestConfiguration)")


@e2e_test(tool="delete_project", kind="action")
def test_delete_then_immediate_clean_of_the_base_leaves_every_fixture_project_ready():
    """#789: the deletion must release EDT's context before the next workspace operation.

    The old jar deterministically fails the state contract; the original race also strands
    siblings when the base clean beats EDT's asynchronous deletion job.
    """
    settle_or_fail("delete/reclean regression precondition")
    name = PROJECT + ".DelRelease_e2e"
    _ensure_absent(name)
    try:
        created = call("create_project", {"projectKind": "extension", "name": "DelRelease_e2e",
                                          "baseProjectName": PROJECT})
        assert_ok(created, "create extension for delete/reclean regression")
        settle_or_fail("delete the new extension")
        before = call("list_projects", {"format": "json"})
        assert_ok(before, "fixture projects before deletion")
        rows = before.structured.get("projects") if isinstance(before.structured, dict) else None
        assert isinstance(rows, list), "list_projects must return structured project rows"
        fixture_names = {row["name"] for row in rows if row["name"] in ALL_FIXTURE_PROJECTS}
        assert {PROJECT, TESTS_PROJECT} <= fixture_names, "both required fixture projects must exist"

        deleted = call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
        # No intervening MCP call or readiness poll: reproduce the sequential caller from #789.
        cleaned = clean_call({"projectName": PROJECT})
        assert_ok(deleted, "delete extension before immediately cleaning its base")
        assert isinstance(deleted.structured, dict), "delete must return structuredContent"
        assert deleted.structured.get("action") == "deleted", deleted.structured
        assert deleted.structured.get("state") == "released", deleted.structured
        assert_ok(cleaned, "immediate clean of the deleted extension's base")
        assert "notRestarted" not in cleaned.structured, cleaned.structured
        failures = []
        assert wait_for_project_ready(failure_details=failures), \
            "fixture projects did not recover after delete/clean: %s" % failures
        states = wait_for_named_projects_ready(fixture_names, ctx="fixtures after immediate clean")
        assert name not in states, "deleted extension must be absent: %r" % states
        assert all(states.get(fixture) == "ready" for fixture in fixture_names), \
            "every fixture project must be ready, got %r" % states
    finally:
        _ensure_absent(name)
        settle_or_fail("delete/reclean regression cleanup")
    assert_no_diff("deleting a temporary extension and cleaning its base must preserve the fixture")
