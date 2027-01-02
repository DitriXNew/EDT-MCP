# go_to_definition

Locate the source definition of a BSL symbol or metadata object. Parameters and examples: get_tool_guide('go_to_definition').

Skills: `edt-bsl-code`, `edt-module-address`: load one by name, or resources/read `skill://<name>/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name |
| symbol | yes | string | 'ModuleName.MethodName', bare 'MethodName' (needs fqn, the module it is declared in), or metadata FQN 'Catalog.Products' |
| fqn | — | string | Object that owns the module, e.g. 'CommonModule.Calc', 'Catalog.Goods', 'Catalog.Goods.Form.ItemForm', 'Configuration'. |
| moduleType | — | string | One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. Omit when the object has only one module. |
| includeSource | — | boolean | Include the source body (default true) |

## Guide
Resolves a symbol to where it is DEFINED (the inverse of find_references): instead of listing usages, it returns the definition location, signature, region, and (optionally) the source body. Works for common-module methods and metadata objects.

## When to use

- You have a call like `Foo.Bar()` or a method name and want to jump to its definition.
- You have a metadata reference like `Catalog.Products` and want its type plus the BSL modules attached to that object.
- For the reverse direction (who calls/uses a symbol), use `find_references` instead.
- You know a method's name but not its module: call `semantic_search` with the name - methods whose name matches exactly come first, with their module. It needs EDT 2026.2+ semantic search and a built index, and finds only the methods the index holds (by default exported methods outside forms; its Coverage line says what is indexed). `visibility: "all"` lifts the exported-only filter on what is indexed; `moduleKinds` only narrows. When semantic search is unavailable, the method is outside the indexed scope, or there is no exact-name match, fall back to a regex over method headers in `search_in_code` (`isRegex=true, fullScan=true`).

## Parameter details

- `projectName` (required): EDT project name.
- `symbol` (required): one of three forms (see Modes below).
- `fqn` + `moduleType` (conditional): the module that declares a bare method, e.g. `fqn: "Document.SalesOrder", moduleType: "ObjectModule"` (omit `moduleType` when the owner has one module). `fqn` is REQUIRED when `symbol` is a bare method name (no dot). When you do not know the module, find it with `semantic_search` first (see When to use). Ignored for the qualified-method and metadata-FQN forms.
- `includeSource` (optional, default true): when true, the method body (plus any adjacent doc-comment block) is included in a fenced `bsl` block; pass false for just the frontmatter location.

## Modes (the three symbol forms)

1. Qualified method `ModuleName.MethodName` - `ModuleName` is matched against common modules (case-insensitive); the method is then resolved inside that common module.
2. Bare method `MethodName` - resolved inside the module given by `fqn` + `moduleType`. Use this for methods in object/manager/form modules that are not common modules.
3. Metadata FQN `Type.Name` (e.g. `Catalog.Products`) - returns the object kind/type and lists the available BSL modules under that object; follow up with `get_metadata_details` or `read_module_source`.

Resolution order for a two-part symbol: it is tried as a common-module method first, then as a metadata FQN. So a name that collides could match the common module - prefer the explicit metadata type token if you mean the object.

## Output
If a module folder cannot be read, the tool returns an error. Check that the project is open and retry before relying on its module list.


YAML frontmatter plus an optional fenced `bsl` body. For a method: the module as `fqn` + `moduleType`, `method`, `type` (Procedure/Function), `export`, `startLine`/`endLine`, `totalLines`, `region`, and `qualifiedName` when the qualified form was used. For a metadata object: `kind`, `type`, `name`, and an Available Modules list.

## Bilingual (ru/en)

The metadata type token is dialect-aware: the FQN may use the Russian type name (Документ.Встреча, Справочник.Товары), singular or plural, and is normalized internally. The OBJECT name itself is the programmatic `Name`, not a synonym - only the leading TYPE token is bilingual.

## External-objects projects

On a project with `V8ExternalObjectsNature`, a metadata FQN resolves against THAT project - its own `ExternalDataProcessor` / `ExternalReport` roots (`ExternalDataProcessor.MyProc`, or the Russian `ВнешняяОбработка.MyProc`) - never against the base configuration the project is linked to. Such a project holds no common modules of its own, and the base configuration's are NOT searched under its name - the `ModuleName.MethodName` form finds nothing here, and the answer names the base project to ask instead. Suggestions are drawn from the project's own objects. A project EDT has not started is refused by name rather than answered with "not found".

## Examples

- Qualified method: `{ "projectName": "MyProject", "symbol": "CommonModule.DoWork" }`
- Bare method in an object module: `{ "projectName": "MyProject", "symbol": "OnWrite", "fqn": "Document.SalesOrder", "moduleType": "ObjectModule" }`
- Metadata object: `{ "projectName": "MyProject", "symbol": "Catalog.Products" }`
- Location only (no body): add `"includeSource": false`.

## Gotchas

- A bare method name without `fqn` is rejected - qualify it or supply the module.
- When nothing matches, the response lists similar common modules or objects and the supported metadata types as suggestions; it is not an error.
- Only common-module methods resolve from the `ModuleName.MethodName` form; for methods in non-common modules use the bare-name + `fqn` + `moduleType` form.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
