# search_in_code

Full-text search across BSL modules: literal by default, a regex only with isRegex=true and fullScan=true together. Matching is textual and NOT ru/en dialect-aware, so a query in one BSL language will not find the other spelling - for a symbol's usages use find_references, for where it is defined use go_to_definition. Parameters and examples: get_tool_guide('search_in_code').

Skill: `edt-bsl-code`: load it by name, or resources/read `skill://edt-bsl-code/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| query | yes | string | Search string or regex pattern (required); matched literally unless isRegex=true |
| allOf | — | array | Keep files containing every extra pattern (up to 16, same flags). Only query hits count. |
| caseSensitive | — | boolean | Case-sensitive search. Default: false |
| isRegex | — | boolean | Treat query as a regular expression; requires fullScan=true. Default: false |
| fullScan | — | boolean | Read every module instead of asking EDT's text index; slow on a large project. Default: false |
| includeTextTemplates | — | boolean | Include saved Template.txt text templates (default: false); requires isRegex=false. Required for metadataType=commonTemplates. Limits: 256 KiB/template, 4 MiB total; skipped templates make results incomplete. |
| limit | — | integer | Max matches (full/lines) or file rows (files). Default: 100, max: 500 |
| maxResults | — | integer | Deprecated alias for 'limit'. Default: 100, max: 500 |
| offset | — | integer | Skip matching lines (full/lines) or files (files) in path order. Default: 0 |
| contextLines | — | integer | Lines of context before/after each match. Default: 2, max: 5 |
| metadataType | — | string | Filter by metadata type (e.g. 'documents', 'catalogs', 'commonModules'). See guide for the full list. |
| objects | — | array | Loose case-insensitive SUBSTRING match against each hit's FQN ('Catalog.Goods', 'CommonModule.Calc'); mutually exclusive with objectFqns. |
| objectFqns | — | array | EXACT model addresses; a file matches when its object is the address or under it. Mutually exclusive with objects; unknown addresses are reported as objectsNotFound. |
| moduleTypes | — | array | Only modules of these kinds, e.g. ['ManagerModule']; text templates are excluded. One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. |
| waitSeconds | — | integer | Seconds to wait inline before returning a jobId (0-25, default 20) |
| outputMode | — | string (one of: full, lines, count, files) | Output mode: 'full' (matches with context, default), 'lines' (one 'name:line [method]: text' row per match, no context), 'count', or 'files' |

## Guide
Literal or regex full-text search across every BSL module (`*.bsl`) under `src/`. Opt in to saved text templates with `includeTextTemplates=true` (literal search only). Returns context, compact locations, counts or file pages. Every hit is named by its module address: the owner `fqn` plus the `moduleType` (`CommonModule.Calc Module`, `Document.SalesOrder.Form.Main Module`).

## When to use
- Find a literal string, comment, message, or (with `fullScan=true`) regex pattern in BSL source.
- Scope a query to objects (`objects`, `objectFqns`), module kinds (`moduleTypes`) or one metadata family (`metadataType`).
- Use `outputMode='count'` or `'files'` first for a cheap overview before pulling full context; `'lines'` lists hits as one `name:line [method]: text` row when you need locations, not context.
- Open a hit with `read_module_source` / `read_method_source`, passing its `fqn` and `moduleType`.
- Finding where a method is defined when its module is unknown: try `semantic_search` with the method name first, it lists exact-name matches first. A regex over method headers here is the route when semantic search is unavailable, the method is outside its indexed scope, or it finds no exact-name match.

## When NOT to use (ru/en dialect trap)
Matching is **purely textual and NOT dialect-aware**. A query in one BSL language will not match its other-language spelling: searching the English `Procedure` will NOT find a module written with the Russian keyword `Процедура`, and vice versa. To locate an identifier (method, variable, object) regardless of ru/en spelling, use `get_symbol_info`, `find_references` or `get_method_call_hierarchy` instead.

## Parameter details
- `projectName` (required) - EDT project name.
- `allOf` - up to 16 nonblank extra patterns. Each must match some line in the same file, possibly in different methods. For example, `{"query":"ExchangeRate","allOf":["Discount"]}` returns only ExchangeRate hits in files also containing Discount. All patterns share `isRegex` and `caseSensitive`. An empty array adds no filter.
- `query` (required) - search string or regex; matched literally unless `isRegex=true`.
- `caseSensitive` - default `false`.
- `isRegex` - treat `query` as a Java regular expression; default `false`. Requires `fullScan=true`: a call without it returns an error and searches nothing. An invalid pattern returns an error.
- `fullScan` - default `false`: EDT's text index names the modules that can hold `query`, and only those are read. `true` reads every module, which can take tens of seconds on a large project. Both find the same lines, see "How modules are picked". Pass it for a regex.
- `includeTextTemplates` - default `false` (BSL only). When true, also search saved text templates whose owner and TextDocument type are verified in project metadata. Orphan files and stale files of non-text templates are excluded without consuming the byte budget. Requires `isRegex=false`; the combination with regex is rejected for the whole call. Every filter applies before metadata checks and template reads.
- `objects` - loose, case-insensitive substring match against the hit's `fqn.moduleType` (`Calc`, `Document.SalesOrder`, `.Template.`). Any entry may match.
- `objectFqns` - exact owner FQNs (`CommonModule.Calc`, `Справочник.Товары`); a hit matches its owner and everything nested in it. Unknown FQNs are listed in the answer. Use either `objects` or `objectFqns`, not both.
- `moduleTypes` - only modules of these kinds (`ManagerModule`, `ObjectModule`, `Module`, ...; English or Russian). Text templates and files outside the metadata tree are excluded. An unknown kind returns an error listing the allowed values.
- `metadataType` - restrict to one family. Allowed: catalogs, documents, commonModules, informationRegisters, accumulationRegisters, enums, reports, dataProcessors, exchangePlans, businessProcesses, tasks, commonCommands, commonForms, webServices, httpServices, constants, chartsOfCharacteristicTypes, chartsOfAccounts, chartsOfCalculationTypes, accountingRegisters, calculationRegisters, documentJournals, sequences, filterCriteria, settingsStorages, externalDataSources, commonTemplates, integrationServices, bots, webSocketClients. The singular type name (`Document`) and the Russian names (`Документы`) are accepted too, in any case. An unknown value returns an error. `commonTemplates` requires `includeTextTemplates=true`.
- All filters combine (each must match). When they select no file, the result says so instead of a bare zero.
- `limit` - maximum matches (`full`/`lines`) or file rows (`files`); default 100, clamped to 1–500. Ignored in `count` mode. Totals are independent of `limit` and `offset`.
- `offset` - skip matching lines in `lines` and `full` or matching files in `files`, in path then line order. Default 0, negative values act as 0. Follow `next page: offset=N` with the same filters. Ignored in `count`.
- `maxResults` - deprecated alias for `limit` (used only when `limit` is absent).
- `contextLines` - lines before/after each BSL match; default 2, max 5 (`full` mode only). Templates always return a single snippet of at most 300 characters.
- `waitSeconds` - seconds to wait for the search inside this call, 0-25; default 20 (0 returns at once). A full scan after EDT starts reads every module from a cold disk and can take tens of seconds on a large configuration. A search that finishes in time answers as usual. Otherwise the call returns `**Pending:**` followed by `# Background job: running` and a `jobId`: poll `get_job_status` until it is done (its `Result` is the usual answer), do not repeat the search; `cancel_job` stops it and changes nothing. At most 2 searches scan at once; a new search is queued and still returns its `jobId` within `waitSeconds`. A search unfinished after 10 minutes ends `failed` with a hint to narrow it. Input errors are always returned at once.

## Output modes (`outputMode`)
- `full` (default) - matches grouped under a `### <fqn> <moduleType>` heading, each as `**Line <line> [<method>]:**` with `contextLines` of context, capped at `limit`.
  If the first block is too large, the page shows just that match in `lines` format with a context omission note. If even the matching line cannot fit, both modes give its location and stop without advancing the offset. Inspect that line in the module before continuing.
- `lines` - the `full` totals, then ONE fenced block with a `<fqn> <moduleType>:<line> [<method>]: <matched line>` row per match (the line exactly as in the file), capped at `limit`.
- `count` - only the total match and file counts.
- `files` - a page of `| fqn | moduleType | Matching lines | Methods |` rows; `Methods` names the distinct methods that hold the hits, at most 10 `and N more`.
  If more files match, repeat the same search with the reported `next page: offset=N`.
  A page can hold fewer rows than `limit` to stay within the output size cap.
  Each page recomputes the scan; keep the query and filters unchanged, and restart at `offset=0` if files changed or the scan was incomplete.
- `<method>` is the enclosing method: `Function CalcPrice`, `Procedure Post`, or `module body` outside any method. The comments and annotations (`&Before(...)`) directly above a declaration belong to it. It is read from the text; where the text does not delimit the method (a missing terminator, a declaration split across lines), the brackets are left out and `Methods` says `not determined`.
- A file outside the metadata tree is named by its project-relative path marked `(outsideMetadata)`.

## Examples
- Literal search: `{projectName, query: "FixedDate"}`.
- Regex, case-sensitive: `{projectName, query: "Sum\\d+", isRegex: true, fullScan: true, caseSensitive: true}`.
- Manager modules only: `{projectName, query: "Export", moduleTypes: ["ManagerModule"], outputMode: "count"}`.
- One object: `{projectName, query: "Post", objectFqns: ["Document.SalesOrder"]}`.
- Hit list: `{projectName, query: "FixedDate", outputMode: "lines"}` -> rows like `CommonModule.X Module:12 [Function Calc]: <the matched line>`.
- Stored query: `{projectName, query: "TempTotals", includeTextTemplates: true, objects: [".Template."]}`.

## How modules are picked
- EDT keeps a text index of every module for its own search. The index only names candidates: their lines are then matched in the saved files, so counts, line numbers and context are those of a full scan.
- A module changed since (by `write_module_source`, saved in an editor, by Git, on disk only) is read whatever the index says until the index holds its new text, so a search right after a write sees that text.
- A `query` on more than 10,000 lines (one letter, `=`) picks nothing: every module is read.
- Until EDT has finished building the project once in this session, or when the project has no index, the search reads the saved files without it. The answer then ends with a **Note** that says why. Nothing needs to be repeated: only the speed differs, and a module that could not be read is reported as usual.
- `allOf`, scope filters and text templates work the same either way.

## Text templates
- Read at most 256 KiB per template and 4 MiB of template bytes per call, independently of BSL reads. A file that does not fit the remaining budget is skipped; smaller later files can still fit. Filters narrow the budget scope.
- Every byte-limit skip is counted in an **INCOMPLETE** warning in every mode. Totals then cover only files read. An empty incomplete scan is not proof that the text is absent; narrow the filters, or read a known template with `get_metadata_details`.
- Decode strictly using the Unicode BOM when present, otherwise the workspace charset. Invalid bytes, an unavailable charset or failed metadata verification make the scan **INCOMPLETE**.
- Count one match per matching line. Details show the first occurrence's 1-based line and column (UTF-16 code units), and at most 300 characters around it.
- A template hit is named by the template FQN (`Report.Sales.Template.Query`, `CommonTemplate.Query`) with an empty `moduleType`. In `lines`, its rows are `fqn:line:column [text template]: snippet`; `files` adds a `Source` column. Read it with `get_metadata_details(objectFqns: [<fqn>])`, edit it with `template_content`; `read_module_source` does not open templates.

## Notes & gotchas
- Searches `src/` only; a project without a `src/` folder returns an error.
- Without `includeTextTemplates`, only `.bsl` files are scanned. Other `.txt`, form, DCS and XML files are excluded.
- Each match is a single line; a pattern spanning multiple lines won't match.
- Unreadable files or an interrupted scan produce a warning. Totals then cover only the files scanned successfully.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
