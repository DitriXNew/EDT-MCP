"""
e2e tests for get_form_screenshot (kind: read).

WHAT THE TOOL DOES
  Renders a managed form's WYSIWYG editor to a PNG and returns it as an IMAGE
  response. With `fqn` it opens+activates the form editor by metadata FQN,
  then captures it; with no `fqn` it captures whatever form editor is active.
  Source: GetFormScreenshotTool.java (capture in utils/EditorScreenshotHelper.java,
  the form resolved through the model in utils/FormEditorAddress.java).

WIRE SHAPE (why this file reads r.raw, not r.text/r.structured)
  getResponseType() == IMAGE. The MCP layer (McpProtocolHandler) delivers the two
  outcomes on DIFFERENT channels:
    * SUCCESS  -> buildToolCallResourceBlobResponse -> ToolCallResult.resourceBlob:
                  content[0] = {"type":"resource",
                                "resource":{"uri","mimeType":"image/png","blob":<base64>}}.
                  There is NO `text` and NO `structuredContent`, so the harness
                  Result exposes the PNG ONLY at
                  r.raw["result"]["content"][0]["resource"]["blob"].
                  r.is_error == False, r.text == "", r.structured is None.
    * FAILURE  -> any ToolResult.error(...).toJson() ({"success":false,"error":...})
                  is detected by isJsonErrorPayload and diverted to
                  buildToolCallJsonResponse -> isError:true. So r.is_error == True
                  and r.error_text() returns the "error" string -> consumable by
                  assert_error / assert_error_quality.

RENDER DEPENDENCY
  EDT 2027.1 on Windows must return a PNG in both render modes; on Linux/macOS it must refuse.
  EDT 2026.2 native buffered captures must return PNG, except on a Linux/macOS host whose virtual
  display gives EDT nothing to buffer.

  Read-only w.r.t. model + disk (it only opens/activates an editor and reads
  pixels), so every test ends with assert_no_diff().

REAL error paths exercised by the negative matrix (source-exact messages):
  execute():
    - fqn set + projectName missing -> "projectName is required when fqn is specified"
    - no fqn + an undeclared argument (the retired formPath) -> "Unknown argument ..."
  FormEditorAddress.resolve():
    - not a form shape (wrong part count, wrong forms keyword, a 2-part non-CommonForm)
        -> "'<fqn>' is not a form FQN. Address a form as ..."
    - project missing -> "Project not found: <projectName>"
    - no such form in the model -> "Common form '<Name>' not found. Use get_metadata_objects ..."

FIXTURE TRUTH (TestConfiguration, English Names)
  CommonForm "Form" exists on disk at src/CommonForms/Form/Form.form, so the FQN
  "CommonForm.Form" resolves to a real, existing form file (confirmed by glob).
  It has a Pages group "Pages" with the pages PageMain (label "Main page") and
  PageExtra (label ExtraPageLabel, a longer line), so the two pages render
  differently and a showElement switch that does nothing is visible.
  Catalog "Catalog" exists but is the WRONG KIND for a 2-part form FQN.
"""

import os

from harness import (
    needs_form_editor,
    skip_without_form_editor,
    buffered_form_render_at_startup,
    native_form_layout_render_mode,
    png_colours,
    E2ESkip,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_no_diff,
    e2e_test,
    PROJECT,
    _post,
)

# CI and the stands opt the server in to get_form_screenshot before boot, so the rest of this
# module can exercise it. Set EDT_MCP_FORM_SCREENSHOT_DEFAULT_E2E=1 only against a server whose
# Tools preferences are the shipped defaults: then the default-off contract below runs and the
# opt-in check skips (run it with --filter test_screenshot_is_disabled_by_default).
SCREENSHOT_DEFAULT_SERVER = os.environ.get("EDT_MCP_FORM_SCREENSHOT_DEFAULT_E2E", "").strip() not in (
    "", "0", "false", "no")


def _advertised_tools():
    raw = _post("tools/list", {})
    return set(t["name"] for t in (raw.get("result", {}).get("tools", []) or []))


@e2e_test(tool="get_form_screenshot", kind="read")
def test_screenshot_is_disabled_by_default_and_refused():
    """A default server must NOT advertise get_form_screenshot, and must refuse to run it.

    Mutation check: a wrong default, a migration that skipped the stored list, or a
    "Restore Defaults" that clears the disabled set would put back a tool whose launch flag
    turns the human's form designer into a grey rectangle for the whole session.
    """
    if not SCREENSHOT_DEFAULT_SERVER:
        raise E2ESkip("this server has get_form_screenshot ENABLED on purpose (CI and the stands "
                      "opt in); set EDT_MCP_FORM_SCREENSHOT_DEFAULT_E2E=1 against a server with "
                      "default Tools preferences to assert the default-off contract")

    # Reveal the forms toolset first, so an absence below is the disabled set and not
    # progressive disclosure hiding the tool.
    assert_ok(call("enable_toolset", {"toolsets": ["forms"]}), "reveal forms before listing")
    if "get_form_screenshot" in _advertised_tools():
        raise AssertionError(
            "get_form_screenshot must be DISABLED by default: it appeared in tools/list.")

    # The shared disabled-tool path answers with TEXT flagged isError and no structured payload.
    r = call("get_form_screenshot", {"projectName": PROJECT, "fqn": "CommonForm.Form"})
    expected = "Tool 'get_form_screenshot' is disabled by the user"
    if expected not in (r.text or ""):
        raise AssertionError(
            "a disabled tool must answer with the shared disabled-path message %r, got: %r"
            % (expected, (r.text or "")[:300]))
    if not r.is_error:
        raise AssertionError(
            "a disabled tool must answer with isError:true, got a success: %r" % (r.text or "")[:300])
    if r.structured or _blob(r):
        raise AssertionError(
            "the disabled path carries no structured payload or image - anything here means the "
            "tool RAN: %r" % (r.structured or "<image blob>"))

    assert_no_diff("a refused call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_screenshot_is_explicitly_enabled_and_advertises_the_session_warning():
    """CI opts in before boot; stands must enable the tool in the Tools preferences.

    This is a failure if setup forgot the opt-in, so screenshot coverage cannot silently
    become disabled-tool skips. A default server's omission is pinned by
    test_screenshot_is_disabled_by_default_and_refused (opt-in by environment) and by
    FormScreenshotVisibilityTest.
    """
    if SCREENSHOT_DEFAULT_SERVER:
        raise E2ESkip("EDT_MCP_FORM_SCREENSHOT_DEFAULT_E2E is set: this server keeps the default "
                      "Tools preferences, so get_form_screenshot is off by design")
    assert_ok(call("enable_toolset", {"toolsets": ["forms"]}), "reveal forms for screenshot checks")
    raw = _post("tools/list", {})
    tools = (raw.get("result") or {}).get("tools") or []
    entry = next((tool for tool in tools if tool.get("name") == "get_form_screenshot"), None)
    assert entry is not None, (
        "Enable get_form_screenshot in Window > Preferences > MCP Server > Tools before "
        "running screenshot e2e; CI seeds this explicit opt-in before EDT boots")
    description = entry.get("description", "")
    for clause in ("EDT 2027.1 needs no flag", "Windows only", "EDT 2026.2", "ATTENTION", "disabled by default", "-DnativeFormBufferedLayoutRender=true",
                   "1cedt.ini", "grey rectangle", "EDT behaviour", "whole session", "restart",
                   "get_tool_guide('get_form_screenshot')"):
        assert clause in description, "screenshot description lost %r: %s" % (clause, description)
    assert_no_diff("listing the explicitly enabled screenshot tool is read-only")


def _reads_preview():
    """EDT 2027.1: the image comes from the editor's preview, which the tool reads on Windows only.
    The suite shares the fixture folder with the server, so this process runs on the server's system."""
    return buffered_form_render_at_startup() is None


def _assert_windows_only(result):
    error = assert_error(result, "EDT 2027.1 outside Windows")
    assert "on Windows only" in error and "get_form_layout_snapshot" in error, error
    assert "nativeFormBufferedLayoutRender" not in error, error
    assert not _blob(result), "a refusal must carry no image"


def _virtual_display_refusal(result):
    """EDT 2026.2 on Linux/macOS buffers without a flag, but a virtual display (CI's xvfb)
    still yields no image. Only the advice given on those hosts is accepted, so a Windows
    host that reports the buffer on must really capture."""
    return os.name != "nt" and result.is_error and _NO_DISPLAY_IMAGE in result.error_text() \
        and any(s in result.error_text() for s in _RENDER_UNAVAILABLE_SENTINELS)


def _assert_capture(result):
    buffered = buffered_form_render_at_startup()
    if buffered is None and os.name == "nt":
        _form_image(result, "form preview capture")
    elif buffered is None:
        _assert_windows_only(result)
    elif _virtual_display_refusal(result):
        return
    elif buffered == "on" and native_form_layout_render_mode() == "on":
        _png(result, "native buffered form capture")
    elif result.is_error:
        assert any(s in result.error_text() for s in _RENDER_UNAVAILABLE_SENTINELS), result.error_text()
    else:
        _png(result, "form capture")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_screenshot_preserves_startup_modes_and_requested_properties():
    """An attempted capture may return a render sentinel; it must never change JVM flags."""
    before = call("get_server_status", {})
    assert_ok(before, "render flags before capture")
    before_flags = before.structured["formRenderFlags"]
    r = call("get_form_screenshot", {"projectName": PROJECT, "fqn": "CommonForm.Form"})
    after = call("get_server_status", {})
    assert_ok(after, "render flags after capture")
    assert after.structured["formRenderFlags"] == before_flags, (
        "get_form_screenshot changed EDT's startup modes or requested JVM properties")
    assert all("forcedAtRuntime" not in state for state in before_flags.values()), before_flags
    assert_no_diff("capturing a form must not touch project files")
    # The flags hold without the editor; only the capture itself needs it.
    skip_without_form_editor("get_form_screenshot", r)
    _assert_capture(r)


# The PNG signature, base64-encoded, always begins with "iVBOR" (bytes 89 50 4E 47).
# A genuine screenshot blob must start with this; a stub/garbage blob would not.
_PNG_B64_PREFIX = "iVBOR"

# Documented CLEAN sentinels for a render-unavailable outcome (missing JVM flag,
# cold index, hidden control). These are EXPECTED, not failures of the tool — the
# happy path accepts them as the valid alternative to a real image.
_RENDER_UNAVAILABLE_SENTINELS = (
    "Form image data is not available",
    "WYSIWYG viewer is not available",
    "WYSIWYG page is not available",
)

# Only the capture-failure advice of a non-Windows host says this.
_NO_DISPLAY_IMAGE = "ensure EDT has a working display"


def _blob(result):
    """Extract the IMAGE resource blob from the raw JSON-RPC response, or None.

    The harness Result has no first-class accessor for a resourceBlob (it surfaces
    only .text/.structured), so we read the documented wire location directly from
    the public .raw attribute. Returns the base64 string, or None if absent."""
    res = result.raw.get("result") if isinstance(result.raw, dict) else None
    if not isinstance(res, dict):
        return None
    content = res.get("content") or []
    if content and isinstance(content[0], dict):
        resource = content[0].get("resource")
        if isinstance(resource, dict):
            return resource.get("blob")
    return None


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATH (render-dependent — assert the REAL observed contract)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_form_screenshot", kind="read")
@needs_form_editor
def test_capture_commonform_real_image_or_clean_render_sentinel():
    """Only legacy configurations without a usable image prerequisite may return a render sentinel."""
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
    })

    _assert_capture(r)
    assert_no_diff("a screenshot read must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
@needs_form_editor
def test_show_element_unknown_name_names_the_form_and_lists_its_pages():
    """An unknown showElement fails fast, before the render gate: opening the editor and
    resolving the name need no image and no particular render mode, so only an editor that
    cannot open (a host without its library, #1668) excuses a missing not-found. The error names the value and the searched form and lists
    the form's pages, so the caller needs no second call."""
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "showElement": "NoSuchElementXyz",
    })
    err = assert_error(r, "unknown showElement")
    assert "'NoSuchElementXyz' was not found in form 'CommonForm.Form'" in err, (
        "the not-found error must name the value and the searched form; got: %r" % (err[:400]))
    assert "Its pages: PageMain, PageExtra." in err, (
        "the not-found error must list the form's pages; got: %r" % (err[:400]))
    assert_error_quality(
        err,
        names=["NoSuchElementXyz"],
        suggests=["get_metadata_details"],
        ctx="unknown showElement names the value and the tool listing every element",
    )
    assert_no_diff("a screenshot read must not touch the project on disk")


def _png(result, ctx):
    """The PNG blob of a successful capture; fails the test on an error or a non-PNG blob."""
    assert not result.is_error, "[%s] must capture; got: %r" % (ctx, result.error_text()[:300])
    blob = _blob(result)
    assert blob and blob.startswith(_PNG_B64_PREFIX), (
        "[%s] must return a real PNG; got prefix %r" % (ctx, (blob or "")[:16]))
    return blob


def _form_image(result, ctx):
    """The PNG blob of a capture that shows a painted form: text and controls, not one flat colour."""
    blob = _png(result, ctx)
    colours = png_colours(blob)
    total = sum(colours.values())
    painted = total - colours.most_common(1)[0][1]
    assert len(colours) >= 16 and painted * 200 >= total, (
        "[%s] the image is blank: %d colours, %d of %d pixels differ from the background"
        % (ctx, len(colours), painted, total))
    return blob


@e2e_test(tool="get_form_screenshot", kind="read")
@needs_form_editor
def test_show_element_switches_the_page_and_puts_the_editor_back():
    """showElement must really switch the page, and the editor must not stay on it.

    The prerequisites come from get_server_status, never from the tool's own failure:
      * EDT 2027.1 on Linux/macOS: a known name gets the Windows-only refusal.
      * EDT 2027.1 on Windows: every capture below MUST succeed in either render mode, and the
        capture afterwards must equal the baseline.
      * EDT 2026.2 Java render (-DnativeFormLayoutRender=false): a KNOWN name is refused with the
        restart advice - never a not-found, never the default page as success.
      * Native render with -DnativeFormBufferedLayoutRender reported OFF at startup: no
        form image exists on this install, so the test is skipped before any capture.
        A status that cannot be read fails the test instead.
      * Native render with the flag on, but the plain opening capture (no showElement)
        gets the virtual-display refusal (CI's xvfb): skipped.
      * Native render with the buffered image: every capture below MUST succeed. The form
        is opened, then everything runs on the ACTIVE editor (no fqn), so no capture
        reopens it and only the restore can bring it back:
          - showElement=OK (outside every Pages group) renders nothing: same image;
          - showElement=PageExtra differs from the baseline (a no-op switch fails here);
          - showElement=extrapagelabel (an element ON that page, case-insensitive)
            gives the same image as the page itself: same page, frame cleared both times;
          - the capture afterwards no longer shows PageExtra (a missing restore fails).

    Limit: no MCP tool can put a live editor on a user-clicked tab, so the editor here
    starts on its default page, and this test cannot tell a restore of the user's tab
    from a plain default-page render. The restore is best effort by EDT's design (it
    re-selects the editor's last selection; other Pages groups return to their default
    pages); FormPageSwitchTest pins its render sequence, not native pixels."""
    preview = _reads_preview()
    if preview and os.name != "nt":
        _assert_windows_only(call("get_form_screenshot", {
            "projectName": PROJECT, "fqn": "CommonForm.Form", "showElement": "ExtraPageLabel", "refresh": True,
        }))
        assert_no_diff("a refused screenshot must not change the form")
        return
    if not preview and native_form_layout_render_mode() == "off":
        r = call("get_form_screenshot", {
            "projectName": PROJECT,
            "fqn": "CommonForm.Form",
            "showElement": "ExtraPageLabel",
        })
        err = assert_error(r, "showElement in Java render mode")
        assert "showElement needs the native form render" in err and "'ExtraPageLabel'" in err, (
            "Java render mode must refuse a known showElement explicitly; got: %r" % err[:400])
        assert_no_diff("a screenshot read must not touch the project on disk")
        return

    if not preview and buffered_form_render_at_startup() == "off":
        raise E2ESkip("EDT started without -DnativeFormBufferedLayoutRender=true, so this "
                      "install produces no form image")

    opening = call("get_form_screenshot", {"projectName": PROJECT, "fqn": "CommonForm.Form"})
    if not preview and _virtual_display_refusal(opening):
        # The base capture, not showElement, is what is missing. Every capture after this one must succeed.
        raise E2ESkip("this install renders no form image even without showElement: %s"
                      % opening.error_text()[:160])
    image = _form_image if preview else _png
    image(opening, "opening capture")
    baseline = image(call("get_form_screenshot", {}), "baseline capture of the active editor")
    outside = image(call("get_form_screenshot", {"showElement": "OK"}), "showElement=OK")
    page = image(call("get_form_screenshot", {"showElement": "PageExtra"}), "showElement=PageExtra")
    element = image(call("get_form_screenshot", {"showElement": "extrapagelabel"}),
                    "showElement=extrapagelabel")
    after = image(call("get_form_screenshot", {}), "active-editor capture after showElement")

    assert outside == baseline, (
        "an element outside every Pages group is already visible: nothing may be re-rendered")
    assert page != baseline, "showElement=PageExtra returned the page the editor showed: nothing was switched"
    assert element == page, (
        "an element on PageExtra must give the same image as the page itself (same page, "
        "no selection frame); they differ")
    assert after != page, "after showElement the editor still shows PageExtra: it was not put back"
    assert not preview or after == baseline, "after showElement the editor does not show what it showed before"
    assert_no_diff("a screenshot read must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="write-metadata")
@needs_form_editor
def test_refresh_shows_an_edit_made_after_the_last_capture():
    """refresh=true must return the form as it is after the edit, not the picture rendered before it."""
    before = call("get_form_screenshot", {"projectName": PROJECT, "fqn": "CommonForm.Form"})
    _assert_capture(before)
    if before.is_error:
        raise E2ESkip("this install renders no form image: %s" % before.error_text()[:160])
    assert_ok(call("modify_metadata", {
        "projectName": PROJECT, "fqn": "CommonForm.Form.Decoration.MainPageLabel",
        "properties": [{"name": "title", "value": "Edited after the first capture", "language": "en"}],
    }), "edit the label on the first page")
    after = call("get_form_screenshot", {"refresh": True})
    _assert_capture(after)
    assert _png(after, "capture after the edit") != _png(before, "capture before the edit"), (
        "refresh=true returned the picture from before the edit")


@e2e_test(tool="get_form_screenshot", kind="read")
@needs_form_editor
def test_no_fqn_captures_active_or_clean_no_active_sentinel():
    """Boundary: omit fqn entirely. This is NOT an error condition — it is
    the 'capture the currently active form editor' mode. With nothing form-focused
    (the normal headless-CI state) the tool returns the CLEAN, actionable sentinel
    'No active form editor page found. Specify fqn ...'. If a form editor
    happens to be active it returns a real PNG blob. Either is a healthy contract;
    a crash or an opaque error is not.

    This documents WHY 'missing fqn' is not in the error matrix: the param is
    optional by design, and its absence selects a different valid mode.
    """
    r = call("get_form_screenshot", {})

    if r.is_error and "No active form editor page found" in r.error_text():
        assert "Specify fqn" in r.error_text(), r.error_text()
    else:
        _assert_capture(r)

    assert_no_diff("a screenshot read must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX (each targets a REAL execute()/openAndActivateForm error path)
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_form_screenshot", kind="read")
def test_fqn_without_projectname_errors_actionably():
    """Conditional-required violation: fqn supplied but projectName omitted.
    execute() short-circuits before any Display access ->
    "projectName is required when fqn is specified".

    This IS an actionable error: it names the missing param (projectName) AND the
    condition that requires it (fqn) — a self-contained fix instruction.
    """
    r = call("get_form_screenshot", {
        "fqn": "CommonForm.Form",
    })
    err = assert_error(r, "fqn set but projectName missing")
    assert_error_quality(
        err,
        names=["projectName"],
        suggests=["fqn"],
        ctx="conditional-required projectName names the param and the trigger",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Valid resolvable FQN shape, but the project does not exist ->
    "Project not found: <projectName>" (openAndActivateForm)."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("get_form_screenshot", {
        "projectName": bad,
        "fqn": "CommonForm.Form",
    })
    err = assert_error(r, "non-existent project")
    # "Project not found: <name>. Use list_projects to see available projects."
    # (via the shared ProjectContext.notFoundMessage) names the bad value AND
    # points at list_projects as the discovery next step -> genuinely actionable.
    assert_error_quality(
        err,
        names=[bad],
        suggests=["list_projects"],
        ctx="non-existent project names the bad value and points at list_projects",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_well_formed_fqn_of_a_missing_form_errors_clearly():
    """The FQN has the common-form shape but NO such form exists in the model ->
    "Common form '<Name>' not found. Use get_metadata_objects ...". Discriminates a
    missing form from an FQN that is not a form at all (next tests), and names no file."""
    bad_form = "NoSuchForm_ZZZ_e2e"
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm." + bad_form,
    })
    err = assert_error(r, "well-formed FQN but the form does not exist")
    assert_error_quality(
        err,
        names=[bad_form, "not found"],
        suggests=["get_metadata_objects"],
        ctx="a missing form names the value and the discovery tool",
    )
    for fragment in ("src/", "CommonForms/", "Form.form"):
        assert fragment not in err, "the refusal must not name a file (%r): %r" % (fragment, err[:300])
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_malformed_fqn_wrong_part_count_errors_actionably():
    """A 3-part FQN is neither the 2-part CommonForm shape nor the 4-part object
    shape -> "'<fqn>' is not a form FQN. Address a form as 'Type.Object.Form.FormName'
    ... or 'CommonForm.Name'".
    This error IS actionable: it states the two accepted formats verbatim."""
    bad_fqn = "Catalog.Catalog.ItemForm"  # missing the 'Form' segment -> 3 parts
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": bad_fqn,
    })
    err = assert_error(r, "malformed FQN (wrong part count)")
    # Names the bad value AND points at the correct shape ('CommonForm.' is part
    # of the documented expected format) -> genuinely actionable.
    assert_error_quality(
        err,
        names=[bad_fqn],
        suggests=["CommonForm."],
        ctx="unresolvable FQN names the value and the accepted formats",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_wrong_type_token_two_part_fqn_errors_actionably():
    """A 2-part FQN whose type token is NOT CommonForm (here Catalog.Catalog — a
    real object but the wrong KIND) -> the same "is not a form FQN" actionable error. Confirms the tool does not silently accept a catalog FQN as
    a form."""
    bad_fqn = "Catalog.Catalog"
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": bad_fqn,
    })
    err = assert_error(r, "wrong type token in 2-part FQN")
    assert_error_quality(
        err,
        names=[bad_fqn],
        suggests=["CommonForm."],
        ctx="wrong-kind 2-part FQN names the value and the accepted formats",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_bad_forms_keyword_four_part_fqn_errors_actionably():
    """A 4-part FQN whose 3rd segment is not an accepted forms keyword ->
    "is not a form FQN".
    Exercises the 4-part branch's keyword guard specifically (distinct from the
    part-count and type-token branches above).

    The forms keyword is shared with the create/modify FQN parsers
    (FormMemberAddress.isFormToken: Form / Forms + Russian equivalents,
    case-insensitive). Probe with a token NO parser accepts."""
    bad_fqn = "Catalog.Catalog.Pages.ItemForm"  # 'Pages' is not a forms keyword
    r = call("get_form_screenshot", {
        "projectName": PROJECT,
        "fqn": bad_fqn,
    })
    err = assert_error(r, "4-part FQN with wrong 'Forms' keyword")
    assert_error_quality(
        err,
        names=[bad_fqn],
        suggests=["CommonForm."],
        ctx="bad Forms keyword names the value and the accepted formats",
    )
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
def test_the_retired_form_path_is_refused_not_ignored():
    """Without fqn the call would capture whatever editor is active, so the retired formPath is
    refused as an unknown argument instead of being ignored."""
    r = call("get_form_screenshot", {"projectName": PROJECT, "formPath": "CommonForm.Form"})
    err = assert_error(r, "the retired formPath")
    assert_error_quality(err, names=["formPath"], suggests=["fqn"],
                         ctx="the refusal names the retired argument and the parameter to use")
    assert not _blob(r), "a refused call must carry no image"
    assert_no_diff("an invalid call must not touch the project on disk")


@e2e_test(tool="get_form_screenshot", kind="read")
@needs_form_editor
def test_russian_tokens_address_the_same_form():
    """Type tokens are bilingual: the Russian common-form token reaches the same form, so the outcome
    is the image or a render sentinel - never a resolution failure."""
    r = call("get_form_screenshot", {"projectName": PROJECT, "fqn": "ОбщаяФорма.Form"})
    _assert_capture(r)
    assert_no_diff("a screenshot read must not touch the project on disk")
