# get_platform_documentation

Look up a built-in 1C type or global function in the platform documentation. Returns headers and member names by default - pass responseFormat='detailed' for signatures, parameters and return types. Parameters and examples: get_tool_guide('get_platform_documentation').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| typeName | yes | string | Type or symbol name, English or Russian (e.g. 'ValueTable'). |
| category | — | string (one of: type, builtin) | 'type' (platform types) or 'builtin' (global functions). Default: 'type'. |
| memberName | — | string | Filter members by name, partial match (e.g. 'Add'). |
| memberType | — | string (one of: method, property, constructor, event, all) | Filter by member kind. Default: 'all'. |
| projectName | — | string | EDT project name to pin the platform version. Optional. |
| limit | — | integer | Max results. Default: 50, max 200. |
| language | — | string (one of: en, ru) | Output language. Default: 'en'. |
| responseFormat | — | string (one of: concise, detailed) | 'concise' (default) = leaner: headers + member names only; 'detailed' = full member signatures, parameters, types and flags. |

## Guide
Returns 1C:Enterprise *platform* API documentation (the built-in language and type system), not configuration metadata. Use the metadata tools for catalogs, documents and your own objects; use this tool for platform types like ValueTable / Array / Structure and for global built-in functions.

## When to use

- You need the exact signature, parameters or return value of a platform method or property.
- You are unsure which members a platform type exposes.
- You need the VALUES of a system enumeration (e.g. `DateFractions`, `AccessTokenSignAlgorithm`).
- You need the API that EVERY catalog / document / register object shares — the metadata TYPE SETS
  (`CatalogObject`, `CatalogRef`, `DocumentObject`, `EnumRef`, `InformationRegisterRecordSet`, ...).
- You need a global built-in function's description.

## What the output carries

A **metadata TYPE SET** (`CatalogObject` / `СправочникОбъект`, `DocumentRef`, `EnumRef`, the
`*Manager` / `*RecordSet` / `*RecordKey` sets, ...) resolves to the generic platform type behind it —
the members every catalog object, every document reference and so on carries (`Write`, `GetObject`,
`Ref`, `IsNew`, ...). The answer is headed by that generic type and names the set it came from in a
`**Type set:**` line. Ask for the SET, not for a concrete object: `CatalogObject`, not
`CatalogObject.Currencies` — the members are the same, and a concrete object's own attributes come
from `get_metadata_details`. `AnyRef` / `ЛюбаяСсылка` is the one set with nothing to render: it
unions the reference sets and declares no members of its own, and says so.

A **system enumeration** renders a `Values` section listing every value as `<Enum>.<Value>` (with the
Russian equivalent when it differs). Such a type is not constructible, so it has no `Constructors`
section.

`detailed` output is enriched from the platform's own documentation (the syntax helper), which EDT
carries for every platform version: descriptions of types, constructors, methods, properties, events
and global functions, of their parameters, and documented returns. Lists keep one item per line, such
as the allowed keys of a filter structure (`typeName='InternetMail', memberName='GetHeaders'`). A
parameter text over 2000 characters is cut with a note; it is whole when `memberName` is the member's
full name, for constructors with `memberType='constructor'`, and for global functions.
A documented return is rendered next to the modelled type (`**Returns:** ChartValue - <what it means>`);
when the model records no return at all but the documentation describes one, it is
labelled `**Returns (from the platform documentation):**` so a documented sentence is never mistaken
for a modelled type. A method the documentation describes as a procedure has neither, and nothing is
invented for it. What the helper does not describe is left out; a note appears only when the helper
could not be read.

## Parameter details

- **typeName** (required): the type or symbol name. Both the English name and its Russian equivalent are accepted (e.g. the English 'ValueTable' or its Russian name).
- **category**: `type` (platform types, the default) or `builtin` (global built-in functions).
  A global function name is answered under `type` too. With `builtin`, member filters and `limit` are ignored
  and the default platform version is used.
- **memberName**: case-insensitive substring in either the English or Russian name. A miss returns an error with the requested type and member name, plus nearby names from the selected member kind when available. Omit this filter to list all members, including unnamed constructors.
- **memberType**: one of `method`, `property`, `constructor`, `event`, `all`. Default `all`. An out-of-set value is rejected with an error rather than silently matching nothing.
- **projectName**: an EDT project name used to pin which platform version's documentation to read, for types and for global functions alike. The project must exist and be open. Omit to use the version of the first project in the workspace; a name that a later version added is then not found.
- **limit**: maximum number of results. Default 50, clamped to a maximum of 200.
- **language**: `en` (default) or `ru` — the language of the returned documentation text. Unrecognized values use `en`.
- **responseFormat**: `concise` (default) or `detailed`. `concise` keeps the type/function header, the Type Info block and every section and member heading (so you see the full member inventory), but omits the verbose per-member body — parameter lists, overloads, return/property types and access flags. Re-query with `detailed` (optionally narrowed by `memberName`) to get the full signatures.

## Examples

- All members of a type: `typeName='ValueTable'`.
- A specific method: `typeName='Array', memberName='Add'`.
- Only methods: `typeName='ValueTable', memberType='method'`.
- Russian output: `typeName='Structure', language='ru'`.
- What every catalog object can do: `typeName='CatalogObject'` (or `typeName='СправочникОбъект'`).
- One member of a type set: `typeName='DocumentObject', memberName='Write'`.
- A built-in function: `typeName='Message'`.

## Notes

- Parameter direction is omitted because the model marks every parameter as out; use the available method/parameter
  prose in `detailed` output (e.g. `InputString` / `ВвестиСтроку`). If absent, consult the syntax helper.
- Resolution is bilingual on `typeName`: an English or Russian platform name resolves to the same type. The `language` parameter controls only the output text, not which name you may pass in.
- A name that resolves to nothing is answered with an error that states how many names exist, lists a sample, and offers the closest ones (`Did you mean: ...`). Every name it lists does resolve.
- Output is Markdown.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
