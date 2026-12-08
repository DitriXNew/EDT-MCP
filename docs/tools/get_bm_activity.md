# get_bm_activity

Tell whether EDT's BM platform is idle, busy, waiting, likely stuck or deadlocked: gate counters, the threads owning active transactions, and the service operation waiting for them. Workspace-wide. Call it when clean_project or a writer reports a BM service operation waiting. The verdict is a hint; observedForMs counts from this tool's first sight. Full parameters and examples: call get_tool_guide('get_bm_activity').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| sampleMs | — | integer | Milliseconds to watch the owners for CPU and stack progress, 0 to 2000 (default 1000). 0 skips the progress check. |
| maxFrames | — | integer | Stack frames shown per thread, 1 to 40 (default 12). |

## Guide
Read-only diagnosis of the BM platform's operation gate: is EDT busy, or stuck behind a transaction that cannot finish. The gate is workspace-global, so the answer covers every project.

## When to use
- `clean_project`, a writer or `list_projects` reports that a project is starting or restarting for a long time, or that a BM service operation is waiting, and you must decide whether to keep waiting.
- A call sits in the EDT log as "Waiting for active transactions to finish ... Active transactions: N" and does not move.
- Before retrying anything that rebuilds or restarts a project: retrying a stuck gate adds one more waiter and never helps.

## Parameter details
- `sampleMs`: how long the tool watches the transaction owners for CPU use and stack changes, 0 to 2000, default 1000. The call takes about that long. `0` skips the progress check, so neither `likelyStuck` nor a stack-based `deadlocked` can be reported. A call made on the UI thread always uses 0 (the echoed `sampleMs` says so).
- `maxFrames`: stack frames returned per thread (top first), 1 to 40, default 12.

## What you get
- `verdict` and `verdictReason` (the evidence used) and `advice`. The verdict is a hint, not a proof:
  - `idle`: no transaction, no service operation.
  - `busy`: transactions are active, no service operation waits for them.
  - `waiting`: a service operation waits and the owners make progress (CPU used or stack changed). Wait and call again.
  - `likelyStuck`: a service operation waits and every owner is parked with no CPU use and an unchanged stack over the sample, held its transaction through the sample, and showed the same stack for at least a minute across calls (so the first call never says it). An owner parked in a `java.util.concurrent` wait (a future, a latch) counts only when the lock's holder is known and parked too. No cycle is proven; re-check once in a minute.
  - `deadlocked`: only on a proven cycle - the JVM deadlock detector, or the gate cycle read from two dumps (an owner waits in `syncExec` for the UI thread while the UI thread is parked in the gate's `beginTransaction` behind the waiting service operation). The stack-based cycle needs `sampleMs` > 0, the same stack and lock for every thread of the cycle in both dumps, the transaction present before and after the dumps, and no uninterruptable operation (`uninterruptableOperations` = 0). Nothing will move; save your work and restart EDT.
  - `unknown`: the gate counters could not be read on this EDT. Nothing is claimed.
- `gate`: `activeTransactions`, `serviceOperationRunning`, `waitingServiceOperations`, `uninterruptableOperations`, `state`, and `serviceOperationRunner` when one runs. A counter that could not be read is absent.
- `transactions`: one entry per active transaction (read-only ones included): the owner `thread` (`name`, `id`, `state`, `job`, `cpuMsInSample`, `stackChangedInSample`, `waitingOn`, `topFrames`), `readOnly`, `namespaces` (BM namespace ids the transaction touched; best effort, absent when unreadable) and `ownerIsMcpTool` (read from the owner's full stack; absent when that could not be read).
- `waitingServiceOperations`: threads parked in `beginServiceOperation` with the `operation` they run. `blockedOnGate`: threads parked in `beginTransaction`, queued behind the gate. `uiThread`: the UI thread, absent on a headless host. `startingProjects`: projects that are starting or restarting (read from registration, context state and the project's own restart request only, never from the BM model).

## Notes & gotchas
- `clean_project` reports (timeout, restart not confirmed, refused start) and the writers' starting/restarting refusals end with one line, "BM platform: N active transactions, M service operations waiting - call get_bm_activity to see the owner." ("... to see the runner." when a service operation only runs; the transaction count is left out when unreadable), only while a service operation waits or runs.
- `observedForMs` counts from the first time THIS tool saw the transaction or waiter, not from when it started: BM keeps no start time. It is absent on the first call; call again to get it. A server restart resets it.
- Values come from private fields without any lock, so a counter can be a few milliseconds stale. When EDT changes its internals the affected fields turn absent and the verdict degrades to `unknown`; that is logged once at INFO.
- Nothing is cancelled or interrupted. The tool never opens a BM transaction and never touches the UI thread, so it answers even while the gate is jammed - and it has control slots of its own, so it answers while every execution slot is held by stuck work.
- An EDT-side switch for BM's own object-lock monitoring is `-De1c.bm.enableMonitoring=true`; it does not cover this gate.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
