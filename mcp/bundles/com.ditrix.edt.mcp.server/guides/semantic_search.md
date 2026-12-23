## Usage

Requires optional semantic-search in EDT 2026.2+. Filter by `projects` (array or comma-separated names); omit or pass [] for the workspace.
With a multi-EDT proxy, select the workspace via `workspace`.
Check coverage for partial results and unsupported scopes.

## Ranking and scope

Indexes method call path, name words, signature and doc comment (not body).
Default scope: exported common, manager, object and other modules (forms off).
Query in an indexed project's code language (see coverage), like the desired doc comment.
For exact code text use `search_in_code`; callers: `get_method_call_hierarchy`; object usages: `find_references`.
Exact names/call paths pin case-insensitively for the whole stripped query and identifier tokens (dot,
underscore, lowercase-to-uppercase transition, or a one-token query).
If the first line reports keyword-only because the query model is starting, repeat in a few seconds.

- `sources`: `methods`, `documentation`, `tests` (all default).
- `moduleKinds`: `common`, `manager`, `object`, `other`, `form` (indexed scope).
- `visibility` (default `exported`) and `moduleKinds` filter methods only.
- `includeDeprecated`: true; deprecated methods are flagged.
- `hybrid`: false; set only on request to also rank by words when query and code scripts match.
- `top` (20, max 100): best-ranked candidates kept besides exact-name matches; `Found` counts both. Exact-name matches
  are not capped by `top`: all of them come first and page with the rest, but only within `visibility` (exported by
  default) and the indexed scope.
- `limit` (default `top`, max 50), `offset` (0): page through them.

## Reading the result

Every hit is a candidate, never a verdict: nearest neighbours come back whatever their distance.
A KNN score orders hits of one query; compare it only within that result, never against a fixed number.
`exact-name match` pins an identifier. A hybrid hit shows its rank in each ranking
(`keyword #k, meaning #m`); agreement on one hit is stronger evidence than either rank alone.
Before reusing a method, read it; before concluding nothing exists, rephrase in the code language,
try `hybrid`, raise `top`, then check names with `search_in_code`.

Use `read_method_source` for unique names; for duplicate declarations use `read_module_source` at the indicated lines.
`declaration` identifies the declaration ordinal; `hash` covers the declaration and body, not the doc comment; it is not write_module_source.expectedHash.
If source moved, re-search or start indexing. Documentation excerpts are at most 600 characters.
Documentation/test paths are absolute file-system paths, possibly outside the project; read with a file tool, not read_module_source.
Test hits contain scenario title, tags, description and comments, not steps.

Follow the Coverage `Index:` line: start indexing if needed, or wait for the running pass; it provides the available route.
