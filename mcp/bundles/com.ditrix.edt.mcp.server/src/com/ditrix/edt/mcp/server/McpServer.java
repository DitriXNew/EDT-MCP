/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.tools.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.transport.HealthHandler;
import com.ditrix.edt.mcp.server.transport.HttpTransport;
import com.ditrix.edt.mcp.server.transport.InterruptibleToolExecutor;
import com.ditrix.edt.mcp.server.transport.McpHttpHandler;
import com.ditrix.edt.mcp.server.transport.ToolAdmission;
import com.ditrix.edt.mcp.server.transport.TrackedCalls;
import com.sun.net.httpserver.HttpServer;

/**
 * MCP Server for EDT.
 * Provides HTTP endpoint for MCP clients.
 */
public class McpServer
{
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

    /**
     * One cell per (session, request id): either the call in progress, so that
     * {@code notifications/cancelled} reaches the call it names, or the mark of a cancellation that
     * arrived before its call - concurrent POSTs reach the server in any order. A request id is unique
     * only within its session, hence the pair. Registration and cancellation both go through
     * {@link ConcurrentHashMap#compute} on the cell, so neither can slip between the other's lookup and
     * its write.
     */
    private final ConcurrentHashMap<List<Object>, Slot> callSlots = new ConcurrentHashMap<>();

    /** The content of a {@link #callSlots} cell. */
    private sealed interface Slot permits Registered, Cancelled { }

    /** A call in progress; equal only to the same call, so cleanup by identity cannot remove a newer one. */
    private record Registered(ActiveToolCall call) implements Slot { }

    /** A cancellation that arrived before its call, with its arrival time in ms. */
    private record Cancelled(long at) implements Slot { }

    /** How many {@link Cancelled} marks the cells hold. */
    private final AtomicInteger cancellationMarks = new AtomicInteger();

    private static final long EARLY_CANCELLATION_TTL_MS = 10_000L;

    private static final int EARLY_CANCELLATION_LIMIT = 256;

    /**
     * The longest string request id an early-cancellation mark keeps. A mark holds its id; a longer one -
     * no client needs it - would let 256 marks hold megabytes each. Such a cancellation still reaches a
     * call that is already registered.
     */
    static final int EARLY_CANCELLATION_MAX_ID_CHARS = 1024;

    /** How many tool operations the HTTP transport runs at once. */
    public static final int TOOL_EXECUTION_PERMITS = 8;

    /** How many HTTP tool calls may wait for a permit: with the 8 running, 50 in all, as before the permits. */
    public static final int TOOL_QUEUE_LIMIT = 42;

    /** How long an HTTP tool call waits for a permit before it is answered "not started", in ms. */
    public static final long TOOL_QUEUE_WAIT_MS = 30_000L;

    /** {@link #TOOL_QUEUE_WAIT_MS}; package-visible so a test can shorten it. */
    long toolQueueWaitMs = TOOL_QUEUE_WAIT_MS;

    /**
     * HTTP tool executions in flight and the calls waiting for one. A permit is taken when a {@code tools/call}
     * starts and given back only when its EDT operation has returned and its result was written - not when a
     * cancellation or a signal ends the client's wait - so "8" counts operations, not waiters. It belongs to
     * this object, not to one start: the operations of a stopped listener still run, and a restarted one must
     * count them.
     */
    private final ToolAdmission toolPermits = new ToolAdmission(TOOL_EXECUTION_PERMITS, TOOL_QUEUE_LIMIT);

    /**
     * The HTTP tool calls of the live listener whose exchange is still owned by the call. One per listener:
     * stopping it closes the set, which ends the calls in it and refuses any handoff still on its way.
     */
    private volatile TrackedCalls httpCalls = new TrackedCalls();

    /** When marks were last pruned by age, in {@link #clock} ms. */
    private final AtomicLong lastMarkPrune = new AtomicLong();

    /** The clock of the cancellation marks; package-visible so a test can move it past their lifetime. */
    LongSupplier clock = System::currentTimeMillis;

    /**
     * Delivers outcomes selected on threads that must not do socket I/O: the HTTP dispatch pool
     * (cancellation), the UI thread (signal), the deadline timer. Each call delivers once, so the
     * number of threads is bounded by the calls in flight.
     */
    private final ExecutorService deliveries = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 30L, TimeUnit.SECONDS,
        new SynchronousQueue<>(), daemon("MCP-Tool-Delivery")); //$NON-NLS-1$

    /** Deadlines of deferred HTTP exchanges. */
    private final ScheduledThreadPoolExecutor deadlines = newDeadlineTimer();

    /**
     * How long an HTTP tool call may own its exchange before a deadline response ends the wait. Below
     * the JDK's own {@code sun.net.httpserver.maxRspTime} (600 s, set in {@link #start}), which closes
     * the socket without running any of the call's cleanup; the margin covers writing the response to
     * a slow client and the JDK timer's coarse tick.
     */
    public static final long DEFERRED_RESPONSE_DEADLINE_MS = 570_000L;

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

    /** Main thread pool for POST/OPTIONS/DELETE requests */
    private ThreadPoolExecutor mainExecutor;

    /** Dedicated thread pool for long-lived SSE connections (isolated from main request pool) */
    private ExecutorService sseExecutor;

    /**
     * Starts the MCP server on the specified port.
     * 
     * @param port the port number
     * @throws IOException if startup fails, or if the configuration would expose an
     *             unauthenticated server to the network (see {@link #remoteBindRefusal})
     */
    public synchronized void start(int port) throws IOException
    {
        start(port, null);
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
            stop();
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
        // Increase max request time to allow long-running tool operations (10 minutes)
        System.setProperty("sun.net.httpserver.maxReqTime", "600"); //$NON-NLS-1$ //$NON-NLS-2$
        // Increase max response time to allow large responses (10 minutes)
        System.setProperty("sun.net.httpserver.maxRspTime", "600"); //$NON-NLS-1$ //$NON-NLS-2$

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
        TrackedCalls listenerCalls = new TrackedCalls();
        httpCalls = listenerCalls;
        server.createContext("/mcp", //$NON-NLS-1$
            new McpHttpHandler(this, protocolHandler, interruptibleExecutor, allowRemote, null, deadline, listenerCalls));
        server.createContext("/mcp/plaintext", //$NON-NLS-1$
            new McpHttpHandler(this, protocolHandler, interruptibleExecutor, allowRemote, true, deadline, listenerCalls));
        // The same snapshot the handler got, kept so the preferences page can tell whether the
        // endpoint it advertises is one this listener would still serve.
        boundRemotely = allowRemote;
        server.createContext("/health", new HealthHandler()); //$NON-NLS-1$

        // Main thread pool for POST/OPTIONS/DELETE requests (finite-duration only): a tools/call
        // hands its exchange to its own worker and returns, so no request holds a thread while a
        // tool runs. Overload protection:
        //   1. Tool calls: at most TOOL_EXECUTION_PERMITS run at once; up to TOOL_QUEUE_LIMIT more
        //      wait for a permit without holding a thread, and are answered "not started" after
        //      TOOL_QUEUE_WAIT_MS or when the queue is full. A cancellation is never shed.
        //   2. Bounded queue (200) - memory safety net. Nothing is shed before the method is known:
        //      a request beyond the queue is dropped by the JDK (it closes the connection).
        // SSE (the only infinite-duration request type) is handled by the dedicated
        // sseExecutor and never enters this pool.
        // Daemon threads: a worker still handling a request at EDT shutdown
        // must not keep the JVM alive after the workbench has closed (#135).
        AtomicInteger mainThreadCounter = new AtomicInteger();
        mainExecutor = new ThreadPoolExecutor(
            8, 8, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(200),
            r -> {
                Thread t = new Thread(r, "MCP-Main-" + mainThreadCounter.incrementAndGet()); //$NON-NLS-1$
                t.setDaemon(true);
                return t;
            });
        mainExecutor.allowCoreThreadTimeOut(true);
        server.setExecutor(mainExecutor);

        // Dedicated bounded pool for SSE streams (long-lived heartbeat connections).
        // Hard limit of 10 concurrent SSE connections prevents unbounded thread growth.
        // SynchronousQueue ensures immediate handoff; rejection is caught in
        // handleSseInDedicatedPool() and returned as HTTP 503.
        sseExecutor = new ThreadPoolExecutor(
            0, 10, 60L, TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            r -> {
                Thread t = new Thread(r, "MCP-SSE-" + System.currentTimeMillis()); //$NON-NLS-1$
                t.setDaemon(true);
                return t;
            });
        server.start();
        running = true;
        
        Activator.logInfo("MCP Server started on port " + port); //$NON-NLS-1$
    }

    /**
     * Why a start must be refused, or {@code null} when this configuration is safe to start.
     * <p>
     * Remote access binds every interface, and the tool surface includes arbitrary BSL
     * ({@code evaluate_expression}) and destructive tools. The shared-token check in
     * {@code HttpTransport.isAuthorized} is the only thing standing in front of it, and that check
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
        // What counts as "a token is set" is HttpTransport's definition, not a second one:
        // a value this refusal accepted but the authorizer could never match would bind the
        // port remotely and then reject every request.
        if (!allowRemote || !HttpTransport.normalizeToken(authToken).isEmpty())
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
     * Stops the MCP server.
     */
    public synchronized void stop()
    {
        if (server != null)
        {
            // The deferred exchanges belong to this listener: end them before it goes, so their
            // cleanup (delivery lease, registration, deadline) runs instead of the socket just
            // vanishing. Their EDT operations keep running and keep their permits until they return.
            abortDeferredHttpCalls();
            server.stop(1);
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
     * @throws IOException if restart fails, or if the new configuration would expose an
     *             unauthenticated server to the network - in which case nothing was stopped
     */
    public void restart(int port) throws IOException
    {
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

        stop();
        start(port);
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
     * changed without a restart, and it is the snapshot that {@code HttpTransport.isAuthorized}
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
     * Sets the interrupt target to the most recently registered call; older calls are not restored.
     * 
     * @param toolCall the active tool call
     */
    public void setActiveToolCall(ActiveToolCall toolCall)
    {
        this.activeToolCall.set(toolCall);
    }

    /**
     * Publishes a call that is being started as the interrupt target - unless it has already ended, in
     * which case the target it replaced is put back, so an ended call never displaces a live one.
     *
     * @param toolCall the call being started
     */
    public void publishActiveToolCall(ActiveToolCall toolCall)
    {
        // Under the same lock as clearActiveToolCall: a call that ended before this point is never shown,
        // and one that ends after it is cleared by its own cleanup, never in between.
        synchronized (activeToolCall)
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
        synchronized (activeToolCall)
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
     * already cancelled it: then the mark is consumed, the call is not registered, and the caller must
     * not start the operation.
     *
     * @param session the HTTP session id or the IPC connection; {@code null} leaves the call unregistered
     * @param call the call, unregistered when it has no request id
     * @return false if the call was cancelled before it arrived; true otherwise
     */
    public boolean registerToolCall(Object session, ActiveToolCall call)
    {
        List<Object> key = callKey(session, call.getRequestId());
        if (key == null)
        {
            return true;
        }
        boolean[] cancelled = new boolean[1];
        long now = clock.getAsLong();
        callSlots.compute(key, (k, slot) -> {
            if (slot instanceof Cancelled mark)
            {
                cancellationMarks.decrementAndGet();
                if (now - mark.at() <= EARLY_CANCELLATION_TTL_MS)
                {
                    cancelled[0] = true;
                    return null;
                }
            }
            return new Registered(call);
        });
        return !cancelled[0];
    }

    /** Removes the call registered by {@link #registerToolCall}, leaving a newer call with the same key. */
    public void unregisterToolCall(Object session, ActiveToolCall call)
    {
        List<Object> key = callKey(session, call.getRequestId());
        if (key != null)
        {
            callSlots.remove(key, new Registered(call));
        }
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
        List<Object> key = callKey(session, requestId);
        if (key == null)
        {
            return false;
        }
        long now = clock.getAsLong();
        long last = lastMarkPrune.get();
        if ((cancellationMarks.get() >= EARLY_CANCELLATION_LIMIT || now - last > EARLY_CANCELLATION_TTL_MS)
            && lastMarkPrune.compareAndSet(last, now))
        {
            // By age as well as at the limit: a mark nobody consumes must not keep its session (an IPC
            // connection) reachable for longer than its lifetime.
            pruneCancellationMarks(now);
        }
        ActiveToolCall[] target = new ActiveToolCall[1];
        callSlots.compute(key, (k, slot) -> {
            if (slot instanceof Registered registered)
            {
                target[0] = registered.call();
                return slot;
            }
            if (slot instanceof Cancelled)
            {
                // A repeated cancellation refreshes its mark rather than adding one.
                return new Cancelled(now);
            }
            if (k.get(1) instanceof String text && text.length() > EARLY_CANCELLATION_MAX_ID_CHARS)
            {
                return null;
            }
            // Reserve before inserting, so concurrent cancellations of different ids cannot overshoot the bound.
            if (cancellationMarks.incrementAndGet() > EARLY_CANCELLATION_LIMIT)
            {
                cancellationMarks.decrementAndGet();
                return null;
            }
            return new Cancelled(now);
        });
        ActiveToolCall call = target[0];
        if (call == null || !call.select(ActiveToolCall.Outcome.CANCELLED, null))
        {
            return false;
        }
        // A call still waiting for a permit gives its place in the queue up now, not after its delivery.
        toolPermits.remove(call);
        clearActiveToolCall(call);
        deliverLater(call);
        return true;
    }

    /**
     * Drops the cancellation marks of a session that was closed: its ids can no longer arrive.
     *
     * @param session the closed session
     */
    public void forgetCancellations(Object session)
    {
        if (session == null)
        {
            return;
        }
        callSlots.forEach((key, slot) -> {
            if (slot instanceof Cancelled && session.equals(key.get(0)) && callSlots.remove(key, slot))
            {
                cancellationMarks.decrementAndGet();
            }
        });
    }

    private void pruneCancellationMarks(long now)
    {
        callSlots.forEach((key, slot) -> {
            if (slot instanceof Cancelled mark && now - mark.at() > EARLY_CANCELLATION_TTL_MS
                && callSlots.remove(key, slot))
            {
                cancellationMarks.decrementAndGet();
            }
        });
    }

    /** @return how many deadline and queue-wait timers are scheduled; package-visible for tests */
    int scheduledTimers()
    {
        return deadlines.getQueue().size();
    }

    /** @return how many early-cancellation marks are kept; package-visible for tests */
    int cancellationMarkCount()
    {
        return cancellationMarks.get();
    }

    /** @return how many calls are registered for cancellation; package-visible for tests */
    int registeredCallCount()
    {
        return (int) callSlots.values().stream().filter(Registered.class::isInstance).count();
    }

    /** @return the HTTP tool-execution permits and their wait queue (see {@link #TOOL_EXECUTION_PERMITS}) */
    public ToolAdmission getToolPermits()
    {
        return toolPermits;
    }

    /** @return how long an HTTP tool call waits for a permit, in ms */
    public long getToolQueueWaitMs()
    {
        return toolQueueWaitMs;
    }

    /** @return the HTTP calls of the live listener whose exchange is still owned by the call */
    public TrackedCalls getDeferredHttpCalls()
    {
        return httpCalls;
    }

    /**
     * Delivers a selected outcome off the calling thread.
     *
     * @param call the call whose selection won
     */
    public void deliverLater(ActiveToolCall call)
    {
        try
        {
            deliveries.execute(call::deliver);
        }
        catch (RejectedExecutionException | OutOfMemoryError e)
        {
            // No delivery thread could be created: delivering inline is then the only way the selected
            // outcome still reaches the transport and its cleanup still runs.
            call.deliver();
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
        // Closing the set and taking its calls is one step: a handoff still on its way is refused and its
        // call never starts. Delivery runs off this thread, which holds the server's monitor.
        for (ActiveToolCall call : httpCalls.close())
        {
            if (call.select(ActiveToolCall.Outcome.ABORTED, null))
            {
                clearActiveToolCall(call);
                deliverLater(call);
            }
        }
    }

    private static ThreadFactory daemon(String name)
    {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + counter.incrementAndGet()); //$NON-NLS-1$
            t.setDaemon(true);
            return t;
        };
    }

    private static ScheduledThreadPoolExecutor newDeadlineTimer()
    {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, daemon("MCP-Tool-Deadline")); //$NON-NLS-1$
        timer.setRemoveOnCancelPolicy(true);
        timer.setKeepAliveTime(30L, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
        return timer;
    }

    private static List<Object> callKey(Object session, Object requestId)
    {
        Object id = McpProtocolHandler.normalizeId(requestId);
        if (id instanceof Integer || id instanceof Short || id instanceof Byte)
        {
            // Gson hands ids over as Double, normalized to Long; an integral id built in code must meet it.
            id = ((Number) id).longValue();
        }
        // A JSON-RPC id is a string or a number; an array or object (Gson's List / Map) names no call, and a
        // mark must not keep one.
        boolean validId = id instanceof String || id instanceof Number;
        return session != null && validId ? List.of(session, id) : null;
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
        if (call == null || !call.selectSignal(signal))
        {
            return false;
        }
        clearActiveToolCall(call);
        deliverLater(call);
        return true;
    }
}
