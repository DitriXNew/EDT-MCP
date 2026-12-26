# get_outgoing_structures

Discover the fields passed to outgoing or qualified BSL method calls. BEST-EFFORT and incomplete by design: only top-level LITERAL keys of the first argument, found by a flow-insensitive scan - computed keys, constructor-supplied keys and deeper helper chains are missed, so absence is not proof. Parameters and examples: get_tool_guide('get_outgoing_structures').

Skill: `edt-module-address`: load it by name, or resources/read `skill://edt-module-address/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name (required) |
| fqn | yes | string | Object that owns the module, e.g. 'CommonModule.Calc', 'Catalog.Goods', 'Catalog.Goods.Form.ItemForm', 'Configuration'. |
| moduleType | — | string | One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. Omit when the object has only one module. |
| method | — | string | Optional method name (case-insensitive) to scope to one method; omit to scan the whole module |
| qualifier | — | string | Optional call-qualifier filter: keep only calls whose <var> in <var>.Method(...) matches this by prefix or equality (case-insensitive) |
| offset | — | integer | Matching records to skip (default 0) |
| limit | — | integer | Max records. Default: 100, max: 500 |

## Guide
Best-effort read tool that, for each OUTGOING qualified call in a module (or one method), reports the top-level LITERAL keys of the `Структура` (`Structure`) passed as that call's argument. It is the key-level companion to the aggregated outgoing-call view: where a call-hierarchy answers "what does this module call", `get_outgoing_structures` answers "what keys did it put into the structure it handed to that call".

## When to use
- Reviewing an integration/API boundary: see which structure keys a module actually forwards to another module's method (`Модуль.Метод(Параметры)`), without reading every line by hand.
- Auditing a caller before you change the callee's expected structure contract.
- Prefer it over a plain text search: it reads the resolved BSL AST (the `.Вставить`/`.Insert` calls on the argument variable), not fragile string matching.

This is a HEURISTIC, best-effort tool. It is flow-insensitive and reports LITERAL keys only. It never claims completeness — see "Honest limits" below. When a key source is anything it cannot read reliably, it marks that record `partial: true` and keeps going rather than guessing.

## Parameters
- `projectName` (required) - EDT project name.
- `fqn` (required) + `moduleType` - the BSL module to scan: its owner, e.g. `CommonModule.MyModule` or `Document.SalesOrder`, and its kind (e.g. `ObjectModule`; omit it when the owner has one module).
- `method` (optional) - restrict the scan to a single procedure/function (resolved case-insensitively by programmatic Name via the same finder as `get_method_call_hierarchy`). Omit it to scan the whole module. An unknown method name returns a not-found response listing the module's methods.
- `qualifier` (optional) - keep only calls whose qualifier (the variable/module name before the dot, e.g. `Модуль` in `Модуль.Метод(...)`) matches this value (prefix or exact). Use it to narrow to one target module.
- `limit` (optional) - max structure records returned; default 100, max 500 (clamped). `truncated` is true only if another matching record exists.
- `offset` (optional) skips matching records, starting at zero. When truncated, repeat with `offset` set to `nextOffset` and the same filters. `stoppedIn` names the method containing the first omitted call and `unscannedMethods` counts later methods. Restart paging after edits, or narrow by `method` or `qualifier`.

## How keys are collected
For each outgoing qualified call `<var>.Метод(Аргумент)` the tool identifies the argument variable, then, in the SAME method, gathers every `<Аргумент>.Вставить("ключ", …)` / `<Аргумент>.Insert("key", …)` whose first argument is a clean single-part string literal - those become the reported keys. It additionally expands a same-module seed/template helper ONE level: if the argument was produced by `<Аргумент> = Хелпер(...)` where `Хелпер` is a function IN THIS module that returns a `Структура`, the keys inserted inside that helper are added and the record is flagged `viaHelper: true`.

## Output
`ResponseType.JSON` success envelope (the payload is in `structuredContent`):
```
{
  "success": true,
  "structures": [
    {
      "qualifier": "Модуль",      // omitted when the receiver is an expression
      "calledMethod": "Передать",  // the call is Модуль.Передать(Параметры)
      "method": "СформироватьЗаказ", // the method of the scanned module that makes the call
      "line": 42,                  // the call-site line
      "arg": "Параметры",         // the argument variable name (optional)
      "keys": ["Дата", "Сумма"],
      "viaHelper": true,           // only when a one-level helper contributed keys
      "partial": true              // only when some key source was unreliable
    }
  ],
  "structureCount": 1,
  "truncated": true,
  "nextOffset": 1,
  "stoppedIn": "СформироватьЗаказ",
  "unscannedMethods": 0,
  "hint": "Repeat with offset=nextOffset or narrow by method or qualifier."
}
```
Here the same method has another matching call. Request `offset: 1` even though `unscannedMethods` is zero. The last page has `truncated: false` and omits the continuation fields.
`keys` is empty when no key was found: any call whose first argument is a plain variable gets a record, so the argument may be no structure at all.

## Honest limits (read before trusting the output)
This tool trades completeness for cheapness and safety. It deliberately does NOT do data-flow analysis. Concretely:
- **Literal keys only.** A key computed at runtime (`П.Вставить(ИмяКлюча, …)` with a variable/expression name) is skipped and the record is marked `partial: true`.
- **Flow-insensitive.** Every `.Вставить`/`.Insert` on the argument variable ANYWHERE in the method is collected, regardless of branches, loops, or ordering; a key added only on one code path is still reported.
- **One-level helper only.** A same-module seed helper (`<var> = Хелпер(...)` returning a `Структура`) is expanded exactly ONE level. A helper that itself calls another helper is NOT followed; an EXTERNAL (other-module) or unknown helper is not read and the record is marked `partial: true`.
- **`Новый Структура("a,b")` is not parsed.** Keys passed in the `Структура`/`Structure` constructor's property-name string are treated as unreliable and skipped, and the record is marked `partial: true` (only per-key `.Вставить`/`.Insert` literals are reported).
- **Multi-part / multi-line string literals** (concatenated or spanning lines) are treated as unreliable: that key is skipped and the record is marked `partial: true`.
- A record with `partial: true` means "the reported `keys` are a LOWER BOUND — there is at least one key source here I could not read reliably". Absence of `partial` does NOT prove the structure has no other keys added elsewhere by means this tool does not model.

## Notes & gotchas
- Read-only: it never mutates the project or the model, and never blocks on a modal (unattended-safe).
- The only Cyrillic the tool matches is the BSL keyword itself - `Вставить` / `Insert` are compared case-insensitively (both dialects), which is legitimate 1C data, not English prose.
- Requires a loadable BSL AST (EMF); a module that fails to parse returns an error pointing at the EDT Error Log.

## Attribution (clean-room)
The idea for this key-extraction view is inspired by the `edt_outgoing_structures` tool of the `keyfire/edt-bridge` project (Apache License 2.0). This implementation was written clean-room against the public EDT BSL AST model - no source was copied. Credit to keyfire/edt-bridge for the concept.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
