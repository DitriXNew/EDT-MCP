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
import com.ditrix.edt.mcp.server.protocol.InFlightToolCalls;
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
     * @param admission the permits the call must take before its operation starts, waiting for one in their
     *            queue; {@code null} when the transport admitted the call itself and {@code releasePermit} gives
     *            its permit back
     * @param queueWaitMillis how long the call may wait in that queue before it is answered "not started"
     */
    public record Start(ToolCallResponder responder, String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities capabilities, Object session, HeadlessLifetime.Lease execution,
        HeadlessLifetime.Lease delivery, Runnable releasePermit, TrackedCalls tracked,
        Function<Throwable, String> errorResponse, long deadlineMillis, ToolAdmission admission,
        long queueWaitMillis)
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
        ToolAdmission admission = start.admission();
        // The permit is held from its admission (or from the queue handing one on) until the operation returns;
        // a call that never held one gives none back.
        AtomicBoolean holdsPermit = new AtomicBoolean(admission == null);
        Runnable releasePermit = () -> {
            if (holdsPermit.compareAndSet(true, false))
            {
                if (admission != null)
                {
                    admission.release();
                }
                else if (start.releasePermit() != null)
                {
                    start.releasePermit().run();
                }
            }
        };
        Runnable closeExecution = once(() -> close(start.execution()));
        AtomicBoolean launched = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> deadline = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> queueWait = new AtomicReference<>();
        call.onFinished(() -> {
            server.unregisterToolCall(start.session(), call);
            server.clearActiveToolCall(call);
            start.tracked().remove(call);
            cancel(deadline.get());
            cancel(queueWait.get());
            boolean waited = admission != null && admission.remove(call);
            if (waited || !launched.get())
            {
                // Ended before its operation started - in the queue, refused, or not admitted at all: nothing
                // else will close its execution lease. It holds no permit.
                closeExecution.run();
            }
            close(start.delivery());
        });

        // Publication, in this order: the registry (from here a cancellation reaches the call; one that
        // arrived first is consumed and the operation never starts), then the endpoint (from here its
        // close ends the call), then the deadline. Then the call takes a permit or waits for one; only a
        // launched call becomes the interrupt target. Nothing below throws out of this method.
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
            if (call.hasResponded())
            {
                // Ended (a cancellation) between its registration and here: its cleanup ran before it was tracked
                // and could not take it out. Done now, or the endpoint would hold it - request body and all - for
                // as long as the listener lives.
                start.tracked().remove(call);
            }
            // No deadline, no start: without it a call whose operation never returns would keep its exchange
            // and its delivery lease forever.
            scheduleDeadline(start, call, deadline);
        }
        catch (RuntimeException | Error e)
        {
            failHandoff(start, call, requestId, toolName, releasePermit, closeExecution, e);
            return call;
        }
        Runnable launch = () -> launch(start, call, requestId, capture, toolName, releasePermit, closeExecution,
            launched, queueWait);
        if (admission == null)
        {
            launch.run();
            return call;
        }
        ToolAdmission.Admit admitted;
        try
        {
            admitted = admission.admit(new ToolAdmission.Waiting(call, start.session(), () -> {
                // The queue hands this call the permit a finishing operation gave back.
                holdsPermit.set(true);
                launch.run();
            }));
        }
        catch (RuntimeException | Error e)
        {
            failHandoff(start, call, requestId, toolName, releasePermit, closeExecution, e);
            return call;
        }
        switch (admitted)
        {
            case RUN:
                holdsPermit.set(true);
                launch.run();
                break;
            case QUEUED:
                if (call.hasResponded())
                {
                    // Already ended (a cancellation, a DELETE) - maybe before it queued, when its cleanup looked for it
                    // in the queue too early. It must hold no place there and needs no timer; its delivery closes
                    // the rest.
                    admission.remove(call);
                    break;
                }
                scheduleQueueWait(start, call, toolName, admission, queueWait);
                break;
            case FULL:
            default:
                if (call.selectNotStarted(notStartedText(toolName, admission, true, 0)))
                {
                    server.deliverLater(call);
                }
                break;
        }
        return call;
    }

    /**
     * Starts the operation of a call that holds a permit, now or later from the queue. Never throws.
     */
    private void launch(Start start, ActiveToolCall call, Object requestId, CallCapture capture, String toolName,
        Runnable releasePermit, Runnable closeExecution, AtomicBoolean launched,
        AtomicReference<ScheduledFuture<?>> queueWait)
    {
        launched.set(true);
        cancel(queueWait.get());
        try
        {
            if (call.hasResponded())
            {
                // Ended while it waited for the permit (cancelled, its session or the server gone, its deadline):
                // it never starts, and the permit goes on to the next call.
                releasePermit.run();
                closeExecution.run();
                return;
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
                return;
            }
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
            failHandoff(start, call, requestId, toolName, releasePermit, closeExecution, e);
        }
    }

    /** Ends a published call whose operation cannot be started. Never throws. */
    private void failHandoff(Start start, ActiveToolCall call, Object requestId, String toolName,
        Runnable releasePermit, Runnable closeExecution, Throwable e)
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

    /** Ends a queued call that did not get a permit in time with "not started". */
    private void scheduleQueueWait(Start start, ActiveToolCall call, String toolName, ToolAdmission admission,
        AtomicReference<ScheduledFuture<?>> queueWait)
    {
        long waitMillis = start.queueWaitMillis();
        Runnable giveUp = () -> {
            // Only a call still in the queue: one taken out of it has been launched or has ended otherwise.
            if (admission.remove(call)
                && call.selectNotStarted(notStartedText(toolName, admission, false, waitMillis)))
            {
                server.deliverLater(call);
            }
        };
        try
        {
            ScheduledFuture<?> timer = server.scheduleDeadline(giveUp, waitMillis);
            queueWait.set(timer);
            if (call.hasResponded())
            {
                // It ended while the timer was being installed; its cleanup may have looked for the timer before it
                // existed, and the timer would keep the call (and its request body) for the whole wait.
                timer.cancel(false);
            }
        }
        catch (RuntimeException | Error e)
        {
            // Without its timer the call could wait for good: answer it now instead.
            giveUp.run();
        }
    }

    /**
     * What the agent reads when its call was not started: that nothing ran, why, what EDT is busy with, and
     * what to do.
     */
    static String notStartedText(String toolName, ToolAdmission admission, boolean queueFull, long waitMillis)
    {
        String why = queueFull
            ? String.format("all %d execution slots are taken and %d more calls are already waiting", //$NON-NLS-1$
                admission.permits(), admission.queueLimit())
            : String.format("it waited %d s and none of the %d execution slots became free", //$NON-NLS-1$
                waitMillis / 1000, admission.permits());
        StringBuilder busy = new StringBuilder();
        try
        {
            InFlightToolCalls.Report report = InFlightToolCalls.report(null);
            for (InFlightToolCalls.Snapshot running : report.calls())
            {
                busy.append("\n- ").append(running.tool()); //$NON-NLS-1$
                if (running.projectName() != null)
                {
                    busy.append(" on ").append(running.projectName()); //$NON-NLS-1$
                }
                busy.append(String.format(" (running %d s)", running.elapsedMs() / 1000)); //$NON-NLS-1$
            }
            if (report.untracked() > 0)
            {
                busy.append("\n- and ").append(report.untracked()).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        catch (RuntimeException e)
        {
            // the list is a courtesy; the answer must still go out
        }
        return String.format("EDT did not start %s: %s. Nothing ran, so retrying is safe, even for a tool that " //$NON-NLS-1$
            + "writes.%n%nEDT is busy with:%s%n%nRetry in a little while, or check get_mcp_history to see " //$NON-NLS-1$
            + "whether an earlier call of yours is still running.", //$NON-NLS-1$
            toolName, why, busy.length() > 0 ? busy : "\n- (the running operations are not listed)"); //$NON-NLS-1$
    }

    private static void cancel(ScheduledFuture<?> timer)
    {
        if (timer != null)
        {
            timer.cancel(false);
        }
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
