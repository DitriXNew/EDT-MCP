Exports an EDT configuration project to 1C XML source files, equivalent to **Export → Configuration to XML Files** / `DumpConfigToFiles`.

## Parameters
- `projectName` (required): an existing configuration project; a closed project is opened by EDT. The owner resolves it before preparing files.
- `outputPath` (required): a fresh or empty directory. Relative paths are normalized to absolute. Populated directories are refused before EDT handoff; use a fresh path to preserve an earlier export.
- `waitSeconds`: per-call wait, default 20, integer 0..45. Zero returns immediately; expiry does not cancel export.

## Results and ownership
If unfinished within `waitSeconds`, returns Markdown with `status: running` and `jobId`. Poll `get_job_status` until terminal and inspect its Result: registry `done` can carry a domain error. Inline completion returns the identical terminal result.

Project admission is shared with `revalidate_objects`. Destination admission uses normalized `outputPath`, independently of project. A conflicting call receives the existing jobId. Both resources stay reserved until the owner and its platform job have actually ended, including a native export that ignores cancellation after the owner times out. Terminal status alone does not prove those resources are free.

Success has front matter containing tool, status, project and `outputPath`. It requires a new regular `Configuration.xml` in this attempt's staging directory and successful atomic publication of that directory. An `outsideWorkspace` flag/note warns about paths outside the workspace without rejecting them.

## Staging and retry
Each native attempt writes to its own temporary directory beside `outputPath`. The destination stays absent or empty until publication. If EDT returns without a root (for example just after `clean_project`), the owner pauses, waits up to 20 s for the project and its dependents, then retries once in a fresh staging directory. A root that appears during the wait completes the first attempt. A non-file root is refused without retry. Files left by an unsuccessful attempt cannot enter a successful retry's output.

Publication uses an atomic directory rename on the same filesystem; there is no partial-copy fallback. If atomic publication is unavailable or the destination acquired content during export, the call errors and preserves that destination. Only this invocation's staging directories are cleaned, after their native calls have returned. Failed attempts are never published. When both attempts lack a root, the error says "attempted twice" and names the requested destination and project.

## Cancellation and deadlines
`cancel_job` can prevent handoff before commit. Once the project and CLI API are resolved, it returns `alreadyCommitted`. Stop waiting or poll the job; published output files are not rolled back.

The owner has a 30-minute total budget including queue/resolution (`edt.mcp.export.timeoutMs` accepts a positive millisecond override). Staging, native calls, retry and publication share the remaining budget. Entry means the native invocation immediately follows the entry gate. A preparation failure or revoked gate before entry is retry-safe and never claims `mutationOutcomeUnknown`; observed staging preparation is reported separately as `filesystemPrepared`.

After entry, an unobserved outcome carries `mutationOutcomeUnknown: true`. A platform or publication call may outlive the owner. Wait for EDT to settle, inspect `outputPath` and the EDT Error Log, and use a fresh destination for a later attempt. Late completion cannot replace the retained terminal result. Revoked work cannot begin another native attempt or publication; a publication already handed to the filesystem may still finish.

## Notes
- This writes to the filesystem path you give, including outside the workspace. The server is trusted-caller-only; double-check `outputPath`.
- Requires `com._1c.g5.v8.dt.cli.api`. An unavailable API yields an actionable refusal before staging.
- The reverse direction is `import_configuration_from_xml`.
