# Connecting AI Assistants

## stdio

In EDT, open **Window > Preferences > MCP Server > General** and clear **Enable MCP over HTTP** to select **Copy stdio .mcp.json**, then click it. Apply if you also want to stop HTTP; copying alone does not save the checkbox. A stdio-only launch with HTTP stopped already selects this button. Merge the ready entry into your client's configuration. The bootstrap ships inside the plugin, uses explicit installation/workspace paths and EDT's Java, and connects locally without a TCP port.

On Windows, the first tool call opens a normal EDT window if necessary; closing the client leaves that windowed EDT running. Add the explicit `-headless` argument to request an optional host without a window on the next cold start. Its catalog excludes mandatory UI tools, and it saves and exits after 30 idle minutes by default. Existing hosts are shared regardless of client mode. Linux supports attachment to a running host. Windows automatic startup needs WMI access, short UDS paths are required, and interrupted calls are never replayed. See [stdio setup and limits](stdio.md). HTTP configuration below remains supported.

**What the headless host can do.** Everything except six tools that need a real window: `get_content_assist`, `open_editor`, `get_form_screenshot`, `get_form_layout_snapshot`, `get_template_screenshot` and `edt_dialog`. BSL analysis, metadata and form writes, rename, delete and database update all run without a window. `get_symbol_info` returns the signature and parameters without the editor hover documentation.

> [!WARNING]
> **stdio with `-headless` allows everything, by design.** Choosing this mode is the decision to allow every operation. There is no interaction on this host, so there is nothing to agree to, and no setting or safeguard limits it: per-tool disabling, read-only presets and the destructive-consent window do not apply. The only exception is the optional [Workmate group](workmate-tools.md): it stays off until you turn it on. Add `-headless` only for an agent you trust with the whole workspace.

Preview/confirm steps and tool preconditions still apply, and autosort stays your setting. A headless client that attaches to an already open windowed EDT follows the windowed rules.

## Server instructions

The `initialize` result of every transport carries the same `instructions` text: work on metadata and code only
through the tools, do not read or edit the project's files unless the user says so, and when the tools cannot do a
task, stop and offer the user an issue in this repository with the calls, answers and versions. It also names
`get_tool_guide` for a tool's full parameters. Whether a client shows it to the model depends on the client.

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
      "args": ["-y", "mcp-remote@0.18.3", "http://localhost:8765/mcp"]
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
to its end in EDT, so its outcome is unknown to the client: see [below](#nothing-ran-or-the-outcome-is-unknown)
before repeating it (`get_mcp_history` finds it by its `tool`).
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
A numeric id the JSON reader takes for a string - one of more than 1023 characters, or one of more than 20
digits whose leading digits are a multiple of 2^64, such as `184467440737095516160` - is refused as an
invalid request (`-32600`, under the id `null`), and so is a string id of the same form: the two could not be
told apart.
A request that repeats the id of another of the client's requests still under way is refused as an invalid
request too (`-32600`, `Duplicate outstanding request id`) - over stdio any request, over HTTP and the proxy a
`tools/call` of the same session - and never starts. The check comes before any refusal for load, except when two
requests with one id arrive together: then the second may meet a load refusal instead. The request that holds the id
goes on, and a cancellation of that id still reaches it. Once the transport that answers it has decided that answer -
over stdio, once the bridge writes it, so no answer to a repeat can come first - the id is free again there; through
the proxy, an EDT may still hold it after the proxy answered by itself (outcome
unknown) and refuses a reuse with `-32600` until that EDT decides.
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
answered with a tool error result that says it was not started and [nothing ran](#nothing-ran-or-the-outcome-is-unknown),
and lists what EDT is busy with. A call keeps its slot until its EDT operation returns and its
result is written - a cancelled one too, until the operation returns. A background job the operation
started keeps the slot as well, until the job ends: a tool that stopped waiting for its job and reported a
timeout (`clean_project`, for one) still occupies one of the 8 while that job runs.
The tools that inspect or end stuck work - `get_server_status`, `get_job_status`, `get_mcp_history`,
`get_bm_activity`, `cancel_job`, `edt_dialog` and `terminate_launch` - have 2 slots of their own, with 6 more calls waiting for
them, so they answer even when all 8 are held; the "not started" answer names them.
`list_projects` has 2 slots of its own, with 30 more calls waiting for them: it only reads the project
list, and it is how the Multi-EDT proxy sees the projects of an EDT whose 8 slots are all busy and routes
a call to it.
Over HTTP at most 104 tool calls have an answer outstanding at once - the running, the waiting, and those whose
"not started" or empty `202` is on its way; one past that is answered "not started" directly. There is a
delivery thread for each of those 104, so a client that does not read holds up no other
client's answer. If EDT cannot create a thread for an answer, it closes that connection without a response
instead of writing it from a thread that serves other requests. Over stdio what ends a call off its worker -
a cancellation, a UI signal, a call that could not be started - is delivered in turn on a thread of that
connection, and none is dropped: while 128 of them wait for a client that does not read, that connection starts no
new call. A call's result is not one of them: the call's own worker writes it, and waits while the client does not
read.
The proxy answers a cancellation and `ping` at once too. Its own rules are stated once, in its README: the
[budgets, and the answer to a call past one, and what closing a session ends](../proxy/README.md#other-mcp-methods),
[its `--timeout` against EDT's own deadline for an answer](../proxy/README.md#configuration), the answer to a call
[that fails before or after it was sent](../proxy/README.md#zero-backend-behaviour), and the calls it refuses
[while the projects of an EDT are unknown](../proxy/README.md#routing-rules-for-toolscall).
Over HTTP (and so through the proxy) a call still running after 570 s gets an error result that says its
outcome is unknown; a call over stdio has no such deadline and no slot limit, but the bridge keeps at most
128 requests of a client outstanding and refuses one more: a tool call with a tool error result that says
[nothing ran](#nothing-ran-or-the-outcome-is-unknown), any other request with a JSON-RPC error
(`McpConstants.ERROR_TOO_MANY_REQUESTS`). A cancelled call stops counting against that limit at once, while EDT
may still run it. Over stdio an answer that
does not fit the bridge's frame limit (`McpConstants.FRAME_LIMIT`) is replaced under the request's id - for a
tool call by a tool error result, or by a JSON-RPC error (`McpConstants.ERROR_INTERNAL`) when that result does not
fit, for any other request by that error; by that error under `"id":null` when the id leaves no room for it - by
one that says so (`McpConstants.ANSWER_EXCEEDS_FRAME_LIMIT`) and what became of the request: nothing ran if
it never reached EDT, the outcome is unknown if it did; a tool call too large to send to EDT is answered that
nothing ran (`McpConstants.NOT_SENT_TOO_LARGE`). The bridge leaves a request unanswered, and says so on
stderr, only when the answer cannot reach the client: its channel failed, or, while the bridge closes, it took
no frame for 2 s (`StdioBootstrap.CLIENT_STALL_MS`). A request EDT has when the connection to it drops is not sent again: its answer says
so (`McpConstants.DISCONNECTED_NOT_REPLAYED`) and that the outcome is unknown.
See [destructive-operation consent](security.md#destructive-operation-consent).

### Nothing ran, or the outcome is unknown

Where an answer says one of these, in words `McpConstants` owns (the proxy's `McpWire` keeps them equal,
under `MirroredSourcesTest`), it means:

- **Nothing ran** (`McpConstants.NOTHING_RAN`): the call never started. Where the answer adds that retrying is safe
  (`McpConstants.NOTHING_RAN_RETRY_IS_SAFE`), the same call can be repeated, even for a tool that writes.
- **The outcome is unknown** (`McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY`): the operation may still be running, may
  have finished or may have failed, and a write may already have committed. Verify the state of the project before
  repeating a tool that writes. `get_mcp_history` shows the call and how it ended only if history recorded it;
  through the proxy, pass it the `workspace` id the error names - or, when the proxy does not know that EDT's
  workspace yet, the one `router_status` shows for it once that EDT reports it.
- A request other than a tool call runs no tool: where its outcome is unknown - over the stdio bridge and through the
  proxy - its answer says what happened and then only that (`McpConstants.OUTCOME_UNKNOWN_NO_TOOL`), nothing of a
  tool that writes or of `get_mcp_history`.

## Multi-EDT Proxy

The proxy supports [client bearer authentication and separate tokens for each EDT](../proxy/README.md#client-and-backend-tokens).
Network listeners require a proxy token; use HTTPS through a reverse proxy or a VPN to encrypt LAN traffic.
An HTTPS reverse proxy must forward only `/mcp` (and optionally `/health`), never `/admin/` or a catch-all `/` route; see [proxy security](../proxy/README.md#security).

Running more than one EDT instance at once? [`edt-mcp-proxy`](../proxy/) is a standalone router that exposes a single, stable MCP endpoint on `:8764` and forwards each call to the right EDT-MCP instance by `projectName`, discovering live instances in the background. It ships as `edt-mcp-proxy-<version>.jar` alongside the plugin archive in every [release](https://github.com/DitriXNew/EDT-MCP/releases). See [proxy/README.md](../proxy/README.md) for setup, CLI options and configuration.

For duplicate project names, the proxy reports a `workspace` id in `list_projects` and
`router_status`; pass that exact value alongside `projectName` to select the intended
workspace. Backend ports and starting the proxy still require the documented setup;
automatic port fallback and automatic proxy startup are pending the migration and
distribution decisions described in the proxy README.

