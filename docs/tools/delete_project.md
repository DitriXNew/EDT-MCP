# delete_project

Remove an EDT project from the workspace, optionally with its sources on disk. DESTRUCTIVE and IRREVERSIBLE. Two-phase: call once WITHOUT confirm to preview, then again with confirm=true to apply. To erase a folder OUTSIDE the workspace, also pass deleteExternalContent=true; otherwise use deleteContent=false to keep the files. An unfinished deletion returns a jobId - poll get_job_status, do not repeat it. Parameters and examples: get_tool_guide('delete_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Name of the EDT project to remove from the workspace. |
| deleteContent | — | boolean | true = also delete the project's files from disk; default false = only unregister the project from the workspace (files stay on disk). |
| deleteExternalContent | — | boolean | Required with deleteContent=true for a folder outside the workspace; default false. Ignored when files are kept or the folder is inside the workspace. |
| confirm | — | boolean | true = perform the removal; default false = preview only (what would be removed, no change). |
| waitSeconds | — | integer | Seconds this call waits before returning the job; default 20, integer 0..45; expiry does not cancel the operation |

## Guide
Removes an EDT project from the workspace. It is the inverse of `import_configuration_from_xml` and the natural cleanup step after an import round-trip (export -> import -> verify -> delete).

## Think twice - destructive (confirm-preview)

Removing a project is destructive. With `deleteContent=true` the project's files are ALSO deleted from disk and cannot be recovered. The tool is guarded by a two-phase workflow (mirroring delete_metadata):
1. **Preview** (`confirm` omitted / false, the default): resolves the project and returns `action='preview'`, `confirmationRequired=true`, the project name and the `deleteContent` flag - WITHOUT removing anything.
2. **Delete** (`confirm=true`): removes the project; the result reports `action='deleted'`. A deletion that takes longer than `waitSeconds` continues as a [background job](#background-job).

For a project folder **outside the workspace**, `deleteContent=true` is refused unless
`deleteExternalContent=true` is also supplied, even for a preview. The refusal says the project's entire
folder would be erased, including `.git` if present. This guard applies before consent in
headless, environment-bypass and all consent modes. Prefer `deleteContent=false` to unregister
an imported Git checkout while keeping its files. To deliberately erase it, preview with both
deletion flags, inspect the folder warning, then repeat with `confirm=true` and both flags.

## Parameter details

- **projectName** (required): the EDT project to remove. Must exist in the workspace (use `list_projects` to see what is available).
- **deleteContent** (boolean, default false): false unregisters the project from the workspace but leaves its files on disk (it can be re-imported); true also deletes the files from disk (irreversible).
- **deleteExternalContent** (boolean, default false): required with `deleteContent=true` outside the workspace;
  it permits erasing that entire folder. It does not replace preview, `confirm` or consent.
  Ignored when files are kept or the project folder is inside the workspace.
- **confirm** (boolean, default false): false previews; true performs the removal.
- **waitSeconds** (integer, default 20, 0..45): how long the confirmed call waits before it returns a `jobId`; 0 returns at once. Consent is asked before the job starts and is not part of this wait. A preview ignores it.

## Result

JSON with `action` ('preview'/'deleted'), `confirmationRequired` (preview only), `project`, `deleteContent`, and a `message`. A deletion also includes `state` (see below). An unfinished deletion has `jobId` and `status` instead of `action`.

## Background job

When the call returns a `jobId`, poll `get_job_status` until it is done: its Result is the same JSON the call would have returned. Do not repeat the deletion.

- The project is held until the job ends: another deletion or another project job on it is refused and names the `blockingJobId`. A deletion is refused the same way, before consent, while another job uses the project: also an `update_database`, a launch job that updates first, an `infobase_extensions` write, a `standalone_server` start, stop or restart, or a `git` `fetch` or `push` in the repository the project lies in.
- `cancel_job` stops the job only while it still waits for its turn or for the workspace lock; nothing is deleted then. Once the deletion has begun, cancellation is refused as already committed.
- An error with `mutationOutcomeUnknown` means the deletion had begun: part of the files can be gone. Check `list_projects` and the folder before you retry.
- The job refuses with nothing deleted if the project's folder is no longer the one that was confirmed.

## What 'deleted' means

`action='deleted'` means the Eclipse workspace resource was deleted. EDT releases its project context asynchronously, after outstanding builds finish. The deletion waits up to **30 s** for that release and reports it separately:

- `state='released'`: EDT has processed a DELETE stop, or its DT registration is absent and its workspace context is no longer started. Sequential callers can now `clean_project` the base or `create_project` the same name.
- `state='releasing'`: the resource is gone, but EDT has not released its context within 30 s. Do not `clean_project` its base or `create_project` the same name yet: EDT may try to restart the deleted project and fail. Let EDT finish its background work; if release cannot be verified, restart EDT before retrying. Until EDT has released the context, for up to 10 minutes, jobs on this project name are refused with this job as `blockingJobId`, although the job has ended.
- `state='unverified'`: the resource is gone, but lifecycle services are unavailable, so release could not be verified. Avoid those follow-up operations until release can be verified; restart EDT if needed.

`list_projects` enumerates Eclipse workspace resources. A deleted resource can already be absent there while EDT still holds its context; absence does not prove context release.

This guarantee covers sequential calls. A simultaneous clean of the base from another client can stop and restart contexts during the release check; serialize such workspace operations.

## Gotchas

- The project must exist; a missing project is rejected with a `list_projects` hint.
- Terminate any running launch against the project first; a busy project can fail to delete while it is held.
- With `deleteContent=false` the on-disk files remain; register an existing EDT folder again with
  `import_existing_project`.
- Workspace containment uses real paths and filesystem identity, including symlinks and the volume's case rules;
  unresolved local locations refuse content deletion. Eclipse linked folders lose their workspace links,
  not their external targets; files physically inside the project folder are still erased with it.
- The release wait has a fixed 30 s bound and no input parameter; a running build can delay EDT beyond it.
- After consent the deletion waits at most 30 s for the workspace lock. If EDT stays busy the answer has `reason: workspaceBusy`, names what holds the lock in `busyWith`, and nothing was deleted; retry once EDT has finished.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
