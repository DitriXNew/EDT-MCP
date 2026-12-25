# list_modules — how to test

**Purpose.** List the BSL modules of an EDT project, one row per module as its address: `fqn` (the owner object) + `moduleType`. Read-only; can be scoped by `metadataType`, an object `fqn` (the object and its forms and commands) and `nameFilter`.

**Preconditions.** The project must be open in the workspace (use `TestConfiguration`). No open editor or cursor is required. It does NOT mutate anything.

**Call.**
```
list_modules(projectName="TestConfiguration")
list_modules(projectName="TestConfiguration", metadataType="commonModules")
list_modules(projectName="TestConfiguration", fqn="Catalog.Catalog")
```
Other args (all optional): `nameFilter` (case-insensitive substring of `<fqn> <moduleType>`), `limit` (default 200, clamped to 1..1000).

**Result.** Markdown (`## BSL Modules: <project>`, an optional `**Filter:**` line, `**Total:** N modules`, then a table):
```
| fqn | moduleType |
| --- | --- |
| CommonModule.Error | Module |
| CommonModule.OK | Module |
| Configuration | ManagedApplicationModule |
```
A form module is `Catalog.Catalog.Form.ItemForm` + `Module`; a common form's module is `CommonForm.X` + `Module`; a command module `...Command.C` + `CommandModule`. Every row pastes into `read_module_source` / `read_method_source` / `get_module_structure` / `write_module_source` as `fqn` + `moduleType`. A `.bsl` file outside the metadata tree (e.g. an adopted form's `BaseForm/Module.bsl`) is printed as its project-relative file name with `outsideMetadata`; no tool takes it as input.

**Gotchas.**
- **`objectName` is retired**: pass the object as `fqn`. An unknown owner is refused (Names are programmatic, never synonyms; the TYPE token is bilingual, e.g. `Справочник.Catalog`).
- **`metadataType` is the English plural token** (`catalogs`, `commonModules`, …), not bilingual; an unknown value returns a structured error listing the supported set: `all`, `catalogs`, `documents`, `commonModules`, `informationRegisters`, `accumulationRegisters`, `enums`, `reports`, `dataProcessors`, `exchangePlans`, `businessProcesses`, `tasks`, `commonCommands`, `commonForms`, `webServices`, `httpServices`, `constants`, `chartsOfCharacteristicTypes`, `chartsOfAccounts`, `chartsOfCalculationTypes`, `accountingRegisters`, `calculationRegisters`, `documentJournals`, `sequences`, `filterCriteria`, `settingsStorages`, `externalDataSources`, `commonTemplates`, `integrationServices`, `bots`, `webSocketClients`.
- **Structured error contract.** Failures are JSON `{"success":false,"error":"…"}` with `isError:true`; success is Markdown with no `success` field — assert on the heading/table.
- **`limit` is clamped to 1..1000** (default 200). Truncation shows `(showing M)` after the total; there is no offset, so narrow with `nameFilter`/`fqn`/`metadataType`.
- **Empty result is success:** the heading plus `No modules found.`
- **Answers carry no module path** — only the pair (or the `outsideMetadata` file name).
