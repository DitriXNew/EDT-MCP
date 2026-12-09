## Usage

Requires optional semantic-search in EDT 2026.2+. Choose an `action`:

- `start`: start or resume indexing. While a pass runs it joins that pass (same job ID) or, when
  the running pass is an automatic refresh, queues an explicit pass after it; the response says which.
- `status`: inspect readiness, coverage, per-project code language, provider/model identity and
  progress (including built-in model download and sidecar state), and the current job ID.
- `reindex`: rebuild the index. During an explicit pass it joins that pass without the rebuild.
- `clearIndex`: clear only the workspace index and manifest; the shared cache is unchanged.

The `Index:` line opens every status and search response: up to date (with the last indexed time),
indexing now (job ID, who started it, estimated finish), needs indexing (why) or not indexed. Folder
changes outside the workspace are picked up by an automatic refresh within about 10 minutes.

Poll a returned job ID with `get_job_status`, passing a projectName in the workspace when proxy
routing requires it. To stop, preview with `cancel_job` and repeat with confirm=true.
