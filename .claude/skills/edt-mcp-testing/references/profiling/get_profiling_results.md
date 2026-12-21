# get_profiling_results — how to test

**Purpose.** Read persisted EDT performance measurements (замер производительности) as Markdown: a bounded summary, a measurement list, paged line records, the callers of a method, and a comparison of two measurements. **Read-only** — it does not start or stop profiling, mutate the model, or touch an infobase. Measurements persist across EDT restarts. No `structuredContent` is emitted. Source: `GetProfilingResultsTool` (rendering in `ProfilingReport`, selection in `ProfilingSupport`).

**Parameters** (see `docs/tools/get_profiling_results.md`; all optional):
- `mode` — `summary` (default) | `list` | `lines` | `callers` | `compare`.
- `measurementId` — measurement UUID; default is the latest by session date (UUID breaks ties). Take it from `mode=list`.
- `top` — summary/compare top size, `1..20`, default 10.
- `moduleFilter`, `methodFilter` — case-insensitive substrings. For `callers`, `methodFilter` is **required** and names the called method.
- `minFrequency` — minimum line calls, `0..2147483647`, default 1 (`0` includes all records).
- `limit` (`1..100`, default 50) / `offset` (non-negative, default 0) — paging for `list`, `lines`, `callers` and compare line records.
- `baseId` — **required** for `compare`; `comparedId` defaults to `measurementId`, then the latest.
- `responseFormat` — `lines` only: `concise` (default) omits the method and source columns; `detailed` adds them.
- `applicationId` — selects only the `profilingActive` flag in the answer, never the measurement data.

**Preconditions.**
- Live EDT with the profiling bundle, MCP up. No project parameter — the tool reads EDT's global measurement store.
- For data, a measurement must exist: either a profiled run (`start_profiling` on a live debug session → execute BSL → `stop_profiling`, see [start_profiling](start_profiling.md)) or an import of the committed fixture `tests/fixtures/profiling` through `manage_profiling_results(mode="import", importPath=...)`. The import adds two measurements to EDT's store (it needs that write tool's own permission and consent); take their UUIDs from the import answer or from `mode=list`.
- No project-file mutation; no fixture revert needed.

**Calls (real).**
```
get_profiling_results(mode="list", limit=1)
get_profiling_results(measurementId="<uuid>", top=2)
get_profiling_results(mode="lines", measurementId="<uuid>", moduleFilter="tests_SampleTests", limit=1, responseFormat="detailed")
get_profiling_results(mode="lines", measurementId="<uuid>", moduleFilter="tests_SampleTests", limit=1, offset=1, responseFormat="detailed")
get_profiling_results(mode="callers", measurementId="<uuid>", methodFilter="ОжидаетЧто", moduleFilter="tests_SampleTests")
get_profiling_results(mode="compare", baseId="<base uuid>", comparedId="<compared uuid>", moduleFilter="tests_SampleTests", limit=1)
```

**Result.** Markdown; every answer ends with a `profilingActive: true|false.` line. Shapes from the source:
- **Empty store** (no `measurementId`, any mode except `list`/`compare`):
  ```
  Measurement: none. Time unit: ms.

  No profiling results available. Use manage_profiling_results mode=import or start_profiling before executing BSL.

  profilingActive: false.
  ```
  This is a success, not an error.
- **list** — `Measurements (newest first). Time unit: ms.`, a page line (`Showing 1-1 of N.` plus the next `offset` while more remain), then a table `Id | Name | Date | Infobase | Total time ms (line sum) | Debug targets | Line records`.
- **summary** — opens with ``Measurement: `<name>`; date: <date>; id: <uuid>. Time unit: ms.``, then a total/pure time table by scope, the infobase and debug targets, module / method / line-record counts, and the tops `Top lines by pure time`, `Top lines by call count`, `Top lines with server calls`, `Top methods by own (pure) time` (with `Invocations (est.)`), `Top modules by own (pure) time`. Each top states `showing N of M`.
- **lines** — the measurement identity, `Lines sorted by pure time.`, the page line (`Showing A-B of M.`), then a table. Concise columns: `Project | fqn | moduleType | Line | Target | Calls | Time ms | Pure ms | Avg pure/call ms | Server call`. Detailed adds `Method`, `%`, `Pure %` and `Source (shortened)`.
- **callers** — a ``Callers of `<method>`: source lines that call it, by inclusive time.`` header, then rows sorted by inclusive time, with an `Inclusive ms` column.
- **compare** — base → compared totals with the change in ms and percent, the slowed-down and sped-up method rankings by own-time change, the count of unmatched elements, and — with a filter — paged compared line records with `Base calls` / `Compared calls`.

Times are milliseconds with three decimals; percentages have two.

**Errors.** Every failure is structured, with `isError:true`. An out-of-set `mode` / `responseFormat` is refused by schema validation before the tool runs, naming the value and the allowed set. Everything else is `{"success":false,"error":"Cannot get profiling results: <cause> Use mode=list to verify IDs and check the requested mode."}`, where the cause is:
- unknown `measurementId` / `baseId` / `comparedId` → `Measurement id '<id>' not found. Use mode=list to choose a loaded UUID.`
- `mode=compare` without `baseId`, or `mode=callers` without `methodFilter`;
- a non-integer or out-of-range `top` / `minFrequency` / `limit` / `offset` (the message names the value and asks for an integer in the allowed range);
- the profiling or comparison service unavailable.

**Gotchas.**
- **Empty is success.** The "No profiling results available" answer is the normal state on a store with no measurements. Seed one; do not retry.
- **`list` does not take the empty branch.** On an empty store it renders an empty table with `Showing 0 of 0.`; an explicit `measurementId` that is not loaded is an error in every mode.
- **Latest is a guess.** Without `measurementId` the newest session wins, which can be a measurement from another run. Read the UUID that `stop_profiling` or the import reported, and pass it.
- **Filters narrow rows, not totals.** `moduleFilter` / `methodFilter` / `minFrequency` narrow tops and pages; header totals stay those of the whole measurement. A filter that matches nothing returns an empty page, not an error.
- **No line cap.** Every line record is reachable through `lines` paging; only the detailed source cell is shortened at 100 characters (with an explicit notice). Use `manage_profiling_results` export for full text.
- **Callers are text matches.** EDT stores no call graph; `callers` matches `<name>(` on the source line, so a same-named method in another module matches too.
- **`applicationId` is a flag selector.** It changes only the `profilingActive` line; it never picks the measurement.
- **Bilingual.** Module names, method names and source come from the measurement as recorded; filters are literal case-insensitive substrings, not dialect-aware.
