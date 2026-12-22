# EDT-MCP threat model

Use this model when reviewing a change to the EDT plugin, the Multi-EDT proxy,
the stdio bootstrap, or the release pipeline. Review the diff against the base
revision. A stated security goal needs evidence in code and tests. The
[operator guide](security.md) describes the deployed controls and exceptions.

## Assets and principals

The process can read and modify project sources, unsaved model state, configuration
metadata, infobases and live debugger state. It has access to EDT services,
credentials and local processes. The proxy also holds credentials for several
EDT instances. Build jobs produce executable plugins and update sites.

- A user who enables a tool delegates its capabilities to every admitted client.
  Stateless HTTP requests must pass listener admission and match their version, method
  and required name headers before dispatch. A supplied session ID grants no access.
  Only the individual POST response owns its cancellation and subscription state.
  Sessions identify connections. They do not isolate projects or grant separate
  permissions. All clients share the history and the enabled tool surface.
- Treat browser pages, caller input, repository configuration, imported files,
  tool output and backend descriptions as untrusted. A trusted agent can act on
  instructions embedded in those inputs.
- Loopback limits network reach. Other local processes can connect and may own
  a scanned port. A plugin in the EDT JVM already shares its privileges.
- A contributor may control PR files, branch names, build scripts and test
  output. Write access to a tag must never suffice to publish an arbitrary build.

## Boundaries and required checks

| Boundary | What to verify in a changed path |
|---|---|
| HTTP to plugin and proxy | Check the actual listener, Host including port, browser Origin, authentication and method before allocating sessions, streaming or mutating state. Include health, plaintext and shutdown. An unset token on a remote listener must fail closed. HTTP has no confidentiality. |
| Proxy to EDT | Check endpoint proof before releasing a configured credential, including reconnect and cleanup. Keep credentials, capabilities and routing scoped to the destination. A public health response carries no authority. Verify the selected workspace before a write. Never replay a possibly delivered operation.
  On stateless POSTs the proxy selects one EDT from the body and optional workspace
  header. Only the plugin compares mirrored headers. No client session or bearer
  token crosses that boundary. The workspace probe and POST are separate requests,
  subject to the same port handover risk as endpoint proof. |
| Stdio and in-process bridge | Protect registry ownership and links, attach to the intended host and keep connection state separate. The bridge bypasses HTTP. Check enabled tools, host availability and consent at the operation boundary. |
| Tool to user operation | Trace the effect through aliases, batches, launch, dialogs, background jobs and direct Workmate calls. Check refusal before the first side effect. Scope Git approval to the subcommand. A preview must describe the actual target without logging code or credentials. |
| Workspace to filesystem | Resolve project identity, and every location outside a project as `<root>/<path>` of a named Allowed root (refused by spelling before any probe, then contained by name and by real location); answers name roots, never their folders. The roots bound windowed EDT only: a headless EDT accepts any path, because its operator controls the process, its launch and every caller, and there is no user at a workbench to protect; answers are still scrubbed. Check physical containment, including linked resources, missing destinations and existing ancestors. Accept module addresses only as paths relative to the project's source folder, judged by spelling before any lookup; refuse network and device paths by name before anything connects. Protect internal Git and workspace state. Preserve source bytes on failure. |
| Tool to process or network | Trace arguments through the actual parser, option handling, Git configuration, external helpers and redirects. Keep credentials out of argv where possible. Record whether source data leaves the machine. |
| Semantic indexing and search | The optional semantic bundle keeps index state in its Eclipse state location and shares a vector cache under the user home by default. Check scope, cache access and provider settings. An OpenAI-compatible provider can receive source-derived text and queries. The tool caller does not select the endpoint. |
| Data to diagnostics | Follow secrets through errors, history, file logs, debug logs, artifacts and UI. Suppress sensitive bodies before truncation and keep outcome classification. Verify private storage, including pre-existing files. |
| Input to shared resources | Bound request and response bytes, nesting, regex work, queues, session count and idle lifetime. A timeout must stop waiting even after headers. Verify slot recovery and concurrent progress. |
| Source to release | Trace the revision of every executable step, pinned action, dependency, cache and artifact. Keep PR-controlled code away from secrets and write tokens. Verify tag ancestry, protected publication, checksums and provenance. |

## Workmate registry

An admitted HTTP, stdio or in-process client can supply arbitrary arguments to the installed registry
when the operator enables Workmate. The separate group defaults off on every host. Individual
exclusions apply to listing and dispatch. Progressive disclosure grants no permission. Treat every
function as a write and check destructive consent per prefixed name before invoking it. Headless
consent always allows. History suppresses both bodies, but Workmate may record calls itself.

The server never forwards `Execute` (process launch), any function whose name starts with `JShell`
(Java execution and its supporting tools inside EDT), or `Fetch` (HTTP requests from the EDT host).
These functions would give clients access to the host's privileges or network. `JGit` is not
forwarded either: the git tools own repository access. The group omits all of them from discovery
and treats their prefixed names as unknown, regardless of settings or case.
The independent `ask_workmate` direct call can still request these names with its own authorization
and consent. On windowed EDT, disable it separately and avoid the `all-tools` launch preset when clients
must have no such access. The explicit headless host
ignores that setting and always allows, so only fully trusted clients may use it.

The registry can change after an upgrade. File and archive operations bypass server path controls.
Sources and credentials may leave the machine.
Workmate answers bypass location and PII scrubbing. A disabled
function can have equivalents through other enabled tools. Cancellation cannot undo committed work.

## Accepted exposure and limits

A client that can write code and launch the application can run that code.
Database updates and arbitrary BSL evaluation during debugging have no consent
dialog. Windowed consent applies to selected operations only. A headless host
cannot ask a human. Disable capabilities that clients must never exercise.

Workspace preferences and local launch files can contain cleartext credentials.
Protect the workstation, backups and diagnostic exports. Endpoint proof on a
separate connection cannot prevent an active relay. Tokenless discovery relies
on local process trust. Previously accepted catalogs may remain cached.
Review repository settings separately from workflow files.

Update this model when a change introduces a principal, sensitive data flow,
privilege, external destination or accepted exception. Keep issue status and
individual audit results in the tracker.
