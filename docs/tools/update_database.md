# update_database

Apply the current EDT configuration to an infobase. Before applying, call infobase_sessions(action='list'); any non-agent session blocks the update, so clear it with action='terminate' and confirm=true. DESTRUCTIVE: call once WITHOUT confirm to preview, then again with confirm=true to apply. Returns a jobId when not finished within waitSeconds; poll get_job_status. Full parameters and examples: call get_tool_guide('update_database').

Skill: `edt-run-and-debug`: load it by name, or resources/read `skill://edt-run-and-debug/SKILL.md`.

## Parameters
| Parameter | Required | Type | Description |
| --- | --- | --- | --- |
| launchConfigurationName | — | string | Exact runtime-client config name from list_configurations (preferred target). |
| projectName | — | string | EDT project name; required if launchConfigurationName is omitted. An extension project without applications of its own targets its base project's application (the whole infobase is updated); an external-objects project is refused. |
| applicationId | — | string | Application ID from get_applications; required if launchConfigurationName is omitted. |
| fullUpdate | — | boolean | true = full reload, false = incremental (default false). |
| confirm | — | boolean | true = apply the update; default false = preview only (resolves the target and reports what would change WITHOUT mutating the infobase). |
| externalInfobaseChanges | — | string | When the infobase was changed outside EDT: 'override' (default) overwrites it with the project and DISCARDS those changes; 'import' pulls them into the PROJECT sources; 'cancel' aborts with an error. |
| standaloneServerPortConflict | — | string | On a standalone-server port conflict: cancel (default) = fail and name the busy ports; reassign = move the server to free ports (rewrites its configuration). |
| terminateRunningClients | — | boolean | Default true: first terminates 1C clients THIS EDT launched on the infobase; false keeps them, and the update fails if one holds the infobase exclusively. |
| checkInfobaseSessions | — | boolean | Default true: refuse while infobase_sessions finds a non-agent standalone-server session; false skips this check. |
| ignoreBranchBinding | — | boolean | true skips the refusal of a target whose infobase is not bound to the project's current Git branch (default false). |
| waitSeconds | — | integer | Seconds to wait before returning a jobId; defaults to 20, accepts 0 to 45. |

## Guide
Applies the EDT configuration to an application's database (infobase) — the equivalent of "Update database configuration" in Designer. Supports a full reload or an incremental (changes-only) update.

## Think twice — destructive (confirm-preview)

This tool mutates the infobase and is **irreversible**. Run it ONLY on an explicit user request. A full update can drop/recreate database structures; back up or be sure the infobase is disposable.

It is guarded by a two-phase workflow (mirroring delete_metadata):
1. **Preview** (`confirm` omitted / false, the default): resolves the target and returns `action='preview'`, `confirmationRequired=true`, the resolved project/applicationId/applicationName, the `updateType` (FULL/INCREMENTAL) and `stateBefore` - WITHOUT touching the infobase.
2. **Apply** (`confirm=true`): performs the update; the result reports `action='updated'`.

## When to use

After changing metadata/configuration, to push those changes into the running infobase so a launched client sees them. Typically: edit metadata -> `update_database` -> launch/restart the client.

If a project keeps `.bsl` files outside `src/`, results carry `warning` and `strayModuleFiles`: EDT takes such files for modules and its export logs errors. Move them out of the project; the update still runs.

## Targeting

1. **`launchConfigurationName`** (preferred) — exact runtime-client config name from `list_configurations`. The project and the applicationId are read off the configuration, so a configuration that is bound to an application cannot be mismatched. Must be a runtime-client config (not an Attach config).
2. **`projectName` + `applicationId`** — used when `launchConfigurationName` is omitted. Get `applicationId` from `get_applications`. Both are required in this mode.

`projectName` is always taken from the configuration when one is named. `applicationId` is too — unless the configuration has no application binding, and then the section below applies.

### A launch configuration with no application binding

A runtime-client configuration can be created without being bound to an application (its `applicationId` attribute is empty) — the same case the launch tools cover by falling back to the project's default application. Here the fallback is deliberately narrower, because this call WRITES to a database and cannot be undone:

- the project has **exactly one** application → that application is the target, and it is the same one `run_yaxunit_tests` / `launch` would have used for this configuration;
- the project has **several** → the call is REFUSED and lists the candidates. Pick one and re-call with `projectName` + `applicationId`; updating the wrong database is not something this tool will guess at;
- the project has **none of its own** → refused (an extension project is resolved through its base project first, see "Extension and external-objects projects" below).

If you pass `launchConfigurationName` **and** an explicit `applicationId`, the configuration's own binding still wins when it has one; your value is used only when the configuration has none (instead of falling back to the project).

### The `applicationId` from `list_configurations` is not always an application id

`list_configurations` reports `applicationId: "launch:<name>"` (or `"attach:<name>"`) for a configuration whose application binding is absent or unreadable — a launch identifier for debug tracking, minted from the configuration name. It is **not** an application id and `update_database` cannot resolve it ("Application not found"). Use the entry's `name` as `launchConfigurationName` (runtime-client configs only — an Attach config is rejected by type), or take a real id from `get_applications`. If targeting by name then reports that the configuration *could not be read*, one of its attributes is unreadable — do NOT conclude the binding is absent: repair or recreate the configuration in EDT, or target the update with `projectName` + a real `applicationId`.

## Extension and external-objects projects

The project's own applications come first. An extension project normally has none of its own: its applications are then those of its base configuration project, as `get_applications` shows (`inheritedFromProject`), and `update_database` accepts either name - the extension's name resolves to the base project's application and the call acts on the base project. The result's `project` is the name you passed, `inheritedFromProject` names the base project, and the preview/result message says so. An extension that DOES have applications of its own is not redirected: the call stays on the extension project, `applicationId` must be one of ITS applications (an id of the base project is "Application not found"), and no `inheritedFromProject` is returned; its base project must still be open and not building. An external-objects project is never redirected: it is not deployed to the infobase, so the call is refused and names the base project to update explicitly if that is what you mean.

For a call redirected to the base project (`inheritedFromProject` present):

- The target is the application's WHOLE infobase, not only the extension: EDT's `updateInfobase`/`reloadInfobase` run for the base project together with the extension projects that depend on it. A call by the base project's name does exactly the same.
- The per-infobase lock, the project-state check and the branch-binding check are all keyed by the base project, so a call by the base name and one by the extension name exclude each other.
- A refusal says which case it is: the extension is not linked to any base project, its base project is closed or not loaded yet, or the base project has no applications (create one with `create_infobase` on the base project).
- The target is confirmed again after every wait (the job queue, the lock, a server stop). If the extension was relinked, closed, got an application of its own, or its base started building meanwhile, the call is refused with "call again" instead of acting on what it resolved earlier.

## Parameter details

- **launchConfigurationName** (string) — preferred target; see above.
- **projectName** (string) — required if launchConfigurationName is omitted; for an extension or external-objects project see above.
- **applicationId** (string) — from `get_applications`; required if launchConfigurationName is omitted.
- **fullUpdate** (boolean, default false) — true performs a FULL reload, false an INCREMENTAL update (changed objects only). Use full when the structure changed substantially or an incremental update fails.
- **confirm** (boolean, default false) — see the two-phase workflow above.
- `externalInfobaseChanges` — how to answer EDT's blocking "Infobase configuration changes" modal when the infobase was changed OUTSIDE EDT (Designer, `ibcmd`, a CLI pipeline) since the last EDT interaction: `override` (default) keeps the project configuration and overwrites the infobase, `import` pulls the external changes into the PROJECT sources, `cancel` aborts the update with an error. See ## Infobase changed outside EDT.
- **terminateRunningClients** (boolean, default true) — before applying, terminate any 1C client THIS EDT launched on the target infobase to free the exclusive lock and stop it running stale modules. Set false to leave a running client in place (the update then fails if that client holds the infobase exclusively). Only affects the apply phase (confirm=true); the preview reports `willTerminateRunningClients` but terminates nothing.
- **checkInfobaseSessions** (boolean, default true) — after the EDT-launched-client sweep and before entering the update API, list standalone-server sessions and refuse while any non-agent session remains. Set false only when you intentionally accept that risk. The preview reports `willCheckInfobaseSessions`.
- **ignoreBranchBinding** (boolean, default false) — skips the branch-binding check below. Set true only when you intend to update an infobase that the current branch does not bind.

## Branch binding

When the project's current Git branch has infobases bound to it (`list_git_branches` → Application Bindings), the target's infobase must be one of them, or the call is refused, preview included. It matches by infobase UUID, or, for a standalone server serving a bound file infobase, by the same existing database directory (file-system identity). A branch switch removes the other branches' infobase applications from `get_applications`. A standalone-server application (`ServerApplication.*`) stays listed whichever branch is checked out, so without this check it would receive this branch's configuration. If the current branch has no binding, nothing is checked. The check runs again once the lock is held, before any running client is terminated, and right before every update attempt, including the retry after a stale standalone server is stopped, because the branch can be switched while the lock, the session check or that stop is waiting. A switch made while a stale standalone server is settling or being stopped can still let that stop act on the old target; the update itself is still refused. The check does not lock out a checkout: a branch switch made from EDT or the git command line in the short window between the check and the moment EDT starts the update (normally milliseconds, longer only while a directory comparison waits on the file system, and whatever EDT itself does before it reads the project) is not caught. Do not switch branches while an update is running.

## Check standalone-server sessions first

Before applying an update, call:

```text
infobase_sessions(action='list', projectName='MyProject', applicationId='ServerApplication.MyServer')
```

With the default `checkInfobaseSessions=true`, `update_database(confirm=true)` performs the same check after its existing EDT-launched-client sweep. A readable list containing any non-agent session blocks the update and reports the session details. Clear those sessions with:

```text
infobase_sessions(action='terminate', projectName='MyProject', applicationId='ServerApplication.MyServer', all=true, confirm=true)
```

Then retry `update_database`. A session whose raw `app-id` is `Designer` may be EDT's update agent or a human Configurator; the tool cannot distinguish them. It is not treated as a blocker because EDT's agent is present during normal updates, and `all=true` always skips it. If an update fails after seeing Designer sessions, the error names their IDs as likely exclusive-lock holders; terminate one only by its exact full UUID when that risk is intentional.

Reachability matters. `reachable=true` with `sessions=[]` proves the list is empty; `reachable=false` names why it could not be read and is **not** proof that no sessions exist. The update still proceeds on an unreachable pre-flight because EDT may remain able to update through a different path. If that update later fails, its error includes the earlier `unreachableReason`. Set `checkInfobaseSessions=false` only to opt out of this safety pre-flight entirely.

## Exclusive-lock handling (automatic)

A 1C client launched from this EDT that is running against the target infobase holds it in **exclusive** use (so the update fails) and **caches the old module version** (it keeps running stale code even after a successful publish). With the default `terminateRunningClients=true` the tool frees the infobase itself before applying: it terminates that EDT-launched client using the same client-typed sweep the launch tools use — it never touches a debug-server session or a launch owned by another MCP tool — and reports `terminatedClient`.

Pass `terminateRunningClients=false` to keep the client running; then the old manual flow applies — check `list_configurations` for `running: true` and call `terminate_launch` yourself before retrying. Externally launched clients (Designer, ad-hoc 1cv8c.exe) are invisible to both this sweep and `terminate_launch`, and must be closed by hand.

## Database restructure (auto-confirmed)

The caller can apply irreversible changes with `confirm=true` without a human consent prompt. On windowed EDT, a confirmed update auto-accepts the native **Restructure data** dialog for that operation. The explicit headless host uses core synchronization callbacks without opening dialogs: `confirm=true` accepts restructuring, and `externalInfobaseChanges` selects override/import/cancel. Unknown runtime questions fail with their condition and a recovery action. A file infobase with active sessions must return an error; close those sessions before retrying. Confirmed updates run in a server-owned background job, including in headless mode. Structural changes can delete data.

## Examples

- Preferred, incremental: `launchConfigurationName="MyApp / ThinClient"`.
- Full reload via project + appId: `projectName="MyProject"`, `applicationId="<id from get_applications>"`, `fullUpdate=true`.

## Result

JSON with `project`, `applicationId`, `applicationName`, `updateType` (FULL/INCREMENTAL), `stateBefore`, `stateAfter` and a `message`. `terminatedClient: true` is present ONLY when a running client was actually terminated to free the infobase (absent on a preview, on opt-out, or when no client was running). A successful run reports `stateAfter = UPDATED`; any other `stateAfter` is an error with `mutationOutcomeUnknown: true` — the update ran, the infobase is not confirmed as updated — and names the next step; it carries `mutationCommitted: true` instead when a client was terminated or the ports were reassigned. If the application is already BEING_UPDATED the tool returns an error and you should wait.

## Long-running updates and client timeouts

Only `confirm=true` starts a background job; previews remain synchronous. `waitSeconds` defaults to **20**, accepts **0–45**, and limits only this call's wait. Use `0` to return immediately. A load has no operation deadline and can run for a very long time. Keep EDT running.

If finished within the wait, the response is the usual final JSON. Otherwise it contains `jobId`, `status` and a polling hint. Poll `get_job_status(jobId="<id>", waitSeconds=20)` until terminal; its Result contains the same final JSON, including failure notes. A second confirmed update for the same project/application is refused and names the running jobId. `launch` is refused during the update; poll its jobId before launching. An update is refused while a `git` `pull` or `merge` or a branch checkout job rewrites the project or its base project, or `delete_project` or `delete_infobase` runs on it: `blockingJobId` names that job, repeat the update after it ends. The running update refuses them in turn.

The job runs on its own thread: a client timeout, disconnect or interruption of the caller's wait does not cancel the load. `cancel_job` can cancel queued work before it starts. Once started, cancellation is refused: EDT accepts a progress monitor but provides no verified clean-cancel/rollback guarantee for a configuration load, so the job is left to finish.

If the client disconnected before receiving a jobId, treat that as an **unknown outcome**. Retrieve the accepted call's response with `get_mcp_history(tool="update_database", limit=10, includeBodies=true)` and poll the jobId it contains. Match the request body and time window. A missing history entry does not prove that nothing happened: recording may be disabled or the entry evicted. Check the infobase state and EDT/platform logs before retrying if the job cannot be recovered.

`Command execution cancelled (ConfigurationLoadException)` means that the platform server reported cancellation. It does not identify the initiator, prove that a client timeout caused it, or establish invalid XML or rollback. Inspect the infobase state and logs before retrying.

## Known EDT limitation: missing InternalInfo node

On some projects the platform's load pipeline rejects the configuration XML that EDT itself generated for the update, with an error mentioning a missing `InternalInfo` node (Russian EDT message: "Отсутствует внутренняя информация (узел InternalInfo) для объекта Configuration"). This is an **EDT-platform pipeline limitation**, not a bug in this tool or in the MCP call — the EDT GUI's "Update database configuration" fails identically on the same project.

Workaround: update via the platform CLI instead — `export_configuration_to_xml` to export the configuration to files, then run `1cv8 DESIGNER /LoadConfigFromFiles <dir> /UpdateDBCfg` — or try a newer EDT release, which may not have the limitation.

## Gotchas

- With `terminateRunningClients=false`, most failures are the exclusive lock above — terminate the running launch first (the default frees it automatically).
- `launchConfigurationName` must reference a runtime-client config; an Attach config is rejected.
- The project must exist and be open; a closed project returns an error.
- Running this on a **standalone-server** application (`applicationId` starting with `ServerApplication.`) STARTS the standalone server in RUN mode as a side effect — that is EDT-native behaviour of the server-application update (the configurator agent publishes the modules into the running server). A subsequent `launch` will then have to restart that server in DEBUG mode. Prefer letting the launch do the update: `launch` / `run_yaxunit_tests` with `updateBeforeLaunch=true` defer the server-app update to EDT's coordinated launch flow.

## Infobase changed outside EDT

When something other than EDT wrote the infobase configuration since the last EDT interaction —
a `1cv8 DESIGNER /LoadConfigFromFiles`, an `ibcmd infobase config load`, a colleague in the
Configurator — the configuration-to-infobase update stops and asks what to do with those
changes in a modal titled **"Infobase configuration changes"** / **"Изменения конфигурации информационной базы"**
(buttons Import / Override / Cancel). Nobody presses it in an unattended run, so the call would
block on the UI thread until the tool times out.

`externalInfobaseChanges` answers it for you:

| value | what it writes | when to use |
|---|---|---|
| `override` (default) | the INFOBASE — the project configuration wins, the external changes are discarded | the literal meaning of "update the infobase from the project"; the right choice for a CI/agent pipeline that owns the infobase |
| `import` | the PROJECT sources — the infobase changes are pulled in and merged | you want to keep what was loaded into the infobase; note this rewrites your working tree |
| `cancel` | nothing | you want the call to fail loudly and resolve the divergence yourself |

The modal's own default button is **Import**, which would rewrite the project sources — so this
plugin never presses it blind: if the labelled button for the selected policy cannot be found (an
unshipped locale, a reworded button) the dialog is cancelled and the update reports the failure
instead of writing anything.

## Standalone server: busy ports

Updating a standalone-server application (`applicationId` starting with `ServerApplication.`)
STARTS the server first. If one of its configured ports (HTTP gate / debug server / SSH gate) is
already bound, EDT raises a modal titled **"Standalone server port conflict"** /
**"Конфликт портов автономного сервера"** offering *Find free port* or *Cancel*. Nobody presses it
in an unattended run, so the call would block until the client times out.

`standaloneServerPortConflict` answers it for you:

| value | what happens | when to use |
|---|---|---|
| `cancel` (default) | the server does not start; the call fails and names the busy ports | you want to know about the conflict and fix it yourself — nothing on the stand is changed |
| `reassign` | EDT picks free ports, **rewrites the server configuration** and the operation proceeds | you accept that the server changes address (its clients must follow) |

The dialog's DEFAULT button is *Find free port*, so this plugin never presses it blind: with
`cancel` it presses the labelled *Cancel*, and with `reassign` it presses *Find free port* by its
label — a build or locale whose button labels are unknown falls back to cancelling rather than
rewriting the configuration. A `reassign` that was actually applied is reported back:
`standaloneServerPortsReassigned: true` plus a NOTE in the message.

The usual holder of a busy port is an `ibsrv` process left over from an earlier EDT session — it
survives EDT being killed. Stopping it (or stopping the server in EDT's *Servers* view) is
usually preferable to re-addressing the server.

The same parameter exists on `launch` and `run_yaxunit_tests`, which start the server too.
Where the refusal shows up differs: `launch` is fire-and-forget, so it reports through
`debug_status` under `recentLaunchFailures`; `run_yaxunit_tests` reports through its own named job -
in the initial response, or from `get_job_status(jobId)`.

## Standalone server: "can only start server that is stopped" (handled for you)

EDT starts a standalone server only from the STOPPED state, and its own "already running, nothing
to do" shortcut applies only when the server is STARTED **and** still holds a live launch. Two
situations therefore reach the platform's refusal *"Can only start server that is stopped but
current server state is 2"*:

- **the stuck server** - EDT returns a server to STOPPED only once it has confirmed the `ibsrv`
  process is gone, and it waits only a few seconds for that. When the process takes longer, or the
  wait is interrupted, the server stays marked STARTED with a launch that is already dead, and
  nothing clears it: from then on EVERY launch or update of that application fails the same way;
- **the race** - a second operation asks to start the server while a first start is still
  STARTING; by the time the platform runs the start, the state is already STARTED.

Both are handled before the operation runs: the server state is read first, and

- STARTED with a live launch -> nothing is done (EDT will no-op, exactly as its own check does);
- STARTED with no live launch -> the server is stopped through EDT's own application lifecycle,
  then the operation proceeds;
- STARTING/STOPPING -> the operation waits (bounded, 30s) for the state to settle instead of
  failing; a server somebody else is starting is never stopped underneath them.

A refusal that still arrives (the state can go stale between the check and the start) is repaired
the same way and the operation is retried ONCE. If the retry fails too, the error says so and names
the likely reason: an `ibsrv` left over from the previous run still holding the ports. Whenever
this operation successfully stopped the server and then failed, it attempts one restore and appends
the outcome to the error. It never restores a server this operation did not stop.

EDT's own background jobs - notably its external-object dump - can still lose this race on their
own, which is logged in the workbench log without failing the MCP call.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
