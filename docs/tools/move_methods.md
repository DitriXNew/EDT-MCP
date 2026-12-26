# move_methods

Move exported BSL methods between common modules and rewrite calls across the configuration. CASCADES. Preview without confirm, review all pages and manual fixes, then repeat with confirm=true and expectedHash=contentHash. Poll get_job_status for a running jobId. Never repeat a running confirm.

Skill: `edt-bsl-code`: load it by name, or resources/read `skill://edt-bsl-code/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| projectName | yes | string | EDT configuration project. |
| fromFqn | yes | string | Source common module, e.g. CommonModule.Old. Use its Name, not a synonym. |
| toFqn | yes | string | Target in the same project, e.g. CommonModule.New. Type tokens may be Russian. |
| methodNames | yes | array | 1 to 100 distinct exported method names, ignoring case. |
| callersOnly | — | boolean | True after manual transfer. Only update calls. Default false. |
| scope | — | string (one of: project, projectAndExtensions) | Default project. projectAndExtensions also edits linked extensions. |
| confirm | — | boolean | Apply the reviewed plan. Default false. |
| expectedHash | — | string | Required on confirm. Copy the complete preview's contentHash. |
| disableIndices | — | string | Confirm only. Leave up to 1000 skippable call indices unchanged, e.g. '0,3'. |
| limit | — | integer | Preview rows per page. Default 50. |
| offset | — | integer | Start at nextOffset from the previous page. Default 0. |
| waitSeconds | — | integer | Seconds to wait for this job. Default 45. Use 0 for immediate polling. |

## Guide
Move exported procedures and functions between two non-global common modules of one EDT project. The tool updates BSL call sites, including unqualified calls left in the source, calls in the target and dependencies of the copied methods. Save editors first and keep a clean version-control checkpoint.

## Preview

Send the project, the two owners and the exported names. Omit `confirm` for the first call.

```json
{
  "projectName": "Sales",
  "fromFqn": "CommonModule.OrderProcessing",
  "toFqn": "CommonModule.OrderDelivery",
  "methodNames": ["SendOrder", "CheckAddress"],
  "scope": "projectAndExtensions",
  "limit": 50
}
```

- `projectName` selects the project containing both declarations. `fromFqn` and `toFqn` take a common-module type token in English or Russian and the programmatic Name, e.g. `ОбщийМодуль.Доставка`. Create the target metadata object first.
- `methodNames` takes 1 to 100 distinct BSL names, ignoring case. The copy keeps the request order and takes the documentation and annotations attached to each declaration.
- `callersOnly` defaults to false. Set it to true if you already copied the methods and deleted their source declarations. The target must have the exports. Only call sites change, including those in the old module. For an absent declaration, only an unshadowed direct receiver or a local call in the old module qualifies, subject to EDT binding checks.
- `scope` defaults to `project`. Use `projectAndExtensions` to include linked extension projects known to EDT. Check `projects` and `skippedProjects`. Open the relevant extensions first. The search covers saved BSL under each project's `src`. Unloaded projects and callers outside this workspace need separate review.
- `waitSeconds` is 0 through 45, default 45. Either phase can return `status=running`. Poll `get_job_status` with that `jobId` until it ends, and use its Result or Error. Do not start a second confirm while the first one runs. Cancellation can stop a job before writing begins.

## Review every page

`total` counts all rows. `totalCalls`, `totalText` and `totalMetadata` count each section across all pages. Repeat the preview with the same arguments, passing `offset=nextOffset` until the answer omits `nextOffset`. The default `limit` is 50, maximum 100. Pages can be shorter to fit the response. Include the first page's `contentHash` as `expectedHash` on later pages to detect a changed plan.

1. `calls` gives a zero-based index, project, module address, one-based line, old and new call names and whether the edit is skippable. Only identifier tokens change. The tool preserves argument text, intervening comments, case of the called method and unrelated source lines.
2. `textOnly` identifies manual checks such as a comment, a string passed to a background job, a shadowed name or a dynamic receiver. These occurrences are never replaced. Runtime names assembled from fragments can escape detection. A module supplied without source text is listed with no line: its calls cannot be read, so check it with its supplier.
3. `metadata` lists matching event subscription handlers and scheduled jobs. Update these properties manually and check the new binding. A successful BSL transfer alone can leave these references broken.
4. Check `complete` and `canConfirm`. Resolve `blockers` before proceeding. The first 50 are shown. Incomplete searches, an unsettled index, ambiguous targets, unsupported conditional declarations, intercepted methods, inaccessible source helpers or variables, target conflicts, dirty editors and vendor locks can all prevent a move. Match the execution contexts, server-call exposure, privilege and return-value reuse of both modules.

## Apply and verify

Repeat the request with `confirm=true` and the preview's `contentHash` as `expectedHash`. Omit `offset`. The token covers the whole plan. To deliberately leave selected callers unchanged, pass `disableIndices` as a comma-separated string such as `"0,3"` (at most 1000 indices). Review these calls manually, since the original methods will disappear. Edits required inside a moved body cannot be excluded.

The server recomputes the plan, checks consent, then verifies every affected file before the first write. A stale token requires a fresh preview. An operation is bounded to 50,000 review locations, 300 planned modules, 16 MiB per module and 64 MiB retained source. Split larger moves into smaller method sets, keeping related dependencies together.

Read `modules` for each changed, unchanged or failed file and its current `contentHash` when available. `disabledIndices` identifies intentionally skipped calls. If a save fails, the tool attempts to restore the original bytes and verifies the result. It leaves concurrent edits alone. Inspect every reported file before retrying if recovery was incomplete or the outcome is unknown. Use your checkpoint to undo an applied move. Finish with `get_project_errors` in every affected project and exercise dynamic callers and metadata handlers.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
