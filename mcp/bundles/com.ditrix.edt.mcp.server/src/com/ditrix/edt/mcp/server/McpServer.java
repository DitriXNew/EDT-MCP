/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import static com.ditrix.edt.mcp.server.protocol.McpOriginValidator.guard;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.impl.CancelJobTool;
import com.ditrix.edt.mcp.server.tools.impl.EdtDialogTool;
import com.ditrix.edt.mcp.server.tools.impl.GetBmActivityTool;
import com.ditrix.edt.mcp.server.tools.impl.GetJobStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetServerStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.TerminateLaunchTool;
import com.ditrix.edt.mcp.server.execution.CancellationSlots;
import com.ditrix.edt.mcp.server.transport.HealthHandler;
import com.ditrix.edt.mcp.server.transport.HttpAuthorization;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.ditrix.edt.mcp.server.transport.McpHttpHandler;
import com.ditrix.edt.mcp.server.execution.ToolLane;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.sun.net.httpserver.HttpServer;

/**
 * MCP Server for EDT.
 * Provides HTTP endpoint for MCP clients.
 */
public class McpServer implements ServerRuntime
{
    @Override
    public Set<String> controlTools()
    {
        return CONTROL_TOOLS;
    }

    private HttpServer server;
    private int port;
    private volatile boolean running = false;

    /**
     * Whether the LIVE listener was bound to every interface - the same snapshot the request
     * handler authorizes against, not a fresh read of the preference. The two differ the moment
     * the checkbox is changed without a restart, and only the snapshot describes what is
     * actually listening.
     */
    private volatile boolean boundRemotely = false;

    
    /** Request counter - use AtomicLong for thread safety */
    private final AtomicLong requestCount = new AtomicLong(0);
    
    /** Invocation bound to the tool execution thread, independently of the UI interrupt target. */
    private final ThreadLocal<ActiveToolCall> executingToolCall = new ThreadLocal<>();

    /** Currently active tool call that can be interrupted */
    private final AtomicReference<ActiveToolCall> activeToolCall = new AtomicReference<>();

    /** Orders publishing a starting call against clearing an ending one. */
    private final Object activeToolCallLock = new Object();

    /**
     * The calls in progress and the cancellations that arrived before their call, per (session, request id):
     * the session is an HTTP session id or an IPC connection, the id is keyed by {@link WireIds}.
     */
    private final CancellationSlots<ActiveToolCall> callSlots =
        new CancellationSlots<>(WireIds.MAX_MARK_KEY_CHARS, () -> this.clock.getAsLong(), ActiveToolCall::hasResponded);

    /** How many tool operations the HTTP transport runs at once. */
    public static final int EXECUTION_SLOTS = 8;

    /**
     * How many HTTP tool calls the transport takes on at once, running or waiting: the requests it let in at once
     * before it had execution permits. Kept, not derived from a resource, so no client is refused earlier than it
     * was then.
     */
    private static final int TOOL_CALLS_TAKEN_ON = 50;

    /** How many HTTP tool calls may wait for one of the {@link #EXECUTION_SLOTS}. */
    public static final int TOOL_QUEUE_LIMIT = TOOL_CALLS_TAKEN_ON - EXECUTION_SLOTS;

    /** How long an HTTP tool call waits for a permit before it is answered "not started", in ms. */
    public static final long TOOL_QUEUE_WAIT_MS = ServerTiming.TOOL_QUEUE_WAIT_MS;

    /**
     * How many {@code list_projects} calls the HTTP transport runs at once, on slots of their own. The call
     * only reads the workspace's project list, and the Multi-EDT proxy needs its answer from an EDT whose
     * execution slots are all taken - to see that EDT's projects, and to check the workspace before it
     * forwards a call there. In the common queue it would wait behind the very operations the proxy is
     * routing around, and time out.
     */
    public static final int LIST_PROJECTS_SLOTS = 2;

    /**
     * How many {@code list_projects} calls may wait for one of those slots. Sized for the burst of one proxy,
     * which asks one EDT for {@code list_projects} at once: the workspace check of each of its calls to that EDT
     * ({@code Backend.MAX_CALLS}), each of its requests to every EDT ({@code McpProxyHandler.FAN_OUTS}) and one
     * scan. The {@link #LIST_PROJECTS_SLOTS} running and these waiting must take all of them:
     * {@code MAX_CALLS + FAN_OUTS + 1 <= LIST_PROJECTS_SLOTS + LIST_PROJECTS_QUEUE_LIMIT}, today with no room
     * left. This plugin does not compile against the proxy, so the proxy's {@code MirroredSourcesTest} reads both
     * numbers here and fails when they fall below that sum.
     */
    public static final int LIST_PROJECTS_QUEUE_LIMIT = 30;

    /**
     * The tools that inspect or end stuck work. A slot stays taken until its operation and every job it scheduled
     * have ended, so all of them can be held by work that does not end - and these tools are how an agent gets out
     * of that: they are admitted on slots of their own, not in the queue of the operations they are about. Among
     * them the call history, which every answer that leaves a call's outcome open, or says it did not start, sends
     * the agent to. And the BM activity report, which tells busy work from a jammed BM gate and is the tool for
     * exactly the case where every execution slot is held.
     */
    public static final Set<String> CONTROL_TOOLS = Set.of(CancelJobTool.NAME, EdtDialogTool.NAME,
        TerminateLaunchTool.NAME, GetJobStatusTool.NAME, GetServerStatusTool.NAME, GetMcpHistoryTool.NAME,
        GetBmActivityTool.NAME);

    /**
     * How many {@link #CONTROL_TOOLS} calls the HTTP transport runs at once, on slots of their own. A choice, not
     * derived from a resource: these tools read a status or ask for a cancellation and return.
     */
    public static final int CONTROL_SLOTS = 2;

    /**
     * How many {@link #CONTROL_TOOLS} calls may wait for one of those slots. A choice, not derived from a resource:
     * a call past it is answered "not started" at once, which a client may repeat safely.
     */
    public static final int CONTROL_QUEUE_LIMIT = 6;

    /** {@link #TOOL_QUEUE_WAIT_MS}; package-visible so a test can shorten it. */
    long toolQueueWaitMs = TOOL_QUEUE_WAIT_MS;

    /**
     * HTTP tool executions in flight and the calls waiting for one. A permit is taken when a {@code tools/call}
     * starts and given back only when its EDT operation has returned and its result was written - not when a
     * cancellation or a signal ends the client's wait - so the permits count operations, not waiters. It belongs to
     * this object, not to one start: the operations of a stopped listener still run, and a restarted one must
     * count them.
     */
    private final ToolLane executionLane = new ToolLane(EXECUTION_SLOTS, TOOL_QUEUE_LIMIT);

    /** The slots of {@code list_projects} and their queue; see {@link #LIST_PROJECTS_SLOTS}. */
    private final ToolLane listProjectsLane = new ToolLane(LIST_PROJECTS_SLOTS,
        LIST_PROJECTS_QUEUE_LIMIT, "slots for " + ListProjectsTool.NAME); //$NON-NLS-1$

    /** The slots of the {@link #CONTROL_TOOLS} and their queue. */
    private final ToolLane controlLane = new ToolLane(CONTROL_SLOTS, CONTROL_QUEUE_LIMIT,
        "control slots"); //$NON-NLS-1$

    /** Every lane of the HTTP tool calls. */
    private final List<ToolLane> lanes = List.of(executionLane, listProjectsLane, controlLane);

    /**
     * The HTTP tool calls of the live listener whose exchange is still owned by the call. One per listener:
     * stopping it closes the set, which ends the calls in it and refuses any handoff still on its way - each with
     * {@link #abortToolCall}.
     */
    private final AtomicReference<TrackedCalls> httpCalls =
        new AtomicReference<>(new TrackedCalls(this::abortToolCall));

    /** The clock of the cancellation marks; package-visible so a test can move it past their lifetime. */
    LongSupplier clock = System::currentTimeMillis;

    /**
     * How many HTTP tool calls whose answer - "not started", a cancellation's empty 202 - is on its way may own an
     * exchange beyond those that run or wait: the room of {@link #DEFERRED_EXCHANGE_LIMIT} above its lanes.
     * Headroom, not derived: any number is correct, since a call past the limit is answered by the thread of its
     * own request; 14 brings the common admission, {@link #TOOL_CALLS_TAKEN_ON}, up to 64.
     */
    private static final int ANSWERS_ON_THEIR_WAY = 14;

    /**
     * How many HTTP tool calls may own an exchange at once: the running and the waiting ones of every lane -
     * {@link #EXECUTION_SLOTS} and {@link #TOOL_QUEUE_LIMIT}, {@link #LIST_PROJECTS_SLOTS} and
     * {@link #LIST_PROJECTS_QUEUE_LIMIT}, {@link #CONTROL_SLOTS} and {@link #CONTROL_QUEUE_LIMIT} - and
     * {@link #ANSWERS_ON_THEIR_WAY}. A call past it is answered by the thread of its own request and takes nothing
     * on, so the exchanges and the request bodies kept until a delivery are bounded. A compile-time constant: it
     * sizes the delivery pool and the closer's queue as well.
     */
    public static final int DEFERRED_EXCHANGE_LIMIT = EXECUTION_SLOTS + TOOL_QUEUE_LIMIT
        + LIST_PROJECTS_SLOTS + LIST_PROJECTS_QUEUE_LIMIT + CONTROL_SLOTS + CONTROL_QUEUE_LIMIT
        + ANSWERS_ON_THEIR_WAY;

    /** The places of {@link #DEFERRED_EXCHANGE_LIMIT}: taken before a call takes its exchange on, free again once it is delivered. */
    private final Semaphore deferredExchanges = new Semaphore(DEFERRED_EXCHANGE_LIMIT);

    /**
     * How long an idle thread of a delivery pool stays, in s. A pool of {@link #boundedPool} starts a thread for
     * every task until it has all of its threads, idle ones notwithstanding, so it keeps about as many idle threads
     * as it was given tasks within this time: short, so a burst of deliveries does not leave a thread per place.
     */
    public static final long IDLE_DELIVERY_THREAD_S = ServerTiming.IDLE_DELIVERY_THREAD_S;

    /**
     * Delivers the outcomes of HTTP calls selected on threads that must not do socket I/O: the HTTP dispatch pool
     * (cancellation, a refusal to queue), the UI thread (signal), the timers (deadline, queue wait), a stopping
     * listener. A thread for every place of {@link #DEFERRED_EXCHANGE_LIMIT}, so a client that does not read
     * holds up nobody else's answer, and as many places in the queue in front of them. Every outcome handed here
     * belongs to a call that holds a place until its own delivery gives it back, at the end of that delivery's
     * task: so the outcomes queued, the one handed over and the deliveries still running are never more than the
     * places, and the queue always takes it. It refuses only when it cannot create a thread, or after it was shut
     * down. The calls of a transport without places deliver on an executor of their own
     * ({@link ActiveToolCall#deliveredOn}). Package-visible so a test can make it refuse.
     */
    ExecutorService deliveries = boundedPool(DEFERRED_EXCHANGE_LIMIT, "MCP-Tool-Delivery"); //$NON-NLS-1$

    /**
     * Closes, without writing, the exchange of an outcome no delivery executor took. One thread: a close
     * that hangs holds up other closes only. An HTTP exchange keeps its place until its close has run, so what
     * of them waits here is bounded by the places; what an executor of a call's own refuses after it was shut down
     * is closed at once (an IPC call has nothing to close), and past the queue the cleanup runs on the caller.
     * Package-visible so a test can make it refuse.
     */
    ExecutorService deliveryCloser = boundedPool(1, "MCP-Tool-Delivery-Close"); //$NON-NLS-1$

    /** Deadlines of deferred HTTP exchanges. */
    private final ScheduledThreadPoolExecutor deadlines = newDeadlineTimer();

    /**
     * How long the JDK's listener lets a response take, in s ({@code sun.net.httpserver.maxRspTime}, set in
     * {@link #start}). Past it the JDK closes the socket without running any of the call's cleanup.
     */
    static final long RESPONSE_TIMEOUT_S = ServerTiming.RESPONSE_TIMEOUT_S;

    /**
     * How long the JDK's listener lets a client take to send a request - its headers and its body - in s
     * ({@code sun.net.httpserver.maxReqTime}, set in {@link #start}). It bounds the reading of the request only:
     * the time a tool runs falls under {@link #RESPONSE_TIMEOUT_S}. Short, because a client that stalls holds a
     * thread before its {@code Host} and token are checked; long enough for the largest body over a slow link and a
     * wait for a request thread, which counts too.
     */
    static final long REQUEST_READ_TIMEOUT_S = 120L;

    /**
     * How long an HTTP tool call may own its exchange before a deadline response ends the wait: below
     * {@link #RESPONSE_TIMEOUT_S} by a margin that covers writing the response to a slow client and the JDK
     * timer's coarse tick.
     */
    public static final long DEFERRED_RESPONSE_DEADLINE_MS = ServerTiming.DEFERRED_RESPONSE_DEADLINE_MS;

    /** Delivery reserve, separate from every tool's bounded phases and cancellation cleanup. */
    public static final long TOOL_DELIVERY_RESERVE_MS = ServerTiming.TOOL_DELIVERY_RESERVE_MS;

    /** At most four outer bounded phases can each spend a never-started cancellation grace. */
    public static final long TOOL_CANCELLATION_RESERVE_MS = ServerTiming.TOOL_CANCELLATION_RESERVE_MS;

    /**
     * Maximum explicit tool wait, in seconds. Leave room within the HTTP response deadline for
     * admission, bounded cancellation cleanup and another 30 seconds for delivery. This
     * bounds the wait itself, not all work a tool may do before or after it.
     */
    public static final int MAX_TOOL_WAIT_SECONDS = ServerTiming.MAX_TOOL_WAIT_SECONDS;

    /** The deadline the next {@link #start} hands its handlers; package-visible so a test can shorten it. */
    long deferredResponseDeadlineMs = DEFERRED_RESPONSE_DEADLINE_MS;

    /** Creates the tool worker threads; package-visible so a test can make the start fail. */
    ThreadFactory toolWorkerThreads = InterruptibleToolExecutor.DEFAULT_WORKER_THREADS;

    /**
     * The host's shutdown channel, or {@code null} when this host has none. Armed only by the
     * headless application: the windowed IDE must never be closed by a client's request, so it
     * leaves this empty and the notification is refused in the log.
     */
    private final AtomicReference<HostShutdown> hostShutdown = new AtomicReference<>();

    /** Whether the shutdown channel has already been fired; a repeat request is a no-op. */
    private final AtomicBoolean hostShutdownRequested = new AtomicBoolean();

    /**
     * The threads of {@link #mainExecutor}: every request but a GET stream is read on one, and a {@code tools/call}
     * holds it only until it handed its exchange to a worker of its own.
     */
    private static final int REQUEST_THREADS = 8;

    /**
     * The requests that may wait for one of {@link #REQUEST_THREADS}: a memory bound, not a load policy - nothing is
     * shed before its method is known, and a request past it is dropped by the JDK, which closes its connection.
     */
    private static final int REQUEST_QUEUE_LIMIT = 200;

    /** The SSE streams open at once: each holds a thread of {@link #sseExecutor} while it lasts; one more is answered 503. */
    private static final int SSE_STREAMS = 10;

    /** How long an idle thread of {@link #mainExecutor} or {@link #sseExecutor} stays, in s. */
    private static final long IDLE_REQUEST_THREAD_S = 60L;

    /** Main thread pool for POST/OPTIONS/DELETE requests */
    private ThreadPoolExecutor mainExecutor;

    /** Dedicated thread pool for long-lived SSE connections (isolated from main request pool) */
    private ExecutorService sseExecutor;

    /**
     * Starts the MCP server on the specified port; a running listener is stopped first.
     * 
     * @param port the port number
     * @param reason the initiator, logged before anything is stopped or bound
     * @throws IOException if startup fails, or if the configuration would expose an
     *             unauthenticated server to the network (see {@link #remoteBindRefusal})
     */
    @Override
    public synchronized void start(int port, ServerLifecycleReason reason) throws IOException
    {
        Activator.logInfo("MCP Server start requested: " + reason.initiator()); //$NON-NLS-1$
        start(port, (McpProtocolHandler) null);
    }

    /**
     * Starts the server with a given dispatcher. Package-visible so a test can drive the real listener,
     * dispatch pool and handlers against a dispatcher whose tool calls it controls; port {@code 0}
     * binds a free port, which {@link #boundPort} then reports.
     *
     * @param port the port number, or {@code 0} for any free port
     * @param dispatcher the protocol handler, or {@code null} for the real one
     */
    synchronized void start(int port, McpProtocolHandler dispatcher) throws IOException
    {
        // ONE read of the configuration decides both the refusal and the bind address below.
        // Reading the preference twice would let a flip in between bind every interface on a
        // snapshot that had just been validated as loopback.
        BindConfig config = readBindConfig();

        // Fail CLOSED, and before anything is torn down or bound: a running server keeps
        // running, and a refused start never reaches the listening socket.
        String refusal = remoteBindRefusal(config.allowRemote, config.authToken, port);
        if (refusal != null)
        {
            throw new IOException(refusal);
        }

        if (running)
        {
            stopListener();
        }

        // Register tools
        registerTools();
        
        // Create protocol handler
        McpProtocolHandler protocolHandler = dispatcher != null ? dispatcher : new McpProtocolHandler();

        this.port = port;

        // Configure HTTP server idle interval (seconds) to prevent premature connection drops
        // This sets the time the server waits before closing idle connections
        System.setProperty("sun.net.httpserver.idleInterval", "300"); //$NON-NLS-1$ //$NON-NLS-2$
        // Increase max idle connections to handle concurrent MCP clients
        System.setProperty("sun.net.httpserver.maxIdleConnections", "32"); //$NON-NLS-1$ //$NON-NLS-2$
        System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(REQUEST_READ_TIMEOUT_S)); //$NON-NLS-1$
        // Increase max response time to allow large responses (10 minutes)
        System.setProperty("sun.net.httpserver.maxRspTime", String.valueOf(RESPONSE_TIMEOUT_S)); //$NON-NLS-1$

        // Bind to loopback only by default: the tool surface includes arbitrary-BSL
        // (evaluate_expression) and destructive tools, so it must not be reachable
        // from the network unless explicitly opted in. Set PREF_ALLOW_REMOTE_ACCESS
        // to expose on all interfaces (it REQUIRES PREF_AUTH_TOKEN - see the refusal above).
        // This is the snapshot that passed that refusal, not a fresh read.
        boolean allowRemote = config.allowRemote;
        InetSocketAddress bindAddress = allowRemote
            ? new InetSocketAddress(port)
            : new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
        server = HttpServer.create(bindAddress, 0);
        Activator.logInfo("MCP Server binding to " //$NON-NLS-1$
            + (allowRemote ? "all interfaces (remote access enabled)" : "loopback only") //$NON-NLS-1$ //$NON-NLS-2$
            + " on port " + port); //$NON-NLS-1$

        // MCP endpoints. The transport handlers read the live executors and
        // execution state back through this server instance.
        InterruptibleToolExecutor interruptibleExecutor =
            new InterruptibleToolExecutor(this, protocolHandler, toolWorkerThreads);
        // The handler is told what kind of listener it serves, once. Asking the server per
        // request instead would race its own shutdown: a request admitted through the remote
        // listener could read "loopback" while stop() is closing the socket, and with the token
        // erased that answer authorizes it.
        long deadline = deferredResponseDeadlineMs;
        TrackedCalls listenerCalls = new TrackedCalls(this::abortToolCall);
        httpCalls.set(listenerCalls);
        server.createContext("/mcp", //$NON-NLS-1$
            guard(new McpHttpHandler(this, protocolHandler, interruptibleExecutor, allowRemote, null, deadline, listenerCalls),
                allowRemote, server.getAddress().getPort(), false));
        server.createContext("/mcp/plaintext", //$NON-NLS-1$
            guard(new McpHttpHandler(this, protocolHandler, interruptibleExecutor, allowRemote, true, deadline, listenerCalls),
                allowRemote, server.getAddress().getPort(), false));
        // The same snapshot the handler got, kept so the preferences page can tell whether the
        // endpoint it advertises is one this listener would still serve.
        boundRemotely = allowRemote;
        server.createContext("/health", guard(new HealthHandler(), allowRemote, server.getAddress().getPort(), false)); //$NON-NLS-1$

        // Main thread pool for POST/OPTIONS/DELETE requests (finite-duration only): a tools/call
        // hands its exchange to its own worker and returns, so no request holds a thread while a
        // tool runs. Overload protection:
        //   1. Tool calls: at most EXECUTION_SLOTS run at once; up to TOOL_QUEUE_LIMIT more
        //      wait for a permit without holding a thread, and are answered "not started" after
        //      TOOL_QUEUE_WAIT_MS or when the queue is full. A cancellation is never shed.
        //   2. REQUEST_QUEUE_LIMIT - a memory safety net, see there.
        // SSE (the only infinite-duration request type) is handled by the dedicated
        // sseExecutor and never enters this pool.
        // Daemon threads: a worker still handling a request at EDT shutdown
        // must not keep the JVM alive after the workbench has closed (#135).
        mainExecutor = DaemonThreads.pool(REQUEST_THREADS, new LinkedBlockingQueue<>(REQUEST_QUEUE_LIMIT),
            IDLE_REQUEST_THREAD_S, DaemonThreads.numbered("MCP-Main")); //$NON-NLS-1$
        server.setExecutor(mainExecutor);

        // Dedicated bounded pool for SSE streams (long-lived heartbeat connections).
        // SSE_STREAMS concurrent SSE connections at most prevents unbounded thread growth.
        // SynchronousQueue ensures immediate handoff; rejection is caught in
        // handleSseInDedicatedPool() and returned as HTTP 503.
        sseExecutor = DaemonThreads.pool(SSE_STREAMS, new SynchronousQueue<>(), IDLE_REQUEST_THREAD_S,
            DaemonThreads.numbered("MCP-SSE")); //$NON-NLS-1$
        server.start();
        running = true;
        
        Activator.logInfo("MCP Server started on port " + port); //$NON-NLS-1$
    }

    /**
     * Why a start must be refused, or {@code null} when this configuration is safe to start.
     * <p>
     * Remote access binds every interface, and the tool surface includes arbitrary BSL
     * ({@code evaluate_expression}) and destructive tools. The shared-token check in
     * {@code HttpAuthorization.isAuthorized} is the only thing standing in front of it, and that check
     * is a no-op while the token is empty - so an opt-in to remote access with no token used to
     * degrade, on a log warning nobody reads, into an unauthenticated remote shell. It is refused
     * instead. A loopback bind is unaffected: the token stays optional there.
     * <p>
     * Pure and package-visible so the decision is unit-testable without a preference store.
     *
     * @param allowRemote whether {@code PREF_ALLOW_REMOTE_ACCESS} is set
     * @param authToken the configured {@code PREF_AUTH_TOKEN} (may be {@code null})
     * @param port the port the server would listen on, named in the message
     * @return the actionable refusal, or {@code null} when the start may proceed
     */
    static String remoteBindRefusal(boolean allowRemote, String authToken, int port)
    {
        // What counts as "a token is set" is HttpAuthorization's definition, not a second one:
        // a value this refusal accepted but the authorizer could never match would bind the
        // port remotely and then reject every request.
        if (!allowRemote || !HttpAuthorization.normalizeToken(authToken).isEmpty())
        {
            return null;
        }
        // Both callers frame this message themselves ("Failed to start MCP Server: ..."), so it
        // states the cause and the remedy without restating that the start failed.
        return "remote access is enabled but no auth token is set, so port " //$NON-NLS-1$
            + port + " would accept every tool call - including arbitrary BSL execution - from any " //$NON-NLS-1$
            + "host that can reach it. Fix it in EDT Preferences \u2192 MCP Server \u2192 General: " //$NON-NLS-1$
            + "set an auth token, or turn 'Allow remote access' off to listen on loopback only."; //$NON-NLS-1$
    }

    /** The bind-relevant configuration, read together so one decision cannot mix two reads. */
    static final class BindConfig
    {
        final boolean allowRemote;
        final String authToken;

        BindConfig(boolean allowRemote, String authToken)
        {
            this.allowRemote = allowRemote;
            this.authToken = authToken;
        }
    }

    /**
     * Reads the bind-relevant preferences in one go. Package-visible and overridable so a test can
     * supply a configuration without a preference store - {@link #start} and {@link #restart} are
     * otherwise undrivable headlessly, and what they owe is an ORDER, not a value.
     *
     * @return the current configuration; {@code allowRemote} is false and the token {@code null}
     *         when there is no preference store (headless, or a shutdown race)
     */
    BindConfig readBindConfig()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
        {
            return new BindConfig(false, null);
        }
        return new BindConfig(
            activator.getPreferenceStore().getBoolean(PreferenceConstants.PREF_ALLOW_REMOTE_ACCESS),
            activator.getPreferenceStore().getString(PreferenceConstants.PREF_AUTH_TOKEN));
    }

    /**
     * Registers all MCP tools. Package-private so Activator can call it early
     * to populate descriptions for the preferences UI even if the server hasn't started.
     */
    void registerTools()
    {
        BuiltInToolRegistrar.registerAll(McpToolRegistry.getInstance());
    }

    /**
     * How long {@link #stop} lets the listener's exchanges end before it closes their connections, in seconds. The
     * deferred calls were just handed their "not started" or "outcome unknown" answer, which their delivery threads
     * write in milliseconds: this bounds a client that reads it slower, and how long the caller of a stop - a restart
     * from the preferences page among them - waits for that. The proxy's own stop grace bounds the same for its own
     * clients and is not tied to this one: neither stop waits for the other.
     */
    private static final int STOP_GRACE_SECONDS = 1;

    /**
     * Stops the MCP server.
     *
     * @param reason the initiator, logged before the listener goes
     */
    @Override
    public synchronized void stop(ServerLifecycleReason reason)
    {
        if (server != null)
        {
            Activator.logInfo("MCP Server stop requested: " + reason.initiator()); //$NON-NLS-1$
        }
        stopListener();
    }

    /** Stops the listener without naming an initiator; callers log theirs first. */
    synchronized void stopListener()
    {
        if (server != null)
        {
            // The deferred exchanges belong to this listener: answer them before it goes - "not started" or
            // "outcome unknown" - so their client learns what became of its call and their cleanup (delivery
            // lease, registration, deadline) runs instead of the socket just vanishing. Their EDT operations
            // keep running and keep their permits until they return.
            abortDeferredHttpCalls();
            server.stop(STOP_GRACE_SECONDS);
            server = null;
            running = false;
            // Nothing is bound any more, so nothing is bound remotely. Leaving it set would have
            // the preferences page warn about a listener that no longer exists.
            boundRemotely = false;
            if (mainExecutor != null)
            {
                mainExecutor.shutdownNow();
                mainExecutor = null;
            }
            if (sseExecutor != null)
            {
                sseExecutor.shutdownNow();
                sseExecutor = null;
            }
            Activator.logInfo("MCP Server stopped"); //$NON-NLS-1$
        }
    }

    /**
     * Arms the client-requested shutdown channel, or disarms it with {@code null}.
     * <p>
     * The test client's belief that the host can be stopped is a property of the host, not of
     * the notification: this is the only place that decides it. Arming resets the one-shot guard,
     * so a host started again in the same JVM accepts a fresh request.
     *
     * @param shutdown the action that begins a clean shutdown, or {@code null} to refuse the
     *            notification
     */
    public void setHostShutdown(HostShutdown shutdown)
    {
        hostShutdown.set(shutdown);
        hostShutdownRequested.set(false);
    }

    /**
     * The armed shutdown channel: an accepted request begins a clean shutdown and delivers its
     * result to the completion callback. A host with no channel refuses the request instead, and
     * that refusal must never be mistaken for "stopping, kill it" - an interactive EDT has none.
     */
    public interface HostShutdown
    {
        /**
         * @param completion receives the result of the workspace cleanup once the host finishes
         */
        void accept(Consumer<Boolean> completion);
    }

    /**
     * Whether this host will honour a shutdown request. Checked before the request is made, so the
     * caller can answer the client first: the receipt must reach it before the host starts
     * closing, or the answer races the teardown it describes.
     *
     * @return whether a shutdown channel is armed
     */
    public boolean hostShutdownArmed() { return hostShutdown.get() != null; }

    /**
     * Begins a clean host shutdown on a client's request ({@code notifications/host_shutdown}).
     * <p>
     * Idempotent and safe to call from any transport thread: the first request runs the action,
     * every later one is logged and still answered as accepted, so a client that repeats itself
     * can never start a second closing cycle and is never told to kill a host that is closing.
     * <p>
     * The action is expected to signal the shutdown and return, not to block until the host has
     * exited: the caller is the connection that will close as the host goes down.
     *
     * @param completion receives the cleanup result once the host finishes
     * @return whether this host accepted the request; {@code false} means it keeps running
     */
    public boolean requestHostShutdown(Consumer<Boolean> completion)
    {
        var shutdown = hostShutdown.get();
        if (shutdown == null)
        {
            Activator.logInfo("Client requested host shutdown (" + McpConstants.METHOD_HOST_SHUTDOWN
                + "), but this host has no shutdown channel; the request is refused."); //$NON-NLS-1$
            return false;
        }
        if (!hostShutdownRequested.compareAndSet(false, true))
        {
            // A repeat is not refused and does not start a second cycle: the host is already going
            // down, and answering "refused" would tell the caller to kill a process that is
            // cleaning up. The repeat gets no completion callback - the first request owns it.
            Activator.logInfo("Client repeated host shutdown (" + McpConstants.METHOD_HOST_SHUTDOWN
                + ") while already stopping; the repeat is acknowledged as accepted."); //$NON-NLS-1$
            return true;
        }
        shutdown.accept(completion);
        return true;
    }

    /**
     * Restarts the MCP server. A configuration that {@link #remoteBindRefusal} rejects is refused
     * here, with the running server untouched.
     *
     * @param port the port number
     * @param reason the initiator, logged before anything is stopped
     * @throws IOException if restart fails, or if the new configuration would expose an
     *             unauthenticated server to the network - in which case nothing was stopped
     */
    @Override
    public void restart(int port, ServerLifecycleReason reason) throws IOException
    {
        Activator.logInfo("MCP Server restart requested: " + reason.initiator()); //$NON-NLS-1$
        // Decided BEFORE stop(), not inside start(): the preferences page persists the new
        // settings and then restarts, so a reconfiguration that cannot be started would
        // otherwise take a healthy loopback listener offline and report the refusal afterwards.
        // start() checks again on its own snapshot; this one only keeps the running server alive.
        BindConfig config = readBindConfig();
        String refusal = remoteBindRefusal(config.allowRemote, config.authToken, port);
        if (refusal != null)
        {
            throw new IOException(refusal);
        }

        stopListener();
        start(port, (McpProtocolHandler) null);
    }

    /**
     * Checks if the server is running.
     * 
     * @return true if server is running
     */
    public boolean isRunning()
    {
        return running;
    }


    /**
     * Returns the current port.
     *
     * @return port number
     */
    public int getPort()
    {
        return port;
    }

    /**
     * The port the live listener actually bound - the OS-chosen one after {@code start(0, ...)}.
     *
     * @return the bound port, or {@code -1} when stopped
     */
    synchronized int boundPort()
    {
        return server != null ? server.getAddress().getPort() : -1;
    }

    /**
     * Whether the running listener accepts connections from other hosts.
     * <p>
     * This is the bind SNAPSHOT, not {@code PREF_ALLOW_REMOTE_ACCESS}: the preference can be
     * changed without a restart, and it is the snapshot that {@code HttpAuthorization.isAuthorized}
     * decides on. Reading the preference instead would warn about a remote listener the moment
     * the box was ticked (before any restart made one) and stay silent about a remote listener
     * whose box has since been unticked - both backwards.
     * </p>
     *
     * @return true when the live listener is bound to every interface; false when it is loopback
     *         only, and when no server is running
     */
    public boolean isBoundRemotely()
    {
        return boundRemotely;
    }

    /**
     * Returns the main request thread pool (POST/OPTIONS/DELETE). Used by the
     * transport handler for admission control. May be {@code null} when stopped.
     *
     * @return the main executor or null
     */
    public ThreadPoolExecutor getMainExecutor()
    {
        return mainExecutor;
    }

    /**
     * Returns the dedicated SSE thread pool. Used by the transport handler to
     * offload long-lived SSE streams. May be {@code null} when stopped.
     *
     * @return the SSE executor or null
     */
    public ExecutorService getSseExecutor()
    {
        return sseExecutor;
    }

    /**
     * Returns the request count.
     * 
     * @return number of requests processed
     */
    public long getRequestCount()
    {
        return requestCount.get();
    }

    /**
     * Increments the request counter.
     */
    public void incrementRequestCount()
    {
        requestCount.incrementAndGet();
    }

    /**
     * Returns the currently executing tool name.
     * 
     * @return tool name or null if no tool is executing
     */
    public String getCurrentToolName()
    {
        ActiveToolCall call = activeToolCall.get();
        return call != null ? call.getToolName() : null;
    }

    /** Binds the transport's invocation before dispatch on its execution thread. */
    public void bindToolCall(ActiveToolCall call) { executingToolCall.set(call); }

    /** Removes only this thread's invocation binding. */
    public void unbindToolCall() { executingToolCall.remove(); }

    /** Returns the invocation being dispatched on this thread. */
    public ActiveToolCall getExecutingToolCall() { return executingToolCall.get(); }

    /**
     * Checks if a tool is currently executing.
     * 
     * @return true if a tool is executing
     */
    public boolean isToolExecuting()
    {
        return getCurrentToolName() != null;
    }

    /**
     * Returns the elapsed time in seconds since tool execution started.
     * 
     * @return elapsed seconds or 0 if no tool is executing
     */
    public long getToolExecutionSeconds()
    {
        ActiveToolCall call = activeToolCall.get();
        if (call != null)
        {
            return call.getElapsedSeconds();
        }
        return 0;
    }

    /**
     * Sets a user signal for the current operation.
     * This signal will be included in the tool response.
     * 
     * @param call the invocation selected by the user
     * @param signal the user signal
     */
    public void setUserSignal(ActiveToolCall call, UserSignal signal)
    {
        if (call != null) { call.setUserSignal(signal); }
    }

    /**
     * Publishes a call that is being started as the interrupt target, replacing the current one - unless it has
     * already ended: then nothing is published and the current target stays, so an ended call never displaces
     * a live one. A target that is replaced is not put back when the newer call ends.
     *
     * @param toolCall the call being started
     */
    public void publishActiveToolCall(ActiveToolCall toolCall)
    {
        // Under the same lock as clearActiveToolCall: a call that ended before this point is never shown,
        // and one that ends after it is cleared by its own cleanup, never in between.
        synchronized (activeToolCallLock)
        {
            if (!toolCall.hasResponded())
            {
                activeToolCall.set(toolCall);
            }
        }
    }

    /**
     * Gets the active tool call.
     * 
     * @return the active tool call or null
     */
    public ActiveToolCall getActiveToolCall()
    {
        return activeToolCall.get();
    }

    /**
     * Clears the interrupt target only if it still belongs to this call.
     *
     * @param toolCall the call being finished or interrupted
     */
    public void clearActiveToolCall(ActiveToolCall toolCall)
    {
        synchronized (activeToolCallLock)
        {
            this.activeToolCall.compareAndSet(toolCall, null);
        }
    }

    /**
     * Interrupts the current tool call with a user signal.
     * Sends the signal response immediately and returns control to the agent.
     * This method is thread-safe.
     * 
     * @param signal the user signal
     * @return true if the call was interrupted successfully
     */
    public boolean interruptToolCall(UserSignal signal)
    {
        return interruptToolCall(this.activeToolCall.get(), signal);
    }

    /**
     * Makes a call reachable by {@code notifications/cancelled} from its session - unless that session
     * already cancelled it (the mark is consumed), or another of its calls still under way holds the same request
     * id: then the call is not registered, and the caller must not start the operation. A call holds its id until its
     * outcome is selected ({@link ActiveToolCall#hasResponded}), though it stays registered until it is delivered.
     *
     * @param session the HTTP session id or the IPC connection; {@code null} leaves the call unregistered
     * @param call the call, unregistered when it has no request id
     * @return {@link CancellationSlots.Registration#REGISTERED}, also for a call left unregistered; otherwise why
     *         the call must not start
     */
    public CancellationSlots.Registration registerToolCall(Object session, ActiveToolCall call)
    {
        return callSlots.claim(session, WireIds.key(call.getRequestId()), call);
    }

    /**
     * @param session the session of a call not registered yet
     * @param requestId its request id
     * @return whether another call of that session still under way holds that request id, as
     *         {@link #registerToolCall} would find it
     */
    public boolean holdsToolCallId(Object session, Object requestId)
    {
        return callSlots.holds(session, WireIds.key(requestId));
    }

    /** Removes the call registered by {@link #registerToolCall}, leaving a newer call with the same key. */
    public void unregisterToolCall(Object session, ActiveToolCall call)
    {
        callSlots.unregister(session, WireIds.key(call.getRequestId()), call);
    }

    /**
     * Handles {@code notifications/cancelled}: ends the named call without a response, or - when the
     * call has not arrived yet - marks it so that it never starts. The EDT operation of a call already
     * running is not stopped. Performs no I/O on the calling thread.
     *
     * @param session the session the notification arrived on
     * @param requestId {@code params.requestId} of the notification
     * @return true if a call in progress was found and this cancellation ended it
     */
    public boolean cancelToolCall(Object session, Object requestId)
    {
        ActiveToolCall call = callSlots.cancel(session, WireIds.key(requestId));
        return call != null && endCancelled(call);
    }

    /**
     * Ends the tool calls of a session that still wait for an execution permit: none of them starts. They
     * leave their queue in one step, under its lock, so a permit freeing meanwhile cannot start one of them.
     *
     * @param session the HTTP session that was closed
     */
    public void endQueuedCallsOf(Object session)
    {
        for (ToolLane lane : lanes)
        {
            for (ActiveToolCall waiting : lane.removeQueuedOf(session))
            {
                endCancelled(waiting);
            }
        }
    }

    /**
     * Takes one of the {@link #DEFERRED_EXCHANGE_LIMIT} places for a call that is about to own its exchange.
     *
     * @return false when none is free: the call must be answered without taking its exchange on
     */
    public boolean reserveDeferredExchange()
    {
        return deferredExchanges.tryAcquire();
    }

    /** Gives back the place taken by {@link #reserveDeferredExchange}, once its call was delivered. */
    public void releaseDeferredExchange()
    {
        deferredExchanges.release();
    }

    /** @return how many places for deferred exchanges are free; package-visible for tests */
    int freeDeferredExchanges()
    {
        return deferredExchanges.availablePermits();
    }

    /**
     * Drops the cancellation marks of a session that was closed: its ids can no longer arrive.
     *
     * @param session the closed session
     */
    public void forgetCancellations(Object session)
    {
        callSlots.forget(session);
    }

    /** @return how many deadline and queue-wait timers are scheduled; package-visible for tests */
    int scheduledTimers()
    {
        return deadlines.getQueue().size();
    }

    /** @return how many early-cancellation marks are kept; package-visible for tests */
    int cancellationMarkCount()
    {
        return callSlots.markCount();
    }

    /** @return how many calls are registered for cancellation; package-visible for tests */
    int registeredCallCount()
    {
        return callSlots.registeredCount();
    }

    /**
     * The permits an HTTP tool call must take, and their queue: the one place that decides it.
     *
     * @param toolName the tool the call names
     * @return the slots of {@code list_projects} for that tool, the control slots for one of the
     *         {@link #CONTROL_TOOLS}, the execution slots for any other
     */
    public ToolLane laneFor(String toolName)
    {
        if (ListProjectsTool.NAME.equals(toolName))
        {
            return listProjectsLane;
        }
        return toolName != null && CONTROL_TOOLS.contains(toolName) ? controlLane : executionLane;
    }

    /** @return how long an HTTP tool call waits for a permit, in ms */
    public long getToolQueueWaitMs()
    {
        return toolQueueWaitMs;
    }

    /**
     * The HTTP calls of the live listener whose exchange is still owned by the call; a test seam, and what the
     * handlers built without a listener of their own track their calls in.
     *
     * @return the calls
     */
    public TrackedCalls getDeferredHttpCalls()
    {
        return httpCalls.get();
    }

    /**
     * The abort action of the HTTP listener's calls ({@link TrackedCalls}): ends a call that was stopped by its
     * listener, or refused because the listener closed first, if it has no outcome yet. It is answered whether its
     * operation had begun ({@link ActiveToolCall#selectAborted}), and the answer is delivered off the calling thread.
     *
     * @param call the call
     */
    private void abortToolCall(ActiveToolCall call)
    {
        ActiveToolCall.handOver(call.selectAborted(), call, this::deliverLater);
    }

    /**
     * Ends a call as cancelled, if it has no outcome yet: nothing is sent for it, the selection retires what the
     * call was published to, and the delivery runs off the calling thread.
     *
     * @param call the call
     * @return true if this ended the call; false if it had ended another way
     */
    public boolean endCancelled(ActiveToolCall call)
    {
        return ActiveToolCall.handOver(call.select(ActiveToolCall.Outcome.CANCELLED, null), call, this::deliverLater);
    }

    /**
     * Delivers a selected outcome off the calling thread. Never blocks and never writes on the calling
     * thread, whatever happens.
     *
     * @param call the call whose selection won
     */
    public void deliverLater(ActiveToolCall call)
    {
        Executor own = call.deliveredOn();
        try
        {
            (own != null ? own : deliveries).execute(call::deliver);
        }
        catch (RuntimeException | OutOfMemoryError e)
        {
            // No delivery thread can be created, or the executor was shut down (an IPC connection's, once it closed).
            // The caller is a dispatch thread, the UI thread or a timer and must not write to a socket, so the
            // call ends unanswered: its exchange is closed elsewhere without a write, and its cleanup runs after.
            call.abandonDelivery(deliveryCloser);
        }
    }

    /**
     * Schedules a deadline.
     *
     * @param task what to run when it passes
     * @param delayMillis the delay
     * @return the handle; {@code cancel(false)} it once the call has ended
     */
    public ScheduledFuture<?> scheduleDeadline(Runnable task, long delayMillis)
    {
        return deadlines.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void abortDeferredHttpCalls()
    {
        // Closing the set and taking its calls is one step: a handoff still on its way is refused, and so is
        // a call of this listener that gets its permit only now - neither starts. Each is ended by
        // abortToolCall, whose delivery runs off this thread, which holds the server's monitor.
        httpCalls.get().close();
    }

    /**
     * A pool of delivery threads: {@code threads} of them, and a queue of {@link #DEFERRED_EXCHANGE_LIMIT} tasks in
     * front of them. An idle thread goes after {@link #IDLE_DELIVERY_THREAD_S}.
     * <p>
     * For {@link #deliveries} and {@link #deliveryCloser} that queue is the most that can be outstanding: every task
     * belongs to an HTTP call that holds one of the places until its delivery, or its close, has run. The calls of
     * an IPC connection hold no place and are not delivered here: the connection has a pool of its own, whose queue
     * takes every outcome selected off a call's worker (a result is written by the worker itself) and whose reader
     * holds new calls instead
     * ({@link com.ditrix.edt.mcp.server.transport.IpcConnection#UNDELIVERED_OUTCOMES}).
     *
     * @param threads how many tasks run at once
     * @param name what the threads' names start with
     * @return the pool
     */
    public static ExecutorService boundedPool(int threads, String name)
    {
        return DaemonThreads.pool(threads, new LinkedBlockingQueue<>(DEFERRED_EXCHANGE_LIMIT), IDLE_DELIVERY_THREAD_S,
            DaemonThreads.numbered(name));
    }

    private static ScheduledThreadPoolExecutor newDeadlineTimer()
    {
        return DaemonThreads.timer(DaemonThreads.numbered("MCP-Tool-Deadline"), IDLE_DELIVERY_THREAD_S); //$NON-NLS-1$
    }

    /**
     * Interrupts the selected invocation, even if another call has since started. The signal is
     * selected here and written off the calling thread: the caller is the UI thread, and a slow client
     * must not freeze the workbench.
     *
     * @return true if the signal won; false if the call had already ended another way
     */
    public boolean interruptToolCall(ActiveToolCall call, UserSignal signal)
    {
        return call != null && ActiveToolCall.handOver(call.selectSignal(signal), call, this::deliverLater);
    }
}
