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
  counted from before listener registration. Each phase receives only the remaining time; adding dependents
  does not multiply this budget. Configure the default in Preferences > MCP Server > Tools > `clean_project`.

## What you get
JSON: `success`, `projectsCleaned`, `projects`, `dependentsStillBuilding`, and a human-readable `message` on success
(or `error` on failure). The scope includes the cleaned project and its direct dependents. The targets and started dependents must finish
derived-data recomputation. After an observed failed job, one bounded recovery pass may restore stopped dependents. A successful healthy clean has `dependentsStillBuilding: []`
and reports `Clean and revalidation completed.`

One subtlety about the restart wait: STOPPED/STARTED listeners are registered before CLEAN_BUILD.
Each wait outcome is retained, but the final verdict uses fresh context-start and pending-restart observations.
A missed event with a confirmed started context and no pending restart can still succeed. A context that merely
retains an old STARTED state while a restart request/job is pending cannot.

A clean build that times out fails and requests cancellation; EDT may continue working. If it was still queued
and never started, the error says that nothing was cleaned. Earlier projects may already have been cleaned.

## Incomplete restart and derived data
After CLEAN_BUILD has returned, any unconfirmed target or dependent produces `success:false`,
`phase:lifecycleRestart`, `cleanBuildCompleted:true`, and `mutationOutcomeUnknown:true`. The tool does not claim
that a metadata transaction committed, that EDT cancelled its restart, or that nothing changed.

- `notRestarted`: projects whose restart is unconfirmed (including pending or unobservable states).
- `restartStates`: each incomplete project with `contextStarted` and `restartPending` booleans, or `unknown`.
- `lifecycleWaits`: each restart wait's boolean result, or `unavailable` if no listener could be registered.
- `restartJobsFinished`: the outcome of the request/job wait, separate from the final state snapshot.
- `restartFailure`: platform status/exception messages, when a failed job was actually observed.

The restart-request queue is queried before jobs, including old and newly registered project identities.
Lifecycle changes during a snapshot make it unknown. Public lifecycle APIs do not expose a storage phase or
active BM transaction count; the tool never infers those from a timeout.

For derived data, `COMPUTED` alone confirms completion. `PENDING` at the deadline and `UNOBSERVABLE` (missing
service, failed probe, interrupted wait) both fail with `phase:derivedData`, `mutationOutcomeUnknown:true`, and
per-project outcomes in `derivedData`. Unsettled dependents are also named in `dependentsStillBuilding`.
The shared bounded wait keeps ownership of an outstanding platform worker after timeout.
This replaces #349's logged-only policy: expiry without a job failure is no longer evidence of success.

## Restart failures and recovery
Only an observed failed platform restart with no pending or unobservable request/job permits one bounded
recovery pass for stopped, open, existing dependents. It never recovery-starts the target. Recovery uses only
the remaining call budget, capped by `timeout`; it does not start another CLEAN_IMPORT over an active EDT job.
A process-wide lock serializes recovery calls and stays held while a timed-out platform start still runs.
Admission rechecks existence, open/started state and the request queue before jobs for every candidate.

EDT can still schedule a new restart after those checks; this is not a global platform lock. Final snapshots
and derived-data checks must confirm completion even after recovery. `recovered` names candidates observed
started afterwards, including late starts by EDT. Unconfirmed recovery is an error. Do not repeat clean;
wait or restart EDT. Use `list_projects` for available state; it does not expose the context phase.

## Notes
- A building project is refused; wait before retrying. Missing/closed project errors name the requested value.
- A named BM-model project that EDT has never STARTED (no DtProject) is refused. Clean-all skips such projects, names
  them in the message; they are left out of `projectsCleaned`.
- Read results with `get_problem_summary` or `get_project_errors`. This rebuild changes workspace state,
  not tracked source files.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
