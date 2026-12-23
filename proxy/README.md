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
list its projects for routing is running - pass `workspace` to select the EDT yourself.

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

A client that cannot read embedded resources connects to
`http://127.0.0.1:8764/mcp/plaintext` instead, as it would to the plugin: each result
arrives as text in `content[0].text` (JSON results keep `structuredContent` too), without
turning on the plugin's global Plain Text Mode. The proxy opens that client's sessions on
each EDT's `/mcp/plaintext`, and builds its own answers (`router_status`, `router_refresh`,
the merged `list_projects`) in the same shape. A session belongs to the path its
`initialize` came on and is unknown on the other path; any other path under `/mcp/` is
served as `/mcp`, as on the plugin.
An EDT with a plugin older than v2.26.1 has no `/mcp/plaintext` and serves that path as
`/mcp`, so its results reach a plain-text client structured; update the plugin in that EDT.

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
proxy; select an accessible `workspace` to list only that workspace.

## Security

All contexts reject foreign browser origins. A loopback listener requires a matching
`Host` with its port and a loopback name or literal. Non-browser callers can omit
`Origin`. POSTs including shutdown require `Content-Type: application/json`.
The CLI uses only loopback for status and shutdown and checks the proxy role first.

Upgrade the plugin and proxy together. When a token is configured, a fresh health
challenge requires an HMAC-SHA256 response bound to role, port and nonce before
the proxy sends backend credentials. The CLI checks a corresponding proxy proof
before using its token. Older token-protected peers without this feature fail closed.
Use separate high-entropy tokens and owner-only config files. File permission
warnings do not block startup. Discovery body reads have deadlines.

The proof authenticates a response on a separate HTTP exchange. It cannot stop
an active relay or a port changing hands between proof and use. Tokenless
backends trust every process that can bind the scanned ports. Cached tools can
remain visible after disconnect. Restrict the scan range and use a dedicated
account. Protect remote traffic with SSH or TLS.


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

- **Request body cap** - a `POST /mcp` body is capped, refused with `413` and read off exactly as
  EDT does it ([bounded request bodies](../docs/security.md); the proxy's `MirroredSourcesTest` keeps
  the two caps and the read-off the same), so an oversized or unbounded request cannot exhaust heap.
  What the proxy has to hold of a backend's answer is read under the same
  cap - `/health` and `initialize` included, so a port that answers them with more is not
  taken for a live EDT. A relayed answer is held up to it too (reading it may take twice that for a
  moment, and rewriting it for a client that opted out of `structuredContent` a few times that);
  what happens to one larger is said under "Other MCP methods" below.
- **Session cap** - the proxy tracks at most 10,000 concurrently open client sessions;
  at capacity it reclaims sessions idle for an hour and closes their backend sessions as a
  `DELETE /mcp` would, without waiting for any EDT. If still full,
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

### Stateless POSTs (2026-07-28)

Each POST goes to one EDT, including `server/discover`, `skills/list`, `skills/get`,
`resources/read` and `tools/list`. With several EDTs, send `Edt-Workspace` on
each request, using the exact workspace id in the ambiguity error. A tool call
can also select by a unique `arguments.projectName` or `project`, or supply
`arguments.workspace`. Conflicting workspace selectors fail. The proxy checks
the workspace and any named project again before sending a tool call.
Discovery, descriptors and results come from that EDT. There is no fan-out,
router tool injection or client session. Keep the same selector across calls
when instances have different capabilities.

Listener admission and backend endpoint proof still apply. The proxy passes
the version, method and name headers through for validation by the plugin.
A dropped response or proxy timeout can leave a write's outcome unknown.
Check EDT before retrying. Streaming replies use the backend timeout as well.

The session and routing rules below describe legacy clients.

### Discovery

On startup, and then every `--refresh` seconds, the proxy scans localhost ports in the
`--scan` range, probes `GET /health` on each, and calls `list_projects` on every live
backend to build the *project → backend* routing table. A backend whose `list_projects`
gets no answer - a timeout, a broken connection, a refused request (an HTTP failure or a
JSON-RPC error), a tool error such as `EDT did not start list_projects: ...` - stays
registered (it still serves unscoped calls and fan-out), but its projects are **unknown**, not
"none": `router_status` lists it under `unansweredBackends` until a later scan gets an answer,
and project-only routing is held back meanwhile (see the rules below); it keeps the `workspace`
it reported last. The projects of a backend whose list was cut by the output size cap
(`truncatedBackends`) or whose plugin gives no machine list (`unsupportedBackends`) are unknown as
well, and hold back project-only routing the same way; such a backend keeps no `workspace`, because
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
   response lacks is named in its `warnings` with the reason - `EDT at :<port> refused the project
   listing: <the EDT's own words>` when it answered with a refusal or a tool error,
   `EDT at :<port> did not answer the project listing: ...` when no answer came, or that its list was
   cut or its plugin is too old; when none answers, the call is a tool error carrying those lines. Each
   backend gets the short discovery timeout (10 s) here, so one frozen EDT does not hold up the others.
3. **Project-scoped call** — if the tool arguments contain `projectName` (or `project`),
   the call is routed to the backend that owns that project:
   - owned by exactly one backend → forwarded there - unless the projects of another live backend
     are unknown (see Discovery): it may hold a project of that name too, so the call is refused,
     not sent, and the error names that backend and why; pass `workspace`. Only when every such
     backend said nothing in time does the error add that repeating the call shortly may help;
   - owned by **more than one** backend → error naming the ports that hold the
     duplicate and their workspace ids; pass the chosen workspace explicitly;
   - **unknown** → the proxy rescans **once** immediately (the hot-plug path: the AI
     agent may have just started that EDT) and retries the lookup; if still unknown it
     returns an actionable error listing the live backends with their projects and
     suggesting a later retry or a `router_refresh` call. A proxy that is stopping rescans nothing: the call is
     told so, that it was not sent and that nothing ran.
4. **`workspace` supplied** — restricts routing to that exact workspace, with or
   without `projectName`. A missing workspace triggers one immediate rescan, then an
   actionable error (a stopping proxy answers as above). An invalid or blank selector is refused. A selector never falls
   back to another workspace. `list_projects` with this selector lists only that workspace. A
   backend that did not answer its last project listing is selected by the workspace it reported last.
   One whose list was cut or whose plugin gives no machine list cannot be selected by workspace at all:
   the workspace check before the send reads the workspace from that list, so shorten that EDT's project
   list or update its plugin. A check that meets such a list refuses the call - it is not sent.
5. **No project or workspace argument** — forwarded to the first live backend (ascending port
   order), a backend that did not answer its last project listing last. With zero live backends
   the call errors, naming the scan range.

Routed responses are forwarded **byte-for-byte** (except the existing structured-content
opt-out). Requests without `workspace` are also unchanged; the proxy consumes that
selector before sending a selected request to the backend. It verifies the workspace
in the same backend MCP session before forwarding, including after a stale-session
retry, so a replacement EDT on the same port cannot receive a call for another workspace.
The proxy maintains its own MCP sessions with each backend - one for its own requests
and one per client it routes there (see [Other MCP methods](#other-mcp-methods)); each is
opened lazily and re-opened transparently if the backend restarts - so clients
only ever see the proxy's own `Mcp-Session-Id`.

### Duplicate project names

`list_projects` shows a **Workspace** column, and each project in its JSON response
has `workspace` when the backend reports it. `router_status.backends` also carries
it, including for empty workspaces. Project rows name no project folder; the
proxy drops the `path` an older plugin still reports.

A workspace is named by an id that says nothing about where it lives: the last segment of
its folder, `~`, and the first eight hex digits of the SHA-256 of the folder's full
location exactly as EDT reports it, such as `ERP-task-1~8cc43195`. No spelling is
normalised: another spelling of the same folder is another id, which the proxy refuses
until the id is read again from `list_projects`. The plugin reports it; for
an older plugin that reports its folder as `workspacePath` instead, the proxy derives the
same id from that folder and never shows the folder itself.

The proxy adds an optional `workspace` string to backend tool schemas in
`tools/list`. Copy the id exactly from discovery. For example, these are distinct calls
through the same proxy:

```json
{"name":"get_configuration_properties","arguments":{"projectName":"ERP","workspace":"ERP-task-1~8cc43195"}}
{"name":"get_configuration_properties","arguments":{"projectName":"ERP","workspace":"ERP-task-2~4b9cfe89"}}
```

If both copies report the same workspace, routing remains ambiguous and the proxy
refuses the call. If an older plugin reports no workspace at all, update that
plugin before selecting it this way. A unique project name continues to work without
the additional argument - except while the projects of another live EDT are unknown (see
Discovery): then the call needs `workspace`.

### Other MCP methods

- `initialize` / `ping` — the proxy answers itself and issues its own session id. Its `initialize`
  sends the plugin's `instructions` text unchanged, and keeps the client's `protocolVersion` when the
  plugin supports it and otherwise answers the latest one.
- `tools/list` — prefers an authenticated backend supporting the machine project-list
  contract, and one that did not answer its last project listing last, with the two router
  tools injected. A rejected/unreachable donor is skipped;
  the next eligible backend is tried, then the last cached descriptors. With no cache
  and no eligible donor, authentication failures remain explicit in the response. A session that
  opted out of `structuredContent` gets the descriptors without `outputSchema`, as from the plugin.
  All clients get this one list, so the toolsets a client reveals with `enable_toolset` are revealed
  to every client of the proxy, and stay so until EDT restarts.
- `notifications/*` — accepted with `202`, mirroring the plugin; never shed by the overload check.
  Which of them take effect, and how a message that cannot be dispatched is answered, is EDT's rule,
  stated once in [request ids, cancellation and refusals](../docs/clients.md#request-timeouts): the
  proxy answers such a message itself, byte for byte as EDT does, and never forwards it. Which messages
  are refused before their `Mcp-Session-Id` is checked is EDT's rule too, stated in
  [sessions](../docs/security.md#security--trust-model).
  A `notifications/cancelled` is also forwarded to the backend that runs the named `tools/call`, with
  the client's own request id. What the client then gets, and what becomes of a cancellation that arrives
  before its `tools/call`, is EDT's rule in [request timeouts](../docs/clients.md#request-timeouts), and the
  proxy keeps it: such a call is never sent to a backend. Closing the session drops what it left waiting.
  The same holds for a call cancelled before the proxy has sent it - while its route, its backend session or
  the retry after a stale backend session is being resolved.
  A backend that issues no MCP session (a plugin older than session support) cannot tell the proxy's
  clients apart, so no cancellation is forwarded to it.
- Backend sessions: the proxy opens one backend session per client on each backend it routes that
  client to, so request ids - which only their client keeps unique - stay unique on the backend, and a
  cancellation can only reach a call of the client that sent it. `DELETE /mcp` closes the client's
  backend sessions too, before it answers - also one a call of that client still waits on, which is what
  takes a call out of EDT's wait queue. It tells every EDT at once and waits for them for at most 10 s
  on the request thread; at most 3 closes wait at once, and each also takes one of the requests the
  proxy serves on its own threads (below). Any answer of an EDT to its DELETE ends the wait for it - a refusal
  too, such as a `401` after its token changed - and so does a connection it refuses. The `200` comes before
  that in three cases: that wait is over; no wait was possible - that many closes already wait, or every one of
  those requests is taken - and it is answered at once; in these two its EDTs get the DELETE all the same, as
  below. Or the proxy is stopping, and then it sends no DELETE further. Nothing is waited for at an EDT where
  the client's backend session has no id yet - its handshake is under way, and the id it obtains is deleted once
  it ends, in one attempt - or that the proxy closed earlier as idle. So the `200`
  says the proxy closed the session, not that every EDT confirmed it. An EDT that has not taken the DELETE - it did
  not answer within 10 s, or closed the connection unanswered, as its HTTP server does when its queue
  is full - is sent it again, at most every 10 s, for up to 30 s from the first attempt: as long as EDT
  keeps a call waiting for a slot before it drops it. EDT counts that wait from when it admits the call,
  so a call it admitted before the first attempt can no longer start once that time is over; one whose
  request EDT had not yet read then - admitted later - can still wait, and start, after the proxy gave
  the DELETE up. That needs an EDT that takes no DELETE for that long while it still admits calls; the proxy
  accepts it rather than wait without a bound. An EDT that refuses the connection lost the session with
  its process. Past those 30 s the DELETE is given up and logged, and a proxy that stops sends none
  further; EDT then keeps that session (its sessions do not expire) until it restarts. The DELETE of a session no call went out on - a handshake that failed or
  was closed under way, an idle session closed to make room - is sent once. The forwarded cancellations
  leave the request threads
  through one pool of 4 threads, of which one EDT takes at most 2, with at most 256 waiting per EDT - so
  one slow EDT does not hold up the others; past that bound a cancellation is dropped and logged, and a
  dropped cancellation may be sent again. A request of the closed session that the proxy has not sent yet is
  answered `404` and never sent; no backend session is opened or reopened for it. The proxy's own
  traffic (discovery, `tools/list`, the `list_projects` fan-out) uses a session of its own.
- Concurrency: at most 28 calls wait on one EDT at once - tool calls and any other method routed to
  that EDT - each on a thread of that EDT's own, so a long call holds no request thread and the calls
  to one EDT never keep out those to another; with several EDTs, more calls run than the proxy has
  request threads. 28 is what each EDT's `list_projects` lane leaves: every such call checks the
  workspace with one, and so do the requests to every EDT and one scan, and the lane takes what the
  plugin's `LIST_PROJECTS_SLOTS + LIST_PROJECTS_QUEUE_LIMIT` allow (`MirroredSourcesTest` checks the sum).
  That sum counts the listings the proxy waits for: one it gives up on - a workspace check or a discovery
  poll past its 10 s, a fan-out's listing past the discovery poll's wait, any listing when the proxy stops - is
  cancelled at the EDT, and leaves its queue at once. Not covered: up to
  `LIST_PROJECTS_SLOTS` given-up listings that already run keep their slots until they return, and one whose
  cancellation was dropped, could not be sent or is still on its way, or that is not cancelled because its
  connection broke, keeps its place until the plugin's queue wait ends it;
  a call that finds the lane full meanwhile is refused by the EDT as not started, and says so.
  The proxy sends at most 3 requests to every EDT at once - `tools/list`, the `list_projects`
  fan-out, `router_refresh` - and one more waits up to 2 s for a place. An EDT gets the discovery poll's
  10 s to answer a listing; past it `tools/list` goes on to the next EDT, then to the last list the proxy got. The proxy serves at most
  28 requests on its own threads at once - those requests, the routing of each call (with the scan an
  unknown project calls for) up to its hand-over, the router tools, a close waiting for its EDTs - and the worker pool is 32, so
  the rest stay free for notifications and `ping` - a client that stalls while it sends a request holds a
  worker until the 120 s request read deadline (`sun.net.httpserver.maxReqTime`, the plugin's; an explicit
  `-D` wins) closes its connection. The token is checked only once the headers are read, so
  put a listener that other hosts reach behind a firewall or a TLS reverse proxy. The calls handed to their EDTs hold at most
  224 MiB of requests and answers at once (28 x 2 x 4 MiB: what 28 waiting requests held before
  each EDT had threads of its own); a call whose request does not fit is not sent, and an answer that
  does not fit is relayed as an answer larger than the body cap is. Past any of these bounds, and when more
  than 50 requests are in flight or queued, a `tools/call` is answered in
  [the one form every refused tool call gets](../docs/output-formats.md#error-contract) (HTTP `200`) saying the proxy did not send it
  (`McpWire.NOT_SENT`) and
  [nothing ran](../docs/clients.md#nothing-ran-or-the-outcome-is-unknown) (`McpWire.NOTHING_RAN_RETRY_IS_SAFE`),
  and naming the EDT whose calls are all taken; any other method gets
  `503` with `Retry-After: 2` and a JSON-RPC error that says why and that nothing ran
  (`McpWire.NOTHING_RAN`) - not that a call was not sent, nor that retrying is safe for a tool that writes - then
  when to retry (`McpWire.RETRY_SAME_CALL_IN`). A request that waits for a thread of its EDT when the proxy stops is
  answered with HTTP `200`, naming that EDT and saying the proxy is stopping: a `tools/call` in that one form, with
  `McpWire.NOT_SENT` and `McpWire.NOTHING_RAN_RETRY_IS_SAFE` and no time to retry in; any other method in a JSON-RPC
  error (`McpWire.ERROR_BACKEND_UNREACHABLE`) that says why and `McpWire.NOTHING_RAN`. A request that waits for a
  place among the requests to every EDT when the proxy stops, or comes for one once it stops, gets the same answer,
  naming no EDT. So does a request the proxy has no room for once it stops: it gets no `503` and no time to retry
  in. A backend keeps at most
  256 client sessions: past that, the least recently used idle one is closed, and its client simply
  opens a new one on its next request.
- Any other method — forwarded raw to the first live backend.

### Router tools

Two extra tools are injected into `tools/list` (both take no parameters):

- **`router_status`** — returns the proxy port, the live backends with their workspace ids and projects,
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
| `POST`/`DELETE /mcp/plaintext` | As `/mcp`, for a client that takes its results as text; its sessions are its own and its backend sessions are opened on each EDT's `/mcp/plaintext` |
| `POST /admin/shutdown` | Requires the proxy token when configured and an immediate loopback TCP peer: `200 {"status":"stopping"}` then graceful shutdown; authenticated non-loopback peers get `403`; other authenticated HTTP methods get `405`. Reverse proxies must never forward this path. This is the `stop` subcommand's target. |

## Zero-backend behaviour

The proxy **stays alive with zero backends** — it never exits just because no EDT is
running:

- `initialize` and `ping` keep working (the proxy answers them itself);
- `tools/list` serves the last cached backend list (with the router tools injected)
  or, with no cache yet, a minimal list containing only `router_status` and
  `router_refresh`;
- `tools/call list_projects` is refused in
  [the one form every refused tool call gets](../docs/output-formats.md#error-contract), saying so
  (`FanOut.MSG_NO_BACKENDS`);
- `router_status` reports 0 backends.

As soon as an EDT instance comes up in the scan range it is picked up by the periodic
refresh, by an explicit `router_refresh`, or by the on-miss rescan triggered by the
next project-scoped call.

If a backend fails **before** a call was handed to it (its handshake, the workspace check,
a refused connection), the proxy returns an error that names the EDT (`EDT at :<port>`), says what
failed and whether the proxy refreshed its list of EDTs, that the proxy did not send the call
(`McpWire.NOT_SENT`), and that [nothing ran](../docs/clients.md#nothing-ran-or-the-outcome-is-unknown)
(`McpWire.NOTHING_RAN_RETRY_IS_SAFE`). A timeout does not make the proxy rescan. A failure there once the proxy
is stopping is the stop's: the error says that the proxy is stopping and blames no EDT, and nothing is rescanned.
An EDT that refuses the
proxy's own session (`initialize`), at its session limit for one, did not stop responding: the error says
`EDT at :<port> refused the proxy's session: <the EDT's own words>`, without the advice those words give
their own client, then `McpWire.NOT_SENT` and `McpWire.NOTHING_RAN_RETRY_IS_SAFE`, and nothing is
rescanned. An EDT that answers the workspace check with a refusal is no workspace mismatch: the error
says `EDT at :<port> did not confirm its workspace: it refused the project listing: <the EDT's own words>`,
then that the proxy did not send the call (`McpWire.NOT_SENT`) and that nothing ran
(`McpWire.NOTHING_RAN_RETRY_IS_SAFE`), and nothing is rescanned. An answer there larger than the proxy can buffer
is said, then `McpWire.NOT_SENT` and `McpWire.NOTHING_RAN`, then to call that EDT directly. A request of another
method that fails before it is handed over, or that routing finds no EDT for, gets a JSON-RPC error that says why
and that nothing ran (`McpWire.NOTHING_RAN`) - not that the proxy did not send a call (`McpWire.NOT_SENT`), nor that
retrying is safe for a tool that writes, as it runs no tool; a stop names it a request. What to do follows where the
proxy knows it: routing that finds no EDT advises starting one, retrying in a while (`McpWire.RETRY_SAME_CALL_LATER`)
as the EDT may still be initializing, or calling `router_refresh`; an answer too large to buffer, calling that EDT
directly.

If it fails **after** the call was handed over - no answer within `--timeout`, the
connection breaking, the answer breaking off, the proxy stopping while it waits - the error says the
request was sent to that EDT and what happened, then that
[the outcome is unknown](../docs/clients.md#nothing-ran-or-the-outcome-is-unknown)
(`McpWire.OUTCOME_UNKNOWN_SEE_HISTORY`). The text names that EDT's workspace id to pass to
`get_mcp_history` - through the proxy, that tool goes to the EDT its
`workspace` selects - or, when the proxy does not know it, points to `router_status`. The
same holds for a backend that ends a call nobody cancelled with an empty `202` - a plugin older
than the one that answers such a call itself when its MCP server stops does so on a server
stop. A timeout alone does not make the proxy rescan (a busy EDT is not
a dead one), nor does a stop of the proxy; a broken connection does. Any other method that fails this
way runs no tool: it gets a JSON-RPC error that says the request was sent to that EDT and what happened, then
`McpWire.OUTCOME_UNKNOWN_NO_TOOL` - nothing of a tool that writes, and no `get_mcp_history`, which records only
tool calls.

The proxy holds a backend's answer before it writes any of it, up to the body cap - which is why a
break-off can still be answered in words. An answer larger than that is relayed under the length
its EDT gave it, so a client reads it whole or sees the connection close - never a cut answer that
looks complete; that one break-off the client is not told about in words is logged. A larger answer
without a length, and one larger than the proxy can rewrite for a client that opted out of
`structuredContent`, are not relayed: the error says the outcome is unknown, as above.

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
- **Fixed budgets.** The budgets under [Other MCP methods](#other-mcp-methods) - calls per EDT,
  requests to every EDT and on the proxy's own threads, bytes held by calls, the wait and the places of
  a close, and how long its DELETE is sent again - are constants, not settings.
- **Session DELETEs are best effort.** One given up, as [Other MCP methods](#other-mcp-methods)
  describes, leaves its session open on the EDT until the EDT restarts, and a request of that session
  EDT had not yet read may still run there.

## Development

Sources live under `proxy/src/main/java/com/ditrix/edt/mcp/proxy/`; the only
dependency is Gson. Unit tests and in-process integration tests (fake backends on
ephemeral ports — no EDT required) both run with:

```bash
mvn -f proxy/pom.xml clean verify
```

CI: [`.github/workflows/proxy.yml`](../.github/workflows/proxy.yml) builds and tests
the proxy on every change under `proxy/`, and to the plugin sources the proxy mirrors or is
sized against (the files `MirroredSourcesTest` reads), and uploads the fat jar as a build artifact.
