# set_extension_base_project

Change the base configuration project of an existing extension project, as EDT's project editor does: EDT rewrites DT-INF/PROJECT.PMF and restarts the extension. Call once WITHOUT confirm to preview (adopted objects with no counterpart in the new base, which applications update_database would then target), then again with confirm=true to apply. Nothing is adopted, removed or re-linked. Full parameters and examples: call get_tool_guide('set_extension_base_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Extension project whose base project changes. |
| baseProjectName | yes | string | Open configuration project that becomes the base. |
| confirm | — | boolean | true = apply; default false = preview only (no change). |

## Guide
Changes which configuration project an existing EXTENSION is based on, the way the base project field of EDT's extension editor does: EDT rewrites `DT-INF/PROJECT.PMF` (`Base-Project`) and restarts the extension. Adopted objects, their UUIDs and the extension's properties are not touched, and no extension file is rewritten. Call it once WITHOUT `confirm` to preview, then again with `confirm=true`.

## When to use

- One extension has to move to another base configuration (for example a library extension built once and used with two bases) instead of export -> delete -> import.
- To CREATE an extension on a base use `create_project`; to open an existing one use `import_existing_project`.
- Only extensions are supported. A configuration has no base; external-objects projects are refused.

## Parameter details

- **projectName** (required): the extension project.
- **baseProjectName** (required): an open, loaded configuration project that becomes the base.
- **confirm**: `true` applies; default `false` previews and changes nothing.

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

- `missing`: delete the adopted object with `delete_metadata`, or add the same-named object to the new base.
- `uuidDiffers` while `keepMappingByIds` is true: the platform refuses to apply the extension. `modify_metadata` with `name: "extendedConfigurationObject"` and `state: "Checked"` re-links the object to the new base object, `state: "None"` turns the link off; or set `keepMappingToExtendedConfigurationObjectsByIDs=false` on the configuration root.
- Then compare the properties of the paired objects with `get_metadata_details` and `controlledMismatches=true`.

## The change

`action: "changed"`, `restart: "completed"` once the extension has restarted and EDT has re-read the manifest. `manifestBase` is the `Base-Project` read back from the manifest. The same call with the old base undoes it.

- `restart: "pending"`: the base is changed but the restart did not finish in 180 seconds. Do not call again; poll `list_projects` until the extension is ready.
- `action: "unchanged"`: EDT and the manifest already name that base; nothing was done.
- The manifest file changes on disk: commit or revert it together with the extension.
- Applications and infobases: the tool does not rebind anything. If the extension has no applications of its own, `update_database` now uses those of the new base; check `get_applications` and the preview's warnings before updating a database. An update started from EDT's own UI is not visible to this tool.

## Refusals (nothing is changed)

Project missing, closed, a configuration or external-objects project, or not yet classified; base missing, closed, not a configuration or not loaded; the extension or the new base not ready; the manifest and EDT disagree about the current base (wait for `list_projects` to show the extension ready, or run `clean_project`); an `update_database` job running for the extension or either base; unsaved editor changes in the extension (windowed EDT only); another call changing the same extension.

An unavailable current base (closed or missing) is not a refusal: the previous base is read from the manifest and the preview warns about it.

## Failures

- `mutationCommitted`: the base was changed (or restored after a failure) and the follow-up failed; the message says what to check.
- `mutationOutcomeUnknown`: the call timed out or could not be verified; check `list_projects` and `DT-INF/PROJECT.PMF` before calling again.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
