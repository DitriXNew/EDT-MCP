/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.ditrix.edt.mcp.server.utils.ServerTiming;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.execution.SseStreamRegistry;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.dispatch.McpRequestRouter;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.protocol.McpSessionRegistry;
import com.ditrix.edt.mcp.server.protocol.ServerResponses;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.utils.CurrentSession;
import com.ditrix.edt.mcp.server.utils.EdtVersion;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

/**
 * MCP request handler. Implements the Streamable HTTP transport per the
 * MCP 2025-11-25 specification: admission control, CORS/Origin admission,
 * POST/OPTIONS/DELETE dispatch, SSE GET streams (offloaded to a dedicated pool),
 * and SSE-vs-plain-JSON response framing.
 *
 * <p>Extracted from {@code ServerRuntime}: the socket lifecycle and execution state
 * stay on {@link ServerRuntime}; this class is the per-request transport logic. It
 * reads the live executors and request/tool-call state through the {@code server}
 * reference, delegates {@code tools/call} to {@link InterruptibleToolExecutor},
 * and everything else to {@link McpProtocolHandler}.
 *
 * <p><b>Sessions.</b> {@code initialize} mints one in {@link McpSessionRegistry} and returns its
 * id in {@code Mcp-Session-Id}; every other POST that is a valid JSON-RPC request must present that
 * id back (400 without one, 404 for one this listener never issued or has closed), and
 * {@code DELETE /mcp} closes it. A message that is not a valid request is refused first ({@code -32700}
 * or {@code -32600}), before its session is looked at. The
 * session also carries the capabilities ITS client declared, so two clients cannot format each
 * other's responses, and the {@link McpSession} every request of it runs under.
 *
 * <p>The SSE GET stream is deliberately outside that rule: it carries no JSON-RPC method, runs no
 * tool and only receives server notifications, and clients such as LM Studio open it BEFORE they
 * initialize - there is no session to present yet. It is admitted by the same Origin check and
 * shared-token auth as everything else.
 */
public class McpHttpHandler implements HttpHandler
{
    private static final String TOOLS_LIST_CHANGED = "toolsListChanged"; //$NON-NLS-1$

    /** What a request from an origin this endpoint does not serve is refused with: 403. */
    static final String REFUSAL_INVALID_ORIGIN = "Invalid Origin"; //$NON-NLS-1$

    /** What a stream is refused with while every stream thread is taken: 503. */
    static final String REFUSAL_STREAMS_TAKEN = "Server overloaded"; //$NON-NLS-1$

    /**
     * The path a POST body takes through this transport, decided by the PARSED method.
     * <p>
     * It used to be decided by a substring probe of the raw body, which reported "initialize" for
     * any {@code tools/call} whose payload merely CONTAINED the quoted word - an argument whose
     * value is that word, such as a search for {@code initialize} - and that answer carried a
     * stray {@code Mcp-Session-Id} header on both the JSON and the SSE path. The real method is
     * parsed either way, so nothing is paid for reading it instead of guessing.
     */
    enum Route
    {
        INITIALIZE,
        TOOL_CALL,
        OTHER;

        /**
         * @param request the parsed request, or {@code null} on a JSON syntax error
         * @return the route this request takes; {@link #OTHER} for anything unparsed or unknown
         */
        static Route of(JsonRpcRequest request)
        {
            String method = request != null ? request.getMethod() : null;
            if (request != null && request.isSessionHandshake())
            {
                return INITIALIZE;
            }
            if (McpConstants.METHOD_TOOLS_CALL.equals(method))
            {
                return TOOL_CALL;
            }
            return OTHER;
        }
    }

    /** How often an SSE stream says that it is alive. */
    private static final long HEARTBEAT_MS = 5_000L;

    /** Package-visible so a test can advance the time instead of waiting for it. */
    StreamClock streamClock = new StreamClock()
    {
        @Override
        public long millis()
        {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        }

        @Override
        public void pause(long millis) throws InterruptedException
        {
            Thread.sleep(millis);
        }
    };

    /** Event ID counter for SSE - AtomicLong for thread safety across concurrent SSE streams */
    private final AtomicLong eventIdCounter = new AtomicLong(0);

    private final ServerRuntime server;
    private final McpProtocolHandler protocolHandler;
    private final InterruptibleToolExecutor interruptibleExecutor;

    /**
     * Whether the listener THIS handler serves accepts connections from other hosts. It is a
     * final snapshot rather than a lookup on the server, and that is the point: a handler exists
     * for exactly as long as the context it was created for, so no start or stop can leave it
     * describing a different socket than the one the request arrived on.
     */
    private final boolean boundRemotely;
    private final Boolean plainTextMode;
    private final long deferredResponseDeadlineMs;

    /** The tool calls handed off on this listener; the server closes them when it stops the listener. */
    private final TrackedCalls toolCalls;

    /**
     * The sessions this listener has issued. Owned by the handler, so they live exactly as long
     * as the socket does: a server stop/start invalidates every session, and the clients holding
     * one are told to initialize again rather than being served against a listener that no longer
     * knows them.
     */
    private final McpSessionRegistry sessions;

    /** A handler outside a listener of its own, in the default result mode; a test seam. */
    public McpHttpHandler(ServerRuntime server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely)
    {
        this(server, protocolHandler, interruptibleExecutor, boundRemotely, null);
    }

    /** A handler outside a listener of its own, whose calls the server's live listener tracks; a test seam. */
    public McpHttpHandler(ServerRuntime server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely, Boolean plainTextMode)
    {
        this(server, protocolHandler, interruptibleExecutor, boundRemotely, plainTextMode,
            ServerTiming.DEFERRED_RESPONSE_DEADLINE_MS, server.getDeferredHttpCalls());
    }

    /**
     * @param deferredResponseDeadlineMs how long a {@code tools/call} may own its exchange before a
     *            deadline response ends the wait
     * @param toolCalls the calls of the listener this handler serves
     */
    public McpHttpHandler(ServerRuntime server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely, Boolean plainTextMode,
        long deferredResponseDeadlineMs, TrackedCalls toolCalls)
    {
        this.toolCalls = toolCalls;
        sessions = new McpSessionRegistry(toolCalls::hasCallOf, () -> Log.warning(McpSessionRegistry.MAX_SESSIONS
            + " MCP sessions are open: clients leave without DELETE /mcp. From now on a new session closes the least recently used one.")); //$NON-NLS-1$
        this.server = server;
        this.protocolHandler = protocolHandler;
        this.interruptibleExecutor = interruptibleExecutor;
        this.boundRemotely = boundRemotely;
        this.plainTextMode = plainTextMode;
        this.deferredResponseDeadlineMs = deferredResponseDeadlineMs;
    }

    private final PostDispatcher posts = new PostDispatcher();

    /**
     * The sessions this handler has issued. Package-visible for tests.
     *
     * @return the session registry
     */
    McpSessionRegistry getSessions()
    {
        return sessions;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException
    {
        // SSE GET streams are offloaded to a dedicated pool so they never
        // occupy threads in the main request pool or block the dispatcher.
        String method = exchange.getRequestMethod();

        // Optional shared-token auth — applies to every method except the CORS preflight,
        // including SSE GET (see HttpAuthorization.requiresAuthorization for why OPTIONS is exempt).
        // No-op when PREF_AUTH_TOKEN is empty on the default loopback bind; on a listener bound
        // to every interface an empty token refuses instead, because that listener was only
        // allowed to open because a token was set.
        if (HttpAuthorization.requiresAuthorization(method) && !HttpAuthorization.isAuthorized(exchange, boundRemotely))
        {
            unauthorized(exchange);
            return;
        }

        if ("GET".equals(method) && !HttpRevision.modernHeader(exchange.getRequestHeaders())) //$NON-NLS-1$
        {
            handleSseInDedicatedPool(exchange, null, false);
            return;
        }

        // Set once a tools/call has taken over the exchange: from then on the call closes it.
        boolean handedOff = false;
        try
        {
            handedOff = handleRequest(exchange, method);
        }
        catch (IOException e)
        {
            // Client disconnected unexpectedly - log and clean up
            Log.info("Client connection lost: " + e.getMessage()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Log.error("Unexpected error handling MCP request", e); //$NON-NLS-1$
            try
            {
                HttpTransport.sendResponse(exchange, 500, JsonRpcResponse.errorEnvelope(
                    null, McpConstants.ERROR_INTERNAL, "Internal server error")); //$NON-NLS-1$
            }
            catch (IOException ioe)
            {
                // Client already disconnected, nothing to do
                Log.info("Failed to send error response, client disconnected"); //$NON-NLS-1$
            }
        }
        finally
        {
            if (!handedOff)
            {
                try
                {
                    exchange.close();
                }
                catch (Exception ignored)
                {
                    // Already closed
                }
            }
        }
    }

    /** @return the responder of this exchange, which frames a response the way its client asked for */
    private ToolCallResponder responder(HttpExchange exchange, JsonRpcRequest request)
    {
        return request != null && request.stateless() ? new StatelessResponse(exchange, request)
            : new ToolCallResponder.Http(exchange, acceptsSse(exchange), eventIdCounter);
    }

    private static void unauthorized(HttpExchange exchange)
    {
        try
        {
            HttpTransport.sendResponse(exchange, 401, JsonRpcResponse.errorEnvelope(
                null, McpConstants.ERROR_INVALID_REQUEST, "Unauthorized")); //$NON-NLS-1$
        }
        catch (IOException ignored)
        {
            // client already gone
        }
        finally
        {
            exchange.close();
        }
    }

    private boolean handleRequest(HttpExchange exchange, String method) throws IOException
    {
        // No load is shed here, before the method is known: a tool call is refused after
        // classification when no execution permit is free (startToolCall), and it holds no dispatch
        // thread while it runs. The pool's bounded queue (ServerRuntime.start) stays the memory guard.

        // Validate Origin and add CORS headers
        if (!HttpTransport.addCorsHeaders(exchange))
        {
            String origin = exchange.getRequestHeaders().getFirst("Origin"); //$NON-NLS-1$
            Log.info("Invalid Origin header rejected: " + origin); //$NON-NLS-1$
            refuseOrigin(exchange);
            return false;
        }

        // Handle CORS preflight request
        if ("OPTIONS".equals(method)) //$NON-NLS-1$
        {
            exchange.sendResponseHeaders(204, -1);
            return false;
        }

        if ("POST".equals(method)) //$NON-NLS-1$
        {
            return posts.handleMcpRequest(exchange);
        }
        else if ("DELETE".equals(method) && !HttpRevision.modernHeader(exchange.getRequestHeaders())) //$NON-NLS-1$
        {
            // Session termination, and it now terminates something: the named session is
            // closed and its next request answers 404. Idempotent - an absent or already
            // closed id is still a 200, so a client that retries its DELETE is not punished.
            // A tool call already running on it is NOT ended: it finishes and answers. One still
            // waiting for an execution permit is: it never starts, and ends with an empty 202.
            // Its cancellation marks are kept until they expire: a POST that passed the session
            // lookup before this DELETE still registers, and must still find its cancellation.
            String closing = exchange.getRequestHeaders().getFirst(McpConstants.HEADER_SESSION_ID);
            // Only for a session this endpoint closed: the other endpoint keeps its own sessions, and a
            // DELETE that names one of those here closes nothing and ends nothing.
            if (sessions.close(closing))
            {
                server.endQueuedCallsOf(closing);
            }
            HttpTransport.sendResponse(exchange, 200, ""); //$NON-NLS-1$
        }
        else
        {
            HttpTransport.sendResponse(exchange, 405, ServerResponses.buildSimpleError(McpConstants.REFUSAL_METHOD_NOT_ALLOWED));
        }
        return false;
    }

    /**
     * Offloads SSE GET handling to the dedicated SSE thread pool.
     * The exchange lifecycle (including close) is managed entirely by the SSE thread,
     * so the main pool thread is released immediately.
     */
    private void handleSseInDedicatedPool(HttpExchange exchange, JsonRpcRequest subscription, boolean tools)
    {
        ExecutorService sse = server.getSseExecutor();
        if (sse == null || sse.isShutdown())
        {
            refuseStream(exchange, McpConstants.SERVER_STOPPING);
            return;
        }

        try
        {
            sse.submit(() -> {
                try
                {
                    // Validate Origin and add CORS headers
                    if (subscription == null && !HttpTransport.addCorsHeaders(exchange))
                    {
                        refuseOrigin(exchange);
                        return;
                    }
                    handleSseStream(exchange, subscription, tools);
                }
                catch (IOException e)
                {
                    Log.info("SSE client connection lost: " + e.getMessage()); //$NON-NLS-1$
                }
                catch (Exception e)
                {
                    Log.error("Unexpected error in SSE stream", e); //$NON-NLS-1$
                }
                finally
                {
                    try
                    {
                        exchange.close();
                    }
                    catch (Exception ignored)
                    {
                        // Already closed
                    }
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            // Every stream thread is taken - or the pool was shut down since the check above.
            refuseStream(exchange, sse.isShutdown() ? McpConstants.SERVER_STOPPING : REFUSAL_STREAMS_TAKEN);
        }
    }

    /** Answers a request from an origin this endpoint does not serve: 403, the one refusal of both its paths. */
    private static void refuseOrigin(HttpExchange exchange) throws IOException
    {
        HttpTransport.sendResponse(exchange, 403,
            JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_INVALID_REQUEST, REFUSAL_INVALID_ORIGIN));
    }

    /** Answers a stream that cannot be opened with a 503 carrying {@code reason}, and closes its exchange. */
    private static void refuseStream(HttpExchange exchange, String reason)
    {
        try
        {
            HttpTransport.sendResponse(exchange, 503, ServerResponses.buildSimpleError(reason));
        }
        catch (IOException e)
        {
            // the client is gone
        }
        finally
        {
            exchange.close();
        }
    }

    /** POST session lookup, immediate replies and deferred tool-call handoff. */
    private final class PostDispatcher
    {
        private boolean handleMcpRequest(HttpExchange exchange) throws IOException
        {
            // The request counter is incremented by McpProtocolHandler, not here: calls also
            // arrive through the in-process bridge, and counting at the transport left the
            // status bar frozen while those ran.

            Log.info("MCP request received from " + exchange.getRemoteAddress()); //$NON-NLS-1$

            // Read the request body, bounded: an unbounded read grows inside the EDT JVM while
            // holding a worker, and the proxy in front of this server already caps it the same way.
            String requestBody;
            try
            {
                requestBody = HttpTransport.readBody(exchange);
            }
            catch (IOException e)
            {
                Log.info("Connection lost while reading request body: " + e.getMessage()); //$NON-NLS-1$
                return false;
            }
            if (requestBody == null)
            {
                Log.info("Request body over the " + HttpTransport.MAX_BODY_BYTES //$NON-NLS-1$
                    + "-byte limit rejected with 413"); //$NON-NLS-1$
                HttpTransport.sendResponse(exchange, 413, JsonRpcResponse.errorEnvelope(
                    null, McpConstants.ERROR_INVALID_REQUEST,
                    String.format(Locale.ROOT, McpConstants.REFUSAL_BODY_TOO_LARGE, HttpTransport.MAX_BODY_BYTES)));
                return false;
            }

            return dispatch(exchange, requestBody);
        }

        private boolean dispatch(HttpExchange exchange, String requestBody) throws IOException
        {
            Log.debug("MCP request characters: " + requestBody.length()); //$NON-NLS-1$

            // Parse ONCE, here, and route on the parsed method. The parsed request is handed down so
            // neither path below parses the same body again; a syntax error leaves it null and the
            // protocol handler answers "invalid request" exactly as before. The clock is read before
            // the parse and handed down with it, so moving the parse up here did not shorten the
            // duration the history reports for this exchange.
            long startNanos = System.nanoTime();
            JsonRpcRequest request = protocolHandler.parse(requestBody);
            if (request != null && request.isValid() && !HttpRevision.admit(exchange, request))
            {
                return false;
            }

            Route route = Route.of(request);
            ClientCapabilities sessionCapabilities = null;
            String presentedSessionId = null;
            McpSession client = McpSession.SHARED;
            if (request != null && request.stateless())
            {
                sessionCapabilities = McpRequestRouter.parseClientCapabilities(request).withPlainTextMode(plainTextMode);
            }
            else if (route != Route.INITIALIZE && request != null && request.isValid())
            {
                presentedSessionId =
                    exchange.getRequestHeaders().getFirst(McpConstants.HEADER_SESSION_ID);
                // Looked up ONCE: the same lookup answers "is it open?" and "what did it declare?",
                // so a concurrent DELETE cannot pass the check and then be read as an unknown
                // (permissive) session below.
                sessionCapabilities = sessions.enter(presentedSessionId);
                if (!requireValidSession(exchange, presentedSessionId, sessionCapabilities, request))
                {
                    return false;
                }
                sessionCapabilities = sessionCapabilities.withPlainTextMode(plainTextMode);
                client = sessions.clientOf(presentedSessionId);
                if (client == null)
                {
                    // A DELETE closed it since: what this request changes goes with the session.
                    client = new McpSession();
                }
            }

            try (var bound = CurrentSession.bind(client))
            {
                return route(exchange, requestBody, request, startNanos, route, sessionCapabilities, presentedSessionId);
            }
            finally
            {
                if (presentedSessionId != null)
                {
                    sessions.leave(presentedSessionId);
                }
            }
        }

        private boolean route(HttpExchange exchange, String requestBody, JsonRpcRequest request, long startNanos,
            Route route, ClientCapabilities sessionCapabilities, String presentedSessionId) throws IOException
        {
            // Only a valid JSON-RPC 2.0 request with an id takes the tool path; any other is refused by the dispatch
            // below, as on every transport.
            boolean isToolCall = route == Route.TOOL_CALL && request.isValid() && request.answerBeforeDispatch() == null;

            // Only a JSON-RPC 2.0 notification cancels, here as on IPC and stdio. A message of another version, or
            // one that carries an id and so is a request, falls through to the dispatch below, which answers it as
            // what it is.
            if (request != null && !request.stateless() && request.isNotification()
                && McpConstants.METHOD_CANCELLED.equals(request.getMethod()))
            {
                // Only a call of the presenting session can be cancelled: its request ids are its own.
                server.cancelToolCall(presentedSessionId, request.getCancelledRequestId());
                ToolCallResponder.Http.sendEmpty202(exchange);
                return false;
            }

            if (request != null && request.stateless() && "subscriptions/listen".equals(request.getMethod())
                && request.answerBeforeDispatch() == null)
            {
                if (!acceptsSse(exchange) || !(request.getParams().get("notifications") instanceof java.util.Map<?, ?> filter)
                    || filter.containsKey(TOOLS_LIST_CHANGED) && !(filter.get(TOOLS_LIST_CHANGED) instanceof Boolean))
                {
                    HttpRevision.send(exchange, 400, JsonRpcResponse.errorEnvelope(request.idToken(),
                        McpConstants.ERROR_INVALID_PARAMS, "Accept text/event-stream and provide a notifications filter."));
                    return false;
                }
                handleSseInDedicatedPool(exchange, request, Boolean.TRUE.equals(filter.get(TOOLS_LIST_CHANGED)));
                return true;
            }
            if (isToolCall)
            {
                return startToolCall(exchange, requestBody, request, startNanos, sessionCapabilities,
                    presentedSessionId);
            }

            return respond(exchange, requestBody, request, startNanos, sessionCapabilities, route == Route.INITIALIZE);
        }

        private boolean respond(HttpExchange exchange, String requestBody, JsonRpcRequest request, long startNanos,
            ClientCapabilities sessionCapabilities, boolean isInitialize) throws IOException
        {
            String response;
            String issuedSessionId = null;
            try
            {
                response = protocolHandler.processRequest(requestBody, request, startNanos, sessionCapabilities);

                // null response means notification (no response needed)
                if (response == null)
                {
                    Log.info("MCP notification processed, returning 202"); //$NON-NLS-1$
                    ToolCallResponder.Http.sendEmpty202(exchange);
                    return false;
                }

                Log.debug("MCP response characters: " + response.length()); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                Log.error("MCP request processing error", e); //$NON-NLS-1$
                response = JsonRpcResponse.errorEnvelope(
                    null, McpConstants.ERROR_INTERNAL, e.getMessage());
            }

            if (isInitialize && !ServerResponses.isErrorResponse(response))
            {
                // Mint the session this handshake is for, remembering the capabilities THIS client
                // declared, and hand its id back.
                //
                // Only for a handshake that SUCCEEDED. A session issued alongside an error would be
                // wrong in both directions: it tells a client whose initialize failed that it may
                // proceed, and it spends a slot toward MAX_SESSIONS - so a stream of malformed
                // initialize requests could exhaust the registry without ever completing a handshake.
                issuedSessionId = sessions.create(McpRequestRouter.parseClientCapabilities(request),
                    isProxy(request) ? McpSession.SHARED : new McpSession());
                if (issuedSessionId == null)
                {
                    response = JsonRpcResponse.errorEnvelope(request.getId(), McpConstants.ERROR_INTERNAL,
                        String.format(Locale.ROOT, McpConstants.REFUSAL_SESSION_LIMIT, McpSessionRegistry.MAX_SESSIONS));
                }
            }

            if (issuedSessionId != null)
            {
                exchange.getResponseHeaders().add(McpConstants.HEADER_SESSION_ID, issuedSessionId);
            }
            responder(exchange, request).send(response);
            return false;
        }

        /**
         * Whether the Multi-EDT proxy opens this session. It reads {@code tools/list} for all its clients under one
         * session and sends each client's calls under another, so a state per session would never reach its clients.
         */
        private static boolean isProxy(JsonRpcRequest initialize)
        {
            return initialize.getParams() != null
                && initialize.getParams().get("clientInfo") instanceof Map<?, ?> info //$NON-NLS-1$
                && McpConstants.PROXY_CLIENT_NAME.equals(info.get(McpKeys.NAME));
        }

        /**
         * Admits a {@code tools/call} and hands its exchange to the call, so this dispatch thread is free
         * for the next request - a cancellation, a {@code ping}, another session - while the tool runs.
         * <ol>
         * <li>A headless host that is draining admits nothing: the shutdown result, or the refusal of a repeated id when
         * the request repeats the id of a call still under way.</li>
         * <li>Otherwise the call is handed over: it takes an execution permit, or waits for one in their queue
         * and is answered "not started" when it cannot get one (see {@link ToolLane}). From then on the
         * call owns the exchange and closes it.</li>
         * </ol>
         *
         * @return true if the call took over the exchange; false if this thread answered it
         */
        private boolean startToolCall(HttpExchange exchange, String requestBody, JsonRpcRequest request,
            long startNanos, ClientCapabilities sessionCapabilities, String sessionId)
            throws IOException
        {
            // The call takes one of the execution permits there, or waits for one in their queue; one that gets its
            // permit from the queue after its session was closed does not start.
            if (!interruptibleExecutor.handOff(new InterruptibleToolExecutor.Start(
                responder(exchange, request),
                requestBody, request, startNanos,
                sessionCapabilities, sessionId, null, null, toolCalls, deferredResponseDeadlineMs,
                server.laneFor(request.getToolName()), server.getToolQueueWaitMs(),
                () -> request.stateless() || sessions.isValid(sessionId)),
                HeadlessLifetime.current()))
            {
                return false;
            }
            // The call owns the exchange from here on: nothing on this thread may write to it or close it, and
            // nothing below may throw, or the caller would do both.
            try
            {
                if (!request.stateless() && !sessions.isValid(sessionId))
                {
                    // A DELETE closed the session after this request's lookup, and swept the queue before the call
                    // was in it. The session is closed before the sweep, so one of the two sweeps finds the call - or
                    // a permit freed in between found the session closed and did not start it.
                    server.endQueuedCallsOf(sessionId);
                }
            }
            catch (RuntimeException e)
            {
                Log.error("Cannot end the waiting calls of a closed session", e); //$NON-NLS-1$
            }
            return true;
        }

        /**
         * Admits a non-{@code initialize} request only when it carries a session this listener
         * issued and has not closed: a missing header answers {@code 400}, an unknown or terminated
         * one {@code 404} - the same two answers the proxy's {@code requireValidSession} gives, so
         * the two components no longer implement the same protocol differently. On refusal the
         * response has already been sent.
         *
         * @param exchange the exchange to answer on refusal
         * @param sessionId the presented {@code Mcp-Session-Id} (may be {@code null})
         * @param capabilities the lookup's result for that id, {@code null} when it is not open
         * @param request the parsed request, a valid one, whose id the error echoes
         * @return {@code true} when the session is valid and dispatch should continue
         */
        private boolean requireValidSession(HttpExchange exchange, String sessionId,
            ClientCapabilities capabilities, JsonRpcRequest request) throws IOException
        {
            Object requestId = request.getId();
            if (sessionId == null || sessionId.isBlank())
            {
                HttpTransport.sendResponse(exchange, 400, JsonRpcResponse.errorEnvelope(
                    requestId, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_MISSING_SESSION));
                return false;
            }
            if (capabilities == null)
            {
                HttpTransport.sendResponse(exchange, 404, JsonRpcResponse.errorEnvelope(
                    requestId, McpConstants.ERROR_INVALID_REQUEST,
                    String.format(Locale.ROOT, McpConstants.REFUSAL_UNKNOWN_SESSION, sessionId)));
                return false;
            }
            return true;
        }
    }

    /** @return whether the client's {@code Accept} lists an SSE stream */
    private static boolean acceptsSse(HttpExchange exchange)
    {
        String accept = exchange.getRequestHeaders().getFirst("Accept"); //$NON-NLS-1$
        return accept != null && accept.contains(ToolCallResponder.Http.TEXT_EVENT_STREAM);
    }
    /**
     * Handles GET request for SSE stream.
     * As per MCP Streamable HTTP spec: supports SSE GET for clients like LM Studio
     * that require an established SSE stream before sending POST requests.
     * The server keeps the connection alive with periodic heartbeats, and ends the stream itself
     * before the JDK would cut it ({@link ServerTiming#SSE_STREAM_LIFETIME_MS}).
     */
    private void handleSseStream(HttpExchange exchange, JsonRpcRequest subscription, boolean tools) throws IOException
    {
        long openedAt = streamClock.millis();
        if (acceptsSse(exchange))
        {
            Log.info("SSE GET request received - opening SSE stream"); //$NON-NLS-1$

            ToolCallResponder.Http.openStream(exchange, subscription != null);

            // Register the stream so the server can PUSH notifications to it (e.g.
            // notifications/tools/list_changed), then keep it alive with heartbeat
            // comments. Both heartbeat and broadcast writes go through the registered
            // SseStream, which serializes them so frames never interleave.
            java.io.OutputStream os = exchange.getResponseBody();
            SseStreamRegistry registry = SseStreamRegistry.getInstance();
            SseStreamRegistry.SseStream stream = subscription == null
                ? registry.register(os, sessions.clientOf(exchange.getRequestHeaders().getFirst(McpConstants.HEADER_SESSION_ID)),
                    exchange.getRequestHeaders().getFirst(McpConstants.HEADER_LAST_EVENT_ID))
                : registry.subscribe(os, subscription.idToken(), tools);
            try
            {
                keepAlive(stream, openedAt);
            }
            finally
            {
                SseStreamRegistry.getInstance().unregister(stream);
                try
                {
                    os.close();
                }
                catch (IOException ignore)
                {
                    // already closing
                }
            }
            Log.info("SSE stream closed"); //$NON-NLS-1$
        }
        else
        {
            // Return server info for plain GET requests
            String response = ServerResponses.buildServerInfo(
                McpConstants.SERVER_NAME,
                McpConstants.PLUGIN_VERSION,
                EdtVersion.getEdtVersion(),
                McpConstants.PROTOCOL_VERSION);
            responder(exchange, null).sendImmediate(response);
        }
    }

    /** Beats until the client leaves, the server stops, or the stream's time is over: then it is ended in good order. */
    private void keepAlive(SseStreamRegistry.SseStream stream, long openedAt)
    {
        try
        {
            while (!Thread.currentThread().isInterrupted())
            {
                long left = ServerTiming.SSE_STREAM_LIFETIME_MS - (streamClock.millis() - openedAt);
                if (left <= 0)
                {
                    stream.end();
                    return;
                }
                stream.write(ToolCallResponder.Http.HEARTBEAT);
                streamClock.pause(Math.min(HEARTBEAT_MS, left));
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (IOException e)
        {
            // Client disconnected
        }
    }

    /** The time SSE streams live by. */
    interface StreamClock
    {
        /** @return a monotonic time in ms */
        long millis();

        void pause(long millis) throws InterruptedException;
    }
}
