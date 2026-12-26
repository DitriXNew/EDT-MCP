# list_projects

Discover projects available in the EDT workspace. Parameters and examples: get_tool_guide('list_projects').

Skill: `edt-work-through-tools`: load it by name, or resources/read `skill://edt-work-through-tools/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| format | — | string (one of: md, json) | Output format: 'md' (default) renders the human Markdown table; 'json' returns {projects:[{name, state, reason?, open, edtProject, natures, lifecycle}]} in structuredContent for a programmatic consumer. |

## Guide
Every project in the EDT workspace, with the state and metadata you need to pick the right one to work on. This is the usual STARTING POINT - most other tools take a `projectName`, and this is where you discover the valid names.

## When to use
- First thing in a session, to learn which projects exist and their exact names.
- To check whether a project is open, ready, or still building before calling a heavier tool against it.
- To tell configuration projects from extension projects, or to see a project's natures.

## Parameter details
- `format` (optional, default `md`) - the output format. Unrecognized values use `md`. `md` renders the human Markdown table; `json` returns the same rows as a machine payload in `structuredContent`, for a programmatic consumer that would otherwise have to scrape the table (this is what the multi-EDT proxy uses to build its routing).

It always lists the whole workspace - there is no filter.

## What you get
With `format=md` (the default): a Markdown table with one row per project - **Name**, **State** (`ready` / `building` / `not_available` / `unknown`), **Open** (Yes/No), **EDT Project** (Yes if it has the 1C configuration or extension nature), an abbreviated **Natures** list (first few, with `...+N` for the rest), and a trailing **Reason** column (empty when ready). A total count is shown above the table.

With `format=json`: `structuredContent` carries `{"workspace": "...", "projects": [{"name", "state", "reason"?, "open", "edtProject", "natures", "lifecycle"}]}` - the same rows, machine-readable. `workspace` is the workspace id (folder name~short hash), even with no projects. No row names a project folder. `open` is a boolean; `edtProject` is a boolean ONLY when the nature was actually determined and is **omitted** for a closed or uninspected project (mirroring the table's `-`), so a consumer can tell "not an EDT project" from "not inspected".

Through the Multi-EDT proxy, each merged project row carries its backend's `workspace`. If a project name appears in several workspaces, copy the selected row's `workspace` exactly into the next tool call alongside `projectName`. The proxy consumes that selector; direct backend tools do not declare it.

## State
- `ready`: the EDT context is running and its derived data is complete. JSON omits `reason`; the Markdown Reason cell is empty.
- `building`: derived data is still being computed, or EDT is restarting the project (a restart request for it or its base is queued, or a project-restart job that reaches it is running), or EDT holds the project but has not started its context yet. The reason says which. For a build or a restart, poll `list_projects` until it reads `ready`. For a context that is not started with no restart pending, poll only once or twice over a minute: it may be stranded after a failed restart, which EDT does not retry by itself, so if it stays, run `clean_project` on it (the recovery; it is not refused for this) or close and reopen the project.
- `not_available`: the project is missing, closed, not an EDT project, has unreadable natures, or has no EDT context (not started, or a project-restart job is pending). The reason distinguishes these cases and gives the next step.
- `unknown`: the project manager or build state could not be read, or the context is started but EDT has no BM model registered for the project (cause and duration unknown: normal for a few seconds after a start; if it stays, run `clean_project` or close and reopen the project). The reason names which.

Every non-ready JSON row carries a `reason` string with the same explanation as the trailing Markdown Reason cell; for an EDT project it ends with the lifecycle facts.

Every JSON row carries `lifecycle`: `phase` is `started`, `starting` (EDT holds the project, context not started), `restarting`, `notStarted` (EDT nature but EDT does not hold the project), `unknown`, or `notApplicable` (missing, closed or not an EDT project). For an EDT project it also has `dtProjectRegistered`, `contextStarted`, `restartPending` and `bmModelRegistered`, each `true`, `false` or `"unknown"` when it could not be read - `"unknown"` never means `false`. There is no finer startup phase: EDT does not publish one. Metadata write tools refuse at once, with "Nothing ran", while a project reads `restarting` (wait and retry: the restart ends by itself) or `starting` (the same bounded advice as above, not an open-ended retry). A cross-project clone (`clone_metadata_object` with `targetProjectName`, `clone_metadata_set`) checks its destination the same way. A call made in-process on the EDT UI thread cannot read a project's base or the restart jobs there: its write is refused while any restart is underway in the workspace (wait and retry), and its listing reads `restartPending` `true` when the project's own request is queued, `false` only when no restart is underway, otherwise `"unknown"`.

## Notes & gotchas
- `not_available` carries a reason. A context that is not started may still be starting just after import or creation: poll `list_projects` first. If it stays there, close and reopen the project in EDT, or use `delete_project` and import it again; EDT does not restart it by itself. A restarting reason means a project-restart job is pending in the workspace, which may belong to another project; poll `list_projects`. A `building` or `unknown` reason that says EDT is starting the context also means poll; if it stays there after a failed clean, run `clean_project` again or close and reopen the project.
- A project shown as still *building* is not yet safe for model reads/writes - wait for it to settle (or `clean_project`) before driving it.
- Use the **Name** column verbatim as the `projectName` argument elsewhere.
- For configuration-level details of one project (root properties, languages, compatibility mode) use `get_configuration_properties`; for the list of configurations use `list_configurations`.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
