/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import static com.ditrix.edt.mcp.server.protocol.McpOriginValidator.guard;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Owns the proxy's {@link HttpServer}: binds the configured port and wires the three contexts.
 *
 * <ul>
 * <li>{@code GET /health} - liveness probe answered here:
 *     {@code {"status":"ok","role":"proxy","backends":N}} where {@code N} is the current number
 *     of live backends in the registry.</li>
 * <li>{@code /mcp} and {@code /mcp/plaintext} - the MCP Streamable HTTP endpoints, one per
 *     {@link DeliveryMode}, delegated entirely to {@link McpProxyHandler}. Any other path under {@code /mcp/} is
 *     served by the context the JDK server matches it to, as on the plugin, which registers the same two.</li>
 * <li>{@code POST /admin/shutdown} - the {@code stop} CLI subcommand's target (issue #253
 *     follow-up, spec section 7): gracefully stops the proxy. Accepted ONLY from a loopback
 *     remote address, REGARDLESS of {@code cfg.allowRemote}/{@code --bind} - the admin surface
 *     is never exposed remotely even when the MCP traffic itself is. See
 *     {@link #handleAdminShutdown} and {@link #setShutdownCallback}.</li>
 * </ul>
 *
 * <p><b>Bind address.</b> {@link #start()} binds loopback only unless {@code cfg.allowRemote}
 * opts into a caller-chosen {@code cfg.bindHost} (see {@link ProxyConfig}) - the proxy forwards
 * to EDT-MCP backends with an arbitrary-BSL tool surface and has no authentication of its own,
 * so loopback is the security boundary by default.
 */
public final class ProxyServer
{
    private static final Logger LOG = Logger.getLogger(ProxyServer.class.getName());

    private static final String CONTEXT_ADMIN_SHUTDOWN = "/admin/shutdown"; //$NON-NLS-1$

    /**
     * Worker threads serving {@code /mcp}, {@code /health} and {@code /admin/shutdown}. Each one
     * spends nearly all its time blocked on a backend socket, so this is a concurrency budget,
     * not a CPU one.
     */
    static final int WORKER_THREADS = 32;

    /**
     * The workers no request that waits on a backend may take, so that a {@code notifications/cancelled} and a
     * {@code ping} are served while every other worker waits ({@code McpProxyHandler.MAX_WORKER_WAITS}). A worker
     * reading a request from a client that stalls is not one of the waits counted there: it is freed by the request
     * read deadline ({@link Main#REQUEST_READ_TIMEOUT_S}), which closes that connection.
     */
    static final int CONTROL_THREADS = 4;

    /** How long an idle thread of the worker pool, and of each EDT's calls ({@link Backend#MAX_CALLS}), stays, in s. */
    static final long IDLE_THREAD_SECONDS = 60L;

    private final ProxyConfig cfg;
    private final BackendRegistry registry;
    private final McpProxyHandler handler;
    private final BearerAuthentication authentication;

    private HttpServer httpServer;
    private ThreadPoolExecutor executor;
    /** Held by a {@link #stop()} from its first step to its last, so a second one waits for it. */
    private final Object stopping = new Object();

    /**
     * Cleanup run once {@code POST /admin/shutdown} has been accepted and its response flushed;
     * wired by {@code Main}/{@code CliCommands} to the exact same cleanup a Ctrl+C/SIGTERM
     * shutdown hook runs (stop the periodic-refresh scheduler, then this server). {@code null}
     * (the default, e.g. in a test that never calls {@link #setShutdownCallback}) falls back to
     * calling {@link #stop()} directly, so the endpoint is still self-sufficient without a caller
     * that owns extra resources to clean up.
     */
    private volatile Runnable shutdownCallback;

    /**
     * Creates the server (does not bind yet - call {@link #start()}).
     *
     * @param cfg the proxy configuration, not {@code null}
     * @param registry the backend registry queried by {@code /health}, not {@code null}
     * @param handler the MCP request handler serving {@code /mcp}, not {@code null}
     */
    public ProxyServer(ProxyConfig cfg, BackendRegistry registry, McpProxyHandler handler)
    {
        this.cfg = cfg;
        this.registry = registry;
        this.handler = handler;
        this.authentication = new BearerAuthentication(cfg.credentials.clientToken());
    }

    /**
     * Binds {@code cfg.port} (0 = ephemeral), registers the {@code /health} and {@code /mcp}
     * contexts and starts serving requests on a cached thread pool.
     *
     * <p>Binds loopback only ({@link InetAddress#getLoopbackAddress()}) unless
     * {@code cfg.allowRemote} is set, in which case it binds {@code cfg.bindHost} instead -
     * mirroring the EDT-MCP plugin's own loopback-by-default policy (see
     * {@code com.ditrix.edt.mcp.server.McpServer#start}). A non-loopback bind without
     * client authentication is refused before opening the listening socket.
     *
     * @throws UncheckedIOException when the port cannot be bound (e.g. already in use)
     * @throws IllegalStateException when the server is already started
     */
    public synchronized void start()
    {
        if (httpServer != null)
        {
            throw new IllegalStateException("Proxy server is already started"); //$NON-NLS-1$
        }
        InetSocketAddress bindAddress = cfg.allowRemote
            ? new InetSocketAddress(cfg.bindHost, cfg.port)
            : new InetSocketAddress(InetAddress.getLoopbackAddress(), cfg.port);
        if (bindAddress.isUnresolved())
        {
            throw new IllegalArgumentException("Cannot resolve proxy bind host: " + cfg.bindHost);
        }
        if (!bindAddress.getAddress().isLoopbackAddress() && cfg.credentials.clientToken() == null)
        {
            throw new IllegalArgumentException("Non-loopback binding requires client authentication. Set"
                + " authToken, authTokenEnv or " + ProxyCredentials.ENV_AUTH_TOKEN + ".");
        }
        try
        {
            httpServer = HttpServer.create(bindAddress, 0);
        }
        catch (IOException e)
        {
            throw new UncheckedIOException("Failed to bind proxy " //$NON-NLS-1$
                + (cfg.allowRemote ? cfg.bindHost : "loopback") + ":" + cfg.port //$NON-NLS-1$ //$NON-NLS-2$
                + " (already in use?): " + e.getMessage(), e); //$NON-NLS-1$
        }
        // A pool bounded in THREADS: a cached pool grew one per concurrent request, so a client
        // that opened connections faster than the backends answered could exhaust the proxy's
        // memory - and the proxy is the component most likely to be reachable from a network.
        //
        // Wider than the plugin's 8 because the work is different: a plugin worker runs the tool
        // itself inside EDT, while a proxy worker spends its whole life blocked on a backend
        // socket, so threads here buy concurrency instead of contention.
        //
        // The QUEUE is deliberately unbounded, because bounding it would trade one failure for a
        // worse one. Admission control (McpProxyHandler.MAX_IN_FLIGHT_REQUESTS) runs INSIDE a
        // worker, so a burst arriving while every worker is blocked on a backend cannot be shed
        // until a worker frees; with a capacity, that burst would hit the executor's abort policy
        // and HttpServer would close those connections with no response at all - the opposite of
        // the retryable 503 this is for. A queued exchange is a few hundred bytes and a shed one
        // is answered in microseconds, so the queue drains as fast as workers can pick from it,
        // and the MAX_IN_FLIGHT_REQUESTS ceiling is what actually bounds the work in progress.
        executor = DaemonThreads.pool(WORKER_THREADS, new LinkedBlockingQueue<>(), IDLE_THREAD_SECONDS,
            DaemonThreads.numbered("edt-mcp-proxy-worker")); //$NON-NLS-1$
        httpServer.setExecutor(executor);
        handler.setWorkerPool(executor);
        boolean remote = !httpServer.getAddress().getAddress().isLoopbackAddress();
        int listenerPort = httpServer.getAddress().getPort();
        httpServer.createContext("/health", guard(this::handleHealth, remote, listenerPort, true)); //$NON-NLS-1$
        httpServer.createContext(DeliveryMode.STRUCTURED.path(), guard(handler, remote, listenerPort, true));
        httpServer.createContext(DeliveryMode.PLAIN_TEXT.path(),
            guard(exchange -> handler.handle(exchange, DeliveryMode.PLAIN_TEXT), remote, listenerPort, true));
        httpServer.createContext(CONTEXT_ADMIN_SHUTDOWN, guard(this::handleAdminShutdown, remote, listenerPort, true));
        httpServer.start();
        LOG.info("Proxy HTTP server binding to " //$NON-NLS-1$
            + (cfg.allowRemote ? "remote (" + cfg.bindHost + ")" : "loopback only") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " on port " + getPortUnsafe()); //$NON-NLS-1$
        if (!bindAddress.getAddress().isLoopbackAddress())
        {
            LOG.info("Proxy client authentication is enabled. HTTP does not encrypt bearer tokens;"
                + " use a TLS reverse proxy or VPN for network traffic.");
        }
    }

    /**
     * How long a stop waits for the exchanges under way to end before it closes their connections, in seconds. A
     * chosen bound: a thread that was waiting for an EDT answers its client in milliseconds once it is interrupted or
     * the body it reads is closed, and this bounds a client that reads that answer slower. It bounds the proxy's own
     * clients only, and waits for no EDT.
     */
    static final int STOP_GRACE_SECONDS = 1;

    /**
     * The most threads that write the answers a stop decides ({@link Backend#stopCalls}), whatever the number of EDTs
     * the scan range holds: as many as one EDT's stop returns at most, so the answers of one EDT are written at once.
     * Each answer is a few hundred bytes to a connection nothing was written to yet, which its socket's send buffer
     * takes without the client reading it. A write that blocks all the same holds one of these threads until the
     * server's stop closes its connection; an answer still queued behind {@code STOP_ANSWER_THREADS} such writes then
     * meets a closed connection, and its client sees the connection close instead.
     */
    static final int STOP_ANSWER_THREADS = Backend.MAX_CALLS;

    /**
     * Stops the server, answering the requests it serves first. Idempotent.
     * <p>
     * The proxy is marked as stopping ({@link BackendRegistry#stop}) - from then on a request that has not gone out
     * to its EDT yet is not sent, and no scan asks an EDT - its threads are interrupted and the bodies of
     * EDT answers still being relayed are closed, before any connection is closed: one that waits for an EDT then
     * answers its client - "outcome unknown", naming that EDT, for a call the EDT already had - over a connection that
     * is still open. A call still waiting for a thread of its EDT is answered "nothing ran" ({@link Backend#stopCalls})
     * by at most {@link #STOP_ANSWER_THREADS} threads ({@link #startAnswers}); a request still in the worker pool's
     * queue has not been read, and is dropped unanswered. Only then does the HTTP server stop accepting and close what
     * is left, after {@link #STOP_GRACE_SECONDS} at most. A worker that is writing a large answer at that moment loses
     * it: the interrupt closes its connection, and its client sees a transport error rather than a complete-looking
     * answer. The stop returns once the "nothing ran" answers are written, or {@link #STOP_GRACE_SECONDS} after the
     * server stopped, whichever comes first.
     * <p>
     * No answer is written by the stop itself, nor under a lock: a client that does not read its answer holds up no
     * {@link #getPort()}, and a stop by two {@link #STOP_GRACE_SECONDS} at most.
     * <p>
     * A {@code stop} that comes while another runs - a shutdown hook during {@code POST /admin/shutdown} - returns
     * once that one has finished: when any {@code stop} returns, the server is stopped. So it is when a stop throws:
     * a failure to stop the calls of an EDT is thrown once the server has stopped and the calls of the other EDTs
     * that waited for a thread are answered.
     */
    public void stop()
    {
        synchronized (stopping)
        {
            ThreadPoolExecutor workers;
            HttpServer server;
            synchronized (this)
            {
                workers = executor;
                executor = null;
                server = httpServer;
                httpServer = null;
            }
            ExecutorService answering = null;
            RuntimeException notStopped = null;
            try
            {
                // The calls each EDT runs first: one still waiting for a thread is answered "nothing ran", and one
                // under way is interrupted and answers for itself. The server's stop below gives both the same grace.
                BackendRegistry.Stopped stopped = registry.stop();
                notStopped = stopped.failure();
                answering = startAnswers(stopped.answers());
            }
            finally
            {
                // A failure there - a thread that cannot be started for the answers - stops nothing else.
                if (workers != null)
                {
                    workers.shutdownNow();
                }
                if (server != null)
                {
                    server.stop(STOP_GRACE_SECONDS);
                }
            }
            awaitAnswers(answering, TimeUnit.SECONDS.toMillis(STOP_GRACE_SECONDS));
            if (notStopped != null)
            {
                throw notStopped;
            }
        }
    }

    /**
     * Starts writing the answers a stop decided, on at most {@link #STOP_ANSWER_THREADS} threads of their own: what
     * waits for a thread there is only what the stop collected, so the pool's queue holds all of them and refuses none.
     *
     * @param answers the answers, each to run once
     * @return what writes them, for {@link #awaitAnswers}; {@code null} when there are none
     */
    static ExecutorService startAnswers(List<Runnable> answers)
    {
        if (answers.isEmpty())
        {
            return null;
        }
        ThreadPoolExecutor answering = DaemonThreads.pool(Math.min(answers.size(), STOP_ANSWER_THREADS),
            new LinkedBlockingQueue<>(answers.size()), DaemonThreads.IDLE_THREAD_SECONDS,
            DaemonThreads.numbered("edt-mcp-proxy-stop-answer")); //$NON-NLS-1$
        answers.forEach(answering::execute);
        answering.shutdown();
        return answering;
    }

    /**
     * Waits until the answers {@link #startAnswers} started are written, or for {@code millis} at most. An interrupt
     * ends the wait and stays set.
     *
     * @param answering what writes them, or {@code null} for none
     * @param millis how long to wait at most
     */
    static void awaitAnswers(ExecutorService answering, long millis)
    {
        if (answering == null)
        {
            return;
        }
        try
        {
            answering.awaitTermination(millis, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Installs the cleanup {@code POST /admin/shutdown} runs once its response has been flushed
     * to the client, instead of the plain {@link #stop()} fallback. The caller (normally
     * {@code CliCommands.serve}) should pass the SAME {@link Runnable} it installs as its JVM
     * shutdown hook, so a Ctrl+C/SIGTERM and an admin-triggered stop clean up identically
     * (stop the periodic-refresh scheduler, then this server); both paths are idempotent, so it
     * is harmless if the shutdown hook also fires afterwards.
     *
     * @param callback the shutdown cleanup to run; {@code null} restores the {@link #stop()} fallback
     */
    public void setShutdownCallback(Runnable callback)
    {
        this.shutdownCallback = callback;
    }

    /**
     * Returns the actual listening port.
     *
     * @return the bound port once started (meaningful when configured with port 0),
     *         otherwise the configured port
     */
    public synchronized int getPort()
    {
        return getPortUnsafe();
    }

    private int getPortUnsafe()
    {
        return httpServer != null ? httpServer.getAddress().getPort() : cfg.port;
    }

    /**
     * Serves {@code GET /health} with the proxy liveness payload.
     */
    private void handleHealth(HttpExchange exchange) throws IOException
    {
        try
        {
            if (!"GET".equals(exchange.getRequestMethod())) //$NON-NLS-1$
            {
                McpProxyHandler.sendMethodNotAllowed(exchange);
                return;
            }
            JsonObject body = new JsonObject();
            com.ditrix.edt.mcp.server.protocol.EndpointProof.answer(exchange, cfg.credentials.clientToken(), true);
            body.addProperty(Backend.HEALTH_KEY_STATUS, Backend.HEALTH_STATUS_OK);
            body.addProperty(Backend.HEALTH_KEY_ROLE, Backend.HEALTH_ROLE_PROXY);
            body.addProperty("backends", registry.live().size()); //$NON-NLS-1$
            McpProxyHandler.sendPlain(exchange, 200, Json.compact(body));
        }
        finally
        {
            exchange.close();
        }
    }

    /**
     * Serves {@code POST /admin/shutdown} (issue #253 follow-up, spec section 7/8): the {@code
     * stop} CLI subcommand's target. Accepted ONLY when {@link #isLoopbackRequest} is {@code
     * true} for the exchange's remote address - REGARDLESS of {@code cfg.allowRemote}/{@code
     * --bind} - answering {@code 403} otherwise; any HTTP method other than {@code POST}
     * answers {@code 405}. On acceptance the {@code 200 {"status":"stopping"}} response is sent
     * and the exchange closed FIRST, so it reaches the client, and only THEN is the actual stop
     * triggered on a separate thread (see {@link #triggerShutdown()}) - stopping this server
     * from within one of its own dispatcher threads before the response is flushed would race
     * the client seeing a reply at all.
     */
    private void handleAdminShutdown(HttpExchange exchange) throws IOException
    {
        boolean accepted = false;
        try
        {
            if (!authentication.authorize(exchange))
            {
                return;
            }
            if (!McpWire.HTTP_METHOD_POST.equals(exchange.getRequestMethod()))
            {
                McpProxyHandler.sendMethodNotAllowed(exchange);
                return;
            }
            if (!isLoopbackRequest(exchange.getRemoteAddress()))
            {
                LOG.warning("Rejected " + CONTEXT_ADMIN_SHUTDOWN + " from non-loopback address " //$NON-NLS-1$ //$NON-NLS-2$
                    + exchange.getRemoteAddress());
                McpProxyHandler.sendPlain(exchange, 403,
                    McpProxyHandler.simpleError("Forbidden - " + CONTEXT_ADMIN_SHUTDOWN + " accepts loopback callers only")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            LOG.info("Accepted " + CONTEXT_ADMIN_SHUTDOWN + " from " + exchange.getRemoteAddress()); //$NON-NLS-1$ //$NON-NLS-2$
            McpProxyHandler.sendPlain(exchange, 200, "{\"status\":\"stopping\"}"); //$NON-NLS-1$
            accepted = true;
        }
        finally
        {
            exchange.close();
        }
        if (accepted)
        {
            triggerShutdown();
        }
    }

    /**
     * Tells whether an HTTP exchange's remote address is loopback - the ONLY address class
     * {@code POST /admin/shutdown} accepts, regardless of {@code cfg.allowRemote}/{@code --bind}.
     * Package-private and static (no exchange/socket needed) so a unit test can exercise both
     * branches directly: faking a genuinely non-loopback remote peer in-process is impractical,
     * so the 403 branch is proven on this helper instead of over a real socket.
     *
     * @param remote the exchange's remote socket address; {@code null} is treated as non-loopback
     * @return {@code true} only when the remote address is present and loopback
     */
    static boolean isLoopbackRequest(InetSocketAddress remote)
    {
        return remote != null && remote.getAddress() != null && remote.getAddress().isLoopbackAddress();
    }

    /**
     * Runs the shutdown cleanup on a fresh daemon thread, off the HTTP dispatcher thread that
     * just answered {@code POST /admin/shutdown}, so stopping this server's {@link HttpServer}
     * never races the response it just sent. Uses {@link #shutdownCallback} when set (installed
     * by the caller that also owns e.g. the periodic-refresh scheduler); falls back to
     * {@link #stop()} so the endpoint is self-sufficient even without one.
     */
    private void triggerShutdown()
    {
        DaemonThreads.named("edt-mcp-proxy-admin-shutdown").newThread(() -> { //$NON-NLS-1$
            Runnable callback = shutdownCallback;
            if (callback != null)
            {
                callback.run();
            }
            else
            {
                stop();
            }
        }).start();
    }
}
