# search_in_code

Literal/regex full-text search across BSL modules. Matching is textual and NOT ru/en dialect-aware, so a query in one BSL language will not find the other spelling - for a symbol's usages use find_references, for where it is defined use go_to_definition. Parameters and examples: get_tool_guide('search_in_code').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| query | yes | string | Search string or regex pattern (required); matched literally unless isRegex=true |
| caseSensitive | — | boolean | Case-sensitive search. Default: false |
| isRegex | — | boolean | Treat query as a regular expression. Default: false |
| includeTextTemplates | — | boolean | Include saved Template.txt text templates (default: false); requires isRegex=false. Required for metadataType=commonTemplates. Limits: 256 KiB/template, 4 MiB total; skipped templates make results incomplete. |
| limit | — | integer | Max matches (full/lines) or file rows (files). Default: 100, max: 500 |
| maxResults | — | integer | Deprecated alias for 'limit'. Default: 100, max: 500 |
| offset | — | integer | Skip this many matched files in path order (files mode only, default: 0) |
| contextLines | — | integer | Lines of context before/after each match. Default: 2, max: 5 |
| fileMask | — | string | Filter by src-relative file path substring, or a glob with * ? ** (e.g. 'Documents/SalesOrder', '*SalesOrder*') |
| metadataType | — | string | Filter by metadata type (e.g. 'documents', 'catalogs', 'commonModules'); more precise than fileMask. See guide for the full list. |
| waitSeconds | — | integer | Seconds to wait inline before returning a jobId (0-25, default 20) |
| outputMode | — | string (one of: full, lines, count, files) | Output mode: 'full' (matches with context, default), 'lines' (one 'path:line: text' row per match, no context), 'count', or 'files' |

## Guide
Literal or regex full-text search across every BSL module (`*.bsl`) under `src/`. Opt in to saved text templates with `includeTextTemplates=true` (literal search only). Returns context, compact locations, counts or file pages.

## When to use
- Find a literal string, comment, message, or regex pattern in BSL source.
- Scope a query to one metadata family (`metadataType`) or a path (`fileMask`).
- Use `outputMode='count'` or `'files'` first for a cheap overview before pulling full context; `'lines'` lists hits as one `path:line: text` row when you need locations, not context.

## When NOT to use (ru/en dialect trap)
Matching is **purely textual and NOT dialect-aware**. A query in one BSL language will not match its other-language spelling: searching the English `Procedure` will NOT find a module written with the Russian keyword `Процедура`, and vice versa. To locate an identifier (method, variable, object) regardless of ru/en spelling, use `get_symbol_info`, `find_references` or `get_method_call_hierarchy` instead.

## Parameter details
- `projectName` (required) - EDT project name.
- `query` (required) - search string or regex; matched literally unless `isRegex=true`.
- `caseSensitive` - default `false`.
- `isRegex` - treat `query` as a Java regular expression; default `false`. An invalid pattern returns an error.
- `includeTextTemplates` - default `false` (BSL only). When true, also search saved `Template.txt` files whose owner and TextDocument type are verified in project metadata. Orphan files and stale files of non-text templates are excluded without consuming the byte budget. Requires `isRegex=false`; the combination with regex is rejected for the whole call. Both `fileMask` and `metadataType` apply before metadata checks and template reads.
- `limit` - maximum matches (`full`/`lines`) or file rows (`files`); default 100, clamped to 1–500. Ignored in `count` mode. Totals are independent of `limit` and `offset`.
- `offset` - number of matched files to skip, in case-sensitive path order; default 0. Negative values act as 0. Used only in `files` mode.
- `maxResults` - deprecated alias for `limit` (used only when `limit` is absent).
- `contextLines` - lines before/after each BSL match; default 2, max 5 (`full` mode only). Templates always return a single snippet of at most 300 characters, without neighbouring lines.
- `waitSeconds` - seconds to wait for the search inside this call, 0-25; default 20 (0 returns at once). The first search after EDT starts reads every module from a cold disk and can take tens of seconds on a large configuration; later searches are much faster. A search that finishes in time answers as usual. Otherwise the call returns `**Pending:**` followed by `# Background job: running` and a `jobId`: poll `get_job_status` until it is done (its `Result` is the usual answer), do not repeat the search; `cancel_job` stops it and changes nothing. At most 2 searches scan at once; when both workers are busy a new search is queued and still returns its `jobId` within `waitSeconds`. A search still unfinished after 10 minutes is stopped and ends `failed` with a hint to narrow it with `fileMask` or `metadataType`. A search answered inline leaves no job record behind. Input errors are always returned at once.
- `fileMask` - case-insensitive filter on the module path without `src/` (e.g. `CommonModules/Name/Module.bsl`). Without `*`/`?` it is a substring (`CommonModules`, `Documents/SalesOrder`). A `\` in the mask reads as `/` in both modes; a substring mask also matches its text as typed. With them it is a glob: `*` and `?` stay within one folder or file name, `**` crosses folders; a glob without `/` is matched against each name in the path (`*SalesOrder*`), one with `/` at its start or in the middle from the start of the path (`**/SalesOrder/ManagerModule.bsl`, `CommonModules/*`); a trailing `/` selects folders only; a matched folder selects everything under it. When the mask matches no module, the result says so instead of a bare zero.
- `metadataType` - restrict to one family by folder prefix; more precise than `fileMask`. Allowed: documents, catalogs, commonModules, informationRegisters, accumulationRegisters, reports, dataProcessors, exchangePlans, businessProcesses, tasks, constants, commonCommands, commonForms, commonTemplates, webServices, httpServices, enums, chartsOfCharacteristicTypes, chartsOfAccounts, chartsOfCalculationTypes. An unknown value returns an error. `commonTemplates` requires `includeTextTemplates=true`; omission or false returns an error with that hint.

## Output modes (`outputMode`)
- `full` (default) - matches grouped by file with `contextLines` of context, capped at `limit`.
- `lines` - the `full` totals, then ONE fenced block with a `<path>:<line>: <matched line>` row per match (the line exactly as in the file, leading whitespace included), capped at `limit`; `contextLines` is ignored.
- `count` - only the total match and file counts.
- `files` - a page of matching paths and per-file match counts, with no source context.
  If more files match, repeat the same search with the reported `next page: offset=N`.
  A page can hold fewer rows than `limit` to stay within the output size cap.
  Each page recomputes the scan; keep the query and filters unchanged, and restart at `offset=0` if files changed or the scan was incomplete.

## Examples
- Literal search: `{projectName, query: "FixedDate"}`.
- Regex, case-sensitive: `{projectName, query: "Sum\\d+", isRegex: true, caseSensitive: true}`.
- Scoped count: `{projectName, query: "Export", metadataType: "commonModules", outputMode: "count"}`.
- File overview: `{projectName, query: "TODO", outputMode: "files", limit: 5}`. If it reports `next page: offset=5`, repeat with `offset: 5`.
- Hit list: `{projectName, query: "FixedDate", outputMode: "lines"}` -> rows like `CommonModules/X/Module.bsl:12: <the matched line>`.
- Stored query: `{projectName, query: "TempTotals", includeTextTemplates: true, metadataType: "reports", fileMask: "Template.txt"}`.

## Text template limits and locations
- Read at most 256 KiB per template and 4 MiB of template bytes per call, independently of BSL reads. Known oversized files are skipped without reading. A file that does not fit the remaining budget is skipped; smaller later files can still fit. Filters narrow the budget scope. Count/files modes and detail limits do not bypass these limits.
- Every byte-limit skip is counted in an **INCOMPLETE** warning in every mode. Totals then cover only files read. An empty incomplete scan is not proof that the text is absent; narrow `fileMask`/`metadataType` or read a known path with `read_module_source`.
- Decode strictly using the Unicode BOM when present, otherwise the workspace charset. Invalid bytes, an unavailable charset or failed metadata verification follow the read-failure path: the scan is **INCOMPLETE** in every mode. Already-read bytes still consume the budget.
- Search every line to its end within the file limit, including long single-line HTML. Count one match per matching line. Details show the first occurrence's 1-based line and column (UTF-16 code units), and at most 300 characters around it. Long queries can extend beyond that snippet.
- Template hits are marked `text template`; paths omit `src/` and work as `read_module_source.modulePath`. In `lines`, template rows are `path:line:column [text template]: snippet`. Opt-in `files` adds a `Source` column; counts remain numeric. BSL detail rows keep their existing format.

## Notes & gotchas
- Searches `src/` only; a project without a `src/` folder returns an error.
- Without `includeTextTemplates`, only `.bsl` files are scanned. Other `.txt`, form, DCS and XML files are excluded.
- Each match is a single line; a pattern spanning multiple lines won't match.
- Unreadable files or an interrupted scan produce a warning. Totals then cover only the files scanned successfully.
- `fileMask` and `metadataType` combine (both must match).

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
