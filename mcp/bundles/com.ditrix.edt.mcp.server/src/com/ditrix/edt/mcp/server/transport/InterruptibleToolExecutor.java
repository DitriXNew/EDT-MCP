/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.ActiveToolCall;
import com.ditrix.edt.mcp.server.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.InFlightToolCalls;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.ditrix.edt.mcp.server.utils.DaemonThreads;
import com.ditrix.edt.mcp.server.utils.Log;
import com.ditrix.edt.mcp.server.utils.Runnables;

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
 * lifecycle. The id and the tool name are read from the request the transport parsed, not from the body again.
 * A failure of the dispatch or of the handoff is answered here, the same way on every transport.
 */
public class InterruptibleToolExecutor
{
    /** The worker thread every tool call runs on. */
    public static final ThreadFactory DEFAULT_WORKER_THREADS = DaemonThreads.named("MCP-Tool-Executor"); //$NON-NLS-1$

    /**
     * What a client is told when its operation could not begin: nothing ran, and the failure is the server's own - a
     * thread, a timer or a registration it could not make - not the call's, so the same call can succeed.
     */
    public static final String NOT_RUN = String.format(java.util.Locale.ROOT, McpConstants.EDT_DID_NOT_START,
        "the tool call", "it could not make the call's thread, timer or registration") + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        + McpConstants.NOTHING_RAN_RETRY_IS_SAFE;

    /** Why a call is not started while {@link McpServer#DEFERRED_EXCHANGE_LIMIT} calls wait for their answers. */
    public static final String TOO_MANY_EARLIER_CALLS = "EDT is still answering too many earlier tool calls"; //$NON-NLS-1$

    private final McpServer server;
    private final McpProtocolHandler protocolHandler;
    private final ThreadFactory workerThreads;
    /** Delivers what is selected off a call's worker, for calls that hold no deferred exchange; {@code null} for none. */
    private final Executor ownDeliveries;

    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler)
    {
        this(server, protocolHandler, DEFAULT_WORKER_THREADS);
    }

    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler, ThreadFactory workerThreads)
    {
        this(server, protocolHandler, workerThreads, null);
    }

    /**
     * @param server the server
     * @param protocolHandler dispatches the calls
     * @param workerThreads the threads the operations run on
     * @param ownDeliveries delivers what is selected off a call's worker, for a transport whose calls hold no place
     *            among the server's deferred exchanges ({@link ActiveToolCall#deliveredOn}); {@code null} for the
     *            server's pool
     */
    public InterruptibleToolExecutor(McpServer server, McpProtocolHandler protocolHandler, ThreadFactory workerThreads,
        Executor ownDeliveries)
    {
        this.server = server;
        this.protocolHandler = protocolHandler;
        this.workerThreads = workerThreads;
        this.ownDeliveries = ownDeliveries;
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
     * @param tracked the calls of the transport endpoint, which ends them its own way when it goes away; a call
     *            it refuses (the endpoint is closing) never starts
     * @param deadlineMillis after how long a deadline response ends the wait; {@code 0} for none
     * @param admission the permits the call must take before its operation starts, waiting for one in their
     *            queue; {@code null} for a transport whose calls take none
     * @param queueWaitMillis how long the call may wait in that queue before it is answered "not started"
     * @param stillWanted asked when the queue hands the call a permit: false when nobody waits for it any more -
     *            its session was closed while it waited - and then it does not start
     */
    public record Start(ToolCallResponder responder, String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities capabilities, Object session, HeadlessLifetime.Lease execution,
        HeadlessLifetime.Lease delivery, TrackedCalls tracked, long deadlineMillis, ToolLane admission,
        long queueWaitMillis, BooleanSupplier stillWanted)
    {
        /** The same start, carrying the leases the host admitted the call with. */
        private Start withLeases(HeadlessLifetime.ToolRequest leases)
        {
            return new Start(responder, requestBody, request, startNanos, capabilities, session, leases.execution(),
                leases.delivery(), tracked, deadlineMillis, admission, queueWaitMillis, stillWanted);
        }
    }

    /**
     * Hands a {@code tools/call} over to its call: the one handoff of every transport. A draining headless host
     * admits nothing, and the request is answered with the shutdown result ({@link #refusedBeforeStart}). Otherwise the call is started
     * holding the host's execution and delivery leases; when the start fails before anything was published,
     * nothing ran: the leases are given back and the request is answered "not run" here, with a tool error result
     * as every call that did not start is.
     *
     * @param start the call, without leases: they are taken here
     * @param lifetime the headless host's lifetime, or {@code null} in the windowed IDE
     * @return true if the call took the request over; false if its responder was given the answer, on the calling
     *         thread
     * @throws IOException when the responder cannot write
     */
    public boolean handOff(Start start, HeadlessLifetime lifetime) throws IOException
    {
        JsonRpcRequest request = start.request();
        HeadlessLifetime.ToolRequest leases = lifetime == null ? null : lifetime.toolRequest();
        if (lifetime != null && leases == null)
        {
            start.responder().send(refusedBeforeStart(start, McpProtocolHandler.shuttingDownResponse(request.getId())));
            return false;
        }
        try
        {
            start(leases == null ? start : start.withLeases(leases));
            return true;
        }
        catch (RuntimeException | Error e)
        {
            // start() throws only before it published anything: nothing ran, and what was taken for the call is
            // still the caller's.
            Log.quietly("Cannot start the tool call " + request.getToolName(), e); //$NON-NLS-1$
            if (leases != null)
            {
                Runnables.inOrder(leases.execution()::close, leases.delivery()::close).run();
            }
            start.responder().send(refusedBeforeStart(start, JsonRpcResponse.toolRefusal(request.getId(), NOT_RUN)));
            if (e instanceof VirtualMachineError fatal)
            {
                throw fatal;
            }
            return false;
        }
    }

    /**
     * The answer to a call refused before {@link #start} published it: the refusal of a repeated id when another call
     * of its session still under way holds its id - any other answer under that id would be read as that call's - and
     * otherwise its own refusal. So the id is checked first, as it is once the call is published.
     *
     * @param start the refused call
     * @param refusal its own refusal
     * @return the answer
     */
    private String refusedBeforeStart(Start start, String refusal)
    {
        Object requestId = start.request().getId();
        return server.holdsToolCallId(start.session(), requestId) ? JsonRpcResponse.duplicateId(requestId) : refusal;
    }

    /**
     * Starts the call and returns; the call then owns the responder. It throws only before anything is
     * published, and then the caller still owns everything it handed over. Once the call is published it
     * never throws: a call cancelled before it arrived, repeating the id of a call still under way, refused by a
     * closing endpoint, ended while it was being published, or whose worker could not start, never runs its
     * operation, and its permit and execution lease come back here; its delivery lease comes back when its outcome
     * is delivered.
     *
     * @param start what to run and how to answer
     * @return the call
     */
    public ActiveToolCall start(Start start)
    {
        JsonRpcRequest request = start.request();
        Object requestId = request.getId();
        String toolName = request.getToolName() != null ? request.getToolName() : "unknown"; //$NON-NLS-1$
        CallCapture capture = McpCallHistory.getInstance().beginCall(request.getMethod(), toolName,
            start.requestBody(), start.startNanos());
        ActiveToolCall call = new ActiveToolCall(start.responder(), toolName, requestId, capture);
        call.deliveredOn(ownDeliveries);
        ToolLane admission = start.admission();
        call.admittedBy(admission);
        // The permit is held from its admission (or from the queue handing one on) until the operation returns;
        // a call that never held one gives none back.
        AtomicBoolean holdsPermit = new AtomicBoolean();
        Runnable releasePermit = () -> {
            if (holdsPermit.compareAndSet(true, false))
            {
                admission.release();
            }
        };
        Runnable closeExecution = Runnables.once(() -> HeadlessLifetime.Lease.release(start.execution()));
        // What a call gives back once its operation and every job it retained have ended, or once it is clear that
        // the operation will not run. A lease that fails to close must not keep the permit.
        Runnable giveBack = Runnables.inOrder(closeExecution, releasePermit);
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
        call.whenDelivered(Runnables.inOrder(() -> {
            if (!launched.get())
            {
                // Ended before its operation started - in the queue, refused, or not admitted at all: nothing
                // else will close its execution lease. It holds no permit.
                closeExecution.run();
            }
        }, () -> HeadlessLifetime.Lease.release(start.delivery())));

        if (admission != null)
        {
            // A call that takes a permit or waits for one owns its exchange until its outcome is delivered, and the
            // number of such exchanges is bounded. Past the bound the call takes nothing on: it is answered here
            // by the thread of its own request, as a request that is not a tool call is - refused as a repeated id
            // when it is one, as below: the answer under the id of a call that holds it must not depend on the room
            // left.
            if (!server.reserveDeferredExchange())
            {
                ActiveToolCall.handOver(server.holdsToolCallId(start.session(), requestId)
                    ? call.selectRefusedRequest(JsonRpcResponse.duplicateId(requestId))
                    : call.selectNotStarted(notStartedText(toolName, TOO_MANY_EARLIER_CALLS, admission)),
                    call, ActiveToolCall::deliver);
                return call;
            }
            call.whenDelivered(server::releaseDeferredExchange);
        }

        // Publication, in this order: the registry (from here a cancellation reaches the call; one that
        // arrived first is consumed and the operation never starts, and so does a call whose id another call still
        // under way holds), then the endpoint (from here its
        // close ends the call), then the deadline. Each step registers its undoing right behind it, so a call
        // that ended in between is taken out all the same. Then the call takes a permit or waits for one; only a
        // launched call becomes the interrupt target. Nothing below throws out of this method.
        try
        {
            CancellationSlots.Registration registration = server.registerToolCall(start.session(), call);
            if (registration == CancellationSlots.Registration.CANCELLED)
            {
                return refuse(call, giveBack, server::endCancelled);
            }
            if (registration == CancellationSlots.Registration.DUPLICATE)
            {
                // Refused as the bridge and the proxy refuse it; the call that holds the id goes on.
                return refuse(call, giveBack, refused -> ActiveToolCall.handOver(refused.selectRefusedRequest(
                    JsonRpcResponse.duplicateId(requestId)), refused, server::deliverLater));
            }
            call.whenDelivered(() -> server.unregisterToolCall(start.session(), call));
            if (!start.tracked().add(call))
            {
                // Its endpoint is closing: it ends as the endpoint ends its calls.
                return refuse(call, giveBack, start.tracked()::abort);
            }
            call.whenDelivered(() -> start.tracked().remove(call));
            // No deadline, no start: without it a call whose operation never returns would keep its exchange
            // and its delivery lease forever.
            scheduleDeadline(start, call, deadline);
        }
        catch (RuntimeException | Error e)
        {
            failHandoff(call, toolName, giveBack, e);
            return call;
        }
        Runnable launch = () -> launch(start, call, requestId, capture, toolName, giveBack, launched, queueWait);
        if (admission == null)
        {
            launch.run();
            return call;
        }
        ToolLane.Admit admitted;
        try
        {
            admitted = admission.admit(new ToolLane.Waiting(call, start.session(), () -> {
                // The queue hands this call the permit a finishing operation gave back.
                holdsPermit.set(true);
                if (!stillWanted(start))
                {
                    // Its session was closed while it waited - maybe before the sweep of that session could find
                    // it in the queue: it does not start, and the permit goes on.
                    server.endCancelled(call);
                }
                launch.run();
            }));
        }
        catch (RuntimeException | Error e)
        {
            failHandoff(call, toolName, giveBack, e);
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
                ActiveToolCall.handOver(call.selectNotStarted(notStartedText(toolName, String.format(
                    "all %d %s are taken and %d more calls are already waiting", //$NON-NLS-1$
                    admission.permits(), admission.slots(), admission.queueLimit()), admission)),
                    call, server::deliverLater);
                break;
        }
        return call;
    }

    /**
     * Starts the operation of a call that holds a permit, now or later from the queue. Never throws.
     */
    private void launch(Start start, ActiveToolCall call, Object requestId, CallCapture capture, String toolName,
        Runnable giveBack, AtomicBoolean launched, AtomicReference<ScheduledFuture<?>> queueWait)
    {
        launched.set(true);
        cancel(queueWait.get());
        try
        {
            if (call.hasResponded())
            {
                // Ended while it waited for the permit (cancelled, its session or the server gone, its deadline):
                // it never starts, and the permit goes on to the next call.
                giveBack.run();
                return;
            }
            if (!start.tracked().mayStart())
            {
                // Its endpoint closed first - the listener stopped, the connection went away - and is ending its
                // calls: this one must not begin its operation after that, in whatever order the close reaches it.
                // It ends as the endpoint ends its calls, and the permit goes on to the next call, which ends the
                // same way if it belongs to that endpoint.
                refuse(call, giveBack, start.tracked()::abort);
                return;
            }
            server.publishActiveToolCall(call);
            if (call.forbidsStart())
            {
                // Ended while being published (a cancellation, the endpoint closing): it does not start.
                giveBack.run();
                return;
            }
            // The operation counts as running until its worker has returned and written the result, and every
            // job it scheduled and stopped waiting for has ended: only then are the lease and the permit free.
            // Its tool counts as running only until it returns: a slot held past that is "finishing".
            ToolLane admission = start.admission();
            if (admission != null)
            {
                admission.toolStarted();
            }
            Runnable toolReturned = admission == null ? () -> { } : Runnables.once(admission::toolReturned);
            Runnable workerReleased = call.beginExecution(giveBack);
            Runnable workerDone = Runnables.once(() -> {
                toolReturned.run();
                workerReleased.run();
            });
            try
            {
                Thread worker = workerThreads.newThread(
                    () -> runOperation(start, call, requestId, capture, toolReturned, workerDone));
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
            failHandoff(call, toolName, giveBack, e);
        }
    }

    /** Asks {@link Start#stillWanted}; a check that fails leaves the call wanted. Never throws. */
    private static boolean stillWanted(Start start)
    {
        try
        {
            return start.stillWanted() == null || start.stillWanted().getAsBoolean();
        }
        catch (RuntimeException e)
        {
            Log.quietly("Cannot tell whether a waiting tool call is still wanted", e); //$NON-NLS-1$
            return true;
        }
    }

    /** Ends a published call whose operation cannot be started. Never throws. */
    private void failHandoff(ActiveToolCall call, String toolName, Runnable giveBack, Throwable e)
    {
        // The call is published and owns the exchange: nothing below may throw. The answer does not read the
        // failure, and the log line is best effort - reading it could fail as well.
        giveBack.run();
        ActiveToolCall.handOver(call.selectNotStarted(NOT_RUN), call, server::deliverLater);
        Log.quietly("Cannot start the tool worker for " + toolName, e); //$NON-NLS-1$
        // Not rethrown, not even a VirtualMachineError: the call owns the exchange now, and a throw would
        // hand it back to the transport, which would close it under the delivery.
    }

    /** Ends a queued call that did not get a permit in time with "not started". */
    private void scheduleQueueWait(Start start, ActiveToolCall call, String toolName, ToolLane admission,
        AtomicBoolean launched, AtomicReference<ScheduledFuture<?>> queueWait)
    {
        long waitMillis = start.queueWaitMillis();
        try
        {
            // The wait is over with the launch as much as with an outcome.
            arm(() -> giveUp(call, toolName, admission, String.format(
                "it waited %d s and none of the %d %s became free", //$NON-NLS-1$
                waitMillis / 1000, admission.permits(), admission.slots())),
                waitMillis, queueWait, () -> launched.get() || call.hasResponded());
        }
        catch (RuntimeException | Error e)
        {
            // Without its timer the call could wait for good: answer it now instead - it did not wait.
            giveUp(call, toolName, admission, String.format(
                "none of the %d %s is free, and its wait for one could not be timed", //$NON-NLS-1$
                admission.permits(), admission.slots()));
        }
    }

    /**
     * Answers a call that is still in the queue "not started"; one taken out of it has been launched or has ended
     * otherwise.
     */
    private void giveUp(ActiveToolCall call, String toolName, ToolLane admission, String why)
    {
        ActiveToolCall.handOver(admission.remove(call) && call.selectNotStarted(notStartedText(toolName, why, admission)),
            call, server::deliverLater);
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
     * @param admission the execution slots the call did not get; only what holds them is named
     */
    private String notStartedText(String toolName, String why, ToolLane admission)
    {
        StringBuilder busy = new StringBuilder();
        try
        {
            InFlightToolCalls.Report report = InFlightToolCalls.report(null);
            for (InFlightToolCalls.Snapshot running : report.calls())
            {
                if (running.admission() != admission)
                {
                    // It holds none of these slots - another lane's, or a call of a transport that takes none: it is
                    // not why the call did not start.
                    continue;
                }
                busy.append("\n- ").append(running.tool()); //$NON-NLS-1$
                if (running.projectName() != null)
                {
                    busy.append(" on ").append(running.projectName()); //$NON-NLS-1$
                }
                busy.append(String.format(" (running %d s)", running.elapsedMs() / 1000)); //$NON-NLS-1$
            }
            // A call past the registry's cap is not listed, so its tool is unknown: it is counted where a call of
            // an unknown tool is admitted.
            if (report.untracked() > 0 && isExecutionLane(admission))
            {
                busy.append("\n- and ").append(report.untracked()).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            // A slot is held until the tool has returned, its result is written and every job it scheduled has
            // ended; an operation past its tool is not in the list above, but it is why a slot is not free.
            int finishing = admission.finishing();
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
        // The call history is not offered to a call refused by the very slots it waits for itself.
        String whatToDo = server.laneFor(GetMcpHistoryTool.NAME) == admission
            ? String.format("The %s are taken by other calls of the same tools. %s", admission.slots(), //$NON-NLS-1$
                McpConstants.RETRY_SAME_CALL_LATER)
            : String.format("%s To see whether an earlier call of yours is still running, check %s.", //$NON-NLS-1$
                McpConstants.RETRY_SAME_CALL_LATER, GetMcpHistoryTool.NAME);
        return String.format(McpConstants.EDT_DID_NOT_START + " %s%n%nEDT is busy with:%s%n%n%s%s", //$NON-NLS-1$
            tool, why, McpConstants.NOTHING_RAN_RETRY_IS_SAFE, busy.length() > 0 ? busy : "\n- (the running operations are not listed)", //$NON-NLS-1$
            whatToDo, isExecutionLane(admission) ? WAY_OUT : ""); //$NON-NLS-1$
    }

    /** @return whether these are the execution slots: those of every tool that has no lane of its own */
    private boolean isExecutionLane(ToolLane admission)
    {
        return server.laneFor(null) == admission;
    }

    /**
     * What a call refused by the execution slots is told about the tools that inspect or end the work holding
     * them: they are admitted apart and still answer.
     */
    private static final String WAY_OUT = String.format(" These tools have slots of their own and still answer: %s.", //$NON-NLS-1$
        String.join(", ", new TreeSet<>(McpServer.CONTROL_TOOLS))); //$NON-NLS-1$

    /** How much of a tool name a "not started" answer quotes back. */
    private static final int MAX_QUOTED_TOOL_NAME = 100;

    private static void cancel(ScheduledFuture<?> timer)
    {
        if (timer != null)
        {
            timer.cancel(false);
        }
    }

    /** Ends a call that will not run: gives back what was taken for it, then ends it with {@code end}. */
    private static ActiveToolCall refuse(ActiveToolCall call, Runnable giveBack, Consumer<ActiveToolCall> end)
    {
        giveBack.run();
        end.accept(call);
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
            // Delivered off the timer thread: one slow client must not delay the other deadlines.
            if (ActiveToolCall.handOver(call.selectTimeout(seconds), call, server::deliverLater))
            {
                Activator.logInfo("Tool call " + call.getToolName() + " outlived its " + seconds //$NON-NLS-1$ //$NON-NLS-2$
                    + " s response deadline; the operation may still be running"); //$NON-NLS-1$
            }
        }, start.deadlineMillis(), deadline, call::hasResponded);
    }

    private void runOperation(Start start, ActiveToolCall call, Object requestId, CallCapture capture,
        Runnable toolReturned, Runnable workerDone)
    {
        Throwable failure = null;
        try
        {
            if (call.forbidsStart())
            {
                // Cancelled, or its endpoint closed, between the handoff's last check and this thread starting:
                // nobody waits for it, so the operation is not begun.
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
                response = JsonRpcResponse.executionFailed(requestId, e);
                Log.quietly("Tool execution failed: " + call.getToolName(), e); //$NON-NLS-1$
            }
            finally
            {
                server.unbindToolCall();
                toolReturned.run();
            }
            ActiveToolCall.handOver(call.select(Outcome.RESULT, response), call, ActiveToolCall::deliver);
        }
        finally
        {
            // Only now, with the operation returned and its result written: a slow reader then holds a slot of the
            // call's admission, not a thread outside any bound.
            workerDone.run();
        }
        if (failure instanceof VirtualMachineError fatal)
        {
            throw fatal;
        }
    }

}
