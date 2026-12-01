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
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.ActiveToolCall;
import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.InFlightToolCalls;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;

/**
 * Starts a {@code tools/call} on its own worker thread and returns at once; the call's
 * {@link ActiveToolCall} then decides how it ends. Whoever wins that decision - the worker with the
 * result, a client cancellation, a UI signal ({@link McpServer#interruptToolCall}), a deadline, the
 * transport going away - delivers it. What the call was published to is taken back by the call itself: at
 * the selection of its outcome ({@link ActiveToolCall#whenSelected}) or after its delivery
 * ({@link ActiveToolCall#whenDelivered}); each step that publishes the call registers its undoing right
 * behind it, and it runs even when the call ended in between. No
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

    /**
     * What a client is told when its operation failed after it began: it may have changed something, so the
     * answer must not invite a blind retry. The one text for this on every transport.
     */
    public static final String OUTCOME_UNKNOWN =
        "EDT tool execution failed; its outcome may be unknown. Inspect EDT before retrying."; //$NON-NLS-1$

    /** What a client is told when its operation could not begin: nothing ran, so a retry is safe. */
    public static final String NOT_RUN = "EDT could not start the tool call; it did not run. Retry it."; //$NON-NLS-1$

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
     * @param execution the execution lease, closed when the operation has returned, its result is written and
     *            every job it scheduled has ended; {@code null} without a headless lifetime
     * @param delivery the delivery lease, closed after the outcome was delivered; may be {@code null}
     * @param releasePermit gives the transport's execution permit back; runs once, together with the close of
     *            {@code execution}, or when the operation never starts
     * @param tracked the calls of the transport endpoint, which ends them when it goes away; a call it
     *            refuses (the endpoint is closing) never starts
     * @param errorResponse wraps a failure into the response the client gets, under the request's id. The
     *            failure it is handed carries the text to send as its message - {@link #OUTCOME_UNKNOWN} for a
     *            failure of the dispatch, {@link #NOT_RUN} for one of the handoff - and the original as its
     *            cause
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
        Runnable closeExecution = ActiveToolCall.once(() -> close(start.execution()));
        AtomicBoolean launched = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> deadline = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> queueWait = new AtomicReference<>();
        // With its outcome the call stops being the interrupt target and needs no timer - whichever path
        // selected it, and on that path's thread.
        call.whenSelected(() -> {
            server.clearActiveToolCall(call);
            cancel(deadline.get());
            cancel(queueWait.get());
        });
        call.whenDelivered(() -> {
            if (!launched.get())
            {
                // Ended before its operation started - in the queue, refused, or not admitted at all: nothing
                // else will close its execution lease. It holds no permit.
                closeExecution.run();
            }
            close(start.delivery());
        });

        if (admission != null)
        {
            // A call that takes a permit or waits for one owns its exchange until its outcome is delivered, and the
            // number of such exchanges is bounded. Past the bound the call takes nothing on: it is answered here
            // by the thread of its own request, as a request that is not a tool call is.
            if (!server.reserveDeferredExchange())
            {
                if (call.selectNotStarted(
                    notStartedText(toolName, "EDT is still answering too many earlier tool calls", admission))) //$NON-NLS-1$
                {
                    call.deliver();
                }
                return call;
            }
            call.whenDelivered(server::releaseDeferredExchange);
        }

        // Publication, in this order: the registry (from here a cancellation reaches the call; one that
        // arrived first is consumed and the operation never starts), then the endpoint (from here its
        // close ends the call), then the deadline. Each step registers its undoing right behind it, so a call
        // that ended in between is taken out all the same. Then the call takes a permit or waits for one; only a
        // launched call becomes the interrupt target. Nothing below throws out of this method.
        try
        {
            if (!server.registerToolCall(start.session(), call))
            {
                return refuse(call, Outcome.CANCELLED, releasePermit, closeExecution);
            }
            call.whenDelivered(() -> server.unregisterToolCall(start.session(), call));
            if (!start.tracked().add(call))
            {
                return refuse(call, Outcome.ABORTED, releasePermit, closeExecution);
            }
            call.whenDelivered(() -> start.tracked().remove(call));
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
                // Its place in the queue goes with its outcome - at once, when it has one already.
                call.whenSelected(() -> admission.remove(call));
                if (!call.hasResponded())
                {
                    scheduleQueueWait(start, call, toolName, admission, launched, queueWait);
                }
                break;
            case FULL:
            default:
                if (call.selectNotStarted(notStartedText(toolName, String.format(
                    "all %d %s are taken and %d more calls are already waiting", //$NON-NLS-1$
                    admission.permits(), admission.slots(), admission.queueLimit()), admission)))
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
            if (!start.tracked().mayStart())
            {
                // Its endpoint closed first - the listener stopped, the connection went away - and is ending its
                // calls: this one must not begin its operation after that, in whatever order the close reaches it.
                // The permit goes on to the next call, which ends the same way if it belongs to that endpoint.
                server.endToolCall(call, Outcome.ABORTED);
                releasePermit.run();
                closeExecution.run();
                return;
            }
            server.publishActiveToolCall(call);
            Outcome ended = call.getOutcome();
            if (ended == Outcome.CANCELLED || ended == Outcome.ABORTED)
            {
                // Ended while being published (a cancellation, the endpoint closing): it does not start. A UI
                // signal is not such an end: it told the client the operation goes on, so it starts.
                releasePermit.run();
                closeExecution.run();
                return;
            }
            // The operation counts as running until its worker has returned and written the result, and every
            // job it scheduled and stopped waiting for has ended: only then are the lease and the permit free.
            Runnable workerDone = call.beginExecution(() -> {
                closeExecution.run();
                releasePermit.run();
            });
            try
            {
                Thread worker = workerThreads.newThread(
                    () -> runOperation(start, call, requestId, capture, workerDone));
                if (worker == null)
                {
                    throw new IllegalStateException("The tool worker thread factory returned no thread"); //$NON-NLS-1$
                }
                worker.start();
            }
            catch (RuntimeException | Error e)
            {
                // No worker will end this execution: end it here, the way the worker would have, so that
                // nothing stays open on the call.
                workerDone.run();
                throw e;
            }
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
            new IllegalStateException(NOT_RUN, e))))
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
        AtomicBoolean launched, AtomicReference<ScheduledFuture<?>> queueWait)
    {
        long waitMillis = start.queueWaitMillis();
        Runnable giveUp = () -> {
            // Only a call still in the queue: one taken out of it has been launched or has ended otherwise.
            if (admission.remove(call) && call.selectNotStarted(notStartedText(toolName, String.format(
                "it waited %d s and none of the %d %s became free", //$NON-NLS-1$
                waitMillis / 1000, admission.permits(), admission.slots()), admission)))
            {
                server.deliverLater(call);
            }
        };
        try
        {
            // The wait is over with the launch as much as with an outcome.
            arm(giveUp, waitMillis, queueWait, () -> launched.get() || call.hasResponded());
        }
        catch (RuntimeException | Error e)
        {
            // Without its timer the call could wait for good: answer it now instead.
            giveUp.run();
        }
    }

    /**
     * Installs a timer and publishes its handle, then drops the timer again if it is {@code stale} already.
     * Whatever makes a timer stale cancels it through the handle, but may have looked for the handle before
     * it was there - and an unneeded timer keeps its call, request body and all, until it fires. Throws when
     * the timer cannot be installed; what that means for the call is the caller's.
     *
     * @param task what the timer runs
     * @param delayMillis after how long
     * @param handle where the timer's handle is published
     * @param stale whether the timer is not needed any more
     */
    private void arm(Runnable task, long delayMillis, AtomicReference<ScheduledFuture<?>> handle,
        BooleanSupplier stale)
    {
        ScheduledFuture<?> timer = server.scheduleDeadline(task, delayMillis);
        handle.set(timer);
        if (stale.getAsBoolean())
        {
            timer.cancel(false);
        }
    }

    /**
     * What the agent reads when its call was not started: that nothing ran, why, what EDT is busy with, and
     * what to do.
     *
     * @param toolName the tool as the client named it; quoted back shortened, so the answer stays small whatever
     *            the client sent
     * @param why why the call did not start
     * @param admission the execution slots the call did not get
     */
    static String notStartedText(String toolName, String why, ToolAdmission admission)
    {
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
            // A slot is held until the tool has returned, its result is written and every job it scheduled has
            // ended; an operation past its tool is not in the list above, but it is why a slot is not free.
            int finishing = admission.permits() - admission.availablePermits() - report.calls().size()
                - report.untracked();
            if (finishing > 0)
            {
                busy.append(String.format("\n- and %d earlier operation%s whose tool has returned and that %s " //$NON-NLS-1$
                    + "still finishing: writing the result, or running a background job", //$NON-NLS-1$
                    finishing, finishing == 1 ? "" : "s", finishing == 1 ? "is" : "are")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
        }
        catch (RuntimeException e)
        {
            // the list is a courtesy; the answer must still go out
        }
        String tool = toolName.length() <= MAX_QUOTED_TOOL_NAME ? toolName
            : toolName.substring(0, MAX_QUOTED_TOOL_NAME) + "..."; //$NON-NLS-1$
        return String.format("EDT did not start %s: %s. Nothing ran, so retrying is safe, even for a tool that " //$NON-NLS-1$
            + "writes.%n%nEDT is busy with:%s%n%nRetry in a little while, or check get_mcp_history to see " //$NON-NLS-1$
            + "whether an earlier call of yours is still running.", //$NON-NLS-1$
            tool, why, busy.length() > 0 ? busy : "\n- (the running operations are not listed)"); //$NON-NLS-1$
    }

    /** How much of a tool name a "not started" answer quotes back. */
    private static final int MAX_QUOTED_TOOL_NAME = 100;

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
        server.endToolCall(call, outcome);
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
        arm(() -> {
            if (call.selectTimeout(seconds))
            {
                Activator.logInfo("Tool call " + call.getToolName() + " outlived its " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                    + " s response deadline; the operation may still be running"); //$NON-NLS-1$
                // Off the timer thread: one slow client must not delay the other deadlines.
                server.deliverLater(call);
            }
        }, start.deadlineMillis(), deadline, call::hasResponded);
    }

    private void runOperation(Start start, ActiveToolCall call, Object requestId, CallCapture capture,
        Runnable workerDone)
    {
        Throwable failure = null;
        try
        {
            Outcome ended = call.getOutcome();
            if (ended == Outcome.CANCELLED || ended == Outcome.ABORTED)
            {
                // Cancelled, or its endpoint closed, between the handoff's last check and this thread starting:
                // nobody waits for it, so the operation is not begun. (A UI signal still lets it run - "continue
                // in the background" is what the user asked for.)
                return;
            }
            String response;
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
                response = errorResponse(start, requestId, new IllegalStateException(afterDispatch(e), e));
            }
            finally
            {
                server.unbindToolCall();
            }
            if (call.select(Outcome.RESULT, response))
            {
                call.deliver();
            }
        }
        finally
        {
            // Only now, with the operation returned and its result written: a slow reader then holds one of the
            // eight slots, not a thread outside any bound.
            workerDone.run();
        }
        if (failure instanceof VirtualMachineError fatal)
        {
            throw fatal;
        }
    }

    /** {@link #OUTCOME_UNKNOWN}, with the failure's own message when it has one that can be read. */
    private static String afterDispatch(Throwable failure)
    {
        String cause;
        try
        {
            cause = failure.getMessage();
        }
        catch (RuntimeException e)
        {
            cause = null;
        }
        return cause == null || cause.isBlank() ? OUTCOME_UNKNOWN : OUTCOME_UNKNOWN + " Cause: " + cause; //$NON-NLS-1$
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
            // Its cause is not inspected again here: it may be what broke the mapper.
            return JsonUtils.buildJsonRpcError(McpConstants.ERROR_INTERNAL, failure.getMessage(), requestId);
        }
    }

    private static void close(HeadlessLifetime.Lease lease)
    {
        if (lease != null)
        {
            lease.close();
        }
    }
}
