Read-only diagnosis of the BM platform's operation gate: is EDT busy, or stuck behind a transaction that cannot finish. The gate is workspace-global, so the answer covers every project.

## When to use
- `clean_project`, a writer or `list_projects` reports that a project is starting or restarting for a long time, or that a BM service operation is waiting, and you must decide whether to keep waiting.
- A call sits in the EDT log as "Waiting for active transactions to finish ... Active transactions: N" and does not move.
- Before retrying anything that rebuilds or restarts a project: retrying a stuck gate adds one more waiter and never helps.

## Parameter details
- `sampleMs`: how long the tool watches the transaction owners for CPU use and stack changes, 0 to 5000, default 1000. The call takes about that long. `0` skips the progress check, so a stuck-looking owner can then at best be `waiting`.
- `maxFrames`: stack frames returned per thread (top first), 1 to 40, default 12.

## What you get
- `verdict` and `verdictReason` (the evidence used) and `advice`. The verdict is a hint, not a proof:
  - `idle`: no transaction, no service operation.
  - `busy`: transactions are active, no service operation waits for them.
  - `waiting`: a service operation waits and the owners make progress (CPU used or stack changed). Wait and call again.
  - `likelyStuck`: a service operation waits and every owner is parked with no CPU use and an unchanged stack, either for at least a minute (`observedForMs`) or waiting for the UI thread. No cycle is proven; re-check once in a minute.
  - `deadlocked`: only on a proven cycle - the JVM deadlock detector, or the gate cycle read from stacks (an owner waits in `syncExec` for the UI thread while the UI thread is parked in the gate's `beginTransaction` behind the waiting service operation). Nothing will move; save your work and restart EDT.
  - `unknown`: the gate counters could not be read on this EDT. Nothing is claimed.
- `gate`: `activeTransactions`, `serviceOperationRunning`, `waitingServiceOperations`, `uninterruptableOperations`, `state`, and `serviceOperationRunner` when one runs. A counter that could not be read is absent.
- `transactions`: one entry per active transaction (read-only ones included): the owner `thread` (`name`, `id`, `state`, `job`, `cpuMsInSample`, `stackChangedInSample`, `waitingOn`, `topFrames`), `readOnly`, `namespaces` (BM namespace ids the transaction touched; best effort, absent when unreadable) and `ownerIsMcpTool`.
- `waitingServiceOperations`: threads parked in `beginServiceOperation` with the `operation` they run. `blockedOnGate`: threads parked in `beginTransaction`, queued behind the gate. `uiThread`: the UI thread, absent on a headless host. `startingProjects`: projects that are starting or restarting (read from registration, context state and the project's own restart request only, never from the BM model).

## Notes & gotchas
- `clean_project` reports (timeout, restart not confirmed, refused start) and the writers' starting/restarting refusals end with one line, "BM platform: N active transactions, M service operations waiting - call get_bm_activity ...", only while a service operation waits or runs.
- `observedForMs` counts from the first time THIS tool saw the transaction or waiter, not from when it started: BM keeps no start time. It is absent on the first call; call again to get it. A server restart resets it.
- Values come from private fields without any lock, so a counter can be a few milliseconds stale. When EDT changes its internals the affected fields turn absent and the verdict degrades to `unknown`; that is logged once at INFO.
- Nothing is cancelled or interrupted. The tool never opens a BM transaction and never touches the UI thread, so it answers even while the gate is jammed - and it has control slots of its own, so it answers while every execution slot is held by stuck work.
- An EDT-side switch for BM's own object-lock monitoring is `-De1c.bm.enableMonitoring=true`; it does not cover this gate.
