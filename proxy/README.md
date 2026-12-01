# EDT MCP Proxy

A standalone MCP proxy/router for [EDT MCP Server](../README.md) (issue
[#253](https://github.com/DitriXNew/EDT-MCP/issues/253)).

When you work on several 1C:EDT instances at once, each instance runs its own EDT-MCP
server on its own port (8765, 8766, ...). Instead of reconfiguring the AI client per
instance, point it at **one** endpoint — the proxy on port **8764** — and the proxy routes
every `tools/call` to the EDT instance that owns the requested project.

The proxy is a plain Java process (no Eclipse, no OSGi). It talks to EDT-MCP servers
over their normal `/mcp` endpoint using the same MCP Streamable HTTP wire contract.
Current plugins report their workspace identity in `list_projects(format=json)`.
In a mixed-version fleet, a call that names only a project is refused while an EDT whose plugin is too old to
list its projects for routing is running - pass `workspacePath` to select the EDT yourself.

Workspace routing and hot-plug are supported. Backend ports and proxy startup still
use the configuration below. Automatic port fallback and plugin-managed proxy
startup await an owner decision on migrating existing direct `:8765` clients and
installing/updating the separate proxy process with the p2 plugin. This release does
not yet provide the complete zero-configuration workflow proposed in #468.

## Quick start

Build (requires JDK 17+ and Maven; CI and releases build and test it on JDK 25, the JDK current EDT ships):

```bash
mvn -f proxy/pom.xml clean verify
```

This produces a self-contained fat jar `proxy/target/edt-mcp-proxy-0.1.0-SNAPSHOT.jar`.

Run:

```bash
java -jar edt-mcp-proxy.jar --port 8764 --scan 8765-8774
```

On startup the proxy logs one line to stdout:

```
edt-mcp-proxy listening on :8764, scanning 8765-8774
```

Then connect your MCP client (Claude, Copilot, Cursor, ...) to
`http://127.0.0.1:8764/mcp` — exactly as you would connect it to a single EDT-MCP
server, just a different port.

## CLI subcommands

Allure-style subcommands (a bare invocation with no subcommand — options only, or
none at all — is an alias for `serve`, for backward compatibility with the CLI before
subcommands existed):

```bash
java -jar edt-mcp-proxy.jar serve                 # server on :8764, scan 8765-8774 (foreground)
java -jar edt-mcp-proxy.jar serve --port 9000 --scan 8765-8780 --refresh 30 --timeout 600
java -jar edt-mcp-proxy.jar serve --bind 0.0.0.0  # requires configured client authentication
java -jar edt-mcp-proxy.jar serve --config C:\edt\proxy.properties

java -jar edt-mcp-proxy.jar status                # query a running proxy: live EDT backends,
java -jar edt-mcp-proxy.jar status --port 9000    #   project map, duplicates, scan range, last refresh

java -jar edt-mcp-proxy.jar stop                  # gracefully stop a running proxy
java -jar edt-mcp-proxy.jar --help | --version
```

- **`serve [options]`** — starts the proxy in the foreground (see [Configuration](#configuration)
  for every option). This is also the implicit behaviour of a bare invocation.
- **`status [--port N] [--config PATH]`** — a CLI *client*: probes the running proxy's `/health` and, when
  alive, its `router_status` tool (via a minimal MCP handshake), then prints a
  human-readable table of `port | projects`, followed by duplicate projects, the
  scan range and the last refresh time. Exits `0` when the proxy answered, `1` with an
  actionable message when it could not be reached (e.g. nothing is listening on that
  port yet).
- **`stop [--port N] [--config PATH]`** — asks the running proxy's admin endpoint (`POST
  /admin/shutdown`, loopback only — see [Security](#security)) to shut down gracefully.
  Exits `0` when accepted, `1` with an actionable message when the proxy could not be
  reached.
- **`--help`** — prints the full usage: every subcommand plus the complete `serve`
  option/environment-variable reference. **`--version`** — prints the proxy's version
  (read from the jar manifest's `Implementation-Version`, falling back to `dev` when
  absent, e.g. running from a development classpath).
- An unrecognised subcommand prints the usage and exits `2`.

`status` and `stop` resolve the port and proxy token from the same config file and
environment as `serve`; `--port` overrides the configured port. They do not need the
backend tokens or the environment variables containing those tokens. `status` closes
its temporary MCP session after reading the result.

## Configuration

| CLI flag         | Environment variable    | Config file key | Default     | Meaning                                    |
|------------------|-------------------------|------------------|-------------|--------------------------------------------|
| `--port N`       | `EDT_MCP_PROXY_PORT`    | `port`           | `8764`      | Port the proxy listens on                  |
| `--scan FROM-TO` | `EDT_MCP_PROXY_SCAN`    | `scan`           | `8765-8774` | Backend port scan range (inclusive)        |
| `--refresh N`    | `EDT_MCP_PROXY_REFRESH` | `refresh`        | `20`        | Periodic registry refresh interval, seconds |
| `--timeout N`    | `EDT_MCP_PROXY_TIMEOUT` | `timeout`        | `600`       | Timeout per forwarded call, seconds; keep it above EDT's own 570 s response deadline |
| `--bind HOST`    | `EDT_MCP_PROXY_HOST`    | `bind`           | *(unset)*   | Bind `HOST` instead of loopback only (e.g. `0.0.0.0`) - see [Security](#security) |

Precedence: **CLI flags &gt; environment variables &gt; config file &gt; defaults.**
`--help` prints usage and exits. An invalid value fails startup with an actionable
error message that names the source it came from (a CLI flag, an environment
variable, or `config file <name>: <key>`).

### Config file

A plain [`java.util.Properties`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/Properties.html)
file with the listener keys above and optional authentication keys:

```properties
# edt-mcp-proxy.properties
port=8764
scan=8765-8780
refresh=30
timeout=600
bind=0.0.0.0
authTokenEnv=PROXY_CLIENT_TOKEN
```

Point `serve` at it explicitly with `--config <path>`, or drop a file named
`edt-mcp-proxy.properties` next to the jar (`java -jar` resolves the jar's own
directory) and it is picked up automatically — no flag needed. The auto-discovered
file is entirely optional: if it is not there, the proxy just falls back to
environment variables and defaults. An explicitly named file (`--config`) that
cannot be found or read fails startup immediately, naming the path.

### Client and backend tokens

These are **independent credentials**:

- `authToken` or `authTokenEnv`: the token clients present to the proxy. The latter
  contains an environment variable **name**, not the token itself.
- `backend.<port>.token` or `backend.<port>.tokenEnv`: the token the proxy presents
  to the EDT instance on that local port. Each EDT can have a different token.
  Omit the entry only for an EDT that does not require authentication.
- `EDT_MCP_PROXY_AUTH_TOKEN`: an environment override for `authToken`/`authTokenEnv`.
  It is also used by `status` and `stop`.

Configure only one source per token. A configured empty token, missing environment
variable, malformed bearer value, or invalid backend credential key fails startup;
it never silently disables authentication. Proxy client tokens are ASCII bearer values
without whitespace (up to 4096 characters). Backend tokens follow EDT's normalization:
surrounding whitespace is trimmed; all printable ASCII punctuation (for example `@`
and `!`) and internal spaces are accepted. The normalized value must be non-empty and
at most 4096 characters. Non-ASCII and internal tab/control characters are rejected
because Java HttpClient serializes HTTP/1.1 headers as ASCII (replacing Latin-1 with
`?`) and the HTTP server rewrites tabs to spaces. These transport limits are narrower
than EDT's token validator: a token usable with another client may need to be changed
before using this proxy. Unsupported values are rejected at startup without exposing
the token. Use independently generated tokens with at least
32 random bytes for the proxy and each EDT. There are no CLI options containing tokens,
so they need not appear in process arguments or shell history.

Example configuration for two authenticated EDT instances:

```properties
port=8764
scan=8765-8774
bind=0.0.0.0
authTokenEnv=PROXY_CLIENT_TOKEN
backend.8765.tokenEnv=EDT_FIRST_TOKEN
backend.8766.tokenEnv=EDT_SECOND_TOKEN
```

Set those environment variables in the account/environment that starts the proxy,
then run `java -jar edt-mcp-proxy.jar serve --config <path>`. Literal `authToken`
and `backend.<port>.token` values in an access-restricted properties file are also
supported. Keep that file outside source control and shared folders. The checked-in
[example](edt-mcp-proxy.example.properties) contains variable names only.

A LAN client connects to `http://<proxy-host>:8764/mcp` and includes this header on
**every** request, including initialize, notifications and session deletion:

```http
Authorization: Bearer <proxy-token>
```

When migrating a client from a direct EDT connection on `:8765` to the proxy on
`:8764`, change **both the URL and the client token**. Use `authToken` (or the value
referenced by `authTokenEnv`), not `backend.8765.token`. A valid EDT token is not
automatically a valid proxy token; presenting it to the proxy returns `401` when
the configured credentials differ. Restart or reconnect the client after saving
its settings so existing sessions use the new endpoint and header.

All clients holding that token can access all discovered EDT tools. This is a shared
credential, not per-client accounts or project ACLs. Backend tokens are never sent
to clients. The client's Authorization header is never forwarded to an EDT; only
that port's configured token is used for discovery, handshake, retries and calls.
Unconfigured ports receive no token. `/health` probes receive no token either.

Tokens are loaded once at startup. To rotate a token or change an EDT's port, update
the configuration/environment and restart the proxy; update clients when rotating
the proxy token. A token rejected by an EDT yields an explicit authentication error
and `authenticationError` in that backend's `router_status` entry. If some selected
EDTs reject authentication, `list_projects` returns the available projects with
warnings identifying the rejected ports. JSON results include a `warnings` array
(also when JSON is delivered as plain text); Markdown begins with a partial-result
warning. A selected EDT that returns an empty project list still counts as a successful
response. If no usable project list is available, the call remains an error with the
authentication diagnostics. Other EDT instances remain directly routable through the
proxy; select an accessible `workspacePath` to list only that workspace.

## Security

**The proxy binds loopback (`127.0.0.1`) only by default**, mirroring the EDT-MCP plugin's own
default: the proxy forwards `tools/call` to EDT-MCP backends whose tool surface includes
arbitrary-BSL execution (`evaluate_expression`) and destructive operations, so it must not be
reachable from the network unless you explicitly opt in.

Setting `--bind HOST` (or `EDT_MCP_PROXY_HOST`) - e.g. `--bind 0.0.0.0` to listen on all
interfaces, or a specific interface address - opts into that exposure. A resolved
non-loopback address **requires a proxy client token**; startup refuses to open the
listener otherwise. Configuring any backend token also requires client authentication,
even on loopback, so protected EDT tools cannot be exposed through an unauthenticated
local proxy. A token-free loopback proxy remains compatible with token-free EDTs.

Authentication is checked before reading a request body or looking up its session,
on every `/mcp` method. Missing, wrong or duplicate Authorization headers return
`401` with a Bearer challenge. Token digests are compared in constant time. The
public `/health` endpoint reports only liveness, the proxy role and backend count.

**Bearer authentication does not encrypt HTTP.** For network traffic, use a TLS
reverse proxy or VPN, restrict the firewall to intended clients, and keep EDT ports
bound to loopback. When using a TLS reverse proxy, forward Authorization unchanged
and restrict the direct HTTP listener to that reverse proxy. **Allow only the exact
`/mcp` path (and optionally `/health`) through the reverse proxy. Do not forward
`/admin/` or any other path; do not proxy `/` as a catch-all.** The TCP peer seen by
this service is the reverse proxy, so a loopback upstream does not prove that the
original client is local. Native TLS and OAuth are not provided by this module.

Two further limits guard against resource exhaustion regardless of the bind address:

- **Request body cap** - a `POST /mcp` body over 4 MiB is rejected with `413` and never
  buffered, so an oversized or unbounded request cannot exhaust heap. The rest of such a body is
  read off and dropped first - up to 16 MiB, for at most 5 s - so the client finishes its upload,
  receives the `413` and keeps its connection; a longer or slower body is answered with
  `Connection: close`. What the proxy has to hold of a backend's answer is read under the same
  4 MiB cap - `/health` and `initialize` included, so a port that answers them with more is not
  taken for a live EDT.
- **Session cap** - the proxy tracks at most 10,000 concurrently open client sessions;
  `initialize` past that cap is refused with a JSON-RPC error asking idle sessions to be closed
  (`DELETE /mcp`) first.
- **Admin endpoint checks the immediate TCP peer** - `POST /admin/shutdown` (the `stop`
  subcommand's target) requires a loopback peer and the proxy token when configured.
  Direct non-loopback callers get `403`, and other HTTP methods get `405`.
  A reverse proxy connected through loopback satisfies that peer check: it **must
  exclude `/admin/` from forwarding**, even for clients with a valid MCP token.

The `status` and `stop` commands use the configured `bind` address, with the same
CLI (`--bind HOST`) > environment (`EDT_MCP_PROXY_HOST`) > file precedence as `serve`.
When no bind is specified, both the server and CLI follow the JVM's loopback-address
policy, including `java.net.preferIPv6Addresses`.
Wildcard IPv4/IPv6 binds use loopback in their own address family; concrete addresses
are used directly. All status requests, including session cleanup, use that one
resolved destination without HTTP redirects or an HTTP proxy. For a concrete
non-loopback bind, `stop` refuses before sending a request: use the service manager
or server console instead. No fallback to an unrelated loopback listener is made.
Backend HTTP connections also go directly to the configured local EDT ports, without
following redirects or using the JVM's default HTTP proxy selector.

## How routing works

### Discovery

On startup, and then every `--refresh` seconds, the proxy scans localhost ports in the
`--scan` range, probes `GET /health` on each, and calls `list_projects` on every live
backend to build the *project → backend* routing table. A backend whose `list_projects`
gets no answer - a timeout, a broken connection, a refused request (an HTTP failure or a
JSON-RPC error), a tool error such as "EDT is busy" - stays
registered (it still serves unscoped calls and fan-out), but its projects are **unknown**, not
"none": `router_status` lists it under `unansweredBackends` until a later scan gets an answer,
and project-only routing is held back meanwhile (see the rules below); it keeps the `workspacePath`
it reported last. The projects of a backend whose list was cut by the output size cap
(`truncatedBackends`) or whose plugin gives no machine list (`unsupportedBackends`) are unknown as
well, and hold back project-only routing the same way; such a backend keeps no `workspacePath`, because
the proxy reads the workspace from that same list. `router_status` says, per backend, why its
projects are unknown (`projectsUnknownReasons`). A live backend whose
`/health` probe times out, or answers `200` with a JSON object whose `status` is one EDT reports
while not ready (`starting`, `degraded`), stays registered with its projects unknown, as above. One
whose port stops taking connections, or answers `/health` otherwise - another HTTP status, a body
that is not such a JSON object, another `status`, a proxy - is dropped. One that refuses the
proxy's credentials is reported with its `authenticationError` and holds up nothing.

### Routing rules for `tools/call`

1. **`router_status` / `router_refresh`** — answered by the proxy itself (see below).
2. **`list_projects`** — fanned out to **all** live backends; the project arrays are
   merged into a single response (ordered by backend port). Every backend whose projects the
   response lacks is named in its `warnings` with the reason - `EDT at :<port> did not answer the
   project listing: ...` with the EDT's own words where it gave any, or that its list was cut or its
   plugin is too old; when none answers, the call is a tool error carrying those lines. A backend
   that did not answer its last listing is given the short discovery timeout here.
3. **Project-scoped call** — if the tool arguments contain `projectName` (or `project`),
   the call is routed to the backend that owns that project:
   - owned by exactly one backend → forwarded there - unless the projects of another live backend
     are unknown (see Discovery): it may hold a project of that name too, so the call is refused,
     not sent, and the error names that backend and why; pass `workspacePath`. Only when every such
     backend said nothing in time does the error add that repeating the call shortly may help;
   - owned by **more than one** backend → error naming the ports that hold the
     duplicate and their `workspacePath` values; pass the chosen workspace explicitly;
   - **unknown** → the proxy rescans **once** immediately (the hot-plug path: the AI
     agent may have just started that EDT) and retries the lookup; if still unknown it
     returns an actionable error listing the live backends with their projects and
     suggesting a retry in ~30 s or a `router_refresh` call.
4. **`workspacePath` supplied** — restricts routing to that exact workspace, with or
   without `projectName`. A missing workspace triggers one immediate rescan, then an
   actionable error. An invalid or blank selector is refused. A selector never falls
   back to another workspace. `list_projects` with this selector lists only that workspace. A
   backend that did not answer its last project listing is selected by the workspace it reported last.
   One whose list was cut or whose plugin gives no machine list cannot be selected by workspace at all:
   the workspace check before the send reads the workspace from that list, so shorten that EDT's project
   list or update its plugin. A check that meets such a list refuses the call - it is not sent.
5. **No project or workspace argument** — forwarded to the first live backend (ascending port
   order), a backend that did not answer its last project listing last. With zero live backends
   the call errors, naming the scan range.

Routed responses are forwarded **byte-for-byte** (except the existing structured-content
opt-out). Requests without `workspacePath` are also unchanged; the proxy consumes that
selector before sending a selected request to the backend. It verifies the workspace
in the same backend MCP session before forwarding, including after a stale-session
retry, so a replacement EDT on the same port cannot receive a call for another workspace.
The proxy maintains its own MCP sessions with each backend - one for its own requests
and one per client it routes there (see [Other MCP methods](#other-mcp-methods)); each is
opened lazily and re-opened transparently if the backend restarts - so clients
only ever see the proxy's own `Mcp-Session-Id`.

### Duplicate project names

`list_projects` shows a **Workspace** column, and each project in its JSON response
has `workspacePath` when the backend reports it. `router_status.backends` also carries
the path, including for empty workspaces. Project `path` continues to mean the project
location, which may be outside the workspace.

The proxy adds an optional `workspacePath` string to backend tool schemas in
`tools/list`. Copy the path exactly from discovery; no path normalization or directory
name guessing is applied. For example, these are distinct calls through the same proxy:

```json
{"name":"get_configuration_properties","arguments":{"projectName":"ERP","workspacePath":"C:\\Work\\ERP-task-1"}}
{"name":"get_configuration_properties","arguments":{"projectName":"ERP","workspacePath":"C:\\Work\\ERP-task-2"}}
```

If both copies report the same workspace, routing remains ambiguous and the proxy
refuses the call. If an older plugin does not report `workspacePath`, update that
plugin before selecting it this way. A unique project name continues to work without
the additional argument - except while the projects of another live EDT are unknown (see
Discovery): then the call needs `workspacePath`.

### Other MCP methods

- `initialize` / `ping` — the proxy answers itself and issues its own session id.
- `tools/list` — prefers an authenticated backend supporting the machine project-list
  contract, and one that did not answer its last project listing last, with the two router
  tools injected. A rejected/unreachable donor is skipped;
  the next eligible backend is tried, then the last cached descriptors. With no cache
  and no eligible donor, authentication failures remain explicit in the response.
- `notifications/*` — accepted with `202`, mirroring the plugin; never shed by the overload check.
  Each takes effect only as a JSON-RPC 2.0 notification (`"jsonrpc":"2.0"`, no `id`; an `id` that is
  `null` counts as none); anything else under a `notifications/` method name has no effect - a
  `notifications/cancelled` cancels nothing. One with `"jsonrpc":"2.0"` and a string or number `id` is a
  request for a method that does not exist and is answered `-32601` (`Method not found`) under that id, as
  EDT answers it; any other is answered as an invalid request (`-32600`).
- A message the proxy cannot dispatch, whatever its method, is answered by the proxy as EDT answers it and
  never forwarded: text that is not JSON with `-32700` (`Invalid JSON`); JSON that is not an object, a
  `jsonrpc` other than `"2.0"`, a method that is not a string, an `id` that is not a string, a number or
  `null`, `params` that are not an object, and a request method other than `notifications/*` without an
  `id`, with `-32600` (`Invalid JSON-RPC request`). The answer carries the message's `id` when that is a
  string or a number, else `"id":null`. A message that is not valid JSON-RPC 2.0 is refused before its
  `Mcp-Session-Id` is checked, as EDT refuses it; a request method without an `id` and a `notifications/*`
  method with one are valid messages and are refused only after that check.
  A `notifications/cancelled` is also forwarded to the backend that runs the named `tools/call`, with
  the client's own request id; if the cancellation wins over the result, the backend ends that call and
  its request ends with an empty `202`, otherwise the result is relayed as usual.
  A cancellation names its call by the request id exactly as the client wrote it, and every answer echoes
  that id unchanged: an integer that fits in 64 bits is compared by value (`100`, `100.0` and `1e2` are one
  id; `9007199254740992` and `9007199254740993` are two), any other number by its spelling (`1.25` and
  `1.250` are two ids), a string as that string. A cancellation that
  arrives before its `tools/call` (concurrent requests can overtake each other) is remembered for 10 s,
  at most 256 at a time and only for an id of at most 1024 characters: that call then ends at once with an
  empty `202` and is never sent to a backend. Closing the session drops what it left waiting.
  The same holds for a call cancelled before the proxy has sent it - while its route, its backend session or
  the retry after a stale backend session is being resolved.
  A backend that issues no MCP session (a plugin older than session support) cannot tell the proxy's
  clients apart, so no cancellation is forwarded to it.
- Backend sessions: the proxy opens one backend session per client on each backend it routes that
  client to, so request ids - which only their client keeps unique - stay unique on the backend, and a
  cancellation can only reach a call of the client that sent it. `DELETE /mcp` closes the client's
  backend sessions too, at once - also one a call of that client still waits on, which is what takes a
  call out of EDT's wait queue. Those DELETEs and the forwarded cancellations leave the request threads
  through one pool of 4 threads, of which one EDT takes at most 2, with at most 256 waiting per EDT - so
  one slow EDT does not hold up the others; past that bound a notification is dropped and logged, and a
  dropped cancellation may be sent again. A request of the closed session that the proxy has not sent yet is
  answered `404` and never sent; no backend session is opened or reopened for it. The proxy's own
  traffic (discovery, `tools/list`, the `list_projects` fan-out) uses a session of its own.
- Concurrency: at most 28 requests wait on backends at once - tool calls, the `list_projects` fan-out,
  `tools/list` and any other routed method (the worker pool is 32, and the rest stay free for
  notifications and `ping`). Past that, and when more than 50 requests are in flight or queued, a
  `tools/call` is answered with a tool error result (HTTP `200`, `isError`) saying the proxy did not
  forward it - nothing ran, so repeating it is safe even for a tool that writes; any other method gets
  `503` with `Retry-After: 2`. A backend keeps at most
  256 client sessions: past that, the least recently used idle one is closed, and its client simply
  opens a new one on its next request.
- Any other method — forwarded raw to the first live backend.

### Router tools

Two extra tools are injected into `tools/list` (both take no parameters):

- **`router_status`** — returns the proxy port, the live backends with their workspace paths and projects,
  detected duplicate project names, the backends whose projects cannot be routed and why
  (`unsupportedBackends`, `truncatedBackends`, `unansweredBackends`, and the reason for each port in
  `projectsUnknownReasons`), the last refresh timestamp, and
  the scan range.
- **`router_refresh`** — forces an immediate rescan, then returns the same status
  payload. Call it right after starting a new EDT instance to register it without
  waiting for the periodic refresh.

## Endpoints

| Endpoint               | Behaviour                                                            |
|------------------------|-----------------------------------------------------------------------------|
| `GET /health`          | `200` with `{"status":"ok","role":"proxy","backends":<live count>}`  |
| `POST /mcp`            | Requires the proxy token when configured; MCP Streamable HTTP with SSE `data:` frames and `Mcp-Session-Id` |
| `DELETE /mcp`          | Requires the same authentication as POST; closes the client's session on the proxy and, at once, the backend sessions opened for it |
| `POST /admin/shutdown` | Requires the proxy token when configured and an immediate loopback TCP peer: `200 {"status":"stopping"}` then graceful shutdown; authenticated non-loopback peers get `403`; other authenticated HTTP methods get `405`. Reverse proxies must never forward this path. This is the `stop` subcommand's target. |

## Zero-backend behaviour

The proxy **stays alive with zero backends** — it never exits just because no EDT is
running:

- `initialize` and `ping` keep working (the proxy answers them itself);
- `tools/list` serves the last cached backend list (with the router tools injected)
  or, with no cache yet, a minimal list containing only `router_status` and
  `router_refresh`;
- `tools/call list_projects` returns a `"No running EDT backends"` JSON-RPC error;
- `router_status` reports 0 backends.

As soon as an EDT instance comes up in the scan range it is picked up by the periodic
refresh, by an explicit `router_refresh`, or by the on-miss rescan triggered by the
next project-scoped call.

If a backend fails **before** a call was handed to it (its handshake, the workspace check,
a refused connection), the proxy returns an error of the form
`Backend at :<port> stopped responding (connection refused); the call was not sent, so nothing ran;
refreshed registry; retry.` - the parenthesis says what failed - simply retry the call. A timeout does
not make the proxy rescan, and then the text does not say `refreshed registry`. An EDT that answers
the workspace check with a refusal is no workspace mismatch: the error says `EDT at :<port> did not
confirm its workspace; the call was not sent, so nothing ran. The EDT answered: ...`, with the EDT's
own words, and nothing is rescanned.

If it fails **after** the call was handed over - no answer within `--timeout`, or the
connection breaking - the error says `The call was sent to the EDT at :<port> and its outcome
is unknown: ...`. The call may have run or may still be running: check the project state
before repeating a call that writes. The text names that EDT's `workspacePath` and says to
pass it to `get_mcp_history` - through the proxy, that tool goes to the EDT its
`workspacePath` selects - or, when the proxy does not know it, points to `router_status`. The
same holds for a backend that ends a call nobody cancelled with an empty `202` - a plugin older
than the one that answers such a call itself when its MCP server stops does so on a server
stop. A timeout alone does not make the proxy rescan (a busy EDT is not
a dead one); a broken connection does.

## Autostart

**Deliberately per-user, never a system-wide Windows service or a system `systemd`
unit:** a system-wide service runs as a single OS account for *everyone*, but the
proxy scans *that account's own* localhost ports for EDT instances — on a shared
host (e.g. an RDP terminal server with several developers logged in at once), each
user needs their *own* proxy bound to their *own* session, not one shared instance
fighting over port 8764. Both recipes below start the proxy under the invoking
user's own account, with no administrator/root privileges required.

### Windows (Task Scheduler, per-user)

Register a logon task for the *current* user (no admin rights needed) with
`schtasks`:

```powershell
schtasks /Create /SC ONLOGON /TN edt-mcp-proxy /RL LIMITED /TR "\"C:\Path\To\jdk-17\bin\javaw.exe\" -jar \"C:\Path\To\edt-mcp-proxy.jar\" serve --port 8764 --scan 8765-8774"
```

- `/SC ONLOGON` runs it every time this user logs on; `/RL LIMITED` runs it with
  the user's normal (non-elevated) rights, matching the proxy's own
  loopback-by-default posture.
- Use `javaw.exe` (not `java.exe`) so no console window lingers.
- Remove it with `schtasks /Delete /TN edt-mcp-proxy /F`.
- Equivalently, via the GUI: **Task Scheduler → Create Task…** → trigger **At log
  on** (current user) → action **Start a program** with `Program: javaw.exe`,
  `Arguments: -jar C:\Path\To\edt-mcp-proxy.jar serve --port 8764 --scan 8765-8774`.
- To stop the running instance from a script (e.g. before an update), use the CLI
  itself: `java -jar edt-mcp-proxy.jar stop`.

### Linux (`systemd --user`)

`~/.config/systemd/user/edt-mcp-proxy.service`:

```ini
[Unit]
Description=EDT MCP Proxy (router for EDT-MCP instances)
After=default.target

[Service]
ExecStart=/usr/bin/java -jar %h/edt-mcp-proxy/edt-mcp-proxy.jar serve --port 8764 --scan 8765-8774
ExecStop=/usr/bin/java -jar %h/edt-mcp-proxy/edt-mcp-proxy.jar stop
Restart=on-failure
RestartSec=5

[Install]
WantedBy=default.target
```

```bash
systemctl --user daemon-reload
systemctl --user enable --now edt-mcp-proxy
```

No `sudo` anywhere: `systemctl --user` manages units under the invoking user's own
session manager, so the proxy starts/stops with that user's login session — exactly
the per-user model the Windows recipe above gives you too. (If your distribution
does not start user services without an active login, enable lingering once with
`loginctl enable-linger $USER`.)

## Limitations (v1)

- **Duplicate project names require an explicit workspace.** The proxy refuses an
  ambiguous call and reports the available paths; the agent must ask which workspace
  the user intends. It never picks a duplicate by port order.
- **Single-machine discovery only.** Backends are found by a localhost port scan;
  there is no remote-backend support and no config-file backend list.
- **No lifecycle management.** The proxy never starts or stops EDT instances; the AI
  agent (or you) does that. The proxy only discovers what is already running.
- **One tool surface.** Tool names are not prefixed per backend; all backends are
  assumed to expose the same EDT-MCP tool set (`tools/list` uses an eligible donor,
  preferring one that supports the machine project-list contract).

## Development

Sources live under `proxy/src/main/java/com/ditrix/edt/mcp/proxy/`; the only
dependency is Gson. Unit tests and in-process integration tests (fake backends on
ephemeral ports — no EDT required) both run with:

```bash
mvn -f proxy/pom.xml clean verify
```

CI: [`.github/workflows/proxy.yml`](../.github/workflows/proxy.yml) builds and tests
the proxy on every change under `proxy/` and uploads the fat jar as a build artifact.
