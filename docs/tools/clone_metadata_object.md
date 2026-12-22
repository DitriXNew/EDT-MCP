# clone_metadata_object

Clone one metadata object with EDT's native paste semantics. Call once without confirm to preview, then repeat the same newName and transfer selection with confirm=true and expectedHash. Code text stays unchanged; incoming relations transfer only when selected. Full parameters and examples: call get_tool_guide('clone_metadata_object').

Skill: `edt-metadata-changes`: load it by name, or resources/read `skill://edt-metadata-changes/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | Configuration or extension project of the source (an extension's own objects only); the clone stays here unless targetProjectName is set |
| targetProjectName | — | string | Another configuration or extension project to clone into; omit to clone inside projectName. No transfer; references missing there are refused |
| fqn | yes | string | Top Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, non-global CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption or CommonPicture FQN. Only the TYPE token may be Russian/English; Name is a programmatic identifier, not a synonym |
| newName | — | string | Unused 1C identifier; omit for EDT's automatic free name |
| confirm | — | boolean | Default false: preview only. True requires expectedHash from the same preview scope |
| expectedHash | — | string | contentHash from preview; required with confirm=true |
| transfer | — | array | Default []: keep incoming relations unchanged. Select {kind:'subsystem'\|'roleRights', owner:'Subsystem.X'\|'Role.Y'} and preview that selection before confirming |

## Guide
Clone one Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption or CommonPicture inside a configuration project, or one of an extension's own objects inside that extension, or into another configuration or extension project with `targetProjectName`, including its owned forms, commands, modules, templates, predefined items, enum values, register fields and role rights model. Adopted sources, external-objects projects, Configuration, global common modules and nested members are refused. Only TYPE tokens are bilingual; names are programmatic identifiers, never synonyms.

## Preview and confirm

1. Call without `confirm` (or with `confirm:false`). Supply the intended `newName` and `transfer` selection in this preview too.
2. Inspect `resources`, `incomingRelations`, `notCopied`, `referenceScanComplete` and the warning. Incoming entries identify their `kind`, `owner` and `transferSupport`. The indexed reference scan is best effort; an incomplete scan never means there are no incoming relations. It is also incomplete when EDT skips the checks that index code references; the warning then names the switch. Dynamically constructed code names are not enumerable.
3. Repeat the same project, source, name and selection with `confirm:true` and `expectedHash` equal to preview's `contentHash`. Missing/stale hashes refuse before copying. Changing the transfer selection requires another preview. A name is not reserved by preview.

```json
{"projectName":"MyConfiguration","fqn":"Catalog.Products","newName":"ProductsCopy"}
```

After reviewing incoming owners, preview the selected scope:

```json
{"projectName":"MyConfiguration","fqn":"Catalog.Products","newName":"ProductsCopy","transfer":[{"kind":"subsystem","owner":"Subsystem.Sales"},{"kind":"roleRights","owner":"Role.Sales"}]}
```

```json
{"projectName":"MyConfiguration","fqn":"Catalog.Products","newName":"ProductsCopy","transfer":[{"kind":"subsystem","owner":"Subsystem.Sales"},{"kind":"roleRights","owner":"Role.Sales"}],"confirm":true,"expectedHash":"<contentHash from the selected-scope preview>"}
```

## Names and native semantics

`newName` is optional. When present it must be an unused 1C identifier in the source's metadata collection, compared without case. It is assigned before attachment: there is no temporary auto-named object and no rename/refactoring of the source. Omit it to use EDT's free-name algorithm; always use the returned actual `fqn` in later calls.

The operation uses the exported native paste copier behind `IModelObjectCopySupport`, retaining its graph, external-resource, type-reference and identity handling. The service's private factory accepts no name and opens its own transaction, so the tool configures its public `AttachingModelObjectCopier` inside one global BM write. It retains the configuration copier's filters (the `extension` block and `objectBelonging` are copied only in an extension project, as in EDT) and its additional-index identity handling. Predefined item ids follow native paste unchanged; they are not metadata UUIDs. Compare them with navigator Copy/Paste during live acceptance.

## Kind notes

- **Enum:** values are copied with the same names and new UUIDs.
- **InformationRegister:** dimensions, resources, attributes, forms and modules are copied. Documents' `registerRecords` stay on the source and appear in `notCopied`. For a register with `writeMode=RecorderSubordinate` the warning says the clone has no recorder: add it to a document's `registerRecords` with `modify_metadata`, or set its `writeMode` to `Independent`.
- **ScheduledJob:** the clone keeps `methodName` and `use`. When the source is enabled, the warning says both jobs will run the same method; disable one with `modify_metadata`.
- **CommonModule:** the module text is copied unchanged, so calls inside it like `Source.Method(` still call the source; `codeReferences` lists them with the `CommonModule.Source` forms. A global module (`global=true`) is refused: its clone would duplicate exported methods in the global context.
- **Role:** the rights model (`Rights.rights`), its RLS restrictions and templates and the role flags are copied to the clone. Other roles and subsystems are not changed unless selected in `transfer`.
- **ExchangePlan:** the clone gets a fresh `thisNode` UUID and retains its content references.
- **CommonTemplate:** the template content file (`Template.mxlx`, `Template.txt`, `Template.dcs`, ...) or model is copied unchanged. Calls like `GetCommonTemplate("Source")` are string literals and are not found in `codeReferences`: search the code yourself for the source name. A data composition schema template (`templateType=DataCompositionSchema`) is refused for a clone into another project: references inside the schema (field and parameter types) are not checked yet there and could dangle; clone it within the same project, or move it with `export_configuration_to_xml` and `import_configuration_from_xml`.
- **CommonCommand:** the command module (`CommandModule.bsl`) and help pages are copied unchanged. Where one configuration holds the clone and the source (the same project, or two projects of one configuration, see Extensions) a command with `commandParameterType` appears next to the source, with the same presentation, in the forms of those types: the warning says so; change the clone's synonym or group with `modify_metadata`. The command interface (`.cmi`) is not part of the model and is not transferred; add the clone to it by hand. The standard command group is a plain value and is not a reference.
- **FunctionalOption:** the clone keeps `location` and `content`, so where one configuration holds the clone and the source (the same project, or two projects of one configuration, see Extensions) both options read the same storage (the warning says so); point the clone's `location` to its own storage and edit its `content` with `modify_metadata`. An option named like a `SessionParameter` is an EDT error, so such a name is refused before any write, also when it is the name EDT would pick without `newName` (the source name without its digit suffix plus a number, the first one no option has): pass a `newName` then. In an extension a session parameter of its base configuration counts too.

## Extensions

In an extension project only the extension's own objects are cloned; the clone stays in the same extension. An adopted source (`objectBelonging=Adopted`) is refused: clone it in the base configuration and adopt the clone with `adopt_metadata_object`. Subsystem and role owners the extension adopted are reported with `transferSupport=reportedOnly` and stay in `notCopied`; selecting one is refused, so the clone is never written into an adopted object. The warning names a clone name that does not start with the extension's `namePrefix` (EDT's `extension-md-object-prefix` check); without `newName` the automatic name keeps the source name's start.

An extension inherits every object of its base configuration, adopted or not, and every check looks at them. A clone name that the base configuration uses for an object of the same kind which the extension has not adopted is refused, whether passed as `newName` or picked by EDT (pass a `newName` then); to extend that base object, adopt it with `adopt_metadata_object` instead. The base project must be loaded for that check, otherwise the clone is refused until it is. A clone written into an extension from its base configuration with `targetProjectName` lives next to its source, which the extension inherits: the CommonCommand and FunctionalOption warnings above apply and name the base configuration. They also apply the other way round, to an own object of an extension cloned into its base configuration or into another extension of that base: the extended configuration has both. Such a clone that keeps the source name (no `newName`) is not refused, since moving an object into the base needs the same name, but the warning says the extension's own source now repeats that name: remove or rename the source afterwards, or pass a `newName`.

## Between projects

Pass `targetProjectName` to write the clone into another configuration or extension project (an external-objects project is refused on either side; the same name as `projectName` is the ordinary clone). Only the destination is written (`writtenProjects`), with the destination's copy semantics: a configuration object cloned into an extension becomes an own object of the extension (nothing is adopted), and an extension's own object cloned into a configuration becomes a plain configuration object. Repeat the same `targetProjectName` with `confirm`; the hash also covers the destination's configuration, its same-kind names and, for an extension, its base configuration's names.

To clone across EDT workspaces, use `import_project_from_file` to import the source as a temporary project into the target workspace.

```json
{"projectName":"MyConfiguration","fqn":"Catalog.Products","newName":"ext_Products","targetProjectName":"MyExtension"}
```

- **Missing references:** every object the clone would reference (types, owners, register records, forms, rights rows and so on) must exist in the destination. Otherwise the preview is refused before any write and `missingReferences` lists them; in an extension adopt them first with `adopt_metadata_object` (a member is listed by its FQN, for example `Catalog.Goods.Attribute.Weight`, as `adopt_metadata_object` expects it), in a configuration create them first. Mind the order: the storage constant and the objects in a FunctionalOption's `content`, the command group, parameter types and picture of a CommonCommand, and the types inside a DCS template must exist in the destination before the option, command or template. EDT itself would paste a dangling reference.
- **Names:** without `newName` the clone keeps the source name, which must then be free. A name the destination already uses for that kind is refused; in an extension, so is a name its base configuration uses for an object the extension has not adopted.
- **Relations and code:** `transfer` is refused; incoming relations stay in the source project and are all `reportedOnly`. Add the clone to the destination's subsystems and roles with `modify_metadata`. Module text is copied unchanged, so code naming objects absent in the destination shows errors there.

## Incoming relations

The default `transfer:[]` changes no external consumers. Subsystem membership and an existing role's authored **object-rights row** can be replicated only by explicitly selecting an eligible owner from preview. The role row includes its values, denies and RLS; role flags/templates stay in that existing role. Member-rights rows are separate relations and are reported only. Effective rights can still come from platform defaults for new objects. The source's original memberships and rights remain.

Other indexed relations (event subscriptions, exchange plans, common commands, metadata and code uses) are reported only. Selecting an unsupported kind is refused with instructions. No consumer is redirected from the source to the clone.

## Text and persistence

BSL, query, DCS and HTML text is preserved. `codeReferences` reports literal source-name occurrences in copied UTF-8 text files with project-relative `file` and 1-based `line`. It includes comments/string literals and is not semantic refactoring. Binary formats and dynamically constructed names may hide additional uses. Check them in EDT.

Unsaved editors that may affect the project and unconfirmed source export block copying. The tool never saves user editors. The hash covers the owned model, binary file hashes, destination collection names and selected owners. It is rechecked inside the write boundary under the workspace scheduling rule.

The clone, its external model roots, Configuration and selected role/subsystem owners are force-exported. A successful apply waits for the export barrier, checks expected file presence and unmodeled resource bytes, and checks root identity/name and Configuration registration before returning `persisted:true`. This does not establish runtime business-logic correctness. Inspect `get_project_errors`, validate forms and inspect the EDT log before using the clone.

## Partial errors and recovery

Native file copying and BM are not one atomic filesystem transaction. A failed copy/export verification reports the created `fqn` when known, with `mutationCommitted` or `mutationOutcomeUnknown`. After a BM rollback the files the copy created are removed (`rolledBack:true`, `removedFiles`); delete exactly the `remainingFiles` (a folder only when empty; they keep `mutationOutcomeUnknown`) and leave `keptFolders`, which hold content the copy did not write. Inspect the model and project files first; never automatically repeat confirm, since a retry may create another copy. Use `resync_to_disk` for a committed model with pending export. To remove a verified clone, preview and confirm `delete_metadata` on its returned FQN. Selected incoming transfers may require reconciliation as well.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
