Exports an EDT configuration project to 1C XML source files, equivalent to **Export → Configuration to XML Files** / `DumpConfigToFiles`.

## Parameters
- `projectName` (required): an existing configuration project; a closed project is opened by EDT. The owner resolves it before preparing files.
- `outputPath` (required): a filesystem directory; existing contents are fully replaced on success. Relative paths are normalized to absolute. Use a fresh path to keep an earlier export.
- `waitSeconds`: per-call wait, default 20, integer 0..45. Zero returns immediately; expiry does not cancel export.

## Results and ownership
If unfinished within `waitSeconds`, returns Markdown with `status: running` and `jobId`. Poll `get_job_status` until terminal and inspect its Result: registry `done` can carry a domain error. Inline completion returns the identical terminal result.

Project admission is shared with `revalidate_objects`. Destination admission uses normalized `outputPath`, independently of project. A conflicting call receives the existing jobId. Both resources stay reserved until the owner and its platform job have actually ended, including a native export that ignores cancellation after the owner times out. Terminal status alone does not prove those resources are free.

Success has front matter containing tool, status, project and `outputPath`. It requires a new regular `Configuration.xml` in this attempt's staging directory and successful atomic publication of that directory. An `outsideWorkspace` flag/note warns about paths outside the workspace without rejecting them.

## Staging and retry
Each attempt writes to its own staging directory beside `outputPath`; previous output stays intact until publication. If EDT returns without a root (for example after `clean_project`), the owner pauses, waits up to 20 s for project readiness, then retries once in fresh staging. A root appearing during the wait completes the first attempt. A non-file root is refused without retry. Failed attempts cannot contaminate successful output.

Publication uses whole-directory atomic renames, with no copy fallback. Existing output moves to a temporary sibling container, staging moves into place, then the old output is cleaned with the existing temporary-directory helper. Readers can briefly see an absent path, never mixed attempts. A failed install restores the old directory; if rollback fails, the error names its retained recovery path. Mount points or unsupported renames get a clear refusal. Observed destination changes are refused before replacement. Failed staging is cleaned only after its native call returns. Missing roots after both attempts yield "attempted twice" with destination and project.

## Cancellation and deadlines
`cancel_job` can prevent handoff before commit. Once the project and CLI API are resolved, it returns `alreadyCommitted`. Stop waiting or poll the job; published output files are not rolled back.

The owner has a 30-minute total budget including queue/resolution (`edt.mcp.export.timeoutMs` accepts a positive millisecond override). Staging, native calls, retry and publication share the remaining budget. Entry means the native invocation immediately follows the entry gate. A preparation failure or revoked gate before entry is retry-safe and never claims `mutationOutcomeUnknown`; observed staging preparation is reported separately as `filesystemPrepared`.

After entry, an unobserved outcome carries `mutationOutcomeUnknown: true`. A platform or publication call may outlive the owner. Wait for EDT to settle, inspect `outputPath` and the EDT Error Log, and use a fresh destination for a later attempt. Late completion cannot replace the retained terminal result. Revoked work cannot begin another native attempt or publication; a publication already handed to the filesystem may still finish.

## Notes
- This writes to the filesystem path you give, including outside the workspace. The server is trusted-caller-only; double-check `outputPath`.
- Requires `com._1c.g5.v8.dt.cli.api`. An unavailable API yields an actionable refusal before staging.
- The reverse direction is `import_configuration_from_xml`.
