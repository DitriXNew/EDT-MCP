/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.osgi.framework.Bundle;
import org.osgi.framework.Version;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;
import com.ditrix.edt.mcp.server.utils.WorkmateRuntime.WorkmateAccess;
import com.google.gson.JsonObject;

/** Builds and commits a direct Workmate tool call under the original deadline. */
final class WorkmateToolCall
{
    private WorkmateToolCall()
    {
    }

    private static final String FUNCTION = "function"; //$NON-NLS-1$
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
        return resolve(WorkmateRuntime.authorizedWorkmate(progress)).call(toolName, argsJson, deadlineNanos, progress);
    }

    static Registry local() throws GatewayException
    {
        Bundle ai = WorkmateBundles.requireBundle(WorkmateBundles.AI_BUNDLE);
        if (ai.getVersion().compareTo(new Version(1, 1, 0)) < 0)
        {
            throw GatewayException.incompatible("Workmate tools require com.e1c.edt.ai 1.1.0 or later");
        }
        return resolve(WorkmateRuntime.localWorkmate(ai));
    }

    static List<WorkmateGateway.Specification> specifications(Registry registry) throws GatewayException
    {
        Method method = WorkmateReflection.requireMethod(registry.callTools().getDeclaringClass(), "getSpecifications");
        Object response = WorkmateReflection.invoke(method, registry.tools());
        try
        {
            if (!(response instanceof CompletableFuture<?> future)
                || !(future.get(5, TimeUnit.SECONDS) instanceof List<?> specifications))
            {
                throw GatewayException.incompatible("Expected a Workmate specification list");
            }
            List<WorkmateGateway.Specification> result = new ArrayList<>();
            for (Object spec : specifications)
            {
                JsonObject function = GsonProvider.get().toJsonTree(spec).getAsJsonObject().getAsJsonObject(FUNCTION);
                result.add(new WorkmateGateway.Specification(function.get("name").getAsString(),
                    function.has("description") ? function.get("description").getAsString() : "",
                    function.getAsJsonObject("parameters").toString()));
            }
            return List.copyOf(result);
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            throw GatewayException.notReady("Workmate discovery interrupted");
        }
        catch (ExecutionException | TimeoutException unavailable)
        {
            throw GatewayException.notReady("Workmate specifications unavailable");
        }
    }

    static Registry resolve(WorkmateAccess access) throws GatewayException
    {
        Bundle ai = access.aiBundle();
        Class<?> tools = WorkmateBundles.requireClass(ai, MCP_TOOLS);
        Class<?> calls = WorkmateBundles.requireClass(ai, MCP_TOOL_CALLS);
        Class<?> token = WorkmateBundles.requireClass(ai, WorkmateCancellation.CANCELLATION_TOKEN);
        Method call = WorkmateReflection.requireMethod(tools, "callTools", calls, token);
        return new Registry(ai, calls, token, call, access.requireInstance(tools, MCP_TOOLS));
    }

    record Registry(Bundle aiBundle, Class<?> callsClass, Class<?> cancellationTokenClass, Method callTools,
        Object tools)
    {
        String call(String toolName, String argsJson, long deadlineNanos, ProgressListener progress)
            throws GatewayException
        {
            boolean invoked = false;
            try
            {
                Object calls = buildToolCalls(aiBundle, callsClass, toolName, argsJson);
                AtomicBoolean cancelled = new AtomicBoolean(false);
                // The future the deadline half of the token judges. Filled in the moment callTools
                // hands it over; until then there is nothing running that could be cancelled.
                AtomicReference<CompletableFuture<?>> toolFuture = new AtomicReference<>();
                // A late cleanup poll must not cancel a future that already completed.
                Object token = WorkmateCancellation.createCancellationToken(cancellationTokenClass, cancelled,
                    () -> !toolFinished(toolFuture) && WorkmateCancellation.budgetSpent(deadlineNanos));
                progress.onProgress("Invoking Workmate tool '" + toolName + "' directly."); //$NON-NLS-1$ //$NON-NLS-2$

                commitToolCall(toolName, deadlineNanos, progress);
                invoked = true;
                Object futureValue = WorkmateReflection.invoke(callTools, tools, calls, token);
                // The tool is RUNNING from here on - JShell executes arbitrary code, and other
                // Workmate tools change this project - so nothing below may advise a retry.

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
                throw WorkmateFailures.dispatchedOrPlainFailure(invoked, WorkmateFailures.rootCauseMessage(e));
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
            WorkmateReflection.setField(callClass, call, "type", FUNCTION); //$NON-NLS-1$
            WorkmateReflection.setField(callClass, call, "id", "edt_mcp_" + toolName); //$NON-NLS-1$ //$NON-NLS-2$
            WorkmateReflection.setField(callClass, call, FUNCTION, function);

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
            if (Thread.currentThread().isInterrupted() || !progress.onTryCommit())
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
}
