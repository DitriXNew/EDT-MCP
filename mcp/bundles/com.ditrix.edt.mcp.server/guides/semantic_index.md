## Usage

Requires optional semantic-search in EDT 2026.2+. Choose an `action`:

- `start`: start or resume indexing.
- `status`: inspect readiness, coverage, per-project code language, provider/model identity and
  progress (including built-in model download and sidecar state), and the current job ID.
- `reindex`: rebuild the index.
- `clearIndex`: clear only the workspace index and manifest; the shared cache is unchanged.

Poll a returned job ID with `get_job_status`, passing a projectName in the workspace when proxy
routing requires it. To stop, preview with `cancel_job` and repeat with confirm=true.
