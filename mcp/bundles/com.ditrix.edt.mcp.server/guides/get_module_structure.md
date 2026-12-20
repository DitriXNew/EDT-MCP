The table of contents for ONE BSL module: every procedure and function with its line range, export flag, execution context (&AtServer / &AtClient), and the region it lives in - plus the module's regions and, on request, its module-level variables. Map out a module here, then pull individual bodies with `read_method_source`.

## When to use
- You are about to work in a module and need its method list and where each one sits.
- You want to find a method's exact line range to read or edit it precisely.
- You want the region layout, or which methods are exported / run at server vs client.

## Parameter details
- `projectName` (required) - the EDT project.
- `fqn` (required) - the object that owns the module, e.g. `CommonModule.MyModule` or `Document.Order.Form.DocumentForm`.
- `moduleType` - the module kind (`ObjectModule`, `ManagerModule`, ...; Russian names accepted). Omit it when the object has only one module.
- `includeVariables` - also list module-level variable declarations (default `false`).
- `includeComments` - include each method's doc-comment (only shown in `detailed`; default `false`).
- `responseFormat` - `concise` (default) drops the Parameters and Description columns; `detailed` gives the full table with signatures and doc-comments.

## What you get
Markdown: a `Module Structure: <fqn> <moduleType>` header with procedure/function counts and total lines, a **Regions** list (with line ranges), an optional **Variables** table, and a **Methods** table (#, Type, Name, Export, Context, Lines, Region - plus Parameters/Description in detailed mode). When the module participates in extension interception, a footer lists those links. When it declares one name more than once, a `Repeated method names` note gives each such name's lines and what it means (different `#If` branches are legal; one preprocessor context means the platform will refuse to load the module).

## Notes & gotchas
- This is for a SINGLE module. To discover the modules of a project use `list_modules`.
- Method names resolve regardless of ru/en dialect (the structure comes from the parsed model).
- Needs the project open and fully indexed; on a still-building project it returns a clear "BSL model is not available" error - let it settle or `clean_project` first.
