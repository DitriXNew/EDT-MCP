## Usage

Requires optional semantic-search in EDT 2026.2+. Choose an `action`:

- `start`: start or resume indexing.
- `status`: inspect readiness, coverage, per-project code language, provider/model identity and
  progress (including built-in model download and sidecar state), and the current job ID.
- `reindex`: rebuild the index.
- `clearIndex`: clear only this project's index and manifest; the shared cache is unchanged.

Poll a returned job ID with `get_job_status`, passing the same projectName for proxy
routing. To stop, preview with `cancel_job` and repeat with confirm=true.
