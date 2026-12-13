/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.utils.WorkmateConversation.Turn;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;

/** Sends a turn and interprets the response after dispatch. */
final class WorkmateDispatch
{
    private WorkmateDispatch()
    {
    }

    /**
     * Sends one prepared request and reads the assistant turn it produced.
     *
     * @param facade the conversation facade
     * @param sendAsync its {@code sendAsync} method
     * @param request the prepared {@code SendUserMessageRequest}
     * @param cancellationTokenClass the token interface to implement for this send
     * @param resultClass the {@code SendMessageResult} class to read the turn from
     * @param deadlineNanos when the caller's total budget expires
     * @param firstTurn whether this is the first send of the conversation
     * @param sentMessage the progress milestone to report once the request is away
     * @param progress milestone listener
     * @param dispatched marks the point after which a retry might repeat work
     * @return the turn Workmate answered with
     * @throws GatewayException categorized runtime/compatibility failure
     */
    static Turn sendTurn(Object facade, Method sendAsync, Object request, // NOSONAR one reflective send needs every piece of the reflective context
        Class<?> cancellationTokenClass, Class<?> resultClass, long deadlineNanos,
        boolean firstTurn, String sentMessage, ProgressListener progress, AtomicBoolean dispatched)
        throws GatewayException
    {
        // Immediately before the send, because dispatching is what has consequences: Workmate's
        // tool loop can change this configuration, and a request let out after the advertised
        // budget spends time the caller was never promised. A later wait-timeout does not undo it.
        if (WorkmateCancellation.budgetSpent(deadlineNanos))
        {
            throw firstTurn ? GatewayException.timedOut() : GatewayException.timedOutAfterDispatch();
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Object cancellationToken = WorkmateCancellation.createCancellationToken(cancellationTokenClass, cancelled);
        CompletableFuture<?> future = dispatchTurn(facade, sendAsync, request, cancellationToken, firstTurn);
        // Raised HERE, not by the caller: everything from this point on runs with a request
        // that is already out, so a failure escaping this method - even one this method does
        // not classify itself - must not be answered with a retry.
        dispatched.set(true);
        progress.onProgress(sentMessage);

        // Recomputed AFTER the dispatch returned: sendAsync does synchronous work of its own
        // (it creates the conversation), and waiting on the budget measured before it would add
        // that duration back on top of the absolute deadline, once per turn.
        if (WorkmateCancellation.budgetSpent(deadlineNanos))
        {
            // The request is already out, so this is never the retryable kind of timeout.
            cancelled.set(true);
            future.cancel(true);
            throw GatewayException.timedOutAfterDispatch();
        }

        return awaitAnswer(future, deadlineNanos, cancelled, progress, firstTurn, resultClass);
    }

    private static CompletableFuture<?> dispatchTurn(Object facade, Method sendAsync, Object request,
        Object cancellationToken, boolean firstTurn) throws GatewayException
    {
        Object futureValue;
        try
        {
            // Workmate 1.0.7 added a progress listener, but its reporting paths explicitly
            // accept null. Passing that sentinel keeps this adapter independent of the listener
            // interface and preserves the two-argument call on 1.0.5.
            futureValue = WorkmateReflection.invoke(sendAsync, facade,
                WorkmateCompatibility.sendAsyncArguments(sendAsync, request, cancellationToken));
        }
        catch (GatewayException e)
        {
            // sendAsync can also fail BEFORE it returns a future. On a continuation the earlier
            // turns have already run, so this failure carries the same warning as a later one.
            throw firstTurn ? e : WorkmateFailures.continuationFailed(e.getDetail());
        }
        if (!(futureValue instanceof CompletableFuture<?> future))
        {
            throw GatewayException.incompatible("method '" + WorkmatePrompts.CONVERSATION_FACADE //$NON-NLS-1$
                + ".sendAsync' returned " + WorkmateFailures.typeName(futureValue) //$NON-NLS-1$
                + " instead of CompletableFuture"); //$NON-NLS-1$
        }
        return future;
    }

    private static Turn awaitAnswer(CompletableFuture<?> future, long deadlineNanos, AtomicBoolean cancelled,
        ProgressListener progress, boolean firstTurn, Class<?> resultClass) throws GatewayException
    {
        Object sendResult;
        try
        {
            // Milliseconds, not floored seconds: rounding down cancelled a turn up to a second
            // before the advertised budget ran out, and a floor of one second let an already
            // spent budget overshoot by one more.
            // The length may round; only "is there still time" must not (budgetSpent above).
            sendResult = WorkmateTurnWait.awaitTurn(future, Math.max(1L, WorkmateCancellation.remainingMillis(deadlineNanos)));
        }
        catch (TimeoutException e)
        {
            boolean idleBound = WorkmateTurnWait.isIdleTimeout(e);
            // The token ASKS Workmate to stop; it does not undo what its tools have
            // already done. So this is a dispatched timeout, not a plain retryable one -
            // the difference is whether the caller may safely run the same request again.
            cancelled.set(true);
            future.cancel(true);
            if (idleBound)
            {
                // The TURN went quiet rather than the budget running out: wind the conversation
                // up with what is already in hand, and let the caller see that Workmate never
                // declared itself finished.
                progress.onProgress("No sign of work for " + WorkmateTurnWait.idleTimeoutSeconds() //$NON-NLS-1$
                    + "s - no calls into this plugin, none running - so the conversation was " //$NON-NLS-1$
                    + "wound up without a completion marker."); //$NON-NLS-1$
                return null;
            }
            throw GatewayException.timedOutAfterDispatch();
        }
        catch (InterruptedException e)
        {
            cancelled.set(true);
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw GatewayException.failedAfterDispatch("the waiting thread was interrupted " //$NON-NLS-1$
                + "while the turn was already running."); //$NON-NLS-1$
        }
        catch (ExecutionException e)
        {
            // The turn ran and then failed - on the FIRST send as much as on a continuation. Its
            // tools may already have changed the project, so neither may invite a blind retry.
            throw WorkmateFailures.dispatchedFailed(firstTurn, WorkmateFailures.rootCauseMessage(e));
        }
        return readAnswer(resultClass, sendResult, firstTurn);
    }

    private static Turn readAnswer(Class<?> resultClass, Object sendResult, boolean firstTurn)
        throws GatewayException
    {
        if (sendResult == null)
        {
            throw WorkmateFailures.dispatchedFailed(firstTurn, "sendAsync completed without a result"); //$NON-NLS-1$
        }
        String text;
        String reasoning;
        Integer count;
        try
        {
            text = stringValue(WorkmateReflection.invoke(WorkmateReflection.requireMethod(resultClass, "getText"), sendResult)); //$NON-NLS-1$
            reasoning = stringValue(WorkmateReflection.invoke(WorkmateReflection.requireMethod(resultClass, "getReasoning"), sendResult)); //$NON-NLS-1$
            // null BEFORE integerValue: that helper rejects every non-Number, null included, so
            // converting first would turn "the platform reported no count" into a failed job.
            Object rawCount =
                WorkmateReflection.invoke(WorkmateReflection.requireMethod(resultClass, "getAssistantMessageCount"), sendResult); //$NON-NLS-1$
            count = rawCount == null ? null : integerValue(rawCount);
        }
        catch (GatewayException e)
        {
            // An answer that cannot be READ is still an answer that was produced: the same reason
            // the conversation-handle failure below carries the inspect-first warning.
            throw WorkmateFailures.dispatchedFailed(firstTurn,
                "its answer could not be read - " + e.getDetail()); //$NON-NLS-1$
        }
        Object session;
        try
        {
            session = sessionOf(resultClass, sendResult);
        }
        catch (GatewayException e)
        {
            // This turn has ALREADY run - possibly through Workmate's tools, which change this
            // configuration. A bare "call failed" would be answered with a retry that performs
            // the same work again, so the message says what happened and what to check first.
            throw GatewayException.failedAfterDispatch("1C:Workmate answered, but its conversation handle "
                + "could not be read (" + e.getDetail() + "), so the conversation cannot be "
                + "continued. That answer was already produced and its tools may have run: "
                + "inspect Workmate and the project before starting the same request again."); //$NON-NLS-1$
        }
        return new Turn(text, reasoning, count, session);
    }

    /**
     * The conversation handle this turn belongs to, or {@code null} when the installed Workmate
     * does not expose one. A missing handle is not a failure: it only means this turn cannot be
     * continued, so the answer is reported as it stands rather than the whole call failing.
     *
     * @param resultClass the {@code SendMessageResult} class
     * @param sendResult the result instance
     * @return the {@code ConversationSession}, or {@code null}
     */
    private static Object sessionOf(Class<?> resultClass, Object sendResult)
        throws GatewayException
    {
        Method getSession;
        try
        {
            getSession = resultClass.getMethod("getSession"); //$NON-NLS-1$
        }
        catch (NoSuchMethodException | SecurityException e) // NOSONAR an ABSENT method only costs the continuation
        {
            return null;
        }
        // Only the LOOKUP is optional. A getter that exists and throws is a real Workmate failure,
        // and swallowing it here would quietly turn a broken conversation into "cannot continue",
        // reporting a plan as the answer.
        return WorkmateReflection.invoke(getSession, sendResult);
    }

    private static String stringValue(Object value)
    {
        return value != null ? value.toString() : null;
    }

    private static Integer integerValue(Object value) throws GatewayException
    {
        if (value instanceof Number)
        {
            return ((Number)value).intValue();
        }
        throw GatewayException.incompatible("SendMessageResult.getAssistantMessageCount() " //$NON-NLS-1$
            + "returned " + WorkmateFailures.typeName(value) + " instead of a number"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
