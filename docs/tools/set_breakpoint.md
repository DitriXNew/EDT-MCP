# set_breakpoint

Pause BSL execution at a selected source line during debugging, optionally only while a condition holds or after a number of hits. Parameters and examples: get_tool_guide('set_breakpoint').

Skills: `edt-module-address`, `edt-run-and-debug`: load one by name, or resources/read `skill://<name>/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT project name |
| fqn | yes | string | Object that owns the module, e.g. 'CommonModule.Calc', 'Catalog.Goods', 'Catalog.Goods.Form.ItemForm', 'Configuration'. |
| moduleType | — | string | One of Module, ObjectModule, ManagerModule, RecordSetModule, ValueManagerModule, CommandModule, ManagedApplicationModule, OrdinaryApplicationModule, SessionModule, ExternalConnectionModule; Russian names accepted. Omit when the object has only one module. |
| lineNumber | yes | integer | 1-based line number (required) |
| condition | — | string | BSL boolean expression evaluated at the line; omit or pass an empty string to clear it |
| hitCount | — | integer | Positive hit count; omit or pass 0 to clear it. EDT transmits hit counts only to 1C:Enterprise 8.3.24 or newer |
| hitCondition | — | string (one of: EQUALS, EQUAL_OR_LESS, EQUAL_OR_HIGHER, MULTIPLIER) | Hit-count comparison; requires a positive hitCount and defaults to EQUALS |

## Guide
Creates or updates a line breakpoint on a BSL module so the 1C application suspends there when it runs. Add a BSL condition or a hit-count rule when a plain line breakpoint is too broad.

## When to use
- You want execution to pause at a specific line so you can inspect variables and step through code.
- Setting up a debug session before `launch` (or before attaching to a running infobase).

## Parameter details
- `fqn` (required) + `moduleType` - the module's owner, e.g. `CommonModule.Foo` or `Catalog.Goods`, and its kind (omit it when the owner has one module). A stack frame or `list_breakpoints` entry gives the pair.
- `projectName` (required) - the project the module belongs to.
- `lineNumber` (required) - 1-based line to break on. Lines past the saved module end are refused with `totalLines` before creating or updating any breakpoint.
- `condition` - BSL boolean expression evaluated at the line; omit or pass an empty string to clear it.
- `hitCount` - Positive hit count; omit or pass 0 to clear it. EDT transmits hit counts only to 1C:Enterprise 8.3.24 or newer.
- `hitCondition` - Hit-count comparison; requires a positive hitCount and defaults to EQUALS. Exact values: `EQUALS`, `EQUAL_OR_LESS`, `EQUAL_OR_HIGHER`, `MULTIPLIER`.

## What you get
JSON: `action` (`created` or `updated`), `breakpointId` (the Eclipse marker id - keep it to remove the breakpoint later), the module's canonical `fqn` + `moduleType`, and `lineNumber`. Configured condition/hit-count fields are included when set. If native setter methods are absent, `configurationFallback` says which verified EDT marker attributes were written - including when the set as a whole reports NOT applied, because one member may have written attributes while another took nothing at all.

## Notes & gotchas
- **`degraded: true` means the breakpoint may NOT actually suspend execution** (the EDT BSL breakpoint class wasn't available, so it fell back to a plain marker). Verify it appears in EDT's Breakpoints view.
- A degraded marker-only breakpoint cannot honor a condition or hit count. The result reports `conditionApplied: false` / `hitCountApplied: false` and says plainly that the requested setting was not applied.
- Conditions are sent on every EDT debug model. Hit count and hit condition are sent only when the connected 1C:Enterprise runtime is 8.3.24 or newer. EDT chooses the runtime debug model when the session attaches, so `set_breakpoint` cannot know at creation time whether an older runtime will ignore the hit-count rule.
- Calling the tool again for the same file and line updates the existing breakpoint instead of creating a duplicate; the result returns `action: "updated"`. Omitting `condition` and `hitCount` clears both settings.
- Requires a debug session to be useful: pair with `launch` (or an Attach config), then `wait_for_break`. Inspect with `get_variables` / `evaluate_expression`, move with `step`, continue with `resume`.
- The tool waits up to 45 seconds for the module's project context and its model. If the project is still unavailable, the tool returns an error before changing any breakpoints.
- Remove it with `remove_breakpoint` (by `breakpointId`, or by the same coordinates); list active ones with `list_breakpoints`.

When an upgraded workspace holds legacy DUPLICATE breakpoints at the requested line, the same settings are REQUESTED for all of them and `reconciledBreakpoints` says how many. They do not always end up identical: a marker-only member takes no condition and no hit count, so a line holding one beside a native breakpoint answers `degraded: true` with `conditionApplied`/`hitCountApplied` false for the SET, and the warning says how many of them are native. `breakpointIds` then lists every reconciled marker: removing the singular `breakpointId` takes only ONE of them and leaves the others live, so clean up by passing each id in `breakpointIds` to `remove_breakpoint`. Do not clean up by COORDINATE: that removal takes the first line breakpoint it finds at the position and does not check the debug model, so where another Eclipse model has one on the same file and line it can take that one instead.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
