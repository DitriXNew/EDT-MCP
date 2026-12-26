## Parameter details

- `jobId` is the opaque id returned by the tool that started a background job.
  Keep that exact value; changing any start argument does not identify the same
  job.
- `waitSeconds` bounds this one poll. It defaults to 5 seconds, accepts 0 through
  45, and never extends the owning job's total timeout. Use 0 for a snapshot
  without waiting.

## Examples

Return the current snapshot immediately:

```json
{"jobId":"<id returned by the owning tool>","waitSeconds":0}
```

Wait briefly for a terminal outcome:

```json
{"jobId":"<id returned by the owning tool>","waitSeconds":5}
```

The snapshot names the owning tool, the state, elapsed time, timestamped progress
and, for a `done` job, its `## Result` (which may be the tool's own refusal). Poll
the same id while the state is `running`. A failed job is answered as an error
(`isError`): the tool's `error` and fields with `jobId`, `mutationCommitted` or
`mutationOutcomeUnknown` when it may have written, and `job` (`owningTool`,
`status`, `elapsed`, `progress`).

## Unknown and expired jobs

The registry is bounded and may evict old completed jobs. An unknown or expired
id is an error naming that id; that run's outcome is unknown. For a tool that
writes, check the project's state before starting it again; do not reconstruct
an id from the original call arguments.

## Cancellation

Polling never changes a job. To stop work, call `cancel_job` first without
`confirm` to preview the owner, state, progress, and any owner-declared destructive
cancellation warning, then repeat with `confirm=true` only if cancellation is
still intended.

For Multi-EDT proxy calls, supply the optional `projectName` of the job owner; it is ignored locally.
