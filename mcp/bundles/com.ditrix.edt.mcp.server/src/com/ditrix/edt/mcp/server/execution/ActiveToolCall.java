/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.execution;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.Runnables;

/**
 * One tool call as the transport sees it: the single decision of how it ends, and the delivery of
 * that decision. The EDT operation behind it may outlive the decision and keep running in the
 * background.
 *
 * <p>Several paths can end a call - the tool's result, a UI signal, a client cancellation, a deadline,
 * the transport going away, a worker that could not start. Each of them first {@link #select selects} an
 * {@link Outcome}; exactly one selection wins. Selection performs no I/O: it records the history row
 * and nothing else, so it is safe on a dispatch thread, under a lock, or on the UI thread. The winner
 * then calls {@link #deliver}, which writes (or closes) the transport exactly once, on whatever thread
 * the winner chose. A losing path does nothing.
 *
 * <p>"Selected" ({@link #hasResponded}) and "delivered" ({@link #isResponseDelivered}) are kept apart: a
 * selected response may still be in flight, or its write may fail. Each of the two moments has its own
 * hook. What the call was published to while it could still be ended - the interrupt target, a queue, a
 * timer - is taken back {@link #whenSelected at selection}, by whichever path wins and on its thread; what
 * must outlast the write - its registration, its delivery lease - is given back
 * {@link #whenDelivered after delivery}. No path that ends a call retires anything by hand.
 */
public class ActiveToolCall
{
    /** How a call ended. Only the first selection counts. */
    public enum Outcome
    {
        /** The operation returned and its response (or error) is sent. */
        RESULT(false),
        /** A UI signal handed control back to the agent while the operation keeps running. */
        SIGNAL(true),
        /** The client cancelled; MCP forbids a response. */
        CANCELLED(true),
        /** The call outlived the transport's deadline; an error result says the outcome is unknown. */
        TIMED_OUT(true),
        /**
         * The transport endpoint went away - before the call could start, or while it ran - and ended it the
         * endpoint's way: a stopping HTTP listener answers with a tool error result saying whether the operation had
         * begun ({@link ActiveToolCall#selectAborted}); a closing IPC connection sends nothing: nobody is left to tell
         * ({@link ActiveToolCall#selectAbortedSilently}).
         */
        ABORTED(true),
        /**
         * The call's operation never began - it waited too long for an execution permit, the wait queue was full,
         * or its worker could not be started; a tool error result says it was not started, so retrying is safe. A
         * request that repeated the id of a call still under way never became a call: the JSON-RPC error that refuses
         * it is sent instead ({@link ActiveToolCall#selectRefusedRequest}).
         */
        NOT_STARTED(false);

        private final boolean interrupted;

        Outcome(boolean interrupted)
        {
            this.interrupted = interrupted;
        }

        /**
         * @return whether the history row of this outcome is marked interrupted: the client got no
         *         result of the operation
         */
        public boolean isInterrupted()
        {
            return interrupted;
        }
    }

    private record Selection(Outcome outcome, String response) { }

    private final ToolCallResponder responder;
    private final String toolName;
    private final Object requestId;
    private final long startTime;
    private final CallCapture historyCapture;
    private final AtomicReference<UserSignal> userSignal = new AtomicReference<>();
    /** The winning outcome together with what it sends; set once. */
    private final AtomicReference<Selection> selection = new AtomicReference<>();
    private final AtomicBoolean delivering = new AtomicBoolean();
    /** Set once a response was actually written to the transport; read without any lock. */
    private volatile boolean delivered;
    /** What the call is taken out of as soon as its outcome is selected. */
    private final Moment atSelection = new Moment();
    /** What is given back once the outcome was delivered, or turned out to be undeliverable. */
    private final Moment atDelivery = new Moment();
    /** How many still run for this call: its worker, and each job that worker scheduled and that has not ended. */
    private final AtomicInteger running = new AtomicInteger();
    /** Runs when {@link #running} returns to zero; set before the worker starts. */
    private final AtomicReference<Runnable> executionEnded = new AtomicReference<>();
    /** Makes {@link #beginExecution} and the choice of the answer in {@link #selectAborted} one order. */
    private final Object beginLock = new Object();
    /** Where an outcome selected off the call's worker is delivered; {@code null} for the server's pool. */
    private final AtomicReference<Executor> ownDelivery = new AtomicReference<>();
    /** Whether {@link #beginExecution} was called; guarded by {@link #beginLock}. */
    private boolean begun;
    /** The execution slots the call takes; {@code null} for a call of a transport that takes none. */
    private final AtomicReference<ToolLane> admission = new AtomicReference<>();

    /**
     * Actions that wait for a moment in the call's life and run once it has come - or at once, when it already
     * has. Whoever publishes the call somewhere registers how to take it out again right after publishing it,
     * and need not ask whether the call ended in between: the action runs either way, exactly once.
     */
    private static final class Moment
    {
        private final ConcurrentLinkedDeque<Runnable> actions = new ConcurrentLinkedDeque<>();
        private volatile boolean reached;

        void then(Runnable action)
        {
            actions.addFirst(action);
            if (reached)
            {
                run();
            }
        }

        void reach()
        {
            reached = true;
            run();
        }

        /** Latest first, like an unwinding: what was published last is taken back first. */
        private void run()
        {
            for (Runnable action = actions.pollFirst(); action != null; action = actions.pollFirst())
            {
                try
                {
                    action.run();
                }
                catch (RuntimeException | Error e) // NOSONAR the remaining actions must still run
                {
                    Log.quietly("A tool call's cleanup step failed", e); //$NON-NLS-1$
                }
            }
        }
    }

    /** Queues a signal only for this invocation. */
    public void setUserSignal(UserSignal signal) { userSignal.set(signal); }

    /** Consumes this invocation's signal exactly once. */
    public UserSignal consumeUserSignal() { return userSignal.getAndSet(null); }

    /**
     * Creates a new active tool call.
     *
     * @param responder writes the outcome; owned by the call
     * @param toolName the tool being executed
     * @param requestId the JSON-RPC request ID
     * @param historyCapture the call's history row, or {@code null} for none
     */
    public ActiveToolCall(ToolCallResponder responder, String toolName, Object requestId, CallCapture historyCapture)
    {
        this.responder = responder;
        this.toolName = toolName;
        this.requestId = requestId;
        this.startTime = System.currentTimeMillis();
        this.historyCapture = historyCapture;
    }

    /**
     * Names the execution slots the call takes. Set before the call is published, once.
     *
     * @param slots the slots, or {@code null} for a transport whose calls take none
     */
    public void admittedBy(ToolLane slots)
    {
        admission.set(slots);
    }

    /** @return the execution slots the call takes, or {@code null} for a call of a transport that takes none */
    public ToolLane getAdmission()
    {
        return admission.get();
    }

    /**
     * Registers what takes the call out of something it was published to - the interrupt target, a queue, a
     * timer - as soon as an outcome is selected. Runs on the thread whose selection wins, inside
     * {@link #select}; at once, on the calling thread, when an outcome is already selected. It must not block
     * or do I/O: a selection happens on dispatch threads, on the UI thread and under the server's lock.
     *
     * @param retire the action; runs exactly once
     */
    public void whenSelected(Runnable retire)
    {
        atSelection.then(retire);
    }

    /**
     * Registers what is given back once the selected outcome was delivered, or could not be: the call's
     * registration, its place at the transport endpoint, its delivery lease. Runs on the delivering thread;
     * at once, on the calling thread, when the delivery is already over. It must not block.
     *
     * @param cleanup the action; runs exactly once
     */
    public void whenDelivered(Runnable cleanup)
    {
        atDelivery.then(cleanup);
    }

    /**
     * Marks the start of the call's execution, which its worker holds open until it has returned and written
     * its result.
     *
     * @param ended runs once, when the worker and every job retained through {@link #retainExecution} have
     *            finished: what gives the execution permit and the execution lease back. It must not block
     * @return ends the worker's own hold; idempotent
     */
    public Runnable beginExecution(Runnable ended)
    {
        synchronized (beginLock)
        {
            begun = true;
        }
        executionEnded.set(ended);
        running.set(1);
        return releaseOnce();
    }

    /**
     * Keeps the call's execution open for work that may outlive its worker: a job the operation scheduled and
     * may stop waiting for. The operation counts as running - its permit and its execution lease stay taken -
     * until that work has ended as well.
     *
     * @return ends the hold; idempotent. A no-op when the call is not executing: there is nothing to keep
     */
    public Runnable retainExecution()
    {
        int holds;
        do
        {
            holds = running.get();
            if (holds == 0)
            {
                return () -> { };
            }
        }
        while (!running.compareAndSet(holds, holds + 1));
        return releaseOnce();
    }

    private Runnable releaseOnce()
    {
        return Runnables.once(() -> {
            if (running.decrementAndGet() == 0)
            {
                Runnable ended = executionEnded.get();
                if (ended != null)
                {
                    ended.run();
                }
            }
        });
    }

    /**
     * Names the executor that delivers an outcome selected off the call's worker, for a transport whose calls
     * hold no place among the server's deferred exchanges and so must not take a thread of its pool. Set before
     * the call is published, once.
     *
     * @param delivery the executor
     */
    public void deliveredOn(Executor delivery)
    {
        this.ownDelivery.set(delivery);
    }

    /** @return the executor named by {@link #deliveredOn(Executor)}, or {@code null} for the server's pool */
    public Executor deliveredOn()
    {
        return ownDelivery.get();
    }

    /**
     * Selects how this call ends, if nothing was selected yet, records the call's one history row and runs
     * what was registered with {@link #whenSelected}. Performs no I/O: the caller that wins delivers with
     * {@link #deliver}. Called directly only for an outcome no {@code select...} method names: the worker's
     * {@link Outcome#RESULT} and a cancellation ({@code ServerRuntime.endCancelled}).
     *
     * @param selected the outcome
     * @param response what the outcome sends, or {@code null} to send nothing
     * @return true if this selection won
     */
    public boolean select(Outcome selected, String response)
    {
        return select(selected, response, true);
    }

    /**
     * Selects {@link Outcome#NOT_STARTED} for a request refused before it became a call - one that repeats the id of
     * a call still under way - with the JSON-RPC error that answers it, and records no history row: the row under that
     * id is the one of the call that holds it.
     *
     * @param error the JSON-RPC error message
     * @return true if this selection won
     */
    public boolean selectRefusedRequest(String error)
    {
        return selection.get() == null && select(Outcome.NOT_STARTED, error, false);
    }

    private boolean select(Outcome selected, String response, boolean recorded)
    {
        if (!selection.compareAndSet(null, new Selection(selected, response)))
        {
            return false;
        }
        try
        {
            if (recorded)
            {
                recordResponse(response, selected.isInterrupted());
            }
        }
        catch (RuntimeException | Error e) // NOSONAR the selection has won: its caller must still learn it and deliver
        {
            Log.quietly("Cannot record the outcome of tool " + toolName + " in the call history", e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            atSelection.reach();
        }
        return true;
    }

    /**
     * Selects {@link Outcome#SIGNAL} with the response that hands control back to the agent.
     *
     * @param signal the user signal
     * @return true if the signal won
     */
    public boolean selectSignal(UserSignal signal)
    {
        return selection.get() == null && select(Outcome.SIGNAL, buildSignalResponse(signal));
    }

    /**
     * Selects {@link Outcome#TIMED_OUT} with an error result saying the outcome is unknown.
     *
     * @param seconds the deadline that passed
     * @return true if the deadline won
     */
    public boolean selectTimeout(long seconds)
    {
        return selection.get() == null && select(Outcome.TIMED_OUT, buildTimeoutResponse(seconds));
    }

    /**
     * Selects {@link Outcome#ABORTED} for a call whose HTTP listener stopped, or closed before the call could
     * start, with a tool error result that says whether its operation had begun: "not started" when it
     * had not, and "outcome unknown" when it had. The choice and the selection are one step against
     * {@link #beginExecution}: an execution that begins after it finds the call ended before its operation runs,
     * so a call told "not started" never runs.
     *
     * @return true if this selection won
     */
    public boolean selectAborted()
    {
        synchronized (beginLock)
        {
            return selection.get() == null && select(Outcome.ABORTED, begun
                ? outcomeUnknown(String.format(Locale.ROOT, McpConstants.SERVER_STOPPED_WHILE_RUNNING, toolName))
                : buildErrorResult(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, toolName,
                    McpConstants.SERVER_STOPPED) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE)); //$NON-NLS-1$
        }
    }

    /**
     * Selects {@link Outcome#ABORTED} without a response, for an endpoint that went away with nobody left to tell.
     *
     * @return true if this selection won
     */
    public boolean selectAbortedSilently()
    {
        return selection.get() == null && select(Outcome.ABORTED, null);
    }

    /**
     * Hands the call to its delivery if a selection just won: the one place where "this path ended the call"
     * becomes "and this is who delivers it", so a winner is never left without a delivery and a loser never
     * delivers. The delivery is the caller's policy - off its thread ({@code ServerRuntime.deliverLater}) for a
     * path that must not write to a socket, {@link #deliver} for one that may.
     *
     * @param won what a {@code select...} call on {@code call} made just now returned
     * @param call the call
     * @param delivery takes the call when {@code won}
     * @return {@code won}
     */
    public static boolean handOver(boolean won, ActiveToolCall call,
        java.util.function.Consumer<ActiveToolCall> delivery)
    {
        if (won)
        {
            delivery.accept(call);
        }
        return won;
    }

    /** @return the selected outcome, or {@code null} while the call is still undecided */
    public Outcome getOutcome()
    {
        Selection selected = selection.get();
        return selected == null ? null : selected.outcome();
    }

    /**
     * Whether the call has ended in a way that keeps its operation from beginning: the client cancelled it, or
     * its endpoint went away - nobody waits for it. A UI signal is not such an end: it told the client that the
     * operation goes on in the background, so the operation still starts.
     *
     * @return true if the operation must not begin
     */
    public boolean forbidsStart()
    {
        Outcome ended = getOutcome();
        return ended == Outcome.CANCELLED || ended == Outcome.ABORTED;
    }

    /**
     * Writes the selected outcome to the transport and runs what was registered with {@link #whenDelivered} -
     * once, whoever calls it. It may block on a slow client, so it runs on the call's worker or on a delivery
     * thread, never on a thread that only selected the outcome. A response is written only for an outcome that
     * carries one - every result does, as a call always has an id; the others close the transport without a
     * response. A failed write is not retried: after the headers went out there is no second response to give.
     */
    public void deliver()
    {
        Selection chosen = claimDelivery();
        if (chosen == null)
        {
            return;
        }
        Outcome selected = chosen.outcome();
        try
        {
            String response = chosen.response();
            if (response != null)
            {
                if (selected == Outcome.RESULT)
                {
                    responder.send(response);
                }
                else
                {
                    responder.sendImmediate(response);
                }
                delivered = true;
                if (selected == Outcome.SIGNAL)
                {
                    Log.info("User signal response sent for tool: " + toolName); //$NON-NLS-1$
                }
            }
            else
            {
                responder.abandon();
                if (selected == Outcome.CANCELLED)
                {
                    Log.info("Client cancelled tool call: " + toolName); //$NON-NLS-1$
                }
            }
        }
        catch (IOException | RuntimeException e)
        {
            // The client is gone or the write broke midway. Nothing else can be sent on this
            // exchange; the history row was recorded at selection.
            Log.info("Could not deliver the " + selected + " response of tool " + toolName //$NON-NLS-1$ //$NON-NLS-2$
                + ": " + e.getMessage()); //$NON-NLS-1$
        }
        finally
        {
            closeAndClean();
        }
    }

    /**
     * Claims the one delivery of the selected outcome.
     *
     * @return the selection to deliver; {@code null} when there is none yet or another thread claimed it
     */
    private Selection claimDelivery()
    {
        Selection chosen = selection.get();
        return chosen == null || !delivering.compareAndSet(false, true) ? null : chosen;
    }

    /** Ends the delivery: closes the transport, then runs what was registered with {@link #whenDelivered}. */
    private void closeAndClean()
    {
        try
        {
            responder.close();
        }
        finally
        {
            atDelivery.reach();
        }
    }

    /**
     * Ends the call without writing its selected outcome, for when no thread can deliver it. Never blocks and
     * never writes: the transport is closed on {@code closer}, and what was registered with
     * {@link #whenDelivered} runs there, after the close. Only when {@code closer} cannot take the close at
     * all does the cleanup run here, with the transport left to its own response timeout. Once, like
     * {@link #deliver}, and only one of the two takes effect.
     *
     * @param closer closes the transport off the calling thread
     */
    public void abandonDelivery(Executor closer)
    {
        Selection chosen = claimDelivery();
        if (chosen == null)
        {
            return;
        }
        Log.quietly("No thread could deliver the " + chosen.outcome() + " outcome of tool " + toolName //$NON-NLS-1$ //$NON-NLS-2$
            + "; its exchange is closed without a response", null); //$NON-NLS-1$
        try
        {
            // The close is the end of the delivery: what the call holds - its place among the exchanges above
            // all - comes back only once the exchange is really gone.
            closer.execute(this::closeAndClean);
        }
        catch (RuntimeException | OutOfMemoryError e)
        {
            // Not even the closer can take it. A close can block as a write can, so it is not done here either:
            // the exchange is left to the transport's own timeout, and the call is cleaned up as the last resort.
            atDelivery.reach();
        }
    }

    /** Keeps both bodies of this call out of its history row ({@link CallCapture#omitBodies}). */
    public void omitHistoryBodies()
    {
        if (historyCapture != null)
        {
            historyCapture.omitBodies();
        }
    }

    /** Writes the call's history row; package-visible so a test can make it fail. */
    void recordResponse(String response, boolean interrupted)
    {
        if (historyCapture != null)
        {
            historyCapture.recordResponse(response, interrupted);
        }
    }

    /**
     * Gets the tool name.
     *
     * @return tool name
     */
    public String getToolName()
    {
        return toolName;
    }

    /**
     * Gets the request ID.
     *
     * @return request ID
     */
    public Object getRequestId()
    {
        return requestId;
    }

    /**
     * Gets the elapsed time in seconds.
     *
     * @return elapsed seconds
     */
    public long getElapsedSeconds()
    {
        return (System.currentTimeMillis() - startTime) / 1000;
    }

    /**
     * Whether an outcome has been selected. Turns true at selection, before the response is written.
     *
     * @return true if responded
     */
    public boolean hasResponded()
    {
        return selection.get() != null;
    }

    /**
     * Whether a response was written to the client. Unlike {@link #hasResponded}, which turns true when
     * a response is selected, this stays false while that write is in progress and when it fails.
     *
     * @return true once a normal or signal response was sent successfully
     */
    public boolean isResponseDelivered()
    {
        return delivered;
    }

    private String buildSignalResponse(UserSignal signal)
    {
        String messageText = String.format(
            "USER SIGNAL: %s%n%nSignal Type: %s%nTool: %s%nElapsed: %ds%n%n%s", //$NON-NLS-1$
            signal.getMessage(),
            signal.getType().name(),
            toolName,
            getElapsedSeconds(),
            McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY
        );
        return buildErrorResult(messageText);
    }

    private String buildTimeoutResponse(long seconds)
    {
        return outcomeUnknown(String.format(Locale.ROOT, McpConstants.OPERATION_DID_NOT_FINISH, toolName, seconds)
            + McpConstants.ENDS_THE_WAIT);
    }

    /**
     * A tool error result for a call ended while its operation may still run: {@code what} happened, then the one
     * wording of what an unknown outcome means for the agent.
     */
    private String outcomeUnknown(String what)
    {
        return buildErrorResult(what + " " + McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY); //$NON-NLS-1$
    }

    /**
     * Selects {@link Outcome#NOT_STARTED}: a tool error result with {@code text}, which tells the agent the call
     * was never started.
     *
     * @param text what the agent reads
     * @return true if this selection won
     */
    public boolean selectNotStarted(String text)
    {
        return selection.get() == null && select(Outcome.NOT_STARTED, buildErrorResult(text));
    }

    /**
     * The outcome of a call ended without its tool's result - a signal, a deadline, a refusal to start, a stop - in
     * the one form of it on every transport, {@link JsonRpcResponse#toolRefusal}.
     */
    private String buildErrorResult(String messageText)
    {
        return JsonRpcResponse.toolRefusal(requestId, messageText);
    }
}
