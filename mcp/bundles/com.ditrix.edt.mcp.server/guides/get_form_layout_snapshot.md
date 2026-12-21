Returns a YAML snapshot of a form's **calculated WYSIWYG layout**: per-element bounds (x/y/width/height), element types, and display-affecting properties, plus the form size when available. The response type is TEXT (the YAML itself).

## When to use
- Inspect or compare what a form actually lays out (positions, sizes, visibility) rather than its declarative `.form` definition.
- Verify a layout change took effect, or diff two states of the same form.
- On EDT 2026.2, for a rendered PNG instead of layout data, use `get_form_screenshot`.

## Render mode
Native rendering gives no per-element bounds. Refresh cannot change that. Use `get_metadata_details` for the element tree or switch to Java rendering for bounds.
- Check `get_server_status` → `formRenderFlags.nativeFormLayoutRender`. On EDT 2027.1 read `current` and disable native rendering in form preferences. If overridden, restart with `-DnativeFormLayoutRender=false`. Form size is unavailable.
- On EDT 2026.2 read `atStartup` and restart with `-DnativeFormLayoutRender=false` for Java rendering. The Windows screenshot flag `-DnativeFormBufferedLayoutRender=true` never enables bounds.

## Parameter details
- `projectName` - EDT project name. **Required when `fqn` is specified**; omitting it then returns an error. Ignored when targeting the active editor.
- `fqn` - the form FQN. If given, the tool opens and activates that form automatically. If omitted, the currently active form editor is used. The answer echoes it as `fqn`.
- `refresh` - re-render the form before capturing; default `true`. The bounds and any available form size then come from one layout produced during the call; if the form cannot be re-rendered, a warning says the layout may predate the call. Set `false` to read the last-rendered state without re-laying-out.
- `mode` - `compact` (default) or `full`; an unknown value returns an error.
- `showElement` - programmatic name of a form element (case-insensitive; the name, not the title), typically one on a non-default page. In Java mode the snapshot checks the element's calculated bounds without switching pages. It returns them as `shownElement` or fails if none exist. Native mode refuses known names. An unknown name fails in every render mode with an error that names the form and lists its pages (at most 20).

### fqn format
`Type.Object.Form.FormName` or `CommonForm.Name`; tokens may be Russian (`Справочник.Товары.Форма.ФормаЭлемента`), names are programmatic Names, and an extension resolves its own adopted form. Examples:
- `Catalog.Products.Form.ItemForm`
- `CommonForm.MyForm`

## Modes
- `compact` (default) - only visual elements with positive bounds, and only selected display-affecting properties. Best for a readable overview.
- `full` - every layout node (including zero-bounds/structural ones) and all non-containment properties. Verbose; use when you need the complete tree.

## Examples
- Active editor, default compact: `{}`.
- Specific form: `{projectName: "MyProj", fqn: "Catalog.Products.Form.ItemForm"}`.
- Full tree, no refresh: `{fqn: "CommonForm.MyForm", projectName: "MyProj", mode: "full", refresh: false}`.
- Bounds of an element on another page: `{projectName: "MyProj", fqn: "Document.SalesOrder.Form.DocumentForm", showElement: "DeliveryAddress"}`.

## Notes & gotchas
- `fqn` without `projectName` is rejected. Without `fqn`, an unknown argument is refused (the call would read the active editor).
- Needs a live workbench Display; runs on the UI thread.
- If Java rendering gives no bounds, retry with `refresh: true`. If the mode is unknown, check EDT directly. The raw `requested` property alone cannot establish the mode.
