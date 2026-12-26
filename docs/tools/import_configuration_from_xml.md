# import_configuration_from_xml

Create an EDT project from exported 1C configuration XML files. Use platformVersion for the new project's runtime, derived from the dump by default (xmlVersion is a deprecated alias; conflicting values are refused). projectNature checks the dump kind and refuses mismatches. For extensions, pass baseProjectName; omit it for main configurations; optional for external objects. With a base, omit platformVersion and xmlVersion: the runtime is inherited. Runs in background: an unfinished call returns a jobId - poll get_job_status, do not call again. Parameters and examples: get_tool_guide('import_configuration_from_xml').

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| importPath | yes | string | Source directory of XML files. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| projectName | yes | string | Name of the NEW EDT project to create (must not already exist). |
| location | — | string | Project folder; its last folder is the project name. Default: <projectName> in the workspace folder. As '<root>/<path>' (headless EDT: any path); root names: get_server_status. |
| projectNature | — | string | Check the dump's EDT nature ID, e.g. 'com._1c.g5.v8.dt.core.V8ConfigurationNature'; mismatch is refused; empty = auto-detect. |
| platformVersion | — | string | Runtime version of the NEW project, e.g. '8.3.24'; empty = derive from the XML dump; refused with baseProjectName. |
| baseProjectName | — | string | Open configuration base: required for extensions, refused for main configurations, optional for external objects; the runtime is inherited. |
| xmlVersion | — | string | Deprecated alias of platformVersion; omit it or pass the same value. |
| waitSeconds | — | integer | Seconds this call may wait before returning the job; defaults to 20, accepts 0 to 45. |

## Guide
Wraps the EDT "Import → Configuration from XML Files" action. It creates a brand-new EDT project in the workspace from a directory of XML source files. This is the inverse of `export_configuration_to_xml`.

## When to use

- You have a configuration on disk as an XML dump (e.g. produced by `export_configuration_to_xml`, a Designer dump, or a VCS checkout) and you want it as a live EDT project.
- Use this only to create a NEW project. To refresh or re-import into an existing project, this tool will reject the call (see Gotchas).

In windowed EDT, use `<root>/<path>` with a root name from `get_server_status.allowedRoots`. Headless EDT also accepts plain paths.

## Parameter details

- **importPath** (required): the DIRECTORY containing the XML files, as `<root>/<path>`. It must exist and must be a directory (a missing path or a file is rejected up front with a deterministic error). A path outside the EDT workspace root is allowed but FLAGGED (logged as a warning and noted in the response) — import from an external location is trusted-caller-only (see docs/security.md).
- **projectName** (required): name of the new EDT project to create. Must NOT already exist in the workspace, otherwise the call is rejected.
- **location** (optional): `<root>/<path>` destination in a new or empty directory with no workspace overlap. Its last folder must exactly match `projectName`.
- **platformVersion** (optional without a base): the NEW project's runtime version in `DT-INF/PROJECT.PMF`, e.g. `8.3.24`. This has the same meaning as `create_project.version`; it does not select an installed conversion platform as `import_project_from_file.platformVersion` does. Use three numeric components without a build number. Omit it or pass a blank string to derive the runtime from the dump. EDT selects the highest runtime mapped to the XML format. If the import refuses that runtime, install its support in EDT or pass a supported `platformVersion`. Malformed values are refused; when EDT's runtime registry is available, unsupported versions are refused with the supported list. With a base, omit both version arguments: the runtime is inherited from the base project.
- **baseProjectName** (required for extension dumps, refused for main configurations, optional for external objects): an existing, open configuration project. Use `list_projects` to find it. Extensions and external-objects projects cannot be used as the base. The imported project inherits its runtime version; explicit `platformVersion` or `xmlVersion` is refused. If the base runtime cannot be read yet, the import is refused; retry when `list_projects` shows the base `ready`.
- **projectNature** (optional): an assertion about the dump's EDT nature ID, never an override. Main configurations use `com._1c.g5.v8.dt.core.V8ConfigurationNature`; extensions use `com._1c.g5.v8.dt.core.V8ExtensionNature`; external-object dumps use `com._1c.g5.v8.dt.core.V8ExternalObjectsNature`. `Configuration.xml` with `ObjectBelonging=Adopted` identifies an extension; other readable configuration roots identify main configurations. An absent `Configuration.xml` identifies external objects: EDT imports the `.xml` files that lie directly in `importPath`, one object each, and does not look into subdirectories. A folder with no such file is refused; for the root `export_configuration_to_xml` writes for an external-objects project, pass `<root>/ExternalDataProcessors` or `<root>/ExternalReports`, one folder per import. A mismatch is refused before importing. Omit it or pass a blank string to auto-detect.
- **waitSeconds** (optional): how long this call waits for the background job, an integer from 0 to 45, default 20. `0` answers at once with the job's id. Anything else is refused before an import starts.
- **xmlVersion** (deprecated): synonym of `platformVersion`, not an XML format selector. Existing callers may keep using it; new calls should use `platformVersion`. If both are non-blank they must match after trimming, otherwise the call is refused.

| Dump kind | `baseProjectName` | New project's runtime |
|---|---|---|
| Main configuration | Refused | Explicit supported `platformVersion` / deprecated `xmlVersion`, otherwise derived from the dump |
| Extension | Required; open main configuration | Inherited from the base; omit both version arguments |
| External objects (no `Configuration.xml`) | Optional; validated when given | Inherited when a base is given; otherwise explicit supported version or derived from the dump |

## Examples

Minimal (auto-detect nature and version):

```json
{"importPath": "workspace-parent/dumps/MyConfig", "projectName": "MyConfig", "location": "workspace-parent/projects/MyConfig"}
```

Explicit nature check and platform version:

```json
{"importPath": "workspace-parent/dumps/MyConfig", "projectName": "MyConfig", "projectNature": "com._1c.g5.v8.dt.core.V8ConfigurationNature", "platformVersion": "8.3.24"}
```

Extension linked to an open main configuration project:

```json
{"importPath": "workspace-parent/dumps/MyExtension", "projectName": "MyExtension", "baseProjectName": "MyConfig", "projectNature": "com._1c.g5.v8.dt.core.V8ExtensionNature"}
```

## Background job

The import runs as a background job, because a large configuration takes minutes to import and then up to 300 seconds more to start. The cheap checks (arguments, `importPath`, project name, dump kind, base project) answer synchronously and refuse exactly as before. Then the name is claimed together with the job, and the job checks that the project has not appeared and that the folder still holds a dump before starting the import.

- **Finished within `waitSeconds`:** the call answers with the Markdown result described below, unchanged.
- **Not finished:** the call answers **Pending** with a `jobId`. Poll `get_job_status` with that id until it is `done` or `failed`, and do not call `import_configuration_from_xml` again for the same project meanwhile. A second import of the same name (case variants included) is refused; when the running import is an `import_configuration_from_xml` call, the refusal names its job id (an import started by `import_project_from_file` holds the name without a job id).
- **`done` is not `ready`.** A finished job means the import and the start request completed; its result says `state: ready` or `state: importing`. After `state: importing` the project is imported and EDT is still starting it: poll `list_projects` until it reports `ready`, and do not repeat the import.
- **`cancel_job` works only until the import starts.** Before that the job ends `cancelled` and no project exists. Once the import is entered it cannot be taken back (the CLI API has no cancellation): `cancel_job` answers `alreadyCommitted` and the import and the start continue.
- **Failures keep their markers.** A failed job carries `mutationOutcomeUnknown` (the import was entered and its outcome is not known) or `mutationCommitted` (the project exists), as the inline error answer would; `get_job_status` shows the same marker. A failure before the import starts carries none, and retrying is safe.
- **A job that never finishes.** The import itself is not time-bounded: a hung CLI import leaves the job `running` with the phase "Importing XML files..." until EDT restarts. The job registry's own budget (10 minutes) covers only the queue and the checks before the import is entered.

## Notes

- The Markdown answer includes the new project's `placement` (`workspace` or `external`), state and `dumpKind` (`configuration`, `extension` or `externalObjects`), the kind the dump was found to be. Erasing an external destination requires `deleteExternalContent=true` in `delete_project`. An external XML source still gets an `outsideWorkspace` flag and trust note.
- **The import alone does not give you a usable project, so the tool starts it.** EDT's CLI import API parks a blocked start latch on the new project and never releases it, so nothing in the platform would ever start the project's context: it would sit at `not_available` in `list_projects` forever (and, while that latch is in place, EDT does not auto-start any OTHER project in the workspace either). After the import returns, the tool therefore refreshes the new project from disk, asks EDT to start the project, and waits for it. Releasing the latch is NOT part of that: it would let EDT's watchdog schedule a second, competing start for the same project. The tool releases it only if that post-import step itself fails - the workspace refresh or the start request - or could not be scheduled at all, so EDT's own watchdog is left able to recover.
- **Two possible states, and the front matter says which one you got.** `state: ready` with `projectReady: true` means EDT started the project's context and registered it. `state: importing` with `projectReady: false` and `startWaitSeconds: 300` means the import finished and the files are on disk, but EDT had not finished starting the project within the 300-second wait; the work keeps running inside EDT. Poll `list_projects` until the project reports `ready` before calling model tools on it, and do NOT repeat the import - the project name is already taken.
- **`state: ready` is about the CONTEXT, not about indexing.** It means the project context is started; `list_projects` can still report the project `building` for a short while after that, until EDT has finished computing its derived data. Wait for `ready` there before relying on the model.
- **The `state: importing` body says which step is still running**, because the recovery differs: the workspace refresh of the imported files is still going (the start request has not been issued yet and will be issued when the refresh finishes); or the start request has been handed to EDT after the refresh finished and EDT is still processing it; or the start request returned and EDT is still starting the project. All three keep running in EDT after the call returns.
- **An import whose start fails outright is an error, not a success**, and it carries `mutationCommitted` - the project exists, so retry the import only after removing it with `delete_project`.
- **One import per project name at a time.** A second call is refused when an import is already in progress, including case variants on case-insensitive file systems. Wait for the first import to finish, then check `list_projects`.

## Gotchas

- **Project must be new.** If a workspace project with `projectName` already exists (or one whose name differs from it only by letter case on a case-insensitive file system), the call is rejected early; pick a fresh name.
- **Directory, not a file.** `importPath` must point at the directory of XML files, not at a single `.xml` file.
- **Unreadable and absent configuration roots differ.** An absent `Configuration.xml` is an external-object dump. If the file exists but cannot be parsed, a requested `projectNature` or `baseProjectName` is refused because the kind cannot be checked; pass the root dump directory produced by `export_configuration_to_xml`. Without either option, EDT decides whether it can import the dump. Correct or omit a mismatched `projectNature`.
- **Requires the CLI API plugin.** Needs the EDT plugin `com._1c.g5.v8.dt.cli.api`; if it is not installed the tool returns an error instead of importing.
- **A big configuration takes minutes to start.** The 300-second wait is not a bound on the import (that has already finished when the wait starts) - it is only how long this one call watches EDT start the project before answering `state: importing`.
- **Budget the client-side call timeout.** The import itself is unbounded on the platform side (the CLI API offers no cancellation), and the post-import start wait adds up to 300 seconds on top of it. The call returns after `waitSeconds` (at most 45) with a job id, so one call no longer runs for minutes: budget the client-side timeout for `waitSeconds` plus a few seconds, and poll `get_job_status` for the rest instead of waiting on one request.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
