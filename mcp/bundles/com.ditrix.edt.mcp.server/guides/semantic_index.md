## Usage

Requires optional semantic-search in EDT 2026.2+. Choose an `action`:

- `start`: start or resume indexing. Joins a running explicit pass or queues after an automatic pass.
- `status`: inspect readiness, coverage, per-project code language, provider/model identity and
  progress (including built-in model download and sidecar state), and the current job ID.
- `reindex`: rebuild the index. During an explicit pass it joins that pass without the rebuild.
- `clearIndex`: clear only the workspace index and manifest; the shared cache is unchanged.

Read the `Index:` line in status/search coverage: no changes seen (last indexed time; run action=start after an update made while EDT was closed),
indexing now (job ID, who started it, estimated finish), needs indexing (why) or not indexed. Outside-folder changes are checked about every 10 minutes, at most one refresh per 30 minutes; call action=start to refresh now.

Poll the job ID with `get_job_status`; with a multi-EDT proxy pass `workspacePath`. To stop, preview with `cancel_job` and repeat with confirm=true.
