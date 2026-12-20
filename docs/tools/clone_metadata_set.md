# clone_metadata_set

Clone a set of metadata objects into another project with EDT's native copy, optionally swapping a name prefix. Call without confirm to preview the plan, then repeat the same arguments with confirm=true and expectedHash. Every token starting with fromPrefix is rewritten in module text, strings and model strings; links between the objects follow. Full parameters and examples: call get_tool_guide('clone_metadata_set').

Skill: `edt-metadata-changes`: load it by name, or resources/read `skill://edt-metadata-changes/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Configuration or extension project of the source (an extension's own objects only) |
| targetProjectName | yes | string | Another configuration or extension project to clone into |
| fqns | yes | array | 1..100 top object FQNs (Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, non-global CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption, CommonPicture), or only owned templates Type.Owner.Template.Name. Only the TYPE tokens may be Russian/English; Name is a programmatic identifier |
| fromPrefix | — | string | Name prefix in the source, for example Old_; only with toPrefix |
| toPrefix | — | string | New prefix replacing fromPrefix; only with fromPrefix |
| confirm | — | boolean | Default false: preview only. True requires expectedHash from the same preview |
| expectedHash | — | string | contentHash from preview; required with confirm=true |

## Guide
Clone a set of top objects (Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, non-global CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption, CommonPicture) from one configuration or extension project into ANOTHER one, in one operation, optionally swapping a name prefix (for example `Old_` to `New_`). Call it once WITHOUT `confirm` to preview the plan, then again with `confirm=true` and `expectedHash`. For one object, or a clone inside one project, use `clone_metadata_object`.

## Why not clone_metadata_object per object

EDT's native paste copies one object at a time and keeps a link between two copied objects pointing at the source (or at a same-named object that does not exist yet), and two objects that reference each other cannot be cloned one by one at all. This tool copies every member with EDT's copier, then retargets the links between the members to their clones and checks that no link or string still points at the source. Only the extension's own objects of a source extension are cloned; adopted objects (except adopted templates, see Owned templates), external-objects projects, global common modules and nested members other than owned templates are refused.

## Parameters

- **projectName**, **targetProjectName** (required): the source and a DIFFERENT destination project.
- **fqns** (required): 1..100 top object FQNs, or only owned templates (below). The TYPE token may be Russian or English; the name is the programmatic identifier, not a synonym. List candidates with `get_metadata_objects`.
- **fromPrefix**, **toPrefix**: both or neither. Without them the objects keep their names (a plain set clone).
- **confirm**, **expectedHash**: preview and apply; `expectedHash` is the preview's `contentHash`.

```json
{"projectName":"Source","targetProjectName":"NewExtension","fqns":["Catalog.Old_Items","CommonModule.Old_Utils","Role.Old_Users"],"fromPrefix":"Old_","toPrefix":"New_"}
```

## The rewrite rule

A token is a run of letters, digits and underscores. EVERY token that starts with `fromPrefix` (compared without case, so Cyrillic works) is rewritten to start with `toPrefix`, in:

- the names of the objects and of their members (attributes, tabular sections, dimensions, resources, forms, templates, commands, enum values, predefined items);
- BSL module text (object, manager, form, command and common modules), including string literals, query texts and comments;
- model strings of the objects: form item and attribute names, event handlers, data paths, dynamic list queries, `ScheduledJob.methodName`, RLS texts of roles.

It is the same replacement an external script does, so it also renames a method, a variable or an attribute of a BORROWED object that merely carries the prefix. A token inside a longer word is not touched. A name without the prefix keeps its name.

NOT rewritten: synonyms, titles and tooltips (a clone keeps the synonyms of its source exactly, even where EDT's own paste would derive a new one from the new name), spreadsheet templates (`.mxlx`), data composition schemas (`.dcs`: a Report's or DataProcessor's own schema is copied unchecked; a DCS CommonTemplate member is refused), help pages (`.html`), binary files, the command interface (`.cmi`). The picture file of a CommonPicture (any of gif, bmp, png, jpg, jpeg, zip, svg) is copied through the model and its bytes are verified against the source after the export, like any other copied file.

## The preview

`action: "preview"` and:

- `objects[]`: `sourceFqn` and the `fqn` that will be created, `renamed`;
- `renames`: counters of what the swap changes (`memberNames`, `modelStrings`, `moduleFiles`, `moduleTokens`);
- `moduleRewrites[]`: each source module file with its replacement count;
- `unmatchedPrefixedNames[]` (first 50, then `unmatchedTruncated:true`): prefixed tokens in text that are NOT the name of an object or member of the set - `name`, `newName`, `file`, `line`. Each must exist in the destination under the new name: it is an attribute added to a borrowed object, a method of another module, or an object you forgot. Read this list before confirming;
- `contentHash`, `warning`.

The preview writes and reserves nothing. The hash covers the members, the destination, the prefixes and the exact rewritten bytes; it is checked again inside the write.

## Order of work

1. Every object the set references (types, owners, register records, forms, rights rows) must exist in the destination, or be in the set. If not, the preview is refused with `missingReferences[]` and `addToSet[]`: source objects with the prefix that belong to the set - add them to `fqns` and preview again.
2. For an extension destination, FIRST adopt the base objects the set references with `adopt_metadata_object`, THEN clone the set. In a configuration, create the missing ones first.
3. Preview, read `unmatchedPrefixedNames`, confirm.

## Owned templates

`fqns` may instead hold only owned templates, `Type.Owner.Template.Name` (or `Макет`), without prefixes. Each is added under its name to the same owner in the destination (in an extension, adopt the owner first); its content is copied byte for byte and verified after export. Refused: a data composition schema, a missing owner, a name the owner or its base already has.

An ADOPTED SpreadsheetDocument template (its extension replaced the content) is cloned only into another extension of the same base configuration: in the apply's transaction EDT's adopter adopts the base template there (and its owner, when the destination lacks it; added objects are exported too), then the adopted content gets the source's content, including the base sheet it extends. The destination file is verified byte for byte against the source after export. Refused: a destination that is not an extension of the same base, a template the destination already has (adopted or own; clone never overwrites: remove it there with `delete_metadata` first, or edit it with `template_content`), any other template type, and content that references objects of the source extension the destination lacks (`missingReferences`: adopt them there first). A rollback leaves nothing: the adoption is part of the same BM transaction.

Other refusals, all before any write: a new name that is taken in the destination or its base (or is a session parameter for a functional option), two members that would get the same name, two form attributes, commands or items (all items of a form share one scope) that would get the same name (compared without case), a BSL module that is not valid UTF-8, a vendor-supported destination, an invalid prefix, more than 100 objects.

## Apply, result and recovery

The apply is one BM transaction on the destination; files (modules, templates) are written inside it; a rollback removes what this call created. The result has `action:"cloned"`, `objects[]`, `resources[]` (each `verified` after export; a rewritten module has `rewritten:true` and its hash is that of the rewritten text) and `persisted:true` only after the export barrier, file checks and the `Configuration.mdo` registration check. The markers of the written objects are reported like for other metadata writers (`markersIncomplete`, `markerCount`, `markers`): errors there usually mean an entry of `unmatchedPrefixedNames`.

A failure carries one flag (also when the export is not confirmed in time: then the error text is the barrier's and `resources[]` lists the expected files):

- `mutationCommitted:true` with `fqns`: the model change is in, export or verification failed. Run `resync_to_disk`, or remove the set with `delete_metadata` on each FQN.
- `rolledBack:true`: BM rolled back and no object was created (no `fqns`); `removedFiles` were deleted. `remainingFiles` are files of this call that could not be removed (this also sets `mutationOutcomeUnknown`): delete exactly those (a folder only when empty). `keptFolders` hold content this call did not write: leave them.
- `mutationOutcomeUnknown:true` alone, with `fqns`: `writtenFiles` may remain. Inspect `get_metadata_objects` and the project files, and do NOT repeat `confirm`.

Incoming relations of the sources (subsystems, other roles, exchange plans) stay in the source project: look them up with `find_references` and add the clones with `modify_metadata`. Run `get_project_errors` on the destination afterwards.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
