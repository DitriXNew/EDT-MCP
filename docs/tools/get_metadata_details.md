# get_metadata_details

Inspect metadata objects and members, including managed-form root properties and structure, and a section's command interface. Parameters and examples: get_tool_guide('get_metadata_details').

Skill: `edt-metadata-changes`: load it by name, or resources/read `skill://edt-metadata-changes/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| objectFqns | yes | array | Required. FQNs as Type.Name, e.g. ['Catalog.Products', 'Document.SalesOrder'], or 'Configuration' for the configuration root itself; a form, one of its elements ('CommonForm.Main.Group.Header') or a handler ('...Field.Price.Handler.OnChange') by its own FQN; Russian type tokens also work (e.g. 'Справочник.Products'). |
| full | — | boolean | All reflected properties (true) or only key info (false). Default: false |
| right | — | string | List project roles for one objectFqns entry and right (Read or Чтение), including defaults. Page by role. |
| roleObjectOffset | — | integer | For a ROLE FQN only: 0-based object offset into the rights matrix, for paging past the first 100 authored objects in the default (non-full) view (default: 0; ignored when 'full: true', which renders every object up to 1000). Use it (or 'full: true') to read a role that authors more than 100 objects. |
| assignable | — | boolean | Instead of the details view, return the ASSIGNABLE-property schema (default false): per property its value kind, current value and ALLOWED values (enum literals). This is what modify_metadata can set; FQNs may address managed-form roots ('Catalog.Products.Form.ItemForm' / 'CommonForm.Main') and members (e.g. 'Catalog.Products.Attribute.Weight'), and 'Configuration' the configuration root (only the properties modify_metadata sets on it). For CommonForm.Main the mdclass properties remain first and content-root properties are added in a labeled second section. This mode does NOT cover a predefined item ('...Predefined.<Item>' is not resolvable in this mode - its settable surface is FIXED and depends on the OWNER: description / code everywhere; isFolder on a Catalog / ChartOfCharacteristicTypes; valueType (alias 'type') on a ChartOfCharacteristicTypes; accountType / offBalance / order / accountingFlags / extDimensionTypes on a ChartOfAccounts; base / displaced / leading / actionPeriodIsBase on a ChartOfCalculationTypes; and 'parent' at CREATE time only (Catalog / ChartOfCharacteristicTypes / ChartOfAccounts). modify_metadata names the same set in its own description, and its guide says which owner each belongs to). |
| language | — | string | Synonym language code, e.g. 'en'/'ru' (default: configuration default) |
| controlledMismatches | — | boolean | Compare adopted objects and nested members with the base project (extension only, excludes full and assignable). |
| limit | — | integer | Page of one object's content, max 1000: a form's elements (default: as many as fit), controlledMismatches or XDTO rows (default 100). |
| offset | — | integer | Rows of that content to skip; a cut form names the next offset. |

## Guide
Return the detailed properties of one or more 1C metadata objects. By default you get a compact basic view; with `full: true` every reflected section (attributes, tabular sections, forms, commands, and other reflected properties) is rendered.

## When to use
- After `get_metadata_objects` (or any tool that gave you a Type.Name), to inspect a specific object's structure.
- Batch several objects in one call by passing multiple FQNs in `objectFqns`.
- Prefer the default (basic) view first; reach for `full: true` only when you need the exhaustive reflection.
- Pass `assignable: true` to get the SETTABLE-property schema instead of the details view: per property its value kind, current value, and ALLOWED values (enum literals). Use FQNs for references and JSON arrays of FQNs for MANY_REFERENCE. Form scale takes a finite number. Template type choices cover retyping. For a FIELD_LIST property (`inputByString` / `dataLockFields`) Current is the JSON array of the field addresses the object stores and the Allowed values are the addresses of the fields EDT offers for that list (at most 25 are listed, then `... (N more)`); an adopted object offers none. In this mode an FQN may address a managed-form model root (`Catalog.Products.Form.ItemForm` / `CommonForm.MyForm`) or a member (e.g. `Catalog.Products.Attribute.Weight`), not just a top object. A common form is additive: its ordinary mdclass assignable table remains first, including `usePurposes` and its MANY_ENUM literals, followed by a separately labeled form-content-root table. It does NOT cover a predefined-item FQN (`Catalog.X.Predefined.Item` reports "Object not found" in assignable mode) - a predefined item's whole settable surface is fixed per owner kind (`description` / `code` on every owner, `isFolder` on a Catalog / ChartOfCharacteristicTypes, `valueType` on a ChartOfCharacteristicTypes only, plus the ChartOfAccounts and ChartOfCalculationTypes owner-specific properties, see the modify_metadata guide), so no schema round-trip is needed there.
- A ScheduledJob's `schedule` row (kind SCHEDULE) shows the schedule as compact JSON in the grammar modify_metadata takes (blank when the job has no `Schedule.schedule` file); Allowed values shows the value shape.
- Below the assignable table, `At the model default (not written to the source file): ...` names the single-valued properties whose Current is the model's default value; the Current cell itself stays the value to send back. It cannot tell a property omitted from the file from one whose value EDT dropped while loading the file (an unknown enum literal becomes the default too) - `validate_form_model` reports the dropped values of a form.
- Pass a FORM FQN (`Catalog.Products.Form.ItemForm` or `CommonForm.MyForm`) without `assignable` to render that form's enriched STRUCTURE: its items (the nested visual tree, with each item's visibility, bound `dataPath` and per-kind extras), an attributes table (with the `Main`/`SavedData` flags), an `Attribute columns` table for every collection-typed attribute (ValueTable / ValueTree) that owns columns - omitted entirely when none does - an `Additional columns` table when an attribute has [additional columns](#additional-columns), a commands table and an Event handlers section. With `assignable: true`, a four-part owned-form FQN renders the editable `form:Form` root's own settable properties (`title`, `autoTitle`, `windowOpeningMode`, `group`, settings-save flags, and the rest). A two-part `CommonForm.MyForm` renders both surfaces as described above. A form too large for one answer comes [in pages](#large-forms).
- Pass the FQN of one form ELEMENT, HANDLER, attribute, command, parameter or column - the address create_metadata / modify_metadata / delete_metadata take - to read it alone, see [One form element or handler](#one-form-element-or-handler).
- Pass a TEMPLATE FQN (`CommonTemplate.Name` or `Report.X.Template.Name` / `DataProcessor.X.Template.Name`) whose content is a Data Composition Schema (СКД / a `.dcs` resource) to render the schema's STRUCTURE instead of the owner's basic info: data sources; data sets (name, kind - query/object/union - the FULL query text in a fenced code block for a query data set, and a fields table with data path/source field/title/role); calculated fields and total fields (data path/expression/title or groups); parameters (name, title, value type, value, use); and the DEFAULT settings variant's selection/filter/order (as nested bullet outlines - a filter's AND/OR/NOT groups nest, and a disabled item is flagged `[not used]`). Every section is skipped when empty. Other non-text templates (e.g. a SpreadsheetDocument print form) render their own basic info only at a two-part `CommonTemplate.Name`; an owned template needs `assignable: true` for its properties. TextDocument templates return their text and hash in the section described below. This is a READ-ONLY view; use the dedicated `dcs` tool to inspect or author the complete schema and its settings variants.
- A `Catalog`, `ChartOfCharacteristicTypes`, `ChartOfCalculationTypes` or `ChartOfAccounts` FQN additionally renders its "Predefined items" table (Name / Code / Description / Type / Folder / Parent, with nesting shown via the Parent column; the Type column - the item's VALUE TYPE - is populated only for a ChartOfCharacteristicTypes item, dash otherwise), in BOTH the default and `full: true` views. For a `ChartOfCalculationTypes` / `ChartOfAccounts` item the listing and the single-item view ADDITIONALLY show the owner-specific fields - a `ChartOfAccounts` account's `accountType` / `offBalance` / `order` and its `accountingFlags` + `extDimensionTypes` (each ext-dimension row rendered as its `characteristicType` / `turnover` / `extDimensionAccountingFlags`), and a `ChartOfCalculationTypes` item's `actionPeriodIsBase` and its `base` / `displaced` / `leading` lists - all as JOINED target Names with a dash where a field does not apply (the same dash-when-N/A precedent as the Type column). The Folder column shows `-` for both new kinds; a `ChartOfAccounts` account hierarchy (childItems) is recursed and its nesting shown via the Parent column. Pass a single ITEM's own FQN (`Catalog.X.Predefined.ItemName`) instead of the owner FQN to render just that item's properties (Name / Code / Description / Value type / Folder / Parent, the owner-specific fields above for the two chart kinds, plus a nested-item / child-account count when it has children).
- Pass a section's COMMAND INTERFACE FQN - `Subsystem.<Name>.CommandInterface` (nested:
  `Subsystem.<Parent>.Subsystem.<Child>.CommandInterface`; bilingual, e.g. `Подсистема.<Name>.КомандныйИнтерфейс`)
  or `Configuration.MainSectionCommandInterface` for the main section - to render what that section shows: every
  panel group (`NavigationPanelImportant` / `NavigationPanelOrdinary` / `NavigationPanelSeeAlso`,
  `ActionsPanelCreate` / `ActionsPanelReports` / `ActionsPanelTools`, plus each configuration `CommandGroup.<Name>`
  of those panels) in display order, whether its order is automatic or custom, and a table of its commands in
  effective order with the common visibility, the per-role overrides and what the section customizes (`placement` /
  `visibility`). Main-section rows additionally mark stored `main-section placement`, removable with
  `modify_metadata` commands `mainSection:remove`; this is stored placement, without historical add/regroup
  provenance. Without included subsystems a main section lists project commands automatically; with one it lists
  only stored placements. `mainSection:add` can put an absent resolved command there (only own commands in an
  extension). Remove clears that command's visibility/order overrides too; automatic membership can remain. The
  commands are those of the subsystem's content objects, read from EDT's computed command interface; a note says so
  when EDT is still recomputing it. Change them with modify_metadata's `commands` payload on the same FQN. In a
  configuration extension every section is read, with an `Origin` column (`extension` or `base`) per command; an
  adopted subsystem's section and the main section list only the commands of objects in the extension (the base
  configuration's own are not part of the project), carry a note with the state of the owner's command interface
  (`Extended` / `None`), and only the extension's own commands can be changed there with modify_metadata.
  `Configuration.CommandInterface` (the sections panel), `assignable: true` and `Catalog.X.CommandInterface` (only
  subsystems and the configuration have a section) are refused with the reason.
- Pass a ROLE FQN to render its rights matrix, RLS restrictions and templates. The Object column holds the object's full address - `Catalog.X.Attribute.Y` for an attribute, not `Catalog.X` - the same address `rights[].object` of `modify_metadata` accepts; a subordinate object that address cannot name (a standard attribute, an integration service channel) is shown under the FQN of the top object it belongs to. An entry whose object no longer resolves (deleted outside EDT) is shown by the address it still carries, marked `(unresolved)`, and the matrix states how many there are; an RLS field that no longer resolves is marked the same way. `resync_to_disk` reports and removes them.
- Pass `Configuration` (or the Russian `Конфигурация`, or `Configuration.<its Name>`) with `assignable: true` to list what `modify_metadata` sets on the configuration ROOT - its synonym, comment, version, vendor, copyright, brief and detailed information, the two information addresses and `defaultRoles` (plus `compatibilityMode` with the modes allowed for the project runtime and, unless mobile-only, `dataLockControlMode` in a native configuration, or `keepMappingToExtendedConfigurationObjectsByIDs`, `namePrefix` and `configurationExtensionCompatibilityMode` in an extension project) - with their current values, under the heading `## Assignable properties: Configuration`. Without `assignable` the root is not rendered: its `## Errors` row points to `get_configuration_properties`, which also reads the root's name, behaviour settings and languages. In an extension project `Configuration` is the extension's own root; an external-objects project has none.

## Parameter details
- `projectName` (required) - EDT project name.
- `objectFqns` (required) - array of addresses. The plain view takes `Type.Name` (e.g. `Catalog.Products`, `Document.SalesOrder`), form FQNs (`Catalog.Products.Form.ItemForm`, `CommonForm.MyForm`), form element and handler FQNs, text/DCS template FQNs (`Report.X.Template.Name`, `CommonTemplate.Name`), predefined items (`Catalog.X.Predefined.Item`), nested subsystem chains (`Subsystem.Parent.Subsystem.Child`), and the command-interface addresses above. Structural type/member tokens accept English or Russian, singular or plural (e.g. `Справочник.Products.Реквизит.Weight`, `ПланыСчетов.Main`); programmatic **Names** are never translated or resolved by synonym. `Configuration` addresses the configuration root itself (see "When to use").
- `full` - `true` returns every reflected section, `false` (default) returns only key info. In full mode each section is capped and a `[truncated]` row marks omitted rows. With `full: true`, collections are printed in full; compact mode prints up to five items and uses a count for larger collections.
- `limit` / `offset` - page the content of ONE object, not the list of objects: the elements of a form or of a form group (default: as many as fit), `controlledMismatches` rows and XDTO contents (default 100). Maximum 1000.
- `right` - for example, `{projectName: "MyProject", objectFqns: ["Catalog.Products"], right: "Read"}`. Pass one object or member address and an English or Russian right name. Omit `full`, `assignable`, `controlledMismatches` and `roleObjectOffset`. The table uses English right names.
  Each row shows the role's grant or denial, its source and whether the cell has an RLS condition. An explicit cell takes precedence. Missing cells use EDT's default for the object and role, including adoption rules. Inherited values and unavailable matrices do not establish a grant. This view does not evaluate conditions or combine roles across projects.
  Follow `next page: offset=N` until the last role. Pages count roles in project order (default 100, max 1000) and may end early at the size or time budget. Run separately on the extension and the base.
- `roleObjectOffset` - for a ROLE FQN only: 0-based object offset into the rights matrix. The default (non-`full`) view shows only the first 100 authored objects; page past them by passing the next offset (the matrix notice tells you the exact value), or use `full: true` (which renders every object, capped at 1000). Ignored in `full` mode.
- `language` - language **code** (`en`/`ru`) used for the synonym columns. Defaults to the configuration's default language; the synonym map is keyed by code, not by the language's display name. For a ROLE FQN it ALSO selects the language of the RIGHT names in the rights matrix and of the RLS section's `Right` / `Fields` columns (`Read` / `Чтение`, `Update` / `Изменение`), so a role's matrix is read in Russian right names by passing `ru`.
- `controlledMismatches: true` checks adopted basic-feature types and checked scalar attributes under the supplied extension object or member FQNs, including contained members, without loading the extension into an infobase. Page mismatch and unavailable rows with `limit` and `offset`. `objectFqns:["Configuration"]` reads the extension's ROOT on its own (never its objects): one row per adopted root property whose control state is not `None` - `Controlled` shows `<State>: <extension value>`, `Base` the base configuration's value, `Status` is `MATCH` / `MISMATCH` for `Checked` and `UNCHECKED` for `Extended` / `Notify`. A state of content the extension keeps in a file of its own (`commandInterface`, `mainSectionCommandInterface`, the root's modules, ...) is listed with `(content in a file of its own)` on both sides - the content is not read - and is not settable. While the base configuration cannot be read (still loading), the rows of values are `UNAVAILABLE` with the reason in `Base`, and the rows of content stay as they are: nothing of them comes from the base; the root's `synonym` is the extension's own text, has no state and is never a row. Set the state of a value with `modify_metadata` `{name, state}`.

## Output
- Property tables use model feature names. Check assignable:true before writing. Web service operations show the procedure and return type in both views.
- An event subscription shows `source`, `event` and `handler` by default, with `-` for unset values.
- The basic view shows the first 20 types of each object's own type-valued property, such as `source` or `type`, then marks the omitted count and total.
- If a list is marked `truncated`, read it with `full: true` before writing it back with `modify_metadata`.
- An HTTP service's `Url Templates` section lists each template's `Template` string (the URL pattern, e.g. `/results/{FileId}`) and an `Url Template Methods` table with one row per method: its URL template, method Name, `HTTP Method` literal (`GET`, `POST`, `Any`, ...) and `Handler` procedure name, so each method can be checked against the service module. A template without methods gets a `(no methods)` row. `full: true` adds canonical FQNs.
- Form-structure headings use canonical English structural tokens (`# Form Structure: Catalog.X.Form.Y`), preserving programmatic Names regardless of the input token language; EMF collection names such as `forms` are not echoed.
- Markdown, one section per resolved object, separated by `---`.
- Each object ends with `**Origin:**`: `core` (base configuration), `extension` (the extension's own object), `external object` (an external-objects project) or `core (adopted)` - an extension's adopted copy of a base object. An adopted copy lists only the members the extension adopted or added (its Origin line points to the base project for the rest), and its Attributes / Forms tables mark each member in an `Origin` column (`core (adopted)` or `extension`).
- Full details include read-only `typeId` and `valueTypeId` for produced types of the object and its nested metadata.
- Adopted attribute, dimension and resource type cells show stored qualifiers, the current base type and comparison status in details and assignable views.
- A form FQN renders the enriched form structure instead of an mdclass object section: an Items outline (each item with its visibility, bound `dataPath` and per-kind extras), an Attributes table (with the `Main`/`SavedData` columns), an `Attribute columns` table (Attribute / Name / Synonym / Type) listing the columns of each collection-typed attribute, an `Additional columns` table (Attribute / Table path / Name / Synonym / Type) when there are any, a Commands table and an Event handlers section. An extension's handler shows its call type after the procedure in both tables (`ext_OnOpen (Instead)`); `Instead` runs in place of the base handler.
- A template FQN whose content is a Data Composition Schema renders the schema's structure (see above) instead of an mdclass object section, headed `# Data Composition Schema: <fqn>`.
- A command's group - the `Group` column of a `### Commands` table and, with `full: true`, a common command's `group` property - is printed as `modify_metadata`'s `group` takes it: `CommandGroup.<Name>` for a configuration command group, the bare name (`ActionsPanelTools`) for a platform standard group.
- Type-specific properties are appended for a few kinds whose behaviour the basic view otherwise hid: a **ScheduledJob** gets a Properties table (methodName, use, predefined, restartCountOnFailure / restartIntervalOnFailure, key, and whether a Schedule is set), a **CommonModule** gets its context-availability flags (server / serverCall / clientManagedApplication / clientOrdinaryApplication / externalConnection / global / privileged) and returnValuesReuse, a **Catalog** / **ChartOfCharacteristicTypes** / **ChartOfCalculationTypes** / **ChartOfAccounts** gets its "Predefined items" table (see above), and an **InformationRegister**'s Dimensions additionally show their `Indexing`. These render in both the default and `full: true` views.
- An **ExchangePlan**'s `### Content` table lists each member as `Object | AutoRecord`: the member's address (`Catalog.X`, `CalculationRegister.R.Recalculation.Y`) and its `Allow` / `Deny` flag - what `modify_metadata`'s `content[]` writes - in both views. It shows the first 200 members; a `[truncated]` row then counts the rest by flag. A member that no longer resolves is marked `[unresolved metadata]`, followed by the address its reference still carries.
- A predefined ITEM FQN (`Catalog.X.Predefined.ItemName`) renders that single item's properties instead of an mdclass object section, headed `## Predefined item: <fqn>`.
- Per-object failures (malformed FQN or object not found) do NOT fail the whole call. They are collected into a dedicated `## Errors` table at the end with an `ERROR` status row carrying the FQN and reason, so a client can tell a failed object from data.
- Other member/deeper addresses produce an `ERROR` row instead of the owner's details, in both basic and `full` views.
  An existing member (e.g. `Catalog.X.Attribute.Weight`) points to `assignable: true` for its properties and `Catalog.X`
  for the owner; a missing member says `Object not found`. XDTO member addresses read the member's content,
  not an assignable view.

- One answer holds 100,000 characters. When the objects of a call do not fit together, the small ones stay whole, the `## Errors` table keeps every address and cuts reasons, a large form gives a shorter first page (or an excerpt that starts no pages and names the call to read it alone), and any other large object is cut by sections: each cut section says how much of it is shown, and the closing `[OUTPUT TRUNCATED]` notice names the objects shown in part and those not shown at all, with the call that reads them.

## Large forms

A form that does not fit starts with `**Elements:** 812 (showing 1-430 of 812; next page: offset=430)` and the exact arguments of the next call. The first page has every table section - Attributes, Attribute columns, Additional columns, Commands, Parameters, Event handlers - and as many elements as there is room for; the next pages go on with the elements. A page starts with the enclosing elements of its first one, marked `(continued)`, so the nesting is always visible. A table that is too large for the first page says so and goes on after the last element, in the same chain of offsets. An offset past the end answers with the number of elements.

## One form element or handler

- An element or group (`CommonForm.F.Group.Header`, `Catalog.X.Form.F.Field.Price`): where it stands (`**Inside:**`), the element with everything inside it, its properties that are set, and the event handlers of that subtree. A large group is paged like a form.
- An attribute, command or parameter: its row (an attribute also its columns) and its properties that are set. A column: its properties.
- A handler (`CommonForm.F.Field.Price.Handler.OnChange`, `CommonForm.F.Handler.OnOpen`, `CommonForm.F.Command.Print.Handler.Action`): the procedures bound to that event, one row each, with the call type in an extension form (`ext_OnChange (Before)`). An event without a handler is an `ERROR` row that names the bound events.

Kind and event tokens may be English or Russian. A wrong kind is refused with the element's real one. With `assignable: true` a member shows every settable property instead; a handler has none.

## Form standard command exclusions

For a table FQN such as `Catalog.Products.Form.ItemForm.Table.Rows`, pass `assignable:true`. The `excludedCommands` row has kind `EXCLUDED_COMMANDS`, a JSON array of canonical English names in `Current` (including `[]` when cleared), and this item's allowed standard command names in `Allowed values`. Up to 25 allowed names are shown, then the rest are counted. The same row appears on other addressable form standard-command sources, including fields and the form content root. Set the whole array with `modify_metadata`; English/Russian platform names are accepted and duplicate commands are refused. If the allowed list is empty, wait for the project to be ready and retry before writing exclusions.

## External-objects projects
An external data processor / report is addressed exactly like a configuration object -
`ExternalDataProcessor.<Name>`, its members as `....Attribute.<Name>` with `assignable: true`, its form as
`....Form.<Name>` - but only in ITS OWN project. Asked of the base configuration the same
FQN cannot resolve, and the failure row says which project kind holds that type.

## Examples
- Basic, one object: `{projectName: "MyProject", objectFqns: ["Catalog.Products"]}`.
- Check extension controls: `{projectName: "MyExtension", objectFqns: ["Catalog.Products"], controlledMismatches: true}`.
- Full details, several objects: `{projectName: "MyProject", objectFqns: ["Catalog.Products", "Document.SalesOrder"], full: true}`.
- Russian type token + Russian synonyms: `{projectName: "MyProject", objectFqns: ["Справочник.Products"], language: "ru"}`.
- A report's Data Composition Schema template: `{projectName: "MyProject", objectFqns: ["Report.Sales.Template.ОсновнаяСхемаКомпоновкиДанных"]}`.
- A predefined item: `{projectName: "MyProject", objectFqns: ["Catalog.Products.Predefined.Service"]}`.
- The next page of a large form: `{projectName: "MyProject", objectFqns: ["CommonForm.Settings"], offset: 430}`.
- One event binding: `{projectName: "MyProject", objectFqns: ["CommonForm.Settings.Field.Price.Handler.OnChange"]}`.
- A managed-form root's writable properties: `{projectName: "MyProject", objectFqns: ["Catalog.Products.Form.ItemForm"], assignable: true}`.
- A chart of accounts with its predefined accounts: `{projectName: "MyProject", objectFqns: ["ChartOfAccounts.Main"]}`.
- A single predefined account: `{projectName: "MyProject", objectFqns: ["ChartOfAccounts.Main.Predefined.Cash"]}`.
- What modify_metadata sets on the configuration root: `{projectName: "MyProject", objectFqns: ["Configuration"], assignable: true}`.

## Notes & gotchas
- Structural tokens are bilingual; each Name must match the programmatic Name, not a translated synonym.
- `full: true` over many FQNs can be large; even capped sections add up - request fewer FQNs to keep the response small.
- An unconfigured `language` yields empty synonyms, not an error.
- A malformed FQN (no `.`) is reported as `Invalid FQN` - except `Configuration` and its Russian token, the configuration root; one whose type token is not a metadata type as `Unknown metadata type '<token>'`; a well-formed but unknown one as `Object not found` - all in the `## Errors` table, never as prose in the body.
- The DCS template render requires the object's own template FQN (`Report.X.Template.Name`, `CommonTemplate.Name`); the owning Report's FQN alone (`Report.X`) still shows only the report's basic info (it does not enumerate the schema's content).

## Vendor support
For an object that a configuration on vendor support locks, the output carries one line: `**Vendor support:** not editable, not deletable` (or `editable, not deletable` when only a delete is locked), with `(the configuration itself is locked)` when the whole configuration is. No line means the object may be changed. The writing tools refuse a change EDT's support settings do not allow.

## Owned templates

Read an owner's FQN with `full: true` to see its `### Templates` table (name, localized synonym, declared template type, and FQN). The list contains the templates of that owner only and does not load their contents. For an object-owned spreadsheet, pass its FQN (e.g. `Catalog.Products.Template.Invoice`) to `get_template_screenshot` as `fqn`. Pass the FQN of the template you want to edit to `modify_metadata` as `fqn`. The screenshot tool supports only spreadsheet templates (in configuration and external-objects projects); a template's FQN alone does not imply screenshot support. An owned template that is neither text nor DCS, passed to this view, is refused with its template type; for a SpreadsheetDocument the refusal names `template_content` and `get_template_screenshot`.

## Text templates

A TextDocument template FQN (`CommonTemplate.Name` or `<Type>.<Owner>.Template.Name`) returns a `## Text template` section with the exact text in a fenced block and a `contentHash` from the same helper as `write_module_source`. Pass that hash as `template_content.template.expectedHash`. Long text is bounded using the standard `[OUTPUT TRUNCATED]` notice; the hash always covers the full text, including the part omitted from the response. Request a single template FQN to keep its section within the overall response budget. This read does not write the model or the file.

## XDTO contents

`XDTOPackage.P` reads package contents; `XDTOPackage.P.ObjectType.T`, `.ValueType.T`,
`.Property.P` and `.ObjectType.T.Property.P` read one member without its siblings.
XML Names are exact and case-sensitive; dots are literal, e.g.
`XDTOPackage.P.ObjectType.Catalog.Organizations`. An exact whole type Name wins before
nested `.Property.` lookup; otherwise the longest existing type prefix wins.
Quote individual Names to select explicitly: `ObjectType."A.Property.B"` or
`ObjectType."A".Property."B"` (in JSON, escape those double quotes). Quoted Names cannot
contain quotes themselves. Only the package TYPE token is bilingual; no synonym lookup. `assignable:true` does not
cover XDTO members. These read addresses do not extend the writers' address grammar.

`limit` (default 100, max 1000) and `offset` (default 0) page package members in stored
ObjectType, global Property, ValueType order; imports remain visible. For one ObjectType
they page its properties; for one ValueType, its enumerations. A single Property ignores
paging. `full:true` keeps these bounds. The total and next offset precede the rows.
Package pages summarize each type (Name, flags/base type and property/enumeration count)
without expanding its nested collections. Each summary gives exact JSON `objectFqns`
arguments for a separate member read, with quoted Names to avoid address collisions.
For example, `{"objectFqns":["XDTOPackage.P.ObjectType.\"T\""],"limit":100,"offset":0}`
reads the first property page of T; keep the same `projectName`.
If a response is size-truncated, reduce `limit` and retry the same `offset` before
advancing, or request fewer `objectFqns`. The notice includes a concrete XDTO member
address when available. Very large scalar values or imports can still reach the size cap.

## External data source members

With `full:true`, `ExternalDataSource.E.Table.T` renders its properties and a `Table Fields` table (each field with its type), and `...Cube.C` renders its parent data source and dimension tables. For `...Table.T.Field.F` or `ExternalDataSource.E.Function.Fn`, use `assignable:true`. See the create_metadata guide, "External data source structure", for the editing contract and boundaries.

Forms of these objects are addressed like any owned form: `ExternalDataSource.E.Table.T.Form.F`, `ExternalDataSource.E.Cube.C.Form.F` and `ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F` (Russian tokens too). `get_metadata_details` renders the form structure for them, and with `assignable:true` the form root and its members (`...Form.F.Attribute.A`, `...Form.F.Item.I`, `...Form.F.Command.C`) show their properties. An ambiguous or unknown owner or form is refused with the owner address and nothing is guessed. Not supported yet for such forms: get_form_layout_snapshot, the form screenshot and `dcs`/`template_content` targets on a form attribute refuse them ("not supported ... yet; nothing was changed"); `rename_metadata_object`, `adopt_metadata_object`, `find_references` and `resync_to_disk` do not accept these addresses yet.

## Additional columns
`assignable:true` accepts an additional column's address, `...Form.F.Attribute.Object.Column.<TabularSection>.<Name>`. The form structure lists additional columns in their own `## Additional columns` table (Attribute, Table path, Name, Synonym, Type) with its own row cap; the table is omitted when the form has none. Details: get_tool_guide('create_metadata', section='Additional columns').

For metadata members, `assignable:true` shows `fillValue`, `choiceParameters` and `choiceParameterLinks` Current as the exact ValueSpec/list JSON accepted by modify_metadata (including empty lists). Only properties the member model declares are offered.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
