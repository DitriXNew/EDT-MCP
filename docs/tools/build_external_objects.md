# build_external_objects

Compile external 1C data processors and reports into deployable files. NOT self-contained: the project needs an associated infobase AND a resolvable 1C runtime - without either the call fails with a setup error, not a compile error (see create_infobase / set_infobase_credentials). If a jobId is returned, poll get_job_status until terminal; do not repeat the build while it runs. Parameters and examples: get_tool_guide('build_external_objects').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT external-object project name to build (required). Must be a project created with create_project projectKind=externalObjects. |
| objectName | — | string | Name of a single external data processor/report to build. Omit to build ALL external objects of the project. |
| outputDir | yes | string | Filesystem directory the built .epf/.erf files are written to (required). Relative paths are resolved to absolute; the directory is created if missing. If the path exists but is a file, the call errors. |
| recordBuildTime | — | boolean | Optional, default true. When true, the build time is written into each built object's Comment property ("Время сборки: <yyyy-MM-dd HH:mm:ss>") and the .mdo is flushed to disk, so the object records when it was last built. Set false to build without modifying the object (no Comment change, no .mdo diff); the build time is still reported in the response message either way. |
| waitSeconds | — | integer | Per-call wait, default 20, integer 0..45; expiry does not cancel the build |

## Guide
Builds (compiles to disk) the external data processors/reports of an EDT **external-object project** to `.epf`/`.erf` files - the headless equivalent of EDT's "save external data processor/report to file" action. Build one named object or all of them in a single call.

## When to use
- You authored an external data processor/report in an EDT external-object project (created with `create_project projectKind=externalObjects`) and need the deliverable `.epf`/`.erf` file(s) on disk.
- Producing artifacts for a build pipeline, for loading into a running 1C client, or for distribution.

## Preconditions (hard, variant A)
The platform compiles the object against an **associated infobase + a resolvable 1C runtime**, exactly like `update_database`. If that is missing the build cannot run:
- A registered 1C runtime must be installed/resolvable in EDT (otherwise the tool returns a graceful "dumper is not available" error).
- If the associated infobase requires user authentication, set the connection credentials first:
  - `create_infobase` to create/associate an infobase, and
  - `set_infobase_credentials` (user/password) so the unattended build can authenticate.
- The project must be open and finished building (a transient "Project is building" is refused with a retry hint).

## Parameter details
- `projectName` (required) - the EDT external-object project to build. Must be a `projectKind=externalObjects` project.
- `objectName` (optional) - the name of a single external data processor/report to build. **Omit to build ALL** external objects of the project.
- `outputDir` (required) - filesystem directory the `.epf`/`.erf` files are written to. Relative paths are resolved to absolute; the directory is created if missing. If the path exists but is a file, the call errors. A directory outside the EDT workspace is allowed but flagged (`outsideWorkspace: true`) - the server is trusted-caller-only.
- `waitSeconds` (optional, default `20`, integer `0..45`) - how long this call waits for the build. Finished within the wait: the terminal result inline. Otherwise a pending answer `{success: true, status: "running", jobId}` - `success` there means only "accepted"; poll `get_job_status` with the `jobId` until it is terminal and do not start the same build again. An invalid value is refused before anything runs; expiry of the wait never cancels the build.
- `recordBuildTime` (optional, default `true`) - when `true`, the build time is written into each built object's `Comment` (`Время сборки: <yyyy-MM-dd HH:mm:ss>`) and flushed to the `.mdo`, so the object records when it was last built. Set `false` to build **without mutating the object** (no `Comment` change, no `.mdo` diff). The build time is reported in the response `message` either way.

## What you get
A JSON result:
- `success` - `true` only when **every** requested object built; `false` (with `isError`) when any object failed.
- `project`, `outputDir` (absolute), `built`, `failed`.
- `results` - one entry per attempted object: `{name, success, path, durationMs}` on success (only when the dump left a non-empty file at `path`; a dump that returned without writing is a failure) or `{name, success:false, error, durationMs}` on failure (a build of all objects continues past one bad object). `durationMs` is that object's build time in milliseconds. Facts of what the object changed: `buildTimeRecorded: true` (its Comment stamp was committed; an object that left the model before its stamp is a failure without this fact and is not built), `stampExportRefused: true` (EDT refused the save task of its stamped `.mdo`), `staleOutputDeleted: true` (a previous file was removed first), `unverifiedOutput` (a file the failed dump left behind - never a valid build).
- `notBuilt` - requested objects not attempted: skipped after a stop between objects was requested (owner budget expiry or interrupt), or left unattempted by a fatal failure (the `message` then says "Not attempted after the failure" instead of naming a stop); `success` is then `false`.
- `mutationCommitted: true` on an error after any Comment stamp was committed.
- `stampExportState` - present when any Comment stamp was committed: how the bounded (60 s) wait for the stamped `.mdo` export ended, before the job reports and releases the project. `DRAINED` - nothing is queued any more; `PENDING` / `UNOBSERVABLE` (or a `stampExportRefused` object) - the stamp is in the model but its write to disk is not confirmed; the `message` then carries a warning: check the project with `list_projects` and run `resync_to_disk` before committing the working tree.
- `outsideWorkspace` - present and `true` when `outputDir` is outside the workspace.
- `message` (on a successful build) reports the total build time and a `built at` timestamp, so you can tell which build is the latest.

## Notes & gotchas
- **Build ALL of an empty project** (no external objects yet, `objectName` omitted) is a clear **success** with `built: 0`, `failed: 0` and a "nothing to build" message - not an error. Note the prerequisites are checked first: the 1C build service and the infobase/runtime precondition are validated before enumeration, so a project with no associated infobase returns the precondition error rather than the empty "nothing to build" success. Requesting a specific `objectName` that the project does not have IS a value-naming "not found" error.
- **Background job:** resolution and the whole build loop belong to a background job admitted once per project and output directory - a second start for the same project, or an overlapping `outputDir` (also one an XML export is writing), gets the running `jobId` instead of a second build. `cancel_job` stops the build only before it commits (nothing created, deleted, stamped or dumped); after that it answers `alreadyCommitted`. The job reports only after the native build has ended: the "Configure Infobase access Settings" and "Application update"/"Restructure data" modals stay auto-handled for the whole build, even after the call returned a `jobId`. When the owner budget (30 minutes) expires, a stop is requested between objects and every object boundary checks the budget itself: the object in progress always runs to its own end (its dump never sees the stop), no further object is started, and the rest are listed in `notBuilt`.
- **A hung native build keeps the job `running`:** the job, the project and the `outputDir` stay admitted (a new build or an overlapping XML export gets this `jobId`) until the native build ends, and after commit `cancel_job` answers `alreadyCommitted`. If EDT itself lost track of the build, the result has `mutationOutcomeUnknown` and the reservation still lasts until the native build ends. To recover from a build that never ends (for example a 1C client waiting on a modal no one answers), close that client or restart EDT, then inspect `outputDir` and the objects' Comment before building again.
- A build failure that looks like a connection/authentication problem is annotated with a hint pointing at `create_infobase` / `set_infobase_credentials`.
- **Stale output is deleted before each build:** the target `.epf`/`.erf` is removed before the object is dumped, because EDT can cache the compiled artifact and leave an old version in place; deleting it first forces a clean, current build. If the file cannot be deleted, that object is reported as a failure rather than silently shipping a stale file.
- **Each object's Comment is stamped with the build time (by default, opt-out):** when `recordBuildTime` is `true` (the default), before dumping, the object's Comment property is overwritten with a build-time stamp (`Время сборки: <yyyy-MM-dd HH:mm:ss>`) — one timestamp per build run, shared by all objects — and persisted to its `.mdo` on disk, so both the source and the built `.epf`/`.erf` record when it was built. This **mutates the object's source on every build**; pass `recordBuildTime: false` to build without touching the object (the build time is still reported in the response `message`).
- This **writes to the filesystem at the path you give** - double-check `outputDir`.

## Maintainer note
After adding/changing this tool, the `tools/list` golden snapshot (`tools_list.golden.json`) MUST be regenerated against the live server on the EDT stand - it cannot be hand-edited.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
