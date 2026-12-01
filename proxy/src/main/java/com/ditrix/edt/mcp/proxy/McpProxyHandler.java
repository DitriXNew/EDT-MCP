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
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

/**
 * The proxy's MCP Streamable HTTP transport: the single {@code /mcp} request handler.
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

    // ------------------------------------------------------------------------------------
    // HTTP wire constants (mirrors com.ditrix.edt.mcp.server.transport.McpHttpHandler /
    // com.ditrix.edt.mcp.server.protocol.McpConstants — the proxy module has no compile
    // dependency on the plugin, so the literal values are duplicated here).
    // ------------------------------------------------------------------------------------

    private static final String HEADER_CACHE_CONTROL = "Cache-Control"; //$NON-NLS-1$
    private static final String HEADER_CONNECTION = "Connection"; //$NON-NLS-1$
    private static final String HEADER_CONTENT_LENGTH = "Content-Length"; //$NON-NLS-1$
    private static final String HEADER_RETRY_AFTER = "Retry-After"; //$NON-NLS-1$

    private static final String VALUE_NO_CACHE = "no-cache"; //$NON-NLS-1$
    private static final String VALUE_KEEP_ALIVE = "keep-alive"; //$NON-NLS-1$
    private static final String VALUE_TEXT_EVENT_STREAM = "text/event-stream"; //$NON-NLS-1$

    private static final String HTTP_METHOD_DELETE = "DELETE"; //$NON-NLS-1$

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
     * the proxy answered the same question two different ways). Backend responses that are
     * merely RELAYED are streamed, never buffered, and are not subject to it.</p>
     */
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    /**
     * Reads a body the proxy has to hold in memory, under {@link #MAX_BODY_BYTES}: the one reader of every such
     * body, a client's or a backend's. What an oversized one means is its caller's to say.
     *
     * @param in the body
     * @return the whole body as UTF-8 text, or {@code null} when it is larger than the cap - never more than the
     *         cap plus one byte is held
     */
    static String readBounded(InputStream in) throws IOException
    {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        return bytes.length > MAX_BODY_BYTES ? null : new String(bytes, StandardCharsets.UTF_8);
    }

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
     */
    static final int MAX_IN_FLIGHT_REQUESTS = 50;

    /** How long a request refused for load is told to wait: the {@code Retry-After} value, in seconds. */
    static final int RETRY_AFTER_SECONDS = 2;

    private static final String KEY_SERVER_INFO = "serverInfo"; //$NON-NLS-1$

    /**
     * The words that tell an agent its call never left the proxy, so nothing ran and repeating it is safe, also
     * for a tool that writes. Said only where the call provably was not sent - a refusal for load, an unknown
     * ownership, an unconfirmed workspace, a failure before the hand-over; other refusals before the send (a
     * routing error, a workspace mismatch, an authentication refusal) do not say it. A call that was sent gets
     * {@link #outcomeUnknownMessage} instead, never these words.
     */
    static final String CALL_NOT_SENT = "the call was not sent, so nothing ran"; //$NON-NLS-1$

    private final BackendRegistry registry;
    private final SessionManager sessions;
    private final ProjectRouter router;
    private final BearerAuthentication authentication;

    /** Forwarded tool calls still in flight, which {@code notifications/cancelled} follows to their backend. */
    private final ForwardedCalls forwarded = new ForwardedCalls();

    /**
     * Requests that wait on a backend at once - routed tool calls, the {@code list_projects} fan-out,
     * {@code tools/list}, any other routed method. Such a worker waits for the whole backend call, so this
     * stays below the worker pool ({@link ProxyServer#WORKER_THREADS}): the threads it leaves free keep a
     * {@code notifications/cancelled} and a {@code ping} served while calls run.
     */
    static final int MAX_BACKEND_REQUESTS = ProxyServer.WORKER_THREADS - ProxyServer.CONTROL_THREADS;

    private final java.util.concurrent.Semaphore backendRequests = new java.util.concurrent.Semaphore(MAX_BACKEND_REQUESTS);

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
            LOG.warning("Proxy worker pool overloaded (active=" + active + ", queued=" + queued //$NON-NLS-1$ //$NON-NLS-2$
                + "), refusing the request"); //$NON-NLS-1$
            return true;
        }
        return false;
    }

    /**
     * Handles one {@code /mcp} HTTP exchange. {@code POST} dispatches the MCP JSON-RPC
     * message, {@code DELETE} closes the caller's session, every other HTTP method is
     * rejected with {@code 405}. Never lets an exception escape: any failure not already
     * handled by a narrower catch is reported as a JSON-RPC internal-error {@code 500} - except
     * a client that went away, which is logged and gets no second response.
     *
     * @param exchange the HTTP exchange to serve
     */
    @Override
    public void handle(HttpExchange exchange) throws IOException
    {
        try
        {
            if (!authentication.authorize(exchange))
            {
                return;
            }
            String method = exchange.getRequestMethod();
            if (HTTP_METHOD_DELETE.equals(method))
            {
                handleDelete(exchange);
            }
            else if (McpWire.HTTP_METHOD_POST.equals(method))
            {
                handlePost(exchange);
            }
            else
            {
                sendPlain(exchange, 405, buildSimpleError("Method not allowed")); //$NON-NLS-1$
            }
        }
        catch (IOException e)
        {
            // What arrives here is the client's side of the exchange: it went away while its request was read or
            // its answer written. A client may do that, and nothing more can be sent to it. No backend failure
            // can take this path: each call that talks to a backend - Backend.forward, send and listProjects, and
            // every read of a backend's response body - sits in a try that answers for it, and the registry and
            // the router declare no IOException at all.
            LOG.info("The client left before its " + exchange.getRequestMethod() + " /mcp was answered: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage());
        }
        catch (Exception e) // NOSONAR: the transport choke point must never let an exception escape
        {
            LOG.log(Level.SEVERE, "Unexpected error handling proxy MCP request", e); //$NON-NLS-1$
            try
            {
                sendPlain(exchange, 500, internalError(e, null));
            }
            catch (IOException ignored)
            {
                // client already gone
            }
        }
        finally
        {
            exchange.close();
        }
    }

    /**
     * Closes the caller's proxy-issued session (idempotent - an unknown or absent session
     * id is simply ignored) and answers {@code 200}. The backend sessions opened for this client are closed
     * with it, before the answer: from here on nothing is sent for this client and no backend session is opened
     * or reopened for it, and each backend is told at once ({@link Backend#closeClientSession}) - also one where
     * a call of this client still waits.
     */
    private void handleDelete(HttpExchange exchange) throws IOException
    {
        String sessionId = sessionId(exchange);
        sessions.close(sessionId);
        // The client's own backend sessions go with its proxy session - before the answer, so a client that is
        // already gone cannot skip it. Only the bookkeeping runs here; the backends are told off this thread.
        if (sessionId != null)
        {
            // Cancellations that waited for a call of this session wait for nothing now.
            forwarded.forget(sessionId);
            // Every backend the registry knows, not only the live ones: a backend a scan missed for a moment
            // keeps its client sessions until it is closed here.
            for (Backend backend : registry.known())
            {
                backend.closeClientSession(sessionId);
            }
        }
        sendPlain(exchange, 200, ""); //$NON-NLS-1$
    }

    /**
     * Dispatches one {@code POST /mcp} JSON-RPC message: {@code initialize} is answered by
     * the proxy itself and needs no prior session; every other method requires a valid
     * proxy-issued {@code Mcp-Session-Id}. {@code notifications/*} get an empty {@code 202};
     * {@code ping}, {@code tools/list} and {@code tools/call} (plus any other method) are
     * delegated to their dedicated handlers. A body over {@link #MAX_BODY_BYTES} is rejected
     * with {@code 413} before any further processing (see {@link #readBody}). A message that cannot be
     * dispatched ({@link JsonRpc#read}) is answered here as the plugin answers it and never forwarded.
     */
    private void handlePost(HttpExchange exchange) throws IOException
    {
        String rawBody = readBody(exchange);
        if (rawBody == null)
        {
            sendPlain(exchange, 413, JsonRpc.error(McpWire.ERROR_INVALID_REQUEST,
                "Request body exceeds the " + MAX_BODY_BYTES + "-byte limit", null)); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        // Read once: every answer below, and every request forwarded, goes by this reading.
        JsonRpc.Message message = JsonRpc.read(rawBody);
        Object requestId = message.id();
        if (!message.valid())
        {
            // Not a valid message, so no method to attach to a session: answered as the plugin answers it, before
            // anything else - its session included.
            sendMcpResponse(exchange, 200, message.refusal(), null);
            return;
        }
        JsonObject requestJson = message.json();
        String jsonRpcMethod = message.method();
        boolean notification = message.notification();
        // Admission control after classification: a notification - a cancellation above all - and a ping
        // are answered at once and never shed. Everything else is shed rather than let the pool's unbounded
        // queue grow without limit.
        boolean control = notification || McpWire.METHOD_PING.equals(jsonRpcMethod);
        boolean isInitialize = McpWire.METHOD_INITIALIZE.equals(jsonRpcMethod);
        // The session first: a closed one must get its 404 - a retry after a 503 could not revive it.
        Boolean sessionCapability = isInitialize ? null
            : sessions.capabilityOf(sessionId(exchange));
        if (!isInitialize && !requireValidSession(exchange, requestId, sessionCapability))
        {
            return;
        }
        if (message.refusal() != null)
        {
            // Not dispatched, and so never forwarded: a cancellation that is no notification cancels nothing, and a
            // request without an id is served nowhere.
            sendMcpResponse(exchange, 200, message.refusal(), null);
            return;
        }
        boolean allowStructuredContent = !Boolean.FALSE.equals(sessionCapability);
        if (!control && overloaded())
        {
            refuseForLoad(exchange, jsonRpcMethod, requestId, allowStructuredContent, McpWire.ERROR_INTERNAL,
                "Proxy overloaded, retry later"); //$NON-NLS-1$
            return;
        }

        if (isInitialize)
        {
            handleInitialize(exchange, requestJson, requestId);
            return;
        }
        if (notification)
        {
            if (McpWire.METHOD_CANCELLED.equals(jsonRpcMethod))
            {
                String session = sessionId(exchange);
                relayCancellation(session, requestJson);
                if (!sessions.isValid(session))
                {
                    // The session was closed after this request was let in, and that close dropped the session's
                    // marks before this one was added.
                    forwarded.forget(session);
                }
            }
            sendEmpty202(exchange);
            return;
        }
        if (McpWire.METHOD_PING.equals(jsonRpcMethod))
        {
            handlePing(exchange, requestId);
            return;
        }
        // Everything below can wait on a backend for as long as it runs; at most MAX_BACKEND_REQUESTS do so
        // at once, so the rest of the worker pool stays free for notifications and ping.
        if (!backendRequests.tryAcquire())
        {
            refuseForLoad(exchange, jsonRpcMethod, requestId, allowStructuredContent, McpWire.ERROR_BACKEND_UNREACHABLE,
                "The proxy already waits on " + MAX_BACKEND_REQUESTS + " backend requests; retry after " //$NON-NLS-1$ //$NON-NLS-2$
                    + RETRY_AFTER_SECONDS + " s."); //$NON-NLS-1$
            return;
        }
        try
        {
            if (McpWire.METHOD_TOOLS_LIST.equals(jsonRpcMethod))
            {
                handleToolsList(exchange, rawBody, requestId);
                return;
            }
            handleRouted(exchange, jsonRpcMethod, rawBody, requestJson, requestId, allowStructuredContent);
        }
        finally
        {
            backendRequests.release();
        }
    }

    /**
     * Refuses a request the proxy has no capacity for. A {@code tools/call} is refused in a tool result - HTTP
     * {@code 200}, {@code isError} - because that is what an agent reads: most MCP clients surface an HTTP
     * {@code 503} as an opaque transport error and do not retry it. The call was not forwarded, so nothing ran and
     * repeating it is safe even for a tool that writes; the result says so. Every other method keeps the
     * retryable {@code 503} with {@code Retry-After}.
     *
     * @param errorCode the JSON-RPC error code of the {@code 503}
     * @param reason why the request is refused, with what to do about it
     */
    private void refuseForLoad(HttpExchange exchange, String jsonRpcMethod, Object requestId,
        boolean allowStructuredContent, int errorCode, String reason) throws IOException
    {
        boolean isToolCall = McpWire.METHOD_TOOLS_CALL.equals(jsonRpcMethod);
        String body = failureBody(isToolCall, errorCode, isToolCall
            ? "Not started: " + CALL_NOT_SENT + " and repeating it is safe, also for a tool that writes. Reason: " //$NON-NLS-1$ //$NON-NLS-2$
                + reason
            : reason, requestId, allowStructuredContent);
        if (isToolCall)
        {
            sendMcpResponse(exchange, 200, body, null);
            return;
        }
        exchange.getResponseHeaders().add(HEADER_RETRY_AFTER, Integer.toString(RETRY_AFTER_SECONDS));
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
            sendPlain(exchange, 400, JsonRpc.error(McpWire.ERROR_INVALID_REQUEST,
                "Missing " + McpWire.HEADER_SESSION_ID + " header - call initialize first.", requestId)); //$NON-NLS-1$ //$NON-NLS-2$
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
     * Answers {@code initialize} itself: echoes the client's {@code protocolVersion} (falling
     * back to the version the proxy speaks to its backends when absent), advertises
     * {@code capabilities: {"tools":{}}}, identifies as {@value #SERVER_NAME}, and issues a
     * fresh {@code Mcp-Session-Id} - unless the proxy's {@link SessionManager} is at its session
     * cap, in which case {@link SessionManager#create()} returns {@code null} and this answers
     * a JSON-RPC error instead of a session (no {@code Mcp-Session-Id} header is issued).
     */
    private void handleInitialize(HttpExchange exchange, JsonObject requestJson, Object requestId) throws IOException
    {
        String clientProtocolVersion = Json.str(Json.obj(requestJson, McpWire.KEY_PARAMS), McpWire.KEY_PROTOCOL_VERSION);
        String protocolVersion = clientProtocolVersion != null ? clientProtocolVersion : Backend.PROTOCOL_VERSION;

        JsonObject capabilities = new JsonObject();
        capabilities.add(McpWire.KEY_TOOLS, new JsonObject());

        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty(McpWire.KEY_NAME, SERVER_NAME);
        serverInfo.addProperty(McpWire.KEY_VERSION, proxyVersion());

        JsonObject result = new JsonObject();
        result.addProperty(McpWire.KEY_PROTOCOL_VERSION, protocolVersion);
        result.add(McpWire.KEY_CAPABILITIES, capabilities);
        result.add(KEY_SERVER_INFO, serverInfo);

        // The session remembers ITS client's structuredContent capability: the proxy terminates the
        // handshake, so no backend ever sees it, and several clients can share one proxy.
        String sessionId = sessions.create(readStructuredContentCapability(requestJson));
        if (sessionId == null)
        {
            sendMcpResponse(exchange, 200, JsonRpc.error(McpWire.ERROR_INTERNAL,
                "Session limit reached (" + SessionManager.MAX_SESSIONS //$NON-NLS-1$
                    + "); close idle sessions and retry.", //$NON-NLS-1$
                requestId), null);
            return;
        }
        sendMcpResponse(exchange, 200, JsonRpc.result(result, requestId), sessionId);
    }

    /** Answers {@code ping} itself with an empty result object, per the MCP basic utilities. */
    private void handlePing(HttpExchange exchange, Object requestId) throws IOException
    {
        sendMcpResponse(exchange, 200, JsonRpc.result(new JsonObject(), requestId), null);
    }

    /**
     * Serves {@code tools/list} from an eligible donor, preferring the machine project-list
     * contract and ascending ports. Authentication/transport failures try the next candidate,
     * then the cached descriptors. With no cache, authentication failures stay explicit; a
     * proxy with no live backends exposes only its router tools.
     */
    private void handleToolsList(HttpExchange exchange, String rawBody, Object requestId) throws IOException
    {
        String authenticationFailure = null;
        Integer unreachablePort = null;
        boolean rescan = false;
        for (Backend backend : registry.toolsListDonors())
        {
            // Only the fetch is tried on the next donor when it fails. The answer is written outside this try: a
            // client that left is not a backend that failed, and must cost neither another fetch nor a rescan.
            String raw;
            try
            {
                // Read whole and bounded: the router tools are injected into the descriptor set in memory.
                raw = backend.send(rawBody, McpWire.METHOD_TOOLS_LIST);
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
                unreachablePort = backend.getPort();
                rescan |= Backend.callsForRescan(e);
                continue;
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                sendPlain(exchange, 500,
                    JsonRpc.error(McpWire.ERROR_INTERNAL, "Interrupted while forwarding tools/list to a backend", requestId)); //$NON-NLS-1$
                return;
            }
            String injected = RouterTools.injectIntoToolsList(raw);
            registry.cacheToolsListResponse(injected);
            sendMcpResponse(exchange, 200, rewriteId(injected, requestId), null);
            return;
        }
        if (rescan)
        {
            registry.refresh();
        }
        String cached = registry.cachedToolsListResponse();
        if (cached != null)
        {
            sendMcpResponse(exchange, 200, rewriteId(cached, requestId), null);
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
            : unreachablePort != null ? JsonRpc.error(McpWire.ERROR_BACKEND_UNREACHABLE,
                deadBackendMessage(unreachablePort, "", rescan), requestId) : minimalToolsListResponse(requestId); //$NON-NLS-1$
        sendMcpResponse(exchange, 200, body, null);
    }

    /**
     * Handles {@code tools/call} and any other JSON-RPC method through {@link ProjectRouter}:
     * a {@code BACKEND} decision is forwarded and streamed back byte-for-byte, {@code
     * FAN_OUT_LIST_PROJECTS} is merged across every live backend, {@code PROXY_SELF} answers
     * the router tools, and {@code ERROR} is reported in the tool-call error shape for a
     * {@code tools/call} (so MCP clients see {@code isError:true}) or as a plain JSON-RPC
     * error for any other method.
     */
    private void handleRouted(HttpExchange exchange, String jsonRpcMethod, String rawBody, JsonObject requestJson,
        Object requestId, boolean allowStructuredContent) throws IOException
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
            local = forwarded.open(proxySession, id);
            ForwardedCalls.Call call = local;
            if (call == null || !call.onCancel(() -> endFromCancellation(exchange, call)))
            {
                if (call != null)
                {
                    forwarded.close(proxySession, id, call);
                }
                finishCancelled(exchange, call);
                return;
            }
        }
        try
        {
            ProjectRouter.RouteResult route = router.route(jsonRpcMethod, requestJson);
            if (local != null && route.kind == ProjectRouter.RouteResult.Kind.BACKEND && !local.handOff(route.backend))
            {
                // Cancelled while its route was resolved.
                finishCancelled(exchange, local);
                return;
            }
            answerRouted(exchange, route, isToolCall, rawBody, requestJson, requestId, allowStructuredContent, local);
        }
        catch (RuntimeException e)
        {
            // Unexpected, and still one answer: a cancellation may have ended this exchange already.
            LOG.log(Level.SEVERE, "Unexpected error handling a routed MCP request", e); //$NON-NLS-1$
            ForwardedCalls.Call call = local;
            answerOnce(call, true, () -> sendPlain(exchange, 500, internalError(e, requestId)));
        }
        finally
        {
            if (local != null)
            {
                forwarded.close(proxySession, id, local);
            }
        }
    }

    private void answerRouted(HttpExchange exchange, ProjectRouter.RouteResult route, boolean isToolCall,
        String rawBody, JsonObject requestJson, Object requestId, boolean allowStructuredContent,
        ForwardedCalls.Call local) throws IOException
    {
        switch (route.kind)
        {
            case BACKEND:
                if (isToolCall)
                {
                    forwardToolCall(exchange, route.backend, rawBody, requestJson, requestId, allowStructuredContent, local);
                }
                else
                {
                    forwardToBackend(exchange, route.backend, rawBody, null, false, requestId, allowStructuredContent,
                        null, sessionId(exchange));
                }
                break;
            case FAN_OUT_LIST_PROJECTS:
                // The fan-out always ASKS the backends for the machine listing (the merge needs it), but answers in
                // the format the client asked for: the human table by default, the machine payload only on request.
                handleFanOut(exchange, requestId, ProjectListing.asksForJson(WorkspaceRouting.arguments(requestJson)),
                    allowStructuredContent, route.backend,
                    WorkspaceRouting.workspacePath(WorkspaceRouting.arguments(requestJson)), local);
                break;
            case PROXY_SELF:
                handleProxySelf(exchange, requestJson, requestId, allowStructuredContent, local);
                break;
            case ERROR:
            default:
                answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE, route.errorMessage, requestId,
                    allowStructuredContent), local);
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
    private static String failureBody(boolean isToolCall, int jsonRpcCode, String message, Object requestId,
        boolean allowStructuredContent)
    {
        return isToolCall ? JsonRpc.toolError(message, requestId, allowStructuredContent)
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
     * {@link ForwardedCalls.Call#onCancel}): whoever claims the call first writes, and the other writes nothing.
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
     * framing that client actually asked for - and streams its response back byte-for-byte
     * (status, {@code Content-Type}, chunked body copy). The ONE exception is a {@code tools/call}
     * from a session that opted OUT of {@code structuredContent}: that response is buffered and
     * rewritten by {@link #relayWithoutStructuredContent}, because the backends share a handshake
     * made by the proxy and cannot apply that gate themselves.
     * <p>
     * The backend's side and the client's side fail apart, and so do "before" and "after" the request was handed
     * to the backend. A failure before - a handshake, the workspace check, a connection that was never made -
     * means nothing ran: the error says a retry is safe. A failure after ({@link Backend.OutcomeUnknownException},
     * or the response breaking off) means the outcome is unknown: the error names the EDT and says to check before
     * repeating a write. Either way the registry rescans only as {@link Backend#callsForRescan} says - a broken
     * connection, not a mere timeout of a busy EDT. Each is in the tool-call error shape for a
     * {@code tools/call}, a plain JSON-RPC error otherwise. Once the relay has begun there is one answer and it
     * is under way: nothing replaces it, whichever side fails ({@link #streamBackendResponse}).
     */
    private void forwardToBackend(HttpExchange exchange, Backend backend, String rawBody, String workspacePath,
        boolean isToolCall,
        Object requestId, boolean allowStructuredContent, ForwardedCalls.Call call, String client) throws IOException
    {
        HttpResponse<InputStream> response;
        try
        {
            String clientAccept = exchange.getRequestHeaders().getFirst(McpWire.HEADER_ACCEPT);
            response = backend.forward(rawBody, clientAccept, workspacePath, call,
                client == null ? null : new Backend.Client(client, () -> sessions.isValid(client)));
        }
        catch (Backend.AuthenticationException e)
        {
            answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_AUTHENTICATION, e.getMessage(), requestId,
                allowStructuredContent), call);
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
            answerOnce(call, true, () -> writeBackendFailure(exchange, outcomeUnknownMessage(backend,
                e.getMessage()), isToolCall, requestId, allowStructuredContent, call));
            return;
        }
        catch (Backend.WorkspaceMismatchException | Backend.WorkspaceUnconfirmedException e)
        {
            if (Backend.callsForRescan(e))
            {
                registry.refresh();
            }
            answerLocal(exchange, failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE, e.getMessage(), requestId,
                allowStructuredContent), call);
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
            boolean rescan = Backend.callsForRescan(e);
            if (rescan)
            {
                registry.refresh();
            }
            answerOnce(call, true, () -> writeBackendFailure(exchange, notSentMessage(backend.getPort(), e, rescan),
                isToolCall, requestId, allowStructuredContent, call));
            return;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            answerOnce(call, true, () -> sendPlain(exchange, 500, failureBody(isToolCall, McpWire.ERROR_INTERNAL,
                "Interrupted while forwarding to a backend", requestId, allowStructuredContent))); //$NON-NLS-1$
            return;
        }
        InputStream backendBody = response.body();
        try
        {
            answerOnce(call, true, () -> relayBackendResponse(exchange, backend, response, backendBody, isToolCall,
                requestId, allowStructuredContent, call));
        }
        finally
        {
            // Quietly: the answer is written, and a failure to close the backend's stream is nobody's answer.
            Backend.closeQuietly(backendBody);
        }
    }

    /**
     * Relays a backend's response as the answer of the exchange; the caller holds the exchange
     * ({@link #answerOnce}).
     */
    private void relayBackendResponse(HttpExchange exchange, Backend backend, HttpResponse<InputStream> response,
        InputStream backendBody, boolean isToolCall, Object requestId, boolean allowStructuredContent,
        ForwardedCalls.Call call) throws IOException
    {
        if (response.statusCode() == 202)
        {
            if (call != null && !call.isCancelled() && sessions.isValid(sessionId(exchange)))
            {
                // No JSON-RPC message for a call nobody ended: its client did not cancel it and did not close its
                // session. A backend that ends a call nobody cancelled with an empty 202 - a plugin older than the
                // one that answers such a call itself when its MCP server stops does so on a server stop - would
                // otherwise leave the client waiting for an answer that never comes.
                writeBackendFailure(exchange, outcomeUnknownMessage(backend, "the EDT ended the call without a result"), //$NON-NLS-1$
                    isToolCall, requestId, allowStructuredContent, call);
                return;
            }
            // No JSON-RPC message - a call its client cancelled, or whose session its client closed: the same answer
            // as the proxy's own, not a chunked body with nothing in it.
            sendEmpty202(exchange);
            return;
        }
        if (!isToolCall || allowStructuredContent)
        {
            streamBackendResponse(exchange, backend, response, backendBody);
            return;
        }
        // The backend sessions are opened by the proxy with its own capabilities, so a
        // backend cannot know this client opted out - and a byte-for-byte relay would hand it
        // the structuredContent it declared it cannot accept. Rewrite instead: the payload
        // moves into the text channel, exactly like a direct call to that backend by such a
        // client. Only tool calls, and only for an opted-out session, take this path - whatever
        // the HTTP status: a non-200 body can carry the field just as well.
        String raw;
        try
        {
            raw = readBounded(backendBody);
        }
        catch (IOException e)
        {
            // The backend's response broke off while it was buffered: nothing was written, so this is still
            // answered as the backend's failure - of a call it had taken.
            if (Backend.callsForRescan(e))
            {
                registry.refresh();
            }
            writeBackendFailure(exchange, outcomeUnknownMessage(backend,
                "its response broke off (" + Backend.describe(e) + ")"),isToolCall, requestId, allowStructuredContent, //$NON-NLS-1$ //$NON-NLS-2$
                call);
            return;
        }
        relayWithoutStructuredContent(exchange, response, raw, requestId);
    }

    /**
     * Writes the answer for a backend that failed before any of its response was relayed; the caller holds the
     * exchange ({@link #answerOnce}).
     *
     * @param message what happened and what to do, see {@link #notSentMessage} and {@link #outcomeUnknownMessage}
     */
    private void writeBackendFailure(HttpExchange exchange, String message, boolean isToolCall, Object requestId,
        boolean allowStructuredContent, ForwardedCalls.Call call) throws IOException
    {
        if (call != null && call.isCancelled())
        {
            // The client no longer waits for this call, so it gets no error for it. An older backend ends a
            // cancelled call by closing the connection; a dead one is caught by the refresh.
            sendEmpty202(exchange);
            return;
        }
        sendMcpResponse(exchange, 200,
            failureBody(isToolCall, McpWire.ERROR_BACKEND_UNREACHABLE, message, requestId, allowStructuredContent), null);
    }

    /**
     * Forwards a routed {@code tools/call}, tracked so that its client's {@code notifications/cancelled}
     * can follow it to the backend. A call its session cancelled before it arrived is not forwarded.
     */
    private void forwardToolCall(HttpExchange exchange, Backend backend, String rawBody, JsonObject requestJson,
        Object requestId, boolean allowStructuredContent, ForwardedCalls.Call call) throws IOException
    {
        // The call was registered by handleRouted and handed to this backend there; it closes it too.
        forwardToBackend(exchange, backend, WorkspaceRouting.backendRequest(rawBody, requestJson),
            WorkspaceRouting.workspacePath(WorkspaceRouting.arguments(requestJson)), true, requestId,
            allowStructuredContent, call, sessionId(exchange));
    }

    /**
     * Forwards a client's {@code notifications/cancelled} to the backend that runs the call it names,
     * under the backend session that call went out on and with the client's own request id. A failure
     * is logged: the notification has no response to carry it.
     */
    private void relayCancellation(String proxySession, JsonObject requestJson)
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
        boolean accepted = target.backend().notifyLater(() -> {
            if (!target.stillOpen())
            {
                // The call finished while this relay waited in the pool: its id may already name another request
                // of the client on that backend session, so the stale cancellation is dropped.
                return;
            }
            try
            {
                target.backend().sendNotification(relayed, target.session());
            }
            catch (IOException e)
            {
                LOG.info("Could not forward " + McpWire.METHOD_CANCELLED + " to backend :" + target.backend().getPort() //$NON-NLS-1$ //$NON-NLS-2$
                    + ": " + Backend.describe(e)); //$NON-NLS-1$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        });
        if (!accepted)
        {
            // A burst of cancellations is something clients do; the call it names runs on, and a repeated
            // cancellation may still reach it.
            target.relayRefused();
            LOG.info("Too many notifications waiting for backend :" + target.backend().getPort() //$NON-NLS-1$
                + "; this cancellation is dropped"); //$NON-NLS-1$
        }
    }

    /** The answer that carries no JSON-RPC message: to a notification, and to a call its client cancelled. */
    private static void sendEmpty202(HttpExchange exchange) throws IOException
    {
        exchange.sendResponseHeaders(202, -1);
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
     * Calls {@code list_projects} on every live backend - or on the one a {@code workspacePath} selected - and
     * merges the results via {@link FanOut#mergeListings}. A backend whose projects the answer lacks - it did not
     * answer, its list was cut, its plugin has no machine list, it refused the proxy's credentials - contributes
     * none and is named in a warning with its reason; one that did not answer its last listing is given the short
     * discovery timeout. The registry is refreshed once when a connection to one of them failed. The merge is told
     * whether the CALLING SESSION's client accepts {@code structuredContent}: the proxy answered that handshake
     * itself, so the backends never saw the capability and the gate has to be applied here.
     */
    private void handleFanOut(HttpExchange exchange, Object requestId, boolean jsonFormat,
        boolean allowStructuredContent, Backend only, String workspacePath, ForwardedCalls.Call local)
        throws IOException
    {
        List<BackendRegistry.BackendView> views = registry.backendViews();
        // A workspace-scoped listing goes to the backend its route selected, and to no other.
        List<Backend> live = only != null ? List.of(only) : views.stream().map(BackendRegistry.BackendView::backend).toList();
        List<ProjectListing> listings = new ArrayList<>(live.size());
        // Every EDT whose projects are missing from the answer is named in it, with its reason.
        List<String> warnings = new ArrayList<>();
        boolean anyBackendFailed = false;
        for (Backend backend : live)
        {
            // One that did not answer its last listing is given the scan's short wait, not a call's: the listing
            // of every other EDT must not wait on it.
            boolean silent = views.stream().anyMatch(
                view -> view.backend() == backend && view.listing() == BackendRegistry.Listing.UNANSWERED);
            try
            {
                // Always ask for the MACHINE payload: the merge reads structuredContent.projects, and
                // the human table of the merged response is re-rendered from it. A backend whose
                // plugin ignores the parameter answers without structuredContent and contributes
                // nothing - the registry reports it as an unsupported plugin version.
                ProjectListing listing =
                    backend.listProjects(silent ? registry.discoveryTimeoutSeconds : -1, workspacePath);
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
                warnings.add(missingFromTheAnswer(backend, BackendRegistry.ProjectsUnknown.of(e)));
                anyBackendFailed |= Backend.callsForRescan(e);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (anyBackendFailed)
        {
            registry.refresh();
        }
        answerLocal(exchange, FanOut.mergeListings(listings, requestId, jsonFormat, allowStructuredContent,
            warnings), local);
    }

    /** The fan-out's warning for an EDT whose projects its answer lacks. */
    private static String missingFromTheAnswer(Backend backend, BackendRegistry.ProjectsUnknown why)
    {
        return why.sentence(backend.getPort()) + "."; //$NON-NLS-1$
    }

    /** Answers {@code router_status} / {@code router_refresh} itself via {@link RouterTools}. */
    private void handleProxySelf(HttpExchange exchange, JsonObject requestJson, Object requestId,
        boolean allowStructuredContent, ForwardedCalls.Call local) throws IOException
    {
        String body = ProjectRouter.TOOL_ROUTER_REFRESH.equals(ProjectRouter.toolName(requestJson))
            ? RouterTools.routerRefresh(registry, requestId, allowStructuredContent)
            : RouterTools.routerStatus(registry, requestId, allowStructuredContent);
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
     * @param raw the response body, or {@code null} when it is over {@link #MAX_BODY_BYTES}
     * @param requestId the JSON-RPC id, used when the response cannot be downgraded
     */
    private void relayWithoutStructuredContent(HttpExchange exchange, HttpResponse<InputStream> response,
        String raw, Object requestId) throws IOException
    {
        if (raw == null)
        {
            // Too big to rewrite in memory. Relaying it as-is would leak the very field this
            // client rejected, so answer with an actionable tool error instead.
            sendMcpResponse(exchange, 200, JsonRpc.toolError(
                "The backend's response is larger than " + MAX_BODY_BYTES + " bytes, which this " //$NON-NLS-1$ //$NON-NLS-2$
                    + "client's structuredContent opt-out cannot be applied to. Narrow the " //$NON-NLS-1$
                    + "request, or connect without the opt-out.", requestId, false), null); //$NON-NLS-1$
            return;
        }
        // Rewritten IN PLACE, line by line, so a multi-event SSE body keeps every event, its order
        // and its framing (id/event lines) - collapsing it to the last event would drop progress
        // notifications the client is entitled to.
        String rewritten = rewriteEnvelopes(raw);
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
     */
    private static String withoutStructuredContent(String envelopeJson)
    {
        JsonObject envelope = Json.parseObject(envelopeJson);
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

    /**
     * Streams a backend's HTTP response back to the client byte-for-byte: same status code,
     * same {@code Content-Type} (when present), and a chunked {@link InputStream}-to-
     * {@link OutputStream} copy with no full buffering.
     * <p>
     * The copy tells its two sides apart. A write that fails is the client leaving, and is thrown on as such.
     * A read that fails is the backend breaking off an answer that is already under way: nothing can replace
     * it, so it is logged as that backend's failure and the registry rescans - the backend may be gone.
     *
     * @param backendBody the response body; the caller closes it
     */
    private void streamBackendResponse(HttpExchange exchange, Backend backend, HttpResponse<InputStream> response,
        InputStream backendBody) throws IOException
    {
        copyContentType(exchange, response);
        exchange.sendResponseHeaders(response.statusCode(), 0);
        try (OutputStream out = exchange.getResponseBody())
        {
            byte[] buffer = new byte[RELAY_BUFFER_BYTES];
            while (true)
            {
                int read;
                try
                {
                    read = backendBody.read(buffer);
                }
                catch (IOException e)
                {
                    LOG.log(Level.WARNING, "Backend :" + backend.getPort() //$NON-NLS-1$
                        + " broke off its response while it was being relayed; the client's answer is cut short", e); //$NON-NLS-1$
                    if (Backend.callsForRescan(e))
                    {
                        registry.refresh();
                    }
                    return;
                }
                if (read < 0)
                {
                    return;
                }
                out.write(buffer, 0, read);
            }
        }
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
        boolean acceptsSse = acceptHeader != null && acceptHeader.contains(VALUE_TEXT_EVENT_STREAM);
        exchange.getResponseHeaders().add(HEADER_CONNECTION, VALUE_KEEP_ALIVE);
        if (acceptsSse)
        {
            exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, VALUE_TEXT_EVENT_STREAM);
            exchange.getResponseHeaders().add(HEADER_CACHE_CONTROL, VALUE_NO_CACHE);
            long eventId = eventIdCounter.incrementAndGet();
            String frame = "event: message\n" + "id: " + eventId + "\n" + "data: " + body + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            writeBytes(exchange, status, frame.getBytes(StandardCharsets.UTF_8));
        }
        else
        {
            exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
            writeBytes(exchange, status, body.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Sends a transport-level (non-MCP-framed) plain JSON response, no SSE consideration. */
    private static void sendPlain(HttpExchange exchange, int status, String body) throws IOException
    {
        exchange.getResponseHeaders().add(McpWire.HEADER_CONTENT_TYPE, McpWire.APPLICATION_JSON);
        writeBytes(exchange, status, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(HttpExchange exchange, int status, byte[] bytes) throws IOException
    {
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes);
        }
    }

    /**
     * Reads the request body up to {@link #MAX_BODY_BYTES}, never buffering more than that plus
     * one byte. A declared {@code Content-Length} over the cap is rejected without buffering any
     * of it; absent or understated {@code Content-Length} (e.g. chunked transfer) is caught by
     * the bounded read itself. Either way the rest of a rejected body is read off and dropped
     * ({@link #discardRefusedBody}) before this returns.
     *
     * @return the decoded UTF-8 body, or {@code null} when it exceeds {@link #MAX_BODY_BYTES}
     *         (the caller must answer {@code 413} and MUST NOT read the exchange further)
     */
    private String readBody(HttpExchange exchange) throws IOException
    {
        // Not closed here: closing the container's stream reads on for more of the body, and a refusal has to
        // be written first. HttpExchange.close() closes it.
        InputStream in = exchange.getRequestBody();
        String contentLengthHeader = exchange.getRequestHeaders().getFirst(HEADER_CONTENT_LENGTH);
        if (contentLengthHeader != null)
        {
            try
            {
                if (Long.parseLong(contentLengthHeader.trim()) > MAX_BODY_BYTES)
                {
                    discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
                    return null;
                }
            }
            catch (NumberFormatException ignored)
            {
                // Malformed header - fall through to the bounded read, which enforces the cap anyway.
            }
        }
        String body = readBounded(in);
        if (body == null)
        {
            discardRefusedBody(exchange, in, drainMaxBytes, drainMaxMillis);
        }
        return body;
    }

    // <mirrored region: refused-body drain>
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
     * <p>
     * This region is kept identical in the plugin's {@code HttpTransport} and the proxy's
     * {@code McpProxyHandler}, two builds that share no code; the proxy's {@code MirroredSourcesTest} compares
     * them.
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
     * The actionable message for a backend that failed before it was handed anything that could change its state:
     * repeating the request is safe.
     *
     * @param what what that means for the request, appended to "stopped responding"; may be empty
     */
    private static String deadBackendMessage(int port, String what, boolean rescanned)
    {
        return "Backend at :" + port + " stopped responding" + what //$NON-NLS-1$ //$NON-NLS-2$
            + (rescanned ? "; refreshed registry" : "") + "; retry."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * {@link #deadBackendMessage} for a call: the backend failed BEFORE the call was handed to it - its handshake,
     * the workspace check or the connection itself - so nothing ran. A backend whose answer there was too large to
     * buffer did not stop responding, and repeating the call meets the same answer: that is said instead.
     */
    private static String notSentMessage(int port, IOException cause, boolean rescanned)
    {
        if (cause instanceof Backend.ResponseTooLargeException)
        {
            return cause.getMessage() + "; " + CALL_NOT_SENT + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return deadBackendMessage(port, " (" + Backend.describe(cause) + "); " + CALL_NOT_SENT, rescanned); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The message for a call that WAS handed to its EDT and got no complete answer. It must not invite a repeat:
     * the call may have run, and repeating a write on that guess would do it twice.
     *
     * @param what what became of the answer
     */
    private String outcomeUnknownMessage(Backend backend, String what)
    {
        int port = backend.getPort();
        // Through the proxy get_mcp_history goes to the EDT its workspacePath selects - without one, to the first
        // EDT, which is not necessarily this one.
        String workspace = registry.backendViews().stream().filter(view -> view.backend() == backend)
            .map(BackendRegistry.BackendView::workspacePath).filter(path -> path != null).findFirst().orElse(null);
        String history = workspace != null
            ? "call get_mcp_history with workspacePath '" + workspace + "' to see whether that EDT recorded it." //$NON-NLS-1$ //$NON-NLS-2$
            : "the proxy does not know the workspacePath of the EDT at :" + port + " now; router_status shows it" //$NON-NLS-1$ //$NON-NLS-2$
                + " once that EDT reports it - pass it to get_mcp_history to see whether that EDT recorded the call."; //$NON-NLS-1$
        return "The call was sent to the EDT at :" + port + " and its outcome is unknown: " + what //$NON-NLS-1$ //$NON-NLS-2$
            + ". It may have run, or may still be running there. Check the project state before repeating a call" //$NON-NLS-1$
            + " that writes; " + history; //$NON-NLS-1$
    }

    /** The JSON-RPC error for a request on a proxy session that is not, or no longer, open. */
    private static String unknownSessionError(String sessionId, Object requestId)
    {
        return JsonRpc.error(McpWire.ERROR_INVALID_REQUEST,
            "Unknown or expired session '" + sessionId + "' - call initialize again.", requestId); //$NON-NLS-1$ //$NON-NLS-2$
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

    private static String buildSimpleError(String message)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpWire.KEY_ERROR, message);
        return Json.compact(envelope);
    }
}
