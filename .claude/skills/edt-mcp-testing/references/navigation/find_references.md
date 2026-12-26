# find_references — how to test

**Purpose.** Find all places where a top-level metadata object is used: other metadata objects (forms, roles, subsystems, registers, the Configuration itself), produced-type references, predefined items, field references, and BSL code modules with line numbers. Read-only — never mutates the model.

**Preconditions.** Live EDT + the project is open and indexed in the workspace (BM model built). No open editor / cursor position is required — resolution is by FQN against the configuration, not by editor state. `objectFqn` must be a **top-level** object (exactly `Type.Name`, two segments). The search runs on a background job worker, never on the UI thread. Does not mutate; no revert needed.

**Call (real):**
```
find_references(projectName="TestConfiguration",
                objectFqn="Catalog.Catalog")
```
Optional `limit` (integer, default 100, clamped to 1..500). It bounds the SEARCH itself (#931): one reference past it proves more exist, the search stops there, shows the first `limit` rows and replaces the total with `**References shown:** N` plus a `**Search stopped early:**` paragraph. It counts across all categories (metadata first, then BSL), NOT per category; a 9 min time budget stops the search the same way. Optional `waitSeconds` (0..45, default 45): when the wait ends first, the answer has `**References found so far:** N`, those rows and `**Search still running:**` with a `jobId`; `get_job_status` delivers the complete answer. Optional `scope` (`all`, `metadata`, `code`) narrows the search: on `CommonModule.Calc`, `metadata` finds 2 references and `code` finds 1, each with a `**Partial search:**` paragraph instead of a total. The Russian type token also works: `objectFqn="Справочник.Catalog"` normalizes to `Catalog.Catalog`.

**Result.** Returned as an embedded Markdown resource (`ResponseType.MARKDOWN`), not JSON. Header `# References to <fqn>`, a `**Total references found:** N` line, an optional `**Scan incomplete:** ...` paragraph directly after the count (only when the BSL scan was incomplete: adopted copies in extensions could not be searched because the search scope was not ready or could not be determined, or the code index or an extension could not be inspected, or EDT skips its checks in a project of the scope; the count may then be low), a flat list of metadata references (`- <path> - <feature>`), and, when present, a `### BSL Modules` section listing each module with `[Line X; Line Y; ...]`. Real output for `Catalog.Catalog` (9 refs):
```markdown
# References to Catalog.Catalog

**Total references found:** 9

- Catalog.Catalog - Fields.Parent.Type - Type: types
- Catalog.Catalog - Fields.Ref.Type - Type: types
- Catalog.Catalog - Input by string - Description
- Catalog.Catalog - Input by string - Code
- Catalog.Catalog.Form.ItemForm.Form - Attributes.Object.Type - Type: types
- Catalog.Catalog.Form.ItemForm.Form - Items.Attribute.Data path - Type: types
- Catalog.Catalog.Form.ItemForm.Form - Items.Code.Data path - Type: types
- Catalog.Catalog.Form.ItemForm.Form - Items.Description.Data path - Type: types
- Configuration - Catalogs - catalogs
```
Key checks: total count matches the list length; self-references (within `Catalog.Catalog` itself and its forms) are intentionally kept (EDT shows them); the Configuration containment reference is present; produced-type references are tagged `Type: ...`. No `### BSL Modules` section here because TestConfiguration has no BSL that uses this catalog — pick an object that is referenced in code to exercise the line-number path.

**Event subscriptions.** A subscription whose source is a type set (`CatalogObject`, `DefinedType.X`) that includes the object is listed after the references, in `### Event subscriptions that cover this object by a type set`, as `- EventSubscription.X - source CatalogObject - event BeforeWrite - handler CommonModule.M.Method`. It is not counted. A source that names the object stays an ordinary reference. The fixture has no subscriptions: create one with `create_metadata` and set `source` to `{"types":[{"kind":"CatalogObject"}]}`.

**Gotchas.**
- **Structured error contract.** Failures arrive via `ToolResult.error(...)` → `{success:false, error:"..."}` with `isError:true`, NOT as Markdown. A **sub-object FQN** (more than two segments, e.g. `Catalog.Catalog.Attribute.Foo`) yields a specific guided error: "Object not found: ... find_references only supports top-level metadata objects ... Sub-objects such as attributes, forms, commands and tabular sections are not supported". A plain unknown two-segment FQN gives the shorter `Object not found: <fqn>`. Unknown project → `Project not found: <name>`.
- **Top-level only.** Resolution goes through `MetadataTypeUtils.findObject` (English/Russian, singular/plural type token). The object **NAME** segment is programmatic and never translated — only the leading TYPE token may be Russian (`Справочник`/`Catalog`). Do not pass a translated name.
- **`limit` is an overall bound, not per-category.** A result with `**References shown:**` / `**Search stopped early:**` is a lower bound, never the full set. Test the bound with `limit=1` on `Catalog.Catalog` (9 refs): one row plus the stop paragraph; `limit=9` gives the complete `**Total references found:** 9`.
- **A BSL row can say `line not resolved`.** The index holds a place in the syntax tree, not a line. Lines are read after the index walk, from the module text parsed by EDT's grammar and, where that is not enough, from the loaded module. When the time budget ends first, the module is still listed without a line and `**Lines not resolved:**` says so.
- **Internal/technical refs are filtered.** `dbview`, derived command interface (`cmi`+`deriveddata`), and paths starting with `Value types` / `Form context` / `Db view defs` / `Standard commands` are dropped by design — expect the count to be smaller than a raw cross-reference dump.
- **Flaky output channel.** If the result text arrives garbled or as a bare `Error`/`Done` instead of the Markdown payload, do NOT retry-spam. Re-verify independently: check `D:\WS\EDT\.metadata\.log` (it logs the full request/response) and confirm the server is up (`:8765` / `get_edt_version`). Trust the log over the echoed text.
