"""
e2e tests for export_configuration_to_xml (kind: action).

WHAT THE TOOL DOES (from ExportConfigurationToXmlTool.java):
  Wraps the EDT action "Export -> Configuration to XML Files" — dumps an open EDT
  configuration project to a DIRECTORY of XML source files (1C DumpConfigToFiles
  format) by calling, via reflection,
  IExportConfigurationFilesApi.exportProject(String projectName, Path outputPath).

  Response type is MARKDOWN (getResponseType() == MARKDOWN), so the payload is in
  r.text (NOT r.structured). On success the FrontMatter carries:
      ---
      tool: export_configuration_to_xml
      status: success
      project: <projectName>
      outputPath: <root>/<relative path>  # the root form, never the folder
      [outsideWorkspace: true]   # only when outputPath is outside the EDT workspace
      ---
      # Configuration exported to XML files
      - Project: <projectName>
      - Output path: <root form>
      [> Note: outputPath is outside the EDT workspace; ...]

  Required params (BOTH guarded by JsonUtils.requireArguments("projectName",
  "outputPath"), projectName checked FIRST):
      projectName  -> missing/blank => "projectName is required"
      outputPath   -> missing/blank => "outputPath is required. Pass '<root>/<relative path>' ..."

  outputPath handling in execute():
      - '<root>/<relative path>' resolved inside an Allowed root; anything else is refused
      - if it EXISTS but is NOT a directory (a plain file) =>
            "outputPath exists but is not a directory: <value>"
      - each attempt writes to fresh sibling staging; whole-directory renames publish
        success, replacing existing contents without mixing attempts
      - a location outside the workspace is flagged (outsideWorkspace: true) but NOT
        rejected.

  Error/sentinel paths (env-dependent):
      - CLI API plugin com._1c.g5.v8.dt.cli.api absent (Activator returns null) =>
            "IExportConfigurationFilesApi is not available. Required EDT plugin
             com._1c.g5.v8.dt.cli.api is not installed."
      - unknown project => refused BEFORE the CLI API and before outputPath is
        created: "Project not found: <name>. Use list_projects ..." (#683); a
        closed project is not refused - the CLI API opens it itself
      - exportProject throws => "Export failed: <cause message>"
      - signature drift => "CLI API mismatch: <msg>"

ACTION-TOOL SAFETY (why the happy path is safe here):
  export_configuration_to_xml writes XML to the outputPath ARGUMENT, NOT into the
  project tree. The happy test exports to a fresh directory under the OS TEMP dir
  (tempfile.mkdtemp), i.e. OUTSIDE this repo, so it can NEVER create files inside
  TestConfiguration/ or dirty the git working tree. Every test still asserts
  assert_no_diff() on TestConfiguration — exporting the model to an external dir
  must not mutate the source project. The temp dir is removed in a finally block
  (it is outside the repo, so it has zero effect on the git fixture either way).

ENVIRONMENT ROBUSTNESS:
  Whether com._1c.g5.v8.dt.cli.api is installed in THIS EDT is environment-
  dependent (like LanguageTool for the translation tools). So the happy path has
  two correct branches:
    - API present  -> real success contract (FrontMatter status + XML files land
                      in the temp dir) — mutation-sensitive: a no-op / wrong status
                      / empty output dir fails it.
    - API absent   -> the clear, actionable "...is not available. ...not installed."
                      sentinel — asserted via assert_error_quality.
  Both branches are real behaviour and both fail if the tool is broken.
"""

import os
import shutil
import tempfile
import time

from harness import (
    clean_call,
    export_call, export_output_settled,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_no_diff,
    settle_or_fail,
    e2e_test,
    PROJECT,
    EXT_OBJECTS_PROJECT,
    EXT_OBJECTS_REL,
    assert_no_diff_rel,
    assert_not_contains,
    allowed_roots,
    rooted,
    wait_for_project_ready,
)


def _front_matter_output_path(text):
    """The outputPath front-matter value with '/' separators (YAML may quote and escape a
    Windows value)."""
    for line in text.splitlines():
        if line.startswith("outputPath: "):
            value = line[len("outputPath: "):].strip()
            if value.startswith('"') and value.endswith('"'):
                value = value[1:-1].replace("\\\\", "\\")
            return value.replace("\\", "/")
    raise AssertionError("no outputPath front-matter line in:\n" + text[:600])


# Stable substring of the API-unavailable sentinel. Delimiter-free (no '.' issues)
# so it survives Gson HTML-escaping of the JSON error payload. When this appears,
# the CLI export API is simply not installed in this EDT — a documented, env-driven
# branch, not a tool bug.
_API_ABSENT_MARKER = "IExportConfigurationFilesApi is not available"


def _has_xml_output(directory):
    """True if the export actually wrote at least one .xml file under `directory`.

    A real configuration dump produces Configuration.xml plus a tree of per-object
    XML. Asserting on real files on disk (not just the response text) is the
    mutation-sensitive proof that the export happened: a tool that returned a
    success document but wrote nothing would fail this.
    """
    for _root, _dirs, files in os.walk(directory):
        for f in files:
            if f.lower().endswith(".xml"):
                return True
    return False


def _is_transient_teardown_race(err):
    """True if `err` is the known transient cross-test WorkspaceOrchestrator teardown
    race (a preceding test's RoundTripImport_e2e project is still tearing down
    asynchronously when this export enqueues its operation), NOT a real export bug.

    EDT surfaces this race in more than one shape depending on timing:
      - "Export failed: assertion failed: ..."                     (endOperation assertion)
      - "... 'enqueueOperation' must be called on '[STARTING, RUNNING]'
         phases but project '...' is on 'closing' phase"           (enqueue vs a closing project)
    Both are the shared orchestrator rejecting work while a sibling project's async
    teardown drains; both clear once it completes, so the safe + idempotent export to
    a fresh temp dir is simply retried. The API-absent sentinel and every genuine
    error (which names neither an orchestrator phase nor an assertion) fall through to
    the asserts. The "closing"+"phase" pair is specific to EDT's project lifecycle and
    cannot appear in a success document, the not-installed sentinel, or a bad-project
    failure.
    """
    e = (err or "").lower()
    return "assertion failed" in e or ("closing" in e and "phase" in e)


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH (env-robust: real export OR the clear not-installed sentinel)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_export_to_temp_dir_succeeds_or_clear_api_sentinel():
    """Export TestConfiguration to a fresh OS-temp directory (outside the repo).

    API present  -> assert the real success contract: FrontMatter status: success,
                    the export heading, the echoed project, AND Configuration.xml on
                    disk in the temp dir.
    API absent   -> assert the clear, actionable not-installed sentinel.
    Either way TestConfiguration must stay byte-for-byte unchanged.
    """
    # mkdtemp creates a NEW empty dir under the OS temp root — guaranteed outside
    # this repo, so this export can never touch TestConfiguration/ or the git tree.
    out_dir = tempfile.mkdtemp(prefix="edt_export_e2e_")
    try:
        # A preceding test (test_delete_project's roundtrip) deletes the
        # RoundTripImport_e2e project; EDT tears that project context down
        # ASYNCHRONOUSLY on the shared WorkspaceOrchestrator. If the teardown is still
        # draining when this export begins, the shared orchestrator rejects the new
        # operation — surfaced as either "Export failed: assertion failed:" (endOperation
        # assertion) or "...'enqueueOperation' must be called on '[STARTING, RUNNING]'
        # phases but project '...' is on 'closing' phase" (enqueue vs a still-closing
        # sibling). Both are transient cross-test concurrency artifacts, NOT export bugs
        # (export to a fresh temp dir is safe + idempotent). Settle-and-retry ONLY on
        # those orchestrator-teardown signatures (see _is_transient_teardown_race); the
        # API-absent sentinel and every real error fall straight through to the asserts.
        args = {"projectName": PROJECT, "outputPath": rooted(out_dir)}
        r = export_call(args)
        for _ in range(8):
            if not r.is_error or not _is_transient_teardown_race(r.error_text()):
                break
            time.sleep(3)
            r = export_call(args)
        if r.is_error:
            # CLI export API not installed in this EDT — the documented env branch.
            err = r.error_text()
            assert_contains(err, _API_ABSENT_MARKER,
                            "an error here must be the not-installed API sentinel, "
                            "not an unexpected failure")
            assert_error_quality(
                err,
                names=["IExportConfigurationFilesApi"],
                suggests=["not installed"],
                ctx="API-unavailable sentinel must name the API and say it is not installed")
            # No export happened -> temp dir must be empty of XML output.
            assert not _has_xml_output(out_dir), \
                "API-absent sentinel must not have written any XML files"
        else:
            # API present: assert the REAL success document, not just 'not error'.
            assert_ok(r, "export TestConfiguration to temp dir")
            # Check both the success document and the root file already present on return.
            assert_contains(r.text, "tool: export_configuration_to_xml",
                            "FrontMatter must tag the producing tool")
            assert_contains(r.text, "status: success",
                            "FrontMatter must report success after a real export")
            assert_contains(r.text, "project: " + PROJECT,
                            "FrontMatter must echo the exported project name")
            # Body heading + echoed project — a no-op/wrong document would miss these.
            assert_contains(r.text, "# Configuration exported to XML files",
                            "body must carry the export heading")
            assert_contains(r.text, "- Project: " + PROJECT,
                            "body must echo the exported project")
            # The destination is printed in root form, never as the absolute folder.
            assert _front_matter_output_path(r.text) == rooted(out_dir), r.text[:600]
            assert_not_contains(r.text, out_dir, "the answer must not print the absolute folder")
            root_xml = os.path.join(out_dir, "Configuration.xml")
            assert os.path.isfile(root_xml), \
                "export reported success without Configuration.xml directly under outputPath"
            # Make a pre-existing dump observably old, beyond filesystem timestamp granularity.
            old_time_ns = 1_700_000_000_000_000_000
            os.utime(root_xml, ns=(old_time_ns, old_time_ns))
            before = os.stat(root_xml)
            repeated = export_call(args)
            assert_ok(repeated, "re-export must rewrite a pre-existing root")
            assert os.stat(root_xml).st_mtime_ns > before.st_mtime_ns, \
                "success must reflect this export's write, not the pre-existing root"
        # In BOTH branches: exporting the model to an EXTERNAL dir must never mutate
        # the source project on disk.
        assert_no_diff("export writes to an external dir, never into TestConfiguration")
    finally:
        # The temp dir is outside the repo; removing it has no effect on the git
        # fixture. Cleanup keeps the OS temp area tidy across the serial run.
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_export_right_after_clean_project_writes_a_root():
    """clean_project, then IMMEDIATELY export to a FRESH directory (#1058). SMOKE check.

    clean_project restarts the project context, and EDT's export CLI can return normally in that
    window without writing anything. The tool retries once after waiting for the project; the
    only acceptable outcomes are a real export or an honest error after BOTH attempts. This
    live test cannot force the race, so it is a smoke check; the deterministic proof of the
    retry/pause/settle order lives in the unit tests that drive the tool through its test seams.

    Outcomes accepted: (1) success - then the fresh directory holds a Configuration.xml regular
    file with the root element AND the fixture catalog's own file, which only THIS export could
    have written; (2) the documented API-absent sentinel; (3) an honest error whose text says the
    export was "attempted twice" and names the project (this proves the retry ran).

    Anti-cheat: success without files on disk, or any other error, fails.
    """
    cleaned = clean_call({"projectName": PROJECT})
    assert_ok(cleaned, "clean before the immediate export")
    out_dir = tempfile.mkdtemp(prefix="edt_export_e2e_clean_")
    try:
        # No settle between the clean and the export: the immediate call IS the scenario.
        r = export_call({"projectName": PROJECT, "outputPath": rooted(out_dir)})
        if r.is_error:
            err = r.error_text()
            if "attempted twice" in err:
                assert PROJECT in err, \
                    "the honest error after both attempts must name the project: " + err[:300]
            else:
                assert_contains(err, _API_ABSENT_MARKER,
                                "the only other acceptable error right after a clean is the "
                                "not-installed API sentinel; a restart race must be retried")
                assert not _has_xml_output(out_dir), \
                    "API-absent sentinel must not have written any XML files"
        else:
            assert_ok(r, "export right after clean_project")
            assert_contains(r.text, "status: success", "FrontMatter must report success")
            root_xml = os.path.join(out_dir, "Configuration.xml")
            assert os.path.isfile(root_xml), \
                "success right after clean_project, but no Configuration.xml under outputPath"
            with open(root_xml, encoding="utf-8-sig", errors="replace") as fh:
                root_text = fh.read()
            assert "<Configuration" in root_text, \
                "Configuration.xml must hold the root element, got: " + root_text[:200]
            catalog_xml = os.path.join(out_dir, "Catalogs", "Catalog.xml")
            assert os.path.isfile(catalog_xml), \
                "the dump must contain the fixture catalog's own file (Catalogs/Catalog.xml)"
        assert_no_diff("export writes to an external dir, never into TestConfiguration")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)
    settle_or_fail("leaving the project ready for the next test")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_missing_project_name_errors_clearly():
    """Missing required projectName. requireArguments checks projectName FIRST, so
    omitting it (even though outputPath is present) must produce the projectName
    guard — not the outputPath guard, and not an export attempt."""
    out_dir = tempfile.mkdtemp(prefix="edt_export_e2e_")
    try:
        r = export_call({
            "outputPath": rooted(out_dir),
        })
        e = assert_error(r, "missing projectName")
        # Names the missing param. The required-arg guard is "<name> is required"
        # with no next-step pointer.
        # AUDIT: "projectName is required" names the param but offers no actionable
        # next step (e.g. list_projects to discover a valid open project name) ->
        # suggests=[] intentional. Fix-card: make the required-arg guard actionable.
        assert_error_quality(e, names=["projectName"], suggests=[],
                             ctx="missing projectName names the param")
        # A rejected call must not have written XML anywhere.
        assert not _has_xml_output(out_dir), \
            "a rejected (missing-arg) call must not export anything"
        assert_no_diff("a rejected call must not touch the project on disk")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_missing_output_path_errors_clearly():
    """Missing required outputPath (projectName present, so the FIRST guard passes
    and the outputPath guard fires). Confirms outputPath is genuinely required and
    that a present projectName does not let the call slip through."""
    r = export_call({
        "projectName": PROJECT,
    })
    e = assert_error(r, "missing outputPath")
    # The guard names the root form and the root names, never a root's folder.
    assert_error_quality(e, names=["outputPath"] + [n for n, _ in allowed_roots()],
                         suggests=["'<root>/<relative path>'"],
                         ctx="missing outputPath names the param and the next step")
    for _, folder in allowed_roots():
        assert_not_contains(e, folder, "the refusal must not print a root's folder")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_output_path_is_a_file_errors_clearly():
    """outputPath points at an EXISTING regular FILE, not a directory. execute()
    rejects this BEFORE Files.createDirectories with
    'outputPath exists but is not a directory: <abs>'. This is the only path-SHAPE
    validation in the tool and it must fire before any export work.

    Mutation thinking: a broken tool that skipped the isDirectory check would try
    to mkdir over a file (fail with a raw IOException) or — worse — proceed; this
    test pins the clear, specific rejection."""
    # A real file under the OS temp dir, outside the repo.
    fd, file_path = tempfile.mkstemp(prefix="edt_export_e2e_notdir_", suffix=".txt")
    os.close(fd)
    try:
        r = export_call({
            "projectName": PROJECT,
            "outputPath": rooted(file_path),
        })
        e = assert_error(r, "outputPath is an existing file")
        # The message must carry the distinctive 'not a directory' diagnostic. It is
        # delimiter-free, so it survives the JSON HTML-escaping of the path. The
        # absolute path itself is awkward to match through escaping, so the stable
        # diagnostic phrase is the robust signal.
        # AUDIT: the message states the problem ('exists but is not a directory')
        # but offers no fix ('pass a directory path or a new path') -> suggests=[].
        # Fix-card: make this guard suggest passing a directory/new path.
        assert_error_quality(e, names=["not a directory"], suggests=[],
                             ctx="file-as-outputPath rejection names the path-shape problem")
        assert_no_diff("a rejected (bad-path) call must not touch the project on disk")
    finally:
        os.remove(file_path)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_nonexistent_project_is_named_before_cli_api():
    """A well-formed call but a project that does NOT exist. execute() resolves the
    project before the CLI API (#683), so the refusal is the standard value-naming
    'Project not found: <name>. Use list_projects ...' whether or not the API is
    installed - never the CLI API's 'Export failed: <CliApiException>', which the
    tool logs at ERROR with a stack.

    The refusal comes before outputPath is created, so a not-yet-existing outputPath
    stays absent, and TestConfiguration is untouched."""
    bad = "NoSuchProject_ZZZ_e2e"
    parent = tempfile.mkdtemp(prefix="edt_export_e2e_")
    out_dir = os.path.join(parent, "out")
    try:
        r = export_call({
            "projectName": bad,
            "outputPath": rooted(out_dir),
        })
        e = assert_error(r, "non-existent project")
        assert "Export failed" not in e,             f"an unknown project must be refused before the CLI API, got: {e}"
        assert_error_quality(e, names=[bad], suggests=["list_projects"],
                             ctx="unknown project is named and points at list_projects")
        assert not os.path.exists(out_dir),             "a refused export (bad project) must not create outputPath"
        assert_no_diff("a failed export must not touch the source project on disk")
    finally:
        shutil.rmtree(parent, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_blank_project_name_rejected_by_required_guard():
    """Boundary: projectName present but the EMPTY string. requireArgument treats
    '' as missing (value == null || value.isEmpty()), so it must hit the same
    'projectName is required' guard rather than slipping through to an export of
    some default/blank project (which would be a silent-success bug)."""
    out_dir = tempfile.mkdtemp(prefix="edt_export_e2e_")
    try:
        r = export_call({
            "projectName": "",
            "outputPath": rooted(out_dir),
        })
        e = assert_error(r, "empty-string projectName")
        # AUDIT: an empty value is reported through the same 'projectName is required'
        # guard; it does not distinguish 'blank' from 'omitted' and offers no next
        # step -> suggests=[]. Fix-card: actionable required-arg guard.
        assert_error_quality(e, names=["projectName"], suggests=[],
                             ctx="empty-string projectName rejected by the required-arg guard")
        assert not _has_xml_output(out_dir), \
            "a blank projectName must not export anything"
        assert_no_diff("a rejected call must not touch the project on disk")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)


# ──────────────────────────────────────────────────────────────────────────────
# DESIGNER-XML CONTENT for form writes (issue #138 acceptance pipeline)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="export_configuration_to_xml", kind="write-metadata")
def test_designer_xml_carries_form_command_action_and_bar_button():
    """The #138 reporter's pipeline end-to-end: create a form command + its Action
    handler + a button in the AutoCommandBar via create_metadata, export the
    configuration to Designer XML, then assert the EXPORTED Ext form XML (the
    platform's model->Designer-XML mapping, which the .form-level e2e cannot see):
      * <Action>Proc</Action> inside the new <Command> block,
      * the new <Button> nested INSIDE the <AutoCommandBar> block,
      * no <Enabled>false</Enabled> anywhere in the form (issue #138 bug 3).
    API absent -> the documented not-installed sentinel branch (no XML to assert).
    kind=write-metadata -> the orchestrator resets the model after the test.
    """
    from harness import wait_for_project_ready
    cmd, proc, btn = "XBarCmd", "XBarActProc", "XBarBtn"
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Command." + cmd})
    assert_ok(r, "seed form command")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT,
        "fqn": "Catalog.Catalog.Form.ItemForm.Command.%s.Handler.Action" % cmd,
        "properties": [{"name": "procedure", "value": proc}]})
    assert_ok(r, "seed the command's Action handler")
    wait_for_project_ready()
    r = call("create_metadata", {
        "projectName": PROJECT, "fqn": "Catalog.Catalog.Form.ItemForm.Button." + btn,
        "properties": [{"name": "command", "value": cmd},
                       {"name": "parent", "value": "AutoCommandBar"}]})
    assert_ok(r, "seed a button inside the AutoCommandBar")
    wait_for_project_ready()

    out_dir = tempfile.mkdtemp(prefix="edt_export_e2e_form_")
    try:
        args = {"projectName": PROJECT, "outputPath": rooted(out_dir)}
        r = export_call(args)
        for _ in range(8):
            if not r.is_error or not _is_transient_teardown_race(r.error_text()):
                break
            time.sleep(3)
            r = export_call(args)
        if r.is_error:
            assert_contains(r.error_text(), _API_ABSENT_MARKER,
                            "an error here must be the not-installed API sentinel")
            return
        assert_ok(r, "export the configuration with the seeded form content")
        # Locate the exported Designer XML of the form (DumpConfigToFiles layout:
        # Catalogs/Catalog/Forms/ItemForm/Ext/Form.xml — found by content, not path,
        # to stay robust to layout drift).
        form_xml = None
        for root_dir, _dirs, files in os.walk(out_dir):
            for f in files:
                if not f.lower().endswith(".xml"):
                    continue
                p = os.path.join(root_dir, f)
                with open(p, encoding="utf-8-sig", errors="replace") as fh:
                    text = fh.read()
                if btn in text and cmd in text:
                    form_xml = (p, text)
                    break
            if form_xml:
                break
        assert form_xml is not None, \
            "no exported XML file carries the seeded command+button (export incomplete?)"
        path, text = form_xml
        # Bug 1: the command's Action binding survives the Designer-XML mapping.
        assert "<Action>%s</Action>" % proc in text, \
            "the exported <Command> must carry <Action>%s</Action> (got file %s)" % (proc, path)
        # Bug 2: the button is nested INSIDE the AutoCommandBar block (the Designer-XML tag carries
        # name/id attributes, so match the open tag WITHOUT the closing bracket).
        bar_start = text.find("<AutoCommandBar")
        bar_end = text.find("</AutoCommandBar>")
        assert bar_start != -1 and bar_end > bar_start, \
            "the exported form must have an <AutoCommandBar> block: %s" % path
        assert bar_start < text.find(btn) < bar_end, \
            "the new button must serialize INSIDE <AutoCommandBar>, not at the form root"
        # Bug 3: nothing in this form exports disabled (the fixture form is fully
        # enabled; the only new items are ours).
        assert "<Enabled>false</Enabled>" not in text, \
            "a created item must not export <Enabled>false</Enabled>: %s" % path
        # NB: no assert_no_diff here - this test deliberately SEEDS form members (the fixture
        # diff is the seeded content; kind=write-metadata resets it). The export-to-external-dir
        # non-mutation contract is covered by the read-only export tests above.
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_zero_wait_export_job_round_trip_writes_root_and_catalog():
    """Require pending -> get_job_status -> done, with immediate structural XML read-back."""
    from harness import follow_pending, E2ECallTimeout
    import xml.etree.ElementTree as ET
    for attempt in range(1, 6):
        out_dir = tempfile.mkdtemp(prefix="edt_export_job_e2e_")
        settled = False
        try:
            initial = call("export_configuration_to_xml", {
                "projectName": PROJECT, "outputPath": rooted(out_dir), "waitSeconds": 0,
            })
            terminal = follow_pending(initial, "zero-wait export round-trip")
            settled = '"mutationOutcomeUnknown":true' not in terminal.text.replace(" ", "")
            if not settled:
                raise E2ECallTimeout("Export completion is unknown; preserve outputPath: " + terminal.text)
            assert_ok(terminal, "fixture export must complete, not an API-absent sentinel")
            assert_contains(terminal.text, "status: success", "terminal domain success")
            assert_contains(terminal.text, "project: " + PROJECT, "terminal project identity")
            assert _front_matter_output_path(terminal.text) == rooted(out_dir), "terminal destination"
            assert_not_contains(terminal.text, out_dir, "the job result must not print the absolute folder")
            # No MCP call between terminal result and these structural byte checks.
            for relative, element in [("Configuration.xml", "Configuration"),
                                      ("Catalogs/Catalog.xml", "Catalog")]:
                path = os.path.join(out_dir, relative)
                assert os.path.isfile(path), "terminal export must write " + relative
                root = ET.parse(path).getroot()
                assert any(node.tag.rsplit("}", 1)[-1] == element for node in root.iter()), relative
            pending = "\nstatus: running\n" in initial.text and "\njobId: " in initial.text
            print("export round-trip attempt=%d/5 observed=%s" % (
                attempt, "pending -> get_job_status -> done" if pending else "inline (retry required)"))
            assert_no_diff("export must not modify the source fixture")
            if pending:
                assert_contains(initial.text, "get_job_status", "polling hint")
                assert_contains(initial.text, "export_configuration_to_xml", "owner")
                return
        finally:
            if settled:
                shutil.rmtree(out_dir, ignore_errors=True)
    raise AssertionError("export completed inline on all 5 attempts; no pending/jobId round-trip was observed")


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_invalid_wait_seconds_refuses_before_writing():
    # Out of range: the tool names the accepted range. Wrongly typed: the schema validator refuses
    # before the tool runs and names the parameter (as in test_revalidate_objects).
    for bad in (-1, 46, 0.5, True, "invalid"):
        out_dir = tempfile.mkdtemp(prefix="edt_export_badwait_e2e_")
        try:
            r = export_call({"projectName": PROJECT, "outputPath": rooted(out_dir), "waitSeconds": bad})
            error = assert_error(r, "invalid export waitSeconds")
            if isinstance(bad, int) and not isinstance(bad, bool):
                assert_error_quality(error, names=["waitSeconds", str(bad)], suggests=["0", "45"])
            else:
                assert_error_quality(error, names=["waitSeconds"],
                                     ctx="wrongly typed wait names the parameter")
            assert not os.listdir(out_dir), "invalid waitSeconds must not write anything"
            assert_no_diff("invalid waitSeconds must not change the source fixture")
        finally:
            if export_output_settled(out_dir):
                shutil.rmtree(out_dir, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_populated_destination_is_completely_replaced():
    """A fresh dump replaces a pure previous export (root plus a metadata-type folder the new dump does not
    write, plus a Finder .DS_Store), with no obsolete files from the previous export."""
    import xml.etree.ElementTree as ET
    parent = tempfile.mkdtemp(prefix="edt_export_populated_e2e_")
    out_dir = os.path.join(parent, "out")
    os.mkdir(out_dir)
    try:
        with open(os.path.join(out_dir, "Configuration.xml"), "wb") as fh:
            fh.write(b"<OldConfiguration/>")
        # Bots is an XML export folder name the fixture configuration does not export.
        os.mkdir(os.path.join(out_dir, "Bots"))
        with open(os.path.join(out_dir, "Bots", "OldBot.xml"), "wb") as fh:
            fh.write(b"old child")
        # OS file-manager metadata is replaceable despite the hidden-entry rule.
        with open(os.path.join(out_dir, ".DS_Store"), "wb") as fh:
            fh.write(b"finder metadata")
        r = export_call({"projectName": PROJECT, "outputPath": rooted(out_dir)})
        assert_ok(r, "replace a populated export destination")
        assert_contains(r.text, "status: success", "terminal export success")
        # Read immediately after completion, before another MCP call can mask an early return.
        for relative, element in [("Configuration.xml", "Configuration"),
                                  ("Catalogs/Catalog.xml", "Catalog")]:
            path = os.path.join(out_dir, relative)
            assert os.path.isfile(path), "replacement export must write " + relative
            root = ET.parse(path).getroot()
            assert any(node.tag.rsplit("}", 1)[-1] == element for node in root.iter()), relative
        assert not os.path.exists(os.path.join(out_dir, "Bots")), "old children must not survive"
        assert not os.path.exists(os.path.join(out_dir, ".DS_Store")), "OS metadata of the old export is replaced"
        assert os.listdir(parent) == ["out"], "publication must clean staging and the retired export"
        assert_no_diff("replacing an external dump must not modify the source fixture")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(parent, ignore_errors=True)


def _tree_snapshot(root):
    """Every path under root with its bytes (directories as None), for a byte-identical comparison."""
    snapshot = {}
    for current, dirs, files in os.walk(root):
        for name in dirs:
            snapshot[os.path.relpath(os.path.join(current, name), root)] = None
        for name in files:
            path = os.path.join(current, name)
            with open(path, "rb") as fh:
                snapshot[os.path.relpath(path, root)] = fh.read()
    return snapshot


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_foreign_destination_content_refuses_publication_and_stays_intact():
    """A destination holding non-export entries (README.txt, a .git directory) beside a previous export is
    never replaced: the export is refused as a settled error and the old content stays byte-identical."""
    parent = tempfile.mkdtemp(prefix="edt_export_foreign_e2e_")
    out_dir = os.path.join(parent, "out")
    os.mkdir(out_dir)
    try:
        with open(os.path.join(out_dir, "Configuration.xml"), "wb") as fh:
            fh.write(b"<OldConfiguration/>")
        with open(os.path.join(out_dir, "README.txt"), "wb") as fh:
            fh.write(b"repository readme")
        os.makedirs(os.path.join(out_dir, ".git", "refs"))
        with open(os.path.join(out_dir, ".git", "HEAD"), "wb") as fh:
            fh.write(b"ref: refs/heads/main")
        before = _tree_snapshot(out_dir)
        for attempt in range(3):
            r = export_call({"projectName": PROJECT, "outputPath": rooted(out_dir)})
            error = assert_error(r, "export over a destination with foreign content")
            if _API_ABSENT_MARKER in error:
                assert_error_quality(error, names=["IExportConfigurationFilesApi"],
                                     ctx="API-absent sentinel")
                return
            if not _is_transient_teardown_race(error) or attempt == 2:
                break
            time.sleep(3)
        assert_contains(error, "not part of a 1C XML export", "foreign-content refusal")
        assert_contains(error, ".git", "names the hidden entry")
        assert_contains(error, "README.txt", "names the foreign file")
        assert "mutationOutcomeUnknown" not in r.text, "a refusal with known state must be settled: " + r.text
        # The refusal names the destination by its root, never the absolute folder.
        assert_error_quality(error, names=[rooted(out_dir).replace("/", os.sep)],
                             suggests=["empty or new directory"],
                             ctx="foreign-content refusal names the path and the fix")
        assert_not_contains(error, out_dir, "the refusal must not print the absolute folder")
        assert _tree_snapshot(out_dir) == before, "the destination must stay byte-identical"
        assert os.listdir(parent) == ["out"], "refusal must discard staging and leave no retired directory"
        assert_no_diff("a refused export must not modify the source fixture")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(parent, ignore_errors=True)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_export_named_folders_without_root_refuse_publication_and_stay_intact():
    """Folders that merely carry 1C type names (Documents/, Reports/) without a regular top-level
    Configuration.xml are not a previous export: the export is refused and the content stays byte-identical."""
    parent = tempfile.mkdtemp(prefix="edt_export_noroot_e2e_")
    out_dir = os.path.join(parent, "out")
    os.mkdir(out_dir)
    try:
        for folder, name, data in [("Documents", "taxes.txt", b"personal"), ("Reports", "q1.txt", b"report")]:
            os.mkdir(os.path.join(out_dir, folder))
            with open(os.path.join(out_dir, folder, name), "wb") as fh:
                fh.write(data)
        before = _tree_snapshot(out_dir)
        for attempt in range(3):
            r = export_call({"projectName": PROJECT, "outputPath": rooted(out_dir)})
            error = assert_error(r, "export over export-named folders without Configuration.xml")
            if _API_ABSENT_MARKER in error:
                assert_error_quality(error, names=["IExportConfigurationFilesApi"],
                                     ctx="API-absent sentinel")
                return
            if not _is_transient_teardown_race(error) or attempt == 2:
                break
            time.sleep(3)
        assert_contains(error, "no regular top-level Configuration.xml", "not-a-previous-export refusal")
        assert "mutationOutcomeUnknown" not in r.text, "a refusal with known state must be settled: " + r.text
        # The refusal names the destination by its root, never the absolute folder.
        assert_error_quality(error, names=[rooted(out_dir).replace("/", os.sep)],
                             suggests=["empty or new directory"],
                             ctx="not-a-previous-export refusal names the path and the fix")
        assert_not_contains(error, out_dir, "the refusal must not print the absolute folder")
        assert _tree_snapshot(out_dir) == before, "the destination must stay byte-identical"
        assert os.listdir(parent) == ["out"], "refusal must discard staging and leave no retired directory"
        assert_no_diff("a refused export must not modify the source fixture")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(parent, ignore_errors=True)


# ──────────────────────────────────────────────────────────────────────────────
# EXTERNAL-OBJECTS PROJECTS (issue #1210): roots come from the project's model
# ──────────────────────────────────────────────────────────────────────────────
# The committed ExternalObjects fixture holds exactly these two objects.
_EXT_FIXTURE_ROOTS = [("ExternalDataProcessors/ExtProc.xml", "ExternalDataProcessor"),
                      ("ExternalReports/ExtReport.xml", "ExternalReport")]
_EMPTY_EXT_PROJECT = "ExportExtObjEmpty_e2e"


def _export_retrying_teardown_race(arguments, ctx):
    """export_call, retried only on the known cross-test orchestrator teardown race."""
    for attempt in range(3):
        r = export_call(arguments)
        if not r.is_error or not _is_transient_teardown_race(r.error_text()) or attempt == 2:
            return r
        time.sleep(3)
    return r


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_external_objects_project_exports_every_model_root_without_configuration_xml():
    """An external-objects project exports one root XML per object of its model into a new
    directory; success lists exactly those roots and no Configuration.xml is written or demanded."""
    import xml.etree.ElementTree as ET
    parent = tempfile.mkdtemp(prefix="edt_export_extobj_e2e_")
    out_dir = os.path.join(parent, "out")
    try:
        r = _export_retrying_teardown_race({"projectName": EXT_OBJECTS_PROJECT, "outputPath": rooted(out_dir)},
                                           "external-objects export")
        if r.is_error and _API_ABSENT_MARKER in r.error_text():
            assert_error_quality(r.error_text(), names=["IExportConfigurationFilesApi"], ctx="API-absent sentinel")
            return
        assert_ok(r, "external-objects export must succeed without Configuration.xml")
        assert_contains(r.text, "status: success", "domain success")
        assert_contains(r.text, "project: " + EXT_OBJECTS_PROJECT, "project identity")
        assert_contains(r.text, "- Root files: " + ", ".join(rel for rel, _ in _EXT_FIXTURE_ROOTS),
                        "success names exactly the model's roots")
        assert not os.path.exists(os.path.join(out_dir, "Configuration.xml")), \
            "an external-objects export has no Configuration.xml"
        for relative, element in _EXT_FIXTURE_ROOTS:
            path = os.path.join(out_dir, *relative.split("/"))
            assert os.path.isfile(path), "export must write " + relative
            root = ET.parse(path).getroot()
            assert any(node.tag.rsplit("}", 1)[-1] == element for node in root.iter()), relative
        assert os.listdir(parent) == ["out"], "success must leave no staging or retired directory"
        assert_no_diff_rel(EXT_OBJECTS_REL, "export must not modify the external-objects fixture")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(parent, ignore_errors=True)


def _remove_project(name, verify=False):
    """Idempotent removal of the runtime-created project; verify waits for list_projects to drop it."""
    call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
    if not verify:
        return
    deadline = time.time() + 60
    while time.time() < deadline:
        listed = call("list_projects", {})
        if not listed.is_error and (listed.text or "").strip() and name not in listed.text:
            return
        time.sleep(1)
        call("delete_project", {"projectName": name, "deleteContent": True, "confirm": True})
    raise AssertionError("a leftover project %r could not be removed" % name)


@e2e_test(tool="export_configuration_to_xml", kind="action")
def test_external_objects_project_without_objects_is_refused_before_handoff():
    """A fresh external-objects project holds no object, so no root can prove an export: the tool refuses
    before EDT handoff, names create_metadata, and creates neither outputPath nor staging."""
    _remove_project(_EMPTY_EXT_PROJECT, verify=True)
    parent = tempfile.mkdtemp(prefix="edt_export_extobj_empty_e2e_")
    out_dir = os.path.join(parent, "out")
    try:
        assert_ok(call("create_project", {"projectKind": "externalObjects", "name": _EMPTY_EXT_PROJECT}),
                  "seed an empty external-objects project")
        wait_for_project_ready()
        r = export_call({"projectName": _EMPTY_EXT_PROJECT, "outputPath": rooted(out_dir)})
        error = assert_error(r, "export of an external-objects project without objects")
        assert_contains(error, "holds no external data processors or reports", "empty-project refusal")
        assert_error_quality(error, names=[_EMPTY_EXT_PROJECT], suggests=["create_metadata"],
                             ctx="empty-project refusal names the project and the fix")
        assert "mutationOutcomeUnknown" not in r.text, "a refusal before handoff is settled: " + r.text
        assert os.listdir(parent) == [], "a refusal before handoff creates neither outputPath nor staging"
        assert_no_diff("exporting another project must not modify the source fixture")
    finally:
        if export_output_settled(out_dir):
            shutil.rmtree(parent, ignore_errors=True)
        _remove_project(_EMPTY_EXT_PROJECT)
