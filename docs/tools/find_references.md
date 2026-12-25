# find_references

Discover where a metadata object is used throughout the configuration and BSL code. Parameters and examples: get_tool_guide('find_references').

Skill: `edt-bsl-code`: load it by name, or resources/read `skill://edt-bsl-code/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| objectFqn | yes | string | FQN of the object to search for, e.g. 'Catalog.Products' (type token may be English or Russian) (required) |
| limit | — | integer | Max references to collect (default 100, max 500), overall, not per category; the search itself stops one past it and says that more exist. |
| scope | — | string (one of: all, metadata, code) | What to search: all (default), metadata (no BSL code, fast), code (BSL code only) |

## Guide
Locates references to one metadata object using the metadata model and available semantic index: BSL code modules
(with line numbers), other metadata objects (forms, roles, subsystems, attributes that type-reference it,
subscriptions and scheduled jobs bound to a module's method), predefined-item usages and field references.

## When to use
- Before renaming or deleting an object, to assess the blast radius.
- To understand where a catalog/document/register/common module is consumed.
- To find an identifier regardless of its ru/en spelling - unlike `search_in_code`, this is model-aware, not a literal text search.
- "Which subsystems contain X", "which attributes are typed with X": pass `scope: "metadata"`. It reads only the metadata
  index, so the BSL search that uses up the 45 s budget on a large project is skipped. Attribute types come after the
  direct references (subsystems, roles, forms) as rows ending `- Type: <feature>`, and the overall `limit` can stop the
  search before them: raise it (up to 500) when many objects reference X. Only the given project's metadata is read:
  for an extension's subsystems, call again with its `projectName` and the adopted copy's FQN.

## Parameter details
- `projectName` (required) - EDT project name.
- `objectFqn` (required) - fully qualified name `Type.Name` of the object to find references for. The `Name` part is the object's programmatic name (never its synonym). Only the leading TYPE token is bilingual: `Catalog.Products` and `Справочник.Products` resolve to the same object (the Russian type spelling is normalized internally). Examples: `Catalog.Products`, `Document.SalesOrder`, `CommonModule.Common`, `InformationRegister.Prices`.
- `limit` - the most references the search collects and shows; default 100, clamped to 1..500. It is an OVERALL count, NOT per category (metadata references are collected first, then BSL), and it bounds the SEARCH itself: one reference past it proves that more exist, the search stops there and the report says so.
- `scope` - `all` (default), `metadata` or `code`. `metadata` skips the BSL code search, the slow part on a large project; `code` skips metadata and event subscriptions. A narrowed answer counts `**Metadata references found:** N` or `**Code references found:** N` and says in `**Partial search:**` what it left out: it never proves that the object is unused.

## Result categories
References are grouped by where they were found, e.g.:
- `BSL Modules` - code references, each naming its module (`CommonModule.Calc Module`; `(project P)` for another project) and line numbers. `line not resolved` marks a module that refers to the object, but whose line could not be read.
- Metadata features - objects that type-reference, contain or bind the object.
  - A subscription whose source names the object counts once. Its row ends with `; event BeforeWrite; handler CommonModule.Handlers.Run`. An unset event or handler reads `(not set)`.
  - A subscription bound to a common module names the handler method, event and source: `- EventSubscription.X - Handler: Module.Method; event BeforeWrite; source CatalogObject.Products` (up to 5 source types, then `and N more`). A scheduled job row stays `- Method name`.
  - A role row names the rights the role sets on the object: `rights:` the allowed ones, `denied:` the explicitly denied ones, `(RLS)` after a right restricted by a condition.
- `Predefined items` - usages of the object's predefined values.
- `Field references` - field-level usages.

After the references, `### Event subscriptions that cover this object by a type set` lists subscriptions whose source
holds a type set that includes the object (`CatalogObject`, `DocumentManager`, a defined type), with event and handler.
They are not references and not counted: they fire for the object, but its rename or delete does not break them. A
source that names the object itself is an ordinary reference. Only the searched project's subscriptions are checked.

## Examples
- English FQN: `{projectName, objectFqn: "Catalog.Products"}`.
- Wider budget: `{projectName, objectFqn: "Document.SalesOrder", limit: 500}`.
- Metadata only: `{projectName, objectFqn: "Catalog.Products", scope: "metadata"}`.

## Notes & gotchas
- BSL results reflect the available semantic index. A stable project snapshot and a completed finder call do not
  prove that every usage was indexed; a missing source description can be skipped without an exception. The count
  is of references found, not a completeness guarantee. Verify known call sites before relying on absence.
  Unavailable produced-type targets also trigger `**Scan incomplete:**`, retaining known references.
- Before scanning, the tool waits up to 10 s for the workspace build that indexes changed modules (not with `scope: "metadata"`) and for search-scope projects to become ready (not for an unknown, closed or non-EDT project, which errors at once, and not when called on the EDT UI thread). If that build has not ended, or adopted copies or the code index still cannot be searched, a `**Scan incomplete:**` paragraph after the count explains the gap and how to retry; the count may be low. If a project in scope has EDT's setting `Disable massive checks computation` on (or EDT runs with `-DdisableProjectChecks`), manager and `Metadata` references may be missing from the index: the paragraph names the project and where the user turns the setting off.
- A module file changed outside EDT is searched with its new text only after EDT notices the change, which can take a few seconds; until then the answer has the old rows and no note.
- An unknown or malformed `objectFqn` (no `Type.Name`, or a type/name that does not exist) returns an error - check the type token and the programmatic name.
- Resolution is by the object's `Name`, NOT by its synonym; passing a synonym will not match.
- An extension's adopted object (`**Adopted object:**`) is searched from its base project; base rows carry its prefix. A base object names its adopting extensions (`**Adopted copies:**`).
- The search has a 45 s time budget counted from the start of the call (the readiness wait above included). When `limit` or the budget stops it, the count line reads `**References shown:** N` instead of `**Total references found:** N` and a `**Search stopped early:**` paragraph says which bound stopped it: the total is then unknown, so treat the rows as a lower bound, never as the full set - raise `limit` (up to 500) for more, or for the budget, pass a smaller `limit` or `scope=metadata` and make sure `list_projects` shows every project `ready` (a project that is not ready makes the search cover the whole workspace). Lines are read last: when the budget ends then, the modules already found are still listed, `line not resolved`, under a `**Lines not resolved:**` paragraph; such a row may stand for several references.
- A call through a variable that holds a common module (`M = Common.CommonModule("Pricing"); M.CalcPrice()`) is not a
  reference to that module: the name is a string. `get_method_call_hierarchy` lists such calls among the unresolved
  same-name calls (`Unresolved same-name calls`, the assignment in `Receiver set by`); `search_in_code` finds
  the literal.
- Writing a right drops a value equal to the role's default, and for a top-level object that default follows the role's `Set rights for new objects` flag (`setForNewObjects`). A right granted through that flag is not named in a role's row, and a role with no other stored right on the object is not listed: a role missing here, or a row that does not name the right, may still grant it. Read the role with `get_metadata_details` to check the flag.
- For a literal text search (comments, raw strings) use `search_in_code`; for a method's call graph use `get_method_call_hierarchy`.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
