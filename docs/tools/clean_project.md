# clean_project

Rebuild an EDT project from the on-disk src/ files and revalidate everything. Direction DISK -> MODEL; slow, and it DISCARDS unsaved in-memory model edits - save first. For one externally-edited object prefer revalidate_objects; for the opposite direction see resync_to_disk. Runs in background: an unfinished call returns a jobId - poll get_job_status, do not call clean_project again while it runs. Parameters and examples: get_tool_guide('clean_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | — | string | Name of the project to clean (optional, cleans all EDT projects if not specified) |
| timeout | — | integer | How long to wait for the clean build itself, per project, in seconds (default 120, clamped to 10..3600). On expiry the job reports a timeout error (it is not a wait that ends the call early); the clean may still be running in EDT afterwards. Does not cover the subsequent revalidation wait. All phases share a call budget of this timeout plus 180 seconds, counted from the call. |
| waitSeconds | — | integer | Per-call wait, default 20, integer 0..45; expiry does not cancel the clean |

## Guide
Force EDT to rebuild and revalidate a project from disk. Success requires confirmed context restarts and completed derived data.

**Direction: DISK -> MODEL** - re-imports on-disk `src/` files into the in-memory model.
For MODEL -> DISK use `resync_to_disk`; for one externally edited object prefer `revalidate_objects`.

## When to use
- Validation is stale after EDT has finished its current work.
- Files changed outside EDT and the model needs a full rebuild.

Save unsaved model edits first: clean discards them. If an earlier clean is still running or its outcome is unknown,
**do not repeat clean**. Wait for EDT to finish; restart EDT if it stays stuck.

## Parameter details
- `projectName` - the project to clean. **Omit to clean every EDT project** in the workspace.
- `timeout` - clean-build limit per project, in seconds (default 120, clamped to 10..3600).
  All builds, restart waits, recovery and derived data also share one call budget: `timeout` plus 180 seconds,
  counted from the call (queue time included). Each phase receives only the remaining time; adding dependents
  does not multiply this budget. Configure the default in Preferences > MCP Server > Tools > `clean_project`.

## Background job
- `waitSeconds` (default 20, 0..45) is how long THIS call waits. A clean that ends within it answers inline,
  exactly as before. Otherwise the answer is `success:true, status:"running", jobId`: accepted, nothing claimed yet.
  Poll `get_job_status` with the jobId; its Result is the same JSON a finished call returns. Do not call
  clean_project again while it runs: a second call for the same scope names the running job (`jobId`); a call that
  another job blocks gets `blockingJobId` and started nothing.
- Only one clean_project job runs at a time. A clean of all projects is refused while any other project job holds
  a project (revalidate_objects, export, builds, metadata writes, or any other tool that reserves a project), and
  those jobs are refused while it runs; a named clean holds only its project.
- `cancel_job` works only before the first CLEAN_BUILD (nothing is cleaned then). After it, cancel_job answers
  alreadyCommitted: CLEAN_BUILD discards unsaved model edits and EDT restarts the contexts, so the clean runs to
  its end.
- `done` means the job ended. Read its Result: `success:true` is the full verdict above (restarts confirmed,
  derived data COMPUTED). `success:false` with `phase` and `mutationOutcomeUnknown:true` means the budget ended
  while EDT was still working - do not clean again; wait for list_projects to read the projects `ready`.
- The budget (`timeout` + 180 s) counts from the call, including time queued behind other jobs. For a
  configuration the size of ERP (about an hour of EDT work after a clean) pass `timeout: 3600`; with the default
  the job ends after about 5 minutes with `phase: derivedData` while EDT keeps revalidating.
- A job that stays in one phase for long may be the EDT restart deadlock of #1106: check `get_bm_activity`;
  restart EDT if it reports deadlocked. A clean build or recovery start that outlived its bound keeps the project
  held until it ends.

## What you get
A successful response includes `success`, `projectsCleaned`, `projects`, `dependentsStillBuilding` and
`message`. The scope includes the cleaned project and its direct dependents. New dependents join when EDT
registers them. The target and started dependents must finish derived-data recomputation. The clean also checks
the current and previously observed bases for competing restarts. A failed restart can trigger one
bounded recovery pass for dependents that this job stopped. A healthy clean returns `dependentsStillBuilding: []` and
`Clean and revalidation completed.`

### Restart evidence

Each CLEAN_BUILD has its own restart request. The tool marks the queued request and follows that mark into
the restart job. When Eclipse delivers the scheduling event on another worker, the build worker can mark
the same project's pending cleanup when the build returns. That handoff requires STOPPED and STARTED
from the marked job. A dependent also needs its own transition, even when its base's job succeeds.
After a failed job, a confirmed recovery can complete a dependent's interrupted restart.

Success requires the recorded job result, a started context and `COMPUTED` derived data in the same
observed lifecycle generation. A missing, replaced or ambiguous request leaves the restart unconfirmed.
So does a competing restart that reaches the scope during the clean.

If the first scope reading is unavailable, the call ends immediately and reports that nothing ran. If a restart
is already pending, the call waits within its budget. For multiple targets, the preceding job must finish and
EDT must stay idle for the 2-second debounce interval before the next build begins. If this fails,
`cleanBuildCompleted:false` and `projects` identify how far the call got.

A clean build that times out fails and requests cancellation; EDT may continue working. If it was still queued
and never started, the error says that nothing was cleaned. Earlier projects may already have been cleaned.

## Incomplete restart and derived data
Once all CLEAN_BUILD calls return, every verification error retains `cleanBuildCompleted:true`, `projectsCleaned`
and `projects`, including unexpected platform exceptions, plus every fact below that was already established
(for example `recovered` and `restartFailure` when derived data fails after a recovery). Any unconfirmed target or dependent produces `success:false`,
`phase:lifecycleRestart`, `cleanBuildCompleted:true`, and `mutationOutcomeUnknown:true`. This does not claim a committed metadata transaction, cancelled restart, or unchanged model.

- `notRestarted`: projects whose restart is unconfirmed (including pending or unobservable states).
- `restartStates`: each incomplete project with `contextStarted` and `restartPending` booleans, or `unknown`.
- `lifecycleWaits`: each restart wait's boolean result, or `unavailable` if no listener could be registered
  (such a project stays unconfirmed).
- `restartJobsFinished`: the outcome of the request/job wait, separate from the final state snapshot.
- `restartFailure`: platform status/exception messages, when a failed restart job of this scope was actually
  observed. Also present on success when every context was confirmed restarted afterwards.

The tool reads all queued project names under EDT's queue lock before looking for jobs. This includes requests
keyed by registrations that have already been replaced. An unreadable queue leaves its state unknown.
Lifecycle changes during a snapshot make it unknown. Public lifecycle APIs do not expose a storage phase or
active BM transaction count; the tool never infers those from a timeout.

For derived data, `COMPUTED` alone confirms completion. `PENDING` at the deadline and `UNOBSERVABLE` (missing
service, failed probe, interrupted wait) both fail with `phase:derivedData`, `mutationOutcomeUnknown:true`, and
per-project outcomes in `derivedData`. Unsettled dependents are also named in `dependentsStillBuilding`.
Platform calls (resolution, registration, snapshots, queue/job checks, DD and listener removal) are bounded.
A timed-out probe retains its worker slot across calls; listener cleanup follows when it returns. Missing time
or an outstanding probe means unknown, never completion. Expiry without a job failure no longer succeeds (#349's logged-only policy).

## Restart failures and recovery
Recovery requires an owned failed job, its STOPPED event, and an idle, readable scope. The dependent must
have been watched before that target began its clean and must still exist and be open. It never recovery-starts the target. Recovery uses only
the remaining call budget, capped by `timeout`; it does not start another CLEAN_IMPORT over an active EDT job.
A process-wide lock serializes recovery calls and stays held while a timed-out platform start still runs.
Before each candidate start, admission rechecks existence/open/started state and queue-before-jobs ownership
across the whole scope: targets, dependents and their bases as they are at that moment (a base that changed
during CLEAN_BUILD included). Recovery must also finish a quiet window.

EDT can schedule a restart after admission; no global platform lock is held. Final snapshots and DD must confirm
completion. `recovered` names projects whose recovery worker observed STARTED and returned from its start request. Unconfirmed
recovery is an error. Do not repeat clean; wait or restart EDT. `list_projects` does not expose context phase.

## Busy configuration (refused before anything changes)
A clean restarts the services of the whole configuration: the base, its extensions and external-objects projects.
Before the first refresh or CLEAN_BUILD, and again right before it, the call refuses while a project of the same
configuration as any target is actually working (pipeline not idle, or a model sync active over incomplete
derived data): the target itself, its base, or a sibling extension (for a
clean-all, every target). The error says that EDT did not start the clean build and lists `busyProjects` with
their state (for example `Project is building: stage ..., model sync active`). Nothing changed; wait until
`list_projects` reads those projects `ready`, then call again.

- A project's configuration is the parent EDT's project graph names, else the `Base-Project` of its
  `DT-INF/PROJECT.PMF`, else the project itself. A building project of another configuration does not block.
- A building project whose configuration cannot be read, or an unreadable workspace or project state, also
  refuses: an unknown family is never treated as idle.
- A project EDT does not hold, or whose context EDT reports stopped, never blocks: cleaning is how such a
  stranded context is recovered. Neither does a project that is idle with incomplete derived data and no model
  sync (for example after a failed computation): clean is the way out of that state. A named target is no
  longer refused by the generic "is building" check, so `clean_project` on a stranded project proceeds.
- This protects against the clean starting over a busy sibling. It is not a global lock: EDT can begin new work
  after the check.

## Notes
- A project of the configuration that is actually working is refused (see above); wait before retrying. Missing/closed project errors name the requested value.
- A named plain Eclipse project is cleaned; EDT lifecycle/DD are inapplicable and the message says so.
  Missing services or unreadable natures do not prove a project is plain.
- A named BM-model project that EDT has never STARTED (no DtProject) is refused. Clean-all skips such projects, names
  them in the message; they are left out of `projectsCleaned`.
- Read results with `get_problem_summary` or `get_project_errors`. This rebuild changes workspace state,
  not tracked source files.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
