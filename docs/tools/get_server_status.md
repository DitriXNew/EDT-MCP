# get_server_status

Diagnose the EDT MCP server: its configuration, form render settings and the tool calls and background jobs running right now. Parameters and examples: get_tool_guide('get_server_status').

Skill: `edt-long-operations`: load it by name, or resources/read `skill://edt-long-operations/SKILL.md`.

## Parameters
No parameters.

## Guide
Snapshot of the running server, transport listeners, preferences, form-render flags, and the tool calls and background jobs running right now.

## When to use
- A call seems stuck: see what is running and for how long (`activeCalls`, `runningJobs`).
- `get_form_screenshot` / `get_form_layout_snapshot` returned blank - check the form-render modes here.
- Unexpected text delivery: `plainTextMode` is the saved default; `/mcp/plaintext` or stdio `-resultMode` overrides it per client.
- You want to confirm the port, protocol version, plugin/EDT version, or how many tools are enabled vs. registered (e.g. when progressive disclosure is hiding tools).
- Quick "is the server actually up and reachable" check.

## Parameter details
None.

## What you get

`transports.http` and `transports.ipc` report whether the HTTP and local IPC listeners are up. `running` is true when either listener is up. `port` retains the configured or last bound HTTP port; it indicates an active listener only when `transports.http` is true. An EDT started by stdio normally reports HTTP false and IPC true. No socket path or handshake secret is returned.
JSON with: `port`, `running`, `protocolVersion`, `pluginVersion`, `edtVersion`, `enabledTools` / `totalTools`, `plainTextMode`, `checksFolderConfigured`, `authEnabled`, `workmateStatus`, and `formRenderFlags`. Each render setting has `atStartup` (on/off/unknown at plugin activation) and optional `requested` (raw JVM property).
- EDT 2026.2 reports `nativeFormLayoutRender` and `nativeFormBufferedLayoutRender`. Launch changes require a restart.
- EDT 2027.1 reports `nativeFormLayoutRender`, `nativeFormLayoutCalculation` and `nativeFormStandaloneWindow`. Each includes `current` (on/off/unknown) and `overridden` (a JVM property overrides preferences). Standalone is a preference. Form screenshots need no flag and work on Windows only.

`enabledTools` counts preference-enabled registrations; headless capability filtering and progressive disclosure can further narrow `tools/list`.

`activeCalls` lists the tool calls whose EDT work is running now, oldest first, on every transport (HTTP, stdio, the Workmate bridge): `tool`, `projectName` (only when the call passed one; no other argument is reported), `startedAtMs` (epoch milliseconds) and `elapsedMs`. Your own `get_server_status` call is not listed. An entry stays until the EDT work ends, not until the response is sent: `responseSent: true` marks a call whose client already has an answer (a user interrupt) while its operation keeps running. A listed call is RUNNING, not necessarily healthy - a wedged call looks the same as a long one; judge by `elapsedMs` against the tool's usual time. `activeCallsUntracked` appears only when more calls were running than the registry holds (256). `runningJobs` lists the background jobs whose status is running, oldest first: `jobId`, `tool`, `startedAtMs`, `elapsedMs` - poll one with `get_job_status`. A tool that answered with a `jobId` is in `runningJobs`, not in `activeCalls`. Both arrays are always present; an empty one means nothing of that kind is running.

`hostKind` is `WINDOWED` or `HEADLESS`, selected by the host application. A headless host has no workbench; its tool catalog excludes mandatory UI tools. Removing `-headless` from the client configuration changes the next cold start, not an already running host.

## Notes & gotchas
- Secrets are never exposed: you get only the `authEnabled` boolean (never the token) and `checksFolderConfigured` (never the folder path).
- `checksFolderConfigured: false` does **not** mean `get_check_description` is unavailable: the descriptions ship with the plugin. The flag reports only whether an operator configured a folder that overrides them.
- Use `current` when available. `atStartup` records plugin activation and can be `unknown` on a headless host. The plugin never changes these settings.
- On EDT 2026.2, for blank or gray screenshots, `nativeFormBufferedLayoutRender.atStartup: on` does not prove EDT could create its offscreen image. On Windows, buffered mode also switches the human designer to that image; an unusable buffer leaves the designer gray. Check the EDT log for `AccessDeniedException` on `dtgraphics-form.bin` (possibly followed by `NoClassDefFoundError: org/eclipse/core/runtime/Plugin`). EDT uses `<java.io.tmpdir>dtgraphics-form.bin` without inserting a separator: change `-Djava.io.tmpdir=C:\edt_tmp` to `-Djava.io.tmpdir=C:\edt_tmp\` and restart EDT. If nothing helps, remove the buffered-render flag and restart EDT.
- On EDT 2026.2, buffered mode can be off because native rendering is off. For screenshots enable native rendering. On Windows also add `-DnativeFormBufferedLayoutRender=true` after `-vmargs` in `1cedt.ini` and restart EDT. The designer stays grey for that session.
- `enabledTools` < `totalTools` is normal when progressive disclosure is on - use `list_toolsets` / `enable_toolset` to reveal more.

---
*Generated from the live MCP server (`get_tool_guide`) by `docs/generate_tool_docs.py`. Do not edit this file. Edit the tool's description/schema in its Java source and its guide body in `mcp/bundles/com.ditrix.edt.mcp.server/guides/<tool>.md`.*
