# 1C:Workmate in-process bridge

For direct tool access without chat, see [Workmate tools](#workmate-tools).

The conversation adapter detects the installed Workmate API at runtime. Workmate 1.0.5
wraps the project in `ProjectId`. The 1.0.7 and 1.1.0 layouts take an Eclipse `IProject`
and support a progress listener. For those layouts, supply `projectName` when starting
a conversation. The bridge checks this before sending the question.

- `ask_workmate` starts Workmate's full conversation/tool loop in a bounded
  background job and returns a pollable `jobId`, so the MCP transport request
  does not stay open for the full cloud round-trip. Poll that id with the shared
  `get_job_status` tool; `cancel_job` first previews and only acts with
  `confirm=true`, and it never claims that a request already handed to Workmate
  was cancelled. The Workmate bundles remain
  optional and are loaded only at runtime through OSGi/reflection; they are not
  part of this project's target platform. **The tool ships disabled** — it sends
  the question to an external cloud service and Workmate may change the
  configuration with its own tools — so enable it under
  *Preferences → EDT MCP Server → Tools* first.
- The OSGi service `com.ditrix.edt.mcp.server.bridge.IEdtMcpBridge` lets
  Workmate/JShell list and call EDT-MCP tools without importing EDT-MCP packages.
  `callTool` goes through the same dispatcher as MCP `tools/call` and returns its
  JSON-RPC response.

Two details decide whether this actually works, both measured against Workmate
1.0.5:

- **The skill.** `ConversationFacade` defaults to `raw`, under which the cloud
  answers from the model alone — one assistant message, no tool call, no look at
  the project. `ask_workmate` therefore sends `custom` (the skill Workmate's own
  autopilot uses), which runs the full tool loop. Override with `skillName` only
  if you know the name is accepted; the cloud refuses most others outright.
- **The question carries the bridge.** Workmate's chat reads a project's
  `.workmate` rules, but this Java path does not, so `ask_workmate` prefixes the
  question with the bridge instructions and the list of tool NAMES (full
  descriptions stay behind `get_tool_guide`, which it calls when it needs one).
  Pass `shareMcpTools=false` to send the question verbatim instead.

The same instance is published under the JDK types `BiFunction<String,String,String>`
(`callTool`) and `Supplier<String>` (`listTools`), both carrying the service property
`edt.mcp.bridge=v1`. Prefer that alias: it needs no reflection and no access to the
bridge package, which matters for callers whose rules forbid unproven Java API - such
as Workmate's JShell tool.

```java
// Take the context from an ALWAYS-ACTIVE bundle, not from EDT-MCP's own: this bundle
// uses lazy activation, so `Platform.getBundle("com.ditrix.edt.mcp.server")
// .getBundleContext()` can hand back null and the next line then fails with
// "because ctx is null". OSGi services are global, so any live context finds this one.
var bundleContext = org.osgi.framework.FrameworkUtil
    .getBundle(org.eclipse.core.runtime.Platform.class).getBundleContext();
var references = bundleContext.getServiceReferences(
    java.util.function.BiFunction.class, "(edt.mcp.bridge=v1)");
if (references.isEmpty()) {
    throw new IllegalStateException("EDT-MCP bridge service is not registered");
}
var mcp = bundleContext.getService(references.iterator().next());
System.out.println(mcp.apply("get_edt_version", "{}"));
```

A consumer that prefers the named contract can still resolve it by string name and
invoke it reflectively:

```java
var serviceReference = bundleContext.getServiceReference(
    "com.ditrix.edt.mcp.server.bridge.IEdtMcpBridge");
var bridgeService = bundleContext.getService(serviceReference);
try {
    var callTool = bridgeService.getClass().getMethod(
        "callTool", String.class, String.class);
    System.out.println((String) callTool.invoke(
        bridgeService, "get_edt_version", "{}"));
} finally {
    bundleContext.ungetService(serviceReference);
}
```

## Letting Workmate's chat use the bridge

Workmate's agentic chat holds its `JShell` tool but **not** `JShellSession`, and
`JShell` rejects every call whose `repl_session_id` it cannot resolve. The chat can
therefore execute code but cannot obtain the one value executing code requires.

EDT-MCP breaks that deadlock: shortly after startup it registers a JShell session
under the constant id **`edt-mcp`** (retried in the background while Workmate comes
up, and again if Workmate ever evicts it). Call `JShell` directly with that session
id and the following manual id:

```
scope           = "eclipse"
repl_session_id = "edt-mcp"
manual_ids      = ["active_workbench"]
request_description  = "Call EDT-MCP through its in-process bridge."
response_description = "EDT-MCP tool response was printed."
```

This chat-to-bridge setup was verified on **Workmate 1.0.8**, EDT 2026.2.1 on
Windows 11, as reported in [#787](https://github.com/DitriXNew/EDT-MCP/issues/787).
`active_workbench` is also registered by `EclipsePlatformBindingProvider.getManualEntries()`
and used in the `JShell` example in the inspected Workmate **1.0.5 and 1.0.7** sources.
The old `jshell_edt_canonical_imports` id belongs to the EDT metadata manual catalogue
in the inspected **1.0.5** build; it is absent from the inspected **1.0.7** builds
and was rejected on **1.0.8** in #787. Use `active_workbench` for this Eclipse bridge
setup across these versions.

`manual_ids` is validated against the installed build's live scenario catalogue;
an unknown or blank id is rejected **before any Java code executes**. For another
build, use `JShellManual` when available to obtain an exact `manual_id` from its
catalogue. If the chat cannot access it, report the installed Workmate version and
the exact error instead of guessing an id. The session id remains `edt-mcp`.

[`tests/TestConfiguration/.workmate/WORKMATE.md`](../tests/TestConfiguration/.workmate/WORKMATE.md)
is a working example of such a rules file; copy it into `<project>/.workmate/` to give
the chat the same access in your own configuration, replacing `TestConfiguration`
with your EDT project name (`list_projects` lists valid names). **Start a new chat**
after changing the rules so Workmate loads them. If `JShell` reports `Session not
found`, the startup registration has not completed; report that error and retry
after EDT-MCP and Workmate have started.

For a request such as "show the last three commits through EDT-MCP", first enable
**`git`** in **Window → Preferences → MCP Server → Tools → Git**. Both `git` and
`ask_workmate` ship **disabled by default**, and **`enable_toolset` does not enable
them**. The bridge obeys the same tool settings as HTTP MCP: a response such as
`Tool 'git' is disabled by the user` means the bridge reached the dispatcher;
ask the user to enable the tool in the Tools tab before retrying.

The chat cannot reach the HTTP endpoint at all — `java.net.URL`, `java.net.Socket`
and `ProcessBuilder` are on Workmate's restricted-types list — so the in-process
bridge is its only route.

## Workmate tools

The optional **Workmate** group exposes eligible functions advertised by the installed Workmate registry
on EDT 2027.1 (AI bundle 1.1.0 or later). It is off by default, including on headless hosts.
It is independent of `ask_workmate`. Enabling it grants every admitted client access to future
functions as Workmate adds them.

`tools/list` carries a short description of each function this server knows, because Workmate's own
texts take more than 80 KB and a client that loads the whole list pays for them on every request. The full text
is one call away: `get_tool_guide({"toolName":"workmate_1C_EditMetadata"})`. A function added by a later Workmate
keeps its own description. An unchecked function is not listed and costs nothing.

The server passes schemas, arguments and answers through as Workmate defines them. Workmate controls
paths, size limits, validation and persistence. [What differs](https://github.com/DitriXNew/EDT-MCP/discussions/1454)

The server never forwards `Execute` (starting a process), any function whose name starts with `JShell`
(running Java inside EDT and managing that environment), or `Fetch` (sending HTTP requests from
the EDT host). These operations would use the host's privileges or network.
`JGit` is not forwarded either: this server's git tools own repository access. No setting enables
their prefixed names. The separate `ask_workmate` direct call can still request them.

1. In **Window → Preferences → MCP Server → Tools**, check **Workmate (files and metadata)**.
   The group preference is `mcpWorkmateTools`. For a launch override set
   `EDT_MCP_WORKMATE_TOOLS=1` or `0` on EDT. A restrictive launch preset keeps the group off.
2. Expand the group and uncheck individual names, for example `workmate_Glob`. Apply the change.
   These exclusions use the usual `mcpDisabledTools` list and still apply with the launch override.
3. Check `workmateStatus` in `get_server_status` or `list_toolsets`. A missing, older or unready
   Workmate leaves the group empty and disables both controls with a reason. With progressive disclosure, call
   `enable_toolset({"toolsets":["workmate"]})` and refresh `tools/list`. Disclosure cannot grant access.

**Use Workmate tools instead of this server's duplicates** checks all forwarded tools and unchecks the
39 built-in tools they replace. Clearing it reverses both selections.

| Workmate | Built-in tools it replaces |
| --- | --- |
| `1C_EditMetadata` | `create_metadata`, `modify_metadata`, `delete_metadata`, `apply_metadata_changes`, `rename_metadata_object`, `adopt_metadata_object`, `clone_metadata_object` |
| `1c_debug` | `launch`, `debug_status`, `debug_pause`, `step`, `resume`, `wait_for_break`, `terminate_launch`, `get_variables`, `set_variable`, `evaluate_expression`, `set_breakpoint`, `set_error_breakpoint`, `list_breakpoints`, `remove_breakpoint`, `update_database`, `create_infobase`, `get_applications`, `list_configurations` |
| `Read`, `Write`, `Edit`, `SearchText`, `Glob`, `GetCallHierarchy` | `read_module_source`, `read_method_source`, `write_module_source`, `search_in_code`, `list_modules`, `get_method_call_hierarchy` |
| `1C_Find`, `1C_GetObject` | `get_metadata_objects`, `get_metadata_details` |
| `GetProjects`, `ImportProjects` | `list_projects`, `import_existing_project`, `delete_project` |
| `GetMarkers`, `GetProfilingHistory` | `get_project_errors`, `get_markers`, `get_profiling_results` |

Tools that Workmate covers only in part stay checked, for example `dcs`, `template_content` and
`clone_metadata_set`.

A mixed check means the current selection matches neither combination. Clicking it selects
Workmate. You can still change any individual checkbox before **Apply** or **OK**. The bulk
checkbox saves no separate setting.

Choose the built-in tools when you need their project checks, error contracts and persistence
guarantees. The Workmate prefix is `workmate_` followed by the exact
registry name. Inspect the live schema, including snake_case parameters. For example, call
`workmate_1C_EditMetadata` with `{"operation":"help"}`, then with
`{"operation":"help","topic":"createObject"}` before creating an object.
For a disposable fixture, `{"operation":"createObject","project_name":"TestConfiguration","object_name":"Catalog.E1453Workmate"}`
requests a real write. Check `success`, `changed` and `target`, then confirm the catalog with
`get_metadata_objects`. Workmate exports can complete asynchronously.

The group invokes local tools without starting chat. Individual functions can contact external services.

**Trust every client before enabling this group.** Workmate owns its schemas, paths and answers.
File tools can read and write project sources directly outside this server's Allowed roots checks.
Answers may contain host folders, source and secrets. They bypass location and PII scrubbing.
Git, archive and other tools follow Workmate's own rules.
All calls use destructive consent under their individual names. In windowed EDT, choose
**Ask, except allowed tools** on **General**, select a forwarded tool on **Tools**, check
**Allow this destructive operation without consent** and click **Apply** to approve just that name.
A headless host always grants consent.
The adapter forwards Workmate content as text, including large answers outside the built-in
text cap. It supplies no chat history or original user instruction. Specify project names explicitly.
Disabling one name cannot block equivalent operations through another tool or through `ask_workmate`.
