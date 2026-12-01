/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolCallResult;
import com.ditrix.edt.mcp.server.utils.DaemonThreads;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Plain Java entry point loaded by 1cedtc -startup. No Eclipse, OSGi, HTTP or TCP. */
public final class StdioBootstrap implements AutoCloseable
{
    static final long ATTACH_WAIT_MS = 2000;
    @FunctionalInterface public interface RegistryProvider { EndpointRegistry open() throws IOException; }
    private final RegistryProvider registries;
    private final StartupCoordinator.Starter starter;
    /** The client's stdout: written by the request thread, the attach worker and the reply threads. */
    private final JsonFrames.Writer output;
    private final JsonObject catalog;
    private final boolean headless;
    private final Boolean plainTextMode;
    private final ScheduledExecutorService worker =
        Executors.newSingleThreadScheduledExecutor(DaemonThreads.named("edt-mcp-attach"));
    private final AtomicBoolean attaching = new AtomicBoolean();
    /** How many requests of this client may be outstanding at once: sent to EDT, or waiting for it to be attached. */
    private static final int MAX_OUTSTANDING = 128;
    private record Pending(JsonElement id, boolean toolCall, JsonFrames.Socket owner) { }
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    /** A tool call that arrived while no EDT was attached; see {@link #awaitAttach}. Its timeout is guarded by {@link #waiting}. */
    private static final class Waiting
    {
        final JsonObject request; final JsonElement id; final String told; final CompletableFuture<String> prepared;
        ScheduledFuture<?> timeout;
        Waiting(JsonObject request, JsonElement id, String told, CompletableFuture<String> prepared)
        { this.request = request; this.id = id; this.told = told; this.prepared = prepared; }
    }
    /**
     * The tool calls waiting for EDT to be attached, in arrival order. Its monitor guards every step that takes
     * a request to EDT - parking it, dropping it for a cancellation, sending it - so a request is in exactly one
     * place at a time, and requests reach EDT in the order they arrived.
     */
    private final java.util.ArrayDeque<Waiting> waiting = new java.util.ArrayDeque<>();
    /**
     * The timer of {@link #ATTACH_WAIT_MS}: it ends the wait of a parked call, and an attach whose listener does not
     * answer in that time. A cancelled timeout is dropped at once.
     */
    private final ScheduledThreadPoolExecutor attachTimeouts =
        DaemonThreads.timer(DaemonThreads.named("edt-mcp-attach-wait"), 10L);
    /** The attached EDT connection, or null while none is attached. */
    private final AtomicReference<JsonFrames.Socket> connection = new AtomicReference<>();
    /** What every answer of this bridge says when nothing reached EDT. */
    private static final String NO_TOOL_RAN = "No tool ran.";
    /** What every answer of this bridge says when a tool may have run: no blind retry is invited. */
    private static final String OUTCOME_UNKNOWN = "Outcome is unknown; a write may have committed. "
        + "Read back the state before deciding whether to retry.";
    private volatile String status = "EDT is connecting. Retry the same call in about 2 seconds. " + NO_TOOL_RAN;
    private volatile String launchFailure;
    private CompletableFuture<String> preparation;
    private JsonObject initialize;
    private boolean initialized;
    private volatile boolean closed;

    public StdioBootstrap(EndpointRegistry registry, StartupCoordinator.Starter starter, OutputStream output,
        JsonObject catalog)
    { this(() -> registry, starter, output, catalog); }

    public StdioBootstrap(RegistryProvider registries, StartupCoordinator.Starter starter, OutputStream output,
        JsonObject catalog)
    { this(registries, starter, output, catalog, false); }

    public StdioBootstrap(RegistryProvider registries, StartupCoordinator.Starter starter, OutputStream output,
        JsonObject catalog, boolean headless)
    { this(registries, starter, output, catalog, headless, null); }

    public StdioBootstrap(RegistryProvider registries, StartupCoordinator.Starter starter, OutputStream output,
        JsonObject catalog, boolean headless, Boolean plainTextMode)
    {
        this.registries = registries; this.starter = starter; this.output = new JsonFrames.Writer(output);
        this.catalog = catalog; this.headless = headless; this.plainTextMode = plainTextMode;
    }

    public static boolean headlessRequested(String[] args) { return java.util.Arrays.asList(args).contains("-headless"); }

    /** An omitted override follows the host preference; an explicit value belongs to this bridge. */
    public static Boolean plainTextMode(String[] args) throws IOException
    {
        for (int i = 0; i < args.length; i++)
        {
            if ("-resultMode".equals(args[i]))
            {
                if (i + 1 < args.length)
                {
                    if ("plaintext".equals(args[i + 1])) { return true; }
                    if ("structured".equals(args[i + 1])) { return false; }
                }
                throw new IOException("Set -resultMode to plaintext or structured in the stdio launcher arguments.");
            }
        }
        return null;
    }

    public static void main(String[] args)
    {
        try
        {
            Boolean deliveryMode = plainTextMode(args);
            Path install = explicitPath(args, "-install");
            String installFix = "Set -install to the EDT installation directory in .mcp.json.";
            try { install = install.toRealPath(); }
            catch (NoSuchFileException e)
            { throw new IOException(withAdvice("-install path does not exist: " + install, installFix), e); }
            catch (IOException e)
            { throw new IOException(withAdvice("Cannot access -install path " + install + ": " + e.getMessage(),
                "Check read access to -install and set it to the EDT installation directory in .mcp.json."), e); }
            if (!Files.isDirectory(install))
            { throw new IOException(withAdvice("-install is not a directory: " + install, installFix)); }
            Path workspace = explicitPath(args, "-data");
            try { WindowsEdtStarter.checkRuntime(install); }
            catch (WindowsEdtStarter.InstallationException e)
            { throw new IOException(withAdvice("Cannot use -install " + install + ": " + e.getMessage(), installFix), e); }
            Path configuration = optionalPath(args, "-configuration");
            JsonObject catalog;
            try (var resource = StdioBootstrap.class.getResourceAsStream("/bootstrap-catalog.json"))
            {
                if (resource == null) { throw new IOException("The plugin's generated bootstrap catalog is missing"); }
                catalog = JsonParser.parseString(new String(resource.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            }
            catch (IOException | RuntimeException e)
            { throw new IOException(withAdvice("Cannot load the bootstrap catalog: " + e.getMessage(), "Reinstall the EDT MCP plugin."), e); }
            RegistryProvider registries = () -> {
                Files.createDirectories(workspace);
                return new EndpointRegistry(EndpointRegistry.privateDirectory(EndpointRegistry.userDirectory().resolve("ipc")), workspace);
            };
            try (var bootstrap = new StdioBootstrap(registries, new WindowsEdtStarter(install, workspace, configuration, headlessRequested(args)),
                System.out, catalog, headlessRequested(args), deliveryMode))
            {
                try { bootstrap.serve(new BufferedInputStream(System.in)); }
                catch (IOException e)
                { throw new IOException(withAdvice("MCP stdio transport failed: " + e.getMessage(),
                    "Check the client's stdio connection and newline-delimited UTF-8 JSON-RPC frames."), e); }
            }
        }
        catch (Exception e) { System.err.println("EDT MCP bootstrap: " + e.getMessage()); System.exit(1); }
    }

    private static String withAdvice(String message, String advice)
    {
        String text = message.stripTrailing();
        return text + (text.endsWith(".") || text.endsWith("!") || text.endsWith("?") ? " " : ". ") + advice;
    }

    public static Path explicitPath(String[] args, String option) throws IOException
    {
        Path path = optionalPath(args, option);
        if (path == null) { throw new IOException("Explicit " + option + " is required in .mcp.json"); }
        return path;
    }

    private static Path optionalPath(String[] args, String option) throws IOException
    {
        for (int i = 0; i < args.length; i++)
        {
            if (args[i].equals(option))
            {
                if (i + 1 == args.length) { throw new IOException("Missing " + option + " value; set an absolute directory path in .mcp.json."); }
                Path path;
                try { path = Path.of(args[i + 1]); }
                catch (InvalidPathException e)
                { throw new IOException(withAdvice("Invalid " + option + " path: " + args[i + 1],
                    "Set a valid absolute directory path in .mcp.json."), e); }
                if (!path.isAbsolute())
                { throw new IOException(withAdvice(option + " must be an absolute path: " + path,
                    "Set an absolute directory path in .mcp.json.")); }
                return path;
            }
        }
        return null;
    }

    /**
     * Reads the client's frames until its stream ends. The thread that calls this is the bridge's one reader:
     * nothing it does may wait for EDT, or the frame behind a call - its cancellation - is not read in time.
     *
     * @param input the client's stdin
     * @throws IOException when the stream breaks or carries a malformed frame
     */
    public void serve(java.io.InputStream input) throws IOException
    {
        String frame;
        while ((frame = JsonFrames.read(input)) != null) { accept(frame); }
    }

    public void accept(String frame) throws IOException
    {
        // Read by the reader EDT uses: what EDT would refuse is answered here, as EDT would answer it, and never sent.
        JsonRpcRequest head = JsonRpcRequest.readValid(frame);
        if (head == null) { send(JsonRpcRequest.refusal(frame)); return; }
        // Answered here, the same whether or not EDT is attached: nothing is relayed for it. From here a message
        // without an id is a notification.
        String refused = head.answerBeforeDispatch();
        if (refused != null) { send(refused); return; }
        // The message itself is passed on; a frame the reader accepted is a JSON object.
        JsonObject request = JsonParser.parseString(frame).getAsJsonObject();
        JsonElement id = head.idToken();
        String method = head.getMethod();
        if (method.equals(McpConstants.METHOD_INITIALIZE))
        {
            if (initialize != null) { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_ALREADY_INITIALIZED)); return; }
            initialize = request.deepCopy();
            JsonObject result = catalog.getAsJsonObject("initialize").deepCopy();
            String version = head.getStringParam("protocolVersion");
            for (JsonElement supported : catalog.getAsJsonArray("versions"))
            { if (supported.getAsString().equals(version)) { result.addProperty("protocolVersion", version); } }
            send(JsonRpcResponse.resultEnvelope(id, result)); return;
        }
        if (method.equals(McpConstants.METHOD_INITIALIZED)) { initialized = initialize != null; return; }
        if (head.isNotification())
        {
            if (method.equals(McpConstants.METHOD_CANCELLED)) { relayCancellation(request); return; }
            JsonFrames.Socket current = connection.get();
            if (current != null) { relay(current, request.toString()); }
            return;
        }
        if (method.equals(McpConstants.METHOD_PING)) { send(JsonRpcResponse.resultEnvelope(id, new JsonObject())); return; }
        if (!initialized) { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_NOT_INITIALIZED)); return; }
        JsonFrames.Socket current = connection.get();
        if (current != null) { forwardInOrder(request, id, current); return; }
        if (method.equals(McpConstants.METHOD_TOOLS_LIST))
        {
            JsonObject result = catalog.getAsJsonObject("tools").deepCopy();
            if (headless) {
                JsonArray allowed = new JsonArray();
                for (JsonElement tool : result.getAsJsonArray("tools")) {
                    String name = tool.getAsJsonObject().get("name").getAsString();
                    JsonObject hosts = catalog.getAsJsonObject("hostCapabilities");
                    if (hosts != null && hosts.has(name) && !"WINDOWED_ONLY".equals(hosts.get(name).getAsString())) { allowed.add(tool); }
                }
                result.add("tools", allowed);
            }
            if (structuredOptOut())
            { for (JsonElement tool : result.getAsJsonArray("tools")) { tool.getAsJsonObject().remove("outputSchema"); } }
            send(JsonRpcResponse.resultEnvelope(id, result)); return;
        }
        if (!method.equals(McpConstants.METHOD_TOOLS_CALL))
        { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_NOT_ATTACHED, "EDT is not attached. Call a tool to start or attach EDT.")); return; }
        // Only a JSON string names a tool: the head's reading would print any other value as text.
        String name = head.getParams() != null && head.getParams().get("name") instanceof String ? head.getToolName() : null;
        if (name == null || name.isBlank())
        { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_PARAMS, "tools/call requires a nonblank name; use tools/list")); return; }
        boolean known = "debug_launch".equals(name);
        for (var tool : catalog.getAsJsonObject("tools").getAsJsonArray("tools"))
        { known |= tool.getAsJsonObject().get("name").getAsString().equals(name); }
        if (!known) { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_METHOD_NOT_FOUND, "Unknown tool; use tools/list")); return; }
        awaitAttach(request, id);
    }

    /**
     * Parks a tool call until EDT is attached, and returns: the thread that reads the client's stdin must stay
     * free for what follows - above all the cancellation of this very call. A parked call ends in exactly one
     * way, decided under the monitor of {@link #waiting}: cancelled (never sent, never answered), refused (the
     * attach failed, or took longer than {@link #ATTACH_WAIT_MS}), or sent to EDT under its bridge id.
     */
    private void awaitAttach(JsonObject request, JsonElement id) throws IOException
    {
        if (closed) { return; }
        CompletableFuture<String> prepared = prepareConnection();
        synchronized (waiting)
        {
            if (closed) { return; }
            JsonFrames.Socket current = connection.get();
            if (current != null) { forwardInOrder(request, id, current); return; }
            if (refusedOutstanding(id)) { return; }
            Waiting call = new Waiting(request, id, status, prepared);
            waiting.addLast(call);
            try { call.timeout = attachTimeouts.schedule(() -> settle(call), ATTACH_WAIT_MS, TimeUnit.MILLISECONDS); }
            catch (RuntimeException e) { settle(call); return; }
        }
        // The attach may have ended before the call was parked, and then found nothing to settle.
        if (prepared.isDone()) { settleWaiting(); }
    }

    /** Sends a request to the attached EDT, behind every call that waited for this connection. */
    private void forwardInOrder(JsonObject request, JsonElement id, JsonFrames.Socket current) throws IOException
    {
        synchronized (waiting) { settleWaiting(); forward(request, id, current); }
    }

    /** Ends the wait of every parked call, in arrival order. */
    private void settleWaiting()
    {
        synchronized (waiting) { while (!waiting.isEmpty()) { settle(waiting.peekFirst()); } }
    }

    /** Sends a parked call to the attached EDT, or refuses it when none is attached. */
    private void settle(Waiting call)
    {
        synchronized (waiting)
        {
            // Not parked any more: cancelled, or settled by the other of the attach's end and the timeout.
            if (!unpark(call)) { return; }
            JsonFrames.Socket current = connection.get();
            try
            {
                if (current != null) { forward(call.request, call.id, current); return; }
                String failure = launchFailure;
                // What the attach said when it ended; the status at the call's arrival while it has not.
                boolean said = call.prepared.isDone() && !call.prepared.isCompletedExceptionally();
                send(toolError(call.id, failure != null ? failure : said ? call.prepared.join() : call.told));
            }
            catch (IOException e) { /* The client channel is gone; no one is left to tell. */ }
        }
    }

    /**
     * {@code notifications/cancelled} names the client's request id. A call still parked for the attach is
     * dropped: never sent, never answered. One already sent is known to EDT under the {@code request-<UUID>}
     * key {@link #forward} gave it: the id is rewritten to that key and the pending entry retired, so the
     * cancelled request is never answered. Anything else names no outstanding request of this client.
     */
    private void relayCancellation(JsonObject notification)
    {
        JsonObject params = paramsOf(notification);
        if (params == null || !params.has(JsonRpcRequest.PARAM_REQUEST_ID)) { return; }
        // A JSON-RPC id is a string or a number; anything else names no request and is ignored here,
        // before canonicalization, so a malformed notification cannot stop the bridge.
        String clientId = WireIds.key(params.get(JsonRpcRequest.PARAM_REQUEST_ID));
        if (clientId == null) { return; }
        JsonFrames.Socket owner = null; String outgoing = null;
        synchronized (waiting)
        {
            Waiting parked = parked(clientId);
            if (parked != null) { unpark(parked); return; }
            // Still under the monitor: a parked call becomes a pending one under it, never in between the two looks.
            String key = sent(clientId);
            Pending call = key == null ? null : pending.remove(key);
            if (call != null)
            {
                JsonObject forwarded = notification.deepCopy();
                forwarded.getAsJsonObject(McpKeys.PARAMS).addProperty(JsonRpcRequest.PARAM_REQUEST_ID, key);
                outgoing = forwarded.toString(); owner = call.owner();
            }
        }
        if (outgoing != null) { relay(owner, outgoing); }
    }

    /**
     * Answers a request this client may not add to its outstanding ones - sent to EDT, or waiting for it: one
     * that repeats the id of another, or one too many. The caller holds {@link #waiting}.
     *
     * @return true when the request was answered with the refusal
     */
    private boolean refusedOutstanding(JsonElement id) throws IOException
    {
        String key = WireIds.key(id);
        if (parked(key) != null || sent(key) != null)
        { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, "Duplicate outstanding request id")); return true; }
        if (pending.size() + waiting.size() >= MAX_OUTSTANDING)
        { send(JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_TOO_MANY_REQUESTS, "Too many outstanding EDT requests")); return true; }
        return false;
    }

    /** @return the parked call with this key of the client's id, or null; the caller holds {@link #waiting} */
    private Waiting parked(String clientKey)
    {
        for (Waiting call : waiting) { if (clientKey.equals(WireIds.key(call.id))) { return call; } }
        return null;
    }

    /** @return the bridge's key of the request sent to EDT under this key of the client's id, or null */
    private String sent(String clientKey)
    {
        for (var entry : pending.entrySet()) { if (clientKey.equals(WireIds.key(entry.getValue().id()))) { return entry.getKey(); } }
        return null;
    }

    /**
     * Sends a request to EDT under an id of the bridge's own; the caller holds {@link #waiting}. One that cannot be
     * framed with that id is not sent and is answered here under the client's id; that says nothing of the socket.
     */
    private void forward(JsonObject request, JsonElement id, JsonFrames.Socket current) throws IOException
    {
        if (refusedOutstanding(id)) { return; }
        // EDT is given an id of the bridge's own: the answer comes back under it and is matched to the client's
        // id here, whatever that id is and whichever of the bridge's connections asked.
        String key = "request-" + UUID.randomUUID();
        JsonObject forwarded = request.deepCopy(); forwarded.addProperty(McpKeys.ID, key);
        String frame = forwarded.toString();
        boolean toolCall = McpConstants.METHOD_TOOLS_CALL.equals(request.get(McpKeys.METHOD).getAsString());
        if (!framable(frame))
        {
            answerInstead(toolCall ? toolError(id, NOT_SENT_TOO_LARGE)
                : JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST));
            return;
        }
        pending.put(key, new Pending(id.deepCopy(), toolCall, current));
        if (connection.get() != current) { disconnected(current); return; }
        writeOrDisconnect(current, frame);
    }

    /** What a tool call that is too large to send to EDT under the bridge's own id is told. */
    private static final String NOT_SENT_TOO_LARGE = "The bridge could not send this call to EDT: with the bridge's "
        + "own request id its frame exceeds 16 MiB. It was not sent. " + NO_TOOL_RAN + " Send less data in one call.";

    /** What a client is told when EDT's answer to its request is too large to pass on. */
    private static final String ANSWER_TOO_LARGE = "EDT answered this request, but its answer exceeds the 16 MiB "
        + "frame limit once it carries this request's id, so it was not passed on.";

    /**
     * Sends the answer that replaces one that cannot be framed. When it cannot be framed either - the request's id
     * alone is too large - the request stays unanswered, and stderr says so once: the client's id is not quoted.
     */
    private void answerInstead(String replacement) throws IOException
    {
        if (framable(replacement)) { send(replacement); return; }
        System.err.println("EDT MCP bridge: a request stays unanswered: its id alone is too large for a frame, so "
            + "not even an error can be sent under it.");
    }

    private synchronized CompletableFuture<String> prepareConnection()
    {
        if (attaching.compareAndSet(false, true))
        {
            preparation = new CompletableFuture<>();
            CompletableFuture<String> ready = preparation;
            // Whatever the attach comes to, the calls parked for it are settled then.
            ready.whenComplete((told, failure) -> settleWaiting());
            worker.execute(() -> attachOrStart(ready));
        }
        return preparation;
    }

    /** Whether the client declined structuredContent; the catalog cannot promise an opted-out channel. */
    private boolean structuredOptOut()
    {
        JsonObject params = paramsOf(initialize);
        return !ClientCapabilities.from(params != null ? params.get("capabilities") : null).allowsStructuredContent();
    }

    private static boolean isString(JsonElement value)
    { return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(); }

    /** @return the message's {@code params} when it is an object, else null */
    private static JsonObject paramsOf(JsonObject message)
    {
        JsonElement params = message.get(McpKeys.PARAMS);
        return params != null && params.isJsonObject() ? params.getAsJsonObject() : null;
    }

    /** Writes a frame to EDT; a socket that refuses it is dropped as disconnected. */
    private void writeOrDisconnect(JsonFrames.Socket socket, String frame)
    {
        try { socket.write(frame); }
        catch (IOException e) { disconnected(socket); }
    }

    /** Writes a notification to EDT. One that cannot be {@link #framable framed} is not sent. */
    private void relay(JsonFrames.Socket socket, String notification)
    {
        if (framable(notification)) { writeOrDisconnect(socket, notification); }
    }

    /**
     * Whether a message fits a frame. One that does not is refused by the encoder before anything is written: that
     * says nothing of the socket, so it is never taken for a disconnect. Framing it into nothing asks
     * {@link JsonFrames}' own rule.
     */
    private static boolean framable(String message)
    {
        try { JsonFrames.write(OutputStream.nullOutputStream(), message); return true; }
        catch (IOException e) { return false; }
    }

    /**
     * Takes a call out of the parked ones and drops its timeout; the caller holds {@link #waiting}.
     *
     * @return false when it was not parked any more
     */
    private boolean unpark(Waiting call)
    {
        if (!waiting.remove(call)) { return false; }
        if (call.timeout != null) { call.timeout.cancel(false); }
        return true;
    }

    private void attachOrStart(CompletableFuture<String> prepared)
    {
        AtomicBoolean launching = new AtomicBoolean();
        try
        {
            var registry = registries.open();
            var endpoint = registry.read();
            if (endpoint == null || !EndpointRegistry.live(endpoint))
            {
                if (launchFailure != null) { status = launchFailure; return; }
                if (!starter.supportsStartup())
                { status = StartupCoordinator.OPEN_WORKSPACE; return; }
                status = new StartupCoordinator(registry, starter).ensureStarted(() -> {
                    launching.set(true);
                    status = StartupCoordinator.STARTING;
                    prepared.complete(status);
                });
                return;
            }
            if (!EndpointRegistry.workspaceKey(Path.of(endpoint.workspace())).equals(EndpointRegistry.workspaceKey(registry.workspace())))
            { throw new IOException("EDT endpoint workspace identity does not match"); }
            JsonFrames.Socket socket = new JsonFrames.Socket(SocketChannel.open(StandardProtocolFamily.UNIX));
            // A wedged listener must not hang the client's bootstrap or leak attach workers.
            AtomicBoolean ready = new AtomicBoolean();
            ScheduledFuture<?> timeout;
            try
            {
                // The timer and the attach decide once who wins: a socket the attach is publishing is never closed.
                timeout = attachTimeouts.schedule(() -> { if (ready.compareAndSet(false, true)) { try { socket.close(); } catch (IOException ignored) { /* Best effort: the attach path reports the failure. */ } } },
                    ATTACH_WAIT_MS, TimeUnit.MILLISECONDS);
            }
            catch (RuntimeException e) { socket.close(); throw e; }
            try
            {
                // Connect on the channel before constructing any stream wrapper.
                connect(socket, endpoint);
                JsonObject replay = initialize.deepCopy();
                replay.addProperty(McpKeys.ID, "bootstrap-" + UUID.randomUUID());
                socket.write(replay.toString());
                var response = JsonParser.parseString(socket.read()).getAsJsonObject();
                if (!response.has(McpKeys.RESULT)) { throw new IOException("EDT rejected initialize"); }
                socket.write(JsonRpcResponse.notification(McpConstants.METHOD_INITIALIZED, null));
                if (!ready.compareAndSet(false, true))
                { throw new IOException("EDT did not complete the attach within " + ATTACH_WAIT_MS + " ms"); }
                timeout.cancel(false);
                // Publishing the socket and closing the bridge are decided under one monitor: a bridge that was
                // closed never gets a connection, and one that gets it is closed with it. A connection another
                // attach published meanwhile stays the one: this socket is closed, not put over it.
                synchronized (waiting)
                {
                    if (closed || connection.get() != null) { socket.close(); return; }
                    connection.set(socket);
                }
                launchFailure = null;
                DaemonThreads.named("edt-mcp-replies").newThread(() -> receive(socket)).start();
                send(JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null));
            }
            catch (Exception e) { timeout.cancel(false); socket.close(); throw e; }
        }
        catch (Exception e)
        {
            status = withAdvice("EDT connection/start failed: " + e.getMessage(), headless
                ? "Ask the user to inspect the EDT workspace log, then retry the same call. " + NO_TOOL_RAN
                : "Ask the user to check the EDT window, then retry the same call. " + NO_TOOL_RAN);
            if (launching.get()) { launchFailure = status; }
        }
        finally { prepared.complete(status); attaching.set(false); }
    }

    private void connect(JsonFrames.Socket socket, EndpointRegistry.Endpoint endpoint) throws IOException
    { socket.connect(UnixDomainSocketAddress.of(endpoint.socket())); IpcHandshake.client(socket, endpoint, plainTextMode); }

    private void receive(JsonFrames.Socket socket)
    {
        try
        {
            String frame;
            while ((frame = socket.read()) != null)
            {
                JsonObject value = JsonParser.parseString(frame).getAsJsonObject();
                Pending call = null;
                if (value.has(McpKeys.ID))
                {
                    // Only the bridge's own string keys name a request of this client: an answer under any other
                    // id - "id":null for a message EDT could not read - answers none of them.
                    JsonElement key = value.get(McpKeys.ID);
                    call = isString(key) ? pending.remove(key.getAsString()) : null;
                    if (call == null || call.owner() != socket) { continue; }
                    value.add(McpKeys.ID, call.id());
                }
                String answer = value.toString();
                // An answer that cannot be framed for the client says nothing of EDT's socket: the request it answers
                // is told so instead - or, when even that cannot be framed, stays unanswered - and a notification is
                // dropped.
                if (framable(answer)) { send(answer); }
                else if (call != null)
                {
                    answerInstead(call.toolCall() ? toolError(call.id(), ANSWER_TOO_LARGE + " " + OUTCOME_UNKNOWN)
                        : JsonRpcResponse.errorEnvelope(call.id(), McpConstants.ERROR_INTERNAL, ANSWER_TOO_LARGE));
                }
            }
        }
        catch (Exception e) { /* Disconnect reports the uncertain outcome once per outstanding request. */ }
        finally { disconnected(socket); }
    }

    private synchronized void disconnected(JsonFrames.Socket socket)
    {
        if (connection.compareAndSet(socket, null))
        {
            status = "EDT disconnected. Retry a read to reconnect. This call has not executed.";
        }
        try { socket.close(); } catch (IOException ignored) { /* The socket is being discarded either way. */ }
        pending.forEach((key, call) -> {
            if (call.owner() == socket && pending.remove(key, call))
            {
                try
                {
                    String message = "EDT disconnected during the request. " + OUTCOME_UNKNOWN
                        + " The bootstrap has not replayed the call.";
                    send(call.toolCall() ? toolError(call.id(), message) : JsonRpcResponse.errorEnvelope(call.id(), McpConstants.ERROR_NOT_ATTACHED, "EDT disconnected; reconnect and retry this request."));
                }
                catch (IOException ignored) { /* The client channel is gone; no one is left to tell. */ }
            }
        });
    }

    private void send(String json) throws IOException { output.write(json); }
    public static String toolError(JsonElement id, String message)
    {
        // The refusal payload in the text channel, flagged as an error and capped like every tool error text.
        return JsonRpcResponse.resultEnvelope(id, GsonProvider.get().toJsonTree(ToolCallResult.errorText(ToolResult.error(message).toJson())));
    }
    @Override public void close()
    {
        JsonFrames.Socket current;
        // Under the monitor that decides where a request goes: from here nothing parked is sent or answered -
        // the client is gone - and a socket the attach brings later is closed, not used.
        synchronized (waiting)
        {
            closed = true;
            while (!waiting.isEmpty()) { unpark(waiting.peekFirst()); }
            current = connection.get();
        }
        worker.shutdownNow();
        attachTimeouts.shutdownNow();
        if (current != null) { disconnected(current); }
    }
}
