# Connecting AI Assistants

## stdio

In EDT, open **Window > Preferences > MCP Server > General** and clear **Enable MCP over HTTP** to select **Copy stdio .mcp.json**, then click it. Apply if you also want to stop HTTP; copying alone does not save the checkbox. A stdio-only launch with HTTP stopped already selects this button. Merge the ready entry into your client's configuration. The bootstrap ships inside the plugin, uses explicit installation/workspace paths and EDT's Java, and connects locally without a TCP port.

On Windows, the first tool call opens a normal EDT window if necessary; closing the client leaves that windowed EDT running. Add the explicit `-headless` argument to request an optional host without a window on the next cold start. Its catalog excludes mandatory UI tools, and it saves and exits after 30 idle minutes by default. Existing hosts are shared regardless of client mode. Linux supports attachment to a running host. Windows automatic startup needs WMI access, short UDS paths are required, and interrupted calls are never replayed. See [stdio setup and limits](stdio.md). HTTP configuration below remains supported.

**What the headless host can do.** Everything except six tools that need a real window: `get_content_assist`, `open_editor`, `get_form_screenshot`, `get_form_layout_snapshot`, `get_template_screenshot` and `edt_dialog`. BSL analysis, metadata and form writes, rename, delete and database update all run without a window. `get_symbol_info` returns the signature and parameters without the editor hover documentation.

> [!WARNING]
> **stdio with `-headless` allows everything, by design.** Choosing this mode is the decision to allow every operation. There is no interaction on this host, so there is nothing to agree to, and no setting or safeguard limits it: per-tool disabling, read-only presets and the destructive-consent window do not apply. Add `-headless` only for an agent you trust with the whole workspace.

Preview/confirm steps and tool preconditions still apply, and autosort stays your setting. A headless client that attaches to an already open windowed EDT follows the windowed rules.

## VS Code / GitHub Copilot

Create `.vscode/mcp.json`:
```json
{
  "servers": {
    "EDT MCP Server": {
      "type": "sse",
      "url": "http://localhost:8765/mcp"
    }
  }
}
```

## Cursor IDE

> **Note:** Cursor doesn't support MCP embedded resources. Use `/mcp/plaintext` instead of `/mcp`, or add `"-resultMode", "plaintext"` to the stdio launcher arguments. This puts the complete result in `content[0].text` while retaining JSON `structuredContent` for output-schema validation. Other clients keep their own mode. Without an override, EDT's **Plain text mode (Cursor compatibility)** preference supplies the default.

Create `.cursor/mcp.json`:
```json
{
  "mcpServers": {
    "EDT MCP Server": {
      "url": "http://localhost:8765/mcp"
    }
  }
}
```

## Claude Code

> **Note:** By editing the file `.claude.json` can be added to the MCP either to a specific project or to any project (at the root). If there is no mcpServers section, add it.

Add to `.claude.json` (in Windows `%USERPROFILE%\.claude.json`):
```json
"mcpServers": {
  "EDT MCP Server": {
    "type": "http",
    "url": "http://localhost:8765/mcp"
  }
}
```

## Claude Desktop

Copy the bundled [stdio configuration](stdio.md) into `claude_desktop_config.json`. To bridge an existing HTTP endpoint instead, [`mcp-remote`](https://www.npmjs.com/package/mcp-remote) requires [Node.js](https://nodejs.org/):
```json
{
  "mcpServers": {
    "EDT MCP Server": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://localhost:8765/mcp"]
    }
  }
}
```
> The **Settings → Connectors** ("custom connector") route needs an HTTPS server reachable from Anthropic's cloud, so a plain-HTTP `localhost` endpoint must go through the `mcp-remote` stdio bridge above. You *could* expose it over an HTTPS tunnel (ngrok / Cloudflare Tunnel) to use a connector — but this server can write code into your configuration and start a debugger, so putting it on the public internet is a serious security risk and is not recommended.

## Cline - extension for VSCode.

```json
{
  "mcpServers": {
    "EDTMCPServer": {
      "type": "streamableHttp",
      "url": "http://localhost:8765/mcp"
    }
  }
}
```

## Antigravity

```json
{
    "mcpServers": {
        "EDTMCPServer": {
            "serverUrl": "http://localhost:8765/mcp"
        }
    }
}
```

## Request timeouts

MCP clients give up on a call that answers too late; Claude Code, for one, waits about 60 s for an
HTTP server by default (`MCP_TIMEOUT` / `MCP_TOOL_TIMEOUT`, or the server's `timeout` in `.mcp.json`, change it).
A destructive operation on windowed EDT may wait for the user's confirmation for the **Confirmation
wait** — 45 s by default, set in **Window > Preferences > MCP Server > General** next to the consent
level — so its refusal reaches the client in time. When a human needs longer, raise the client's
timeout together with the wait rather than the wait alone. A call the client gave up on still runs
to its end in EDT: before repeating it, check its outcome with `get_mcp_history` (`tool` filter).
When the client reports the give-up with `notifications/cancelled` (Claude Code does on a timeout and
on Esc), the server ends that call at once without a JSON-RPC response - over HTTP its POST gets an
empty `202` - and lists it as interrupted in `get_mcp_history`; the EDT operation itself runs to its end
(a call cancelled before it started has that row and no operation behind it).
A history row is written when the call's outcome is decided, so it does not prove the client received
it. A cancellation that arrives after the result was chosen changes nothing, and the result is sent.
A request id is a string or a number; a request with any other id (`true`, an array, an object) is
refused as an invalid request (`-32600`) on every transport. A cancellation names its call by the request
id exactly as the client wrote it, and every answer echoes that id unchanged: an integer that fits in 64
bits is compared by value (`100`, `100.0` and `1e2` are one id; `9007199254740992` and `9007199254740993`
are two), any other number by its spelling (`1.25` and `1.250` are two ids), a string as that string.
(One exception: a numeric id of 1024 characters or more is read, and echoed, as a string.)
This holds over HTTP, stdio and the Multi-EDT proxy, which forwards the cancellation to the EDT that
runs the call, under that client's own session there (not to an EDT that issues no sessions: there it
could reach another client's call). Over HTTP and the proxy a cancellation may also
arrive before its call (concurrent requests can overtake each other): the call then never starts, as
long as it follows within 10 s, fewer than 256 such cancellations are pending and its id is at most
1024 characters long; one the proxy stops
never reaches EDT and has no `get_mcp_history` row. Over stdio the bridge
forwards a cancellation for a request it has sent to EDT; a call cancelled while EDT is still being
attached (the first call on a cold connection waits up to 2 s for that) is dropped instead - never sent,
never answered. A cancellation takes effect only as a JSON-RPC 2.0 notification (`"jsonrpc":"2.0"`, no
`id`; an `id` that is `null` counts as none) on every transport. Any other message under a
`notifications/` method name has no effect: with `"jsonrpc":"2.0"` and an id it is a request for a method
that does not exist (`-32601`), otherwise an invalid request (`-32600`). A message that cannot be dispatched
gets the same answer on HTTP, stdio, direct IPC and the proxy: `-32700` for text that is not JSON (the reader is lenient: a bare word such as `hello` reads as a JSON string,
so it is JSON that is not an object and gets `-32600`), `-32600`
for JSON that is not a valid JSON-RPC 2.0 message - and for a request without an id (`tools/call`, `ping`,
`initialize`, any method that is not a notification): it is never run, because it could be neither answered
nor cancelled.
A tool call does not hold an HTTP request thread while it runs,
so EDT answers a cancellation, `ping` or `tools/list` even when every tool slot is busy. EDT runs at
most 8 tool calls at once over HTTP - any tool but the few with slots of their own (below), `get_edt_version` too. Up to 42 more wait for a slot, in
arrival order, and start as slots free; a cancellation or closing the session ends a waiting call before it
starts, and so does stopping the MCP server - which answers each of its calls: "not started" for one that
waited, "outcome unknown" for one whose operation was running. A call that gets no slot within 30 s, or finds 42 calls already waiting, is
answered with a tool error result that says it was not started - so retrying is safe, even for a tool that
writes - and lists what EDT is busy with. A call keeps its slot until its EDT operation returns and its
result is written - a cancelled one too, until the operation returns. A background job the operation
started keeps the slot as well, until the job ends: a tool that stopped waiting for its job and reported a
timeout (`clean_project`, for one) still occupies one of the 8 while that job runs.
The tools that inspect or end stuck work - `get_server_status`, `get_job_status`, `get_mcp_history`,
`cancel_job`, `edt_dialog` and `terminate_launch` - have 2 slots of their own, with 6 more calls waiting for
them, so they answer even when all 8 are held; the "not started" answer names them.
`list_projects` has 2 slots of its own, with 30 more calls waiting for them: it only reads the project
list, and it is how the Multi-EDT proxy sees the projects of an EDT whose 8 slots are all busy and routes
a call to it.
Over HTTP at most 104 tool calls have an answer outstanding at once - the running, the waiting, and those whose
"not started" or empty `202` is on its way; one past that is answered "not started" directly. If EDT
cannot deliver an answer at all (every delivery thread held by clients that do not read), it closes that
connection without a response instead of writing it from a thread that serves other requests.
The proxy answers a cancellation and `ping` at once too; its other requests, `tools/list` included,
share its [budget of backend requests](../proxy/README.md). A tool call past that budget is answered with a
tool error result that says the call was not sent, so retrying is safe.
The proxy waits 600 s for a forwarded call by default, so EDT's own 570 s answer arrives first; when a call
the proxy has sent gets no answer at all - or an EDT with an older plugin ends it without a result when
its MCP server stops - its error says the outcome is unknown and names the EDT and the `workspacePath` to pass to
`get_mcp_history`: check the project state before repeating a write. Closing the proxy session (`DELETE /mcp`) closes that client's
sessions on every EDT at once, which also ends its calls still waiting there for a slot.
While an EDT does not answer the proxy's project listing (it is busy or starting), the proxy refuses a call
that names only a project instead of guessing which EDT holds it: pass `workspacePath`, or retry shortly;
its `list_projects` names that EDT in `warnings` instead of leaving it out silently. The same holds, without
"retry shortly", for an EDT whose project list is incomplete for good - cut by the output size cap, or served by
a plugin too old to list its projects for routing: the error says which EDT and why, and `router_status` shows
the reason for each (`projectsUnknownReasons`).
Over HTTP (and so through the proxy) a call still running after 570 s gets an error result that says its
outcome is unknown; a call over stdio has no such deadline and no slot limit. Verify the state
of the project before repeating a tool that writes. `get_mcp_history` shows the call and a summary of how
it ended only if history recorded it.
See [destructive-operation consent](security.md#destructive-operation-consent).

## Multi-EDT Proxy

The proxy supports [client bearer authentication and separate tokens for each EDT](../proxy/README.md#client-and-backend-tokens).
Network listeners require a proxy token; use HTTPS through a reverse proxy or a VPN to encrypt LAN traffic.
An HTTPS reverse proxy must forward only `/mcp` (and optionally `/health`), never `/admin/` or a catch-all `/` route; see [proxy security](../proxy/README.md#security).

Running more than one EDT instance at once? [`edt-mcp-proxy`](../proxy/) is a standalone router that exposes a single, stable MCP endpoint on `:8764` and forwards each call to the right EDT-MCP instance by `projectName`, discovering live instances in the background. It ships as `edt-mcp-proxy-<version>.jar` alongside the plugin archive in every [release](https://github.com/DitriXNew/EDT-MCP/releases). See [proxy/README.md](../proxy/README.md) for setup, CLI options and configuration.

For duplicate project names, the proxy reports `workspacePath` in `list_projects` and
`router_status`; pass that exact value alongside `projectName` to select the intended
workspace. Backend ports and starting the proxy still require the documented setup;
automatic port fallback and automatic proxy startup are pending the migration and
distribution decisions described in the proxy README.

