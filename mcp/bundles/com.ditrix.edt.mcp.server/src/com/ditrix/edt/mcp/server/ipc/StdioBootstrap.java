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
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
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
    /** The client's stdout: written by the request thread, the reply threads, the attach and {@link #answering}; see {@link #serve}. */
    private final JsonFrames.Writer output;
    private final JsonObject catalog;
    private final boolean headless;
    private final Boolean plainTextMode;
    private final LongSupplier nanoTime;
    /**
     * The attach threads: one for the attach that holds {@link #attaching}, and one for an attach that published its
     * connection, gave {@link #attaching} up and writes {@code tools/list_changed} - {@link #announcing} lets no more
     * than one wait for the client. Another attach past {@link #attaching} writes nothing and ends at once, without
     * waiting for anything; an attach submitted meanwhile waits for it in the queue of one: a queued attach holds
     * {@link #attaching} from its submission, and only a running attach gives it up, so no second one is submitted
     * while it waits.
     */
    private static final int ATTACH_THREADS = 2;
    /**
     * Runs the attaches, one at a time by {@link #attaching}; see {@link #ATTACH_THREADS}. An attach that published
     * its connection gives up {@link #attaching} before it writes {@code tools/list_changed}, so a client slow to take
     * that notification holds up that thread and never the next attach.
     */
    private final ExecutorService worker = DaemonThreads.pool(ATTACH_THREADS, new ArrayBlockingQueue<>(1),
        DaemonThreads.IDLE_THREAD_SECONDS, DaemonThreads.named("edt-mcp-attach"));
    private final AtomicBoolean attaching = new AtomicBoolean();
    /**
     * Whether a {@code tools/list_changed} is being written. One that is still on its way when a later attach publishes
     * its connection says the same to the client, which reads the tool list only once it took it, so the later attach
     * writes none: no more than one attach thread ever waits for the client.
     */
    private final AtomicBoolean announcing = new AtomicBoolean();
    /**
     * How many requests of this client may be outstanding at once: sent to EDT, waiting for it to be attached, or
     * answered by the bridge with an answer {@link #answering} has not written yet. A request past it is refused by
     * the reader itself; see {@link #answering}. It counts requests, not EDT's operations: a request whose
     * cancellation is relayed stops counting, while its operation runs on in EDT ({@link #relayCancellation}).
     */
    public static final int MAX_OUTSTANDING = 128;
    /**
     * A request this client has outstanding at EDT under the bridge's key. {@code written} is set once its frame is
     * about to be written: until then nothing of it reached EDT, and a connection that drops answers it as one that
     * never reached EDT ({@link #disconnected}).
     */
    private record Pending(JsonElement id, boolean toolCall, JsonFrames.Socket owner, AtomicBoolean written) { }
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
     * answer in that time. It never sends a call to EDT: a call is parked only while no connection is published, and
     * the attach that publishes one sends the parked calls under the same monitor. A cancelled timeout is dropped at
     * once.
     */
    private final ScheduledThreadPoolExecutor attachTimeouts =
        DaemonThreads.timer(DaemonThreads.named("edt-mcp-attach-wait"), DaemonThreads.IDLE_THREAD_SECONDS);
    /** The attached EDT connection, or null while none is attached. */
    private final AtomicReference<JsonFrames.Socket> connection = new AtomicReference<>();
    /**
     * The one thread that writes the answers decided under {@link #waiting}, or by a dropped connection, to the
     * client, in the order they were handed to it. Whoever decides them - the timer, the attach, the thread that reads
     * EDT's answers, the reader of the client's stdin settling the calls parked before its own - hands them over and
     * goes on, so a client slow to read its stdout holds up only this thread. See {@link #serve}.
     * <p>
     * Its queue is bounded by the requests: an answer handed over belongs to a request parked or sent before, and
     * the request stays counted among the {@link #MAX_OUTSTANDING} until its answer is written ({@link #owed}). So no
     * more than that many answers wait here, and the request after them is refused by the reader, which writes that
     * refusal itself before it reads on: a client that does not read its stdout holds up its own stdin, as it did
     * before these answers left the reader. What else waits for the client is one frame for each thread that writes
     * its own - the reader, the thread of each EDT connection, the attach's {@code tools/list_changed}.
     */
    private final ExecutorService answering = DaemonThreads.pool(1, new ArrayBlockingQueue<>(MAX_OUTSTANDING),
        DaemonThreads.IDLE_THREAD_SECONDS, DaemonThreads.named("edt-mcp-answers"));
    /** How many answers were handed to {@link #answering} and not yet written; each still counts its request. */
    private final AtomicInteger owed = new AtomicInteger();
    /**
     * The keys of the client's ids whose request has left {@link #waiting} or {@link #pending} with its answer decided -
     * handed to {@link #answering}, or EDT's, which the thread of its connection is writing - each with how many. Such
     * an id is not free until its answer is written: a request that repeats it is refused ({@link #refusedRepeat}), so
     * no answer of the bridge's own under that id reaches the client before it. A key is dropped as its frame is written,
     * under the lock that orders the frames, or once answering fails before that ({@link #answerDecided}).
     */
    private final Map<String, Integer> decided = new ConcurrentHashMap<>();
    /** How many frames the client has taken: what {@link #close} tells a client that reads from one that stopped. */
    private final AtomicLong written = new AtomicLong();
    /** The threads that read EDT's answers, each until its connection ends; {@link #close} waits for them. */
    private final Set<Thread> replies = ConcurrentHashMap.newKeySet();
    /**
     * How long {@link #close} waits for the client to take one more frame before it takes the client for one that
     * stopped reading its stdout. It is the patience the bridge already has with its other peer: an attach step EDT
     * does not finish within {@link #ATTACH_WAIT_MS} is taken for a wedged listener. A client that reads takes a frame
     * of at most {@link McpConstants#FRAME_LIMIT} far sooner, so close() waits as long as frames keep being taken, and
     * this long at most for each: once closed, nothing new is decided, and what is left - an answer for each of at most
     * {@link #MAX_OUTSTANDING} requests, the attach's one {@code tools/list_changed}, the answers of EDT already read -
     * is written by then, or close() gives up after one stall of this length and says on stderr how many it drops.
     */
    static final long CLIENT_STALL_MS = ATTACH_WAIT_MS;
    private volatile String status = StartupCoordinator.CONNECTING;
    private record LaunchFailure(String message, long recordedAt) { }
    /** The launch diagnostic is retained only until the same call is due to be retried. */
    private final AtomicReference<LaunchFailure> launchFailure = new AtomicReference<>();
    private CompletableFuture<String> preparation;
    private JsonObject initialize;
    private final Handshake handshake = new Handshake();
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
    { this(registries, starter, output, catalog, headless, plainTextMode, System::nanoTime); }

    StdioBootstrap(RegistryProvider registries, StartupCoordinator.Starter starter, OutputStream output,
        JsonObject catalog, boolean headless, Boolean plainTextMode, LongSupplier nanoTime)
    {
        this.registries = registries; this.starter = starter; this.output = new JsonFrames.Writer(output);
        this.catalog = catalog; this.headless = headless; this.plainTextMode = plainTextMode;
        this.nanoTime = nanoTime;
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
        return null; // NOSONAR null = no -resultMode given (follow the host preference), distinct from TRUE/FALSE
    }

    public static void main(String[] args)
    {
        try
        {
            Boolean deliveryMode = plainTextMode(args);
            Path install = explicitPath(args, "-install");
            String installFix = "Set -install to the EDT installation directory in .mcp.json.";
            install = realInstallPath(install, installFix);
            if (!Files.isDirectory(install))
            { throw new IOException(withAdvice("-install is not a directory: " + install, installFix)); }
            Path workspace = explicitPath(args, "-data");
            checkInstallRuntime(install, installFix);
            Path configuration = optionalPath(args, "-configuration");
            JsonObject catalog = loadBootstrapCatalog();
            RegistryProvider registries = () -> {
                Files.createDirectories(workspace);
                return new EndpointRegistry(EndpointRegistry.privateDirectory(EndpointRegistry.userDirectory().resolve("ipc")), workspace);
            };
            try (var bootstrap = new StdioBootstrap(registries, new WindowsEdtStarter(install, workspace, configuration, headlessRequested(args)),
                System.out, catalog, headlessRequested(args), deliveryMode)) // NOSONAR stdout is the MCP protocol channel
            {
                serveStdin(bootstrap);
            }
        }
        catch (Exception e) { System.err.println("EDT MCP bootstrap: " + e.getMessage()); System.exit(1); } // NOSONAR stderr is the only log here
    }

    /** Resolves the -install path, naming the fix when it is missing or unreadable. */
    private static Path realInstallPath(Path install, String installFix) throws IOException
    {
        try { return install.toRealPath(); }
        catch (NoSuchFileException e)
        { throw new IOException(withAdvice("-install path does not exist: " + install, installFix), e); }
        catch (IOException e)
        { throw new IOException(withAdvice("Cannot access -install path " + install + ": " + e.getMessage(),
            "Check read access to -install and set it to the EDT installation directory in .mcp.json."), e); }
    }

    /** Checks the EDT runtime under -install, naming the fix when it cannot be used. */
    private static void checkInstallRuntime(Path install, String installFix) throws IOException
    {
        try { WindowsEdtStarter.checkRuntime(install); }
        catch (WindowsEdtStarter.InstallationException e)
        { throw new IOException(withAdvice("Cannot use -install " + install + ": " + e.getMessage(), installFix), e); }
    }

    /** Loads the plugin's generated bootstrap catalog. */
    private static JsonObject loadBootstrapCatalog() throws IOException
    {
        try (var resource = StdioBootstrap.class.getResourceAsStream("/bootstrap-catalog.json"))
        {
            if (resource == null) { throw new IOException("The plugin's generated bootstrap catalog is missing"); }
            return JsonParser.parseString(new String(resource.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        catch (IOException | RuntimeException e)
        { throw new IOException(withAdvice("Cannot load the bootstrap catalog: " + e.getMessage(), "Reinstall the EDT MCP plugin."), e); }
    }

    /** Serves MCP over standard input, naming the transport fix when it fails. */
    private static void serveStdin(StdioBootstrap bootstrap) throws IOException
    {
        try { bootstrap.serve(new BufferedInputStream(System.in)); }
        catch (IOException e)
        { throw new IOException(withAdvice("MCP stdio transport failed: " + e.getMessage(),
            "Check the client's stdio connection and newline-delimited UTF-8 JSON-RPC frames."), e); }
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
     * Reads the client's frames until its stream ends. The thread that calls this is the bridge's one reader. It never
     * waits for EDT to answer: an answer comes back on the connection's own thread, so the frame behind a call - its
     * cancellation - is read in time. It does write to EDT's socket itself: a request, under the monitor of
     * {@link #waiting}, which keeps requests in the order they arrived and each in one place - parked, sent or
     * cancelled; a notification, a cancellation among them, outside that monitor. The attach sends the calls parked
     * for it under the same monitor; the timer never writes to EDT. Such a write waits only while EDT does not read
     * its socket, and then holds this reader, and anything waiting for that monitor, with it.
     * <p>
     * Nothing is written to the client under that monitor. What the client is told is written by three threads, each
     * a frame at a time under the one lock of {@link #output}, so frames never interleave: this reader writes the
     * answer to the request it read, after it let the monitor go, before it reads the next frame; the thread of an EDT
     * connection writes EDT's answers in the order EDT gave them; {@link #answering} writes the answers of parked
     * calls and of the requests a dropped connection leaves, in the order they were decided, so the calls parked for
     * an attach are answered in the order they arrived. The attach writes {@code tools/list_changed} once it let the
     * monitor go. Answers of different threads keep no order among themselves; JSON-RPC asks none.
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
        if (head == null) { answer(null, McpConstants.NOTHING_RAN, JsonRpcRequest.refusal(frame)); return; }
        // Answered here, the same whether or not EDT is attached: nothing is relayed for it. From here a message
        // without an id is a notification.
        String refused = head.answerBeforeDispatch();
        if (refused != null) { answerHere(head.idToken(), refused); return; }
        Handshake.Admission admission = handshake.admit(head);
        if (!admission.passes())
        {
            if (admission.answer() != null) { answerHere(head.idToken(), admission.answer()); }
            return;
        }
        // The message itself is passed on; a frame the reader accepted is a JSON object.
        JsonObject request = JsonParser.parseString(frame).getAsJsonObject();
        JsonElement id = head.idToken();
        String method = head.getMethod();
        if (head.isSessionHandshake())
        {
            answerSessionHandshake(head, request, id);
            return;
        }
        if (head.isNotification())
        {
            relayNotification(request, method);
            return;
        }
        if (!head.stateless() && method.equals(McpConstants.METHOD_PING)) { answerHere(id, JsonRpcResponse.resultEnvelope(id, new JsonObject())); return; }
        JsonFrames.Socket current = connection.get();
        if (current != null) { forwardInOrder(request, id, current); return; }
        answerDetached(head, request, id, method);
    }

    /** Answers {@code initialize} from the catalog, in the client's version when the catalog supports it. */
    private void answerSessionHandshake(JsonRpcRequest head, JsonObject request, JsonElement id) throws IOException
    {
        initialize = request.deepCopy();
        JsonObject result = catalog.getAsJsonObject("initialize").deepCopy();
        String version = head.getStringParam(McpKeys.PROTOCOL_VERSION);
        for (JsonElement supported : catalog.getAsJsonArray("versions"))
        { if (supported.getAsString().equals(version)) { result.addProperty(McpKeys.PROTOCOL_VERSION, version); } }
        answerHere(id, JsonRpcResponse.resultEnvelope(id, result));
    }

    /** Passes a notification on: a cancellation to its request, any other to the attached EDT, if any. */
    private void relayNotification(JsonObject request, String method)
    {
        if (method.equals(McpConstants.METHOD_CANCELLED)) { relayCancellation(request); return; }
        JsonFrames.Socket current = connection.get();
        if (current != null) { relay(current, request.toString()); }
    }

    /** Answers a request while no EDT is attached: from the catalog, by parking a known tool call, or refused. */
    private void answerDetached(JsonRpcRequest head, JsonObject request, JsonElement id, String method)
        throws IOException
    {
        if (head.stateless() && !method.equals(McpConstants.METHOD_TOOLS_LIST)
            && !method.equals(McpConstants.METHOD_TOOLS_CALL))
        {
            answerHere(id, offline(head));
            return;
        }
        if (method.equals(McpConstants.METHOD_TOOLS_LIST))
        {
            JsonObject result = detachedToolsList(head, request, method);
            answerHere(id, JsonRpcResponse.resultEnvelope(id, result)); return;
        }
        if (!method.equals(McpConstants.METHOD_TOOLS_CALL))
        { answerHere(id, JsonRpcErrors.notAttached(id)); return; }
        // Only a JSON string names a tool: the head's reading would print any other value as text.
        String name = head.getParams() != null && head.getParams().get(McpKeys.NAME) instanceof String ? head.getToolName() : null;
        if (name == null || name.isBlank())
        { answerHere(id, JsonRpcErrors.noToolName(id)); return; }
        if (catalogNames(name))
        {
            awaitAttach(request, id);
            return;
        }
        if (head.stateless())
        {
            answerHere(id, JsonRpcErrors.unknownTool(id));
            return;
        }
        answerHere(id, JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_METHOD_NOT_FOUND,
            String.format(Locale.ROOT, McpConstants.REFUSAL_TOOL_NOT_FOUND, name)));
    }

    /** The catalog's {@code tools/list} result for this client: a headless host's tools only, opt-outs applied. */
    private JsonObject detachedToolsList(JsonRpcRequest head, JsonObject request, String method)
    {
        JsonObject result = catalog.getAsJsonObject("tools").deepCopy();
        if (headless)
        {
            result.add(McpKeys.TOOLS, headlessTools(result));
        }
        if (structuredOptOut(head, request))
        { for (JsonElement tool : result.getAsJsonArray(McpKeys.TOOLS)) { tool.getAsJsonObject().remove("outputSchema"); } }
        if (head.stateless()) { complete(result, method); }
        return result;
    }

    /** The tools of a result that a headless host serves: those the catalog does not mark windowed-only. */
    private JsonArray headlessTools(JsonObject result)
    {
        JsonArray allowed = new JsonArray();
        for (JsonElement tool : result.getAsJsonArray(McpKeys.TOOLS))
        {
            String name = tool.getAsJsonObject().get("name").getAsString();
            JsonObject hosts = catalog.getAsJsonObject("hostCapabilities");
            if (hosts != null && hosts.has(name) && !"WINDOWED_ONLY".equals(hosts.get(name).getAsString())) { allowed.add(tool); }
        }
        return allowed;
    }

    /** Whether the catalog lists a tool of this name. */
    private boolean catalogNames(String name)
    {
        for (var tool : catalog.getAsJsonObject("tools").getAsJsonArray(McpKeys.TOOLS))
        {
            if (name.equals(tool.getAsJsonObject().get("name").getAsString()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Answers a request here, never relayed - unless it repeats the id of one outstanding: then, whatever its method,
     * it is refused as such ({@link #refusedRepeat}), since any other answer under that id would be read as the
     * outstanding request's. A request that is sent or parked is checked where it is, by {@link #refusedOutstanding}.
     *
     * @param id the request's id
     * @param answer its answer when its id is free
     */
    private void answerHere(JsonElement id, String answer) throws IOException
    {
        Reply repeated;
        synchronized (waiting) { repeated = refusedRepeat(id); }
        if (repeated != null) { answer(repeated); }
        else { answer(id, McpConstants.NOTHING_RAN, answer); }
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
        Reply refused;
        synchronized (waiting)
        {
            if (closed) { return; }
            JsonFrames.Socket current = connection.get();
            if (current != null) { refused = sendInOrder(request, id, current); }
            else if ((refused = refusedOutstanding(id, true)) == null)
            {
                Waiting call = new Waiting(request, id, status, prepared);
                waiting.addLast(call);
                try { call.timeout = attachTimeouts.schedule(() -> settle(call), ATTACH_WAIT_MS, TimeUnit.MILLISECONDS); }
                catch (RuntimeException e) { settle(call); return; }
            }
        }
        if (refused != null) { answer(refused); return; }
        // The attach may have ended before the call was parked, and then found nothing to settle.
        if (prepared.isDone()) { settleWaiting(); }
    }

    /** Sends a request to the attached EDT, behind every call that waited for this connection. */
    private void forwardInOrder(JsonObject request, JsonElement id, JsonFrames.Socket current) throws IOException
    {
        Reply refused;
        synchronized (waiting) { refused = sendInOrder(request, id, current); }
        if (refused != null) { answer(refused); }
    }

    /**
     * {@link #forwardInOrder} under {@link #waiting}, which the caller holds.
     *
     * @return the request's refusal, for the caller to write once it let the monitor go, or null
     */
    private Reply sendInOrder(JsonObject request, JsonElement id, JsonFrames.Socket current)
    {
        settleWaiting();
        return forward(request, id, current);
    }

    /** Ends the wait of every parked call, in arrival order. */
    private void settleWaiting()
    {
        synchronized (waiting) { while (!waiting.isEmpty()) { settle(waiting.peekFirst()); } }
    }

    /**
     * Sends a parked call to the attached EDT, or refuses it when none is attached. An answer it decides is written by
     * {@link #answering}: the timer, the attach and the reader that settle calls never wait for the client.
     */
    private void settle(Waiting call)
    {
        synchronized (waiting)
        {
            // Not parked any more: cancelled, or settled by the other of the attach's end and the timeout.
            if (!unpark(call)) { return; }
            JsonFrames.Socket current = connection.get();
            Reply reply;
            if (current != null) { reply = forward(call.request, call.id, current); }
            else
            {
                LaunchFailure failure = launchFailure.get();
                // What the attach said when it ended; the status at the call's arrival while it has not.
                boolean said = call.prepared.isDone() && !call.prepared.isCompletedExceptionally();
                String refusal;
                if (failure != null) { refusal = failure.message(); }
                else { refusal = said ? call.prepared.join() : call.told; }
                reply = new Reply(call.id, true, McpConstants.NOTHING_RAN, JsonRpcResponse.toolRefusal(call.id, refusal));
            }
            // Handed over under the monitor, so the answers of the parked calls keep the order they are settled in.
            if (reply != null) { decide(reply.id()); answerLater(reply); }
        }
    }

    /**
     * {@code notifications/cancelled} names the client's request id. A call still parked for the attach is
     * dropped: never sent, never answered. One already sent is known to EDT under the {@code request-<UUID>}
     * key {@link #forward} gave it: EDT is sent a cancellation of that key, with the client's reason when it is a
     * string of at most {@link McpConstants#MAX_RELAYED_REASON_CHARS} characters - nothing else of the client's
     * message, which may be large; the proxy relays one the same way. The pending entry is retired, so the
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
                JsonObject relayed = new JsonObject();
                relayed.addProperty(JsonRpcRequest.PARAM_REQUEST_ID, key);
                JsonElement reason = params.get(JsonRpcRequest.PARAM_REASON);
                if (isString(reason) && reason.getAsString().length() <= McpConstants.MAX_RELAYED_REASON_CHARS)
                {
                    relayed.add(JsonRpcRequest.PARAM_REASON, reason);
                }
                outgoing = JsonRpcResponse.notification(McpConstants.METHOD_CANCELLED, relayed); owner = call.owner();
            }
        }
        if (outgoing != null) { relay(owner, outgoing); }
    }

    /**
     * Refuses a request this client may not add to its outstanding ones - sent to EDT, or waiting for it: one
     * that repeats the id of another, or one too many. The caller holds {@link #waiting}.
     * <p>
     * One too many is refused for load, before anything of it ran: a tool call in the one form of that answer, a
     * tool result ({@link JsonRpcResponse#toolRefusal}), as HTTP and the proxy answer a call they have no room for;
     * any other request with {@link McpConstants#ERROR_TOO_MANY_REQUESTS}. A repeated id is a request JSON-RPC does not
     * allow, answered as such for every method ({@link McpConstants#ERROR_INVALID_REQUEST}): the client matches an
     * answer to its request by the id, and a tool result under it would tell the call that holds the id, which may be
     * running, that nothing ran.
     *
     * @param toolCall whether the request is a {@code tools/call}
     * @return the refusal, or null when the request may be added
     */
    private Reply refusedOutstanding(JsonElement id, boolean toolCall)
    {
        Reply repeated = refusedRepeat(id);
        if (repeated != null) { return repeated; }
        if (pending.size() + waiting.size() + owed.get() >= MAX_OUTSTANDING)
        {
            return new Reply(id, toolCall, McpConstants.NOTHING_RAN, toolCall
                ? JsonRpcResponse.toolRefusal(id, McpConstants.REFUSAL_TOO_MANY_OUTSTANDING + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE)
                : JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_TOO_MANY_REQUESTS, McpConstants.REFUSAL_TOO_MANY_OUTSTANDING));
        }
        return null;
    }

    /**
     * The refusal of a request whose id is the id of one outstanding - parked, sent, or {@link #decided} and not yet
     * written; the caller holds {@link #waiting}. A request leaves {@link #pending} for {@link #decided} without that
     * monitor, counted in the second before it leaves the first, so the first is read first: a repeat finds the id in
     * one of the two.
     *
     * @param id the request's id; a notification's, JSON null, names none
     * @return the refusal, or null
     */
    private Reply refusedRepeat(JsonElement id)
    {
        String key = WireIds.key(id);
        return key != null && (parked(key) != null || sent(key) != null || decided.containsKey(key))
            ? new Reply(id, false, McpConstants.NOTHING_RAN, JsonRpcErrors.duplicateId(id)) : null;
    }

    /** Counts a request's id among the {@link #decided}, before the request leaves {@link #waiting} or {@link #pending}. */
    private void decide(JsonElement id)
    {
        String key = WireIds.key(id);
        if (key != null) { decided.merge(key, 1, Integer::sum); }
    }

    /** Gives back what {@link #decide} counted: the answer is being written, or will never be. */
    private void undecide(JsonElement id)
    {
        String key = WireIds.key(id);
        if (key != null) { decided.computeIfPresent(key, (k, count) -> count == 1 ? null : count - 1); }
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
     * framed with that id is not sent and is refused under the client's id; that says nothing of the socket.
     *
     * @return the refusal, for the caller to have written once the monitor is let go, or null when the request was
     *         sent, or answered as one its connection dropped
     */
    private Reply forward(JsonObject request, JsonElement id, JsonFrames.Socket current)
    {
        boolean toolCall = McpConstants.METHOD_TOOLS_CALL.equals(request.get(McpKeys.METHOD).getAsString());
        Reply refused = refusedOutstanding(id, toolCall);
        if (refused != null) { return refused; }
        // EDT is given an id of the bridge's own: the answer comes back under it and is matched to the client's
        // id here, whatever that id is and whichever of the bridge's connections asked.
        String key = "request-" + UUID.randomUUID();
        JsonObject forwarded = request.deepCopy(); forwarded.addProperty(McpKeys.ID, key);
        String frame = forwarded.toString();
        if (!framable(frame))
        {
            return new Reply(id, toolCall, McpConstants.NOTHING_RAN, toolCall ? JsonRpcResponse.toolRefusal(id, McpConstants.NOT_SENT_TOO_LARGE)
                : JsonRpcErrors.invalidRequest(id));
        }
        Pending call = new Pending(id.deepCopy(), toolCall, current, new AtomicBoolean());
        pending.put(key, call);
        // The thread that reads EDT's answers drops a connection without this monitor: one dropped since the caller
        // read it is not written to, and the request, never sent, is answered so by whoever takes it out of pending.
        if (connection.get() != current) { disconnected(current); return null; }
        call.written().set(true);
        writeOrDisconnect(current, frame);
        return null;
    }

    /**
     * What a request is told when no answer it would get fits a frame: {@link McpConstants#ANSWER_EXCEEDS_FRAME_LIMIT},
     * then what became of the request.
     *
     * @param outcome {@link McpConstants#NOTHING_RAN} for a request that never reached EDT,
     *            {@link AgentTexts#outcomeUnknown} of it for one sent to it
     * @return the error message
     */
    public static String answerTooLarge(String outcome) { return McpConstants.ANSWER_EXCEEDS_FRAME_LIMIT + " " + outcome; }

    /**
     * An answer decided for a request of the client, see {@link #answer(JsonElement, boolean, String, String...)}.
     *
     * @param toolResult whether the answers are tool results, as a tool call is answered without its tool's result
     * @param outcome what became of the request, said when no answer fits a frame
     */
    private record Reply(JsonElement id, boolean toolResult, String outcome, String... answers)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof Reply that && Objects.equals(id, that.id) && toolResult == that.toolResult
                && Objects.equals(outcome, that.outcome) && Arrays.equals(answers, that.answers);
        }

        @Override
        public int hashCode() { return 31 * Objects.hash(id, toolResult, outcome) + Arrays.hashCode(answers); }

        /** Names only how many answers there are: an answer can be a whole tool result. */
        @Override
        public String toString()
        {
            return "Reply[id=" + id + ", toolResult=" + toolResult + ", outcome=" + outcome + ", answers="
                + (answers == null ? 0 : answers.length) + "]";
        }
    }

    private void answer(Reply reply) throws IOException
    { answer(reply.id(), reply.toolResult(), reply.outcome(), reply.answers()); }

    /**
     * {@link #answer(Reply)} of a request counted among the {@link #decided}: its id is free as its frame is written,
     * or once this ends without writing it, whatever it throws.
     */
    private void answerDecided(Reply reply) throws IOException
    {
        AtomicBoolean given = new AtomicBoolean();
        Runnable free = () -> { if (given.compareAndSet(false, true)) { undecide(reply.id()); } };
        try { answer(reply.id(), reply.toolResult(), reply.outcome(), free, reply.answers()); }
        finally { free.run(); }
    }

    /** {@link #answer(JsonElement, boolean, String, Runnable, String...)} of a request not counted among the {@link #decided}. */
    private void answer(JsonElement id, boolean toolResult, String outcome, String... answers) throws IOException
    { answer(id, toolResult, outcome, () -> { }, answers); }

    /** {@link #answer(JsonElement, boolean, String, String...)} of an answer that is not a tool result. */
    private void answer(JsonElement id, String outcome, String... answers) throws IOException
    { answer(id, false, outcome, answers); }

    /**
     * Has {@link #answering} write this answer, after every one handed to it before. The caller took the request out
     * of {@link #waiting} under that monitor, where {@link #refusedOutstanding} counts too, so the request is never
     * counted in neither; one taken out of {@link #pending} is counted by {@link #disconnected} first.
     */
    private void answerLater(Reply reply) { owed.incrementAndGet(); handOver(reply); }

    /**
     * {@link #answerLater} of an answer already counted in {@link #owed}. {@link #close} stops taking answers only once
     * nothing that would decide one is left running - the timer and the attach are stopped, the threads that read
     * EDT's answers have ended - and the queue holds every answer {@link #owed} can count, so a refusal here is said on
     * stderr, like a channel that fails.
     */
    private void handOver(Reply reply)
    {
        try
        {
            answering.execute(() -> {
                try { answerDecided(reply); }
                catch (IOException e) { /* The client channel is gone; answer() said so on stderr. */ }
                finally { owed.decrementAndGet(); }
            });
        }
        catch (RejectedExecutionException e)
        {
            owed.decrementAndGet();
            undecide(reply.id());
            System.err.println("EDT MCP bridge: a request stays unanswered: the bridge is closed"); // NOSONAR stderr is the bridge's only log
        }
    }

    /**
     * Answers a request of the client; every answer under a client's id goes through here. It sends the first of
     * {@code answers} that fits a frame; when none does, {@link #answerTooLarge} of the request's {@code outcome}
     * under the request's id, in the form of the answers - a tool result ({@link JsonRpcResponse#toolRefusal}) when
     * they are, a JSON-RPC error ({@link McpConstants#ERROR_INTERNAL}) otherwise, and that error when the tool result
     * does not fit; when not even the error does - the id alone leaves no room for it - that error under
     * {@code "id":null}, as JSON-RPC answers a request whose id cannot be returned. A result cannot go under a null
     * id, so the id is given up only where it fills the frame of the shortest answer that carries it. An answer too
     * large for a frame is therefore never taken for a client that is gone and never stops the bridge. Only when the
     * client's channel itself fails is the request left unanswered: stderr says so, without the id, and the failure
     * is passed on.
     *
     * @param id the client's id of the request, or null when it could not be read
     * @param toolResult whether the answers are tool results
     * @param outcome what became of the request, as {@link #answerTooLarge} takes it
     * @param first what runs just before the frame is written, under the lock that orders the frames
     * @param answers the answer, then any shorter one that stands in for it
     * @throws IOException when the client's channel fails
     */
    private void answer(JsonElement id, boolean toolResult, String outcome, Runnable first, String... answers)
        throws IOException
    {
        String sent = null;
        for (String answer : answers)
        {
            if (toolResult) { answer = completeToolAnswer(answer); }
            if (framable(answer)) { sent = answer; break; }
        }
        if (sent == null)
        {
            String tooLarge = answerTooLarge(outcome);
            String error = JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INTERNAL, tooLarge);
            String refusal = toolResult ? completeToolAnswer(JsonRpcResponse.toolRefusal(id, tooLarge)) : error;
            if (framable(refusal)) { sent = refusal; }
            else if (framable(error)) { sent = error; }
            else { sent = JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_INTERNAL, tooLarge); }
        }
        try { send(sent, first); }
        catch (IOException e)
        {
            System.err.println("EDT MCP bridge: a request stays unanswered: the client's channel failed: " + e.getMessage()); // NOSONAR stderr is the only log
            throw e;
        }
    }

    private String completeToolAnswer(String answer)
    {
        if (!handshake.modern()) { return answer; }
        var message = JsonParser.parseString(answer).getAsJsonObject();
        var result = message.getAsJsonObject(McpKeys.RESULT);
        if (result == null || result.has("resultType")) { return answer; }
        complete(result, McpConstants.METHOD_TOOLS_CALL);
        return message.toString();
    }

    private synchronized CompletableFuture<String> prepareConnection()
    {
        if (attaching.compareAndSet(false, true))
        {
            preparation = new CompletableFuture<>();
            CompletableFuture<String> ready = preparation;
            // Whatever the attach comes to, the calls parked for it are settled then.
            ready.whenComplete((told, failure) -> settleWaiting());
            try { worker.execute(() -> attachOrStart(ready)); }
            catch (RejectedExecutionException e)
            {
                // Closed, or past ATTACH_THREADS and its queue: no attach begins, and the calls parked for this one
                // are answered with the status so far instead of the reader failing.
                attaching.set(false);
                ready.complete(status);
            }
        }
        return preparation;
    }

    private String offline(JsonRpcRequest head)
    {
        String method = head.getMethod();
        var id = head.idToken();
        JsonObject skills = catalog.getAsJsonObject("skills");
        JsonObject result;
        switch (method)
        {
            case McpRevision.DISCOVER -> result = catalog.getAsJsonObject(method);
            case "skills/list", McpConstants.METHOD_RESOURCES_LIST -> result = skills.getAsJsonObject(method);
            case "skills/get", McpConstants.METHOD_RESOURCES_READ -> {
                String uri = head.getStringParam("uri");
                result = uri == null ? null : skills.getAsJsonObject(method).getAsJsonObject(uri);
                if (result == null)
                {
                    if ("skills/get".equals(method)) { return JsonRpcErrors.unknownSkill(id); }
                    if (uri != null && uri.startsWith(McpConstants.GUIDE_URI_SCHEME)) { return JsonRpcErrors.notAttached(id); }
                    return JsonRpcErrors.unknownResource(id, uri);
                }
            }
            case "resources/templates/list" -> {
                result = new JsonObject();
                result.add("resourceTemplates", new JsonArray());
            }
            default -> { return JsonRpcErrors.methodNotFound(id); }
        }
        JsonObject copy = result.deepCopy();
        complete(copy, method);
        return JsonRpcResponse.resultEnvelope(id, copy);
    }

    private void complete(JsonObject result, String method)
    {
        McpRevision.completeStdio(result, method, catalog.getAsJsonObject("initialize").get("serverInfo"));
    }

    /** Whether the client declined structuredContent; the catalog cannot promise an opted-out channel. */
    private boolean structuredOptOut(JsonRpcRequest head, JsonObject request)
    {
        if (head.stateless())
        {
            return !ClientCapabilities.from(paramsOf(request).getAsJsonObject(McpRevision.META)
                .get(McpRevision.CAPABILITIES)).allowsStructuredContent();
        }
        JsonObject params = paramsOf(initialize);
        return !ClientCapabilities.from(params != null ? params.get(McpKeys.CAPABILITIES) : null).allowsStructuredContent();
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

    private String attachRequest()
    {
        String id = "bootstrap-" + UUID.randomUUID();
        if (!handshake.modern())
        {
            JsonObject replay = initialize.deepCopy();
            replay.addProperty(McpKeys.ID, id);
            return replay.toString();
        }
        var meta = new JsonObject();
        meta.addProperty(McpRevision.PROTOCOL, McpRevision.VERSION);
        meta.add(McpRevision.CAPABILITIES, new JsonObject());
        var params = new JsonObject();
        params.add(McpRevision.META, meta);
        return JsonRpcResponse.request(id, McpRevision.DISCOVER, params);
    }

    private void attachOrStart(CompletableFuture<String> prepared)
    {
        AtomicBoolean launching = new AtomicBoolean();
        boolean released = false;
        try // NOSONAR the finally settles the attach state; the socket is closed per path
        {
            expireLaunchFailure();
            var registry = registries.open();
            var endpoint = registry.read();
            if (endpoint == null || !EndpointRegistry.live(endpoint))
            {
                String refusal = startRefusal();
                if (refusal != null) { status = refusal; return; }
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
            ScheduledFuture<?> timeout = scheduleAttachTimeout(socket, ready);
            try // NOSONAR the failure path must see the released flag this block sets; extracting needs a mutable holder
            {
                handshakeAttach(socket, endpoint, ready);
                timeout.cancel(false);
                // Publishing the socket and closing the bridge are decided under one monitor: a bridge that was
                // closed never gets a connection, and one that gets it is closed with it. A connection another
                // attach published meanwhile stays the one: this socket is closed, not put over it.
                synchronized (waiting)
                {
                    if (closed || connection.get() != null) { socket.close(); return; }
                    connection.set(socket);
                    // EDT's answers are read before anything is sent to it, so neither side's buffer can fill up.
                    Thread reader = DaemonThreads.named("edt-mcp-replies").newThread(() -> receive(socket));
                    replies.add(reader);
                    reader.start();
                    // The calls parked for this attach are sent in the step that publishes the connection: no call is
                    // parked while one is published, and no timer of a parked call ever sends it.
                    settleWaiting();
                }
                launchFailure.set(null);
                // Attached: what waits for this attach, and the next attach, go on whenever this client takes the
                // notification below.
                prepared.complete(status);
                attaching.set(false); released = true;
                announceToolsChanged();
            }
            catch (Exception e) { timeout.cancel(false); socket.close(); throw e; }
        }
        catch (Exception e)
        {
            status = attachFailed(e);
            if (launching.get()) { launchFailure.set(new LaunchFailure(status, nanoTime.getAsLong())); }
        }
        finally
        {
            prepared.complete(status);
            if (!released) { attaching.set(false); }
        }
    }

    /** Clears a recorded launch failure once its retry interval has passed. */
    private void expireLaunchFailure()
    {
        LaunchFailure previous = launchFailure.get();
        if (previous != null && nanoTime.getAsLong() - previous.recordedAt()
            >= TimeUnit.SECONDS.toNanos(StartupCoordinator.START_RETRY_SECONDS))
        {
            // Retry the coordinator, which still owns the claim and duplicate-start checks.
            launchFailure.set(null);
        }
    }

    /** @return why EDT is not started now (a recent launch failure, or no startup here), or null to start it */
    private String startRefusal()
    {
        LaunchFailure failure = launchFailure.get();
        if (failure != null) { return failure.message(); }
        if (!starter.supportsStartup())
        { return StartupCoordinator.OPEN_WORKSPACE; }
        return null;
    }

    /** Connects and completes the MCP handshake with EDT, then claims the socket from the attach timeout. */
    private void handshakeAttach(JsonFrames.Socket socket, EndpointRegistry.Endpoint endpoint, AtomicBoolean ready)
        throws IOException
    {
        // Connect on the channel before constructing any stream wrapper.
        connect(socket, endpoint);
        socket.write(attachRequest());
        var response = JsonParser.parseString(socket.read()).getAsJsonObject();
        if (!response.has(McpKeys.RESULT))
        {
            throw new IOException(handshake.modern() ? "EDT rejected server/discover" : "EDT rejected initialize");
        }
        if (!handshake.modern()) { socket.write(JsonRpcResponse.notification(McpConstants.METHOD_INITIALIZED, null)); }
        if (!ready.compareAndSet(false, true))
        { throw new IOException("EDT did not complete the attach within " + ATTACH_WAIT_MS + " ms"); }
    }

    /** Tells a legacy client once, after an attach, that the tool list changed. */
    private void announceToolsChanged() throws IOException
    {
        if (!handshake.modern() && announcing.compareAndSet(false, true))
        {
            try { send(JsonRpcResponse.notification(McpConstants.METHOD_TOOLS_LIST_CHANGED, null)); }
            finally { announcing.set(false); }
        }
    }

    /** Schedules the attach timeout that closes the socket unless the attach claimed it first; a refused schedule closes it now. */
    private ScheduledFuture<?> scheduleAttachTimeout(JsonFrames.Socket socket, AtomicBoolean ready) throws IOException
    {
        try
        {
            // The timer and the attach decide once who wins: a socket the attach is publishing is never closed.
            return attachTimeouts.schedule(() -> { if (ready.compareAndSet(false, true)) { try { socket.close(); } catch (IOException ignored) { /* Best effort: the attach path reports the failure. */ } } },
                ATTACH_WAIT_MS, TimeUnit.MILLISECONDS);
        }
        catch (RuntimeException e) { socket.close(); throw e; }
    }

    /**
     * What the calls are told when the attach or the start of EDT failed: why, then one invitation to retry, then what
     * that means for the call. A {@link StartupCoordinator.AdvisedFailure} - the Windows starter's - says when to
     * retry itself, and then the bridge adds no second invitation of its own; whether it does is decided by that
     * type, never by the words of a message.
     *
     * @param failure the failure, with why in its message - or, when it has none, in its type
     * @return the text of the refusal
     */
    private String attachFailed(Exception failure)
    {
        String why = failure.getMessage();
        String failed = "EDT connection/start failed: "
            + (why == null || why.isBlank() ? failure.getClass().getSimpleName() : why);
        String retry = failure instanceof StartupCoordinator.AdvisedFailure ? "" //$NON-NLS-1$
            : AgentTexts.askUserThenRetry(StartupCoordinator.whatToInspect(headless)) + " "; //$NON-NLS-1$
        return withAdvice(failed, retry + McpConstants.NOTHING_RAN);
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
                    call = claim(value.get(McpKeys.ID), socket);
                    if (call == null) { continue; }
                    value.add(McpKeys.ID, call.id());
                }
                String answer = value.toString();
                // An answer that cannot be framed for the client says nothing of EDT's socket: the request it answers
                // is told so instead, and a notification is dropped.
                if (call != null)
                {
                    answerDecided(new Reply(call.id(), call.toolCall(), AgentTexts.outcomeUnknown(call.toolCall()), answer));
                }
                else if (framable(answer)) { send(answer); }
            }
        }
        catch (Exception e) { /* Disconnect reports the uncertain outcome once per outstanding request. */ }
        finally { disconnected(socket); replies.remove(Thread.currentThread()); }
    }

    /** The request of this client on {@code socket} that an answer's id names, taken out of pending; null when none. */
    private Pending claim(JsonElement key, JsonFrames.Socket socket)
    {
        // Only the bridge's own string keys name a request of this client: an answer under any other
        // id - "id":null for a message EDT could not read - answers none of them.
        Pending seen = isString(key) ? pending.get(key.getAsString()) : null;
        if (seen == null) { return null; }
        // Decided before it leaves pending, so a repeat of its id is refused in between and until its
        // answer is written.
        decide(seen.id());
        Pending call = pending.remove(key.getAsString(), seen) ? seen : null;
        if (call == null || call.owner() != socket) { undecide(seen.id()); return null; }
        return call;
    }

    /**
     * Drops an EDT connection and answers every request that was sent on it: {@link McpConstants#DISCONNECTED_NOT_REPLAYED},
     * then its outcome in the form a request of its method is told it ({@link AgentTexts#outcomeUnknown}). One whose frame
     * was not yet {@link Pending#written() written} never reached EDT: a tool call is told
     * {@link McpConstants#DISCONNECTED} - repeating it attaches again - and a request of another method
     * {@link McpConstants#REFUSAL_NOT_ATTACHED}, as one is told while no EDT is attached. The socket is closed before
     * the requests are looked at, so a frame written after that look reaches nothing. It takes no monitor of its own:
     * each step is atomic - the connection is cleared once, and each request is taken out of {@link #pending} by
     * exactly one caller - and it writes nothing itself: {@link #answering} does. Reached from {@link #forward}, it runs
     * under {@link #waiting}.
     */
    private void disconnected(JsonFrames.Socket socket)
    {
        if (connection.compareAndSet(socket, null)) { status = McpConstants.DISCONNECTED; }
        try { socket.close(); } catch (IOException ignored) { /* The socket is being discarded either way. */ }
        pending.forEach((key, call) -> {
            if (call.owner() != socket) { return; }
            // Counted as owed and decided before it leaves pending, so neither the bound nor a repeat of its id misses
            // it in between.
            owed.incrementAndGet();
            decide(call.id());
            if (!pending.remove(key, call)) { owed.decrementAndGet(); undecide(call.id()); }
            else if (call.written().get())
            {
                String outcome = AgentTexts.outcomeUnknown(call.toolCall());
                String dropped = McpConstants.DISCONNECTED_NOT_REPLAYED + " " + outcome; //$NON-NLS-1$
                handOver(new Reply(call.id(), call.toolCall(), outcome, call.toolCall()
                    ? JsonRpcResponse.toolRefusal(call.id(), dropped)
                    : JsonRpcResponse.errorEnvelope(call.id(), McpConstants.ERROR_NOT_ATTACHED, dropped)));
            }
            else
            {
                handOver(new Reply(call.id(), call.toolCall(), McpConstants.NOTHING_RAN, call.toolCall()
                    ? JsonRpcResponse.toolRefusal(call.id(), McpConstants.DISCONNECTED)
                    : JsonRpcErrors.notAttached(call.id())));
            }
        });
    }

    private void send(String json) throws IOException { output.write(json); written.incrementAndGet(); }
    /** {@link #send(String)} once {@code first} has run, under the lock that orders the frames. */
    private void send(String json, Runnable first) throws IOException { output.write(json, first); written.incrementAndGet(); }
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
        // The process ends when this returns, so every answer decided by now reaches the client first: a thread that
        // reads EDT's answers ends once its socket is closed, after it handed over what it decided; then nothing new is
        // taken, and what was handed over is written. Only a client that stopped taking frames - see CLIENT_STALL_MS -
        // or whose channel broke is left without them, and stderr says so.
        for (Thread reader : replies)
        {
            if (!whileClientTakes(millis -> { reader.join(millis); return !reader.isAlive(); })) { break; }
        }
        answering.shutdown();
        if (!whileClientTakes(millis -> answering.awaitTermination(millis, TimeUnit.MILLISECONDS)))
        {
            int left = answering.shutdownNow().size();
            System.err.println("EDT MCP bridge: the client took no frame for " + CLIENT_STALL_MS + " ms; " + left // NOSONAR stderr is the only log
                + " more answers stay unanswered");
        }
    }

    @FunctionalInterface private interface Ended { boolean within(long millis) throws InterruptedException; }

    /**
     * Waits for something to end, for as long as the client goes on taking frames.
     *
     * @return false once the client took no frame for {@link #CLIENT_STALL_MS}, or the wait was interrupted
     */
    private boolean whileClientTakes(Ended ended)
    {
        try
        {
            long seen = written.get();
            while (!ended.within(CLIENT_STALL_MS))
            {
                long now = written.get();
                if (now == seen) { return false; }
                seen = now;
            }
            return true;
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }
}
