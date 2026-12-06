Exports an EDT configuration project to a directory of XML source files - the EDT menu action **Export → Configuration to XML Files**, equivalent to the 1C platform's `DumpConfigToFiles`. Use it to produce the XML form of a configuration for storage repositories, diffs, or external tooling.

## When to use
- You need the configuration in 1C XML dump format (e.g. to load into a 1C storage, compare, or process with other tools).
- Producing a portable snapshot of the project's metadata as files.

## Parameter details
- `projectName` (required) - the EDT configuration project to export. The owner resolves it before creating `outputPath`; an unknown project returns `Project not found`. A closed project is opened by the export itself.
- `outputPath` (required) - filesystem directory for the XML files. Relative paths are resolved to absolute; the directory is created if missing. If the path exists but is a file, the call errors.
- `waitSeconds` - per-call wait, default 20, integer 0..45. Zero returns immediately; expiry does not cancel the export.

## What you get
If unfinished within `waitSeconds`, returns Markdown with `jobId` and `status: running`. Poll `get_job_status` with
that id until terminal, then inspect its nested Result: `done` can contain a domain error. A duplicate for the same
project and normalized `outputPath` is refused with the existing jobId until the owner releases its slot.

When finished within the wait, the same terminal result is returned inline. Success is Markdown with a YAML
front-matter summary (tool, status, project, `outputPath`) confirming the export. If the destination is outside
the EDT workspace, a note/`outsideWorkspace` flag is added (a warning, not a failure).

Success requires a regular `Configuration.xml` created or proven rewritten by this call.
For an existing root, a strictly newer mtime or changed size/SHA-256 proves the rewrite.
An unchanged stale root, missing file, or unprovable rewrite returns an error even if EDT
returned normally. Check the EDT Error Log, project readiness and permissions; retry into
a fresh `outputPath` when timestamps are too coarse to establish a rewrite.

If EDT returns without writing the root where none existed (for example right after
`clean_project`, while the project context restarts), the tool retries exactly once: a short
pause, a wait of up to 20 s for the project and its dependents to be ready, then the export
again. Only that case adds up to ~21 s of delay; a normal export is not delayed. When both
attempts write nothing the error says the export was attempted twice. Files from an
interrupted first attempt may remain in `outputPath`; use a fresh directory for the next try.

## Notes & gotchas
- `cancel_job` can prevent export before commit. Once the project, CLI API and root baseline are resolved,
  it returns `alreadyCommitted`: stop waiting or poll the owner; output files are not rolled back.
- The owner has a 30-minute total budget including queue time (`edt.mcp.export.timeoutMs` accepts a positive
  millisecond override). Destination creation, native export, retry and read-back share the remaining budget.
  A revoked task that never began destination creation is retry-safe. If work began but completion was not
  observed, the error carries `mutationOutcomeUnknown: true`; a filesystem or EDT call may outlive the owner.
  Wait for EDT to settle and inspect the destination before retrying into a fresh directory.
  Admission is retained until the owner releases its slot; that release does not prove a timed-out native call ended.
- This **writes to the filesystem at the path you give** - it can write outside the workspace. The server is trusted-caller-only (loopback + optional token); double-check `outputPath`.
- Requires the EDT CLI API plugin (`com._1c.g5.v8.dt.cli.api`, present on 2025.x / 2026.1). Without it you get a clear "not available" error - that's environment, not a bug.
- This is the metadata-to-XML direction; the reverse (load XML into a project) is `import_configuration_from_xml`.
