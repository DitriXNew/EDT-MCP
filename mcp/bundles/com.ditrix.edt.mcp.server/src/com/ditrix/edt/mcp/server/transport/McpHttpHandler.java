/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.SseStreamRegistry;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.McpSessionRegistry;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.utils.EdtVersion;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

/**
 * MCP request handler. Implements the Streamable HTTP transport per the
 * MCP 2025-11-25 specification: admission control, CORS/Origin admission,
 * POST/OPTIONS/DELETE dispatch, SSE GET streams (offloaded to a dedicated pool),
 * and SSE-vs-plain-JSON response framing.
 *
 * <p>Extracted from {@code McpServer}: the socket lifecycle and execution state
 * stay on {@link McpServer}; this class is the per-request transport logic. It
 * reads the live executors and request/tool-call state through the {@code server}
 * reference, delegates {@code tools/call} to {@link InterruptibleToolExecutor},
 * and everything else to {@link McpProtocolHandler}.
 *
 * <p><b>Sessions.</b> {@code initialize} mints one in {@link McpSessionRegistry} and returns its
 * id in {@code Mcp-Session-Id}; every other POST must present that id back (400 without one, 404
 * for one this listener never issued or has closed), and {@code DELETE /mcp} closes it. The
 * session also carries the capabilities ITS client declared, so two clients cannot format each
 * other's responses.
 *
 * <p>The SSE GET stream is deliberately outside that rule: it carries no JSON-RPC method, runs no
 * tool and only receives server notifications, and clients such as LM Studio open it BEFORE they
 * initialize - there is no session to present yet. It is admitted by the same Origin check and
 * shared-token auth as everything else.
 */
public class McpHttpHandler implements HttpHandler
{
    private static final String CONTENT_TYPE = "Content-Type"; //$NON-NLS-1$
    private static final String TEXT_EVENT_STREAM = "text/event-stream"; //$NON-NLS-1$
    private static final String CONNECTION = "Connection"; //$NON-NLS-1$
    private static final String KEEP_ALIVE = "keep-alive"; //$NON-NLS-1$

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
            if (McpConstants.METHOD_INITIALIZE.equals(method))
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

    /** Event ID counter for SSE - AtomicLong for thread safety across concurrent SSE streams */
    private final AtomicLong eventIdCounter = new AtomicLong(0);

    private final McpServer server;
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
    private final McpSessionRegistry sessions = new McpSessionRegistry();

    public McpHttpHandler(McpServer server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely)
    {
        this(server, protocolHandler, interruptibleExecutor, boundRemotely, null);
    }

    public McpHttpHandler(McpServer server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely, Boolean plainTextMode)
    {
        this(server, protocolHandler, interruptibleExecutor, boundRemotely, plainTextMode,
            McpServer.DEFERRED_RESPONSE_DEADLINE_MS, server.getDeferredHttpCalls());
    }

    /**
     * @param deferredResponseDeadlineMs how long a {@code tools/call} may own its exchange before a
     *            deadline response ends the wait
     * @param toolCalls the calls of the listener this handler serves
     */
    public McpHttpHandler(McpServer server, McpProtocolHandler protocolHandler,
        InterruptibleToolExecutor interruptibleExecutor, boolean boundRemotely, Boolean plainTextMode,
        long deferredResponseDeadlineMs, TrackedCalls toolCalls)
    {
        this.toolCalls = toolCalls;
        this.server = server;
        this.protocolHandler = protocolHandler;
        this.interruptibleExecutor = interruptibleExecutor;
        this.boundRemotely = boundRemotely;
        this.plainTextMode = plainTextMode;
        this.deferredResponseDeadlineMs = deferredResponseDeadlineMs;
    }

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
    public void handle(HttpExchange exchange) throws IOException // NOSONAR reflective/form or transport god-method; further extraction deferred (reflective code)
    {
        // SSE GET streams are offloaded to a dedicated pool so they never
        // occupy threads in the main request pool or block the dispatcher.
        String method = exchange.getRequestMethod();

        // Optional shared-token auth — applies to every method except the CORS preflight,
        // including SSE GET (see HttpTransport.requiresAuthorization for why OPTIONS is exempt).
        // No-op when PREF_AUTH_TOKEN is empty on the default loopback bind; on a listener bound
        // to every interface an empty token refuses instead, because that listener was only
        // allowed to open because a token was set.
        if (HttpTransport.requiresAuthorization(method) && !HttpTransport.isAuthorized(exchange, boundRemotely))
        {
            try
            {
                HttpTransport.sendResponse(exchange, 401, JsonUtils.buildJsonRpcError(
                    McpConstants.ERROR_INVALID_REQUEST, "Unauthorized", null)); //$NON-NLS-1$
            }
            catch (IOException ignored)
            {
                // client already gone
            }
            finally
            {
                exchange.close();
            }
            return;
        }

        if ("GET".equals(method)) //$NON-NLS-1$
        {
            handleSseInDedicatedPool(exchange);
            return;
        }

        // Set once a tools/call has taken over the exchange: from then on the call closes it.
        boolean handedOff = false;
        try
        {
            // No load is shed here, before the method is known: a tool call is refused after
            // classification when no execution permit is free (startToolCall), and it holds no dispatch
            // thread while it runs. The pool's bounded queue (McpServer.start) stays the memory guard.

            // Validate Origin and add CORS headers
            if (!HttpTransport.addCorsHeaders(exchange))
            {
                String origin = exchange.getRequestHeaders().getFirst("Origin"); //$NON-NLS-1$
                Activator.logInfo("Invalid Origin header rejected: " + origin); //$NON-NLS-1$
                HttpTransport.sendResponse(exchange, 403, JsonUtils.buildJsonRpcError(
                    McpConstants.ERROR_INVALID_REQUEST, "Invalid Origin", null)); //$NON-NLS-1$
                return;
            }

            // Handle CORS preflight request
            if ("OPTIONS".equals(method)) //$NON-NLS-1$
            {
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            if ("POST".equals(method)) //$NON-NLS-1$
            {
                handedOff = handleMcpRequest(exchange);
            }
            else if ("DELETE".equals(method)) //$NON-NLS-1$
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
                HttpTransport.sendResponse(exchange, 405, JsonUtils.buildSimpleError("Method not allowed")); //$NON-NLS-1$
            }
        }
        catch (IOException e)
        {
            // Client disconnected unexpectedly - log and clean up
            Activator.logInfo("Client connection lost: " + e.getMessage()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Activator.logError("Unexpected error handling MCP request", e); //$NON-NLS-1$
            try
            {
                HttpTransport.sendResponse(exchange, 500, JsonUtils.buildJsonRpcError(
                    McpConstants.ERROR_INTERNAL, "Internal server error", null)); //$NON-NLS-1$
            }
            catch (IOException ioe)
            {
                // Client already disconnected, nothing to do
                Activator.logInfo("Failed to send error response, client disconnected"); //$NON-NLS-1$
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

    /**
     * Offloads SSE GET handling to the dedicated SSE thread pool.
     * The exchange lifecycle (including close) is managed entirely by the SSE thread,
     * so the main pool thread is released immediately.
     */
    private void handleSseInDedicatedPool(HttpExchange exchange)
    {
        ExecutorService sse = server.getSseExecutor();
        if (sse == null || sse.isShutdown())
        {
            try
            {
                HttpTransport.sendResponse(exchange, 503,
                    JsonUtils.buildSimpleError("Server is shutting down")); //$NON-NLS-1$
            }
            catch (IOException e)
            {
                // ignore
            }
            finally
            {
                exchange.close();
            }
            return;
        }

        try
        {
            sse.submit(() -> {
                try
                {
                    // Validate Origin and add CORS headers
                    if (!HttpTransport.addCorsHeaders(exchange))
                    {
                        HttpTransport.sendResponse(exchange, 403,
                            JsonUtils.buildJsonRpcError(
                                McpConstants.ERROR_INVALID_REQUEST, "Invalid Origin", null)); //$NON-NLS-1$
                        return;
                    }
                    handleSseStream(exchange);
                }
                catch (IOException e)
                {
                    Activator.logInfo("SSE client connection lost: " + e.getMessage()); //$NON-NLS-1$
                }
                catch (Exception e)
                {
                    Activator.logError("Unexpected error in SSE stream", e); //$NON-NLS-1$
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
            // SSE pool shutting down
            try
            {
                HttpTransport.sendResponse(exchange, 503,
                    JsonUtils.buildSimpleError("Server overloaded")); //$NON-NLS-1$
            }
            catch (IOException ioe)
            {
                // ignore
            }
            finally
            {
                exchange.close();
            }
        }
    }

    private boolean handleMcpRequest(HttpExchange exchange) throws IOException
    {
        // The request counter is incremented by McpProtocolHandler, not here: calls also
        // arrive through the in-process bridge, and counting at the transport left the
        // status bar frozen while those ran.

        Activator.logInfo("MCP request received from " + exchange.getRemoteAddress()); //$NON-NLS-1$

        // Read the request body, bounded: an unbounded read grows inside the EDT JVM while
        // holding a worker, and the proxy in front of this server already caps it the same way.
        String requestBody;
        try
        {
            requestBody = HttpTransport.readBody(exchange);
        }
        catch (IOException e)
        {
            Activator.logInfo("Connection lost while reading request body: " + e.getMessage()); //$NON-NLS-1$
            return false;
        }
        if (requestBody == null)
        {
            Activator.logInfo("Request body over the " + HttpTransport.MAX_BODY_BYTES //$NON-NLS-1$
                + "-byte limit rejected with 413"); //$NON-NLS-1$
            HttpTransport.sendResponse(exchange, 413, JsonUtils.buildJsonRpcError(
                McpConstants.ERROR_INVALID_REQUEST, "Request body exceeds the " //$NON-NLS-1$
                    + HttpTransport.MAX_BODY_BYTES + "-byte limit", null)); //$NON-NLS-1$
            return false;
        }

        Activator.logDebug("MCP request body: " + requestBody); //$NON-NLS-1$

        // Parse ONCE, here, and route on the parsed method. The parsed request is handed down so
        // neither path below parses the same body again; a syntax error leaves it null and the
        // protocol handler answers "invalid request" exactly as before. The clock is read before
        // the parse and handed down with it, so moving the parse up here did not shorten the
        // duration the history reports for this exchange.
        long startNanos = System.nanoTime();
        JsonRpcRequest request = protocolHandler.parse(requestBody);
        Route route = Route.of(request);

        String response;
        boolean isInitialize = route == Route.INITIALIZE;
        // Only a JSON-RPC 2.0 message takes the tool path; any other is refused by the dispatch below.
        boolean isToolCall = route == Route.TOOL_CALL && McpConstants.JSONRPC_VERSION.equals(request.getJsonrpc());

        // Session admission. initialize needs no session - it is what mints one; a body that did
        // not parse never had a method to attach to a session and is answered as the invalid
        // request it is, exactly as before. Everything else must present the id this listener
        // issued, and is answered with the capabilities THAT client declared.
        ClientCapabilities sessionCapabilities = null;
        String presentedSessionId = null;
        if (!isInitialize && request != null)
        {
            presentedSessionId =
                exchange.getRequestHeaders().getFirst(McpConstants.HEADER_SESSION_ID);
            // Looked up ONCE: the same lookup answers "is it open?" and "what did it declare?",
            // so a concurrent DELETE cannot pass the check and then be read as an unknown
            // (permissive) session below.
            sessionCapabilities = sessions.capabilitiesOf(presentedSessionId);
            if (!requireValidSession(exchange, presentedSessionId, sessionCapabilities, request))
            {
                return false;
            }
            sessionCapabilities = sessionCapabilities.withPlainTextMode(plainTextMode);
        }

        // Only a JSON-RPC 2.0 notification cancels, here as on IPC and stdio. A message of another version, or
        // one that carries an id and so is a request, falls through to the dispatch below, which answers it as
        // what it is.
        if (request != null && McpConstants.METHOD_CANCELLED.equals(request.getMethod())
            && McpConstants.JSONRPC_VERSION.equals(request.getJsonrpc()) && request.getId() == null)
        {
            // Only a call of the presenting session can be cancelled: its request ids are its own.
            server.cancelToolCall(presentedSessionId, request.getCancelledRequestId());
            HttpTransport.sendEmpty202(exchange);
            return false;
        }

        // Check if client accepts SSE
        String acceptHeader = exchange.getRequestHeaders().getFirst("Accept"); //$NON-NLS-1$
        boolean acceptsSse = acceptHeader != null && acceptHeader.contains(TEXT_EVENT_STREAM);

        if (isToolCall)
        {
            return startToolCall(exchange, requestBody, request, startNanos, sessionCapabilities,
                presentedSessionId, acceptsSse);
        }

        String issuedSessionId = null;
        try
        {
            response = protocolHandler.processRequest(requestBody, request, startNanos, sessionCapabilities);

            // null response means notification (no response needed)
            if (response == null)
            {
                Activator.logInfo("MCP notification processed, returning 202"); //$NON-NLS-1$
                HttpTransport.sendEmpty202(exchange);
                return false;
            }

            Activator.logDebug("MCP response: " + response.substring(0, Math.min(200, response.length())) + "..."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            Activator.logError("MCP request processing error", e); //$NON-NLS-1$
            response = JsonUtils.buildJsonRpcError(
                McpConstants.ERROR_INTERNAL, e.getMessage(), null);
        }

        if (isInitialize && !JsonUtils.isErrorResponse(response))
        {
            // Mint the session this handshake is for, remembering the capabilities THIS client
            // declared, and hand its id back.
            //
            // Only for a handshake that SUCCEEDED. A session issued alongside an error would be
            // wrong in both directions: it tells a client whose initialize failed that it may
            // proceed, and it spends a slot toward MAX_SESSIONS - so a stream of malformed
            // initialize requests could exhaust the registry without ever completing a handshake.
            issuedSessionId = sessions.create(McpProtocolHandler.parseClientCapabilities(request));
            if (issuedSessionId == null)
            {
                response = JsonUtils.buildJsonRpcError(McpConstants.ERROR_INTERNAL,
                    "Session limit reached (" + McpSessionRegistry.MAX_SESSIONS //$NON-NLS-1$
                        + "); close idle sessions with DELETE /mcp and retry.", //$NON-NLS-1$
                    McpProtocolHandler.normalizeId(request.getId()));
            }
        }

        if (acceptsSse)
        {
            // Send response as SSE event
            sendSseResponse(exchange, response, issuedSessionId);
        }
        else
        {
            // Send as plain JSON - add session header for initialize
            if (issuedSessionId != null)
            {
                exchange.getResponseHeaders().add(McpConstants.HEADER_SESSION_ID, issuedSessionId);
            }
            exchange.getResponseHeaders().add(CONTENT_TYPE, "application/json"); //$NON-NLS-1$
            exchange.getResponseHeaders().add(CONNECTION, KEEP_ALIVE);
            HttpTransport.sendResponse(exchange, 200, response);
        }
        return false;
    }

    /**
     * Admits a {@code tools/call} and hands its exchange to the call, so this dispatch thread is free
     * for the next request - a cancellation, a {@code ping}, another session - while the tool runs.
     * <ol>
     * <li>A headless host that is draining admits nothing: the shutdown result.</li>
     * <li>Otherwise the call is handed over: it takes an execution permit, or waits for one in their queue
     * and is answered "not started" when it cannot get one (see {@link ToolAdmission}). From then on the
     * call owns the exchange and closes it.</li>
     * </ol>
     *
     * @return true if the call took over the exchange; false if this thread answered it
     */
    private boolean startToolCall(HttpExchange exchange, String requestBody, JsonRpcRequest request,
        long startNanos, ClientCapabilities sessionCapabilities, String sessionId, boolean acceptsSse)
        throws IOException
    {
        Object requestId = McpProtocolHandler.normalizeId(request.getId());
        HeadlessLifetime.ToolRequest admission;
        HeadlessLifetime lifetime = currentLifetime();
        admission = lifetime == null ? null : lifetime.toolRequest();
        if (lifetime != null && admission == null)
        {
            new ToolCallResponder.Http(exchange, acceptsSse, eventIdCounter)
                .send(protocolHandler.shuttingDownResponse(requestId, request.getToolName(), sessionCapabilities));
            return false;
        }
        try
        {
            // The call takes one of the execution permits there, or waits for one in their queue.
            interruptibleExecutor.start(new InterruptibleToolExecutor.Start(
                new ToolCallResponder.Http(exchange, acceptsSse, eventIdCounter), requestBody, request, startNanos,
                sessionCapabilities, sessionId, admission != null ? admission.execution() : null,
                admission != null ? admission.delivery() : null, null, toolCalls,
                failure -> internalError(failure, requestId), deferredResponseDeadlineMs,
                server.admissionFor(request.getToolName()),
                server.getToolQueueWaitMs()));
        }
        catch (RuntimeException | Error e)
        {
            // start() throws only before it published anything: the call owns nothing yet, so give back what
            // was taken for it and answer the exchange here, where the request id is known.
            if (admission != null)
            {
                admission.execution().close();
                admission.delivery().close();
            }
            new ToolCallResponder.Http(exchange, acceptsSse, eventIdCounter).send(internalError(e, requestId));
            if (e instanceof VirtualMachineError fatal)
            {
                throw fatal;
            }
            return false;
        }
        // The call owns the exchange from here on: nothing on this thread may write to it or close it, and
        // nothing below may throw, or the caller would do both.
        try
        {
            if (!sessions.isValid(sessionId))
            {
                // A DELETE closed the session after this request's lookup, and swept the queue before the call
                // was in it. The session is closed before the sweep, so one of the two sweeps finds the call.
                server.endQueuedCallsOf(sessionId);
            }
        }
        catch (RuntimeException e)
        {
            Activator.logError("Cannot end the waiting calls of a closed session", e); //$NON-NLS-1$
        }
        return true;
    }

    /** The response to a failure of a tool call's dispatch or handoff, answering its request id. */
    private static String internalError(Throwable failure, Object requestId)
    {
        String message = null;
        try
        {
            message = failure.getMessage();
        }
        catch (RuntimeException e)
        {
            // The failure cannot even be read: the request must still be answered under its id.
        }
        try
        {
            Activator.logError("MCP request processing error", failure); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            // The answer does not depend on the log line.
        }
        // Without a message this is a failure of the handoff itself, before anything was started.
        return JsonUtils.buildJsonRpcError(McpConstants.ERROR_INTERNAL,
            message != null ? message : InterruptibleToolExecutor.NOT_RUN, requestId);
    }

    private static HeadlessLifetime currentLifetime()
    {
        Activator activator = Activator.getDefault();
        return activator == null ? null : activator.getHeadlessLifetime();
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
     * @param request the parsed request, whose id the error echoes
     * @return {@code true} when the session is valid and dispatch should continue
     */
    private boolean requireValidSession(HttpExchange exchange, String sessionId,
        ClientCapabilities capabilities, JsonRpcRequest request) throws IOException
    {
        Object requestId = McpProtocolHandler.normalizeId(request.getId());
        if (sessionId == null || sessionId.isBlank())
        {
            HttpTransport.sendResponse(exchange, 400, JsonUtils.buildJsonRpcError(
                McpConstants.ERROR_INVALID_REQUEST, "Missing " + McpConstants.HEADER_SESSION_ID //$NON-NLS-1$
                    + " header - call initialize first and send back the id it returns.", requestId)); //$NON-NLS-1$
            return false;
        }
        if (capabilities == null)
        {
            HttpTransport.sendResponse(exchange, 404, JsonUtils.buildJsonRpcError(
                McpConstants.ERROR_INVALID_REQUEST, "Unknown or expired session '" + sessionId //$NON-NLS-1$
                    + "' - call initialize again.", requestId)); //$NON-NLS-1$
            return false;
        }
        return true;
    }

    /**
     * Sends response as SSE event stream.
     * As per MCP 2025-11-25: should include event ID for reconnection.
     */
    private void sendSseResponse(HttpExchange exchange, String response, String issuedSessionId) throws IOException
    {
        exchange.getResponseHeaders().add(CONTENT_TYPE, TEXT_EVENT_STREAM);
        exchange.getResponseHeaders().add("Cache-Control", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.getResponseHeaders().add(CONNECTION, KEEP_ALIVE);

        // Add session ID for initialize response
        if (issuedSessionId != null)
        {
            exchange.getResponseHeaders().add(McpConstants.HEADER_SESSION_ID, issuedSessionId);
        }

        // Build SSE message with event ID (per 2025-11-25 spec)
        long eventId = eventIdCounter.incrementAndGet();
        byte[] bytes = ToolCallResponder.Http.sseEvent(eventId, response).getBytes(StandardCharsets.UTF_8);

        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody())
        {
            os.write(bytes);
            os.flush();
        }
    }

    /**
     * Handles GET request for SSE stream.
     * As per MCP Streamable HTTP spec: supports SSE GET for clients like LM Studio
     * that require an established SSE stream before sending POST requests.
     * The server keeps the connection alive with periodic heartbeats.
     */
    private void handleSseStream(HttpExchange exchange) throws IOException
    {
        String acceptHeader = exchange.getRequestHeaders().getFirst("Accept"); //$NON-NLS-1$

        if (acceptHeader != null && acceptHeader.contains(TEXT_EVENT_STREAM))
        {
            Activator.logInfo("SSE GET request received - opening SSE stream"); //$NON-NLS-1$

            exchange.getResponseHeaders().add(CONTENT_TYPE, TEXT_EVENT_STREAM);
            exchange.getResponseHeaders().add("Cache-Control", "no-cache"); //$NON-NLS-1$ //$NON-NLS-2$
            exchange.getResponseHeaders().add(CONNECTION, KEEP_ALIVE);
            exchange.sendResponseHeaders(200, 0);

            // Register the stream so the server can PUSH notifications to it (e.g.
            // notifications/tools/list_changed), then keep it alive with heartbeat
            // comments. Both heartbeat and broadcast writes go through the registered
            // SseStream, which serializes them so frames never interleave.
            java.io.OutputStream os = exchange.getResponseBody();
            SseStreamRegistry.SseStream stream = SseStreamRegistry.getInstance().register(os);
            try
            {
                while (!Thread.currentThread().isInterrupted()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
                {
                    try
                    {
                        stream.write(": keep-alive\n\n"); //$NON-NLS-1$
                        Thread.sleep(5000);
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    catch (IOException e)
                    {
                        // Client disconnected
                        break;
                    }
                }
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
            Activator.logInfo("SSE stream closed"); //$NON-NLS-1$
        }
        else
        {
            // Return server info for plain GET requests
            String response = JsonUtils.buildServerInfo(
                McpConstants.SERVER_NAME,
                McpConstants.PLUGIN_VERSION,
                EdtVersion.getEdtVersion(),
                McpConstants.PROTOCOL_VERSION);
            exchange.getResponseHeaders().add(CONTENT_TYPE, "application/json"); //$NON-NLS-1$
            HttpTransport.sendResponse(exchange, 200, response);
        }
    }
}
