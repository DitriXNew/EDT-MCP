Literal or regex full-text search inside the data composition schemas (DCS) of a project: every `*.dcs` file under the project's `src/` folder - the `Template.dcs` of report, data processor and other object-owned templates, and of common templates. It is the discovery step before `dcs`: every hit is named by the template FQN to pass to `dcs`.

## When to use
- Find which reports or templates use a field, a parameter, a resource, a query table or any other text of their schema (`КоличествоОстаток`, `&Period`, `AccumulationRegister.Stock`).
- Then open the hit with `dcs(fqn=<the reported template FQN>, action='get', type='schema')`.

## What is NOT searched
- BSL modules - use `search_in_code`.
- Settings variant files (`*.dcss`), dynamic lists and conditional appearance of forms - they are not `*.dcs` files.

## Parameter details
- `projectName` (required) - EDT project name.
- `query` (required) - search string or regex; matched literally unless `isRegex=true`. XML entities (`&amp;`, `&lt;`, `&gt;`, `&quot;`, `&apos;`, and decimal/hex character references) are decoded once per source line before matching, so use `&Period` or `A > 0` as query text. Each source line is matched on its own; a pattern spanning source lines will not match. Context blocks keep the original XML and source line numbers.
- `caseSensitive` - default `false`.
- `isRegex` - treat `query` as a Java regular expression; default `false`. An invalid pattern returns an error; pass `isRegex=false` to search the text literally.
- `limit` - maximum matches (`full`/`lines`) or file rows (`files`); default 100, clamped to 1–500. Ignored in `count` mode. Totals are independent of `limit` and `offset`.
- `offset` - number of matched files to skip; default 0. Negative values act as 0. Used only in `files` mode.
- `contextLines` - lines before/after each match; default 2, max 5 (`full` mode only).
- `objects` - loose, case-insensitive substring match against the template FQN (`Stock`, `Report.Stock`, `CommonTemplate.`). Any entry may match.
- `objectFqns` - exact object FQNs (`Report.Stock`, `Отчет.Остатки`, `CommonTemplate.Analytics`); a template matches the FQN of its owner. Unknown FQNs are listed in the answer. Use either `objects` or `objectFqns`, not both. When the filter selects no file, the result says so.

## Template FQNs
The template FQN is read off the export layout:
- `Reports/Stock/Templates/MainSchema/Template.dcs` -> `Report.Stock.Template.MainSchema` (the same for data processors, catalogs and every other type that owns templates);
- `CommonTemplates/Analytics/Template.dcs` -> `CommonTemplate.Analytics`.
A file in any other layout is named by its project-relative path marked `(outsideMetadata)`; it has no FQN to pass to `dcs` and passes no object filter.

## Output modes (`outputMode`)
- `full` (default) - matches grouped under a `### <template FQN>` heading with `contextLines` of context in `xml` blocks, capped at `limit`.
- `lines` - the `full` totals, then ONE fenced block with a `<template FQN>:<line>: <source line>` row per match (the original XML, entities still escaped), capped at `limit`; `contextLines` is ignored.
- `count` - only the total match and file counts.
- `files` - a page of `| fqn | Matching lines |` rows.
  If more files match, repeat the same search with the reported `next page: offset=N`.
  A page can hold fewer rows than `limit` to stay within the output size cap.
  Each page recomputes the scan; keep the query and filters unchanged, and restart at `offset=0` if files changed or the scan was incomplete.

## Completeness
A file that cannot be read is skipped and reported as a warning. In `full`, `lines` and `files` modes, when nothing matched but a file was skipped or the search was interrupted, the result says the scan is INCOMPLETE instead of `No matches found.`; `count` mode prints the warnings with the totals. An incomplete scan is not proof that the text is absent.

## Examples
- `{projectName, query: "КоличествоОстаток"}` -> `### Report.Stock.Template.MainSchema` -> `dcs({projectName, fqn: "Report.Stock.Template.MainSchema", action: "get", type: "schema"})`.
- File overview: `{projectName, query: "AccumulationRegister.Stock", outputMode: "files", limit: 3}`. If it reports `next page: offset=3`, repeat with `offset: 3`.
- One report only: `{projectName, query: "Period", objectFqns: ["Report.Stock"]}`.
