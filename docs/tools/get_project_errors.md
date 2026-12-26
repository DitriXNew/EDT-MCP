# get_project_errors

Find detailed validation errors and warnings in an EDT project. Parameters and examples: get_tool_guide('get_project_errors').

Skill: `edt-work-through-tools`: load it by name, or resources/read `skill://edt-work-through-tools/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | — | string | Filter by EDT project name; omit to scan all projects (optional) |
| severity | — | string (one of: ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, NONE) | Filter by one exact severity (optional); NONE is the level of a marker EDT stores without a severity, not 'all levels' - omit severity for every level |
| checkId | — | string | Filter by check-id substring; matches the symbolic id (e.g. 'ql-temp-table-index') or short UID (e.g. 'SU23') (optional) |
| objects | — | array | Loose case-insensitive SUBSTRING match against the reported location; mutually exclusive with objectFqns. |
| objectFqns | — | array | EXACT model addresses; mutually exclusive with objects. A MEMBER address (Catalog.Products.Attribute.Weight) widens the scan to its OWNING object - EDT indexes the marker there - so the result can carry problems from elsewhere in that object. Returns objectsNotFound / objectsUnsupported. |
| limit | — | integer | Max problems per page; default 100, max 1000 (optional) |
| offset | — | integer | Skip this many matching problems - the next page; default 0 (optional) |
| responseFormat | — | string (one of: concise, detailed) | Output verbosity (optional): concise (default) = leaner table; detailed = adds stored Offset/Length and 'Has docs' |
| modules | — | array | Modules as {fqn, moduleType} items; omit moduleType when the object has only one module. moduleType: One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. |

## Guide
Lists EDT configuration problems (validation markers: the same set EDT shows in its *Configuration Problems* view) as a Markdown table, with optional filters. All parameters are optional; with none, every problem across every project is listed, one page of `limit` rows at a time: the report always says how many problems match in total and which `offset` fetches the next page.

## When to use
- Triage validation errors/warnings after editing code or metadata.
- Get a structural locator (`fqn` + `moduleType` + `Line`) for a BSL problem to feed straight into `read_module_source` or `set_breakpoint`.
- Narrow to one object (`objects` for a loose fragment, `objectFqns` for an exact address), one check (`checkId`) or one severity band (`severity`) while iterating on a fix.
- Verify that the objects you are about to filter on actually exist: `objectFqns` reports every address that resolves to nothing.
- For just the totals (counts per severity, no detail) prefer `get_problem_summary`; it also counts by check, module or object (`groupBy`).
- On a large project, start from the overview and then ask precisely: `get_problem_summary` with `groupBy: "check"` lists every check code with its count and how many modules it hits; `groupBy: "module"` lists the modules with their counts and top checks (add `checkId` to see the modules of ONE check, `modules` to see the checks of chosen modules); then call this tool with that `checkId` and `modules`.

## Parameter details
- `projectName` - EDT project name. Omit to scan all projects. An unknown project returns an error; a closed one is refused (`Project is closed`); a project still indexing returns a not-ready error.
- `severity` - one of `ERRORS`, `BLOCKER`, `CRITICAL`, `MAJOR`, `MINOR`, `TRIVIAL`, `NONE` (case-insensitive). An out-of-set value is rejected (the filter is never silently widened to "all"). Matches that exact severity only (it is not a >= threshold). `NONE` is a level of its own - the one EDT gives a marker stored without a severity - NOT "all levels": omit `severity` for every level. When the severity filter leaves nothing but the same filters match problems at other levels, the report says so with a count per level instead of reading like a clean scope.
- `checkId` - case-insensitive substring matched against EITHER the symbolic check id (e.g. `ql-temp-table-index`) OR the short UID (e.g. `SU23`). The short UID alone is rarely what you want, so the symbolic id is matched too.
- `objects` - LOOSE filter: an array of object FQN fragments, nested ones included (`Catalog.Products.Form.ItemForm`, `Catalog.Products.TabularSection.Goods.Attribute.Price`). Matching is a case-insensitive SUBSTRING test against the reported object location, after every structural token this filter knows has been normalized to both languages (see the bilingual note below for the catalogue and its one exception). Deliberate fragments are supported (`Catalog.Prod` selects `Catalog.Products`' problems), so an entry that matched nothing is NOT reported back - a fragment and a typo are indistinguishable here. Mutually exclusive with `objectFqns`.
- `objectFqns` - EXACT filter: an array of full model addresses, each resolved against the model before the marker scan. Mutually exclusive with `objects`. The response is a machine-readable payload in `structuredContent` (see *Exact addressing* below).
- `modules` - an array of `{fqn, moduleType}` items, as shown in the `fqn` / `moduleType` columns (`{fqn: "CommonModule.Sales"}`; omit `moduleType` when the object has only one module). Needs `projectName`. Each item is resolved against the model, Russian tokens included; an unknown object or a kind it lacks is refused. AND-ed with every other filter and applied before `limit`. A problem without a BSL module never matches. A module of a valid kind that was never written is reported as such instead of reading like a clean module.
- `limit` - max rows per page; default 100, max 1000. It counts problems, not characters.
- `offset` - how many matching problems to skip: the page starts at the next one (default 0). Every matching problem is counted, so the `**Found:**` line carries the TOTAL and, when the page is not the whole result, the window and the next offset: `**Found:** 245 (showing 101-200 of 245; next page: offset=200)`. A page is never cut mid-list: if its rows would pass the response size limit (~100,000 characters), the table stops at a row boundary and says that the rest start at the named offset. An offset past the last problem is reported with the total, not as "No Errors Found". Pages follow EDT's marker order; if EDT re-validates between two calls, rows can shift - restart from offset 0 when that matters.
- `responseFormat` - `concise` (default) or `detailed`. `concise` trims tokens by dropping the secondary `Has docs` column; every actionable column (`Description`, `Location`, `fqn`, `moduleType`, `Line`, `Check code`, `Fix registered`) and the unresolved-marker warnings are kept. `detailed` adds `Has docs` (true when `get_check_description` has detail for that check). An absent/unrecognized value defaults to `concise`.

## Output columns
`Description` | `Location` | `fqn` | `moduleType` | `Line` | `Check code` | `Fix registered` | (`Has docs`, detailed only). `fqn` + `moduleType` + `Line` are filled for a problem in a BSL module (empty for metadata-only problems). A file outside the metadata tree (`.project`, `DT-INF/PROJECT.PMF`, a base form's module) shows its project-relative name in `fqn` and `outsideMetadata` in `moduleType`; the `objectFqns` payload rows carry `file` + `outsideMetadata: true` instead. `Check code` shows the symbolic id when known, else the short UID. `Fix registered=interactive` means all registered fixes require the IDE. `Fix registered=yes` means the check has a potentially automated fix registered — it is NOT a promise that this exact marker will produce an applicable fix (context-specific filtering inside `apply_quick_fix` can still yield none for a particular occurrence even when its check type is registered here). Pass that row's `Check code` (+ `fqn`, `moduleType`, `Line` to narrow) to **`apply_quick_fix`** to try applying it (EDT markers have no opaque per-marker id); read its error if it turns out not to be applicable. `Has docs=true` means `get_check_description` has detail for that check (`Has docs` appears only with `responseFormat: detailed`).

## Exact addressing (`objectFqns`)
Use this when the address is something you believe exists and a wrong answer would mislead you. Each entry must be the FULL address of ONE model node; the tool resolves it with the same resolvers the write tools use, and only the addresses that resolved scope the marker scan.

Supported address families:
- top-level objects and their mdclass members - `Catalog.Products`, `Catalog.Products.Attribute.Weight`, `Catalog.Products.TabularSection.Goods.Attribute.Price`;
- owned and common FORMS - `Catalog.Products.Form.ItemForm`, `CommonForm.Settings`;
- real FORM MEMBERS down to the leaf - `Catalog.Products.Form.ItemForm.Attribute.Object`, `CommonForm.Settings.Field.Code`, `...Form.ItemForm.Handler.OnCreateAtServer` (the leaf is looked up in the form content model, so a typo in the LEAF is reported, not absolved by the form containing it). The KIND token is part of the address too: `...Form.ItemForm.Button.Code` where `Code` is a FIELD is reported in `objectsNotFound`, not answered with an empty problem report. In an ITEM-LEVEL handler address that applies to the OWNER's kind as well: `...Form.ItemForm.Button.Code.Handler.OnChange` is a miss for the same reason (`Command` is a legal owner, e.g. `...Form.ItemForm.Command.Post.Handler.Action`);
- `Subsystem` chains - `Subsystem.Sales.Subsystem.Orders`;
- `Predefined` items - `Catalog.Products.Predefined.Sample`;
- XDTO at PACKAGE level only - `XDTOPackage.Exchange`.

The response carries, next to the Markdown `report`:
- `objectsResolved` - the addresses that resolved and therefore scoped the scan;
- `objectsNotFound` - the addresses that resolve to nothing. A partial miss is normal and is reported next to the results: two addresses, one good and one misspelt, return the good one's problems AND name the misspelt one.
- `problemsFound` / `problemsTotal` / `hasMore` / `nextOffset` - the rows of this page, the matches over every page, whether more remain, and the `offset` that fetches them;
- `objectsUnsupported` - `{fqn, reason}` for an address this filter cannot scope at all. Today that is exactly the XDTO MEMBER shapes (`XDTOPackage.P.ObjectType.T`, `XDTOPackage.P.Property.N`, `XDTOPackage.P.ObjectType.T.Property.N`): EDT reports every problem of a package on the package itself (`XDTOPackage.P.Package`), so a member address can never match a marker. That is a different fact from "this member does not exist", so it is never reported as `objectsNotFound` - scope to `XDTOPackage.P`, or call `validate_xdto_package`.

Matching is segment-boundary scoped: a problem belongs to a resolved address when its location IS that address or something strictly under it (so `CommonModule.Calc` also catches the `CommonModule.Calc.Module` problems, and a form catches its whole content).

A MEMBER address answers with its OWNER's problems: EDT indexes a marker on the object it belongs to, never on a member inside it: an attribute with no type produces `md-legacy-emf-check` markers whose location is the owning `Catalog.Products`, and a form item's dangling event handler produces a `form-legacy-check-event-handler` marker on the form content, `Catalog.Products.Form.ItemForm.Form`. Scoping by the member alone would hand you a false all-clear. So `Catalog.Products.Attribute.Weight` reports `Catalog.Products`' problems and `...Form.ItemForm.Field.Code` reports that FORM's problems; the `Location` column always shows which node each row really came from.

If no project in scope could answer - its metadata model is not readable (still indexing, closed, not a 1C:EDT project), or the only project in scope failed to answer - the call is REFUSED with an error instead of declaring every address missing. The same refusal covers a single address: if a project could not decide it (a form whose CONTENT model could not be read, or a resolve pass that threw) and no other project resolved it, the call is refused naming that address. A failed attempt decides nothing, so it is never reported as `objectsNotFound`.

With no `projectName` each project is scoped by the spellings that resolved IN IT (two projects may store one address differently); a project where nothing resolved contributes no rows.

A name written with `ё` also resolves against the stored `е` form (`create_metadata` normalizes `ё`->`е` in Names by default), exactly as the write/delete tools do, and the scan is then scoped by the spelling that really resolved - the verdict lists still echo your own spelling back. This includes a PREDEFINED item, whose own lookup carries that fallback: `Catalog.Goods.Predefined.Мёд` resolves an item stored as `Мед` and the scan is scoped by the STORED name. The same applies to a HANDLER's event, which is accepted in either language: the scan is scoped by BOTH spellings the matched event carries, so `...Handler.ПриИзменении` still finds the problems an English-language project reports under `...Handler.OnChange`. A form COMMAND has no event - its handler leaf is the fixed `Action` token - so that address is scoped by `Action` AND `Действие` alike.

## Bilingual (ru/en) note
Both object filters normalize the STRUCTURAL tokens of an address to both languages - the leading TYPE token and the nested KIND tokens of every grammar that can appear in a marker location: mdclass members (`Attribute`/`Реквизит`, `TabularSection`/`ТабличнаяЧасть`, `Command`/`Команда`, ...), forms and their content (`Form`/`Форма`, `Field`/`Поле`, `Button`/`Кнопка`, `Handler`/`Обработчик`, ...), `Subsystem`/`Подсистема`, `Predefined`/`Предопределенные`, and the trailing content segments `Module`/`Модуль` and `Package`/`Пакет`. Each FQN is expanded to an all-English and an all-Russian form before matching, so `Document.SalesOrder.Form.DocumentForm` and `Документ.ПродажаТоваров.Форма.ФормаДокумента` both resolve whatever language the marker location is rendered in.

The ONE exception is the XDTO MEMBER grammar (`XDTOPackage.P.ObjectType.T`, `XDTOPackage.P.Property.N`), and it is deliberate: `XdtoWriter` accepts only the English tokens, EDT ships no Russian marker spelling for them, and no XDTO problem is ever reported on a member in the first place - so instead of inventing an alias, `objectFqns` answers such an address with `objectsUnsupported`. The XDTO PACKAGE level is normalized like everything else (`XDTOPackage.P`, and the `Package`/`Пакет` content segment EDT really renders).

Name segments must be the real programmatic names, not synonyms.

For an EXACT `objectFqns` address the offset is known, so the structural segments are the even ones and the NAME segments are copied verbatim: an object literally called `Форма` is never translated, and the scope stays on the object you addressed.

For a LOOSE `objects` fragment the offset is NOT known - the entry may start on a type, on a nested kind, or on a name - so the fragment is expanded at BOTH segment offsets. One of those readings treats the odd segments as structural, which means a name that happens to spell a kind token can be translated: filtering by `Catalog.Form` will also select a sibling catalog named `Форма`. That is the over-match any substring filter risks, never a claim about existence. When you need the exact object, use `objectFqns`.

## Examples
- All problems in one project: `{projectName: "MyConfig"}`.
- Errors only: `{projectName: "MyConfig", severity: "ERRORS"}`.
- One check across all projects: `{checkId: "ql-temp-table-index"}`.
- Loose scope by fragment: `{objects: ["Catalog.Products", "Document.SalesOrder"]}`.
- Loose scope on one form: `{objects: ["Catalog.Products.Form.ItemForm"]}`.
- Russian type name: `{objects: ["Справочник.Номенклатура"]}`.
- Russian nested FQN: `{objects: ["Справочник.Номенклатура.Форма.ФормаЭлемента"]}`.
- Exact addresses, misses reported: `{objectFqns: ["Catalog.Products", "Catalog.Typo"]}` -> `objectsNotFound: ["Catalog.Typo"]`.
- Exact form member: `{objectFqns: ["Catalog.Products.Form.ItemForm.Attribute.Object"]}`.
- XDTO package (member addresses are rejected as unsupported): `{objectFqns: ["XDTOPackage.Exchange"]}`.
- One module you just edited: `{projectName: "MyConfig", modules: [{fqn: "CommonModule.Sales"}]}`.
- The next page of a long result: `{projectName: "MyConfig", limit: 100, offset: 100}`.

## Gotchas
- A `Checks skipped` line names each project whose checks EDT skips (setting `Disable massive checks computation`, or `-DdisableProjectChecks`): problems may be missing there, so an empty answer is not a clean project. With the setting on, `revalidate_objects` with `objects` still checks the objects you name.
- A `Still building (markers may be incomplete)` line, on a call without `projectName`, names each project EDT is still building; a named project that is building is refused instead.
- Markers whose location cannot be resolved are NOT dropped: without an `objects` filter they appear with a `<unresolved: project>` placeholder (a trailing warning counts them); with an `objects` filter they are excluded (membership cannot be tested) and a separate warning counts them. Run `clean_project` / `revalidate_objects` to refresh stale markers.
- `severity` matches exactly; to see everything at or above a level, omit it and read the `Check code` / severity yourself, or call once per band.
- The `objects` match is a substring of the location, so an overly short fragment can over-match, and a MISSPELT entry silently matches nothing and reads exactly like a clean object. That is inherent to a substring filter: when you need to know whether the object exists, use `objectFqns`.
- Passing both `objects` and `objectFqns` is rejected: they answer different questions and combining them would silently apply one semantics to the other's entries.
- `objectFqns` changes the response format: the Markdown report moves into the `report` field of the `structuredContent` payload (the warnings are mirrored there as blockquotes for a human reader). A call without `objectFqns` returns Markdown exactly as before.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
