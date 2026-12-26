# Stdio transport

The plugin includes a Java 17 bootstrap for MCP clients that communicate over stdin/stdout. It attaches to EDT over an authenticated local Unix-domain socket (UDS), with no TCP port or separate download. Existing HTTP clients continue to work.

## Set up a client

Install the plugin and open the intended workspace in EDT once. In **Window > Preferences > MCP Server > General**, clear **Enable MCP over HTTP** to select **Copy stdio .mcp.json**, then click it. This changes the copy mode immediately; Apply saves the switch and stops a running HTTP listener. Copying alone does not save it. On an EDT launched with `-Dedt.mcp.stdioOnly=true`, the button already selects stdio while HTTP is stopped. Merge the copied `mcpServers.edt` entry into your client's configuration. It contains explicit absolute paths for this EDT installation and workspace; the working directory is never used for discovery. The configuration contains no handshake secret or socket address.

Add `"-resultMode", "plaintext"` to the launcher arguments for full results in `content[0].text`, or `"-resultMode", "structured"` for structured JSON results with a short digest. Omit it to follow EDT's Plain text mode preference. The override belongs to this bridge, including reconnects; it does not change the host preference or another client.

The HTTP checkbox is on by default for existing installations. Its **MCP over HTTP** group holds all HTTP settings and controls and is hidden when unchecked. Re-enabling and applying starts HTTP only if **Automatically start** is selected; otherwise use **Start**. Neither action restarts EDT or stops IPC. Restore Defaults re-enables and reveals the group. Plain text mode and all other general preferences stay visible and apply independently of transport.

The single configuration button outside the group chooses stdio when the checkbox is off, or when this EDT was launched with `stdioOnly` and HTTP is not running; it chooses HTTP otherwise. The HTTP entry uses the live port (or pending port when stopped) and the saved token. **Copy URL** remains in the HTTP group. The always-visible **stdio: ready/unavailable** line uses the same IPC state as `get_server_status`; it reports listener availability, not a connected client. HTTP status and the stdio-launch note live inside the group. The status-bar icon considers both listeners, and its tooltip lists each transport.

`EDT_MCP_AUTO_START=true` explicitly overrides the HTTP-enabled and auto-start preferences for CI, including when the HTTP checkbox is off. `stdioOnly` still suppresses HTTP auto-start for that launch; users can start HTTP explicitly from the page.

On Windows the command uses EDT's stock `1cedtc.exe` launcher with `-startup`, an explicit `-vm`, and the EDT configuration area. Java comes from the running EDT installation and must be version 17 or newer. A read-only Program Files installation is supported: all extracted files are per-user. On Linux the copied command uses the running EDT's Java with `-jar`; EDT must already be open. Do not replace the selected Java with a `PATH` lookup.

On 2026-07-28, send one JSON-RPC message per line. Start with `server/discover` or
send a request directly. Include both fields below on every request.

```json
{"jsonrpc":"2.0","id":1,"method":"skills/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{}}}}
```

Discovery, tool listing, `skills/list`, `skills/get`, `resources/list` and reading
bundled skill files work before attachment. The offline resource list contains
only skills. A known tool call starts attachment. Once connected, repeat discovery
and listing to see the live workspace's capabilities, tools and guides. Stdio
advertises no modern tool-change subscription. Cancel an outstanding call with
`notifications/cancelled` and its request id.

On legacy revisions, `initialize` and `tools/list` return immediately from the bundled catalog without opening EDT. The catalog is generated from the same tool schemas as the plugin. Once attached, workspace enablement and disclosure become authoritative; `notifications/tools/list_changed` tells the client to fetch the live catalog.

## Optional host without a window

The copy button always produces the windowed configuration. To request headless startup, add the single argument `"-headless"` to the copied `args` array:

```diff
- "-data", "D:\\EDT-workspaces\\ERP"
+ "-data", "D:\\EDT-workspaces\\ERP", "-headless"
```

Selection is explicit; the bootstrap does not infer it from the desktop, environment or workspace. On a Windows cold start, `-headless` uses the same detached WMI mechanism and workspace startup mutex, launching `1cedtc.exe -application com.ditrix.edt.mcp.server.stdioHost -nosplash -data <workspace>` with `-Dedt.mcp.stdioOnly=true`. This host starts IPC and core EDT services without a workbench or HTTP listener. Linux clients can attach to a host started directly with that application; automatic startup remains Windows-only.

There is still one EDT per workspace. A headless client attaches to an existing windowed EDT and receives its full enabled tool set. A windowed client attaches to an existing headless host and receives that host's restricted set. No client starts a second EDT to change host kind, and no bootstrap closes the existing host. To switch back, remove `-headless`, close the current host normally (or wait for idle shutdown), then retry or open the workspace in EDT.

Before attachment, a headless client's generated catalog excludes `WINDOWED_ONLY` tools. After attachment, the actual host determines the rules. `get_server_status.hostKind` reports `WINDOWED` or `HEADLESS`. The explicit headless host ignores tool disabling, read-only presets and progressive disclosure. The optional [Workmate group](workmate-tools.md) still has to be turned on, keeps its exclusions and is blocked by restrictive launch presets. Its destructive-consent gate always answers ALLOW, with or without `EDT_MCP_DESTRUCTIVE_CONSENT`; preview/confirm and ordinary tool preconditions still apply. A headless client attached to windowed EDT follows every windowed gate. A windowed EDT without a workbench or shell, including during shutdown, still refuses unattended destructive operations.

The inventory is [HostToolCapabilities.java](../mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/tools/HostToolCapabilities.java). Each moved entry records real EDT 2026.2.2 evidence. `HEADLESS_DEGRADED` names a measured limitation or an outstanding runtime prerequisite. `WINDOWED_ONLY` names a mandatory window path. Autosort remains the user's setting; tools never change it.

`get_metadata_objects`, `get_metadata_details` and `list_modules` use core services with BM read transactions. Their unit tests exercise English and Cyrillic programmatic Names, language-code synonyms, and metadata TYPE aliases where accepted by the existing schema. Windowed dispatch and formatting stay the same. Lazy template and XDTO content retains its separate rollback transactions.

BSL AST reads, reference lookup, call hierarchy, native query validation, metadata writes and designer writes run on the headless caller through `ReadToolExecution`. BM reads and writes retain their transaction boundaries. In the windowed host the BSL reads of `get_module_structure`, `read_method_source`, `go_to_definition`, `get_outgoing_structures`, `list_subsystems`, `get_subsystem_content`, `get_method_call_hierarchy` and the `read_module_source` footer run on the caller too, at most three heavy parses at once; other windowed reads keep SWT `syncExec`. `get_symbol_info` uses its existing EMF fallback without an editor, returning the symbol, signature and parameters instead of editor hover documentation. `read_module_source` retains its optional windowed interception footer.

Native content assist still requires a viewer: the real viewer-free probe reaches `BslProposalProvider.createProposals:623 -> getDocEvent:7056 -> ITextViewer.getTextWidget`. Rendering and editor navigation have separate window requirements; their restrictions are unrelated to consent or tool preferences.

Headless database updates use core synchronization callbacks: confirmed restructuring is accepted, external changes follow `override/import/cancel`, and unknown platform questions fail with an actionable error. They never enter the application-update or restructure dialogs. A bounded caller reports an unknown outcome if the platform does not finish; inspect the database before retrying. Windowed update delegates and dialogs keep their existing behavior.

The stdio drivers share 22 windowed response pins through `tests/e2e/read_host_contracts.py`. With the base and extension fixtures imported, 18 responses match byte for byte. For `symbol-Calc` and `symbol-Вычисление`, both windowed hover pins (`stdio-read-windowed.json` and `stdio-read-windowed-ru.json`) include `source: editor`. Headless EDT returns `source: savedFile` and the EMF summary in `stdio-read-headless.json` in either language. The other differences are `source-full-Calc` and `source-range-Calc` (the optional interception footer). The Linux driver also checks real content from additional reads and confirmed English/Cyrillic writes by reading the exported files before another MCP call can repair them. Filesystem-wide module listing checks paths separately because traversal order is unspecified.

## Stopping the host on request

An idle timeout is not a control channel: a wrapper that has to release a workspace cannot wait 30 minutes, and killing the JVM leaves the workspace lock held and the model unsaved. A client can therefore ask for the same clean close the idle timer performs, with `notifications/host_shutdown` - a plugin extension to MCP, not a protocol method.

An initialized IPC client can send this notification without an `id`. The host answers immediately with `notifications/host_shutdown_accepted` when it will shut down, or `notifications/host_shutdown_refused` when it will not, and only then begins closing: the decision must reach the client before the teardown it describes. An `id` on the method makes it a request for a method that does not exist: it gets `-32601`, as any `notifications/` method with an id does, and starts nothing. An `"id": null` does not start a shutdown either; it is answered `refused`.

After `accepted` the host stops admitting new operations and waits for active tools and tracked background jobs to finish before closing the project contexts, saving the workspace and releasing its lock. Work that a *running* operation schedules for itself - the follow-up a tool posts after its own commit - is still admitted, or the operation would be left half-done. When cleanup ends, the host sends `notifications/host_shutdown_complete` with `params.success` to the requesting connection and then closes the transport. Repeated requests do not start another shutdown, and each is answered as accepted while the first one owns the completion.

Only the headless application arms the channel. The windowed IDE leaves it empty and answers `refused` - a client must never be able to close the user's IDE, and `refused` is a distinct answer precisely so that a wrapper never kills a host that answered it. The channel requires a live connection, so a client that has already disconnected cannot ask for anything; a wrapper may reserve a bounded kill only for a headless process it independently verified that it owns. Neither the endpoint record nor exit code 1 proves the host kind.

The sender is `com.ditrix.edt.mcp.server.ipc.HostShutdownClient` on the shipped runtime jar - the bootstrap already owns the framing and the handshake secret, so a shell script does not implement the protocol:

```text
java -cp <runtime jar named by the ABI-1 current pointer> \
     com.ditrix.edt.mcp.server.ipc.HostShutdownClient -data <workspace> [-timeout <seconds>]
```

The CLI treats the answer and the exit as two separate budgets: the decision arrives immediately, and the wait for the process exit then has the full `-timeout`. The exit codes are distinct on purpose:

- **`0`** - workspace cleanup was confirmed successful and the host process exited. On Linux, an exited process awaiting collection by its parent is also considered exited.
- **`1`** - accepted, but the process did not exit within the budget, or the state could not be determined. A failed full save also leaves the cleanup unconfirmed. A bounded force-kill requires independently verified ownership of a headless process; code 1 alone never authorizes it.
- **`2`** - nothing to stop: no live host is registered for the workspace.
- **`3`** - the host answered `refused`. It is still running deliberately, so a wrapper must **not** kill it.

Released hosts that do not implement the notification ignore it and return code 1 after the decision timeout, never `refused`. Slot exhaustion and rejected initialization can also return code 1 before any shutdown request. `-timeout` must be positive; zero is rejected before connecting. `-install` is accepted and ignored. Full workspace save counts as successful only when Eclipse reports OK. A warning, any other non-OK status, or an exception is logged and leaves shutdown unconfirmed, even if the process exits.

A stop that arrives while EDT is still starting its projects, for example right after an import, waits for that start to finish (at most 10 minutes) and then closes the projects and saves. On a large configuration this can outlast the default `-timeout`: the command returns 1, and the host exits on its own later.

A headless host exits cleanly after 30 minutes with no connected client and no running MCP tool or tracked background job, stopping project contexts and saving the workspace. Set the host JVM property `-Dedt.mcp.headlessIdleMinutes=<minutes>` to change the interval; `0` disables it. The timer restarts when the last client and last tool finish. A disconnected client's tool retains its lease until the operation actually finishes, even if its response waiter has detached. Windowed EDT continues to stay open until the user closes it.

The owner's ERP measurements motivate this option: about 1.3 GB less RAM and 38% less CPU. The measured opening difference was only 2–3 seconds; this mode does not promise faster opening.

The host and bootstrap have separate standard streams. EDT's log4j console appender writes to the host's stdout, never to the client's JSON-RPC stream. The WMI launch does not relay host output into the bootstrap; direct Linux launches must redirect the host's stdout/stderr to a log file. The bootstrap emits only JSON-RPC frames on stdout and diagnostics on stderr. Host failures retain their exception and stack trace in the EDT workspace log without opening an error dialog.

## First call and reconnect

The first `tools/call` attaches to an existing compatible EDT, waiting up to 2 s for connection setup before dispatching that invocation. It needs no preliminary retry when the connection is ready within that limit. A slow or unavailable connection returns an actionable error without queuing the invocation.

On Windows, when no live endpoint exists, the first call starts a normal EDT window and returns promptly with `StartupCoordinator.STARTING`: EDT is starting, retry the same call in about 15 seconds, and [nothing ran](clients.md#nothing-ran-or-the-outcome-is-unknown).

Retry explicitly after the interval. A cold workspace may need several attempts while EDT indexes projects or waits for a startup dialog. The startup mutex and durable claim prevent two racing clients from starting two EDTs for one workspace. An EDT started outside the bootstrap (by hand or by a script) is recognized by its `-data` argument while it is still starting, before it locks the workspace, and the call answers that EDT is already starting instead of launching another. If automatic startup is unavailable or blocked by Windows policy, ask the user to open that workspace in EDT, then retry.

Closing the client closes its bootstrap and leaves windowed EDT open. A headless host follows the idle policy above. A later client attaches to that EDT. Each connection keeps its own capabilities, request ids and response/notification sinks. A dropped connection never replays a tool invocation: how a call EDT was running then is answered, and what replaces an answer that does not fit the 16 MiB frame limit, are stated in [Request timeouts](clients.md#request-timeouts).

Windows automatic startup uses local WMI `Win32_Process.Create` with `CREATE_BREAKAWAY_FROM_JOB`. EDT runs outside the client's process tree and kill-on-close Job Object. There is no ordinary child-process fallback. This requires WMI access in the interactive user's session. EDT started this way suppresses HTTP auto-start for that launch without changing the saved preference. Attaching to an open EDT leaves its HTTP listener as configured.

WMI process listing and launch each have a 15-second budget, including reading provider output. A slow, hung
or denied process listing, or malformed/unreadable output, is an unknown running-process state. Automatic
startup stops without creating a launch claim or invoking WMI `Create`; the response includes the reason,
asks for the same call in about 15 seconds, and prohibits a manual launch until EDT's absence for this workspace
is confirmed. An unreadable startup claim or an unknown workspace-lock state uses the same wait/check advice
without listing processes or attempting a launch. No tool invocation ran. Only a successful listing with no
matching EDT permits automatic launch. This protects an EDT that has started but has not acquired the workspace lock.

After a successful empty listing, if the launch's PowerShell provider cannot be started or WMI `Create`
explicitly returns a nonzero result, the client is asked to open this workspace in EDT, then retry.
The explicit refusal carries `WMI Create failed: <ReturnValue>` and
provider exit code 64. Other nonzero exits carry the provider's exit code and sanitized diagnostics but do not
prove that no EDT was created. A launch timeout, unreadable or invalid response, missing process identity,
or other uncertain failure says EDT may already have started: retry the same call in about 15 seconds, and do
not start EDT manually until its absence for this workspace has been confirmed. No tool invocation ran.
The uncertain launch claim is retained; retries during its lease do not launch another EDT.
The bootstrap retains a launch-failure diagnostic for the advertised 15-second retry interval, then checks
startup again in the same client. A recent claim still prevents another launch. After an uncertain claim
expires, startup requires a free workspace lock and a successful process listing with no matching EDT;
an unknown listing still stops startup. A live endpoint can be attached even during the retry interval.
Failures never echo provider process rows, launch responses or command lines into client replies or logs. Listing
rows and launch PIDs use stdout; provider diagnostics use a separately drained stderr. Only fixed diagnostic
categories and numeric WMI ReturnValue/HRESULT codes are reported. Free-form errors, PowerShell source excerpts
and parser exception causes are discarded. At most 4 KiB of stderr is retained for classification; both pipes
are drained to EOF within the probe budget.

On a probe timeout or output-read failure, cleanup requests forced provider termination, waits up to one
additional second for exit, cancels both output readers, and joins their threads within one shared second. Cleanup
that cannot finish within these bounds logs a warning instead of waiting indefinitely. These cleanup bounds
are additional to the probe's 15-second budget. An already-open EDT with a compatible live IPC endpoint can
still be attached without WMI.
WMI here uses PowerShell's `[wmiclass]` type accelerator; installing the deprecated `wmic.exe` CLI is not a
remedy.

### Manual Windows failure checks

Use a disposable workspace and a test build. Inject failures at the PowerShell provider boundary in a debugger;
do not disable the machine's WMI service or change its policy just to simulate a failure. Keep listing and
launch injection separate so a failed listing does not accidentally stand in for a failed launch.

1. With EDT closed and WMI healthy, call a tool through stdio. One EDT starts; the response asks for a retry
   in about 15 seconds. Retry after startup and confirm the call attaches and succeeds.
2. Before WMI listing, inject a delay longer than 15 seconds, a nonzero exit, malformed listing output, or a
   pipe read failure. Expect the listing reason, retry of the same call in about 15 seconds, and a warning
   against manual launch until absence is confirmed. Verify no launch attempt, no new claim and no tool ran.
   Include an EDT already created but paused before its workspace lock; no second EDT may be started.
   Restore listing and retry; only a confirmed empty listing may launch EDT. Repeat with an unreadable
   startup claim or an unprobeable workspace lock: the same wait/check advice, with no listing or launch.
   Also emit process rows before a nonzero exit and include a command line/source excerpt in stderr. Verify
   the response and logs contain only the exit code and safe diagnostics, with no process rows or command lines.
3. With a successful empty listing, force WMI Create to return a nonzero ReturnValue. Expect exit 64, the
   ReturnValue diagnostic and advice to open this workspace. Verify that an unavailable PowerShell provider
   also uses this advice, while a generic nonzero provider exit uses the uncertain-outcome advice.
4. After an actual successful Create, delay or corrupt its PID response, or stop reporting its identity.
   Expect the uncertain-outcome text: EDT may already have started, retry in about 15 seconds, and confirm
   absence before any manual launch. Verify the claim remains and retries within its lease create no second
   EDT. Let the original EDT finish starting; retry and confirm attachment to that instance.
   Separately inject an uncertain response without creating EDT. In the same client, retry after 15 seconds:
   the recent claim must still prevent a launch. After its 180-second lease expires, restore a healthy empty
   listing and retry; startup must recover without restarting the MCP client. A failed listing or an EDT
   paused before acquiring its workspace lock must still prevent another launch.
5. For timeouts and broken pipes, verify that the provider has exited and both output readers have finished
   before cleanup returns when termination succeeds. If termination or drain cannot finish, verify warning
   output and bounded return (at most one extra second for each cleanup wait).
6. With an EDT already open on this workspace and its compatible IPC endpoint live, make WMI unavailable.
   The client must attach without invoking WMI. After each injected failure, verify no tool invocation ran
   and no duplicate EDT process was created.

## Shipping and private storage

Both bootstrap jars ship inside the plugin and are extracted atomically on plugin activation. The stable entry path is:

```text
%LOCALAPPDATA%\EDT-MCP\bootstrap\<install-path-hash>\edt-mcp-bootstrap.jar
```

On POSIX, the root is `$XDG_RUNTIME_DIR/edt-mcp`, or `$XDG_STATE_HOME/edt-mcp` (default `~/.local/state/edt-mcp`). The stable entry loads an immutable runtime through the atomic `current` pointer, which contains `<sha256>.jar`. This original layout is launcher ABI 1; the entry remains unchanged from v2.26.1. Compatible plugin updates advance `current`, retain its immediate predecessor through `previous`, and leave the client command unchanged. Re-extracting the same build preserves that predecessor. Cleanup removes only obsolete ABI 1 runtime names; other ABI namespaces are left alone.

Extraction publishes the runtime and `current` before checking the entry JAR. An unchanged entry is never replaced, so Windows clients holding the v2.26.1 entry can still load the new compatible runtime. Cleanup runs even if entry replacement fails. If replacement is required and Windows denies it, close stdio clients and restart EDT for this installation and workspace to retry extraction; this works for GUI, HTTP-enabled and headless launches. In the GUI, selecting and clicking **Copy stdio .mcp.json** also retries extraction, but **Copy HTTP config** does not.

Reserve `current-abi-N`, `previous-abi-N` and `abi-N-<sha256>.jar` for the first real incompatible launcher/runtime contract change. Such an upgrade must publish its own namespace before replacing the entry and preserve the preceding ABI for already loaded entries. Consumers must select the pointer understood by the installed launcher; never choose a pointer by lexicographic order or by the largest ABI number found on disk. This release uses `current` only.

Retaining the immediate predecessor covers a launcher paused across one runtime update, not one paused across several. Links and reparse points are refused through the private-storage checks. Cleanup failures are logged at debug level and retried on later extractions.

The same private root contains `ipc/` with one endpoint record per canonical workspace. Records hold a generation id, PID/start time, plugin/IPC versions, bootstrap discovery path and handshake secret. Never copy registry records into support logs. Directories are owner-only (Windows ACLs or POSIX `0700`); regular IPC files and POSIX sockets use `0600`. Symbolic links and directory reparse points are refused. Stale records are checked against PID and start time; shutdown removes only its own generation. Socket addresses remain inside the private registry directory.

IPC startup failure logs a warning and keeps HTTP available. `get_server_status` reports `transports.http` and `transports.ipc` without revealing the secret or socket path.

The status response always emits `transports`. Its output schema keeps the field optional: only `success` is required at the top level. When `transports` is present, both `http` and `ipc` are required.

## Limits

- Headless support is optional and restricted by the explicit tool inventory; mandatory workbench paths are refused.
- Automatic GUI startup is Windows-only. Linux supports attachment to an already running EDT host; macOS is unverified.
- Windows WMI policy, restricted filesystem tokens, modal startup dialogs or incompatible plugin/IPC versions can prevent readiness.
- UDS paths must fit within 100 UTF-8 bytes; there is no TCP fallback. Use a short private user directory if necessary.
- No transparent resume of interrupted calls. Agents must never automatically replay an uncertain write.
- User-owned settings remain the user's decision. Ask the user using only the EDT UI path supplied by the response; do not change preferences or consent on their behalf.
