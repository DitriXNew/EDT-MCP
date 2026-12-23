/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.CancellationSlots;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.execution.ToolLane;
import com.ditrix.edt.mcp.server.execution.TrackedCalls;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall.Outcome;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpSession;
import com.ditrix.edt.mcp.server.dispatch.ToolInvocation;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.host.DaemonThreads;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.Runnables;
import com.ditrix.edt.mcp.server.utils.CurrentSession;

/**
 * Starts a {@code tools/call} on its own worker thread and returns at once; the call's
 * {@link ActiveToolCall} then decides how it ends. Whoever wins that decision - the worker with the
 * result, a client cancellation, a UI signal ({@link ServerRuntime#interruptToolCall}), a deadline, the
 * transport going away - delivers it. What the call was published to is taken back by the call itself: at
 * the selection of its outcome ({@link ActiveToolCall#whenSelected}) or after its delivery
 * ({@link ActiveToolCall#whenDelivered}); each step that publishes the call registers its undoing right
 * behind it, and it runs even when the call ended in between. No
 * transport thread waits for the operation. The EDT operation itself is never cancelled here: after an
 * interrupt it keeps running, subject to EDT/platform cancellation, and its result is attached to the
 * call's history row.
 *
 * <p>Extracted from {@code ServerRuntime} so the transport's interruption concern is isolated from socket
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

    /** Why a call is not started while the maximum number of calls wait for their answers. */
    public static final String TOO_MANY_EARLIER_CALLS = "EDT is still answering too many earlier tool calls"; //$NON-NLS-1$

    private final ServerRuntime server;
    private final BusyToolReply busy;
    private final McpProtocolHandler protocolHandler;
    private final ThreadFactory workerThreads;
    /** Delivers what is selected off a call's worker, for calls that hold no deferred exchange; {@code null} for none. */
    private final Executor ownDeliveries;

    public InterruptibleToolExecutor(ServerRuntime server, McpProtocolHandler protocolHandler)
    {
        this(server, protocolHandler, DEFAULT_WORKER_THREADS);
    }

    public InterruptibleToolExecutor(ServerRuntime server, McpProtocolHandler protocolHandler, ThreadFactory workerThreads)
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
    public InterruptibleToolExecutor(ServerRuntime server, McpProtocolHandler protocolHandler, ThreadFactory workerThreads,
        Executor ownDeliveries)
    {
        this.server = server;
        this.busy = new BusyToolReply(server);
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
     * admits nothing, and the request is answered with the shutdown result ({@link #refusedBeforeStart}). Otherwise
     * the call is started holding the host's execution and delivery leases; when the start fails before anything was
     * published, nothing ran: the leases are given back and the request is answered "not run" here, with a tool
     * error result as every call that did not start is.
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
            start.responder().send(refusedBeforeStart(start, ToolInvocation.shuttingDownResponse(request.getId())));
            return false;
        }
        try
        {
            start(leases == null ? start : start.withLeases(leases));
            return true;
        }
        catch (RuntimeException | Error e) // NOSONAR nothing was published, so the call's leases are given back before reporting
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
        return server.holdsToolCallId(start.session(), requestId) ? JsonRpcErrors.duplicateId(requestId) : refusal;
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
        return new CallAdmission(start).publish();
    }

    /** One call's registration, timers and permit, from publication through worker handoff. */
    private final class CallAdmission
    {
        private final Start start;
        /** The client the handing-off thread serves; the operation runs for it on a thread of its own. */
        private final McpSession client = CurrentSession.get();
        private final Object requestId;
        private final String toolName;
        private final CallCapture capture;
        private final ActiveToolCall call;
        private final ToolLane admission;
        private final Runnable giveBack;
        private final AtomicBoolean holdsPermit = new AtomicBoolean();
        private final AtomicBoolean launched = new AtomicBoolean();
        private final AtomicReference<ScheduledFuture<?>> deadline = new AtomicReference<>();
        private final AtomicReference<ScheduledFuture<?>> queueWait = new AtomicReference<>();

        CallAdmission(Start start)
        {
            this.start = start;
            JsonRpcRequest request = start.request();
            requestId = request.getId();
            toolName = request.getToolName() != null ? request.getToolName() : "unknown"; //$NON-NLS-1$
            capture = McpCallHistory.getInstance().beginCall(request.getMethod(), toolName,
                start.requestBody(), start.startNanos());
            call = new ActiveToolCall(start.responder(), toolName, requestId, capture);
            call.deliveredOn(ownDeliveries);
            admission = start.admission();
            call.admittedBy(admission);
            // The permit is held from its admission (or from the queue handing one on) until the operation returns;
            // a call that never held one gives none back.
            Runnable releasePermit = () -> {
                if (holdsPermit.compareAndSet(true, false))
                {
                    admission.release();
                }
            };
            Runnable closeExecution = Runnables.once(() -> HeadlessLifetime.Lease.release(start.execution()));
            // What a call gives back once its operation and every job it retained have ended, or once it is clear that
            // the operation will not run. A lease that fails to close must not keep the permit.
            giveBack = Runnables.inOrder(closeExecution, releasePermit);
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
        }

        private ActiveToolCall publish()
        {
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
                        ? call.selectRefusedRequest(JsonRpcErrors.duplicateId(requestId))
                        : call.selectNotStarted(busy.notStartedText(toolName, TOO_MANY_EARLIER_CALLS, admission)),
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
                        JsonRpcErrors.duplicateId(requestId)), refused, server::deliverLater));
                }
                call.whenDelivered(() -> server.unregisterToolCall(start.session(), call));
                if (!start.tracked().add(call, start.session()))
                {
                    // Its endpoint is closing: it ends as the endpoint ends its calls.
                    return refuse(call, giveBack, start.tracked()::abort);
                }
                call.whenDelivered(() -> start.tracked().remove(call));
                // No deadline, no start: without it a call whose operation never returns would keep its exchange
                // and its delivery lease forever.
                scheduleDeadline(start, call, deadline);
                if (start.responder() instanceof StatelessResponse response)
                {
                    response.watch(call, server);
                }
            }
            catch (RuntimeException | Error e) // NOSONAR the call must still be answered and its leases given back
            {
                failHandoff(call, toolName, giveBack, e);
                return call;
            }
            return admit();
        }

        private ActiveToolCall admit()
        {
            if (admission == null)
            {
                launch();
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
                    launch();
                }));
            }
            catch (RuntimeException | Error e) // NOSONAR the call must still be answered and its leases given back
            {
                failHandoff(call, toolName, giveBack, e);
                return call;
            }
            switch (admitted)
            {
                case RUN:
                    holdsPermit.set(true);
                    launch();
                    break;
                case QUEUED:
                    // Its place in the queue goes with its outcome - at once, when it has one already.
                    call.whenSelected(() -> admission.remove(call));
                    if (!call.hasResponded())
                    {
                        scheduleQueueWait();
                    }
                    break;
                case FULL:
                default:
                    ActiveToolCall.handOver(call.selectNotStarted(busy.notStartedText(toolName, String.format(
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
        private void launch()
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
                startWorker();
            }
            catch (RuntimeException | Error e) // NOSONAR the call must still be answered and its leases given back
            {
                failHandoff(call, toolName, giveBack, e);
            }
        }

        private void startWorker()
        {
            // The operation counts as running until its worker has returned and written the result, and every
            // job it scheduled and stopped waiting for has ended: only then are the lease and the permit free.
            // Its tool counts as running only until it returns: a slot held past that is "finishing".
            ToolLane lane = start.admission();
            if (lane != null)
            {
                lane.toolStarted();
            }
            Runnable toolReturned = lane == null ? () -> { } : Runnables.once(lane::toolReturned);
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
            catch (RuntimeException | Error e) // NOSONAR end the execution as its worker would have, then rethrow
            {
                // No worker will end this execution: end it here, the way the worker would have, so that
                // nothing stays open on the call.
                workerDone.run();
                throw e;
            }
        }

        /** Ends a queued call that did not get a permit in time with "not started". */
        private void scheduleQueueWait()
        {
            long waitMillis = start.queueWaitMillis();
            try
            {
                // The wait is over with the launch as much as with an outcome.
                arm(() -> giveUp(String.format(
                    "it waited %d s and none of the %d %s became free", //$NON-NLS-1$
                    waitMillis / 1000, admission.permits(), admission.slots())),
                    waitMillis, queueWait, () -> launched.get() || call.hasResponded());
            }
            catch (RuntimeException | Error e) // NOSONAR without its timer the call is answered at once instead of waiting forever
            {
                // Without its timer the call could wait for good: answer it now instead - it did not wait.
                giveUp(String.format(
                    "none of the %d %s is free, and its wait for one could not be timed", //$NON-NLS-1$
                    admission.permits(), admission.slots()));
            }
        }

        /**
         * Answers a call that is still in the queue "not started"; one taken out of it has been launched or has ended
         * otherwise.
         */
        private void giveUp(String why)
        {
            ActiveToolCall.handOver(admission.remove(call) && call.selectNotStarted(busy.notStartedText(toolName, why, admission)),
                call, server::deliverLater);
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
                    Log.info("Tool call " + call.getToolName() + " outlived its " + seconds //$NON-NLS-1$ //$NON-NLS-2$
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
                try (var bound = CurrentSession.bind(client))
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
                    response = JsonRpcErrors.executionFailed(requestId, e, text -> LocationScrubber.scrubCurrent(text,
                        LocationScrubber.stringsOf(start.request() != null ? start.request().getArguments() : null)));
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
}
