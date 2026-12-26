# get_metadata_objects

Discover metadata objects available in a 1C configuration. Parameters and examples: get_tool_guide('get_metadata_objects').

Skill: `edt-work-through-tools`: load it by name, or resources/read `skill://edt-work-through-tools/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| metadataType | — | string | Type filter (case-insensitive), default 'all'. Accepts 'all' or any standard metadata type name (the FQN token), English or Russian, singular or plural ('ScheduledJob', 'httpServices', 'ОбщаяФорма', 'ОбщиеФормы'). Single value only - not an array. In an EXTERNAL-OBJECTS project the vocabulary is all / externalDataProcessors / externalReports instead - that project holds its own roots, not a configuration. |
| nameFilter | — | string | Case-insensitive substring matched against Name only (not Synonym) |
| textFilter | — | string | Case-insensitive Name or localized Synonym. Combine with nameFilter only in searchMembers mode. |
| nameMatch | — | string (one of: contains, prefix) | Match nameFilter as a substring (default) or prefix |
| origin | — | string (one of: all, own, adopted) | Filter by owner origin (default all) |
| searchMembers | — | boolean | Search names, comments, synonyms and form titles by textFilter. Optional nameFilter narrows owners. All languages unless specified. |
| includeFormItems | — | boolean | With searchMembers, open form models for titles and items (default true). Set false for faster metadata-only searches. |
| limit | — | integer | Max rows (default from preferences: 100, max 1000) |
| offset | — | integer | Skip this many matching objects - the next page; default 0 |
| language | — | string | Synonym language code, e.g. 'en'/'ru' (default: configuration default) |

## Guide
List the metadata objects of a 1C configuration as a flat Markdown table. Each row carries the object Name, its Synonym in the chosen language, Comment, the metadata Type, and two flags - ObjectModule and ManagerModule - that show whether the corresponding module has a source file in this project (Yes/-).

## When to use
- Discover what objects exist in a configuration before drilling into one.
- Find an object by a partial programmatic Name (`nameFilter`), by Name or localized Synonym (`textFilter`), or narrow to a single kind (`metadataType`).
- To inspect one object's attributes/forms/etc., follow up with `get_metadata_details` using the Name and Type from this table.

## Parameter details
- `projectName` (required) - EDT project name.
- `metadataType` - which kind to list; default `all`. Matching is case-insensitive, and it is a single string, not an array. Accepts `all` or any standard metadata type name - the FQN token. **English and Russian both resolve in singular or plural** (`ScheduledJob`, `HTTPServices`, `ОбщаяФорма`, `ОбщиеФормы`; the Russian plural is the platform's `Метаданные` collection name), so the legacy tokens `documents`, `commonModules`, `xdtoPackages` keep working unchanged. An unrecognized value returns an error naming the bad value and listing every available configuration type. There is no `types` array parameter.
- `nameFilter` - case-insensitive substring matched against the object **Name only**, never the Synonym. Omit to list everything of the chosen type.
- `textFilter` - case-insensitive substring matched against the object **Name or Synonym**. The effective language is resolved exactly like the Synonym column: from `language` when supplied, otherwise from the configuration language settings. In a listing, omit `nameFilter` when using `textFilter`.
- `nameMatch` - `contains` (default) or `prefix`. For names starting with Pricing, pass `nameFilter: "Pricing", nameMatch: "prefix"`.
- `origin` - `all` (default), `own` or `adopted`. Extensions show filtered totals across all pages, e.g. `**Total:** 8 objects (adopted 4, own 4)`. Base and external projects have only own objects.
- `searchMembers: true` requires `textFilter`. Search programmatic names, comments, synonyms and addressable managed form item names and titles. For example, `{textFilter: "Discount", searchMembers: true}` lists each matching FQN once with the first matching field, including tabular section columns, dimensions and resources. Search all translations unless `language` specifies a code. The search follows nested subsystems and external data source tables, cubes and dimension tables, including their fields and forms. A subsystem's content list does not expand the search. Type, origin and `nameFilter` select the top-level owner before opening its forms. For example, `{metadataType: "Catalog", nameFilter: "Sales", nameMatch: "prefix", searchMembers: true, textFilter: "Price"}` searches only catalogs starting with Sales. Offsets count hits. Unavailable forms or unresolved or cyclic metadata references make the search incomplete.
- `includeFormItems` - only with `searchMembers: true`. Defaults to true to find form captions and items. Set it to false to skip opening form models. Form metadata names, synonyms and comments remain searchable.
- `limit` - max rows returned, default from preferences (100), clamped to 1000. On a complete scan **Total** reports the full count; when more objects match than the page shows, the Total line names the window and the next page: `(showing 1-100 of 2010; next page: offset=100)`.
- Member searches stop after one more hit than requested. Scans also stop on cancellation or after a 10-second budget, checked between reads. An **Incomplete** page reports the reason, coverage and matches found so far. The total is unknown. A zero count on that page does not establish absence. Follow the next offset for confirmed hits. If the budget runs out, narrow with `metadataType` or `nameFilter` and restart at offset 0. Each page scans again.
- `offset` - how many matching objects or member hits to skip before the first row, default 0. Pass the `offset` the page names to get the next page - this is how to list every object of a large kind (an ERP configuration holds 2,000+ roles) without guessing names for a filter. In a base configuration, a page without a filter reads only the objects it shows, so any page of a large kind is cheap; extension counts and text or name filters read every object of the kind to match it. An external-objects project is read whole by EDT before paging (its few roots come back from one platform call), so there `offset` shortens the answer, not the read.
- `language` - language code for the Synonym column (e.g. `en`, `ru`). Defaults to the configuration's default language.

## Columns
- `Name` - the programmatic object name (use this with other tools).
- `Synonym` - localized caption for the chosen `language`.
- `Comment` - the object's comment, if any.
- `Type` - e.g. `Document`, `Catalog`, `InformationRegister`, `CommonModule`, `Enum`.
- `ObjectModule` - `Yes` if the object has a body module file - an object, record-set, value-manager or command module, or the plain module of a common module / HTTP / web service - else `-`.
- `ManagerModule` - `Yes` if the object has a manager module file, else `-`.

## External-objects projects
A project with the external-objects nature holds no configuration: its roots are its own
external data processors and reports. This tool answers about THAT project, with its own
two-entry vocabulary - `all`, `externalDataProcessors`, `externalReports`, or the type name
itself (`ExternalDataProcessor` / `ExternalReport`, English or Russian). A configuration
category asked of such a project is refused, naming what the project does hold, rather than
answered from the base configuration it is linked to.

## Examples
- Everything: `{projectName: "MyProject"}`.
- Only documents: `{projectName: "MyProject", metadataType: "documents"}`.
- Only scheduled jobs, via the type-name token: `{projectName: "MyProject", metadataType: "ScheduledJob"}` (equivalent to `metadataType: "scheduledJobs"`).
- Only XDTO packages: `{projectName: "MyProject", metadataType: "xdtoPackages"}` (or the type name `XDTOPackage` / `ПакетXDTO`). This is how you get the `XDTOPackage.<Name>` FQN the XDTO tools need - `create_metadata` / `modify_metadata` / `delete_metadata` on a package member, and `validate_xdto_package`.
- The next page of roles: `{projectName: "MyProject", metadataType: "Role", offset: 100}`.
- Filter by name: `{projectName: "MyProject", nameFilter: "Order"}`.
- Filter by name or localized synonym: `{projectName: "MyProject", textFilter: "Sales order", language: "en"}`.
- Russian synonyms: `{projectName: "MyProject", language: "ru"}`.

## Notes & gotchas
- `nameFilter` matches the programmatic Name, never the localized synonym; searching by a translated caption will not match.
- Without `searchMembers`, `textFilter` checks the Synonym in the effective language - the SAME value the Synonym column shows, resolved by the same helper. When an object has no synonym in that language the column and the filter both fall back to its first non-empty synonym, so such an object can still match text from another language; an object with a synonym in the effective language is never matched against its other languages. An object matching both Name and Synonym is returned once.
- Only member searches accept `nameFilter` together with `textFilter`.
- `Subsystem` lists top-level roots only. Nested subsystems are not directly addressable as `Subsystem.<Name>`; use `list_subsystems` for the complete tree and its paths.
- The Synonym is keyed by language **code** (`en`/`ru`), not the language's display name; an unconfigured language yields an empty synonym, not an error.
- Output is Markdown; table cells are escaped so a `|` in a comment or synonym does not break the table.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
