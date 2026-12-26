# get_project_errors — how to test

**Purpose.** Return the configuration problems EDT's validation engine has recorded for a project (the same set as the *Configuration Problems* view), read from `IMarkerManager`. Each row carries the problem message, the resolved object location, the BSL module path and line when there is one, the check code, and which kind of EDT fix is registered for that check type. Optional filters narrow by severity, check, object and module; results are paged. Read-only — never mutates the model.

**Preconditions.** Live EDT + the project is open and **indexed**. After a `-clean` redeploy the marker index is rebuilt asynchronously, so first confirm `list_projects` shows `State=ready` before trusting the count — a half-built index reports fewer problems. TestConfiguration is the canonical target: `CommonModule.Error` holds a **deliberate syntax error** (its module body is the bare word `Error`), so the result is never empty. Marker presentations are resolved inside a BM read transaction per project. Does not mutate; no revert needed.

**Call (real):**
```
get_project_errors(projectName="TestConfiguration")
```
Parameters (all optional; filters are AND-combined — see `docs/tools/get_project_errors.md`):
- `projectName` — omit to scan every workspace project.
- `severity` — one of `ERRORS, BLOCKER, CRITICAL, MAJOR, MINOR, TRIVIAL, NONE` (case-insensitive). An out-of-set value is **rejected** with an error listing the allowed values. It matches that exact level, not a threshold; `NONE` is the level of a marker stored without a severity, not "all levels".
- `checkId` — case-insensitive substring of **either** the symbolic check id (e.g. `common-module-type`) **or** the short UID (e.g. `SU23`).
- `objects` — LOOSE filter: array of FQN fragments matched as a case-insensitive substring of the reported location, e.g. `["Catalog.Catalog"]`. Mutually exclusive with `objectFqns`.
- `objectFqns` — EXACT filter: array of full model addresses, each resolved against the model before the scan, e.g. `["Catalog.Catalog", "Catalog.Typo"]`. Mutually exclusive with `objects`. A member address scopes to its owning object's problems. Switches the response to JSON (see Result).
- `modules` — array of `{fqn, moduleType}` items, the pair the `fqn`/`moduleType` columns show, e.g. `[{"fqn": "CommonModule.Error"}]` (omit `moduleType` when the owner has one module); every item must resolve.
- `limit` — rows per page, default 100, max 1000. `offset` — matching problems to skip, default 0.
- `responseFormat` — `concise` (default) or `detailed`.

**Result.** Without `objectFqns`: Markdown. Header `# Configuration Problems`, then `**Found:** <total>` — when the page is not the whole result it is suffixed with the window and the next offset, e.g. `**Found:** 245 (showing 101-200 of 245; next page: offset=200)` — then a table.
- `concise` columns: `Description | Location | fqn | moduleType | Line | Check code | Fix registered`.
- `detailed` columns: `Description | Location | fqn | moduleType | Line | Offset | Length | Check code | Fix registered | Has docs`. The `Has docs` column appears **only** with `responseFormat="detailed"`.

`fqn` + `moduleType` + `Line` are filled for problems in a BSL module; a resource outside the metadata tree shows its project-relative file name with `outsideMetadata`. `Check code` shows the symbolic id when known, else the short UID. `Fix registered=interactive` means every registered fix requires EDT's UI. Only try `apply_quick_fix` for `yes`, using `Check code` and the module position if present. Applicability depends on the marker. A verified saved edit returns `success: true, verified: true`. For an object-level execution with `success: true, verified: false`, confirm the marker disappears after revalidation and inspect `get_metadata_details` before retrying. `Has docs=true` means `get_check_description` can describe that check.

With `objectFqns`: JSON. The Markdown report moves into the `report` field of `structuredContent`, next to `problemsFound`, `problemsTotal`, `hasMore`, `nextOffset`, `problems`, `objectsResolved`, `objectsNotFound` and `objectsUnsupported` (an XDTO member address — scope to the package instead).

Key checks:
- The **deliberate syntax error** in `CommonModule.Error` appears with check code `org.eclipse.xtext.diagnostics.Diagnostic.Syntax`, `fqn` `CommonModule.Error`, `moduleType` `Module` and a line number — its presence is the smoke test that validation actually ran on BSL.
- Narrowing: `get_project_errors(projectName="TestConfiguration", modules=[{"fqn": "CommonModule.Error"}])` returns only that module's rows; `objects=["Catalog.Catalog"]` returns only rows whose location contains that fragment.
- Exact addressing: `get_project_errors(projectName="TestConfiguration", objectFqns=["Catalog.Catalog", "Catalog.Typo"])` → `objectsResolved` holds `Catalog.Catalog`, `objectsNotFound` holds `Catalog.Typo`, and the report covers the resolved address.
- Paging: `limit=1` on a multi-problem project → `**Found:** N (showing 1-1 of N; next page: offset=1)`; `offset=1` fetches the next row. An offset past the last problem is reported with the total, not as "No Errors Found".

**Empty result (informational, NOT an error).** When nothing matches, the Markdown is `# No Errors Found` with the active filters echoed (`Project:`, `Severity filter:`, `Objects filter:` / `objectFqns filter:`, `modules filter:`). It carries no `isError`. When a `severity` filter empties the result but other levels match, the report says so with a count per level.

**Gotchas.**
- **Project must be `ready`.** A project still building returns a structured not-ready error, not an empty table. After a `-clean` redeploy the count climbs as the index rebuilds — re-poll instead of trusting the first low number.
- **Structured error contract.** Genuine failures arrive via `ToolResult.error(...)` → `{success:false, error:"..."}` with `isError:true`. Cases: an invalid `severity`; both `objects` and `objectFqns`; a `modules` item that does not resolve (unknown owner, a kind it lacks — the refusal names the item); project not ready; an unknown `projectName` (the message names it); `objectFqns` in which no address resolved (`Cannot scan objectFqns because no requested address could be scanned. Not found: ...`) or no project in scope could answer; `IMarkerManager service is not available` (EDT still starting); and `Failed to get project errors: <msg>` on an unexpected exception.
- **Unresolved-marker warnings.** Markers whose location cannot be resolved are **never silently dropped**. With no `objects` filter they appear with a `<unresolved: <project>>` placeholder location and a trailing warning; with an `objects` filter they are excluded (membership cannot be tested) and a separate warning counts them. Both suggest `clean_project` / `revalidate_objects` — a stale index, not a code bug.
- **`objects` cannot tell a typo from a clean object.** A misspelt fragment matches nothing and reads like a clean result. Use `objectFqns` when existence matters: it reports the miss in `objectsNotFound`.
- **Size budget.** A page whose rows exceed the response size limit (~100,000 characters) stops at a row boundary and names the offset the rest start at.
- **Bilingual.** Both object filters normalize the TYPE token and nested KIND tokens to both languages (`Справочник.Catalog` ≡ `Catalog.Catalog`); the object **NAME** segment is programmatic and never translated — pass the real name, not a synonym. `modules` items accept bilingual type and kind tokens; `checkId` is literal.
- **Flaky output channel.** If the result arrives garbled or as a bare `Error`/`Done`, do NOT retry-spam. Check the EDT log (`<workspace>/.metadata/.log`) and confirm the server is up (`get_edt_version`).
