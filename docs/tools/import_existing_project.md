# import_existing_project

Add an EXISTING EDT project folder (.project, DT-INF/PROJECT.PMF, src) to the workspace in place, like Import > Existing Projects into Workspace; nothing is copied. For projects of a git clone. The name comes from .project; an extension needs its base project imported first. Runs in background: an unfinished call returns a jobId - poll get_job_status, do not import again. Parameters and examples: get_tool_guide('import_existing_project').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| path | yes | string | Project folder that directly contains .project. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| waitSeconds | — | integer | Seconds this call waits before returning the job; default 20, integer 0..45; expiry does not cancel the import |

## Guide
Adds an EXISTING EDT project folder to the workspace where it lies, like File -> Import -> Existing Projects into Workspace. Nothing is copied, moved or deleted, and git is not touched, so the project keeps living in its git clone and edits land in the working tree.

## When to use

- A git clone holds one or several EDT projects (each folder has `.project`, `DT-INF/PROJECT.PMF`, `src/`) and the workspace does not know them yet.
- One folder per call. For a clone with several projects call it once per project folder, **base first**: an extension that declares `Base-Project` is refused until that base is open in the workspace.
- To CREATE a project from XML or a binary file use `import_configuration_from_xml` / `import_project_from_file`; to create an empty one use `create_project`.

In windowed EDT, use `<root>/<path>` with a root name from `get_server_status.allowedRoots`. Headless EDT also accepts plain paths.

## Parameter details

- **path** (required): `<root>/<path>` of the project folder that directly contains `.project` (not its parent, not `src`). The project name is read from `<name>` in `.project`; there is no way to rename on import, because `Base-Project` and `PROJECT.PMF` of dependent projects refer to that name.
- **waitSeconds** (default `20`, integer `0..45`): how long this call waits for the registration and the start before it answers with the background `jobId`. Expiry does not cancel anything.

## Example

```json
{"path": "workspace-parent/trade-repo/Trade"}
```

then, for an extension from the same clone:

```json
{"path": "workspace-parent/trade-repo/Trade.Fixes"}
```

## Checks before anything is created

Each refusal names the cause and what to do; the workspace is untouched when one is returned.

- the path lies inside its Allowed root, exists and is a directory;
- the folder has `.project` (readable, with a `<name>`) and a complete `DT-INF/PROJECT.PMF`;
- `.project` declares a configuration, extension or external-objects nature;
- no workspace project has that name (a case variant counts on a case-insensitive file system). If that project already points at this folder the answer says it is already imported and what state it is in; if it is closed, it is simply opened;
- no workspace project already uses this folder under another name;
- the folder is a valid place for the project: not directly inside the workspace folder under a name other than the project's, not inside the folder of another workspace project, and not containing one;
- a configuration's `Runtime-Version` is one this EDT supports;
- when PROJECT.PMF declares `Base-Project`, that project is open in the workspace and is a configuration;
- no import of the same name is running.

## The answer

Markdown with front matter: `project`, `location`, `kind` (`configuration`, `extension` or `external objects`), `baseProject` (when declared), `state`, `projectReady`, and `outsideWorkspace: true` when the folder lies outside the EDT workspace (the usual case for a git clone; the server logs a warning, see docs/security.md).

- `state: ready` - EDT has started the project. `list_projects` can still report `building` for a short while; poll it before calling model tools.
- `state: importing` - the project is registered and open but EDT had not finished starting it within 300 seconds (`startWaitSeconds`). It keeps starting in the background: poll `list_projects`, do not import again.

## Background job

The registration and the wait for the start run as a background job. When it has not ended within `waitSeconds`, the answer has `status: running`, `jobId`, and `projectRegistered`:

- `projectRegistered: true` - the project IS registered and stays registered; EDT is still starting it. Poll `get_job_status` with the `jobId` for the final answer above, or `list_projects` until it reports `ready`. Do not import it again.
- `projectRegistered: false` - the job had not registered it yet when the answer was made. Poll `get_job_status`; do not import the folder again while the job runs.

`cancel_job` before the registration leaves the workspace unchanged. After it, `cancel_job` stops only the wait: the project stays registered, EDT keeps starting it, and the job's answer says so (`startWaitCancelled: true`). Unregister it with `delete_project` (`deleteContent=false`) if it is not wanted.

## Undo

`delete_project` with `deleteContent=false` unregisters the project and leaves the files. With `deleteContent=true` the folder - your git clone, if that is where the project lives - is erased; its preview names the exact folder, warns whenever it is not the project's default workspace folder and says when it contains `.git`.

## Failures

- A platform failure while creating or opening the project is reported with the cause; check `list_projects` for a half-created project of that name before retrying. The error carries `mutationCommitted` when the project exists and `mutationOutcomeUnknown` otherwise.
- A project over a folder whose sources are broken still imports; read `get_project_errors` after it is `ready`.
- The import waits at most 30 s for the workspace lock. If EDT stays busy the answer has `reason: workspaceBusy`, names what holds the lock in `busyWith`, and nothing was imported; retry once EDT has finished.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
