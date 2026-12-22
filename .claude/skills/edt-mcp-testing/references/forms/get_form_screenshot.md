# get_form_screenshot — how to test

## EDT 2027.1

The tool reads the editor's preview, on Windows only and without a JVM flag. Enable the tool, then look at each PNG and compare it with the form:
- `CommonForm.Form` by `fqn`, then without `fqn` on the active editor: the whole form, no selection outline.
- `showElement` of a page, of an element on that page and of an element outside Pages; the next capture without it shows the page from before.
- `refresh: true` after an edit: the edit is in the image.
- The same calls with another editor on top, with EDT minimized, and with native rendering switched off in the form preferences.
- A typo in `showElement` fails by name. On Linux/macOS every other capture is refused without a PNG and points to Java layout bounds.

## EDT 2026.2 only

**Purpose.** Renders a managed form's WYSIWYG editor to a **PNG image** and returns it as an `IMAGE` response (base64 PNG). It can either capture the currently active form editor, or — when given `fqn` — open + activate the form editor automatically by metadata FQN, then capture it.

**Preconditions.**
- Live (non-elevated) EDT copy, workspace `D:\WS\EDT`, MCP on `:8765`, project `TestConfiguration` open and **`ready`** (check via `list_projects` — after a `-clean` relaunch the Xtext/BSL index rebuilds for a while; a form editor opened before the index settles can render blank or `WYSIWYG page is not available`).
- After a plugin change: `pwsh D:\Soft\edt-redeploy.ps1` (build → kill → swap → `-clean` relaunch). The script may **exit 1** yet print `MCP server UP on 8765` — that is success; confirm with `get_edt_version`, not the exit code.
- **ATTENTION: explicit opt-in and launch configuration.** `get_form_screenshot` is disabled by default; enable it in **Window > Preferences > MCP Server > Tools**. On Windows it works only when EDT starts with **`-DnativeFormBufferedLayoutRender=true`** after `-vmargs` in `1cedt.ini`. On Windows, with this flag, EDT's own form designer shows a **grey rectangle instead of the form for the whole session**. This is EDT behaviour. Changing the flag requires an **EDT restart**. The tool only reads render state. Without the Windows launch flag, `HippoLayoutService.INSTANCE` has no offscreen handler to produce an image; Linux and macOS already buffer native rendering.
- **UI-thread tool.** The whole capture runs in `Display.getDefault().syncExec(...)`; it physically opens (and pre-closes any existing) form editor and activates the main WYSIWYG page. Needs a live, non-headless workbench (`Display` must exist and not be disposed, else `"Display is not available"`). Avoid hammering it concurrently with other UI-thread tools (`get_symbol_info`, `get_content_assist`, `get_form_layout_snapshot`).
- Read-only with respect to the model and disk: it opens/activates an editor and reads pixels; it does **not** mutate metadata or BSL. **No revert needed.** (It may leave the form editor tab open — see Gotchas.)

**Picking a form.** `fqn` is the form's metadata FQN, never a file path, resolved through the model in the project's own scope: `Type.Object.Form.FormName` (e.g. `Catalog.Catalog.Form.ItemForm`) or `CommonForm.FormName`. The **type and kind tokens are bilingual** (`Справочник.Catalog.Форма.ItemForm`), the object and form NAMES are programmatic (never the synonym). For TestConfiguration use `Catalog.Catalog.Form.ItemForm`.

**Call (real or documented).** Open + capture a known TestConfiguration form:
```
get_form_screenshot(
  projectName="TestConfiguration",
  fqn="Catalog.Catalog.Form.ItemForm",
  refresh=false)
```
Capture whatever form editor is already focused (no auto-open):
```
get_form_screenshot()          # no fqn → captures the active form editor
```
Notes on params (all three are declared in `getInputSchema()` and read in `execute()`):
- `projectName` — EDT project name. **Required when `fqn` is specified** (else `"projectName is required when fqn is specified"`). Ignored when capturing the active editor.
- `fqn` — the FQN above. Omit to capture the active form editor.
- `refresh` — boolean, default `false`. When `true`, forces a WYSIWYG `refresh()` before capture (`EditorScreenshotHelper.refreshViewer`). Use it if a stale render is suspected.

This tool only opens/reads, so there is no setup/verify/revert cycle. If you ever need to confirm the form actually opened, cross-check the EDT log `D:\WS\EDT\.metadata\.log` (the open/activate path logs warnings/errors) — there is no read tool that reports "which editor is active". `get_form_layout_snapshot` is the structural sibling for the same form if you want non-pixel verification.

**Result.** `ResponseType.IMAGE`. On success `execute()` returns the **bare base64 PNG string** (no JSON envelope); the MCP layer delivers it as an image resource and `getResultFileName()` names it after the last FQN segment — e.g. `ItemForm.png` for the call above (or `form.png` when `fqn` is empty). Representative shape from source (the success branch returns `result.getBase64Data()` directly):
```
iVBORw0KGgoAAAANSUhEUgAAA... (base64 PNG bytes, decode to a PNG of the rendered form)
```
On failure `execute()` returns the error JSON produced by `ToolResult.error(...)` (carried via `CaptureResult.error`). Representative error shape from source:
```json
{"success":false,"error":"projectName is required when fqn is specified"}
```
Other source-exact error messages (each wrapped as the same `{success:false,error:…}` JSON, `isError:true`):
- `Display is not available` — no live/non-headless workbench.
- `'<fqn>' is not a form FQN. Address a form as 'Type.Object.Form.FormName' ... or 'CommonForm.Name' ...` / `Could not resolve form '<fqn>': ...` — bad or unknown FQN.
- `Project not found: <projectName>`; `Form '<fqn>' has no managed form content ...` — an ordinary form or an adopted form without adopted content.
- `No active workbench page` / `Could not open form editor for: <fqn>` / `Failed to open form editor: <msg>`.
- `Form editor opened but WYSIWYG page is not available. The form may still be loading.` — editor up but `wysiwygViewer` not ready (index/load race; retry once when `ready`).
- `No active form editor page found. Specify fqn parameter to open a form automatically.` — no-`fqn` call with nothing focused.
- `WYSIWYG viewer is not available` / `Form image data is not available` — viewer found but image extraction (primary `getFormImageData()` and the `Control.print()` fallback) both yielded `null`/zero-size. **This is the symptom of a missing JVM flag** (offscreen handler absent → no buffered image), not necessarily a code defect.
- `Failed to capture form screenshot: <msg>` — caught exception (also logged via `Log.error`).

**Gotchas.**
- **Check startup mode and the buffer path.** On Windows, a missing launch flag or an unusable offscreen buffer path can prevent a screenshot. Read `get_server_status` -> `formRenderFlags.nativeFormBufferedLayoutRender.atStartup`; check `1cedt.ini` and the EDT log for `AccessDeniedException` on `dtgraphics-form.bin`. EDT concatenates `<java.io.tmpdir>dtgraphics-form.bin` without a separator, so keep a trailing separator in `-Djava.io.tmpdir`. Changing the launch flag or path requires an EDT restart.
- **Native vs. buffered render are different switches.** `NativeRenderService.isNativeRender()` (the default native C++ visualizer) governs whether the form is rendered natively at all; **buffered** (`isBufferedRender()` / `NATIVE_FORM_BUFFERED_LAYOUT_RENDER`) is what produces the offscreen image this tool reads. In native render mode the C++ side returns only form-level metrics and per-element Java projections are not populated — relevant to `get_form_layout_snapshot`, but it explains why the screenshot leans on the buffered offscreen image rather than per-control SWT widgets. Do not confuse Configuration `compatibilityMode` (e.g. `8.5.1`) with the form `ClientInterfaceVariant` (TAXI vs VERSION8_5).
- **Two capture methods, in order.** Primary: `ensureRenderedFormImage` drives a synchronous render when needed, then `readFormImageData` calls `getFormImageData()`. Fallback (only if primary is `null`): `captureControlImageData` paints the SWT control via `Control.print(gc)` onto a white-filled `Image`. The fallback needs a control with positive bounds; a hidden/zero-size or disposed control yields `null` → `Form image data is not available`.
- **Editor side-effects / readiness.** Opening with `fqn` first **closes any existing editor** for that form, then re-opens it and activates page `editors.form.pages.main`. It then waits up to ~15×500ms (`waitForFormEditorPage`) for `wysiwygViewer` to appear, pumping UI events. A cold/just-relaunched workspace can still hit `WYSIWYG page is not available` — wait until `list_projects` shows the project `ready`, then retry **once**; do not retry-spam. The opened tab is left open (no auto-close), unlike `get_symbol_info`/`get_content_assist`.
- **Active-editor mode is fragile.** With no `fqn`, capture works only if a form editor is the active editor page (`FormEditor.getActiveFormEditorPage()` is non-null). If anything else is focused you get `No active form editor page found`. Prefer the explicit `fqn` form for reproducible e2e.
- **Schema/param consistency.** All three params (`projectName`, `fqn`, `refresh`) are both declared in `getInputSchema()` and read in `execute()`; `refresh` is parsed leniently (`"true"` case-insensitive via `JsonUtils.extractStringArgument`).
- **Error contract.** Genuine failures come back as structured `{"success":false,"error":"…"}` with `isError:true` (never a thrown exception escaping the tool, never a bare `"Error: …"` string) — the tool routes every failure through `ToolResult.error(...).toJson()`. Success returns raw base64, not JSON.
- **Flaky output channel.** If the response is a bare `Error`/`Done`/garbled text instead of base64 or a clean error JSON, do NOT trust the echo and do NOT retry-spam — re-verify against the EDT log `D:\WS\EDT\.metadata\.log` (the open/activate/capture path logs the failure reason there) and re-call once.
- **Bilingual.** Only the FQN **type token** is dialect-aware (`Catalog`/`Справочник` both resolve); the object NAME and form NAME are programmatic (resolved by `Name`, not synonym). The rendered text inside the PNG follows the form/configuration's own language, not a tool arg.
- **Infobase exclusivity / mutation safety.** This tool does not touch an infobase and does not mutate the model or disk, so the `git reset -q -- tests/TestConfiguration && git checkout HEAD -- tests/TestConfiguration && git clean -fd -- tests/TestConfiguration` revert is not required. It is still a heavy UI-thread operation — keep it serialized and do not run it live as a "quick check" while a destructive tool is mid-cascade.
