/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.ditrix.edt.mcp.server.protocol.McpVersions;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

/**
 * The proxy's MCP Streamable HTTP transport: the request handler of both MCP endpoints, {@code /mcp} and
 * {@code /mcp/plaintext} ({@link DeliveryMode}). A session belongs to the endpoint its {@code initialize} came on,
 * as on the plugin: it is unknown on the other one, its backend sessions are opened on the same endpoint of each EDT,
 * and the answers the proxy builds itself take that endpoint's shape.
 * <p>
 * Mirrors the plugin's {@code McpHttpHandler} wire behaviour 1:1 (session issuance on
 * {@code initialize}, the SSE-vs-plain-JSON framing decided by the client's {@code Accept}
 * header, {@code 202} for notifications) but terminates the client-facing MCP session layer
 * itself (via {@link SessionManager}) and answers {@code initialize} / {@code ping} /
 * {@code router_status} / {@code router_refresh} locally instead of forwarding them.
 * <p>
 * {@code tools/list} is forwarded to the backend {@link BackendRegistry#toolsListDonors()}
 * picks (the lowest-port one that supports the machine project list, so a mixed-version fleet
 * does not publish an outdated descriptor set) and has the two
 * {@code router_*} tool descriptors injected before being cached and returned; a
 * {@code tools/call} (and any other method) is routed via {@link ProjectRouter} to one
 * backend (forwarded WITH the client's own {@code Accept} header - see
 * {@link #forwardToBackend} - and streamed back byte-for-byte, so the relayed framing is the
 * one the client actually asked for; the ONE exception is a tool call from a session that opted out
 * of {@code structuredContent}, whose response is rewritten to move that payload into the text
 * channel, since the backends share a handshake made by the proxy and cannot apply that gate), fanned out across every live backend
 * ({@code list_projects}), answered by the proxy itself (the router tools), or refused with
 * an actionable error. A backend that fails before a call is handed to it triggers a registry refresh
 * and an actionable error naming its port; one that fails afterwards is answered for with "outcome
 * unknown" ({@link Backend.OutcomeUnknownException}). No exception ever escapes {@link #handle(HttpExchange)}.
 * <p>
 * A {@code tools/call} exchange can be answered from two threads - by its handler, and by the
 * {@code notifications/cancelled} that ends it while no backend runs it. {@link #answerOnce} is the one
 * place its handler writes from, so exactly one of the two answers it.
 */
public final class McpProxyHandler implements HttpHandler
{
    private static final Logger LOG = Logger.getLogger(McpProxyHandler.class.getName());

    // The wire names only this class uses (mirrors com.ditrix.edt.mcp.server.transport.McpHttpHandler); the
    // shared ones are in McpWire.
    private static final String HEADER_CONNECTION = "Connection"; //$NON-NLS-1$
    private static final String VALUE_KEEP_ALIVE = "keep-alive"; //$NON-NLS-1$

    private static final String SERVER_NAME = "edt-mcp-proxy"; //$NON-NLS-1$

    /**
     * Hard cap on a buffered body's size (issue #253 hardening): a body at or under this size is
     * read in full; a bigger one is rejected with {@code 413} - either up front (from a declared
     * {@code Content-Length}) or as soon as the bounded read exceeds the cap - without ever
     * buffering more than {@code MAX_BODY_BYTES + 1} bytes, so an oversized or unbounded request
     * body cannot exhaust heap.
     *
     * <p>It governs EVERY read the proxy buffers, not only client requests: the same limit
     * applies to the backend responses this class and {@link Backend} have to hold in memory
     * (issue #567 - two of those read paths were unbounded while the other two were capped, so
     * the proxy answered the same question two different ways). A RELAYED backend response is held up to it too
     * ({@link #relayBackendResponse}) while {@link #HELD_BYTES} leave room for it: one larger than that, or one that
     * finds no room, is never held whole - relayed as it comes under its length, or answered "outcome unknown". Each
     * such body, a client's or a backend's, is read by {@link #readBounded}.</p>
     */
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    /**
     * How much of a body that is refused with {@code 413} is still read off and dropped first, in bytes and in
     * time. A server that answers and closes while its client is still uploading resets the connection, and
     * the reset can overtake the refusal; reading the rest off lets the client finish, read its {@code 413} and
     * keep the connection. Past either bound the body is given up on and the answer carries
     * {@code Connection: close}.
     */
    static final long DRAIN_MAX_BYTES = 4L * MAX_BODY_BYTES;
    static final long DRAIN_MAX_MILLIS = 5_000L;

    /** The bounds in effect; package-visible so a test can lower them. */
    long drainMaxBytes = DRAIN_MAX_BYTES;
    long drainMaxMillis = DRAIN_MAX_MILLIS;

    /**
     * In-flight + queued requests above which this handler sheds load ({@link #refuseForLoad}: a
     * {@code 503} plus a {@code Retry-After}, or for a {@code tools/call} a tool result saying it was
     * not started). This ceiling, not the queue, is what bounds the work the proxy
     * takes on: the pool's queue is unbounded precisely so that a burst is answered with a
     * retryable 503 instead of a dropped connection (see {@code ProxyServer.start}).
     * <p>
     * Not the plugin's {@code McpServer.TOOL_CALLS_TAKEN_ON}, though the two are equal: that one bounds the tool calls one
     * EDT takes on, this one every request of every client to every EDT that the proxy's worker pool holds - on its
     * threads or waiting for one; a call handed to its EDT's threads ({@link Backend#MAX_CALLS}) is no longer counted -
     * so neither is derived from the other and no mirror pins them together.
     */
    static final int MAX_IN_FLIGHT_REQUESTS = 50;

    /** How long a request refused for load is told to wait: the {@code Retry-After} value, in seconds. */
    static final int RETRY_AFTER_SECONDS = 2;

    private static final String KEY_SERVER_INFO = "serverInfo"; //$NON-NLS-1$

    private final BackendRegistry registry;
    private final SessionManager sessions;
    private final ProjectRouter router;
    private final BearerAuthentication authentication;

    /** Forwarded tool calls still in flight, which {@code notifications/cancelled} follows to their backend. */
    private final ForwardedCalls forwarded = new ForwardedCalls();

    /**
     * Requests the proxy serves on its own worker threads at once, each for as long as it takes: routing (with the
     * rescan a project the proxy does not know calls for), the hand-over of a call to its EDT, {@code tools/list},
     * the requests to every EDT ({@link #FAN_OUTS}), the router tools and the routing errors. A call routed to one
     * EDT does not wait here: its EDT's own threads wait on it ({@link Backend#MAX_CALLS}). This stays below the
     * worker pool ({@link ProxyServer#WORKER_THREADS}): the threads it leaves free keep a
     * {@code notifications/cancelled} and a {@code ping} served while all of these wait - unless clients that stall
     * while they send a request hold those threads too, each until the request read deadline closes its connection
     * ({@link ProxyServer#CONTROL_THREADS}).
     */
    static final int MAX_WORKER_WAITS = ProxyServer.WORKER_THREADS - ProxyServer.CONTROL_THREADS;

    private final Semaphore workerWaits = new Semaphore(MAX_WORKER_WAITS);

    /**
     * The requests that ask every EDT, or that one EDT's calls do not cover, at once ({@code F}): {@code tools/list},
     * the {@code list_projects} fan-out and {@code router_refresh}. Each EDT serves {@code list_projects} in a lane of
     * the plugin's own ({@code LIST_PROJECTS_SLOTS + LIST_PROJECTS_QUEUE_LIMIT}), and three kinds of
     * request of the proxy's use it at once: the workspace check of each of the {@link Backend#MAX_CALLS} calls to
     * that EDT, the listing of each fan-out, and the one scan at a time ({@link BackendRegistry#refresh}). So
     * {@code MAX_CALLS + FAN_OUTS + 1 <= 32}: 3 is what is left ({@code MirroredSourcesTest} compares the sum).
     */
    static final int FAN_OUTS = 3;

    /** The places of the {@link #FAN_OUTS}; package-visible so a test can hold them. */
    final Semaphore fanOuts = new Semaphore(FAN_OUTS);

    /**
     * How long a request waits for one of the {@link #FAN_OUTS} before it is refused, in milliseconds: as long as it
     * would be told to wait before it asked again ({@link #RETRY_AFTER_SECONDS}). Package-visible so a test can
     * shorten it.
     */
    long fanOutWaitMillis = TimeUnit.SECONDS.toMillis(RETRY_AFTER_SECONDS);

    /**
     * What the calls handed to their EDTs may hold in memory at once, in bytes: their requests, and their answers
     * while they are relayed. Before each EDT had calls of its own the proxy waited on at most
     * {@link #MAX_WORKER_WAITS} requests, and each held a request and an answer of at most {@link #MAX_BODY_BYTES}:
     * that is the bound still, whatever the number of EDTs. A call whose request does not fit is not sent; an answer
     * that does not fit, whatever its size, is treated as one larger than the proxy holds ({@link #relayBackendResponse}):
     * relayed as it comes under its length, or answered "outcome unknown" when it has none or must be rewritten.
     */
    static final int HELD_BYTES = MAX_WORKER_WAITS * 2 * MAX_BODY_BYTES;

    // Why a request or an answer does not fit, each said in one way: the bytes the calls hold are taken, the answer
    // is over the limit, and why such an answer is not relayed as it comes either.
    private static final String HELD_BYTES_TAKEN = "the calls the proxy has handed to its EDTs hold close to " //$NON-NLS-1$
        + HELD_BYTES + " bytes"; //$NON-NLS-1$
    private static final String MUST_REWRITE =
        "and the proxy must hold an answer whole to rewrite it for a client that opted out of structuredContent"; //$NON-NLS-1$
    private static final String NO_LENGTH = "and an answer without a length cannot be relayed whole"; //$NON-NLS-1$

    /** The bytes of {@link #HELD_BYTES}; package-visible so a test can install fewer. */
    Semaphore heldBytes = new Semaphore(HELD_BYTES);

    /** @return how many requests wait for one of the {@link #FAN_OUTS}; package-visible for tests */
    int fanOutsWaiting()
    {
        return fanOuts.getQueueLength();
    }

    /** Event ID counter for the SSE frames this handler emits itself (mirrors the plugin). */
    private final AtomicLong eventIdCounter = new AtomicLong(0);

    /**
     * The worker pool serving this handler, installed by {@link ProxyServer#start()} so
     * {@link #overloaded()} can read its depth. {@code null} until then (and in a unit test that
     * drives the handler directly), which disables shedding - a handler with no pool behind it
     * has no queue to protect.
     */
    private volatile ThreadPoolExecutor workerPool;

    /**
     * Creates the handler.
     *
     * @param cfg the proxy configuration, used to configure {@link RouterTools}' status fields
     * @param registry the backend registry queried and refreshed by every request path
     * @param sessions the proxy's own client-facing session tracker
     */
    public McpProxyHandler(ProxyConfig cfg, BackendRegistry registry, SessionManager sessions)
    {
        this.registry = registry;
        this.sessions = sessions;
        sessions.onReclaim(this::closeReclaimed);
        this.router = new ProjectRouter(registry);
        this.authentication = new BearerAuthentication(cfg.credentials.clientToken());
        RouterTools.configure(cfg);
    }

    /** @return how many cancellations wait for a call that has not arrived; package-visible for tests */
    int cancellationMarkCount()
    {
        return forwarded.markCount();
    }

    /** @return how many tool calls a handler still works on; package-visible for tests */
    int openCallCount()
    {
        return forwarded.openCount();
    }

    /**
     * Installs the worker pool this handler sheds load against. Called by
     * {@link ProxyServer#start()} once the pool exists; passing {@code null} disables shedding.
     *
     * @param pool the HTTP server's worker pool, or {@code null}
     */
    public void setWorkerPool(ThreadPoolExecutor pool)
    {
        this.workerPool = pool;
    }

    /**
     * Whether the worker pool is carrying more than {@link #MAX_IN_FLIGHT_REQUESTS} requests,
     * counting both the ones being served and the ones waiting. Read once per exchange; with no
     * pool installed it always answers {@code false}.
     *
     * @return {@code true} when this exchange should be shed (see {@link #refuseForLoad})
     */
    boolean overloaded()
    {
        ThreadPoolExecutor pool = workerPool;
        if (pool == null)
        {
            return false;
        }
        int queued = pool.getQueue().size();
        int active = pool.getActiveCount();
        if (queued + active > MAX_IN_FLIGHT_REQUESTS)
        {
            // Load the proxy is built to shed, not a fault: the refused request is told to come back.
            LOG.info("Proxy worker pool overloaded (active=" + active + ", queued=" + queued //$NON-NLS-1$ //$NON-NLS-2$
                + "), refusing the request"); //$NON-NLS-1$
            return true;
        }
        return false;
    }

    /**
     * Handles one {@code /mcp} HTTP exchange. {@code POST} dispatches the MCP JSON-RPC
     * message, {@code DELETE} closes the caller's session, every other HTTP method is
     * rejected with {@code 405}. Never lets an exception escape: any failure not already
     * handled by a narrower catch is answered once ({@link #answerUnexpected}) - except
     * a client that went away, which is logged and gets no second response. A request routed to one EDT is handed
     * to that EDT's threads ({@link Backend#hand}), which answer and close it; this returns at once.
     *
     * @param exchange the HTTP exchange to serve
     */
    @Override
    public void handle(HttpExchange exchange) throws IOException
    {
        handle(exchange, DeliveryMode.STRUCTURED);
    }

    /**
     * As {@link #handle(HttpExchange)}, for the endpoint of a delivery mode.
     *
     * @param exchange the HTTP exchange to serve
     * @param mode the endpoint it came on
     */
    void handle(HttpExchange exchange, DeliveryMode mode) throws IOException
    {
        boolean handedOver = false;
        try
        {
            if (!authentication.authorize(exchange))
            {
                return;
            }
            String method = exchange.getRequestMethod();
            if (McpWire.HTTP_METHOD_DELETE.equals(method))
            {
                handleDelete(exchange, mode);
            }
            else if (McpWire.HTTP_METHOD_POST.equals(method))
            {
                handedOver = handlePost(exchange, mode);
            }
            else
            {
                sendMethodNotAllowed(exchange);
            }
        }
        catch (IOException e)
        {
            // What arrives here is the client's side of the exchange: it went away while its request was read or
            // its answer written, or the proxy stopped under that write. Nothing more can be sent to it. No backend
            // failure can take this path: each call that talks to a backend - Backend.forward, send and
            // listProjects, and every read of a backend's response body - sits in a try that answers for it, and the
            // registry and the router declare no IOException at all.
            logUnanswered(exchange, e);
        }
        catch (RuntimeException e) // NOSONAR: the transport choke point must never let an exception escape
        {
            // Before a message was read, or while a session is closed: no EDT has a request of it.
            LOG.log(Level.SEVERE, "Unexpected error handling proxy MCP request", e); //$NON-NLS-1$
            answerUnexpected(exchange, e, false, null, null, null);
        }
        finally
        {
            if (!handedOver)
            {
                uninterrupted(exchange::close);
            }
        }
    }

    /**
     * How the calling session takes a tool's result: whether its client accepts {@code structuredContent}, and the
     * endpoint it is open on.
     */
    private record Delivery(boolean allowStructuredContent, DeliveryMode mode)
    {
    }

    /** Logs an exchange whose answer could not be written, with whose side failed. */
    private void logUnanswered(HttpExchange exchange, IOException e)
    {
        boolean stopping = registry.stopping(e);
        LOG.info((stopping ? "The proxy is stopping, and its answer to " : "The client left before its ") //$NON-NLS-1$ //$NON-NLS-2$
            + exchange.getRequestMethod() + " /mcp was " + (stopping ? "not written: " : "answered: ") + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * How long a {@code DELETE /mcp} waits for its EDTs to have the DELETE of the backend sessions it closes, in
     * milliseconds: one attempt of such a DELETE ({@link Backend#DELETE_ATTEMPT_MILLIS}), shared by all of them.
     */
    static final long CLOSE_WAIT_MILLIS = Backend.DELETE_ATTEMPT_MILLIS;

    /** {@link #CLOSE_WAIT_MILLIS} in effect; package-visible so a test can lower it. */
    long closeWaitMillis = CLOSE_WAIT_MILLIS;

    /**
     * Closes the caller's proxy-issued session (idempotent - an unknown or absent session
     * id is simply ignored) and answers {@code 200}. The backend sessions opened for this client are closed
     * with it, before the answer: from here on nothing is sent for this client and no backend session is opened
     * or reopened for it, and each backend gets the DELETE of its session at once ({@link Backend#closeClientSession})
     * - also one where a call of this client still waits, which that DELETE takes out of EDT's queue. The answer
     * waits until every EDT has it, all of them at once and for {@link #closeWaitMillis} at most: an EDT that is
     * slower gets it later, as {@link Backend#closeClientSession} keeps sending it, and its client is not held up.
     * The wait is on the thread that took the request, outside every budget of the EDTs': at most
     * {@link #closeWaitMillis} per {@code DELETE}, at most {@link #CLOSE_WAITS} of them at once, and no EDT's calls
     * wait behind it.
     * <p>
     * So the {@code 200} says that the proxy closed the session, not that every EDT confirmed it. What ends the wait for
     * one EDT is any answer to its DELETE - a refusal too, such as a {@code 401} after its token changed - or a
     * connection it refuses, or a failure that is no I/O error ({@link Backend#closeClientSession}). Three cases end the
     * wait before that ({@link #awaitDeletes}): the wait of {@link #closeWaitMillis} ran out; no wait was possible -
     * {@link #CLOSE_WAITS} closes already wait, or the {@link #MAX_WORKER_WAITS} are taken - and it is answered at once;
     * in these two the DELETEs go on being sent. Or the proxy stops, which interrupts the wait and sends no DELETE
     * further ({@link Backend#stopCalls}). Nothing is waited for at an EDT where the client's backend session holds no
     * id: its handshake is still under way - the id it obtains is deleted once it ends, in one attempt - or the proxy
     * closed that session earlier as idle, and deleted it then.
     */
    private void handleDelete(HttpExchange exchange, DeliveryMode mode) throws IOException
    {
        String sessionId = sessionId(exchange);
        // A session of the other endpoint is not closed here, and nothing of it is ended: as on the plugin.
        SessionManager.Closure closure = sessions.close(sessionId, mode);
        // The client's own backend sessions go with its proxy session - before the answer, so a client that is
        // already gone cannot skip it.
        if (sessionId != null && closure != SessionManager.Closure.OTHER_ENDPOINT)
        {
            // An id open nowhere may still hold backend sessions on either endpoint.
            awaitDeletes(closeBackendSessions(sessionId, closure == SessionManager.Closure.CLOSED ? mode : null));
        }
        sendPlain(exchange, 200, ""); //$NON-NLS-1$
    }

    /**
     * Ends what the proxy holds for a closed client session: the cancellations that waited for its calls, and its
     * backend session on every EDT, each DELETE sent at once without waiting ({@link Backend#closeClientSession}).
     *
     * @param sessionId the client's proxy session id
     * @param mode the endpoint it was open on, or {@code null} for both
     * @return one future per EDT, completing when that EDT has the DELETE
     */
    private List<CompletableFuture<Void>> closeBackendSessions(String sessionId, DeliveryMode mode)
    {
        forwarded.forget(sessionId);
        // Every backend the registry knows, not only the live ones: a backend a scan missed for a moment
        // keeps its client sessions until it is closed here.
        List<CompletableFuture<Void>> deletes = new ArrayList<>();
        for (Backend backend : registry.known())
        {
            deletes.add(mode != null ? backend.closeClientSession(sessionId, mode) : backend.closeClientSession(sessionId));
        }
        return deletes;
    }

    /**
     * Closes the backend sessions of a client session reclaimed as idle, as its {@code DELETE} would, without waiting
     * for any EDT: the admission that reclaimed it must not wait on a slow one.
     */
    private void closeReclaimed(String sessionId, DeliveryMode mode)
    {
        closeBackendSessions(sessionId, mode);
    }

    /**
     * How many {@code DELETE /mcp} wait for their EDTs at once ({@link #handleDelete}). Each sends to every EDT the
     * registry knows and waits on all of them, as a request to every EDT does, so it gets as many at once as those
     * do ({@link #FAN_OUTS}), in a lane of its own; and each is a worker that waits on a backend, so it takes one of
     * the {@link #MAX_WORKER_WAITS} too and leaves the {@link ProxyServer#CONTROL_THREADS} free. A {@code DELETE}
     * that finds neither free is answered without waiting: its EDTs get the DELETE all the same, sent again in the
     * background for as long as {@link Backend#closeClientSession} says.
     */
    static final int CLOSE_WAITS = FAN_OUTS;

    private final Semaphore closeWaits = new Semaphore(CLOSE_WAITS);

    /** How many {@code DELETE /mcp} wait for their EDTs now; package-visible for tests. */
    final AtomicInteger closesWaiting = new AtomicInteger();

    /** Waits for the backends to have the DELETEs of a closed client's sessions, as {@link #handleDelete} says. */
    private void awaitDeletes(List<CompletableFuture<Void>> deletes)
    {
        CompletableFuture<Void> all = CompletableFuture.allOf(deletes.toArray(CompletableFuture[]::new));
        if (all.isDone())
        {
            return;
        }
        if (!closeWaits.tryAcquire())
        {
            LOG.info("A client closed its session while " + CLOSE_WAITS + " other closes waited for their EDTs;" //$NON-NLS-1$ //$NON-NLS-2$
                + " answered without waiting, the proxy keeps sending the DELETE"); //$NON-NLS-1$
            return;
        }
        try
        {
            if (!workerWaits.tryAcquire())
            {
                LOG.info("A client closed its session while every worker the proxy lets wait was taken;" //$NON-NLS-1$
                    + " answered without waiting, the proxy keeps sending the DELETE"); //$NON-NLS-1$
                return;
            }
            try
            {
                awaitDeletes(all);
            }
            finally
            {
                workerWaits.release();
            }
        }
        finally
        {
            closeWaits.release();
        }
    }

    private void awaitDeletes(CompletableFuture<Void> all)
    {
        closesWaiting.incrementAndGet();
        try
        {
            all.get(closeWaitMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException e)
        {
            LOG.info("A client closed its session before every EDT confirmed the DELETE of its backend session there;" //$NON-NLS-1$
                + " the proxy keeps sending it"); //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            // The proxy is stopping: the DELETEs go on without this thread.
            Thread.currentThread().interrupt();
        }
        catch (ExecutionException e)
        {
            // Never: a DELETE completes normally, whatever its EDT answers.
            throw new IllegalStateException(e);
        }
        finally
        {
            closesWaiting.decrementAndGet();
        }
    }

    /**
     * Dispatches one {@code POST /mcp} JSON-RPC message: {@code initialize} is answered by
     * the proxy itself and needs no prior session; every other method requires a valid
     * proxy-issued {@code Mcp-Session-Id}. {@code notifications/*} get an empty {@code 202};
     * {@code ping}, {@code tools/list} and {@code tools/call} (plus any other method) are
     * delegated to their dedicated handlers. A body over {@link #MAX_BODY_BYTES} is rejected
     * with {@code 413} before any further processing (see {@link #readBody}). A message that cannot be
     * dispatched ({@link JsonRpc#read}) is answered here as the plugin answers it and never forwarded.
     *
     * @return whether the exchange was handed to an EDT's threads, which answer and close it
     */
    private boolean handlePost(HttpExchange exchange, DeliveryMode mode) throws IOException
    {
        String rawBody = readBody(exchange);
        if (rawBody == null)
        {
            sendPlain(exchange, 413, JsonRpc.error(McpWire.ERROR_INVALID_REQUEST,
                String.format(Locale.ROOT, McpWire.REFUSAL_BODY_TOO_LARGE, MAX_BODY_BYTES), null));
            return false;
        }
        // Read once: every answer below, and every request forwarded, goes by this reading.
        JsonRpc.Message message = JsonRpc.read(rawBody);
        try
        {
            return dispatch(exchange, rawBody, message, mode);
        }
        catch (RuntimeException e)
        {
            // Unexpected, before any EDT had the request: what reaches an EDT is sent from that EDT's threads, or by a
            // route that answers its own failures (handleRouted).
            LOG.log(Level.SEVERE, "Unexpected error handling proxy MCP request", e); //$NON-NLS-1$
            answerUnexpected(exchange, e, McpWire.METHOD_TOOLS_CALL.equals(message.method()), message.id(), null, null);
            return false;
        }
    }

    private static boolean stateless(HttpExchange exchange, JsonObject request)
    {
        var versions = exchange.getRequestHeaders().getOrDefault(Backend.HEADER_PROTOCOL_VERSION, List.of());
        JsonObject meta = Json.obj(Json.obj(request, McpWire.KEY_PARAMS), "_meta");
        return McpVersions.stateless(versions.size() == 1 ? versions.get(0) : null,
            versions.contains(McpVersions.MODERN),
            meta != null && (meta.has(McpVersions.PROTOCOL) || meta.has(McpVersions.CAPABILITIES)),
            Json.str(meta, McpVersions.PROTOCOL));
    }

    private void closeHandedExchange(HttpExchange exchange)
    {
        try { uninterrupted(exchange::close); }
        catch (IOException e) { logUnanswered(exchange, e); }
    }

    private boolean serveStateless(HttpExchange exchange, String raw, JsonRpc.Message message, DeliveryMode mode)
        throws IOException
    {
        var selectors = exchange.getRequestHeaders().get("Edt-Workspace");
        if (selectors != null && (selectors.size() != 1 || selectors.get(0).isBlank()))
        {
            sendPlain(exchange, 400, JsonRpc.error(-32602, "Supply one Edt-Workspace.", message.id()));
            return false;
        }
        if (overloaded() || !workerWaits.tryAcquire())
        {
            sendPlain(exchange, 503, JsonRpc.error(McpWire.ERROR_TOO_MANY_REQUESTS, "Proxy busy.", message.id()));
            return false;
        }
        try
        {
            var route = router.stateless(message.json(), selectors == null ? null : selectors.get(0));
            boolean tool = McpWire.METHOD_TOOLS_CALL.equals(message.method());
            if (route.backend == null || tool && route.workspace == null)
            {
                sendPlain(exchange, 400, JsonRpc.error(-32602, route.backend == null ? route.message(tool)
                    : "Cannot verify the EDT workspace. Update the plugin or refresh the project listing.", message.id()));
                return false;
            }
            String body = tool ? WorkspaceRouting.backendRequest(raw, message.json()) : raw;
            int size = body.getBytes(StandardCharsets.UTF_8).length;
            if (size > MAX_BODY_BYTES)
            {
                sendPlain(exchange, 413, JsonRpc.error(McpWire.ERROR_INVALID_REQUEST,
                    String.format(Locale.ROOT, McpWire.REFUSAL_BODY_TOO_LARGE, MAX_BODY_BYTES), message.id()));
                return false;
            }
            if (heldBytes.tryAcquire(size))
            {
                var call = new StatelessCall(exchange, message.id(), route.backend, mode, body, size, tool,
                    tool ? route.workspace : null, tool ? ProjectRouter.extractProjectArg(message.json()) : null);
                if (route.backend.hand(call)) { return true; }
                heldBytes.release(size);
            }
            sendPlain(exchange, 503, JsonRpc.error(McpWire.ERROR_TOO_MANY_REQUESTS,
                McpWire.notSent("Proxy busy", true, tool), message.id()));
            return false;
        }
        finally
        {
            workerWaits.release();
        }
    }

    private final class StatelessCall implements Backend.HandedCall
    {
        private final HttpExchange exchange;
        private final Object id;
        private final Backend backend;
        private final DeliveryMode mode;
        private final String body;
        private final int size;
        private final boolean tool;
        private final String workspace;
        private final String project;

        StatelessCall(HttpExchange exchange, Object id, Backend backend, DeliveryMode mode, String body,
            int size, boolean tool, String workspace, String project)
        {
            this.exchange = exchange;
            this.id = id;
            this.backend = backend;
            this.mode = mode;
            this.body = body;
            this.size = size;
            this.tool = tool;
            this.workspace = workspace;
            this.project = project;
        }

        @Override public void run()
        {
            try
            {
                var response = backend.stateless(body, exchange.getRequestHeaders(), mode, workspace, project);
                try
                {
                    if (response.statusCode() == 202) { sendEmpty202(exchange); return; }
                    copyContentType(exchange, response);
                    exchange.sendResponseHeaders(response.statusCode(),
                        response.headers().firstValueAsLong(McpWire.HEADER_CONTENT_LENGTH).orElse(0));
                    var out = exchange.getResponseBody();
                    byte[] buffer = new byte[RELAY_BUFFER_BYTES];
                    for (int n; (n = response.body().read(buffer)) >= 0;)
                    {
                        out.write(buffer, 0, n);
                        out.flush();
                    }
                }
                finally
                {
                    backend.closeRelayed(response.body());
                }
            }
            catch (IOException | InterruptedException | RuntimeException e)
            {
                if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); }
                if (exchange.getResponseCode() == -1)
                {
                    fail(e instanceof Backend.OutcomeUnknownException || e instanceof RuntimeException
                        ? McpWire.outcomeUnknown(tool) : McpWire.notSent("Verify EDT credentials and workspace", false, tool));
                }
            }
            finally
            {
                finish();
            }
        }

        @Override public void notRun(String why)
        {
            try { fail(McpWire.notSent(why, true, tool)); }
            finally { finish(); }
        }

        private void fail(String why)
        {
            try { sendPlain(exchange, 502, JsonRpc.error(McpWire.ERROR_BACKEND_UNREACHABLE, why, id)); }
            catch (IOException e) { logUnanswered(exchange, e); }
        }

        private void finish()
        {
            heldBytes.release(size);
            closeHandedExchange(exchange);
        }
    }

    /**
     * {@link #handlePost} for a message it has read. A request of an open session is counted in flight until its
     * exchange is closed, here or by the EDT's threads it is handed to ({@link EdtCall#end}).
     */
    private boolean dispatch(HttpExchange exchange, String rawBody, JsonRpc.Message message, DeliveryMode mode)
        throws IOException
    {
        String[] entered = new String[1];
        boolean handedOver = false;
        try
        {
            handedOver = dispatchMessage(exchange, rawBody, message, mode, entered);
            return handedOver;
        }
        finally
        {
            if (entered[0] != null && !handedOver)
            {
                sessions.leave(entered[0]);
            }
        }
    }

    /** @param entered receives the session counted in flight, if any */
    private boolean dispatchMessage(HttpExchange exchange, String rawBody, JsonRpc.Message message, DeliveryMode mode,
        String[] entered) throws IOException
    {
        Object requestId = message.id();
        if (!message.valid())
        {
            // Not a valid message, so no method to attach to a session: answered as the plugin answers it, before
            // anything else - its session included.
            sendMcpResponse(exchange, 200, message.refusal(), null);
            return false;
        }
        JsonObject requestJson = message.json();
        if (stateless(exchange, requestJson))
        {
            return serveStateless(exchange, rawBody, message, mode);
        }
        String jsonRpcMethod = message.method();
        boolean notification = message.notification();
        // Admission control after classification: a notification - a cancellation above all - and a ping
        // are answered at once and never shed. Everything else is shed rather than let the pool's unbounded
        // queue grow without limit.
        boolean control = notification || McpWire.METHOD_PING.equals(jsonRpcMethod);
        boolean isInitialize = McpWire.METHOD_INITIALIZE.equals(jsonRpcMethod);
        // The session first: a closed one must get its 404 - a retry after a 503 could not revive it.
        String clientSession = isInitialize ? null : sessionId(exchange);
        Boolean sessionCapability = isInitialize ? null
            : sessions.enter(clientSession, mode);
        if (sessionCapability != null)
        {
            entered[0] = clientSession;
        }
        if (!isInitialize && !requireValidSession(exchange, requestId, sessionCapability))
        {
            return false;
        }
        if (message.refusal() != null)
        {
            // Not dispatched, and so never forwarded: a cancellation that is no notification cancels nothing, and a
            // request without an id is served nowhere.
            sendMcpResponse(exchange, 200, message.refusal(), null);
            return false;
        }
        boolean allowStructuredContent = !Boolean.FALSE.equals(sessionCapability);
        if (McpWire.METHOD_TOOLS_CALL.equals(jsonRpcMethod)
            && forwarded.holds(clientSession, requestJson.get(McpWire.KEY_ID)))
        {
            // Before any refusal for load: under the id of a call that holds it, such a refusal would tell that call
            // that nothing ran. One that takes the id after this check is caught where its call is opened
            // (handleRouted), if this request gets that far; two requests sent at once with one id may still see one
            // refused for load.
            refuseDuplicate(exchange, requestId);
            return false;
        }
        if (!control && overloaded())
        {
            refuseForLoad(exchange, jsonRpcMethod, requestId,
                "the proxy is overloaded: more than " + MAX_IN_FLIGHT_REQUESTS + " requests are under way or waiting", null); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }

        if (isInitialize)
        {
            handleInitialize(exchange, requestJson, requestId, mode);
            return false;
        }
        if (notification)
        {
            if (McpWire.METHOD_CANCELLED.equals(jsonRpcMethod))
            {
                String session = sessionId(exchange);
                relayCancellation(session, requestJson, mode);
                if (!sessions.isValid(session, mode))
                {
                    // The session was closed after this request was let in, and that close dropped the session's
                    // marks before this one was added.
                    forwarded.forget(session);
                }
            }
            sendEmpty202(exchange);
            return false;
        }
        if (McpWire.METHOD_PING.equals(jsonRpcMethod))
        {
            handlePing(exchange, requestId);
            return false;
        }
        // Everything below can take this thread for as long as an EDT takes; at most MAX_WORKER_WAITS do so at once,
        // so the rest of the worker pool stays free for notifications and ping. A request routed to one EDT gives
        // the thread back once it is handed to that EDT's threads.
        if (!workerWaits.tryAcquire())
        {
            refuseForLoad(exchange, jsonRpcMethod, requestId,
                "the proxy already serves " + MAX_WORKER_WAITS + " requests on its own threads", null); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
        try
        {
            if (McpWire.METHOD_TOOLS_LIST.equals(jsonRpcMethod))
            {
                String lane = takeFanOut();
                if (lane != null)
                {
                    refuseFanOut(exchange, jsonRpcMethod, requestId, lane, null);
                    return false;
                }
                try
                {
                    handleToolsList(exchange, rawBody, requestId, allowStructuredContent);
                }
                finally
                {
                    fanOuts.release();
                }
                return false;
            }
            return handleRouted(exchange, jsonRpcMethod, rawBody, requestJson, requestId,
                new Delivery(allowStructuredContent, mode));
        }
        finally
        {
            workerWaits.release();
        }
    }

    /**
     * Takes one of the {@link #FAN_OUTS}, waiting for one up to {@link #fanOutWaitMillis}. A proxy that stops
     * ({@link BackendRegistry#stopping()}) gives none: not to a request that comes once it stops, nor to one
     * interrupted while it waits, which stays interrupted, nor to one whose place came free only then, which gives it
     * back: each is the stop's ({@link #refuseFanOut}).
     *
     * @return {@code null} when one was taken, else why not, as {@link #notStarted} says it
     */
    private String takeFanOut()
    {
        if (registry.stopping())
        {
            return Backend.PROXY_STOPPING;
        }
        if (fanOuts.tryAcquire())
        {
            return null;
        }
        try
        {
            if (fanOuts.tryAcquire(fanOutWaitMillis, TimeUnit.MILLISECONDS))
            {
                if (!registry.stopping())
                {
                    return null;
                }
                fanOuts.release();
                return Backend.PROXY_STOPPING;
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return Backend.PROXY_STOPPING;
        }
        return "the proxy already sends " + FAN_OUTS + " requests to every EDT at once, and none of them ended within " //$NON-NLS-1$ //$NON-NLS-2$
            + fanOutWaitMillis + " ms"; //$NON-NLS-1$
    }

    /**
     * Answers a request that got none of the {@link #FAN_OUTS}: refused for load ({@link #refuseForLoad}) when none
     * came free in time; when the proxy stopped while it waited, as the stop answers a request it finds before it was
     * sent anywhere ({@link #notStarted}) - HTTP {@code 200}, why and that nothing ran, and no time to retry in: this
     * proxy is going away. A {@code tools/list} the stop finds under way gets the same answer ({@link #handleToolsList}),
     * so a stop answers it one way wherever it finds it.
     *
     * @param why why it got none, from {@link #takeFanOut}
     * @param local the call, when a cancellation may end its exchange too; {@code null} otherwise
     */
    private void refuseFanOut(HttpExchange exchange, String jsonRpcMethod, Object requestId, String why,
        ForwardedCalls.Call local) throws IOException
    {
        if (!Backend.PROXY_STOPPING.equals(why))
        {
            refuseForLoad(exchange, jsonRpcMethod, requestId, why, local);
            return;
        }
        refuseForTheStop(exchange, jsonRpcMethod, requestId, local);
    }

    /**
     * Answers a request the proxy stops before it sent it anywhere, as {@link #refuseFanOut} says: HTTP {@code 200},
     * why and that nothing ran, and no time to retry in.
     *
     * @param local the call, when a cancellation may end its exchange too; {@code null} otherwise
     */
    private void refuseForTheStop(HttpExchange exchange, String jsonRpcMethod, Object requestId,
        ForwardedCalls.Call local) throws IOException
    {
        boolean isToolCall = McpWire.METHOD_TOOLS_CALL.equals(jsonRpcMethod);
        answerOnce(local, true, () -> writeBackendFailure(exchange,
            McpWire.notSent(Backend.PROXY_STOPPING, true, isToolCall), isToolCall, requestId, local));
    }

    /**
     * Refuses a request the proxy has no capacity for. A {@code tools/call} is refused in a tool result - HTTP
     * {@code 200}, {@code isError} - because that is what an agent reads: most MCP clients surface an HTTP
     * {@code 503} as an opaque transport error and do not retry it. The call was not forwarded, so nothing ran and
     * repeating it is safe even for a tool that writes; the result says so. Every other method keeps the
     * retryable {@code 503} with {@code Retry-After}, its JSON-RPC error {@link McpWire#ERROR_TOO_MANY_REQUESTS}
     * whatever the proxy has no room for, and its text says why and that nothing ran - not that a call was not sent,
     * nor that retrying is safe for a tool that writes ({@link McpWire#notSent(String, boolean, boolean)}) - then
     * when to retry, as {@code Retry-After} says. Once the proxy stops ({@link BackendRegistry#stopping()}), the
     * request is the stop's instead, whatever room it found ({@link #refuseForTheStop}): there is no time to retry in.
     *
     * @param why why the proxy does not start it, as {@link #notStarted} says it
     * @param local the call, when a cancellation may end its exchange too; {@code null} otherwise
     */
    private void refuseForLoad(HttpExchange exchange, String jsonRpcMethod, Object requestId, String why,
        ForwardedCalls.Call local) throws IOException
    {
        if (registry.stopping())
        {
            refuseForTheStop(exchange, jsonRpcMethod, requestId, local);
            return;
        }
        boolean isToolCall = McpWire.METHOD_TOOLS_CALL.equals(jsonRpcMethod);
        String body = failureBody(isToolCall, McpWire.ERROR_TOO_MANY_REQUESTS, McpWire.notSent(why, true, isToolCall)
            + " " + McpWire.retrySameCallIn(RETRY_AFTER_SECONDS), requestId); //$NON-NLS-1$
        if (isToolCall)
        {
            answerLocal(exchange, body, local);
            return;
        }
        exchange.getResponseHeaders().add(McpWire.HEADER_RETRY_AFTER, Integer.toString(RETRY_AFTER_SECONDS));
        sendPlain(exchange, 503, body);
    }

    /** The proxy session a request names in its {@code Mcp-Session-Id} header, or {@code null}. */
    private static String sessionId(HttpExchange exchange)
    {
        return exchange.getRequestHeaders().getFirst(McpWire.HEADER_SESSION_ID);
    }

    /**
     * Validates the {@code Mcp-Session-Id} of a non-{@code initialize} request: a missing
     * header answers {@code 400}, an unknown/expired session answers {@code 404} — both as a
     * JSON-RPC error body, mirroring the plugin's session-header handling. On failure the
     * response has already been sent to {@code exchange}.
     *
     * @return {@code true} when the session is valid and dispatch should continue
     */
    private boolean requireValidSession(HttpExchange exchange, Object requestId, Boolean capability)
        throws IOException
    {
        String sessionId = sessionId(exchange);
        if (sessionId == null || sessionId.isBlank())
        {
            sendPlain(exchange, 400, JsonRpc.error(McpWire.ERROR_INVALID_REQUEST, McpWire.REFUSAL_MISSING_SESSION,
                requestId));
            return false;
        }
        // Judged by the SAME lookup whose value the request will use, so a session closed
        // concurrently cannot be validated here and then read as an unknown (permissive) one later.
        if (capability == null)
        {
            sendPlain(exchange, 404, unknownSessionError(sessionId, requestId));
            return false;
        }
        return true;
    }

    /**
     * Answers {@code initialize} itself: echoes the client's {@code protocolVersion} when it is one the
     * proxy supports, and otherwise - an unknown or absent one - answers the version it speaks to its
     * backends, as the plugin does ({@link #negotiatedProtocolVersion}); advertises
     * {@code capabilities: {"tools":{}, "resources":{"listChanged":false}}}, identifies as {@value #SERVER_NAME}, sends the plugin's
     * {@code instructions}, and issues a
     * fresh {@code Mcp-Session-Id} - unless the proxy's {@link SessionManager} is at its session
     * cap, in which case {@link SessionManager#create()} returns {@code null} and this answers
     * a JSON-RPC error instead of a session (no {@code Mcp-Session-Id} header is issued).
     */
    private void handleInitialize(HttpExchange exchange, JsonObject requestJson, Object requestId, DeliveryMode mode)
        throws IOException
    {
        String clientProtocolVersion = Json.str(Json.obj(requestJson, McpWire.KEY_PARAMS), McpWire.KEY_PROTOCOL_VERSION);
        String protocolVersion = negotiatedProtocolVersion(clientProtocolVersion);

        JsonObject capabilities = new JsonObject();
        capabilities.add(McpWire.KEY_TOOLS, new JsonObject());
        // resources/* go to a backend like any unscoped method: its guide:// and skill:// documents.
        JsonObject resources = new JsonObject();
        resources.addProperty("listChanged", false); //$NON-NLS-1$
        capabilities.add(McpWire.KEY_RESOURCES, resources);

        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty(McpWire.KEY_NAME, SERVER_NAME);
        serverInfo.addProperty(McpWire.KEY_VERSION, proxyVersion());

        JsonObject result = new JsonObject();
        result.addProperty(McpWire.KEY_PROTOCOL_VERSION, protocolVersion);
        result.add(McpWire.KEY_CAPABILITIES, capabilities);
        result.add(KEY_SERVER_INFO, serverInfo);
        result.addProperty(McpWire.KEY_INSTRUCTIONS, McpWire.SERVER_INSTRUCTIONS);

        // The session remembers ITS client's structuredContent capability: the proxy terminates the
        // handshake, so no backend ever sees it, and several clients can share one proxy.
        String sessionId = sessions.create(readStructuredContentCapability(requestJson), mode);
        if (sessionId == null)
        {
            sendMcpResponse(exchange, 200, JsonRpc.error(McpWire.ERROR_INTERNAL,
                String.format(Locale.ROOT, McpWire.REFUSAL_SESSION_LIMIT, SessionManager.MAX_SESSIONS), requestId), null);
            return;
        }
        sendMcpResponse(exchange, 200, JsonRpc.result(result, requestId), sessionId);
    }

    /**
     * The version {@code initialize} answers: the client's when the proxy supports it, else the latest one.
     *
     * @param requested the client's {@code protocolVersion}, {@code null} when absent
     * @return the version to answer
     */
    static String negotiatedProtocolVersion(String requested)
    {
        return requested != null && Backend.SUPPORTED_PROTOCOL_VERSIONS.contains(requested) ? requested
            : Backend.PROTOCOL_VERSION;
    }

    /** Answers {@code ping} itself with an empty result object, per the MCP basic utilities. */
    private void handlePing(HttpExchange exchange, Object requestId) throws IOException
    {
        sendMcpResponse(exchange, 200, JsonRpc.result(new JsonObject(), requestId), null);
    }

    /**
     * Serves {@code tools/list} from an eligible donor, preferring the machine project-list
     * contract and ascending ports. Each donor gets the scan's short wait: a listing changes nothing, so giving up
     * on it is safe, and it holds one of the {@link #FAN_OUTS}. An answer without a tool list, and an authentication
     * or transport failure, try the next candidate, then the cached descriptors. With no cache, authentication failures stay explicit; a
     * proxy with no live backends exposes only its router tools. A session that declined
     * {@code structuredContent} gets the descriptors without their {@code outputSchema}
     * ({@link #toolsListFor}).
     */
    private void handleToolsList(HttpExchange exchange, String rawBody, Object requestId,
        boolean allowStructuredContent) throws IOException
    {
        String authenticationFailure = null;
        Integer unreachablePort = null;
        String withoutTools = null;
        boolean rescan = false;
        for (Backend backend : registry.toolsListDonors())
        {
            // Only the fetch is tried on the next donor when it fails. The answer is written outside this try: a
            // client that left is not a backend that failed, and must cost neither another fetch nor a rescan.
            String raw;
            try
            {
                // Read whole and bounded: the router tools are injected into the descriptor set in memory.
                raw = backend.send(rawBody, McpWire.METHOD_TOOLS_LIST, registry.discoveryTimeoutSeconds);
            }
            catch (Backend.ResponseTooLargeException e)
            {
                sendMcpResponse(exchange, 200, JsonRpc.error(McpWire.ERROR_INTERNAL, e.getMessage() + ".", requestId), null); //$NON-NLS-1$
                return;
            }
            catch (Backend.AuthenticationException e)
            {
                authenticationFailure = e.getMessage();
                continue;
            }
            catch (IOException e)
            {
                if (registry.stopping(e))
                {
                    // The proxy is stopping, not this EDT failing: no other donor is tried, nothing is rescanned, and
                    // the answer is the stop's, as a tools/list the stop finds before its place gets it.
                    refuseFanOut(exchange, McpWire.METHOD_TOOLS_LIST, requestId, Backend.PROXY_STOPPING, null);
                    return;
                }
                unreachablePort = backend.getPort();
                rescan |= Backend.callsForRescan(e);
                continue;
            }
            catch (InterruptedException e)
            {
                // The proxy is stopping (ProxyServer.stop): the stop's answer, as above.
                Thread.currentThread().interrupt();
                refuseFanOut(exchange, McpWire.METHOD_TOOLS_LIST, requestId, Backend.PROXY_STOPPING, null);
                return;
            }
            JsonObject result = Json.obj(Json.parseObject(raw), McpWire.KEY_RESULT);
            if (result == null || !result.has(McpWire.KEY_TOOLS) || !result.get(McpWire.KEY_TOOLS).isJsonArray())
            {
                withoutTools = withoutTools == null ? raw : withoutTools;
                continue;
            }
            String injected = RouterTools.injectIntoToolsList(raw);
            registry.cacheToolsListResponse(injected);
            sendMcpResponse(exchange, 200, toolsListFor(rewriteId(injected, requestId), allowStructuredContent), null);
            return;
        }
        if (rescan)
        {
            registry.refresh();
        }
        String cached = registry.cachedToolsListResponse();
        if (cached != null)
        {
            sendMcpResponse(exchange, 200, toolsListFor(rewriteId(cached, requestId), allowStructuredContent), null);
            return;
        }
        // A discovery-time rejection removes the backend from the candidate list, but its
        // diagnostic must remain visible when no healthy donor or cached descriptors exist.
        for (Backend backend : registry.live())
        {
            String failure = backend.authenticationError();
            if (failure != null)
            {
                authenticationFailure = failure;
                break;
            }
        }
        String body = authenticationFailure != null ? JsonRpc.error(McpWire.ERROR_AUTHENTICATION, authenticationFailure, requestId)
            : withoutTools != null ? withoutToolsAnswer(withoutTools, requestId)
            : unreachablePort != null ? JsonRpc.error(McpWire.ERROR_BACKEND_UNREACHABLE,
                deadBackendMessage(unreachablePort, "", rescan) + ". Ask for tools/list again.", requestId) //$NON-NLS-1$
                : toolsListFor(minimalToolsListResponse(requestId), allowStructuredContent);
        sendMcpResponse(exchange, 200, body, null);
    }

    /** The answer when no EDT gave a tool list: the first EDT's own JSON-RPC error, or that it sent none. */
    private static String withoutToolsAnswer(String raw, Object requestId)
    {
        return Json.isJsonRpcError(raw) ? rewriteId(raw, requestId) : JsonRpc.error(McpWire.ERROR_INTERNAL,
            "EDT answered " + McpWire.METHOD_TOOLS_LIST + " without a tool list. Ask for it again.", requestId); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code tools/list} answer for the calling session. A client that declined {@code structuredContent}
     * gets no tool result carrying one ({@link #withoutStructuredContent}), so a tool that still declared an
     * {@code outputSchema} would have its results rejected by a strict client; the plugin drops the schema for
     * such a client too. The backend's answer and the cached one are left as they are.
     *
     * @param envelopeJson the {@code tools/list} JSON-RPC envelope
     * @param allowStructuredContent whether the calling session accepts {@code structuredContent}
     * @return the envelope, without each descriptor's {@code outputSchema} for a session that declined it
     */
    static String toolsListFor(String envelopeJson, boolean allowStructuredContent)
    {
        if (allowStructuredContent)
        {
            return envelopeJson;
        }
        JsonObject envelope = Json.parseObject(envelopeJson);
        JsonObject result = envelope == null ? null : Json.obj(envelope, McpWire.KEY_RESULT);
        JsonElement tools = result == null ? null : result.get(McpWire.KEY_TOOLS);
        if (tools == null || !tools.isJsonArray())
        {
            return envelopeJson;
        }
        boolean dropped = false;
        for (JsonElement tool : tools.getAsJsonArray())
        {
            if (tool.isJsonObject() && tool.getAsJsonObject().remove(McpWire.KEY_OUTPUT_SCHEMA) != null)
            {
                dropped = true;
            }
        }
        return dropped ? Json.compact(envelope) : envelopeJson;
    }

    /**
     * Handles {@code tools/call} and any other JSON-RPC method through {@link ProjectRouter}:
     * a {@code BACKEND} decision is forwarded and streamed back byte-for-byte, {@code
     * FAN_OUT_LIST_PROJECTS} is merged across every live backend, {@code PROXY_SELF} answers
     * the router tools, and {@code ERROR} is reported in the tool-call error shape for a
     * {@code tools/call} (so MCP clients see {@code isError:true}) or as a plain JSON-RPC
     * error for any other method. A {@code BACKEND} decision is handed to that EDT's threads ({@link #handOver}).
     *
     * @return whether the exchange was handed to an EDT's threads, which answer and close it
     */
    private boolean handleRouted(HttpExchange exchange, String jsonRpcMethod, String rawBody, JsonObject requestJson,
        Object requestId, Delivery delivery) throws IOException
    {
        boolean isToolCall = McpWire.METHOD_TOOLS_CALL.equals(jsonRpcMethod);
        String proxySession = sessionId(exchange);
        JsonElement id = requestJson.get(McpWire.KEY_ID);
        ForwardedCalls.Call local = null;
        if (isToolCall)
        {
            // Registered before its route is resolved - that can rescan the backends and take seconds. Until the
            // call is sent to a backend - routing, the backend's handshake and the workspace check included - a
            // cancellation ends it at once with an empty 202; a tool call the proxy serves itself (the list_projects
            // fan-out, a router tool, a routing error) stays so until it is answered, its late answer suppressed -
            // there is no single backend to forward one to.
            ForwardedCalls.Call call = new ForwardedCalls.Call();
            CancellationSlots.Registration opened = forwarded.open(proxySession, id, call);
            if (opened == CancellationSlots.Registration.DUPLICATE)
            {
                // Another call took the id after dispatch looked for one that holds it.
                refuseDuplicate(exchange, requestId);
                return false;
            }
            if (opened == CancellationSlots.Registration.CANCELLED)
            {
                finishCancelled(exchange, null);
                return false;
            }
            local = call;
            if (!call.onCancel(() -> endFromCancellation(exchange, call)))
            {
                forwarded.close(proxySession, id, call);
                finishCancelled(exchange, call);
                return false;
            }
        }
        boolean handedOver = false;
        try
        {
            ProjectRouter.RouteResult route = router.route(jsonRpcMethod, requestJson);
            if (route.kind == ProjectRouter.RouteResult.Kind.BACKEND)
            {
                if (local != null && !local.handOff(route.backend))
                {
                    // Cancelled while its route was resolved.
                    finishCancelled(exchange, local);
                    return false;
                }
                handedOver = handOver(new EdtCall(exchange, route.backend, isToolCall, rawBody, requestJson, requestId,
                    delivery, local, proxySession, id), jsonRpcMethod);
                return handedOver;
            }
            answerRouted(exchange, route, isToolCall, requestJson, requestId, delivery, local);
        }
        catch (RuntimeException e)
        {
            // Unexpected, and still one answer: a cancellation may have ended this exchange already. Nothing was
            // sent: what reaches an EDT is sent from that EDT's threads.
            LOG.log(Level.SEVERE, "Unexpected error handling a routed MCP request", e); //$NON-NLS-1$
            answerUnexpected(exchange, e, isToolCall, requestId, local, null);
        }
        finally
        {
            if (local != null && !handedOver)
            {
                forwarded.close(proxySession, id, local);
            }
        }
        return false;
    }

    /**
     * Refuses a {@code tools/call} that repeats the id of a {@code tools/call} of its session still under way, as the
     * plugin refuses it: a request JSON-RPC does not allow, never sent. The call that holds the id goes on, and a
     * cancellation of that id still reaches it.
     */
    private void refuseDuplicate(HttpExchange exchange, Object requestId) throws IOException
    {
        sendMcpResponse(exchange, 200,
            JsonRpc.error(McpWire.ERROR_INVALID_REQUEST, McpWire.REFUSAL_DUPLICATE_ID, requestId), null);
    }

    /**
     * Hands a request routed to one EDT to that EDT's threads, when its request fits the bytes the proxy holds for
     * such calls ({@link #HELD_BYTES}) and that EDT has a call free ({@link Backend#MAX_CALLS}); answers it
     * otherwise.
     *
     * @return whether it was handed over: the EDT's threads answer and close it
     */
    private boolean handOver(EdtCall call, String jsonRpcMethod) throws IOException
    {
        if (!call.bytes.tryAcquire(call.requestBytes))
        {
            refuseForLoad(call.exchange, jsonRpcMethod, call.requestId, HELD_BYTES_TAKEN + ", and this request of " //$NON-NLS-1$
                + call.requestBytes + " bytes does not fit", call.local); //$NON-NLS-1$
            return false;
        }
        if (call.backend.hand(call))
        {
            return true;
        }
        call.bytes.release(call.requestBytes);
        String others = registry.live().size() > 1 ? "; calls to its other EDTs are not held up" : ""; //$NON-NLS-1$ //$NON-NLS-2$
        refuseForLoad(call.exchange, jsonRpcMethod, call.requestId, "the proxy already has " + Backend.MAX_CALLS //$NON-NLS-1$
            + " calls under way at the " + edt(call.backend) + others, call.local); //$NON-NLS-1$
        return false;
    }

    /**
     * A request routed to one EDT, run by that EDT's threads ({@link Backend#hand}): it forwards the request, relays
     * the answer, and closes the exchange however that ends.
     */
    private final class EdtCall implements Backend.HandedCall
    {
        final HttpExchange exchange;
        final Backend backend;
        final boolean isToolCall;
        final String rawBody;
        final JsonObject requestJson;
        final Object requestId;
        final Delivery delivery;
        final ForwardedCalls.Call local;
        final String proxySession;
        final JsonElement id;
        /** Where its bytes are held, as it was when the call came: a test may install other bytes meanwhile. */
        final Semaphore bytes = heldBytes;
        final int requestBytes;

        EdtCall(HttpExchange exchange, Backend backend, boolean isToolCall, String rawBody, JsonObject requestJson,
            Object requestId, Delivery delivery, ForwardedCalls.Call local, String proxySession, JsonElement id)
        {
            this.exchange = exchange;
            this.backend = backend;
            this.isToolCall = isToolCall;
            this.rawBody = rawBody;
            this.requestJson = requestJson;
            this.requestId = requestId;
            this.delivery = delivery;
            this.local = local;
            this.proxySession = proxySession;
            this.id = id;
            this.requestBytes = rawBody.getBytes(StandardCharsets.UTF_8).length;
        }

        @Override
        public void run()
        {
            try
            {
                if (isToolCall)
                {
                    forwardToolCall(exchange, backend, rawBody, requestJson, requestId, delivery, local, bytes);
                }
                else
                {
                    forwardToBackend(exchange, backend, rawBody, null, false, requestId, delivery, null,
                        proxySession, bytes);
                }
            }
            catch (IOException e)
            {
                logUnanswered(exchange, e);
            }
            catch (RuntimeException e)
            {
                LOG.log(Level.SEVERE, "Unexpected error forwarding an MCP request to the " + Backend.label(backend.getPort()), e); //$NON-NLS-1$
                // A call is known to be unsent until it is sent; any other request may have reached its EDT.
                answerUnexpected(exchange, e, isToolCall, requestId, local,
                    local == null || local.wasSent() ? backend : null);
            }
            finally
            {
                end();
            }
        }

        @Override
        public void notRun(String why)
        {
            try
            {
                answerOnce(local, true, () -> writeBackendFailure(exchange, notStarted(why, backend, isToolCall),
                    isToolCall, requestId, local));
            }
            catch (IOException e)
            {
                logUnanswered(exchange, e);
            }
            finally
            {
                end();
            }
        }

        private void end()
        {
            sessions.leave(proxySession);
            bytes.release(requestBytes);
            if (local != null)
            {
                forwarded.close(proxySession, id, local);
            }
            closeHandedExchange(exchange);
        }
    }

    /**
     * Answers a request that failed in a way nothing foresees, once, and only if nothing of an answer was written
     * yet. Once it may have reached its EDT, a request of either kind is told that its outcome is unknown, naming
     * that EDT ({@link #outcomeUnknownMessage}) - a tool call in a tool result, which is what an agent reads. Before
     * that, a tool call is told that nothing ran, and any other request gets an internal error, as before.
     *
     * @param sentTo the EDT the request may have reached, or {@code null} when it was not sent
     */
    private void answerUnexpected(HttpExchange exchange, RuntimeException e, boolean isToolCall, Object requestId,
        ForwardedCalls.Call local, Backend sentTo)
    {
        try
        {
            // The thread whose claimed answer failed before any of it went out is still the exchange's one writer.
            answerOnce(local != null && local.writeFailedHere() ? null : local, true, () -> {
                if (exchange.getResponseCode() != -1)
                {
                    // Part of an answer is out: nothing can replace it, and closing the exchange cuts it short.
                    return;
                }
                if (sentTo != null)
                {
                    writeOutcomeUnknown(exchange, sentTo, "the proxy failed while it waited for the answer (" + e //$NON-NLS-1$
                        + ")", isToolCall, requestId, local); //$NON-NLS-1$
                }
                else if (isToolCall)
                {
                    // Not called safe to repeat: a failure nothing foresees may meet the same call again.
                    sendMcpResponse(exchange, 200, failureBody(true, McpWire.ERROR_INTERNAL,
                        McpWire.notSent("the proxy failed (" + e + ")", false), requestId), null); //$NON-NLS-1$ //$NON-NLS-2$
                }
                else
                {
                    sendPlain(exchange, 500, internalError(e, requestId));
                }
            });
        }
        catch (IOException written)
        {
            logUnanswered(exchange, written);
        }
    }

    /**
     * Answers a route the proxy serves on this thread - every kind but {@code BACKEND}. The ones that ask every EDT
     * take one of the {@link #FAN_OUTS} first.
     */
    private void answerRouted(HttpExchange exchange, ProjectRouter.RouteResult route, boolean isToolCall,
        JsonObject requestJson, Object requestId, Delivery delivery,
        ForwardedCalls.Call local) throws IOException
    {
        boolean everyEdt = route.kind == ProjectRouter.RouteResult.Kind.FAN_OUT_LIST_PROJECTS
            || route.kind == ProjectRouter.RouteResult.Kind.PROXY_SELF
                && ProjectRouter.TOOL_ROUTER_REFRESH.equals(ProjectRouter.toolName(requestJson));
        if (everyEdt)
        {
            String lane = takeFanOut();
            if (lane != null)
            {
                refuseFanOut(exchange, McpWire.METHOD_TOOLS_CALL, requestId, lane, local);
                return;
            }
        }
        try
        {
            answerRoutedHere(exchange, route, isToolCall, requestJson, requestId, delivery, local);
        }
        finally
        {
            if (everyEdt)
            {
                fanOuts.release();
            }
        }
    }

    private void answerRoutedHere(HttpExchange exchange, ProjectRouter.RouteResult route, boolean isToolCall,
        JsonObject requestJson, Object requestId, Delivery delivery,
        ForwardedCalls.Call local) throws IOException
    {
        switch (route.kind)
        {
            case FAN_OUT_LIST_PROJECTS:
                // The fan-out always ASKS the backends for the machine listing (the merge needs it), but answers in
                // the format the client asked for: the human table by default, the machine payload only on request.
                handleFanOut(exchange, requestId, ProjectListing.asksForJson(WorkspaceRouting.arguments(requestJson)),
                    delivery, route.backend,
                    WorkspaceRouting.workspace(WorkspaceRouting.arguments(requestJson)), local);
                break;
            case PROXY_SELF:
                handleProxySelf(exchange, requestJson, requestId, delivery, local);
                break;
            case ERROR:
            default:
                answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE,
                    route.message(isToolCall), requestId), local);
                break;
        }
    }

    /**
     * The body that tells a client its request failed: for a {@code tools/call} a tool result with
     * {@code isError}, which is what an agent reads; for any other method a JSON-RPC error. The one place that
     * choice is made - the HTTP status, the headers and who may write the answer stay with the caller.
     *
     * @param jsonRpcCode the error code, when it is a JSON-RPC error
     */
    private static String failureBody(boolean isToolCall, int jsonRpcCode, String message, Object requestId)
    {
        return isToolCall ? JsonRpc.toolError(message, requestId)
            : JsonRpc.error(jsonRpcCode, message, requestId);
    }

    /** Writes an answer to the client; an {@link IOException} it throws is the client's side failing. */
    @FunctionalInterface
    private interface ClientWrite
    {
        void write() throws IOException;
    }

    /**
     * Writes one answer to an exchange that its handler and a cancellation may both end (see
     * {@link ForwardedCalls.Call#onCancel}): whoever claims the call first writes, and the other writes nothing. A
     * winner whose write throws stays the writer: {@link #answerUnexpected}, on its thread, answers that failure while
     * nothing of the answer is out.
     *
     * @param call the exchange's call, or {@code null}: this thread is then its only writer
     * @param waitForTheWinner whether the loser returns only once the winner has written. The handler does:
     *            {@link #handle} closes the exchange next, and must not do so under that write. The cancellation
     *            does not: the exchange it returns to is its own notification's
     * @param answer writes the answer
     */
    private static void answerOnce(ForwardedCalls.Call call, boolean waitForTheWinner, ClientWrite answer)
        throws IOException
    {
        if (call == null)
        {
            answer.write();
            return;
        }
        if (!call.claimAnswer())
        {
            if (waitForTheWinner)
            {
                call.awaitAnswer();
            }
            return;
        }
        try
        {
            answer.write();
        }
        catch (RuntimeException e)
        {
            call.writeFailed();
            throw e;
        }
        finally
        {
            call.answerWritten();
        }
    }

    /** Answers a call with a message the proxy built itself, through {@link #answerOnce}. */
    private void answerLocal(HttpExchange exchange, String body, ForwardedCalls.Call local) throws IOException
    {
        answerOnce(local, true, () -> sendMcpResponse(exchange, 200, body, null));
    }

    /**
     * What a cancellation runs to end the exchange of a call no backend runs: the empty 202, unless the handler
     * has answered already.
     */
    private static void endFromCancellation(HttpExchange exchange, ForwardedCalls.Call call)
    {
        try
        {
            answerOnce(call, false, () -> sendEmpty202(exchange));
        }
        catch (IOException e)
        {
            // The cancelled call's client is gone. Its handler closes the exchange; this thread has its own.
            LOG.info("The client left before its cancelled call was ended: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Ends a cancelled call's exchange from its handler, with no JSON-RPC message, as the plugin does: this thread
     * or the cancellation writes the empty 202, and the handler returns to {@link #handle} only once it is written.
     *
     * @param call the call, or {@code null} for an exchange only its handler can end
     */
    private static void finishCancelled(HttpExchange exchange, ForwardedCalls.Call call) throws IOException
    {
        answerOnce(call, true, () -> sendEmpty202(exchange));
    }

    /**
     * Forwards {@code rawBody} to {@code backend} - WITH the client's own {@code Accept}
     * header (see {@link Backend#forward}), so the backend answers in the
     * framing that client actually asked for - and relays its response back byte-for-byte
     * (status, {@code Content-Type}, body), as {@link #relayBackendResponse} says. The ONE exception is a
     * {@code tools/call} from a session that opted OUT of {@code structuredContent}: that response is
     * rewritten by {@link #relayWithoutStructuredContent}, because the backends share a handshake
     * made by the proxy and cannot apply that gate themselves.
     * <p>
     * The backend's side and the client's side fail apart, and so do "before" and "after" the request was handed
     * to the backend. A failure before - a handshake, the workspace check, a connection that was never made -
     * means nothing ran: the error says a retry is safe. A failure after ({@link Backend.OutcomeUnknownException},
     * or the response breaking off) means the outcome is unknown: the error names the EDT and says to check before
     * repeating a write. Either way the registry rescans only as {@link Backend#callsForRescan} says - a broken
     * connection, not a mere timeout of a busy EDT - and a failure the proxy's stop explains
     * ({@link BackendRegistry#stopping(Throwable)}) is the stop's: answered as such, with no rescan and no EDT blamed.
     * Each is in the tool-call error shape for a
     * {@code tools/call}, a plain JSON-RPC error otherwise. Once the relay has begun to write there is one answer
     * and it is under way: nothing replaces it, whichever side fails ({@link #relayLargeResponse}).
     */
    private void forwardToBackend(HttpExchange exchange, Backend backend, String rawBody, String workspace,
        boolean isToolCall, Object requestId, Delivery delivery, ForwardedCalls.Call call, String client,
        Semaphore bytes) throws IOException
    {
        HttpResponse<InputStream> response;
        try
        {
            String clientAccept = exchange.getRequestHeaders().getFirst(McpWire.HEADER_ACCEPT);
            DeliveryMode mode = delivery.mode();
            response = backend.forward(rawBody, clientAccept, workspace, call,
                client == null ? null : new Backend.Client(client, () -> sessions.isValid(client, mode), mode));
        }
        catch (Backend.AuthenticationException e)
        {
            answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_AUTHENTICATION, e.getMessage(), requestId),
                call);
            return;
        }
        catch (Backend.ClientSessionClosedException e)
        {
            // The client closed its session while this request was on its way: answered as any request on a
            // closed session is, and never sent.
            answerOnce(call, true, () -> sendPlain(exchange, 404, unknownSessionError(client, requestId)));
            return;
        }
        catch (Backend.OutcomeUnknownException e)
        {
            if (Backend.callsForRescan(e))
            {
                registry.refresh();
            }
            answerOnce(call, true, () -> writeOutcomeUnknown(exchange, backend, e.getMessage(), isToolCall, requestId,
                call));
            return;
        }
        catch (Backend.WorkspaceMismatchException | Backend.WorkspaceUnconfirmedException e)
        {
            if (Backend.callsForRescan(e))
            {
                registry.refresh();
            }
            // Only a tools/call names a workspace to check (a request of any other method is forwarded with none),
            // so the text, a call's, is never told to another.
            answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE, e.getMessage(), requestId),
                call);
            return;
        }
        catch (Backend.CancelledBeforeSendException e)
        {
            // Never sent, so never run: end the request the way the backend ends a cancelled one.
            finishCancelled(exchange, call);
            return;
        }
        catch (IOException e)
        {
            // Before the request was handed to the backend: nothing ran.
            if (registry.stopping(e))
            {
                // The proxy stopping, not the EDT failing: answered as the stop is below - no rescan, and no EDT blamed.
                answerOnce(call, true, () -> writeBackendFailure(exchange,
                    notStarted(Backend.PROXY_STOPPING, backend, isToolCall), isToolCall, requestId, call));
                return;
            }
            boolean rescan = Backend.callsForRescan(e);
            if (rescan)
            {
                registry.refresh();
            }
            answerOnce(call, true, () -> writeBackendFailure(exchange,
                notSentMessage(backend.getPort(), e, rescan, isToolCall), isToolCall, requestId, call));
            return;
        }
        catch (InterruptedException e)
        {
            // Interrupted before the request was handed to the backend - a handshake, the workspace check, or before
            // the send: the proxy is stopping (ProxyServer.stop), and nothing ran. Once handed over, an interrupt is an
            // OutcomeUnknownException instead.
            Thread.currentThread().interrupt();
            answerOnce(call, true, () -> writeBackendFailure(exchange,
                notStarted(Backend.PROXY_STOPPING, backend, isToolCall), isToolCall, requestId, call));
            return;
        }
        InputStream backendBody = response.body();
        try
        {
            answerOnce(call, true, () -> relayBackendResponse(exchange, backend, response, backendBody, isToolCall,
                requestId, delivery, call, bytes));
        }
        finally
        {
            // Quietly: the answer is written, and a failure to close the backend's stream is nobody's answer.
            backend.closeRelayed(backendBody);
        }
    }

    /**
     * Relays a backend's response as the answer of the exchange; the caller holds the exchange
     * ({@link #answerOnce}).
     */
    private void relayBackendResponse(HttpExchange exchange, Backend backend, HttpResponse<InputStream> response,
        InputStream backendBody, boolean isToolCall, Object requestId, Delivery delivery,
        ForwardedCalls.Call call, Semaphore bytes) throws IOException
    {
        if (response.statusCode() == 202)
        {
            if (call != null && !call.isCancelled() && sessions.isValid(sessionId(exchange), delivery.mode()))
            {
                // No JSON-RPC message for a call nobody ended: its client did not cancel it and did not close its
                // session. A backend that ends a call nobody cancelled with an empty 202 - a plugin older than the
                // one that answers such a call itself when its MCP server stops does so on a server stop - would
                // otherwise leave the client waiting for an answer that never comes.
                writeOutcomeUnknown(exchange, backend, "the EDT ended the call without a result", isToolCall, //$NON-NLS-1$
                    requestId, call);
                return;
            }
            // No JSON-RPC message - a call its client cancelled, or whose session its client closed: the same answer
            // as the proxy's own, not a chunked body with nothing in it.
            sendEmpty202(exchange);
            return;
        }
        // The backend sessions are opened by the proxy with its own capabilities, so a backend cannot know that
        // this client opted out of structuredContent - and a byte-for-byte relay would hand it the very field it
        // declared it cannot accept. Its tool calls are rewritten instead, whatever the HTTP status: a non-200 body
        // can carry the field just as well.
        boolean rewrite = isToolCall && !delivery.allowStructuredContent();
        long length = response.headers().firstValueAsLong(McpWire.HEADER_CONTENT_LENGTH).orElse(-1L);
        // What is held of it: all of it, up to MAX_BODY_BYTES, and one byte more of one that may be larger.
        int hold = length >= 0 && length <= MAX_BODY_BYTES ? (int)length : MAX_BODY_BYTES + 1;
        if (!bytes.tryAcquire(hold))
        {
            if (!rewrite && length >= 0)
            {
                // Relayed as it comes, as an answer larger than the proxy holds is.
                relayLargeResponse(exchange, backend, response, new byte[0], backendBody, length);
                return;
            }
            writeOutcomeUnknown(exchange, backend, HELD_BYTES_TAKEN + ", so its answer does not fit, " //$NON-NLS-1$
                + (rewrite ? MUST_REWRITE : NO_LENGTH), isToolCall, requestId, call);
            return;
        }
        try
        {
            relayHeld(exchange, backend, response, backendBody, isToolCall, requestId, call,
                rewrite, length);
        }
        finally
        {
            bytes.release(hold);
        }
    }

    /** {@link #relayBackendResponse} for an answer whose bytes are held. */
    private void relayHeld(HttpExchange exchange, Backend backend, HttpResponse<InputStream> response,
        InputStream backendBody, boolean isToolCall, Object requestId, ForwardedCalls.Call call, boolean rewrite,
        long length) throws IOException
    {
        byte[] head;
        try
        {
            head = backendBody.readNBytes(MAX_BODY_BYTES + 1);
        }
        catch (IOException e)
        {
            // The backend's response broke off before any of it was written: still answered as the backend's
            // failure - of a request it had taken.
            writeOutcomeUnknown(exchange, backend, brokeOff(backend, e), isToolCall, requestId, call);
            return;
        }
        if (head.length <= MAX_BODY_BYTES)
        {
            if (rewrite)
            {
                String rewritten;
                try
                {
                    rewritten = rewriteEnvelopes(new String(head, StandardCharsets.UTF_8));
                }
                catch (AnswerTooDeepException e)
                {
                    writeOutcomeUnknown(exchange, backend, "its answer nests deeper than " + Json.MAX_DEPTH //$NON-NLS-1$
                        + " levels, " + MUST_REWRITE, isToolCall, requestId, call); //$NON-NLS-1$
                    return;
                }
                relayWithoutStructuredContent(exchange, response, rewritten);
                return;
            }
            copyContentType(exchange, response);
            writeBytes(exchange, response.statusCode(), head);
            return;
        }
        if (rewrite || length < 0)
        {
            // Not passed on: this client's answer cannot be rewritten in memory, or one without a length cannot be
            // relayed whole - its client could not tell a cut copy from a complete one. The EDT has run the call.
            writeOutcomeUnknown(exchange, backend, "its answer " //$NON-NLS-1$
                + String.format(Locale.ROOT, McpWire.OVER_BUFFER_LIMIT, MAX_BODY_BYTES) + ", " //$NON-NLS-1$
                + (rewrite ? MUST_REWRITE : NO_LENGTH), isToolCall, requestId, call);
            return;
        }
        relayLargeResponse(exchange, backend, response, head, backendBody, length);
    }

    /**
     * What became of a backend's answer that failed to arrive - broken off, or given up on by a proxy that stops
     * ({@code ProxyServer.stop} interrupts the worker that reads it and closes the body). A break-off may be a dead
     * EDT, so the registry rescans as {@link Backend#callsForRescan} says; a stop says nothing about the EDT.
     *
     * @param failure the failed read
     * @return what became of the answer, as {@link #outcomeUnknownMessage} takes it
     */
    private String brokeOff(Backend backend, IOException failure)
    {
        if (registry.stopping(failure))
        {
            return Backend.PROXY_STOPPED_WAITING;
        }
        if (Backend.callsForRescan(failure))
        {
            registry.refresh();
        }
        return "its response broke off (" + Backend.describe(failure) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Relays an answer larger than the proxy holds, under the length its backend gave it: what is held is written,
     * then the rest is copied as it comes, so no more than {@link #MAX_BODY_BYTES} of it is ever in memory. The
     * client reads it whole or not at all: an answer that breaks off short of its length leaves the exchange
     * unfinished, and closing an unfinished exchange closes the connection - the client sees a transport error,
     * as it would from the EDT itself, never a complete-looking answer. That break-off is logged, as the one the
     * client cannot be told about in words.
     *
     * @param head what was read of the answer so far
     * @param length the answer's length, as its backend gave it
     */
    private void relayLargeResponse(HttpExchange exchange, Backend backend, HttpResponse<InputStream> response,
        byte[] head, InputStream backendBody, long length) throws IOException
    {
        copyContentType(exchange, response);
        uninterrupted(() -> exchange.sendResponseHeaders(response.statusCode(), length));
        OutputStream out = exchange.getResponseBody();
        long written = head.length;
        uninterrupted(() -> out.write(head));
        byte[] buffer = new byte[RELAY_BUFFER_BYTES];
        while (written < length)
        {
            int read;
            try
            {
                read = backendBody.read(buffer);
            }
            catch (IOException e)
            {
                logCutShort(backend, e);
                return;
            }
            if (read < 0)
            {
                logCutShort(backend, new java.io.EOFException(written + " of " + length + " bytes")); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            int chunk = read;
            uninterrupted(() -> out.write(buffer, 0, chunk));
            written += read;
        }
        uninterrupted(out::close);
    }

    /** Logs an answer cut short under way, as {@link #brokeOff} tells why. */
    private void logCutShort(Backend backend, IOException failure)
    {
        boolean stopping = registry.stopping(failure);
        String why = brokeOff(backend, failure);
        LOG.log(stopping ? Level.INFO : Level.WARNING, "The answer of the " + Backend.label(backend.getPort()) //$NON-NLS-1$
            + " was cut short while it was relayed, so its client sees the connection close: " + why, failure); //$NON-NLS-1$
    }

    /**
     * {@link #writeBackendFailure} of a request that WAS handed to its EDT: {@link #outcomeUnknownMessage}, in the
     * form a request of its method is answered in - one flag picks both, so the words always fit the form.
     *
     * @param what what became of the answer
     */
    private void writeOutcomeUnknown(HttpExchange exchange, Backend backend, String what, boolean isToolCall,
        Object requestId, ForwardedCalls.Call call) throws IOException
    {
        writeBackendFailure(exchange, outcomeUnknownMessage(backend, what, isToolCall), isToolCall, requestId, call);
    }

    /**
     * Writes the answer for a backend that failed before any of its response was relayed; the caller holds the
     * exchange ({@link #answerOnce}).
     *
     * @param message what happened and what to do, see {@link #notSentMessage} and {@link #outcomeUnknownMessage}
     */
    private void writeBackendFailure(HttpExchange exchange, String message, boolean isToolCall, Object requestId,
        ForwardedCalls.Call call) throws IOException
    {
        if (call != null && call.isCancelled())
        {
            // The client no longer waits for this call, so it gets no error for it. An older backend ends a
            // cancelled call by closing the connection; a dead one is caught by the refresh.
            sendEmpty202(exchange);
            return;
        }
        sendMcpResponse(exchange, 200,
            failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE, message, requestId), null);
    }

    /**
     * Forwards a routed {@code tools/call}, tracked so that its client's {@code notifications/cancelled}
     * can follow it to the backend. A call its session cancelled before it arrived is not forwarded.
     */
    private void forwardToolCall(HttpExchange exchange, Backend backend, String rawBody, JsonObject requestJson,
        Object requestId, Delivery delivery, ForwardedCalls.Call call, Semaphore bytes) throws IOException
    {
        // The call was registered by handleRouted and handed to this backend there; EdtCall closes it.
        forwardToBackend(exchange, backend, WorkspaceRouting.backendRequest(rawBody, requestJson),
            WorkspaceRouting.workspace(WorkspaceRouting.arguments(requestJson)), true, requestId,
            delivery, call, sessionId(exchange), bytes);
    }

    /**
     * Forwards a client's {@code notifications/cancelled} to the backend that runs the call it names,
     * under the backend session that call went out on and with the client's own request id. A failure
     * is logged: the notification has no response to carry it.
     */
    private void relayCancellation(String proxySession, JsonObject requestJson, DeliveryMode mode)
    {
        JsonObject params = Json.obj(requestJson, McpWire.KEY_PARAMS);
        JsonElement requestId = params != null ? params.get(McpWire.KEY_REQUEST_ID) : null;
        // Recorded here, on the ticket; sent from the relay pool, so a slow backend cannot hold a worker
        // thread - the cancellation is answered at once either way.
        ForwardedCalls.Target target = forwarded.cancel(proxySession, requestId);
        if (target == null)
        {
            return;
        }
        // What waits in the backend's queue is rebuilt from the two members it needs, not the client's body.
        String relayed = Json.compact(McpRequests.cancellation(params));
        // A call that finished while this relay waited in the pool is not cancelled: its id may already name another
        // request of the client on that backend session.
        // The session of a call of this client was opened on this client's endpoint.
        boolean accepted = target.backend().cancelLater(relayed, target.session(), mode, target::stillOpen);
        if (!accepted)
        {
            // A burst of cancellations is something clients do; the call it names runs on, and a repeated
            // cancellation may still reach it.
            target.relayRefused();
            LOG.info("Too many notifications waiting for the " + Backend.label(target.backend().getPort()) //$NON-NLS-1$
                + "; this cancellation is dropped"); //$NON-NLS-1$
        }
    }

    /** The answer that carries no JSON-RPC message: to a notification, and to a call its client cancelled. */
    private static void sendEmpty202(HttpExchange exchange) throws IOException
    {
        uninterrupted(() -> exchange.sendResponseHeaders(202, -1));
    }

    /**
     * Whether the client's {@code initialize} allows {@code structuredContent}. Only an explicit
     * {@code capabilities.experimental.structuredContent == false} opts out - an absent block, an empty
     * one or a non-boolean value keeps the permissive default, exactly like the plugin.
     *
     * @param requestJson the parsed initialize request
     * @return {@code false} only when the client explicitly opted out
     */
    private static boolean readStructuredContentCapability(JsonObject requestJson)
    {
        JsonObject experimental =
            Json.obj(Json.obj(Json.obj(requestJson, McpWire.KEY_PARAMS), McpWire.KEY_CAPABILITIES), "experimental"); //$NON-NLS-1$
        if (experimental == null)
        {
            return true;
        }
        JsonElement flag = experimental.get(McpWire.KEY_STRUCTURED_CONTENT);
        if (flag == null || !flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())
        {
            return true;
        }
        return flag.getAsBoolean();
    }

    /**
     * Calls {@code list_projects} on every live backend - or on the one a {@code workspace} selected - and
     * merges the results via {@link FanOut#mergeListings}. A backend whose projects the answer lacks - it did not
     * answer, its list was cut, its plugin has no machine list, it refused the proxy's credentials - contributes
     * none and is named in a warning with its reason; one that did not answer its last listing is given the short
     * discovery timeout. The registry is refreshed once when a connection to one of them failed, unless the proxy
     * stops meanwhile: then the EDT whose failure the stop explains is named with the stop, the EDTs not asked yet as
     * not listed, and nothing is rescanned. The merge is told
     * whether the CALLING SESSION's client accepts {@code structuredContent}: the proxy answered that handshake
     * itself, so the backends never saw the capability and the gate has to be applied here.
     */
    private void handleFanOut(HttpExchange exchange, Object requestId, boolean jsonFormat,
        Delivery delivery, Backend only, String workspace, ForwardedCalls.Call local)
        throws IOException
    {
        List<BackendRegistry.BackendView> views = registry.backendViews();
        // A workspace-scoped listing goes to the backend its route selected, and to no other.
        List<Backend> live = only != null ? List.of(only) : views.stream().map(BackendRegistry.BackendView::backend).toList();
        List<ProjectListing> listings = new ArrayList<>(live.size());
        // Every EDT whose projects are missing from the answer is named in it, with its reason.
        List<String> warnings = new ArrayList<>();
        boolean anyBackendFailed = false;
        boolean stopping = false;
        for (Backend backend : live)
        {
            if (stopping)
            {
                warnings.add(notListed(backend));
                continue;
            }
            try
            {
                // Always ask for the MACHINE payload: the merge reads structuredContent.projects, and
                // the human table of the merged response is re-rendered from it. A backend whose
                // plugin ignores the parameter answers without structuredContent and contributes
                // nothing - the registry reports it as an unsupported plugin version.
                // Each EDT gets the scan's short wait, not a call's: the listing of every other EDT must not wait on
                // one that froze, and this request holds one of the FAN_OUTS meanwhile.
                ProjectListing listing = backend.listProjects(registry.discoveryTimeoutSeconds, workspace);
                BackendRegistry.ProjectsUnknown unknown = BackendRegistry.ProjectsUnknown.of(listing);
                if (unknown != null)
                {
                    warnings.add(missingFromTheAnswer(backend, unknown));
                }
                listings.add(listing);
            }
            catch (Backend.AuthenticationException e)
            {
                warnings.add(e.getMessage());
            }
            catch (IOException e)
            {
                // A stop while this EDT's answer was awaited: the EDTs after it are not asked, and this one is named
                // as the stop names it - a listing sent and given up on, as one the proxy stopped waiting for
                // (Backend#dispatch); any other failure, as not listed.
                stopping = registry.stopping(e);
                warnings.add(stopping && !(e instanceof Backend.OutcomeUnknownException) ? notListed(backend)
                    : missingFromTheAnswer(backend, BackendRegistry.ProjectsUnknown.of(e)));
                anyBackendFailed |= Backend.callsForRescan(e);
            }
            catch (InterruptedException e)
            {
                // The proxy is stopping: this EDT and each one after it is named as not listed, or the answer would
                // read as one without their projects.
                Thread.currentThread().interrupt();
                stopping = true;
                warnings.add(notListed(backend));
            }
        }
        // A stop says nothing of the EDTs, the one that failed before it included: nothing is rescanned - here for a stop
        // this listing met, by the scan itself (BackendRegistry#refresh) for one marked since.
        if (anyBackendFailed && !stopping)
        {
            registry.refresh();
        }
        answerLocal(exchange, FanOut.mergeListings(listings, requestId, jsonFormat, delivery.allowStructuredContent(),
            delivery.mode().plainText(), warnings), local);
    }

    /** The fan-out's warning for an EDT a stopping proxy did not list. */
    private static String notListed(Backend backend)
    {
        return "The proxy did not list the projects of the " + Backend.label(backend.getPort()) + ": " //$NON-NLS-1$ //$NON-NLS-2$
            + Backend.PROXY_STOPPING + "."; //$NON-NLS-1$
    }

    /** The fan-out's warning for an EDT whose projects its answer lacks. */
    private static String missingFromTheAnswer(Backend backend, BackendRegistry.ProjectsUnknown why)
    {
        return why.sentence(backend.getPort()) + "."; //$NON-NLS-1$
    }

    /** Answers {@code router_status} / {@code router_refresh} itself via {@link RouterTools}. */
    private void handleProxySelf(HttpExchange exchange, JsonObject requestJson, Object requestId,
        Delivery delivery, ForwardedCalls.Call local) throws IOException
    {
        boolean plainText = delivery.mode().plainText();
        String body = ProjectRouter.TOOL_ROUTER_REFRESH.equals(ProjectRouter.toolName(requestJson))
            ? RouterTools.routerRefresh(registry, requestId, delivery.allowStructuredContent(), plainText)
            : RouterTools.routerStatus(registry, requestId, delivery.allowStructuredContent(), plainText);
        answerLocal(exchange, body, local);
    }

    /**
     * Relays a backend {@code tools/call} response to a client that cannot accept
     * {@code structuredContent}: the structured payload is moved into {@code content} as text and the
     * field is dropped, mirroring the plugin's own text-only response for such a client. A response
     * that carries no {@code structuredContent} (a Markdown tool) is passed through unchanged, and so
     * is anything that is not parseable JSON.
     *
     * @param exchange the client exchange to answer
     * @param response the backend response
     * @param rewritten the response body, rewritten IN PLACE ({@link #rewriteEnvelopes}), line by line, so a
     *        multi-event SSE body keeps every event, its order and its framing (id/event lines) - collapsing it to
     *        the last event would drop progress notifications the client is entitled to
     */
    private void relayWithoutStructuredContent(HttpExchange exchange, HttpResponse<InputStream> response,
        String rewritten) throws IOException
    {
        copyContentType(exchange, response);
        writeBytes(exchange, response.statusCode(), rewritten.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Applies {@link #withoutStructuredContent} to every JSON-RPC envelope in a response body, be it
     * a bare JSON object or an SSE stream. Every non-{@code data:} line is copied verbatim.
     *
     * @param raw the backend's response body
     * @return the body with each envelope's structured payload moved into its text channel
     */
    static String rewriteEnvelopesForTest(String raw)
    {
        return rewriteEnvelopes(raw);
    }

    /** An answer that must be rewritten and nests deeper than {@link Json#MAX_DEPTH}. */
    private static final class AnswerTooDeepException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
    }

    private static String rewriteEnvelopes(String raw)
    {
        if (SseBody.isBareJson(raw))
        {
            return withoutStructuredContent(raw);
        }
        // Each event's payload is rewritten as ONE envelope, however many data lines carry it.
        return SseBody.rewrite(raw, McpProxyHandler::withoutStructuredContent);
    }

    /**
     * Moves an envelope's {@code result.structuredContent} into {@code content} as capped text and
     * drops the field - the shape the plugin itself returns to a client that cannot accept it.
     * Anything without that field (a Markdown tool, an error, a notification, an unparseable body) is
     * returned unchanged.
     *
     * @param envelopeJson one JSON-RPC envelope
     * @return the rewritten envelope, or the input when there is nothing to move
     * @throws AnswerTooDeepException when it nests too deep to be rewritten, so the field could not be dropped
     */
    private static String withoutStructuredContent(String envelopeJson)
    {
        JsonObject envelope = Json.parseObject(envelopeJson);
        if (envelope == null && Json.isTooDeep(envelopeJson))
        {
            throw new AnswerTooDeepException();
        }
        JsonObject result = envelope == null ? null : Json.obj(envelope, McpWire.KEY_RESULT);
        JsonElement structured = result == null ? null : result.get(McpWire.KEY_STRUCTURED_CONTENT);
        if (structured == null)
        {
            return envelopeJson;
        }
        result.remove(McpWire.KEY_STRUCTURED_CONTENT);
        result.add(McpWire.KEY_CONTENT, JsonRpc.payloadAsText(structured));
        return Json.compact(envelope);
    }

    /** A relayed answer keeps the {@code Content-Type} its backend gave it. */
    private static void copyContentType(HttpExchange exchange, HttpResponse<InputStream> response)
    {
        response.headers().firstValue(McpWire.HEADER_CONTENT_TYPE)
            .ifPresent(contentType -> exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, contentType));
    }

    /** The chunk size of the relay copy. */
    private static final int RELAY_BUFFER_BYTES = 16 * 1024;

    /**
     * Sends a genuine MCP JSON-RPC response, choosing SSE or plain-JSON framing from the
     * request's {@code Accept} header exactly like the plugin's transport: SSE
     * ({@code event: message} / {@code id: N} / {@code data: <body>}) when {@code Accept}
     * contains {@code text/event-stream}, plain JSON otherwise. Adds the
     * {@code Mcp-Session-Id} response header when {@code sessionIdOrNull} is not {@code null}
     * (the {@code initialize} response only).
     */
    private void sendMcpResponse(HttpExchange exchange, int status, String body, String sessionIdOrNull)
        throws IOException
    {
        if (sessionIdOrNull != null)
        {
            exchange.getResponseHeaders().add(McpWire.HEADER_SESSION_ID, sessionIdOrNull);
        }
        String acceptHeader = exchange.getRequestHeaders().getFirst(McpWire.HEADER_ACCEPT);
        boolean acceptsSse = acceptHeader != null && acceptHeader.contains(McpWire.TEXT_EVENT_STREAM);
        exchange.getResponseHeaders().add(HEADER_CONNECTION, VALUE_KEEP_ALIVE);
        if (acceptsSse)
        {
            exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.TEXT_EVENT_STREAM);
            exchange.getResponseHeaders().add(McpWire.HEADER_CACHE_CONTROL, McpWire.VALUE_NO_CACHE);
            String frame = SseBody.sseEvent(eventIdCounter.incrementAndGet(), body);
            writeBytes(exchange, status, frame.getBytes(StandardCharsets.UTF_8));
        }
        else
        {
            exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
            writeBytes(exchange, status, body.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Sends a transport-level (non-MCP-framed) plain JSON response, no SSE consideration. */
    static void sendPlain(HttpExchange exchange, int status, String body) throws IOException
    {
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
        writeBytes(exchange, status, body.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Writes a whole answer, with its length: the one writer of every answer the proxy has in memory - its own,
     * a relayed one, and those of {@link ProxyServer} and {@link BearerAuthentication}.
     *
     * @param bytes the body
     */
    static void writeBytes(HttpExchange exchange, int status, byte[] bytes) throws IOException
    {
        uninterrupted(() -> {
            // -1 is the JDK's "no body" (Content-Length: 0); 0 would be a chunked body.
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            try (OutputStream os = exchange.getResponseBody())
            {
                os.write(bytes);
            }
        });
    }

    /**
     * Runs a write to a client with the thread's interrupt held back, and sets it again afterwards. The proxy stops
     * by interrupting its workers ({@code ProxyServer.stop}), and the JDK's server writes to an interruptible
     * channel: a write made while the interrupt is set closes the connection instead of sending - and the answer an
     * interrupted worker owes its client is exactly the one that says the proxy stopped. Every write to a client,
     * and the closing of its exchange, goes through here. A worker already inside a write when the interrupt comes
     * is not helped: that write fails, and its client sees the connection close.
     */
    private static void uninterrupted(ClientWrite write) throws IOException
    {
        boolean interrupted = Thread.interrupted();
        try
        {
            write.write();
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Reads the request body within the bounds of the drain in effect ({@link #readBody(HttpExchange, long, long)}). */
    private String readBody(HttpExchange exchange) throws IOException
    {
        return readBody(exchange, drainMaxBytes, drainMaxMillis);
    }

    // <mirrored region: request body read>
    /**
     * Reads a body of at most {@link #MAX_BODY_BYTES}, never holding more than that plus one byte. It is the bounded
     * read of {@link #readBody(HttpExchange, long, long)}; which other bodies its module reads with it,
     * {@link #MAX_BODY_BYTES} says. Being inside this region, it is the same text in the plugin and in the proxy.
     *
     * @param in the body
     * @return the whole body as UTF-8 text, or {@code null} when it is larger than the cap
     */
    static String readBounded(InputStream in) throws IOException
    {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        return bytes.length > MAX_BODY_BYTES ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Reads a request body of at most {@link #MAX_BODY_BYTES}, never holding more than that plus one byte. A declared
     * {@code Content-Length} over the cap is refused without reading the body; an absent or understated one (chunked
     * transfer) is caught by the bounded read itself. Either way the rest of a refused body is read off and dropped
     * within the two bounds given ({@link #discardRefusedBody}) before this returns. A body read whole is closed; a
     * refused one is not - closing the container's stream reads on for the rest of it, and the refusal has to be
     * written first: closing the exchange closes it.
     * <p>
     * This region is kept identical in the plugin's {@code HttpTransport} and the proxy's
     * {@code McpProxyHandler}, two builds that share no code; the proxy's {@code MirroredSourcesTest} compares
     * them.
     *
     * @param exchange the exchange whose request body is read
     * @param drainMaxBytes how much of a refused body is read off at most
     * @param drainMaxMillis for how long at most
     * @return the decoded UTF-8 body, or {@code null} when it exceeds {@link #MAX_BODY_BYTES}: the caller must answer
     *         {@code 413} and must not read the exchange further
     * @throws java.io.IOException if the client connection is lost while reading
     */
    static String readBody(com.sun.net.httpserver.HttpExchange exchange, long drainMaxBytes, long drainMaxMillis)
        throws java.io.IOException
    {
        java.io.InputStream in = exchange.getRequestBody();
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length"); //$NON-NLS-1$
        if (contentLength != null)
        {
            try
            {
                if (Long.parseLong(contentLength.trim()) > MAX_BODY_BYTES)
                {
                    discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
                    return null;
                }
            }
            catch (NumberFormatException malformed)
            {
                // Fall through to the bounded read, which enforces the cap regardless.
            }
        }
        String body = readBounded(in);
        if (body == null)
        {
            discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
            return null;
        }
        in.close();
        return body;
    }

    /**
     * Reads off and drops what is left of a request body that is being refused, within two bounds. A body is
     * refused at the cap while its client goes on sending it: closing the exchange then resets the connection
     * (the JDK reads off at most 64 KB on close), and the reset can reach the client before the refusal does.
     * When a bound is passed, or the client's stream breaks, the rest stays unread and the response is marked
     * {@code Connection: close}: the server closes such a connection, and the client must not send its next
     * request on it.
     * <p>
     * The time bound is checked between reads, so it ends a body that keeps arriving slowly; a sender that
     * stops altogether holds this thread inside the read, exactly as a stalled body under the cap does.
     *
     * @param exchange the exchange whose request is refused
     * @param in its request body
     * @param drainMaxBytes how much of the body is read off at most
     * @param drainMaxMillis for how long at most
     */
    static void discardRefusedBody(com.sun.net.httpserver.HttpExchange exchange, java.io.InputStream in,
        long drainMaxBytes, long drainMaxMillis)
    {
        long left = drainMaxBytes;
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(drainMaxMillis);
        byte[] scratch = new byte[64 * 1024];
        try
        {
            while (left > 0 && System.nanoTime() - deadline < 0)
            {
                int read = in.read(scratch, 0, (int)Math.min(scratch.length, left));
                if (read < 0)
                {
                    return;
                }
                left -= read;
            }
        }
        catch (java.io.IOException e)
        {
            // The client stopped mid-body: nothing more comes on this connection.
        }
        exchange.getResponseHeaders().set("Connection", "close"); //$NON-NLS-1$ //$NON-NLS-2$
    }
    // </mirrored region>

    /** Re-stamps the {@code id} of a cached raw JSON-RPC response with the caller's request id. */
    private static String rewriteId(String rawEnvelope, Object requestId)
    {
        JsonObject envelope = Json.parseObject(rawEnvelope);
        if (envelope == null)
        {
            return rawEnvelope;
        }
        JsonRpc.writeId(envelope, requestId);
        return Json.compact(envelope);
    }

    /** Builds the zero-backend, zero-cache {@code tools/list} response: ONLY the router tools. */
    private static String minimalToolsListResponse(Object requestId)
    {
        JsonObject result = new JsonObject();
        result.add(McpWire.KEY_TOOLS, RouterTools.descriptorsArray());
        return JsonRpc.result(result, requestId);
    }

    /**
     * What a request learns of an EDT that failed before it was handed anything that could change its state.
     *
     * @param what what failed, appended to "stopped responding"; may be empty
     * @return the sentence, without its final period
     */
    private static String deadBackendMessage(int port, String what, boolean rescanned)
    {
        return Backend.label(port) + STOPPED_RESPONDING + what + (rescanned ? "; " + RESCANNED : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What {@link #deadBackendMessage} says of the EDT, after its {@link Backend#label}. */
    static final String STOPPED_RESPONDING = " stopped responding"; //$NON-NLS-1$

    /** What {@link #deadBackendMessage} adds when the EDT's failure made the proxy scan again. */
    static final String RESCANNED = "the proxy refreshed its list of EDTs"; //$NON-NLS-1$

    /**
     * {@link #deadBackendMessage} for a request: the backend failed BEFORE the request was handed to it - its
     * handshake, the workspace check or the connection itself - so nothing ran. A backend whose answer there was too
     * large to buffer did not stop responding, and repeating the request meets the same answer: that is said instead,
     * and what to do follows.
     *
     * @param toolCall whether the request is a {@code tools/call}
     */
    private static String notSentMessage(int port, IOException cause, boolean rescanned, boolean toolCall)
    {
        if (cause instanceof Backend.ResponseTooLargeException tooLarge)
        {
            return McpWire.notSent(tooLarge.why(), false, toolCall) + " " //$NON-NLS-1$
                + McpWire.sentence(McpWire.CALL_EDT_DIRECTLY);
        }
        if (cause instanceof Backend.HandshakeRefusedException)
        {
            // It is answering: it did not stop responding, and what it refused may be free again later.
            return McpWire.notSent(cause.getMessage(), true, toolCall);
        }
        return McpWire.notSent(deadBackendMessage(port, " (" + Backend.describe(cause) + ")", rescanned), true, //$NON-NLS-1$ //$NON-NLS-2$
            toolCall);
    }

    /** @return the EDT, by its port and, when the proxy knows it, the workspace it runs */
    private String edt(Backend backend)
    {
        String workspace = workspaceOf(backend);
        return Backend.label(backend.getPort()) + (workspace == null ? "" : " (workspace '" + workspace + "')"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** @return the workspace the EDT reported, or {@code null} when the proxy does not know it now */
    private String workspaceOf(Backend backend)
    {
        return registry.backendViews().stream().filter(view -> view.backend() == backend)
            .map(BackendRegistry.BackendView::workspace).filter(id -> id != null).findFirst().orElse(null);
    }

    /**
     * The message for a request that WAS handed to its EDT and got no complete answer: that it was sent and what
     * became of the answer, then its outcome in the form a request of its method is told it
     * ({@link McpWire#outcomeUnknown}). It must not invite a repeat: a call may have run, and repeating a write on
     * that guess would do it twice. A {@code tools/call} is also told which EDT's history may hold it.
     *
     * @param what what became of the answer
     * @param toolCall whether the request is a {@code tools/call}
     */
    private String outcomeUnknownMessage(Backend backend, String what, boolean toolCall)
    {
        int port = backend.getPort();
        String sent = "The request was sent to the " + Backend.label(port) + ", and " + what + ". " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + McpWire.outcomeUnknown(toolCall);
        if (!toolCall)
        {
            return sent;
        }
        // Through the proxy get_mcp_history goes to the EDT its workspace selects - without one, to the first
        // EDT, which is not necessarily this one.
        String workspace = workspaceOf(backend);
        String which = workspace != null
            ? "Pass workspace '" + workspace + "' to " + McpWire.TOOL_GET_MCP_HISTORY + " to ask that EDT." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : ProjectRouter.TOOL_ROUTER_STATUS + " shows the workspace id of the " + Backend.label(port) //$NON-NLS-1$
                + " once that EDT reports it: pass it to " + McpWire.TOOL_GET_MCP_HISTORY + " to ask that EDT."; //$NON-NLS-1$ //$NON-NLS-2$
        return sent + " " + which; //$NON-NLS-1$
    }

    /**
     * What a request routed to one EDT, which it names, and that the proxy did not start is told: why, and that
     * nothing ran - the one form ({@link McpWire#notSent(String, boolean, boolean)}). What holds it back passes, so
     * repeating a call is safe. A request of another method is named a request: it is no call.
     *
     * @param why why the proxy did not start it, a sentence without its final period
     * @param backend the EDT it was routed to
     * @param toolCall whether the request is a {@code tools/call}
     * @return the text
     */
    private String notStarted(String why, Backend backend, boolean toolCall)
    {
        return McpWire.notSent((toolCall ? "the call" : "the request") + " was for the " + edt(backend) + ", and " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + why, true, toolCall);
    }

    /** The JSON-RPC error for a request on a proxy session that is not, or no longer, open. */
    private static String unknownSessionError(String sessionId, Object requestId)
    {
        return JsonRpc.error(McpWire.ERROR_INVALID_REQUEST, String.format(Locale.ROOT,
            McpWire.REFUSAL_UNKNOWN_SESSION, sessionId),
            requestId);
    }

    /** The proxy's own version; see {@link ProxyVersion} for how it is resolved. */
    private static String proxyVersion()
    {
        return ProxyVersion.current();
    }

    /** The JSON-RPC internal-error body for a failure nothing narrower handled. */
    private static String internalError(Exception e, Object requestId)
    {
        return JsonRpc.error(McpWire.ERROR_INTERNAL, "Internal proxy error: " + e.getMessage(), requestId); //$NON-NLS-1$
    }

    /** Answers {@code 405} to an HTTP method an endpoint of the proxy does not serve: the one body for all of them. */
    static void sendMethodNotAllowed(HttpExchange exchange) throws IOException
    {
        sendPlain(exchange, 405, simpleError(McpWire.MESSAGE_METHOD_NOT_ALLOWED));
    }

    /**
     * The body of a refusal outside MCP - of an HTTP method, of a caller - on every endpoint of the proxy:
     * {@code {"error":"..."}}.
     *
     * @param message what was refused
     * @return the body
     */
    static String simpleError(String message)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpWire.KEY_ERROR, message);
        return Json.compact(envelope);
    }
}
