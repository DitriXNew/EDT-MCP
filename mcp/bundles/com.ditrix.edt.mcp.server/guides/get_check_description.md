Returns the full human-readable explanation of an EDT validation check - what it flags, why it matters, and how to fix it. Use it to understand a marker that `get_project_errors` reported.

## When to use
- `get_project_errors` showed a check code/id and you want the detailed rationale and fix.
- Deciding whether a warning is worth fixing or can be justified.

## Parameter details
- `checkId` (required) - either the symbolic dash-cased id (e.g. `begin-transaction`, `ql-temp-table-index`) or the short UID code shown by `get_project_errors` (e.g. `SU23`).
- `projectName` - selects the project's current severity and is required for a short UID. Without it, severity uses the EDT default. Bundled descriptions take Type from EDT. If a check cannot be resolved uniquely or settings are unavailable, both rows say `Unavailable`. Operator overrides keep their own content.

## What you get
The Markdown article explains the check and how to fix it. For a bundled article, compare `Type` with `project_checks` `type` and `Severity` with `severity` for a named project or `defaultSeverity` when you omit the project.

## Notes & gotchas
- The descriptions ship with the plugin - nothing to download and nothing to configure. The checks-folder preference (EDT Preferences → MCP Server) is an optional **override**: a folder set there is consulted first, per file, so you can replace or translate one description without hiding the rest.
- If you only have the short UID (e.g. `SU23`), pass `projectName` too so it can be resolved; otherwise pass the symbolic id directly.
- A not-found id returns an actionable error naming the value; check the spelling against the code in `get_project_errors`. Not every EDT check has a description written for it - `get_project_errors` marks the ones that do with `hasDocumentation`.
