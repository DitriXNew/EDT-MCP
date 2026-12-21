/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;

/** Reads tool responses and distinguishes an unknown tool from one that has already run. */
final class WorkmateToolResult
{
    private static final String WORKMATE_TOOL = "Workmate tool '"; //$NON-NLS-1$

    private WorkmateToolResult()
    {
    }

    /**
     * How often a directly invoked tool's wait re-reads the clock. Short, because its only
     * job is to keep a descheduled thread from waking up past the deadline it was given.
     */
    private static final long TOOL_WAIT_POLL_MS = 1_000L;

    /**
     * Waits for a directly invoked Workmate tool, bounded by an ABSOLUTE deadline.
     *
     * <p>Every wake re-reads the clock instead of trusting one relative measurement: a thread
     * descheduled after computing "how long is left" would otherwise begin that full wait
     * whenever it resumes, and overrun the budget by however long it was away. The token is
     * marked as soon as the deadline passes, so the tool learns it too.
     *
     * @param future the tool's future
     * @param deadlineNanos when the caller's budget expires
     * @param cancelled the flag behind the token handed to Workmate
     * @return the tool's result
     * @throws TimeoutException when the budget runs out first
     * @throws InterruptedException if the wait is interrupted
     * @throws ExecutionException if the tool failed
     */
    private static Object awaitToolResult(CompletableFuture<?> future, long deadlineNanos,
        AtomicBoolean cancelled) throws TimeoutException, InterruptedException, ExecutionException
    {
        while (true)
        {
            // Expiry is decided in NANOSECONDS: remainingMillis truncates, so a remainder under
            // one millisecond would read as zero and end the wait before the deadline it was
            // given - cancelling a tool that was about to finish inside it.
            if (WorkmateCancellation.budgetSpent(deadlineNanos))
            {
                // THE rule, and the only one this side can prove: a timeout is a budget that ran
                // out while the tool had NOT finished. Once the future is terminal its outcome is
                // handed over as it stands - result or failure alike - because nothing here can
                // establish whether our cancellation caused it. Review of #444 walked that to the
                // end: a completion stamp records when a dependent action RAN, never when the
                // source completed, and the producer side belongs to Workmate.
                if (future.isDone())
                {
                    return future.get();
                }
                cancelled.set(true);
                throw new TimeoutException("the tool's budget ran out"); //$NON-NLS-1$
            }
            // ... while the WAIT length may round, as long as it never rounds down to zero (which
            // would spin) - it only decides how soon the deadline is looked at again.
            long leftMs = Math.max(1L, WorkmateCancellation.remainingMillis(deadlineNanos));
            try
            {
                return future.get(Math.min(leftMs, TOOL_WAIT_POLL_MS), TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException stillRunning)
            {
                // Deliberately swallowed: only the absolute deadline above ends this wait.
            }
            catch (ExecutionException failed)
            {
                // Terminal is terminal: the tool answered, and its own answer - a failure
                // included - carries more for the caller than a timeout label this side cannot
                // justify. Relabelling it would hide the cause behind "the budget ran out".
                throw failed;
            }
        }
    }

    static String readToolResult(CompletableFuture<?> future, long deadlineNanos,
        AtomicBoolean cancelled, String toolName, ProgressListener progress) throws GatewayException
    {
        Object result;
        try
        {
            // Driven by the ABSOLUTE deadline, re-read on every wake: a single relative
            // wait computed here would start late if this thread is descheduled, and then
            // run its full length PAST the deadline. callTools also does synchronous work
            // of its own, which the pre-invoke measurement cannot include.
            result = awaitToolResult(future, deadlineNanos, cancelled);
        }
        catch (TimeoutException e)
        {
            // The token ASKS Workmate to stop; it does not undo what its tools have
            // already done. So this is a dispatched timeout, not a plain retryable one -
            // the difference is whether the caller may safely run the same request again.
            cancelled.set(true);
            future.cancel(true);
            throw GatewayException.timedOutAfterDispatch();
        }
        catch (InterruptedException e)
        {
            cancelled.set(true);
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw GatewayException.failedAfterDispatch("the waiting thread was " //$NON-NLS-1$
                + "interrupted while tool '" + toolName + "' was already running."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (ExecutionException e)
        {
            throw GatewayException.failedAfterDispatch(WORKMATE_TOOL + toolName
                + "' failed after it had been invoked (" //$NON-NLS-1$
                + WorkmateFailures.rootCauseMessage(e.getCause() == null ? e : e.getCause())
                + "). It may already have changed this project."); //$NON-NLS-1$
        }
        progress.onProgress(WORKMATE_TOOL + toolName + "' returned."); //$NON-NLS-1$
        return readReturnedTool(result, toolName);
    }

    private static String readReturnedTool(Object result, String toolName) throws GatewayException
    {
        // BEFORE the post-dispatch wrapper below, because a name Workmate does not know is
        // rejected by its dispatch loop without any tool being entered: that call is safe to
        // correct and repeat, and warning "the project may have changed" would be a lie.
        rejectUnknownTool(result, toolName);
        String text;
        boolean failure;
        try
        {
            Object message = firstToolMessage(result, toolName);
            text = extractToolText(message);
            failure = failed(message);
        }
        catch (GatewayException e)
        {
            // The tool RAN; only its answer could not be read. Reporting that as an ordinary
            // failure would advertise a retry, and this tool may have executed code.
            throw GatewayException.failedAfterDispatch(WORKMATE_TOOL + toolName
                + "' ran, but its result could not be read - " + e.getDetail()); //$NON-NLS-1$
        }
        if (failure)
        {
            throw GatewayException.failedAfterDispatch(text);
        }
        return text;
    }

    /**
     * Fails RETRYABLY when Workmate rejected the call because it knows no tool by that name.
     *
     * <p>Its dispatch loop looks the name up before entering anything: an unknown one is put
     * aside in {@code unknownCalls} and the result completes normally with no messages at all.
     * Told apart from a tool that ran and answered badly, this is the difference between "fix
     * the name and call again" and "something may have changed, look first".
     *
     * <p>Tolerant by design: a Workmate build without that field simply yields no verdict here,
     * and the call falls through to the ordinary reading of the result.
     *
     * @param result the {@code McpCallToolsResult} Workmate returned
     * @param toolName the name that was asked for
     * @throws GatewayException when the name was rejected
     */
    static void rejectUnknownTool(Object result, String toolName) throws GatewayException
    {
        if (result == null)
        {
            return;
        }
        Object unknown;
        try
        {
            unknown = WorkmateReflection.readField(result.getClass().getField("unknownCalls"), result); //$NON-NLS-1$
        }
        catch (NoSuchFieldException | SecurityException e) // NOSONAR absence is not a verdict
        {
            return;
        }
        if (unknown instanceof Collection && !((Collection<?>)unknown).isEmpty())
        {
            throw GatewayException.unknownTool("1C:Workmate knows no tool named '" + toolName //$NON-NLS-1$
                + "' and rejected the call without running anything. Check the name - it is " //$NON-NLS-1$
                + "case-insensitive but must match a Workmate tool, for example JShellSession, " //$NON-NLS-1$
                + "JShell or JShellManual - and call ask_workmate again."); //$NON-NLS-1$
        }
    }

    /**
     * Pulls the text out of Workmate's {@code McpCallToolsResult}, preferring the RAW content
     * over {@code details.responseMarkdown}: the markdown is the human sentence and drops
     * machine-readable values such as {@code repl_session_id}.
     *
     * @param message the first message returned by {@code IMcpTools.callTools}
     * @return the tool's text, never {@code null}
     * @throws GatewayException when the result carries no message at all
     */
    private static String extractToolText(Object message) throws GatewayException
    {
        Object content = WorkmateReflection.readField(WorkmateReflection.requirePublicField(message.getClass(), "content"), message); //$NON-NLS-1$
        if (content != null && !content.toString().isEmpty())
        {
            return content.toString();
        }
        Object details = WorkmateReflection.readField(WorkmateReflection.requirePublicField(message.getClass(), "details"), message); //$NON-NLS-1$
        if (details != null)
        {
            Object markdown = WorkmateReflection.readField(
                WorkmateReflection.requirePublicField(details.getClass(), "responseMarkdown"), details); //$NON-NLS-1$
            if (markdown != null)
            {
                return markdown.toString();
            }
        }
        return ""; //$NON-NLS-1$
    }

    private static boolean failed(Object message) throws GatewayException
    {
        try
        {
            Object status = WorkmateReflection.readField(message.getClass().getField("status"), message);
            return status != null && !"ok".equals(status);
        }
        catch (NoSuchFieldException legacy)
        {
            return false;
        }
    }

    private static Object firstToolMessage(Object result, String toolName) throws GatewayException
    {
        if (result == null)
        {
            throw GatewayException.callFailed(WORKMATE_TOOL + toolName
                + "' returned no result"); //$NON-NLS-1$
        }
        Object messages = WorkmateReflection.readField(WorkmateReflection.requirePublicField(result.getClass(), "messages"), result); //$NON-NLS-1$
        if (!(messages instanceof Collection) || ((Collection<?>)messages).isEmpty())
        {
            throw GatewayException.callFailed(WORKMATE_TOOL + toolName
                + "' returned an empty message list"); //$NON-NLS-1$
        }
        return ((Collection<?>)messages).iterator().next();
    }
}
