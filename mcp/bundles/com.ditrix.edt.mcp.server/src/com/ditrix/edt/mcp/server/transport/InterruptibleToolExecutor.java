/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.ActiveToolCall;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.sun.net.httpserver.HttpExchange;

/**
 * Runs a {@code tools/call} on a background thread while the request thread polls
 * for a user interrupt signal. If the user interrupts (via {@link McpServer#interruptToolCall}),
 * the signal response is sent on the active call and this returns {@code null}
 * (the caller must not send another response); otherwise it returns the tool's
 * normal JSON-RPC response. This executor does not cancel the EDT operation — it
 * may keep running in the background, subject to EDT/platform cancellation.
 *
 * <p>Extracted from {@code McpServer} so the transport's interruption concern is
 * isolated from socket lifecycle. JSON id/name extraction reuses
 * {@link McpProtocolHandler#parse}/{@link McpProtocolHandler#normalizeId} (the
 * same path the dispatch uses) rather than re-parsing the body independently.
 */
public class InterruptibleToolExecutor
{
    private final McpServer server;
    private final McpProtocolHandler protocolHandler;

    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler)
    {
        this.server = server;
        this.protocolHandler = protocolHandler;
    }

    /**
     * Handles a tool call with support for user interruption. Runs tool execution
     * in a separate thread and monitors for user signals.
     *
     * @param exchange the HTTP exchange
     * @param requestBody the request body
     * @return the response, or {@code null} if the response was already sent (interrupted)
     * @throws Exception if tool execution failed (propagated to the caller for error mapping)
     */
    public String execute(HttpExchange exchange, String requestBody) throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        // The clock starts before the parse: the history reports the whole exchange.
        long startNanos = System.nanoTime();
        // Extract request ID and tool name for ActiveToolCall via the shared parser.
        return execute(exchange, requestBody, protocolHandler.parse(requestBody), startNanos, null);
    }

    /**
     * Same, for a caller that has already parsed the body. The transport parses once to decide
     * which path a request takes, so re-parsing here would deserialize the same body twice.
     *
     * @param exchange the HTTP exchange
     * @param requestBody the request body
     * @param request the body parsed by the caller, or {@code null} on a JSON syntax error
     * @param startNanos {@link System#nanoTime()} as read by the caller before it parsed, so the
     *            recorded duration covers the parse the caller already did
     * @param sessionCapabilities the capabilities of the session this call arrived on, or
     *            {@code null} for a caller with no session
     * @return the response, or {@code null} if the response was already sent (interrupted)
     * @throws Exception if tool execution failed (propagated to the caller for error mapping)
     */
    public String execute(HttpExchange exchange, String requestBody, JsonRpcRequest request, long startNanos, // NOSONAR propagates checked exceptions across the reflective boundary by design
        ClientCapabilities sessionCapabilities)
        throws Exception
    { return execute(new ToolCallResponder.Http(exchange), requestBody, request, startNanos, sessionCapabilities); }

    /** Same, registered under its HTTP session so {@code notifications/cancelled} can end the wait. */
    public String execute(HttpExchange exchange, String requestBody, JsonRpcRequest request, long startNanos, // NOSONAR propagates checked exceptions across the reflective boundary by design
        ClientCapabilities sessionCapabilities, String sessionId)
        throws Exception
    {
        return execute(new ToolCallResponder.Http(exchange), requestBody, request, startNanos, sessionCapabilities,
            null, sessionId);
    }

    /** Shares response selection, history and identity-based slot cleanup across transports. */
    public String execute(ToolCallResponder responder, String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities) throws Exception // NOSONAR shares the HTTP exception boundary
    {
        return execute(responder, requestBody, request, startNanos, sessionCapabilities, null, null);
    }

    /**
     * Takes ownership of an IPC execution lease; the waiter has a separate delivery lease. A non-null
     * {@code session} registers the call so that {@code notifications/cancelled} from that session
     * ends the wait.
     */
    String execute(ToolCallResponder responder, String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, HeadlessLifetime.Lease execution, Object session) throws Exception
    {
        final String[] resultContainer = new String[1];
        final Exception[] errorContainer = new Exception[1];
        final boolean[] completedFlag = new boolean[1];
        ActiveToolCall activeCall;
        boolean started = false;
        try
        {
            Object requestId = request != null ? McpProtocolHandler.normalizeId(request.getId()) : null;
            String toolName = request != null && request.getToolName() != null ? request.getToolName() : "unknown"; //$NON-NLS-1$
            CallCapture capture = McpCallHistory.getInstance().beginCall(
                request != null ? request.getMethod() : null, toolName, requestBody, startNanos);
            activeCall = new ActiveToolCall(responder, toolName, requestId, capture);
            Thread executionThread = new Thread(() -> {
                try (execution)
                {
                    server.bindToolCall(activeCall);
                    resultContainer[0] = execution == null
                        ? protocolHandler.processRequest(requestBody, request, startNanos, sessionCapabilities,
                            capture::completed)
                        : protocolHandler.processRequest(requestBody, request, startNanos, sessionCapabilities,
                            capture::completed, execution);
                }
                catch (Exception e)
                {
                    errorContainer[0] = e;
                }
                finally
                {
                    server.unbindToolCall();
                    synchronized (completedFlag)
                    {
                        completedFlag[0] = true;
                        completedFlag.notifyAll();
                    }
                }
            }, "MCP-Tool-Executor"); //$NON-NLS-1$

            // A stuck tool must not keep the JVM alive after the workbench closes (#135).
            executionThread.setDaemon(true);
            server.setActiveToolCall(activeCall);
            server.registerToolCall(session, activeCall);
            try { executionThread.start(); started = true; }
            catch (RuntimeException | Error e)
            {
                server.unregisterToolCall(session, activeCall);
                server.clearActiveToolCall(activeCall);
                throw e;
            }
        }
        finally
        {
            if (!started && execution != null) { execution.close(); }
        }

        try
        {
            return awaitResponse(activeCall, resultContainer, errorContainer, completedFlag);
        }
        finally
        {
            server.unregisterToolCall(session, activeCall);
        }
    }

    /** Waits for the operation or for a signal or cancellation that already selected the outcome. */
    private String awaitResponse(ActiveToolCall activeCall, String[] resultContainer, Exception[] errorContainer,
        boolean[] completedFlag) throws Exception
    {
        // Wait for completion or user signal
        synchronized (completedFlag)
        {
            while (!completedFlag[0])
            {
                try
                {
                    // Check every 100ms for signals
                    completedFlag.wait(100);

                    // Check if user sent an interrupt signal
                    if (activeCall.hasResponded())
                    {
                        // User already sent a response, don't send another
                        server.clearActiveToolCall(activeCall);
                        return null;
                    }
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    server.clearActiveToolCall(activeCall);
                    return null;
                }
            }
        }

        // Clear active tool call
        server.clearActiveToolCall(activeCall);

        // Check if response was already sent while we were waiting
        if (!activeCall.selectNormalResponse(resultContainer[0]))
        {
            return null;
        }

        // Return result or throw error
        if (errorContainer[0] != null)
        {
            throw errorContainer[0];
        }

        return resultContainer[0];
    }
}
