# get_metadata_details — how to test

**Purpose.** Returns detailed properties of one or more metadata objects from a 1C configuration, one Markdown section per requested FQN. `full=false` (default) gives a Basic Properties block + a Synonym table + the object's containment collections (Attributes, Tabular Sections, Forms, Commands, …) in compact form; `full=true` dumps *all* EMF properties plus extended (10-column) attribute tables and per-tabular-section sub-tables. Source: `GetMetadataDetailsTool.java` → `MetadataFormatterRegistry.format` → `UniversalMetadataFormatter` (dynamic EMF reflection; there are no per-type formatters). Read-only.

**Preconditions.**
- Live EDT (non-elevated copy), MCP on `:8765`, workspace `D:\WS\EDT`, project `TestConfiguration` open and `State=ready` (verify with `list_projects` — after a `-clean` redeploy the index rebuilds and reads come back empty/partial until ready).
- `TestConfiguration` is small (`Catalog.Catalog`, `CommonModules` `Error`/`OK`, one form). `Catalog.Catalog` has an attribute `Attribute`, a form `ItemForm` and a template `Invoice`. Open `TestConfiguration.tests` too to check the adopted copy. `IRP` is a big real config — use it only for stress/variety.
- Runs on the SWT UI thread (`Display.syncExec`) and reads the in-memory `Configuration` via `IConfigurationProvider` — no open editor, cursor, or transaction needed. Does NOT mutate the model or disk; no revert needed.

**Call (real).**
```
get_metadata_details(
  projectName="TestConfiguration",
  objectFqns=["Catalog.Catalog"])
```
Other args (optional): `full` (boolean, default false — pass `true` for the all-properties dump), `language` (synonym language code, e.g. `"en"`/`"ru"`; defaults to the configuration's default-language code). `objectFqns` is a **required array** — you can request several objects in one call, and Russian TYPE tokens are accepted (`Справочник.Catalog`).

**Result.** Markdown resource (`ResponseType.MARKDOWN`, filename `metadata-details-<projectname>.md`), NOT JSON. A top `# Metadata Details: <project>` heading, then for each FQN a `## <Type>: <Name>` block followed by a `\n---\n` separator. Expected basic card with the test extension loaded (see `tests/e2e/resources/stdio-read-windowed.json` for the full card):
```
# Metadata Details: TestConfiguration

## Catalog: Catalog


### Basic Properties

| Property | Value |
|---|---|
| name | Catalog |
| synonym | Catalog |

### Synonym

| Language | Value |
|---|---|
| en | Catalog |

### Attributes

| Name | Synonym | Type |
|---|---|---|
| Attribute | Attribute | String(10, Variable) |

### Forms

| Name | Synonym | Form Type |
|---|---|---|
| ItemForm | Item form | Managed |

### Templates

| Name | Synonym | Type | FQN |
|---|---|---|---|
| Invoice | Invoice | SpreadsheetDocument | Catalog.Catalog.Template.Invoice |

**Origin:** core
**Adopted copies:** Read this object separately in TestConfiguration.tests.

---
```
Bilingual TYPE token works — `objectFqns=["Справочник.Catalog"]` returns the identical `## Catalog: Catalog` block (the Russian `Справочник` is normalized to the English singular `Catalog` via `MetadataTypeUtils.toEnglishSingular`; the object NAME `Catalog` is programmatic, never translated).

A single bad FQN does not fail the call: valid entries still render, and per-object failures appear in a dedicated `## Errors` table at the end. For `objectFqns=["Справочник.Catalog","Catalog.DoesNotExist"]`, require the valid Catalog section plus this failure row:
```
## Errors

| FQN | Status | Reason |
| --- | --- | --- |
| Catalog.DoesNotExist | ERROR | Object not found: Catalog.DoesNotExist |
```
An invalid address likewise produces an `ERROR` row naming its FQN and reason; assert the table cells rather than inline error prose. Cells escape pipes and newlines.

**Gotchas.**
- **Form header.** Read `Catalog.Catalog.Form.ItemForm` using English and Russian structural tokens; both must render `# Form Structure: Catalog.Catalog.Form.ItemForm`. Preserve programmatic Names; never assert the EMF collection token `forms` in the header.
- **Property rows use model feature names.** Check `name`, `synonym`, `serverCall`, `returnValuesReuse` and `lineNumberLength` with their exact case. Keep display labels in section headings and collection columns.
- **`full=true` expands the card.** Basic mode emits `### Basic Properties` (`name`/`synonym`), a `### Synonym` language/value table, and compact 3-column collection tables (Attributes = Name|Synonym|Type; Forms = Name|Synonym|Form Type; Commands = Name|Synonym|Group). `full=true` replaces Basic Properties with an `### All Properties` reflection dump, expands Attributes to a **10-column** table (Name, Synonym, Type, Indexing, Fill Checking, Full Text Search, Password Mode, Multi Line, Quick Choice, Create On Input), and renders each tabular section as a `#### <TS name>` sub-block with its own properties table + nested `**Attributes:**` table. Standard attributes are emitted via a dedicated path, not the generic collection loop. If you change any of these tables, re-run — the synonym table format is also asserted by e2e (`tests/e2e/tools/test_get_metadata_details.py`, with the language-CODE echo in `test_create_metadata.py`).
- **Per-object table errors differ from tool-level failures.** Match the dedicated `## Errors` table and its `FQN` / `Status` / `Reason` columns; the overall Markdown call still succeeds without a tool-error flag. Genuine tool-level failures arrive as `ToolResult.error(...)` JSON: `{"success":false,"error":"…"}` with MCP `isError:true`.
- **Tool-level (structured) error triggers:** missing/empty `projectName` → `"projectName is required"`; missing/empty `objectFqns` → `"objectFqns is required (array of FQNs like 'Catalog.Products')"`; project not in workspace → `"Project not found: <name>"`; no configuration provider / no configuration model → `"Configuration provider not available"` / `"Could not get configuration for project: <name>"`; an exception on the UI thread → `ToolResult.error(e.getMessage())`. Success-path Markdown has no `success` field — assert on the `# Metadata Details:` heading or a table.
- **Bilingual / synonym keying.** `language` and the per-object synonym are keyed by the language CODE (`en`/`ru`), never by the `Language` object's name (`MetadataLanguageUtils.resolveLanguageCode`). With no `language` arg, the default-language code is used; if the config has no default language it falls back to the first configured language's code (not a hardcoded `"ru"`). TestConfiguration is single-language `en`, so the `### Synonym` table shows one `en` row. An attribute with no synonym in the chosen language shows the first non-empty synonym, else blank.
- **Multiple FQNs are independent.** Each FQN is formatted in its own `##` block separated by `---`; one not-found object does not abort the others. Use this to batch-inspect several objects in one call.
- **UI-thread tool — don't hammer it concurrently** with other `Display.syncExec` tools (`get_form_screenshot`, `get_content_assist`, `get_symbol_info`). If the output channel garbles (a bare `Error`/`Done` instead of the tables), do NOT retry-spam — re-verify against the EDT log `D:\WS\EDT\.metadata\.log` (records the full request/response) and trust it over the dropped echo. (Both live calls here returned clean.)
