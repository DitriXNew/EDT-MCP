Re-runs EDT validation on a project (or a chosen set of objects) and waits for it to finish, so the markers reflect
the current code. It first refreshes the project from disk, so it also picks up edits made outside EDT. A lighter,
more targeted alternative to `clean_project` when you just want fresh validation results.

## When to use
- After editing code/metadata, to get up-to-date errors/warnings without a full rebuild.
- You changed files on disk and want EDT to re-check just the affected objects.
- Confirming a fix actually cleared its markers.

## Parameter details
- `projectName` (required) - the EDT project.
- `objects` - array of FQNs to revalidate, e.g. `["Document.SalesOrder", "Catalog.Products",
  "CommonModule.Common"]`. **Omit or pass an empty array to revalidate the WHOLE project.** Russian type tokens are
  accepted (e.g. `Документ.ПриходнаяНакладная`, `Справочник.Номенклатура`); only the leading type token is
  bilingual, the object name is its programmatic `Name`.

- `waitSeconds` - per-call wait, default 20, integer 0..45. Zero returns immediately; expiry never cancels work.

## What you get
If unfinished within `waitSeconds`, returns Markdown with `jobId` and `status: running`. Poll `get_job_status` with
that id until terminal, then inspect its nested Result: `done` can contain a domain error. A duplicate request for
the same project is refused with the existing jobId, including across full/targeted modes and XML export.

When finished within the wait, the original terminal Markdown is returned inline. Success contains a YAML
front-matter summary (tool, status, project, mode `full`/`objects`, counts) and, for object mode, sections listing
which FQNs were **Validated**, **Not found**, and **Skipped (no persistent id)**.

When EDT skips its checks the summary has `checks`. With the project setting `Disable massive checks computation`
on, object mode still checks the named objects, what they own and their modules (`namedObjectsOnly`); what EDT
skipped even so is listed as **Not checked**. Full mode (and any mode in an EDT started with
`-DdisableProjectChecks`) refreshes the project but re-checks nothing (`skipped`).

## Notes & gotchas
- Full-project mode runs an incremental build and can be heavy on a large configuration; object mode is targeted
  and faster.
- A project that is still building is refused with a clear message - wait for it to settle.
- Success requires observed build/derived-data completion; unobservable completion is an error, not an all-clear.
- The owner budget is 30 minutes including queue time (`edt.mcp.revalidation.timeoutMs` overrides it).
  All post-commit platform work has a bounded wait plus a deadline-aware monitor. Expiry releases the owner;
  a blocked platform call may outlive it. `mutationOutcomeUnknown` retains only observed stages and any earlier
  `operationError`. The project stays reserved until the owner and platform job actually end, excluding
  XML export during late platform work. Wait for EDT to settle before retrying.
- `cancel_job` can prevent EDT handoff (including queued work). Once the project is resolved, it returns
  `alreadyCommitted`: shared EDT validation cannot be safely recalled, so the owner holds the project until
  the platform job actually ends, including after its owner budget expires. Revalidation does not edit the model; cancellation never cancels workspace job
  families.
- After terminal success, read the results with `get_problem_summary` (counts) or `get_project_errors` (per-marker
  detail). To recover from a genuinely stuck/stale state, use `clean_project` instead (it discards unsaved
  in-memory edits).
