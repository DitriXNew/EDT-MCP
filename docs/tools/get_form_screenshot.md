# get_form_screenshot

Visually inspect an EDT form. ATTENTION: disabled by default. EDT 2027.1 needs no flag but works on Windows only. EDT 2026.2 on Windows needs EDT started with -DnativeFormBufferedLayoutRender=true in 1cedt.ini, which makes EDT's form designer show a grey rectangle instead of the form for the whole session (EDT behaviour); changing the flag needs an EDT restart. Parameters and examples: get_tool_guide('get_form_screenshot').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | — | string | EDT project name. Required when fqn is specified. |
| fqn | — | string | Form FQN, e.g. 'Catalog.Products.Form.ItemForm' or 'CommonForm.MyForm'; if omitted, the active form editor is used. |
| showElement | — | string | Name of a form element (e.g. a page) to bring into view before capture: every enclosing Pages group switches to the page holding it. |
| refresh | — | boolean | Force a real WYSIWYG re-render before capture; fails with an explicit error instead of returning a stale image when the re-render cannot be completed (default: false) |

## Guide
Captures a **PNG screenshot** of a form's WYSIWYG editor as rendered by EDT. The response type is IMAGE - the tool returns the PNG, not text.

## When to use
- See what a form looks like rendered, verify a layout/visibility change visually, or attach a before/after image.
- If you need element positions/sizes as DATA (bounds, types, properties) rather than a picture, use `get_form_layout_snapshot` instead.
- For the declarative form definition, use `get_metadata_details` with the form FQN.

## Requirements (read this first)
**ATTENTION:** `get_form_screenshot` is disabled by default. Enable it in **Window > Preferences > MCP Server > Tools**.

**EDT 2027.1**: Windows only, no JVM flag, native and Java render modes. The image is the form at the resolution chosen in the form editor, not only the visible part of the editor, without the selection outline; the editor may be hidden and EDT minimized. Content longer than that resolution has the form's own scrollbar in the image, as in the designer: `showElement` scrolls to an element. In Java render mode the image is the editor's preview area, margins included. A form too large for one image is refused, never cut; so is a form shown in a separate preview window (`nativeFormStandaloneWindow` in `get_server_status`). On Linux and macOS the call is refused: use `get_metadata_details`, or `get_form_layout_snapshot` in Java render mode for bounds.

**EDT 2026.2**: on Windows it works only when EDT starts with `-DnativeFormBufferedLayoutRender=true` after `-vmargs` in `1cedt.ini`. On Windows, with this flag, EDT's own form designer shows a **grey rectangle instead of the form** for the **whole session**. This is EDT behaviour. Changing the flag requires an **EDT restart**; use it only for screenshot sessions. Linux and macOS already buffer native rendering. `get_form_layout_snapshot` does not need the flag.

On Windows, EDT concatenates `<java.io.tmpdir>dtgraphics-form.bin` without inserting a separator. If screenshots fail, check the EDT log for `AccessDeniedException` on that file: change `-Djava.io.tmpdir=C:\edt_tmp` to `-Djava.io.tmpdir=C:\edt_tmp\` and restart EDT. Buffered rendering can also distort the designer on a scaled display.

## Parameter details
- `projectName` - EDT project name. **Required when `fqn` is specified**; omitting it then returns the error "projectName is required when fqn is specified". Ignored when targeting the active editor.
- `fqn` - the form FQN. If given, the tool opens and activates that form automatically, waits for the WYSIWYG page, then captures it. If omitted, the currently active form editor is captured.
- `showElement` - programmatic name of a form element to bring into view before capturing, typically a page of a Pages group (case-insensitive; the name, not the title). Every Pages group enclosing the element switches to the page holding it, nested groups included - the same as selecting the element in the form designer. An element outside every Pages group is visible on the current pages, so nothing is re-rendered for it and the capture shows the editor's current pages. Without `showElement` the capture shows the designer's current page, which is the first one after the form opens or, on EDT 2026.2, after `refresh: true`. The switch is done after the refresh render, so the two can be combined, and it applies to this capture only. Afterwards the editor is put back as far as EDT allows: one render selects again the element the editor had selected, which re-opens the pages enclosing it (a clicked tab included); with nothing selected the default pages come back. EDT keeps no other record of which page a Pages group shows, so other Pages groups return to their default pages, and the earlier selection frame is not guaranteed. If that render fails the call fails, because the editor and a later capture without `showElement` would keep the switched page; `refresh: true` then re-renders it. An unknown name fails fast, before any render and in every render mode, with an error that names the form and lists its pages (at most 20); `get_metadata_details` with the form FQN lists every element. On EDT 2026.2 it requires the native form render: with `-DnativeFormLayoutRender=false` a known name is refused rather than returning the default page.
- `refresh` - force a **real re-render** before capturing; default `false`. Set `true` if the form was just edited and the rendered image may be stale. With `refresh: true` the previously rendered buffer is never returned: if the re-render cannot be completed in time the tool fails with an explicit error ("refresh=true was requested but the form could not be re-rendered in time...") instead of silently returning the pre-edit image; retry, or call with `refresh: false` to accept the last rendered image.

### fqn format
`Type.Object.Form.FormName` or `CommonForm.Name`; tokens may be Russian (`Справочник.Товары.Форма.ФормаЭлемента`), names are programmatic Names, and an extension resolves its own adopted form. Examples:
- `Catalog.Products.Form.ItemForm`
- `CommonForm.MyForm`

## Examples
- Active editor, default: `{}`.
- Specific form: `{projectName: "MyProj", fqn: "Catalog.Products.Form.ItemForm"}`.
- A specific page: `{projectName: "MyProj", fqn: "Document.SalesOrder.Form.DocumentForm", showElement: "DeliveryPage"}`.
- Force refresh first: `{projectName: "MyProj", fqn: "CommonForm.MyForm", refresh: true}`.

## Notes & gotchas
- Blank or gray image on EDT 2026.2: check both the Windows launch flag and the buffer path (see above).
- `fqn` without `projectName` is rejected before any rendering. Without `fqn`, an unknown argument is refused (the call would capture the active editor).
- After opening a form the tool lets the UI settle briefly; if the page is still loading you may get "Form editor opened but WYSIWYG page is not available" - retry.
- Needs a live workbench Display and runs on the UI thread; not available headless.
- The saved file is named after the last FQN segment (e.g. `ItemForm.png`), or `form.png` when capturing the active editor.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
