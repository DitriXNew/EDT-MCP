---
name: edt-long-operations
description: Load when a call of this server returns a jobId, takes waitSeconds, or answers that its outcome is unknown; covers polling, cancelling and safe retries.
metadata:
  edt-mcp-tools: get_job_status cancel_job get_server_status get_mcp_history
---
# Long operations and jobs

- A tool with `waitSeconds` waits that long; if the work is not finished it returns a `jobId` (some answer another handle: read the answer). The work keeps running.
- Poll with `get_job_status` (jobId, waitSeconds up to 45, and the job's `projectName` when several EDTs are connected) while the state is `running`. Never repeat the starting call to check on it: that can start a second run.
- An unknown or expired jobId is an error, and the earlier run's outcome is then unknown. For a tool that writes, check the project's state first; start it again only if the change is absent.
- `cancel_job` (jobId) previews first; repeat with `confirm=true` only if you still want to cancel. The answer says what happened; `alreadyCommitted` means the work was not recalled, so keep polling.
- "Its outcome is unknown" means the call may still run, may have finished or failed, and a write may have committed. Before repeating a tool that writes, check the project's state: read the object or module back, run `get_project_errors`, and find the call in `get_mcp_history`.
- "Nothing ran. Retrying is safe" means the same call can be repeated as it is.
- `get_server_status` shows the calls and jobs running right now.
