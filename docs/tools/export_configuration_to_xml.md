# export_configuration_to_xml

Export an EDT configuration into 1C XML files. If a jobId is returned, poll get_job_status until terminal; do not repeat the export while it runs. cancel_job stops it only before EDT starts the export; after that the files may still be published. An external-objects project needs a new or empty outputPath and gets one ExternalDataProcessors|ExternalReports/<Name>.xml root per object, no Configuration.xml.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name to export (required) |
| outputPath | yes | string | XML directory (required): new, empty or a previous XML export; success replaces its entire contents. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| waitSeconds | — | integer | Per-call wait, default 20, integer 0..45; expiry does not cancel export |

## Guide
Exports an EDT configuration project to 1C XML source files, equivalent to **Export → Configuration to XML Files** / `DumpConfigToFiles`.

## Parameters
- `projectName` (required): an existing configuration, extension or external-objects project; a closed project is opened by EDT. The owner resolves it before preparing files.
- `outputPath` (required): a new or empty directory, or a previous XML export; its contents are fully replaced on success. Pass it as `<root>/<path>`. Use a fresh path to keep an earlier export. Refused before EDT handoff: the workspace root or a folder containing it, anything inside the workspace `.metadata`, a project folder or a folder containing one, and the home directory itself. A subfolder inside the workspace or a project is allowed. A populated destination is replaced only when it is a previous export: it holds a regular top-level `Configuration.xml`, no top-level entry is a symbolic link or junction, and every other top-level entry is a 1C XML export name (`Configuration.xml`, `ConfigDumpInfo.xml`, `Ext`, metadata-type folders), is written by the new export, or is an OS metadata file (`.DS_Store`, `Thumbs.db`, `desktop.ini`). Anything else (`.git`, README, CI files, a link, no `Configuration.xml`) refuses publication and keeps the old content. Only top-level entries are checked; links inside the old export are removed, never followed.
- `waitSeconds`: per-call wait, default 20, integer 0..45. Zero returns immediately; expiry does not cancel export.

## Results and ownership
If unfinished within `waitSeconds`, returns Markdown with `status: running` and `jobId`. Poll `get_job_status` until terminal and inspect its Result: registry `done` can carry a domain error. Inline completion returns the identical terminal result.

Project admission is shared with `revalidate_objects`. Destination admission excludes equal, ancestor and descendant paths across projects, resolving symlinks in existing path prefixes. Unrelated destination branches can run concurrently. A conflict returns the existing jobId. Both resources stay reserved until the owner and its platform job end, including native work surviving an owner timeout. Terminal status alone does not prove resources are free.

External-object projects require a new or completely empty destination: they lack the Configuration.xml marker used to recognize a safe previous export. Their expected roots come from the project's model: one `ExternalDataProcessors/<Name>.xml` or `ExternalReports/<Name>.xml` per object; no Configuration.xml is written or required. A project without objects is refused before EDT handoff. Success requires every expected root; a partial export is refused naming the missing roots, and nothing is published. A project EDT has not started yet has its roots read after EDT starts it. Use build_external_objects for binary artifacts.

Success has front matter containing tool, status, project and `outputPath`. For configurations and extensions, it requires a new regular `Configuration.xml` in this attempt's staging directory; for external objects, every expected root as a regular file there. Both then require successful atomic publication of that directory. An external-objects success lists its `Root files`. An `outsideWorkspace` flag/note warns about paths outside the workspace without rejecting them.

## Staging and retry
Each attempt writes to its own staging directory beside `outputPath`; previous output stays intact until publication. If EDT returns without a root (for example after `clean_project`), the owner pauses, waits up to 20 s for project readiness, then retries once in fresh staging. A root appearing during the wait completes the first attempt. A non-file root is refused without retry. Failed attempts cannot contaminate successful output.

Publication uses whole-directory atomic renames, with no copy fallback. Existing output moves to a temporary sibling container, staging moves into place, then old output is cleaned. Publication is settled before cleanup: cleanup failure leaves success plus a warning naming the retained directory. Readers can briefly see an absent path, never mixed attempts. Failed installation restores old output; failed rollback names its recovery path. Mount points, unsupported renames and observed destination changes are refused. A publication failure that moved nothing or restored the old output is a settled error, not an unknown outcome. New directories use normal umask/inherited access; replacement copies supported owner, POSIX permissions/group and ACL, skipping a copy the filesystem does not permit. Missing roots after both attempts yield "attempted twice" with destination and project.

## Cancellation and deadlines
`cancel_job` can prevent handoff before commit. Once the project and CLI API are resolved, it returns `alreadyCommitted` and export continues within its remaining owner budget. Per-call wait expiry does not cancel export; poll the job. Published output is not rolled back.

The owner has a 30-minute total budget including queue/resolution (`edt.mcp.export.timeoutMs` accepts a positive millisecond override). Staging, native calls, retry and publication share the remaining budget. Entry means the native invocation immediately follows the entry gate. A preparation failure or revoked gate before entry is retry-safe and never claims `mutationOutcomeUnknown`; observed staging preparation is reported separately as `filesystemPrepared`.

After entry, an unobserved outcome carries `mutationOutcomeUnknown: true`. Only an in-flight native invocation can continue after the owner deadline; its unpublished staging is discarded after it returns. Revoked work cannot begin another attempt or publication, though filesystem publication already in flight may finish. Wait for EDT to settle, inspect `outputPath` and the EDT Error Log, then use a fresh destination. Late completion cannot replace the retained terminal result.

## Notes
- EDT locks every project it lists before an XML export, so one it lists but never started blocks all of them. The export is then refused before handoff, naming the project: a comparison stopped while it was starting left it behind. Restart EDT and retry.
- This writes to the filesystem path you give, including outside the workspace. The server is trusted-caller-only; double-check `outputPath`.
- Requires `com._1c.g5.v8.dt.cli.api`. An unavailable API yields an actionable refusal before staging.
- The reverse direction is `import_configuration_from_xml`.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
