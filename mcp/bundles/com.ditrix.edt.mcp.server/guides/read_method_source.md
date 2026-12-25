Reads procedures or functions out of a BSL module by name - so you get the 40 lines you care about instead of a 60,000-line file. Each body comes back with its doc-comment and a metadata header you can feed straight back into an edit.

## When to use
- You know the method name and just want to read its implementation.
- You need several methods of the same module: pass them all in `methodNames` - one call, one module read, one `contentHash`.
- You are about to edit a method and need its current body plus the `contentHash` for a safe write.

## Parameter details
- `projectName` (required) - the EDT project.
- `fqn` (required) - the object that owns the module, e.g. `CommonModule.MyModule` or `Catalog.Goods.Form.ItemForm`.
- `moduleType` - the module kind (`ObjectModule`, `ManagerModule`, ...; Russian names accepted). Omit it when the object has only one module.
- `methodName` - one procedure/function name, **case-insensitive**.
- `methodNames` - an array of up to 50 names read in one call (more is refused - split the list or use `read_module_source`). Case-insensitive duplicates are read once.
- One of `methodName` / `methodNames` is required. Both may be given: `methodName` is read first, then the list, in request order.

## What you get
- `methodName` alone: Markdown with a YAML front-matter block (projectName, fqn, moduleType, `contentHash`, method, type, export flag, startLine/endLine, `declarationLine`, totalLines, and region) followed by the source in a ```bsl``` fence.
- `startLine` is where the doc comment and directives begin; `declarationLine` is the `Procedure` / `Function` line itself.
- `methodNames`: ONE front-matter block for the module (projectName, fqn, moduleType, `contentHash`, totalLines, `methodsFound`, and `methodsNotFound` when any), then one `### <Name>` section per found method in request order: a summary line (`Function · export · lines 12-40 · declared at 15 · region X`; `declared at` only when a doc comment or directive comes first) and the ```bsl``` fence.
- If a method participates in extension interception, that is noted below its code.
- If the module declares the name more than once, the FIRST declaration is returned and a `> ... is declared N times` note lists every declaration's lines; the single-name answer also carries `duplicateDeclarations` (each `start-end`). Read another one with `read_module_source` `startLine`/`endLine`.

## Notes & gotchas
- **Method not found?** When none of the requested names exists it returns the module's method names - copy the exact one and retry. With `methodNames`, names that exist are still returned and the rest are listed in `methodsNotFound`.
- The `contentHash` is a whole-MODULE revision token. Pass it as `expectedHash` to `write_module_source`; `read_module_source` produces the same token.
- To list the methods in a module first, use `get_module_structure`.
