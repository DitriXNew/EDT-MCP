List the BSL modules of an EDT project as a Markdown table. Each row is a module address: `fqn` (the object that owns the module) and `moduleType` (`Module`, `ObjectModule`, `ManagerModule`, `RecordSetModule`, `CommandModule`, ...). Feed a row straight into `read_module_source`, `read_method_source`, `write_module_source` or `get_module_structure`.

## When to use
- Enumerate every module in a project (default `metadataType: all`).
- Narrow to one metadata kind (e.g. only `commonModules` or `documents`).
- List one object's modules, with its forms and commands, via `fqn`.
- Filter rows with `nameFilter` (e.g. only one form, or only manager modules).

## Parameter details
- `projectName` (required) - EDT project name.
- `metadataType` - type filter, default `all`. Accepted values: `all`, `catalogs`, `documents`, `commonModules`, `informationRegisters`, `accumulationRegisters`, `enums`, `reports`, `dataProcessors`, `exchangePlans`, `businessProcesses`, `tasks`, `commonCommands`, `commonForms`, `webServices`, `httpServices`, `constants`, `chartsOfCharacteristicTypes`, `chartsOfAccounts`, `chartsOfCalculationTypes`, `accountingRegisters`, `calculationRegisters`, `documentJournals`, `sequences`, `filterCriteria`, `settingsStorages`, `externalDataSources`, `integrationServices`, `bots`, `webSocketClients`. An unknown value is refused with the supported list.
- `fqn` - one object to list, e.g. `Catalog.Products` or `Справочник.Products`. The type token is bilingual; the object resolves by its programmatic **Name**, never by synonym. Combined with a `metadataType` of another kind, the call is refused.
- `nameFilter` - case-insensitive substring of a row's `fqn moduleType` text (e.g. `.Form.` keeps form modules, `ManagerModule` keeps manager modules).
- `limit` - max rows, default 200, clamped to 1000. The Total line gives the next offset when more rows remain.
- `offset` - skip this many matching rows (default 0). Repeat with the same filters and the offset shown.

## Output
`fqn | moduleType` rows. A form module is addressed by its form: `Catalog.Products.Form.ItemForm | Module`; a common form by itself: `CommonForm.Login | Module`. A `.bsl` file with no module address (for example a form's `BaseForm` module) is listed as `<project-relative file> | outsideMetadata`; the read and write tools cannot address it.

## Examples
- First page across all modules: `{projectName: "MyProject"}`.
- Only common modules: `{projectName: "MyProject", metadataType: "commonModules"}`.
- All modules of one document: `{projectName: "MyProject", fqn: "Document.Order"}`.
- Only form modules across the project: `{projectName: "MyProject", nameFilter: ".Form."}`.

## Notes & gotchas
- An unknown `fqn` is refused naming the project; `get_metadata_objects` lists the objects.
- `modulePath` and `objectName` are retired: a call that passes one is refused.
- Output is Markdown with escaped table cells.
