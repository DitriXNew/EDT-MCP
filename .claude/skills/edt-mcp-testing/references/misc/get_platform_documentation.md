# get_platform_documentation — how to test

**Purpose.** Returns 1C:Enterprise *platform* documentation (not your configuration) as Markdown: for a platform **type** (`Array`/`Массив`, `ValueTable`/`ТаблицаЗначений`, `Structure`) it lists Type Info flags, collection element types, constructors, methods, properties and events; for a **builtin** global function (`Message`/`Сообщить`, `Format`) it lists category, return-value flag, parameter sets (overloads) and return type. Source: `GetPlatformDocumentationTool.java`. Data comes from EDT's platform type model (`IEObjectProvider.Registry` over `McorePackage.Literals.TYPE`/`TYPE_ITEM` for types, `METHOD` for builtins) — independent of your config objects.

**Preconditions.**
- Live EDT (non-elevated copy), MCP on `:8765`, workspace `D:\WS\EDT`, project `TestConfiguration` open and `State=ready` (check `list_projects` first).
- `projectName` is **optional** and only selects the *platform version* used to pick the type provider. If omitted, the tool uses the first available workspace project's version, falling back to `Version.LATEST`. It does **not** read config objects, so any open project (`TestConfiguration` or `IRP`) is fine; you still want the workspace open so the provider registry is populated.
- Runs on the UI thread (`Display.syncExec` via `PlatformUI.getWorkbench().getDisplay()`). After a `-clean` redeploy give the workbench a moment; an empty provider yields "no types found" rather than a crash.
- Read-only. Does **not** mutate the model or disk. No revert needed.

**Call (real).** A known type, methods only, capped:
```
get_platform_documentation(
  typeName="Array",
  projectName="TestConfiguration",
  memberType="method",
  responseFormat="detailed",
  limit=8)
```
`responseFormat` defaults to `concise`; use `detailed` to inspect the parameter lines shown below.
Required arg is only `typeName`. Others: `category` (`type` default | `builtin`), `memberName` (case-insensitive partial filter on method/property/event names — matches EN name, RU name, or display name), `memberType` (`all` default | `method` | `property` | `constructor` | `event`), `language` (`en` default | `ru` — switches which of EN/RU is the primary `# Header` and member name; both are always shown as `EN / RU`), `limit` (default 50, hard cap 200), `projectName` (version only).

**Result.** `ResponseType.MARKDOWN` — delivered as a resource (`embedded://doc-<typename>.md`,
e.g. `doc-array.md`; the name is `getResultFileName`), NOT JSON, NO YAML frontmatter (plain Markdown body).
The excerpt below illustrates the detailed output contract. It is adapted from an earlier live capture;
the qualified direction markers reflect the renderer contract, rather than a fresh live run:
```
# Array / Массив

**Type Info:**
- Iterable: Yes
- Index accessible: Yes
- Created by New: Yes

**Collection element types:** Arbitrary

## Methods

### Add / Добавить

**Parameters:**
- `Value` (Arbitrary) - *optional* - *out (per platform model; may be inaccurate)*

### Count / Количество

*Returns a value*

**Returns:** Number

### Find / Найти

*Returns a value*

**Parameters:**
- `Value` (Arbitrary) - *out (per platform model; may be inaccurate)*
**Returns:** Number | Undefined

*Results limited to 8 items.*
```
A **builtin** excerpt (`category="builtin"`, `typeName="Message"`, `responseFormat="detailed"`),
adapted to the same contract:
```
# Message / Сообщить

**Category:** Built-in function (global method)

*Procedure (no return value)*

## Parameters

**Parameters:**
- `MessageText` (String) - *out (per platform model; may be inaccurate)*
- `Status` (MessageStatus) - *optional* - *out (per platform model; may be inaccurate)*
```
Section order for a type: `# <Name>` → `**Type set:** …` (only when the query named a metadata type set)
→ `**Type Info:**` → `**Collection element types:**` (only if any) → `## Constructors` → `## Methods`
→ `## Properties` → `## Events` (sections appear only when present and when `memberType` allows them).
Parameter lines have this form:
```
- `Name` (Type1 | Type2) - *optional* - *out (per platform model; may be inaccurate)*
```
`*optional*` appears when the model records a default value. The qualified `out` marker appears only for
`Parameter.isOut() == true`; it reports the model flag, not a verified direction or pass-by-reference guarantee.
EDT marks input-only arguments of `StrFind` / `СтрНайти` and `ValueTable.Find` / `ТаблицаЗначений.Найти` this way,
as well as the genuine output argument `String` / `Строка` of `InputString` / `ВвестиСтроку`.
For `InputString`, that argument receives the entered text; its separate Boolean return reports success.
Both languages use the same English qualification. No marker means the model flag is false; it does not establish
that a parameter is input-only. Check the syntax helper for the actual argument semantics.
A trailing `*Results limited to N items.*` is appended only when the combined member count hits `limit`.

**Gotchas.**
- **A metadata TYPE SET resolves to the generic type behind it.** `CatalogObject`/`СправочникОбъект`, `CatalogRef`, `DocumentObject`, `EnumRef`, the `*Manager` / `*RecordSet` / `*RecordKey` sets — all bilingual — render the API every object of that kind shares. The `# <Name>` header is the generic platform type (`CatalogObjectCatalogName / СправочникОбъектИмяСправочника`) and a `**Type set:** <what you asked for>` line follows it (kept in `concise` too). Ask for the SET, never for a concrete object (`CatalogObject`, not `CatalogObject.Валюты`). `AnyRef`/`ЛюбаяСсылка` is the one set that documents nothing and says so.
- **Not-found is a real `isError`, and every name it lists resolves.** A miss returns `{success:false,error}` with `isError:true`, the actionable listing kept as the error body:
  - type miss → `Type not found: <name>`, then `Did you mean: …?` when close names exist, then `Available types (N shown of TOTAL candidate names, English and Russian; every name listed here resolves):` and bullets.
  - builtin miss → `Built-in function not found: <name>` + `Available global methods (N shown of TOTAL candidate names …)` + bullets.
  The two numbers mean different things, on purpose: **TOTAL** is how many names this lookup considered (deduplicated, already without the ones that answer nothing), **N** is how many of them PASSED a real resolution check and are therefore printed — so a name you read in the list can be queried as-is, while the total is not a claim that every published name resolves. `Did you mean` tolerates a misspelling (bounded edit distance) once nothing matches by prefix/substring. Names that answer nothing (`AnyRef`) never appear. A miss on a name the platform DOES know is never reported as "not found" — and the two ways that happens get different answers, because their next steps differ: a set that documents nothing at all (`AnyRef`) answers `No documentation for type set: <name>` (retrying is pointless — ask for one of the sets it unions), while a set whose documented target is registered but could not be resolved answers `Documentation unavailable for type set: <name>` (usually a model that is not fully loaded — retrying is the right move).
- **Genuine error contract.** Real failures arrive as `{success:false, error:"…"}` with `isError:true`. Concrete cases: `typeName is required` (missing/empty required arg); `Invalid memberType: '<x>'. Must be one of: …`; `Unknown category '<x>'. Supported: 'type', 'builtin'`; `Could not get type provider. Make sure EDT workspace is open.` / `Could not get method provider…` (registry empty — e.g. workbench not ready); plus any exception message caught on the UI thread.
- **Bilingual — both names always shown; `language` only reorders.** Headers and members render `EN / RU` (e.g. `Add / Добавить`, `Count / Количество`). `language="ru"` makes RU primary and EN the alternate; if a name has no RU variant only one token shows. `typeName`/`memberName` lookup is **dialect-agnostic**: you can pass `"Массив"` or `"Array"`, `"Сообщить"` or `"Message"` — matching is case-insensitive against EN name, RU name, full QN, and last QN segment. This is the platform type model, so unlike `search_in_code` (literal, other family) it is not language-locked.
- **`memberName` is a partial, multi-field filter.** It substring-matches (case-insensitive) the display name OR the EN name OR the RU name, so `memberName="Add"` finds `Add`/`Добавить` and `memberName="Кол"` finds `Count/Количество`. Combine with `memberType` to narrow further.
- **`limit` cap = 200.** Values above 200 are clamped; a non-numeric `limit` falls back to 50. The count spans all member sections combined (constructors + methods + properties + events), not per-section.
- **`category` only accepts `type` or `builtin`.** `builtin` ignores `memberName`/`memberType`/`limit` (it documents one whole global function). For type-member events, properties etc. use `category="type"` (the default).
- **Flaky output channel.** If the result text drops to a bare `Error`/`Done` or looks garbled/duplicated, do NOT retry-spam — re-verify from the EDT log `D:\WS\EDT\.metadata\.log`, which records the full request/response. After a `-clean` redeploy the provider may be momentarily empty (yields the "no types/methods found" listing) until the platform model loads.
