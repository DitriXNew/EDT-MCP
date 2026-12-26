Creates a new file infobase (1C:Enterprise database) or registers an existing file/cluster infobase, and binds it to a configuration project so it appears in `get_applications` as an application of type `com.e1c.g5.dt.applications.type.infobase`. This mirrors the two choices of the EDT "new infobase" dialog: make a new database, or use a database that already exists on disk.

In windowed EDT, use `<root>/<path>` with a root name from `get_server_status.allowedRoots`. Headless EDT also accepts plain paths.

## Modes

- **`mode='create'` (default)** — makes a brand-new file infobase at `infobaseFile`. This launches the 1C platform (`1cv8 CREATEINFOBASE`), so a **registered 1C:Enterprise platform runtime** must be installed in EDT (Window > Preferences > 1C:Enterprise > Installed Installations). The tool probes for a platform first and fails FAST with an actionable error if none is registered.
- **`mode='register'`** — adds an EXISTING file infobase already present at `infobaseFile` (the directory must contain a `1Cv8.1CD`). No database creation command is launched. This works without a configured runtime, but EDT may open a Designer connection while binding when a runtime is installed.

For an existing cluster/SQL infobase, use `mode='register'`, `infobaseServer` (for example `localhost:1541`) and `infobaseRef` (the cluster infobase name), without `infobaseFile`. This requires `applicationKind='infobase'`. The tool does not create a SQL database, change its configuration, or run update handlers. EDT may open a Designer session to the infobase during association when a platform runtime is installed. Requested credentials are stored before that association; a credential-store failure is reported in the result. Registration itself does not require a successful connection. `boundToProject` verifies the EDT association, not database reachability. The returned `applicationId` can then be passed to `update_database` or `launch`; these separate operations need a configured runtime and appropriate credentials. Server creation, DBMS credentials and web-URL registration are out of scope.

```text
create_infobase projectName="MyProject" mode="register" infobaseServer="localhost:1541" infobaseRef="ExistingApp"
```

Server results carry `infobaseServer` and `infobaseRef` instead of `infobaseFile`, including when binding read-back reports a refusal. Use a comma-separated list of `host[:port]` or `[IPv6][:port]` entries, with ports 1–65535 and no whitespace. `infobaseRef` must be a plain cluster name without slashes. Do not pass a URL, connection string or credentials in either address field. Optional `user`/`password`/`access` use the same EDT credential storage and verification as file registration; passwords are not echoed. The tool checks the entire EDT launcher list (including groups) and refuses an already registered address before adding a record or writing credentials. Use the existing application from `get_applications`, or bind the existing launcher entry in EDT. If association fails or read-back establishes NOT_BOUND, the tool rolls back its new association, launcher entry and requested credentials. The error reports each rollback outcome; it never deletes the database. An UNVERIFIED read-back retains the registration and asks for a later `get_applications` check.

The project branch/context is rechecked before association and after application read-back. A context change compensates this call's association, launcher entry and credentials in both `create` and `register` modes. Database files are kept, including files just created by this call; inspect them before retrying `mode=create`. When `setDefault=true`, the prior explicit project default is captured before creation. Restoration re-resolves that application before and after the native write; an absent, failed or timed-out lookup is UNVERIFIED and retains the owned handles. Rollback restores it before removing the new application, provided the current stored default still belongs to this call; a newer choice is preserved. `defaultRollback` reports RESTORED, PRESERVED_OTHER, PENDING or UNVERIFIED. PENDING sets defaultWriteInProgress=true: an admitted native default write may still finish after the response. Wait for the restoration operation to finish (or restart EDT if it is stuck) before inspecting/changing the default or retrying cleanup; all owned handles remain retained. If restoration cannot be verified, `rollbackCompleted=false` and the owned application/association/registration are retained for inspection instead of leaving a default pointing at a removed application.

## Application kind: infobase vs standalone server

File/cluster results include the fresh global launcher UUID as `registrationId`, distinct from the application handle. Failed-registration results also return that UUID. If rollback cannot clear credentials, a still-present launcher entry is retained. If it disappeared concurrently, its verified snapshot remains available for cleanup in the current EDT session; finish cleanup before restarting EDT. After unlocking/fixing secure storage, preview `delete_infobase` with that `registrationId`, the exact `infobaseName`, `deleteRegistration=true` and `deleteDatabaseFiles=false`, then repeat the same UUID/name with `confirm=true`. This explicit global-list cleanup clears credentials before removing the entry; it never selects a replacement by name and never removes database files. File duplicate checks use filesystem identity/case rules, so case-distinct directories on a case-sensitive volume remain distinct.

`applicationKind` selects what is created:

- **`applicationKind='infobase'` (default)** — a plain file infobase via the 1C configurator, exactly as described above (this is the original behaviour; omitting `applicationKind` is byte-identical to before). Surfaces as `com.e1c.g5.dt.applications.type.infobase`.
- **`applicationKind='standaloneServer'`** — an **autonomous (standalone) server** that creates *and serves* a new file infobase, binds it to the project, and exposes a **web URL for HTTP testing**. It goes through the EDT WST standalone-server layer (shelling out to `ibcmd`, not `1cv8`) and surfaces as a `com.e1c.g5.dt.applications.type.wst-server` application (its id is `"ServerApplication.<name>"`, not a UUID). EDT's part is bounded by 120 s; `get_applications` works unchanged on the resulting application. **To load the configuration into a standalone server, prefer the coordinated launch flow** — `launch` or `run_yaxunit_tests` with `updateBeforeLaunch=true`, which updates the server application as part of a managed launch. A **bare `update_database` on a standalone-server application starts it in RUN mode** (see the `update_database` guide), so avoid it for server apps.

No port/publication parameters are accepted: for a file-backed standalone server EDT **auto-allocates** the web port (a requested port is ignored) and the publication base is fixed. The **actual** port and the web URL are reported back in the result (`port`, `webUrl`).

### Wrapping an EXISTING infobase with a standalone server (`mode='register'`)

`applicationKind='standaloneServer'` supports **both** modes:

- **`mode='create'` (default)** — creates and serves a brand-new file infobase (described above).
- **`mode='register'`** — wraps an **EXISTING** file infobase (a `1Cv8.1CD` must already be present at `infobaseFile`) with a standalone server: it performs the **same** WST server registration and web-URL exposure but **does not materialize a database** (your existing data is left untouched). The `1Cv8.1CD` requirement is validated up front, so a wrong path fails fast with an actionable error and no server is registered. A registered 1C standalone-server runtime (platform >= 8.3.23) is still required — the server needs it to run.

On success the result's `action` is **`registered`** (not `created`), and the `message` states the server was registered over the existing infobase.

```
# Register a standalone server over an EXISTING file infobase (data already on disk):
1. create_infobase  projectName="MyProject"  infobaseFile="workspace-parent/infobases/ExistingApp"  applicationKind="standaloneServer"  mode="register"
#    -> action="registered"; webUrl/port point at the running server; the existing 1Cv8.1CD is reused as-is.
```

### Connection credentials for a standalone server (`mode='register'` only, issue #275)

The `user`/`password`/`access` connection-credential parameters (see "Parameter details" below) are now **accepted** for `applicationKind='standaloneServer'` **with `mode='register'`** — the wrapped infobase already exists and already has users, so storing credentials is meaningful. They are still **rejected** for `applicationKind='standaloneServer'` with `mode='create'` (a brand-new server has no infobase reference to store them against yet — omit them or add the credentials afterwards with `set_infobase_credentials` once the base has users).

Credentials for a registered standalone server are stored against the **application EDT's own launch path resolves** (`ServerApplicationBehaviourDelegate` adapts the `wst-server` application/module to an `InfobaseReference` via `org.eclipse.core.runtime.Adapters`), so they authenticate the SAME update agent a later `launch`/`update_database` starts.

```
# Register a standalone server over an EXISTING infobase AND store credentials for its 'Admin' user:
1. create_infobase  projectName="MyProject"  infobaseFile="workspace-parent/infobases/ExistingApp"  applicationKind="standaloneServer"  mode="register"  user="Admin"  password="secret"
#    -> action="registered"; the message confirms the credentials were stored (or, non-fatally, a WARNING if storage failed).
```

### Prerequisites and result

- Requires a **registered 1C standalone-server runtime** — a 1C:Enterprise platform **>= 8.3.23** with the standalone server (`ibsrv`/`ibcmd`), registered in EDT. The tool probes for it **before** the background Job and fails FAST with an actionable error if absent (no hang).
- On success the result adds **`applicationKind='standaloneServer'`** and, **best-effort**, **`webUrl`** (the infobase web URL — use it for HTTP testing) and **`port`** (the ACTUAL auto-allocated web port, parsed from `webUrl`), alongside the same outcome-dependent `applications` / `applicationId` / `boundToProject` fields as the file path, and a `message`. If EDT cannot resolve the web URL, `webUrl`/`port` are omitted — the server is still created.
- The standalone path reports the binding exactly like the file path (see "The three binding outcomes"): if the server application never appears, the call is an ERROR — and it still hands back `port`/`webUrl` (whenever EDT resolved them), because the server was registered regardless. Those two are the endpoint EDT **resolved**; the tool does not probe it.

```
# Create an autonomous (standalone) server with a web URL:
1. create_infobase  projectName="MyProject"  infobaseFile="workspace-parent/infobases/MyAppSrv"  applicationKind="standaloneServer"
#    -> the result's webUrl is the HTTP endpoint to test against; port is the ACTUAL auto-allocated web port.
2. # Load the configuration via the coordinated launch flow (NOT a bare update_database, which would
#    start the server in RUN mode):
   launch  projectName="MyProject"  applicationId=<id from step 1>  updateBeforeLaunch=true
```

## Background job

The arguments, the project, the existing database (`register`) and the registered platform or standalone-server runtime are checked in the call itself. The rest runs as a job. If it ends within `waitSeconds` (0..45, default 20), the answer is the final one described below. Otherwise the answer is `status: running` with `jobId`, `project` and a `message` that names the stage; poll `get_job_status` with the `jobId` for the same final answer, and do not call `create_infobase` again.

`cancel_job` stops the job only before the first change (the database directory, the launcher registration or the server). After that it answers `alreadyCommitted` and the job runs to its end. An error after the first change carries `mutationCommitted` when a database or a server was left behind, otherwise `mutationOutcomeUnknown`, and names what was created and what the rollback removed.

The job holds the project: a `delete_project` or another project job on it is refused meanwhile, and `create_infobase` is refused while such a job runs; `blockingJobId` names the running one.

The user and password are not kept with the job, and the call history omits the bodies of this call and of the polls of its job.

## What it does

1. Resolves and validates the project and the `mode`.
2. For `create`: probes for an available 1C platform runtime (fails fast when absent) and creates the target directory if it does not exist. For `register`: verifies the directory already contains a file infobase.
3. For `create`: runs `IInfobaseCreationOperation.perform(...)` in a background Eclipse Job, waited for up to 120 s — it shells out to `1cv8`, never on the UI thread. For `register`: adds the reference directly via `IInfobaseManager.add(...)` (no platform launch, no Job).
4. Associates the infobase with the project via `IInfobaseAssociationManager.associate(...)`.
5. **Reads the project's applications back** (a short bounded re-poll — the application surfaces asynchronously) and **reports what that read-back established**, not what was requested. Only a read-back that actually found the application reports the infobase as bound.
6. Returns the resulting application id — whenever the platform gave the application one — so you can chain directly into `update_database`.

## Parameter details

- **projectName** (required): the EDT configuration project to bind the infobase to. Must exist and be open (use `list_projects` to verify).
- **mode** (optional, `create` | `register`, default `create`): create a new database, or register an existing one.
- **infobaseFile** (required for file targets): the infobase **directory**, as `<root>/<path>`. For `create` it is created if absent and the `1Cv8.1CD` files are written into it; for `register` it must already contain a file infobase. Example: `workspace-parent/infobases/MyApp`. Mutually exclusive with `infobaseServer` + `infobaseRef`.
- **infobaseServer**, **infobaseRef** (required together for cluster targets): plain cluster address and existing infobase name. Only `mode='register'` and `applicationKind='infobase'` are supported; no SQL database is created.
- **infobaseName** (optional): display name for the infobase in the EDT Infobases view. If omitted, a name is auto-generated.
- **platform** (optional, `create` only): 1C platform version mask (e.g. `8.3.25`). If omitted, EDT resolves the best available installed version automatically.
- **setDefault** (boolean, default false): set the infobase as the default application for the project afterwards.
- **user** / **password** / **access** (optional, #194; standalone-server support #275): store **infobase connection credentials** so a later `update_database` / `launch` can authenticate the update agent against a base with a user list. `access` is `INFOBASE` (default, 1C user auth) or `OS`. Accepted for `applicationKind='infobase'` (any mode), and for `applicationKind='standaloneServer'` with `mode='register'` — **rejected** for `applicationKind='standaloneServer'` with `mode='create'` (a brand-new server has no infobase reference to store them against yet). Most useful with `mode='register'` (the existing base already has users); for a `mode='create'` file infobase there are no users yet, so the credentials authenticate only once a matching user is added. Use `set_infobase_credentials` to change them later.
- **applicationKind** (optional, `infobase` | `standaloneServer`, default `infobase`): see "Application kind" above. The standalone-server path takes no port/publication input — EDT auto-allocates the web port and reports it back as `port`/`webUrl`.

## Result

JSON with `action` (`'created'` for `create`, `'registered'` for `register`), `project`, `infobaseFile`, `infobaseName`, a `message` (on the refusal below that text is in `error` instead), and — depending on what the read-back below established — `applications` (same shape as `get_applications`; omitted when no read produced a snapshot at all), `applicationId` (for chaining into `update_database`; present whenever the application was found and the platform gave it an id) and `boundToProject`.

### The three binding outcomes (issue #412)

Creating the database and BINDING it to the project are two different facts, and the second one is established by the read-back — never assumed:

| read-back | result | `boundToProject` |
|---|---|---|
| the new application was found | success, with "bound to project" in the message (and `applicationId`, whenever the platform gave the application one) | `true` |
| the last read compared every application and none of them was it | **error** (the text is in `error`, not `message`) — the infobase exists and the payload keeps `action`, `infobaseFile`, `infobaseName`, `applications`, but the project has no application for it | `false` |
| the comparison could not be completed — the read failed, the call was interrupted before the poll budget was spent, or an application's identity could not be read | success, message says the binding is **UNVERIFIED** and why | **absent** |

The error case does not mean nothing happened: the database can remain on disk and must not be created again blindly. Re-check with `get_applications`; `update_database`, `create_launch_config`, and `launch` need an `applicationId`. If a launcher entry was retained, use the explicit `registrationId` cleanup described above, even when no project application is visible.

## Application bindings

Existing project defaults and RuntimeClient application selections are verified after the operation and restored if EDT cleared them, including on an operation error. `setDefault=true` explicitly selects the new application; omitting it preserves the prior default. Differing non-null choices are kept, but a manual clear during the call is restored too.

`preservedBindings`, `restoredBindings`, `removedBindings`, and `unrestoredBindings` report recovery separately from `boundToProject`. A non-empty `unrestoredBindings` makes the response an error even when the infobase was created and bound. Inspect those entries in EDT's Applications/Run Configurations and re-read `get_applications` and `list_configurations` before retrying; do not create the database again blindly. A pending native write leaves recovery unverified until it finishes.

## Typical workflow

```
# Create a brand-new infobase:
1. create_infobase  projectName="MyProject"  infobaseFile="workspace-parent/infobases/MyApp"
2. update_database  projectName="MyProject"  applicationId=<id from step 1>  confirm=true

# Or register an existing one:
1. create_infobase  projectName="MyProject"  mode="register"  infobaseFile="workspace-parent/infobases/Existing"
```

## Gotchas

- **Platform required for `create`**: if no 1C platform runtime is registered, `mode='create'` returns an actionable error. Use `mode='register'` for an existing infobase (no platform needed) or register a platform in EDT preferences.
- **`register` needs an existing infobase**: the path must contain a `1Cv8.1CD`; otherwise the tool errors and points you to `mode='create'`.
- **No server creation / web registration**: do not put a server/web connection string in `infobaseFile`. Register an existing cluster infobase with `infobaseServer` + `infobaseRef`; create its database separately.
- **Timeout**: EDT's create is waited for up to 120 seconds inside the job. The tool reports an honest timeout, not a fake success.
- **Credential read-back timeout**: optional credential storage/read-back has its own 30-second bound. If that bound expires, the result still reports the infobase as created/registered, marks the credential state as undetermined, and tells you to run `set_infobase_credentials`; it never claims that credentials were stored.
- **Created is not bound**: if the application never appears, the call is an ERROR even though the database was written (see "The three binding outcomes"). Branch on `boundToProject`, not on the message.
- **Cleanup**: use `delete_infobase` to remove an infobase from the project and the EDT infobases list.
- **State after creation**: a newly created infobase is empty — `get_applications` reports `FULL_UPDATE_REQUIRED` or similar. Call `update_database` to push the configuration into it.
