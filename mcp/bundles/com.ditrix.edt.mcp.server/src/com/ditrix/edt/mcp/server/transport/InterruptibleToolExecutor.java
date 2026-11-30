/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.ActiveToolCall;
import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolCallResult;
import com.google.gson.JsonParser;

/**
 * Starts a {@code tools/call} on its own worker thread and returns at once; the call's
 * {@link ActiveToolCall} then decides how it ends. Whoever wins that decision - the worker with the
 * result, a client cancellation, a UI signal ({@link McpServer#interruptToolCall}), a deadline, the
 * transport going away - delivers it, and the transport's cleanup runs once after that delivery. No
 * transport thread waits for the operation. The EDT operation itself is never cancelled here: after an
 * interrupt it keeps running, subject to EDT/platform cancellation, and its result is attached to the
 * call's history row.
 *
 * <p>Extracted from {@code McpServer} so the transport's interruption concern is isolated from socket
 * lifecycle. JSON id/name extraction reuses {@link McpProtocolHandler#normalizeId} (the same path the
 * dispatch uses) rather than re-parsing the body independently.
 */
public class InterruptibleToolExecutor
{
    /** The worker thread every tool call runs on. */
    public static final ThreadFactory DEFAULT_WORKER_THREADS = r -> {
        Thread thread = new Thread(r, "MCP-Tool-Executor"); //$NON-NLS-1$
        // A stuck tool must not keep the JVM alive after the workbench closes (#135).
        thread.setDaemon(true);
        return thread;
    };

    private final McpServer server;
    private final McpProtocolHandler protocolHandler;
    private final ThreadFactory workerThreads;

    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler)
    {
        this(server, protocolHandler, DEFAULT_WORKER_THREADS);
    }

    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler, ThreadFactory workerThreads)
    {
        this.server = server;
        this.protocolHandler = protocolHandler;
        this.workerThreads = workerThreads;
    }

    /**
     * Everything a transport hands over to start one call.
     *
     * @param responder writes the selected outcome; owned by the call from now on
     * @param requestBody the request body, for the history row
     * @param request the parsed request
     * @param startNanos {@link System#nanoTime()} read before the transport parsed, so the recorded
     *            duration covers the whole exchange
     * @param capabilities the capabilities of the client the call came from
     * @param session the HTTP session id or the IPC connection; {@code null} makes the call unreachable by
     *            {@code notifications/cancelled}
     * @param execution the execution lease, closed when the operation returns; {@code null} without a
     *            headless lifetime
     * @param delivery the delivery lease, closed after the outcome was delivered; may be {@code null}
     * @param releasePermit gives the transport's execution permit back; runs once, when the operation
     *            returns or when it never starts
     * @param tracked the calls of the transport endpoint, which ends them when it goes away; a call it
     *            refuses (the endpoint is closing) never starts
     * @param errorResponse maps a failure of the dispatch - or of the handoff - to the response the client
     *            gets
     * @param deadlineMillis after how long a deadline response ends the wait; {@code 0} for none
     */
    public record Start(ToolCallResponder responder, String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities capabilities, Object session, HeadlessLifetime.Lease execution,
        HeadlessLifetime.Lease delivery, Runnable releasePermit, TrackedCalls tracked,
        Function<Throwable, String> errorResponse, long deadlineMillis)
    {
    }

    /**
     * Starts the call and returns; the call then owns the responder. It throws only before anything is
     * published, and then the caller still owns everything it handed over. Once the call is published it
     * never throws: a call cancelled before it arrived, refused by a closing endpoint, ended while it was
     * being published, or whose worker could not start, never runs its operation, and its permit and
     * execution lease come back here; its delivery lease comes back when its outcome is delivered.
     *
     * @param start what to run and how to answer
     * @return the call
     */
    public ActiveToolCall start(Start start)
    {
        JsonRpcRequest request = start.request();
        Object requestId = request != null ? McpProtocolHandler.normalizeId(request.getId()) : null;
        String toolName = request != null && request.getToolName() != null ? request.getToolName() : "unknown"; //$NON-NLS-1$
        CallCapture capture = McpCallHistory.getInstance().beginCall(
            request != null ? request.getMethod() : null, toolName, start.requestBody(), start.startNanos());
        ActiveToolCall call = new ActiveToolCall(start.responder(), toolName, requestId, capture);
        Runnable releasePermit = once(start.releasePermit());
        Runnable closeExecution = once(() -> close(start.execution()));
        AtomicReference<ScheduledFuture<?>> deadline = new AtomicReference<>();
        call.onFinished(() -> {
            server.unregisterToolCall(start.session(), call);
            server.clearActiveToolCall(call);
            start.tracked().remove(call);
            ScheduledFuture<?> timer = deadline.get();
            if (timer != null)
            {
                timer.cancel(false);
            }
            close(start.delivery());
        });

        // Publication, in this order: the registry (from here a cancellation reaches the call; one that
        // arrived first is consumed and the operation never starts), then the endpoint (from here its
        // close ends the call), then the interrupt target. Nothing below throws out of this method.
        try
        {
            if (!server.registerToolCall(start.session(), call))
            {
                return refuse(call, Outcome.CANCELLED, releasePermit, closeExecution);
            }
            if (!start.tracked().add(call))
            {
                server.unregisterToolCall(start.session(), call);
                return refuse(call, Outcome.ABORTED, releasePermit, closeExecution);
            }
            server.publishActiveToolCall(call);
            Outcome ended = call.getOutcome();
            if (ended == Outcome.CANCELLED || ended == Outcome.ABORTED)
            {
                // Ended while being published (a cancellation, the endpoint closing). Its delivery runs the
                // cleanup, but it may have run before a step above: undo those steps again, and do not start.
                // A UI signal is not such an end: it told the client the operation goes on, so it starts.
                start.tracked().remove(call);
                server.clearActiveToolCall(call);
                releasePermit.run();
                closeExecution.run();
                return call;
            }
            // No deadline, no start: without it a call whose operation never returns would keep its exchange
            // and its delivery lease forever.
            scheduleDeadline(start, call, deadline);
            Thread worker = workerThreads.newThread(
                () -> runOperation(start, call, requestId, capture, releasePermit, closeExecution));
            if (worker == null)
            {
                throw new IllegalStateException("The tool worker thread factory returned no thread"); //$NON-NLS-1$
            }
            worker.start();
        }
        catch (RuntimeException | Error e)
        {
            // The call is published and owns the exchange: nothing below may throw. The failure is passed on
            // as a cause only - reading it (its message, its log line) could fail as well.
            releasePermit.run();
            closeExecution.run();
            if (call.select(Outcome.FAILED_HANDOFF, errorResponse(start, requestId,
                new IllegalStateException("Cannot start the tool worker", e)))) //$NON-NLS-1$
            {
                server.deliverLater(call);
            }
            try
            {
                Activator.logError("Cannot start the tool worker for " + toolName, e); //$NON-NLS-1$
            }
            catch (Throwable ignored) // NOSONAR the outcome is already delivered; the log line is best effort
            {
                // nothing more to do
            }
            // Not rethrown, not even a VirtualMachineError: the call owns the exchange now, and a throw would
            // hand it back to the transport, which would close it under the delivery.
        }
        return call;
    }

    /** Ends a call that will not run: gives back what was taken for it and delivers the outcome. */
    private ActiveToolCall refuse(ActiveToolCall call, Outcome outcome, Runnable releasePermit, Runnable closeExecution)
    {
        releasePermit.run();
        closeExecution.run();
        if (call.select(outcome, null))
        {
            server.deliverLater(call);
        }
        return call;
    }

    /** Installs the call's deadline; throws when it cannot, and then the call must not start. */
    private void scheduleDeadline(Start start, ActiveToolCall call, AtomicReference<ScheduledFuture<?>> deadline)
    {
        if (start.deadlineMillis() <= 0)
        {
            return;
        }
        long seconds = start.deadlineMillis() / 1000;
        ScheduledFuture<?> timer = server.scheduleDeadline(() -> {
            if (call.selectTimeout(seconds))
            {
                Activator.logInfo("Tool call " + call.getToolName() + " outlived its " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                    + " s response deadline; the operation may still be running"); //$NON-NLS-1$
                // Off the timer thread: one slow client must not delay the other deadlines.
                server.deliverLater(call);
            }
        }, start.deadlineMillis());
        deadline.set(timer);
        if (call.hasResponded())
        {
            // The call ended while the timer was being installed; its cleanup may have looked for the timer
            // before it existed.
            timer.cancel(false);
        }
    }

    private void runOperation(Start start, ActiveToolCall call, Object requestId, CallCapture capture,
        Runnable releasePermit, Runnable closeExecution)
    {
        Outcome ended = call.getOutcome();
        if (ended == Outcome.CANCELLED || ended == Outcome.ABORTED)
        {
            // Cancelled, or its endpoint closed, between the handoff's last check and this thread starting:
            // nobody waits for it, so the operation is not begun. (A UI signal still lets it run - "continue
            // in the background" is what the user asked for.)
            server.unbindToolCall();
            closeExecution.run();
            releasePermit.run();
            return;
        }
        String response;
        Throwable failure = null;
        try
        {
            server.bindToolCall(call);
            response = start.execution() == null
                ? protocolHandler.processRequest(start.requestBody(), start.request(), start.startNanos(),
                    start.capabilities(), capture::completed)
                : protocolHandler.processRequest(start.requestBody(), start.request(), start.startNanos(),
                    start.capabilities(), capture::completed, start.execution());
        }
        catch (Throwable e) // NOSONAR an Error must still end the call, or its client waits and its lease leaks
        {
            failure = e;
            response = errorResponse(start, requestId, e);
        }
        finally
        {
            server.unbindToolCall();
            closeExecution.run();
        }
        try
        {
            if (call.select(Outcome.RESULT, response))
            {
                call.deliver();
            }
        }
        finally
        {
            // The slot is free only once the operation returned and its result was written: a slow reader then
            // holds one of the eight slots, not a thread outside any bound.
            releasePermit.run();
        }
        if (failure instanceof VirtualMachineError fatal)
        {
            throw fatal;
        }
    }

    /** The transport's error response, or a fixed one when building it fails too. */
    private static String errorResponse(Start start, Object requestId, Throwable failure)
    {
        try
        {
            return start.errorResponse().apply(failure);
        }
        catch (Throwable e) // NOSONAR the call must still be answered and cleaned up, whatever the mapper threw
        {
            // The failure is not inspected again here: it may be what broke the mapper.
            return JsonUtils.buildJsonRpcError(McpConstants.ERROR_INTERNAL,
                "EDT tool execution failed; its outcome may be unknown. Inspect EDT before retrying.", requestId); //$NON-NLS-1$
        }
    }

    /**
     * The result a client gets when a headless host is draining and admits no new tool call.
     *
     * @param id the request id as the transport read it
     * @param capabilities the client's capabilities
     * @return the JSON-RPC response
     */
    public static String shuttingDownResponse(Object id, ClientCapabilities capabilities)
    {
        var payload = JsonParser.parseString(
            ToolResult.error("Headless EDT is shutting down; reconnect and retry a read.").toJson()); //$NON-NLS-1$
        var result = capabilities != null && capabilities.allowsStructuredContent()
            ? ToolCallResult.textWithStructured(payload, true)
            : ToolCallResult.errorText(payload);
        return GsonProvider.toJson(JsonRpcResponse.success(id, result));
    }

    private static void close(HeadlessLifetime.Lease lease)
    {
        if (lease != null)
        {
            lease.close();
        }
    }

    private static Runnable once(Runnable action)
    {
        if (action == null)
        {
            return () -> { };
        }
        AtomicBoolean done = new AtomicBoolean();
        return () -> {
            if (done.compareAndSet(false, true))
            {
                action.run();
            }
        };
    }
}
