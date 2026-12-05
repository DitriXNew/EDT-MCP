# clean_project

Rebuild an EDT project from the on-disk src/ files and revalidate everything. Direction DISK -> MODEL; slow, and it DISCARDS unsaved in-memory model edits - save first. For one externally-edited object prefer revalidate_objects; for the opposite direction see resync_to_disk. Parameters and examples: get_tool_guide('clean_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | — | string | Name of the project to clean (optional, cleans all EDT projects if not specified) |
| timeout | — | integer | How long to wait for the clean build itself, per project, in seconds (default 120, clamped to 10..3600). On expiry the call fails with a timeout error instead of waiting forever; the clean may still be running in EDT afterwards. Does not cover the subsequent revalidation wait. All phases share a call budget of this timeout plus 180 seconds. |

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
  counted from before project resolution. Each phase receives only the remaining time; adding dependents
  does not multiply this budget. Configure the default in Preferences > MCP Server > Tools > `clean_project`.

## What you get
JSON: `success`, `projectsCleaned`, `projects`, `dependentsStillBuilding`, and a human-readable `message` on success
(or `error` on failure). The scope includes the cleaned project and its direct dependents. A dependent EDT registers only after the clean began joins the scope when a decision first reads it: its restart and derived data must be confirmed too, but it is never recovery-started. The targets and started dependents must finish
derived-data recomputation. Restart requests, restart jobs and their failures count only for this scope and the
bases of its projects, read again from the project graph at every decision; another project's restart is ignored. After an observed failed job, one bounded recovery pass may restore stopped dependents. A successful healthy clean has `dependentsStillBuilding: []`
and reports `Clean and revalidation completed.`

One subtlety about the restart wait: STOPPED/STARTED listeners are registered before CLEAN_BUILD.
Each wait outcome is retained, but the final verdict uses fresh context-start and pending-restart observations.
Completion requires a 2-second quiet window covering EDT's restart-request debounce. Missed events can still
succeed with fresh started/idle observations, unless a restart job failed: then an observed STOPPED -> STARTED
transition is required, seen after that project's own CLEAN_BUILD began (when several related projects are cleaned, the restart of an earlier one does not count for a later one). An old STARTED context plus COMPUTED derived data cannot erase a failed restart.
Evidence counts only once every restart that reaches the scope has ended and its outcome is on record. A
CLEAN_BUILD begins only when nothing in the scope is about to restart: a restart already pending when the call
begins is waited for first (if it outlasts the budget, nothing was cleaned and the error says so), and with
several projects the restart caused by one CLEAN_BUILD is waited for, quiet window included, before the next
project is cleaned - so related projects are restarted one clean at a time, not in one batch. If that restart
does not end within the budget, the call fails with `cleanBuildCompleted:false`, `projects` listing only the
projects already cleaned, and an error naming the ones no CLEAN_BUILD was issued for. A restart job is pending
until EDT has reported its end, not merely until it leaves the job queue.
Every observation is tied to the context generation the listener counts: a project without a listener is never
confirmed, and `COMPUTED` counts only if the context did not change between the wait and the final snapshot.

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

The restart-request queue is queried before jobs, under every identity the project had during the call and by
project name; if the project was registered again and the queue cannot be read by name, the answer is `unknown`.
Lifecycle changes during a snapshot make it unknown. Public lifecycle APIs do not expose a storage phase or
active BM transaction count; the tool never infers those from a timeout.

For derived data, `COMPUTED` alone confirms completion. `PENDING` at the deadline and `UNOBSERVABLE` (missing
service, failed probe, interrupted wait) both fail with `phase:derivedData`, `mutationOutcomeUnknown:true`, and
per-project outcomes in `derivedData`. Unsettled dependents are also named in `dependentsStillBuilding`.
Platform calls (resolution, registration, snapshots, queue/job checks, DD and listener removal) are bounded.
A timed-out probe retains its worker slot across calls; listener cleanup follows when it returns. Missing time
or an outstanding probe means unknown, never completion. Expiry without a job failure no longer succeeds (#349's logged-only policy).

## Restart failures and recovery
Only an observed failed platform restart with no pending or unobservable request/job permits one bounded
recovery pass for stopped, open, existing dependents. It never recovery-starts the target. Recovery uses only
the remaining call budget, capped by `timeout`; it does not start another CLEAN_IMPORT over an active EDT job.
A process-wide lock serializes recovery calls and stays held while a timed-out platform start still runs.
Before each candidate start, admission rechecks existence/open/started state and queue-before-jobs ownership
across the whole scope: targets, dependents and their bases as they are at that moment (a base that changed
during CLEAN_BUILD included). Recovery must also finish a quiet window.

EDT can schedule a restart after admission; no global platform lock is held. Final snapshots and DD must confirm
completion. `recovered` names candidates observed started afterwards, including late EDT starts. Unconfirmed
recovery is an error. Do not repeat clean; wait or restart EDT. `list_projects` does not expose context phase.

## Notes
- A building project is refused; wait before retrying. Missing/closed project errors name the requested value.
- A named plain Eclipse project is cleaned; EDT lifecycle/DD are inapplicable and the message says so.
  Missing services or unreadable natures do not prove a project is plain.
- A named BM-model project that EDT has never STARTED (no DtProject) is refused. Clean-all skips such projects, names
  them in the message; they are left out of `projectsCleaned`.
- Read results with `get_problem_summary` or `get_project_errors`. This rebuild changes workspace state,
  not tracked source files.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
