/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.EdtDialogs;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonSyntaxException;

/**
 * Handles MCP JSON-RPC protocol messages.
 * Implements the MCP 2025-11-25 specification (latest of
 * {@link McpConstants#SUPPORTED_VERSIONS}) over Streamable HTTP transport, and
 * negotiates the protocol version with the client during {@code initialize}.
 * Uses GsonProvider for JSON serialization/deserialization.
 */
public class McpProtocolHandler
{
    private final McpRequestRouter router;

    /**
     * Capabilities the last {@code initialize} declared, kept for callers that have no session
     * of their own — the in-process bridge, and any caller of the session-less
     * {@link #processRequest(String)} overloads.
     * <p>
     * The HTTP transport does NOT read this: it hands down the capabilities stored on the
     * SESSION the request arrived on. This slot used to be the only answer, and being
     * server-scoped it meant the last client to initialize decided how every other client's
     * {@code tools/call} was formatted (issue #564).
     * <p>
     * {@code AtomicReference} because initialize and tools/call can be processed on different
     * transport threads. Defaults to {@link ClientCapabilities#ABSENT} so the behaviour before
     * any initialize (and for a client that sends no capabilities) is the permissive default —
     * in particular structuredContent stays emitted.
     */
    private final AtomicReference<ClientCapabilities> clientCapabilities =
        new AtomicReference<>(ClientCapabilities.ABSENT);

    /**
     * Creates a new protocol handler.
     */
    public McpProtocolHandler()
    {
        this("true".equalsIgnoreCase(System.getenv("EDT_MCP_GUIDED_WORKFLOWS")) //$NON-NLS-1$ //$NON-NLS-2$
            ? new GuidedWorkflows(McpToolRegistry.getInstance()) : null);
    }

    McpProtocolHandler(GuidedWorkflows guidedWorkflows)
    {
        router = new McpRequestRouter(guidedWorkflows, clientCapabilities);
    }

    /**
     * The capabilities declared by the connected client in its last
     * {@code initialize}, never {@code null} (defaults to
     * {@link ClientCapabilities#ABSENT}). Exposed so current and future protocol
     * features can gate on what the client said it supports.
     *
     * @return the stored client capabilities
     */
    public ClientCapabilities getClientCapabilities()
    {
        return clientCapabilities.get();
    }
    
    /**
     * Processes an MCP JSON-RPC request. This is the single choke point through
     * which EVERY MCP message (initialize / tools/list / tools/call / notifications
     * / ping / resources) flows, so the request/response HISTORY recorder (#254) is
     * hooked here — once per message, in a {@code finally}, and strictly guarded so
     * it can never alter the returned response nor propagate a failure onto the wire
     * path. Dispatch bytes are preserved unless an open-dialog notice is attached.
     * <p>
     * The request is parsed ONCE here and the parsed form is reused for both dispatch
     * and the recorder, so a large tool-call payload is never parsed twice on this hot
     * path — {@link McpRequestRouter#dispatch} takes the already-parsed request and the
     * {@code finally} reads method/toolName from it instead of re-parsing.
     *
     * @param requestBody the JSON request body
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody)
    {
        // The clock starts BEFORE the parse, because deserializing a multi-megabyte
        // tool-call payload is part of the exchange the history reports.
        long startNanos = System.nanoTime();
        // Parse once at the choke point; parse() swallows a JSON syntax error and
        // returns null, and dispatch() treats a null request as an invalid request —
        // exactly as before, when the parse happened inside dispatch.
        return processRequest(requestBody, parse(requestBody), startNanos);
    }

    /**
     * Same, for a caller that has already parsed the body — the HTTP transport parses it to
     * decide which path the request takes, and hands the result down instead of parsing twice.
     * The raw body is still needed: it is what the history recorder stores.
     * <p>
     * The caller also hands down WHEN it started, taken before its own parse: the recorded
     * duration is the whole exchange, and a transport that parses first must not be able to
     * hide its parse time from the history.
     *
     * @param requestBody the JSON request body
     * @param request the body parsed by the caller, or {@code null} on a JSON syntax error
     *            (dispatched as an invalid request, exactly like a parse failure here)
     * @param startNanos {@link System#nanoTime()} as read by the caller before it parsed
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos)
    {
        return processRequest(requestBody, request, startNanos, null);
    }

    /**
     * Same, for the HTTP transport, which knows WHICH client this request belongs to and hands
     * down the capabilities that client declared at its own {@code initialize}.
     * <p>
     * A {@code null} here means "no session behind this call" - the in-process bridge, and every
     * caller that predates sessions - and falls back to the server-scoped slot, which is what
     * those callers have always been formatted by.
     *
     * @param requestBody the JSON request body
     * @param request the body parsed by the caller, or {@code null} on a JSON syntax error
     * @param startNanos {@link System#nanoTime()} as read by the caller before it parsed
     * @param sessionCapabilities the capabilities of the session this request arrived on, or
     *            {@code null} to use the server-scoped ones
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities)
    {
        return processRequest(requestBody, request, startNanos, sessionCapabilities, null);
    }

    /** Uses a per-call completion sink when transport owns selection of the client response. */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, java.util.function.Consumer<String> completion)
    {
        return processRequest(requestBody, request, startNanos, sessionCapabilities, completion, null);
    }

    /** Dispatches with an already acquired execution lease, held by the caller until this returns. */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, java.util.function.Consumer<String> completion,
        HeadlessLifetime.Lease execution)
    {
        String response = null;
        try
        {
            boolean reportDialogs = ResponseNotices.shouldReportDialogNotice(request);
            if (reportDialogs)
            {
                EdtDialogs.getInstance().ensureInstalled();
            }
            response = router.dispatch(requestBody, request,
                sessionCapabilities != null ? sessionCapabilities : clientCapabilities.get(), execution);
            if (reportDialogs)
            {
                response = ResponseNotices.appendDialogNotice(response, dialogNotice());
            }
        }
        finally
        {
            recordExchange(requestBody, request, response, startNanos, completion);

            // Counted in its OWN guard, not the recorder's: the recorder is allowed to
            // fail (a supported, tested path), and sharing one catch let a recorder
            // failure silently stop the status bar from counting.
            try
            {
                countRequest();
            }
            catch (Exception countingFailure) // NOSONAR: the counter must never break a call
            {
                // Same contract as the recorder above.
            }
        }
        return response;
    }

    private void recordExchange(String requestBody, JsonRpcRequest request, String response, long startNanos,
        java.util.function.Consumer<String> completion)
    {
        // Record this exchange into the in-memory history at the choke point.
        // Best-effort and strictly non-intrusive: a recorder failure, a
        // null/unparseable request, a notification's null response, or a missing
        // plugin context (PluginState.current()==null during a shutdown race or
        // in a headless unit test) are ALL swallowed here so the selected response is unchanged.
        try
        {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String method = request != null ? request.getMethod() : null;
            String toolName = (request != null && McpConstants.METHOD_TOOLS_CALL.equals(method))
                ? request.getToolName() : null;
            if (completion != null)
            {
                completion.accept(response);
            }
            else
            {
                recordToHistory(method, toolName, requestBody, response, durationMs);
            }
        }
        catch (Exception recordingFailure) // NOSONAR: history recording must never break a call
        {
            // Intentionally swallowed — the wire path must be unaffected by the
            // recorder (see the contract above).
        }
    }

    /**
     * Counts one processed request for the status bar, at the same choke point as the
     * history.
     * <p>
     * It deliberately does NOT live in the HTTP handler: requests also arrive through
     * the in-process bridge, and counting them at the transport made the status bar
     * stand still while Workmate was driving tool after tool. Package-private and
     * overridable so the guard around it is unit-testable; a missing plugin context
     * (shutdown race, headless test) is tolerated exactly like the recorder above.
     */
    void countRequest()
    {
        ServerRuntime server = ServerAccess.current();
        if (server != null)
        {
            server.incrementRequestCount();
        }
    }

    /**
     * Appends one recorded exchange to the shared in-memory {@link McpCallHistory}
     * at the choke point. Delegates to the history singleton, tolerating a
     * {@code null} singleton (e.g. the plugin is not active). Package-private and
     * overridable so the guard around it in {@link #processRequest} is unit-testable
     * without a live history buffer. The argument order mirrors
     * {@link com.ditrix.edt.mcp.server.history.McpCallRecord} (minus its
     * recorder-stamped timestamp).
     *
     * @param method the JSON-RPC method (may be {@code null} for an unparseable request)
     * @param toolName the tool name for a {@code tools/call}, else {@code null}
     * @param requestJson the raw request body (may be {@code null})
     * @param responseJson the response body, or {@code null} for a notification
     * @param durationMs the wall-clock exchange duration in milliseconds
     */
    void recordToHistory(String method, String toolName, String requestJson, String responseJson,
        long durationMs)
    {
        McpCallHistory history = McpCallHistory.getInstance();
        if (history != null)
        {
            history.record(method, toolName, requestJson, responseJson, durationMs);
        }
    }

    /**
     * Parses a JSON-RPC request, keeping its id as written. Shared by both the protocol
     * dispatch path ({@link #processRequest}) and the transport's interruptible
     * tool executor, so JSON id/name extraction lives in one place.
     *
     * @param requestBody the raw request body
     * @return the parsed request, or {@code null} on a JSON syntax error
     */
    public JsonRpcRequest parse(String requestBody)
    {
        try
        {
            return JsonRpcRequest.fromJson(requestBody);
        }
        catch (JsonSyntaxException e)
        {
            // The client's mistake, answered with a refusal: not a server error. The body is client data and is not
            // logged.
            Log.info("Refused a message that is not a readable JSON-RPC request"); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Reads the cached dialog notice without dispatching to the UI thread.
     */
    String dialogNotice()
    {
        return EdtDialogs.getInstance().notice();
    }

}
