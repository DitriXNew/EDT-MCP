/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;
import com.ditrix.edt.mcp.server.utils.WorkmateRuntime.WorkmateAccess;

/** Builds and commits a direct Workmate tool call under the original deadline. */
final class WorkmateToolCall
{
    private WorkmateToolCall()
    {
    }

    private static final String MCP_TOOLS = "com.e1c.edt.ai.IMcpTools"; //$NON-NLS-1$
    private static final String MCP_TOOL_CALLS =
        "com.e1c.edt.ai.assistent.model.McpToolCalls"; //$NON-NLS-1$
    private static final String MCP_TOOL_CALL =
        "com.e1c.edt.ai.assistent.model.McpToolCall"; //$NON-NLS-1$
    private static final String MCP_TOOL_FUNCTION_CALL =
        "com.e1c.edt.ai.assistent.model.McpToolCallFunctionCall"; //$NON-NLS-1$

    static String call(String toolName, String argsJson, long deadlineNanos, ProgressListener progress)
        throws GatewayException
    {
        // Outside the try, because the catch at the bottom classifies by it: a tool that has
        // started may already have run code, and "retry" would run it twice.
        AtomicBoolean invoked = new AtomicBoolean(false);
        try
        {
            WorkmateAccess access = WorkmateRuntime.authorizedWorkmate(progress);
            Bundle aiBundle = access.aiBundle();
            Class<?> callsClass = WorkmateBundles.requireClass(aiBundle, MCP_TOOL_CALLS);
            Object calls = buildToolCalls(aiBundle, callsClass, toolName, argsJson);
            Class<?> toolsClass = WorkmateBundles.requireClass(aiBundle, MCP_TOOLS);
            Object tools = access.requireInstance(toolsClass, MCP_TOOLS);
            Class<?> cancellationTokenClass = WorkmateBundles.requireClass(aiBundle, WorkmateCancellation.CANCELLATION_TOKEN);
            AtomicBoolean cancelled = new AtomicBoolean(false);
            // The future the deadline half of the token judges. Filled in the moment callTools
            // hands it over; until then there is nothing running that could be cancelled.
            AtomicReference<CompletableFuture<?>> toolFuture = new AtomicReference<>();
            // Two halves. Our own give-up, and the budget - but the budget stops mattering the
            // instant the future is TERMINAL: Workmate may keep polling this token during its
            // cleanup, and a call that finished in time must not be told it was cancelled just
            // because the clock moved on afterwards. Judged by the future's own state rather than
            // by a flag this side sets after the fact, which scheduler delay could postpone.
            //
            // Nanoseconds, not WorkmateCancellation.remainingMillis(): that helper truncates a sub-millisecond
            // remainder to zero, which would report the budget spent up to a millisecond early
            // and abort a tool that was about to finish inside it.
            Object token = WorkmateCancellation.createCancellationToken(cancellationTokenClass, cancelled,
                () -> !toolFinished(toolFuture) && WorkmateCancellation.budgetSpent(deadlineNanos));
            Method callTools = WorkmateReflection.requireMethod(toolsClass, "callTools", callsClass, //$NON-NLS-1$
                cancellationTokenClass);
            progress.onProgress("Invoking Workmate tool '" + toolName + "' directly."); //$NON-NLS-1$ //$NON-NLS-2$

            commitToolCall(toolName, deadlineNanos, progress);
            Object futureValue = WorkmateReflection.invoke(callTools, tools, calls, token);
            // The tool is RUNNING from here on - JShell executes arbitrary code, and other
            // Workmate tools change this project - so nothing below may advise a retry.
            invoked.set(true);
            if (!(futureValue instanceof CompletableFuture<?>))
            {
                throw GatewayException.incompatible("method '" + MCP_TOOLS //$NON-NLS-1$
                    + ".callTools' returned " + WorkmateFailures.typeName(futureValue) //$NON-NLS-1$
                    + " instead of CompletableFuture"); //$NON-NLS-1$
            }
            CompletableFuture<?> future = (CompletableFuture<?>)futureValue;
            toolFuture.set(future);

            return WorkmateToolResult.readToolResult(future, deadlineNanos, cancelled, toolName, progress);
        }
        catch (RuntimeException | LinkageError e)
        {
            throw WorkmateFailures.dispatchedOrPlainFailure(invoked.get(), WorkmateFailures.rootCauseMessage(e));
        }
    }

    private static Object buildToolCalls(Bundle aiBundle, Class<?> callsClass, String toolName,
        String argsJson) throws GatewayException
    {
        // Call IMcpTools rather than Workmate's IMcpToolInvoker: the invoker collapses the
        // answer to details.responseMarkdown when present, which for JShellSession is the
        // human sentence "Code session created" and DROPS the repl_session_id that JShell
        // then demands. Going one layer lower keeps the raw content.
        String arguments = argsJson == null || argsJson.trim().isEmpty() ? "{}" : argsJson; //$NON-NLS-1$
        Class<?> callClass = WorkmateBundles.requireClass(aiBundle, MCP_TOOL_CALL);
        Class<?> functionClass = WorkmateBundles.requireClass(aiBundle, MCP_TOOL_FUNCTION_CALL);

        Object function = WorkmateReflection.create(WorkmateReflection.requireConstructor(functionClass, MCP_TOOL_FUNCTION_CALL
            + "()")); //$NON-NLS-1$
        WorkmateReflection.setField(functionClass, function, "name", toolName); //$NON-NLS-1$
        WorkmateReflection.setField(functionClass, function, "arguments", arguments); //$NON-NLS-1$

        Object call = WorkmateReflection.create(WorkmateReflection.requireConstructor(callClass, MCP_TOOL_CALL + "()")); //$NON-NLS-1$
        WorkmateReflection.setField(callClass, call, "type", "function"); //$NON-NLS-1$ //$NON-NLS-2$
        WorkmateReflection.setField(callClass, call, "id", "edt_mcp_" + toolName); //$NON-NLS-1$ //$NON-NLS-2$
        WorkmateReflection.setField(callClass, call, "function", function); //$NON-NLS-1$

        Object calls = WorkmateReflection.create(WorkmateReflection.requireConstructor(callsClass, MCP_TOOL_CALLS + "()")); //$NON-NLS-1$
        if (!(calls instanceof Collection))
        {
            throw GatewayException.incompatible(MCP_TOOL_CALLS + " is not a Collection but " //$NON-NLS-1$
                + WorkmateFailures.typeName(calls));
        }
        @SuppressWarnings("unchecked")
        Collection<Object> callList = (Collection<Object>)calls;
        callList.add(call);
        return calls;
    }

    private static void commitToolCall(String toolName, long deadlineNanos, ProgressListener progress)
        throws GatewayException
    {
        // Checked immediately before the invoke, because invoking is what has consequences:
        // a Workmate tool can run arbitrary code (JShell) or change this configuration, and a
        // call let out after the advertised budget spends time the caller was never promised.
        // Nothing has been dispatched yet, so this is the ordinary retryable timeout.
        if (WorkmateCancellation.budgetSpent(deadlineNanos))
        {
            throw GatewayException.timedOut();
        }
        // Same reason as the facade above: a Workmate tool can run arbitrary code (JShell)
        // or change the configuration, and cancelling the wait does not undo that.
        if (!progress.onTryCommit())
        {
            throw GatewayException.callFailed("the job was already reported as finished " //$NON-NLS-1$
                + "before tool '" + toolName + "' could be invoked, so it was not invoked"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Again, after the handshake and not only before it: onTryCommit takes the job
        // record's lock and can wait there, so the budget may run out between the two. The
        // conversation path re-checks in the same place for the same reason. Still the
        // retryable kind - the commit stops the registry from killing the job, but no tool
        // has been entered, so nothing was left half-done.
        if (WorkmateCancellation.budgetSpent(deadlineNanos))
        {
            throw GatewayException.timedOut();
        }
    }

    /**
     * Whether the directly invoked tool has reached a terminal state.
     *
     * @param toolFuture holder filled when {@code callTools} hands its future over
     * @return {@code true} once that future is done; {@code false} while it is absent or running
     */
    private static boolean toolFinished(AtomicReference<CompletableFuture<?>> toolFuture)
    {
        CompletableFuture<?> future = toolFuture.get();
        return future != null && future.isDone();
    }
}
