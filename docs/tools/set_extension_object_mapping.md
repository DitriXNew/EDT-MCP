# set_extension_object_mapping

Disable UUID checks or relink adopted extension objects and their members to the current base by name in one atomic call (Designer: disable check / keep name, change mapping). Call once WITHOUT confirm to preview, then with confirm=true and expectedHash=contentHash to apply. Full parameters and examples: call get_tool_guide('set_extension_object_mapping').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Extension project. |
| operation | yes | string (one of: disable, relink) | Mapping operation. |
| objectFqns | — | array | Adopted objects and their members; omit for all. TYPE tokens: en/ru. |
| confirm | — | boolean | Default false: preview only. true applies the preview. |
| expectedHash | — | string | Required with confirm=true: contentHash from preview. |
| offset | — | integer | Rows to skip; default 0. |
| limit | — | integer | Page size; default 100, range 1..500. |

## Guide
## Guide

Change UUID mapping for adopted objects of an extension, including adopted members, in one BM transaction.
Use `modify_metadata` for the control state of a single object's other properties.
This tool changes only `extendedConfigurationObject`; it does not change the root's keepMapping setting.

| Designer action | Operation |
|---|---|
| Disable check | `disable`: set the mapping state to `None` |
| Keep name, change mapping | `relink`: copy each same-named base object's UUID and set `Checked` |
| Clear mapping | Not offered: EDT's separate service value has not been established |
| Select mapping | Outside this tool; arbitrary UUID selection is not supported |

`disable` drops the UUID from EDT's saved `.mdo` representation. The old UUID may remain in memory until
restart; state `None` means the effective mapping is absent. `relink` uses the current base, never an old
UUID lookup, and skips objects with no same-named counterpart (`missingInBase`).
`disable` clears any stored mapping state to `None` when the extension block has that control state,
even if the current runtime rules no longer offer `Checked`; an existing `None` is unchanged.
`relink` requires EDT to offer `Checked`. Rows without a control state, or without offered `Checked`
for `relink`, remain visible as `skip` / `stateNotOffered`. The extension root is included and follows
the same rules. Own objects are never changed.

## Preview and apply

Call without `confirm` first:

```json
{"projectName":"Trade.MyExtension","operation":"disable","offset":0,"limit":100}
```

Read all pages before applying. `contentHash` covers the complete plan, including rows outside the page,
operation, project/base identities and keepMapping. It is the same on every page of an unchanged plan.
Then repeat the operation and selection with `confirm:true` and `expectedHash` equal to that token:

```json
{
  "projectName":"Trade.MyExtension","operation":"disable",
  "confirm":true,"expectedHash":"<contentHash>"
}
```

The entire plan is recomputed in the write transaction before any row changes. A changed plan is refused
without a new token: preview again. Nothing is written unless the complete plan still matches.
After success, a fresh preview/confirm reports `unchanged` and queues no export. A token from before the
successful write is stale; use the token of the new preview even for an unchanged plan.

Rows are ordered by canonical English FQN, root first, with members after their owner.
`link` is `linked`, `uuidDiffers`, `matchedByName`, `missing`, or `baseUnavailable`.
`totals` counts the complete selection; `rows` is only the requested page.
At `offset >= total`, rows are empty and `hasMore` is false. One transaction permits up to 5000 changes;
narrow `objectFqns` when this limit is exceeded. Adopted descendants are always included.

## One extension for different bases

1. Create the extension with `keepMappingToExtendedConfigurationObjectsByIDs:false`, or set that property
   to false on its existing `Configuration` root using `modify_metadata`.
2. Preview and confirm `operation:"disable"` to remove existing UUID checks, including languages and forms.
3. Run `clean_project` on the extension, then `get_project_errors`.
4. Use `export_configuration_to_xml`; inspect the exported files for absence of
   `ExtendedConfigurationObject` and the false `KeepMappingToExtendedConfigurationObjectsByIDs` setting.
5. Verify installation against each target configuration on a machine with the 1C platform.

Changing keepMapping alone does not repair objects already adopted. If it stays true, newly adopted objects
acquire UUID links again. The response warns and supplies a `modify_metadata` follow-up call.
`disable` also works while the base metadata is unavailable; `relink` requires an open, loaded base.

## Move and relink

First preview and confirm `set_extension_base_project` to select the new base and finish its restart.
Then preview and confirm `operation:"relink"`. Matching objects, including languages and members, get
UUIDs of the new base; missing counterparts are listed and skipped. To restore mapping to the old base,
change back with `set_extension_base_project` and run `relink` again.

The runtime base must agree with `Base-Project` as EDT reads the manifest. Align them with
`set_extension_base_project` if they differ. This tool neither changes the base nor restarts the project.
EDT markers may be stale after a write: run `clean_project` explicitly before reading errors.

## Failures and recovery

Missing project/operation, invalid selections, foreign hashes, excessive changes, unavailable services,
unsaved editors, a busy/restarting project, or a mismatching relink base are refused before any write.
Save unsaved editors in EDT; retry after startup/restart, or preview again as directed by the error.
An explicit selection reports all invalid entries together and never falls back to the whole extension.
Case-insensitive duplicate Names at any object/member level are refused with the candidates and UUIDs;
resolve those Names in EDT before previewing again. Exact case does not select one of several matches.

- Successful changed calls report `verificationState:"verified"` after disk export and a separate BM read.
- `mutationCommitted` with `verificationState:"pending"`: the write committed, but derived data or readback
  did not finish within the bounded verification wait. Wait for EDT, inspect the model, then preview again.
  The write is retained; do not repeat the previous confirm blindly.
- `mutationCommitted`: the BM write committed but export/readback failed, or the base changed during the call.
  Inspect each reported object with `get_metadata_details`, the `.mdo` files and the current base;
  preview again before retrying. An unreadable readback is a failure, not a successful verification.
- `mutationOutcomeUnknown`: a started UI-thread operation did not finish within its wait or was interrupted.
  It may still finish. Inspect the project and wait for it to settle before previewing again.
- A plain refusal ends with "Nothing was changed." Transaction failure rolls back the entire batch.

## Parameter details

- `projectName`: required extension project name.
- `operation`: required `disable` or `relink`. `clear` is deliberately absent from the enum.
- `objectFqns`: optional nonempty array of adopted object/member addresses. Omit to cover all adopted objects.
  Each selection includes its adopted descendants. TYPE/KIND tokens accept English and Russian; programmatic
  Names resolve without case sensitivity, with `ё` retried as `е`. Synonyms are not addresses.
  Example: `["Язык.English","Справочник.Catalog"]`. Responses use canonical English tokens.
- `confirm`: optional, default false; preview has no writes.
- `expectedHash`: required when confirming, including an unchanged plan; use preview's `contentHash` verbatim.
- `offset`: optional nonnegative integer, default 0.
- `limit`: optional integer in 1..500, default 100. Pagination never reduces the write scope.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
