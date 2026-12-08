Captures a **PNG screenshot** of a 1C **template** (макет) - a `SpreadsheetDocument` (print form) - exactly as EDT renders it. The response type is IMAGE: the tool returns the PNG, not text. This lets an AI *see* a print-form layout (and read the text inside it) so it can review or refine the макет without parsing the binary `.mxlx`.

## When to use
- See what a print-form template looks like rendered, or read the text/cells laid out in it.
- Review a макет visually before/after editing it.
- For declarative content, use `template_content(method="read")` on the same FQN; this tool returns only the rendered bitmap.

## How it renders (no JVM flag, no editor)
A `SpreadsheetDocument` is the "moxel" model in EDT. This tool resolves the template object by FQN, reads its content `SpreadsheetDocument` from the model, and paints the **whole used cell range as one continuous image** - the way the editor canvas shows it - into an off-screen image on the UI thread via a standalone moxel control (`MoxelControl.paintViewPort`). **No editor is opened**, so the render does not depend on the EDT template editor's page structure (which varies across builds / headless runs). It is **not** split into print pages, so a wide template's right-hand columns stay beside the header instead of spilling onto a separate page. Unlike `get_form_screenshot` there is **no `-DnativeFormBufferedLayoutRender` dependency** - a blank result is not expected from a missing flag.

## Parameter details
- `projectName` (required) - EDT project name. Omitting it returns "projectName is required".
- `templatePath` (required) - the template FQN. Omitting it returns "templatePath is required".

### templatePath format
A **common template**, an **object-owned template**, or - in an external-objects project - a template of an **external data processor / report**. Type / kind tokens are bilingual (English or Russian).
- Common template: `CommonTemplate.<Name>` (Russian token `ОбщийМакет` accepted), e.g. `CommonTemplate.PrintForm`, `ОбщийМакет.ПечатнаяФорма`.
- Object-owned template: `<Type>.<Owner>.Template.<Name>` (the `Template` token may be Russian `Макет`), e.g. `DataProcessor.Invoices.Template.Printout`, `Обработка.ПечатныеФормы.Макет.УПД`, `Catalog.Products.Template.Label`.
- External-objects project: `ExternalDataProcessor.<Name>.Template.<Template>` / `ExternalReport.<Name>.Template.<Template>` (Russian `ВнешняяОбработка` / `ВнешнийОтчет`, `Макет`), e.g. `ExternalDataProcessor.ExtProc.Template.Printout`, `ВнешнийОтчет.Отчет.Макет.Форма`. The address resolves exactly as in `template_content`; a `ё` typed where the stored name has `е` is tolerated (yo fallback), so `ё`/`е` mismatches do not fail the lookup.

## Examples
- `{projectName: "MyProj", templatePath: "CommonTemplate.PrintForm"}`
- `{projectName: "MyProj", templatePath: "DataProcessor.Invoices.Template.Printout"}`
- `{projectName: "MyProj", templatePath: "Обработка.ПечатныеФормы.Макет.УПД"}`
- `{projectName: "ExtObjects", templatePath: "ExternalDataProcessor.ExtProc.Template.Printout"}`

## Result
- SUCCESS - a PNG image (the rendered template) on the IMAGE resource channel. The saved file is named after the last FQN segment (e.g. `Printout.png`).
- The image is the whole template sized to its used cell range (the continuous editor canvas), so the layout matches what you see in the EDT editor.

## Notes & gotchas
- Only `SpreadsheetDocument` templates render to an image. A non-spreadsheet template returns: "Template '<fqn>' is not a SpreadsheetDocument template (its content is <EClass>). Only SpreadsheetDocument (print form) templates can be rendered to an image." Read TextDocument content with `get_metadata_details`.
- An empty template (no content) returns "has no content to render".
- Needs a live workbench Display and runs on the UI thread; not available headless.
- A `templatePath` that does not resolve to an existing template returns "Cannot resolve template '<fqn>'. Expected a template FQN: ..." (listing the supported forms, including the external-objects ones). An FQN that resolves to a non-template object returns "'<fqn>' is not a template (it resolves to a <EClass>)". An unknown project returns "Project not found: <name>". Use `get_metadata_objects` / `get_metadata_details` to find the exact name.
