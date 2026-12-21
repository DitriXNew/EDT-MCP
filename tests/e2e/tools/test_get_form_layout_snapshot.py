"""
e2e tests for get_form_layout_snapshot (kind: read).

WHAT THE TOOL DOES
------------------
Returns a YAML snapshot of a 1C form's calculated WYSIWYG layout (element
bounds, types, display-affecting properties). It can open + activate a form by
its metadata FQN (fqn), or snapshot the currently active form editor.

CRITICAL CONTRACT FACTS (verified against the Java, not assumed)
----------------------------------------------------------------
1. ResponseType is **TEXT** (GetFormLayoutSnapshotTool.getResponseType()), and the
   body is a YAML document, NOT JSON and NOT structuredContent. So the payload is
   in ``r.text`` (``r.structured`` is None).

2. **Failures do NOT set isError.** Every error path in the tool returns
   ``FormLayoutSnapshotService.errorYaml(msg)`` -> a YAML document
   ``"success: false\nerror: <msg>\n"``. The protocol handler only flips isError
   when ``isJsonErrorPayload(result)`` is true, and that helper does
   ``JsonParser.parseString(result)`` — a *block* YAML map is NOT valid JSON, so it
   throws, isJsonErrorPayload returns false, and the response is delivered as a
   plain TEXT result with **isError:false** (McpProtocolHandler, case TEXT).
   => ``r.is_error`` is ALWAYS False for this tool, even on a validation error.
   => We therefore CANNOT use harness.assert_error()/assert_error (which key off
      is_error); a negative is detected by ``success: false`` + the ``error:`` line
      in ``r.text``. The bad value is still named there, so we still assert error
      QUALITY via the harness assert_error_quality() on the extracted message.
   # AUDIT (major): this tool reports ALL failures with isError:false. A
   #   schema-driven MCP client cannot machine-detect that a snapshot call failed
   #   (bad fqn, missing project, render unavailable all look "ok" at the
   #   protocol layer). Fix-card: route errorYaml failures through ToolResult.error
   #   (or declare ResponseType.YAML and emit a JSON-detectable error payload) so
   #   the wire isError flag reflects the failure.

3. Native rendering gives structural data. Java rendering must provide positive bounds.

Fixture truth (TestConfiguration, English Names):
  - CommonForm "Form" -> FQN "CommonForm.Form", resolved through the model.
  - Catalog "Catalog" has no form "NoSuchForm_e2e" -> "Catalog.Catalog.Form.X" is a
    real "not found" case.

Read tool -> every test ends with assert_no_diff(): opening/snapshotting a form must
never mutate the project tree on disk.
"""

import re

from harness import (
    native_form_layout_render_mode,
    buffered_form_render_at_startup,
    call,
    assert_ok,
    assert_error,
    assert_error_quality,
    assert_contains,
    assert_no_diff,
    e2e_test,
    PROJECT,
)


# ──────────────────────────────────────────────────────────────────────────────
# Local helpers (this tool's YAML-body error contract; see module docstring fact 2).
# These do NOT re-implement harness logic — they only adapt the YAML body so the
# shared assert_error_quality() can judge the message.
# ──────────────────────────────────────────────────────────────────────────────

# Argument-level failures: if a VALID call hits one of these, the tool mishandled
# good input -> that IS a bug and the happy path must fail.
_ARG_FAILURE_MARKERS = (
    "is not a form FQN",
    "not found on owner",
    "Common form '",
    "Project not found",
    "projectName is required",
    "Invalid mode",
)


def _yaml_error_message(text):
    """Extract the value of the YAML 'error:' key from an errorYaml() body.

    The body is produced by snakeyaml block dump, e.g.:
        success: false
        error: '''Bad'' is not a form FQN. Address a form as ...'
    Returns the message (quotes stripped) or "" if there is no error line."""
    for line in (text or "").splitlines():
        stripped = line.strip()
        if stripped.startswith("error:"):
            msg = stripped[len("error:"):].strip()
            if len(msg) >= 2 and msg[0] in "'\"" and msg[-1] == msg[0]:
                msg = msg[1:-1]
            # snakeyaml escapes a single quote inside a single-quoted scalar as ''.
            return msg.replace("''", "'")
    return ""


def _assert_is_failure(r, ctx):
    """This tool can't set isError (fact 2). A failure is 'success: false' in the
    YAML body. Assert that and return the extracted error message for quality checks."""
    # success:true must be ABSENT and success:false present -> unambiguous failure.
    assert "success: false" in (r.text or ""), \
        "[%s] expected a 'success: false' failure body, got:\n%s" % (ctx, (r.text or "")[:400])
    assert "success: true" not in (r.text or ""), \
        "[%s] failure body must not also claim success: true:\n%s" % (ctx, (r.text or "")[:400])
    msg = _yaml_error_message(r.text)
    assert msg, "[%s] failure body must carry a non-empty 'error:' message:\n%s" \
        % (ctx, (r.text or "")[:400])
    return msg


def _assert_zero_bounds_warning_is_a_real_diagnosis(body):
    """Require real Java bounds or the native diagnosis for the reported generation."""
    count = re.search(r"elementsWithBounds: (\d+)", body)
    assert count, body[:1000]
    if native_form_layout_render_mode() == "off":
        assert int(count.group(1)) > 0, body[:1000]
        return
    assert int(count.group(1)) == 0, body[:1000]
    if buffered_form_render_at_startup() is None:
        normalized = " ".join(body.split())
        for clause in ("EDT 2027.1 returns no per-element bounds", "will not help",
                       "form preferences", "get_metadata_details", "-DnativeFormLayoutRender=false"):
            assert clause in normalized, body[:1200]
        assert "get_form_screenshot" not in normalized and "nativeFormBuffered" not in normalized
        return

    # SnakeYAML may wrap the long warning at its configured width. Collapse only
    # whitespace so the semantic phrases stay strict without depending on wrapping.
    normalized = " ".join(body.split())
    assert "The form may not be fully rendered yet" not in normalized, (
        "the unconditional pre-#506 retry diagnosis must be gone in every render "
        "mode:\n%s" % body[:1200])

    for clause in ("does not produce Java-side per-element bounds in native render mode",
                   "structural rather than transient", "will not help", "get_metadata_details"):
        assert clause in normalized, body[:1200]
    assert "Retry the call" not in normalized and "Native render mode is off" not in normalized
    assert "effective native render mode could not be read" not in normalized


# ──────────────────────────────────────────────────────────────────────────────
# HAPPY PATHS
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_snapshot_common_form_returns_render_dependent_yaml():
    """Require a compact snapshot for the known form in either mode."""
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
    })
    # TEXT/YAML tool: the protocol layer reports success (isError stays false even on
    # the tool's own errors, fact 2). assert_ok only guards against a *protocol* error
    # (e.g. an exception escaping execute), which must not happen for a valid call.
    assert_ok(r, "snapshot CommonForm.Form")
    assert r.structured is None, \
        "TEXT tool must not populate structuredContent; got: %r" % (r.structured,)

    body = r.text or ""
    # A VALID call must never be rejected as an argument error.
    for marker in _ARG_FAILURE_MARKERS:
        assert marker not in body, (
            "a valid CommonForm.Form call must NOT fail with %r (the form exists); "
            "body:\n%s" % (marker, body[:500])
        )

    assert "success: true" in body, body[:1000]
    # Real snapshot path: assert the scaffold is keyed to our request, proving the
    # tool actually built the YAML for THIS form (not an echo / canned response).
    assert_contains(body, "fqn: CommonForm.Form",
                    "snapshot must echo the requested form as fqn")
    assert "formPath:" not in body, "the retired answer field is gone:\n%s" % body[:400]
    assert_contains(body, "mode: compact",
                    "default mode must be 'compact' and echoed in the snapshot")
    # Structural keys only the real builder emits (FormLayoutSnapshotService).
    assert_contains(body, "elementCount:",
                    "a real snapshot carries an elementCount")
    assert_contains(body, "boundsCoordinateSpace: form WYSIWYG pixels",
                    "a real snapshot states its bounds coordinate space")
    # #506: an empty-bounds snapshot must explain WHY, not always blame rendering.
    _assert_zero_bounds_warning_is_a_real_diagnosis(body)
    # #1246: an undefined value is not a failed layout-member read.
    assert "HippoLayModelSession.getOriginalFormEntity" not in body, body[:1200]

    assert_no_diff("snapshotting a form is read-only; nothing may change on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_full_mode_is_honoured_and_echoed():
    """Require a structural tree even when native rendering returns no bounds."""
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "mode": "full",
    })
    assert_ok(r, "snapshot CommonForm.Form mode=full")
    body = r.text or ""
    for marker in _ARG_FAILURE_MARKERS:
        assert marker not in body, \
            "valid full-mode call must not fail with %r; body:\n%s" % (marker, body[:500])

    assert "success: true" in body, body[:1000]
    assert re.search(r"elementCount: [1-9]\d*", body), body[:800]
    assert_contains(body, "mode: full",
                    "full mode must round-trip into the snapshot, not fall back to compact")
    assert "mode: compact" not in body, \
        "full mode must NOT be silently downgraded to compact:\n%s" % body[:400]
    _assert_zero_bounds_warning_is_a_real_diagnosis(body)
    # #1246: an undefined value is not a failed layout-member read.
    assert "HippoLayModelSession.getOriginalFormEntity" not in body, body[:1200]
    # #1155: the full walk reaches items of a rolled-back BM transaction; they are
    # unreadable, not EDT members the tool failed to read.
    unread = re.search(r"EDT members could not be read: ([^']*)", " ".join(body.split()))
    assert not (unread and re.search(r"\.get(Name|Id)\b", unread.group(1))), \
        "a rolled-back item must not be reported as an unreadable member: %s" % unread.group(1)

    assert_no_diff("snapshotting a form is read-only; nothing may change on disk")


# ──────────────────────────────────────────────────────────────────────────────
# NEGATIVE MATRIX
# Note (fact 2): these failures come back with isError:false; we detect them via the
# 'success: false' YAML body and judge the message with assert_error_quality().
# ──────────────────────────────────────────────────────────────────────────────
@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_invalid_mode_enum_errors_actionably():
    """mode is an enum {compact, full}: a value outside it is refused by the argument check
    before the tool runs, as an isError result naming the bad value and the valid ones."""
    bad = "wide_e2e"
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "mode": bad,
    })
    msg = assert_error(r, "invalid mode enum")
    # Names the bad value and points at the valid alternatives ('compact'/'full').
    assert_error_quality(msg, names=[bad], suggests=["compact", "full"],
                         ctx="invalid mode names value and lists valid ones")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_fqn_without_projectname_errors_clearly():
    """Conditional-required: fqn is specified but projectName is missing ->
    execute() returns errorYaml("projectName is required when fqn is specified").
    Without projectName the tool cannot resolve which project owns the form."""
    r = call("get_form_layout_snapshot", {
        "fqn": "CommonForm.Form",
    })
    msg = _assert_is_failure(r, "fqn without projectName")
    # The message names the missing parameter AND states the condition that requires
    # it ("when fqn is specified") -> genuinely actionable for this branch.
    assert_error_quality(msg, names=["projectName"], suggests=["fqn"],
                         ctx="fqn-without-projectName names the missing param + condition")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_nonexistent_project_errors_and_names_value():
    """Well-formed args but the project does not exist. FormEditorAddress.resolve ->
    the shared project-not-found message, re-wrapped as errorYaml. The migrated message names
    the bad project AND points the caller at list_projects to discover a valid one:
    "Project not found: <name>. Use list_projects to see available projects."."""
    bad = "NoSuchProject_ZZZ_e2e"
    r = call("get_form_layout_snapshot", {
        "projectName": bad,
        "fqn": "CommonForm.Form",
    })
    msg = _assert_is_failure(r, "non-existent project")
    # The migrated not-found message names the bad value AND offers the next step
    # (the list_projects discovery tail) -> genuinely actionable.
    assert_error_quality(msg, names=[bad], suggests=["list_projects"],
                         ctx="non-existent project names the bad value and points at list_projects")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_nonexistent_form_errors_and_names_value():
    """The FQN is well-formed and the owner exists, but it has no such form in the model ->
    "Form '<Name>' not found on owner '<owner>'. Use get_metadata_details ...". The plural
    forms token is accepted, and the refusal names no file."""
    bad_form = "Catalog.Catalog.Forms.NoSuchForm_e2e"
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": bad_form,
    })
    msg = _assert_is_failure(r, "non-existent form")
    msg = _normalized_body(r)  # a long message is folded across YAML lines
    assert_error_quality(msg, names=["NoSuchForm_e2e", "Catalog.Catalog"], suggests=["get_metadata_details"],
                         ctx="a missing form names the value, its owner and the listing tool")
    for fragment in ("src/", "Forms/", "Form.form"):
        assert fragment not in msg, "the refusal must not name a file (%r): %r" % (fragment, msg)
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_malformed_fqn_errors_with_format_hint():
    """A single-segment value has neither the 2-part 'CommonForm.X' nor the 4-part
    'Type.Obj.Form.Name' shape -> "'<v>' is not a form FQN. Address a form as
    'Type.Object.Form.FormName' ... or 'CommonForm.Name'". It names the bad value AND the shapes."""
    bad_form = "GarbageFormPath_e2e"
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": bad_form,
    })
    msg = _assert_is_failure(r, "malformed fqn")
    msg = _normalized_body(r)  # a long message is folded across YAML lines
    # Names the bad value and points at the two accepted FQN shapes -> actionable.
    assert_error_quality(msg, names=[bad_form, "is not a form FQN"], suggests=["CommonForm.Name"],
                         ctx="malformed fqn names value and shows the expected format")
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_wrong_type_token_in_fqn_errors_clearly():
    """A 2-part FQN whose type token is NOT a common form ("Catalog.Catalog") -> the
    same "is not a form FQN" error. Confirms the tool does not treat a catalog as a form."""
    bad_form = "Catalog.Catalog"
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": bad_form,
    })
    msg = _assert_is_failure(r, "wrong type token (2-part non-CommonForm)")
    msg = _normalized_body(r)  # a long message is folded across YAML lines
    assert_error_quality(msg, names=[bad_form], suggests=["CommonForm.Name"],
                         ctx="wrong-type-token fqn names value and shows the expected format")
    assert_no_diff("a rejected call must not touch the project on disk")


# ──────────────────────────────────────────────────────────────────────────────
# showElement (the fixture CommonForm.Form has a Pages group "Pages" with the
# pages PageMain and PageExtra; ExtraPageLabel sits on PageExtra)
# ──────────────────────────────────────────────────────────────────────────────
def _normalized_body(r):
    """The YAML body with SnakeYAML's line folding undone and '' unescaped, so a long
    error message can be matched as one string."""
    return " ".join((r.text or "").split()).replace("''", "'")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_show_element_unknown_name_names_the_form_and_lists_its_pages():
    """An unknown showElement fails with the same not-found error get_form_screenshot
    gives: it names the value and the searched form and lists the form's pages. It is
    resolved by name before the layout is read and before any render-mode check, and
    opening the editor needs no image, so nothing excuses a missing not-found here."""
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "showElement": "NoSuchElementXyz",
    })
    _assert_is_failure(r, "unknown showElement")
    body = _normalized_body(r)
    assert "'NoSuchElementXyz' was not found in form 'CommonForm.Form'" in body, (
        "the not-found error must name the value and the searched form:\n%s" % body[:600])
    assert "Its pages: PageMain, PageExtra." in body, (
        "the not-found error must list the form's pages:\n%s" % body[:600])
    assert_error_quality(body, names=["NoSuchElementXyz"], suggests=["get_metadata_details"],
                         ctx="unknown showElement names the value and the element-listing tool")
    assert_no_diff("snapshotting a form is read-only; nothing may change on disk")


_BOUNDS_RE = (r"bounds: left: (-?\d+) top: (-?\d+) width: (\d+) height: (\d+) "
              r"right: (-?\d+) bottom: (-?\d+)")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_show_element_on_a_non_default_page_has_bounds_in_java_render_and_is_refused_in_native():
    """ExtraPageLabel sits on the non-default page PageExtra. Branches on the render
    mode read independently from get_server_status - never "either outcome":
      * Java render (-DnativeFormLayoutRender=false): EDT lays out every page, so the
        call MUST succeed and shownElement MUST carry positive numeric bounds that are
        the same bounds the element tree gives ExtraPageLabel (a snapshot that always
        answered "no calculated bounds" fails here);
      * native render: no element has bounds on any page, so the call MUST be the
        explicit refusal with release-specific advice.
    Neither branch needs a form image, so an editor that cannot be opened fails, and an
    unreadable render mode fails the prerequisite check."""
    mode = native_form_layout_render_mode()
    r = call("get_form_layout_snapshot", {
        "projectName": PROJECT,
        "fqn": "CommonForm.Form",
        "showElement": "extrapagelabel",
    })
    assert_ok(r, "snapshot with showElement")
    body = _normalized_body(r)
    assert "was not found" not in body, "an existing element must not be reported missing:\n%s" % body[:600]

    if mode == "on":
        _assert_is_failure(r, "showElement in native render mode")
        assert "cannot change get_form_layout_snapshot" in body and "native render mode" in body, body[:600]
        if buffered_form_render_at_startup() is None:
            assert "form preferences" in body and "get_form_screenshot" not in body, body[:600]
        else:
            assert "get_form_screenshot with showElement" in body, body[:600]
        assert_no_diff("snapshotting a form is read-only; nothing may change on disk")
        return

    assert "success: true" in body, (
        "in Java render mode every page is laid out, so the element must have bounds:\n%s" % body[:800])
    shown = re.search(r"shownElement: name: ExtraPageLabel " + _BOUNDS_RE, body)
    assert shown, "shownElement must give the element's name and numeric bounds:\n%s" % body[:800]
    assert int(shown.group(3)) > 0 and int(shown.group(4)) > 0, (
        "shownElement bounds must be positive; got %r" % (shown.groups(),))

    elements_at = body.find(" elements: ")
    assert elements_at >= 0, "the snapshot must carry the element tree:\n%s" % body[:800]
    in_tree = body.find("name: ExtraPageLabel ", elements_at)
    assert in_tree >= 0, "the element tree must contain ExtraPageLabel:\n%s" % body[elements_at:elements_at + 800]
    tree_bounds = re.compile(_BOUNDS_RE).search(body, in_tree)
    assert tree_bounds and tree_bounds.groups() == shown.groups(), (
        "shownElement must report the bounds the element tree gives ExtraPageLabel; "
        "shownElement %r, tree %r" % (shown.groups(), tree_bounds.groups() if tree_bounds else None))
    assert_no_diff("snapshotting a form is read-only; nothing may change on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_the_retired_form_path_is_refused_not_ignored():
    """Without fqn the call would snapshot whatever editor is active, so the retired formPath is
    refused as an unknown argument instead of being ignored."""
    r = call("get_form_layout_snapshot", {"projectName": PROJECT, "formPath": "CommonForm.Form"})
    body = assert_error(r, "the retired formPath")
    assert_error_quality(body, names=["formPath"], suggests=["fqn"],
                         ctx="the refusal names the retired argument and the parameter to use")
    assert "elements:" not in body, "a refused call must carry no snapshot:\n%s" % body[:400]
    assert_no_diff("a rejected call must not touch the project on disk")


@e2e_test(tool="get_form_layout_snapshot", kind="read")
def test_russian_tokens_address_the_same_form_and_the_answer_is_canonical():
    """Type tokens are bilingual: the Russian common-form token reaches the same form, and a
    snapshot names it by its canonical English FQN."""
    r = call("get_form_layout_snapshot", {"projectName": PROJECT, "fqn": "ОбщаяФорма.Form"})
    body = r.text or ""
    for marker in _ARG_FAILURE_MARKERS:
        assert marker not in body, "a Russian token must resolve the form, not fail with %r:\n%s" % (
            marker, body[:500])
    assert "success: true" in body, body[:1000]
    assert_contains(body, "fqn: CommonForm.Form", "the answer is the canonical English FQN")
    _assert_zero_bounds_warning_is_a_real_diagnosis(body)
    assert_no_diff("snapshotting a form is read-only; nothing may change on disk")
