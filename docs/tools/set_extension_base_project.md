# set_extension_base_project

Change the base configuration project of an existing extension project, as EDT's project editor does: EDT rewrites DT-INF/PROJECT.PMF and restarts the extension. Call once WITHOUT confirm to preview (adopted objects with no counterpart in the new base, which applications update_database would then target), then again with confirm=true to apply; an unfinished change returns a jobId - poll get_job_status, do not call again. Nothing is adopted, removed or re-linked. Full parameters and examples: call get_tool_guide('set_extension_base_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Extension project whose base project changes. |
| baseProjectName | yes | string | Open configuration project that becomes the base. |
| confirm | — | boolean | true = apply; default false = preview only (no change). |
| waitSeconds | — | integer | Seconds this call waits before returning the job; default 20, integer 0..45; expiry does not cancel the operation |

## Guide
Changes which configuration project an existing EXTENSION is based on, the way the base project field of EDT's extension editor does: EDT rewrites `DT-INF/PROJECT.PMF` (`Base-Project`) and restarts the extension. Adopted objects, their UUIDs and the extension's properties are not touched, and no extension file is rewritten. Call it once WITHOUT `confirm` to preview, then again with `confirm=true`.

## When to use

- One extension has to move to another base configuration (for example a library extension built once and used with two bases) instead of export -> delete -> import.
- To CREATE an extension on a base use `create_project`; to open an existing one use `import_existing_project`.
- Only extensions are supported. A configuration has no base; external-objects projects are refused.

## Parameter details

- **projectName** (required): the extension project.
- **baseProjectName** (required): an open, loaded configuration project that becomes the base. An unknown name is refused with "Base project 'X' not found"; take names from `list_projects`.
- **confirm**: `true` applies; default `false` previews and changes nothing.
- **waitSeconds**: how long a confirmed call waits for the change, default 20, integer 0..45. A preview ignores it.

## Example

```json
{"projectName": "MyExtension", "baseProjectName": "TradeNext"}
```

then the same arguments with `"confirm": true`.

## The preview

`action: "preview"`, `confirmationRequired: true`, and:

- `adopted`: every adopted top-level object (and the configuration root) compared with the NEW base by name. `rows` lists those with `pair: "missing"` (no same-named object in the new base) or `pair: "uuidDiffers"` (a same-named object exists, but the adopted object is linked to another UUID); `linked` and `matchedByName` are only counted. At most 50 rows, then `truncated: true`. `unavailable` replaces the counts when the models could not be read.
- `applications`: `before` and `after` show which applications `update_database` would use for the extension: its own if it has any, otherwise those of its base project. `after` is a forecast.
- `warnings` and `next`.

Nothing is adopted, removed or re-linked, by the preview or by the change. After a change EDT marks adopted objects without a counterpart with `md-ext-legacy-*` errors; read them with `get_project_errors` on the extension. `get_metadata_details` with `controlledMismatches` reports such an object only as UNAVAILABLE, so do not use it to find them.

## Fixing differences after the change

For atomic batch relinking, use [set_extension_object_mapping](set_extension_object_mapping.md).

- `missing`: delete the adopted object with `delete_metadata`, or add the same-named object to the new base.
- `uuidDiffers` while `keepMappingByIds` is true: the platform refuses to apply the extension. `modify_metadata` with `name: "extendedConfigurationObject"` and `state: "Checked"` re-links the object to the new base object, `state: "None"` turns the link off; or set `keepMappingToExtendedConfigurationObjectsByIDs=false` on the configuration root.
- After a re-link through `modify_metadata`, run `clean_project` on the extension (about 5 seconds) and only then read `get_project_errors` or preview again. The `markers` in the `modify_metadata` answer and `get_project_errors` right after the edit are stale; a `state: "None"` object still shows as `uuidDiffers` in a preview until the extension restarts.
- Then compare the properties of the paired objects with `get_metadata_details` and `controlledMismatches=true`.
- `adopted` counts the top-level objects and the languages only. EDT also reports errors for nested adopted objects (for example a form of an adopted catalog), and an error for an adopted language has Location `Configuration`; read them all with `get_project_errors`.

## The change

`action: "changed"`, `restart: "completed"` once the extension has restarted and EDT has re-read the manifest (usually 3 to 7 seconds). `manifestBase` is the `Base-Project` read back from the manifest. The same call with the old base undoes it.

A confirmed change runs as a background job. Refusals and `unchanged` answer in the call. A change that ends within `waitSeconds` answers as above; otherwise the answer is `{ "success": true, "status": "running", "jobId", "project", "baseProject", "message" }` - nothing is reported changed yet. Poll `get_job_status` with that `jobId` for the same final answer, its `mutationCommitted` / `mutationOutcomeUnknown` marker included; do not call again meanwhile (the extension is held and a second call is refused). `cancel_job` stops the job only before EDT is asked for the change - then nothing was changed; after that it answers `alreadyCommitted` and the job runs to its end.

- `restart: "pending"`: the base is changed but the restart did not finish in 180 seconds. Do not call again; poll `list_projects` until the extension is ready. While that restart is still ahead, `update_database`, launches and base changes of these projects stay refused (for up to three more minutes).
- `action: "unchanged"`: EDT and the manifest already name that base; nothing was done. The answer still carries `adopted` and `applications` (`before` equals `after`).
- The manifest file changes on disk: commit or revert it together with the extension. The warning appears only when the file content really differs from before the call (going back to the original base leaves it as it was).
- While an adopted module has no counterpart in the new base, EDT may log a platform NullPointerException from `BslJavaValidator.checkModuleExtension`; it is harmless and not caused by this tool.
- Applications and infobases: the tool does not rebind anything. If the extension has no applications of its own, `update_database` now uses those of the new base; check `get_applications` and the preview's warnings before updating a database. An update started from EDT's own UI is not visible to this tool.

## Refusals (nothing is changed)

Project missing, closed, a configuration or external-objects project, or not yet classified; base missing, closed, not a configuration or not loaded; the extension or the new base not ready; the manifest and EDT disagree about the current base (wait for `list_projects` to show the extension ready, or run `clean_project`); an `update_database` job running for the extension or either base, or anything else publishing for them (a launch, a YAXUnit run); unsaved editor changes in the extension (windowed EDT only); another job working on the same extension, or an earlier change of these projects that has not ended or whose restart is not over; the current base of the extension cannot be read (EDT has not loaded the extension, or the manifest is missing or being rewritten).

The other way round, while a confirmed call changes the base, `update_database`, launches and YAXUnit runs for the extension or either base are refused with "A base project change is in progress"; retry them after it.

An unavailable current base (closed or missing) is not a refusal: the previous base is read from the manifest and the preview warns about it.

## Failures

- `mutationCommitted`: EDT's change ended and the base is not proven unchanged - it was changed, left half-changed, or restored after a failure - and a later step failed; the message says what to check.
- `mutationOutcomeUnknown`: EDT's change did not end in time (it timed out or was interrupted) and may still apply; check `list_projects` and `DT-INF/PROJECT.PMF` before calling again. Until EDT ends it and the restart it causes is over, `update_database`, launches and base changes of these projects stay refused; restart EDT if that never clears.
- A plain error "EDT did not start changing the base project": EDT did not run the change at all (it is busy, suspended or shutting down). Nothing was changed; retry.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
