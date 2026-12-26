# infobase_extensions

List installed infobase extensions and install, update or uninstall .cfe files. DESTRUCTIVE: call once WITHOUT confirm to preview a write, then with confirm=true and expectedHash from the preview's contentHash; writes require user consent; update verification requires a changed expectedVersion, or a changed safeMode/protectionFromDangerousActions confirmed by read-back with no new version claimed (verifiedFlagsOnly, content not verified). An unfinished call returns a jobId for get_job_status. Full parameters and examples: call get_tool_guide('infobase_extensions').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Configuration project owning the application. |
| applicationId | yes | string | Exact target ID from get_applications; never inferred. |
| action | — | string (one of: list, install, update, uninstall) | Default list. |
| extensionName | — | string | Required for writes: exact programmatic extension name. |
| cfePath | — | string | The .cfe file; required for install/update. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| safeMode | — | boolean | Install defaults true; update preserves the installed value. |
| protectionFromDangerousActions | — | boolean | Install defaults true; update preserves the installed value. |
| expectedVersion | — | string | Optional exact read-back version; update verification requires a value different from the installed version unless only a runtime flag changed and no new version is claimed. |
| confirm | — | boolean | Default false previews; true requests consent and executes the write. |
| expectedHash | — | string | Required with confirm=true: contentHash from the preview; changed inputs require a fresh preview. |
| timeoutSeconds | — | integer | Operation deadline, 10..386; default 120; bounds the job, planning included. A timeout does not imply rollback. |
| waitSeconds | — | integer | Seconds this call waits before returning the job; default 20, integer 0..45; expiry does not cancel the operation |

## Guide
Manage compiled configuration extensions directly in an infobase, without importing an extension
project into the workspace. Resolve `applicationId` with `get_applications` first. This tool uses
EDT's installed platform resolution, stored infobase access settings and Designer connection pool.
It requires a platform supporting Designer extension operations. It never targets the base
configuration and never terminates sessions automatically.
For standalone-server applications, an unreadable session inventory or a non-Designer session
blocks writes. A Designer session is reported only by kind; it is not assumed to belong to EDT.

## Create an empty extension without a CFE

For a new empty extension, including a YAXUnit test extension, use `create_project` with
`projectKind:"extension"`, `name` and `baseProjectName`, then `update_database` on the **base
project's application**. Read [create_project](create_project.md#workflow-extension) for the complete
preview/apply sequence. This creates an EDT project and deploys it; no prebuilt `.cfe`, manual
`ibcmd extension create` or manual `ibsrv` shutdown is needed for this route.

Creation alone does not install the extension in the infobase. The update affects the base
configuration and its dependent extensions, so obtain authority for that scope and follow
`update_database`'s preview/confirmation contract. Verify installation with this tool's `action:"list"`.
Use `action:"install"` here when a compiled `.cfe` already exists, such as the separate YAXUnit engine.
Creating an extension only in the infobase, without an EDT project or a `.cfe`, is not supported here.

In windowed EDT, use `<root>/<path>` with a root name from `get_server_status.allowedRoots`. Headless EDT also accepts plain paths.

## Parameter details

- `projectName` and `applicationId` are required, including for reads. The application is never inferred.
- `action` is `list` (default), `install`, `update` or `uninstall`.
- Writes require `extensionName`: the exact programmatic name, not a synonym or a guessed file stem.
- Install/update require `cfePath`: an existing, non-empty `.cfe` on the EDT host, addressed as `<root>/<path>`.
- Install defaults `safeMode` and `protectionFromDangerousActions` to true. Update preserves each omitted
  flag and the installed active state. Explicit false is supported only through the same consent gate.
- `expectedVersion` optionally requires an exact version in the post-operation read-back. Supply it
  for versioned deployment acceptance. Updates additionally require a transition from the installed
  version to this value. If the other checks match but that evidence is missing, they return
  `success:false`, `verification:"notVerified"` even if the operation returned normally, unless a changed runtime flag was confirmed by read-back and no new
  version was claimed (`verifiedFlagsOnly`). A read-back
  mismatch remains `mismatched`. Neither a version nor an inventory hash proves binary identity.
- `confirm` defaults false. Request the preview first, back up the infobase, then repeat with true
  and `expectedHash` set to the preview's `contentHash`. The shared `ContentHash` staleness check binds
  the project/application, action, exact name,
  effective flags, expected version, source path, complete inventory and SHA-256 of the staged `.cfe`.
  Changed inputs require a fresh preview. The confirmed call checks the hash against the inventory it last read
  from the application and the current `.cfe`, so a stale hash is rejected before consent; the job then checks it
  again against the live inventory, before any mutation. A write spends its preview, and a restart of EDT forgets
  it: both need a fresh one. Per-session consent allowances do not bypass these checks.
  Windowed consent also applies; `confirm=true` does not bypass it. The headless host always allows.
- `timeoutSeconds` defaults 120 (10..386) and bounds the job from its start: queue, application lock, connection, inventory/file planning, the write and its verification. The application lookups (60s) and windowed consent (up to 62s: prompt capped at 55s plus its probe and 2s slack) run before it, in the call. The write is admitted only against the live deadline, after the final re-read: a timeout before that admission changed nothing and cannot write later (no `mutationOutcomeUnknown`). The application lock wait and the session read are cut to the time left, so their own refusal is the answer; headless never prompts.
- `waitSeconds` defaults 20 (0..45): how long this call waits for the job.

## Job mode

Every action runs as a job; consent for a write is asked in the call, before the job starts. A job that ends within
`waitSeconds` answers directly. Otherwise the answer is `status:"running"` with a `jobId`: poll `get_job_status`,
which delivers the same final JSON, and do not repeat the call. While a confirmed write holds an application, a
second confirmed write on it is refused and names that job as `blockingJobId`.
A write and a `delete_project` or `delete_infobase` of the project refuse each other the same way; a list or a preview is not refused.

`cancel_job` stops a list, a preview, and a write until the Designer write starts; such a cancel changes nothing.
After that it answers `alreadyCommitted`: a Designer operation is not transactional, so the job runs to its end.

## Calls

```json
{"projectName":"MyProject","applicationId":"<id from get_applications>","action":"list"}
```

```json
{"projectName":"MyProject","applicationId":"<id from get_applications>","action":"install","extensionName":"EDTMCP_Runtime","cfePath":"workspace-parent/extensions/EDTMCP_Runtime.cfe","expectedVersion":"1.0.0"}
```

Repeat the install with `confirm:true` and `expectedHash:"<contentHash from preview>"` after reviewing
the preview. For an existing extension use `action:"update"` and the new file/version; install
refuses to overwrite an installed name. Update
refuses to create an absent name. Uninstall also requires a preview and consent:

```json
{"projectName":"MyProject","applicationId":"<id from get_applications>","action":"uninstall","extensionName":"EDTMCP_Runtime"}
```

## Verification and failures

List returns `extensions` and `count`; every record contains the actual name, active state, safeMode,
protectionFromDangerousActions and version, or `versionReported:false` when the agent did not report it. Empty is a measured inventory, never a connection failure.
The Designer agent built into a standalone server (8.3.27, 8.5) answers with the active flag in place of
the version, and the version is lost. The tool restores `active` from that answer and returns
`versionReported:false` instead of a version; it never guesses one. On such an application
`expectedVersion` cannot be read back, so a write that supplies it ends `notVerified` with
`verificationReason`; check the version in the infobase. A flag-changing update on such an application that supplies no
`expectedVersion` ends `verifiedFlagsOnly`; with an `expectedVersion` it stays an error.

Writes reread the inventory right before and after the Designer operation. `verification:"verified"`
means presence/absence, requested runtime flags, preserved active state, unchanged other extensions,
and `expectedVersion` if supplied all matched. An update additionally requires a transition from the
previous version to `expectedVersion`; without that evidence it is `notVerified`, except when the update
changed `safeMode` or `protectionFromDangerousActions`, claims no new version (`expectedVersion` absent or
equal to the installed one) and the read-back confirms the new values (the other checks matching): then it succeeds with `verification:"verifiedFlagsOnly"`, which proves the flags
only, not that the `.cfe` content was applied (see `verificationScope`, `verificationReason`). `actualState` carries
the observed extension after install/update; `extensionInstalled:false` proves absence after uninstall.
This does not prove binary
file identity or runtime applicability in a newly opened application session.

Mismatch is an error, even if the Designer returned normally. A platform exception or timeout never
becomes success. `mutationOutcomeUnknown:true` means the infobase may already have changed; cancellation
does not roll back a load, restructuring or deletion. The worker retains the shared application lock
until it exits. Inspect `action:"list"` and the EDT Error Log before retrying. Fix credentials with
`set_infobase_credentials`; inspect busy standalone-server sessions with `infobase_sessions` and obtain
separate approval before terminating them.

Uninstall can permanently delete extension data. Recovery requires a backup; reinstalling a `.cfe`
does not restore deleted data. File-name inference, standalone flag-only edits and automatic
session termination are outside this initial contract.

Preview and confirmed install/update calls fingerprint a worker-owned temporary copy; confirmation loads
only a copy whose digest matches the preview snapshot. The copy is captured after consent, so changing
the source file while the consent dialog is open refuses the write and cannot substitute the bytes sent to Designer.
The copy remains owned by the worker until the operation finishes and is then removed.
The staged SHA-256 is rechecked after admission checks, immediately before loading.
A local writer can still change bytes between that check and Designer opening the file.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
