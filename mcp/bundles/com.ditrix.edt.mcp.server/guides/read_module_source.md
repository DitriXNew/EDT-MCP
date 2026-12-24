Reads a BSL module's source from an EDT project, either the whole file or a specific line range, and returns it as clean source (no line-number prefixes) inside a fenced bsl block, preceded by YAML frontmatter.

## When to use

- To read a module before editing it, and to obtain the `contentHash` revision token that `write_module_source` accepts as `expectedHash` to guard against a lost update.
- For a structural overview (procedures, functions, regions) rather than raw text, prefer `get_module_structure`. For a single method body, prefer `read_method_source`.

## Parameter details

- `projectName` (string, required): EDT project name.
- `fqn` (string, required): the object that owns the module, e.g. `CommonModule.MyModule`, `Document.SalesOrder`, `Catalog.Goods.Form.ItemForm`, `Configuration`.
- `moduleType` (string, optional): the module kind, e.g. `ObjectModule`, `ManagerModule`; Russian names are accepted. Omit it when the object has only one module; a multi-module object without it is refused with its kinds.
- `startLine` (integer, optional): 1-based inclusive first line; omit to read from the beginning. A `startLine` past the last line is refused with `totalLines`.
- `endLine` (integer, optional): 1-based inclusive last line; omit to read to the end.

## Output

YAML frontmatter followed by a fenced `bsl` block. Frontmatter fields:

- `projectName`, `fqn`, `moduleType`: the module read, in canonical English.
- `contentHash`: an opaque whole-file revision token. It covers the WHOLE module (not just the returned range) and is the one `write_module_source` checks as `expectedHash`. Omitted only when no token is available.
- `startLine`, `endLine`: the 1-based inclusive range actually returned.
- `totalLines`: total line count of the file.
- `truncated: true`, `nextStartLine`, `hint`: present only when the range was clamped by the configured line limit (the `maxLines` tool parameter, default 500).

## Continuation (large files)

When `truncated: true`, call again with the same `projectName`, `fqn` and `moduleType` and `startLine` set to `nextStartLine`. Repeat until `truncated` is absent.

## Empty file

For an empty file, `startLine`/`endLine` are omitted, `totalLines` is `0`, and the bsl block is empty.

## Examples

- Whole module: `{ "projectName": "MyProject", "fqn": "CommonModule.MyModule" }`
- Lines 100-150 of a manager module: `{ "projectName": "MyProject", "fqn": "Document.SalesOrder", "moduleType": "ManagerModule", "startLine": 100, "endLine": 150 }`

## Notes

- An object that exists but whose module was never written is refused with `write_module_source mode=replace` as the way to create it.
- A template fqn is refused: read a template with `get_metadata_details`, edit it with `template_content`.
- The source is returned verbatim; this tool is not dialect-aware.
- An `Extension interception` section follows the source when extension methods intercept the module's methods, or its own methods intercept a base module. When EDT did not provide the module's model, a note says the interceptions were not read; `get_module_structure` lists them.
