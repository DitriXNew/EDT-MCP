/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ditrix.edt.mcp.server.execution.InFlightToolCalls;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.protocol.AgentTexts;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.protocol.ToolCallArguments;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.tools.HostToolCapabilities;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.tools.WorkmateTools.Forwarded;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Checks availability and arguments before admitting a call and executing it under its lease. */
public final class ToolInvocation
{
    private final McpToolRegistry toolRegistry;

    ToolInvocation(McpToolRegistry registry)
    {
        toolRegistry = registry;
    }

    /**
     * Handles a tools/call request.
     */
    String handleToolCall(JsonRpcRequest request, Object requestId, ClientCapabilities capabilities,
        HeadlessLifetime.Lease execution)
    {
        String toolName = request != null ? request.getToolName() : null;
        if (toolName == null || toolName.isBlank())
        {
            return JsonRpcErrors.noToolName(requestId);
        }

        // Find tool by name
        IMcpTool tool = toolRegistry.getTool(toolName);
        if (tool == null)
        {
            if (request.stateless())
            {
                return JsonRpcErrors.unknownTool(requestId);
            }
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_METHOD_NOT_FOUND,
                String.format(Locale.ROOT, McpConstants.REFUSAL_TOOL_NOT_FOUND, toolName));
        }

        if (!HostToolCapabilities.availableOnCurrentHost(tool.getName()))
        {
            return JsonRpcResponse.toolRefusal(requestId, HostToolCapabilities.refusal(tool.getName()));
        }

        // Check if tool is enabled. The refusal is flagged isError: nothing ran, so a success
        // would record an empty answer as the tool's output - and enablement is the one input to
        // the outputSchema promise that can change UNDER a client (a JSON tool listed with its
        // schema, switched off before the next call), which only an error result is exempt from.
        if (!toolRegistry.enabled(tool))
        {
            String msg = "Tool '" + toolName + "' is disabled by the user. " //$NON-NLS-1$ //$NON-NLS-2$
                + AgentTexts.askUserThenRetry("enable it if this functionality is " //$NON-NLS-1$
                    + "needed: EDT Preferences \u2192 MCP Server \u2192 Tools tab \u2192 check '" + toolName + "'") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN; //$NON-NLS-1$
            return JsonRpcResponse.toolRefusal(requestId, msg);
        }
        return validateArguments(tool, request, requestId, capabilities, execution);
    }

    private String validateArguments(IMcpTool tool, JsonRpcRequest request, Object requestId,
        ClientCapabilities capabilities, HeadlessLifetime.Lease execution)
    {
        // A value a tool's reader would silently drop or replace is refused before anything runs.
        if (tool instanceof Forwarded)
        {
            if (request.getParams().containsKey("arguments") && request.getArguments() == null)
            {
                return JsonRpcResponse.toolRefusal(requestId, "Workmate arguments must be a JSON object.");
            }
            return invoke(tool, request, requestId, capabilities, execution, List.of());
        }
        String invalid = ToolArgumentValidator.validate(tool.getName(), tool.getInputSchema(),
            request.getArguments());
        if (invalid != null)
        {
            Log.info("Refused tools/call " + tool.getName() + ": invalid arguments"); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResponses.buildToolCallResponse(tool, ToolResult.error(invalid).toJson(), null,
                capabilities.plainTextModeOr(isPlainTextMode()), requestId, extractToolParams(request), capabilities);
        }

        // A top-level argument the schema does not declare is a typo the tool's reader would never see: a tool that
        // can change anything, a retired path or an active-editor fallback is refused before it runs; any other
        // read-only call runs and says what it ignored.
        List<String> unknown = UnknownArguments.find(tool.getName(), tool.getInputSchema(), request.getArguments());
        if (UnknownArguments.refuses(tool, unknown, request.getArguments()))
        {
            Log.info("Refused tools/call " + tool.getName() + ": unknown arguments"); //$NON-NLS-1$ //$NON-NLS-2$
            return ToolResponses.buildToolCallResponse(tool,
                ToolResult.error(UnknownArguments.refusal(tool.getName(), tool.getInputSchema(), unknown)).toJson(),
                null, capabilities.plainTextModeOr(isPlainTextMode()), requestId, extractToolParams(request),
                capabilities);
        }

        return invoke(tool, request, requestId, capabilities, execution, unknown);
    }

    private String invoke(IMcpTool tool, JsonRpcRequest request, Object requestId,
        ClientCapabilities capabilities, HeadlessLifetime.Lease execution, List<String> unknown)
    {
        Log.info("Processing tools/call: " + tool.getName()); //$NON-NLS-1$

        // Extract parameters from request arguments
        Map<String, String> params = tool instanceof Forwarded
            ? Map.of("arguments", request.argumentJson()) : extractToolParams(request);

        ServerRuntime server = ServerAccess.current();
        com.ditrix.edt.mcp.server.execution.ActiveToolCall call = server != null ? server.getExecutingToolCall() : null;

        // Execute the tool (timed + logged + status-bar cleared in one place).
        String result;
        // The caller's values span the tool AND the answer's scrub, so operands the tool parses out of one argument
        // (LocationScrubber.keepAsCaller) are kept by the scrub too.
        List<String> callerValues = new java.util.ArrayList<>(LocationScrubber.stringsOf(params));
        callerValues.addAll(callerValues(request));
        try (var caller = LocationScrubber.asCaller(callerValues))
        {
            try
            {
                result = executeToolTimed(tool, params, server, call, projectNameArgument(request), execution);

                // PII redaction (#242): the single wire-serialization choke point.
                // A no-op unless redaction is enabled AND the tool is flagged returnsInfobaseData -
                // returns the same reference otherwise, so output stays byte-identical.
                if (!(tool instanceof Forwarded))
                {
                    result = PiiRedactor.redactIfEnabled(tool, params, result);
                    result = withoutPrivateLocations(result, request);
                }

                if (!unknown.isEmpty())
                {
                    result = UnknownArguments.annotate(result, tool.getResponseType(params), tool.getName(),
                        tool.getInputSchema(), unknown);
                }

                // Check if user sent a signal during execution
                UserSignal signal = null;
                if (server != null)
                {
                    signal = call != null ? call.consumeUserSignal() : null;
                }

                // Check if plain text mode is enabled (Cursor compatibility).
                boolean plainTextMode = capabilities.plainTextModeOr(isPlainTextMode());

                // Return response based on tool's declared response type
                return ToolResponses.buildToolCallResponse(tool, result, signal, plainTextMode, requestId, params,
                    capabilities);
            }
            catch (NotAdmittedException e)
            {
                // The same refusal a transport gives at its own admission, through the same delivery.
                return shuttingDownResponse(requestId);
            }
            catch (RuntimeException e)
            {
                // The operation may have begun: answered and logged as every failure after dispatch is,
                // never as a plain error.
                Log.quietly("Tool execution failed: " + tool.getName(), e); //$NON-NLS-1$
                return JsonRpcErrors.executionFailed(requestId, e,
                    text -> LocationScrubber.scrubCurrent(text, keptValues(request)));
            }
        }
    }

    /**
     * An error answer's {@code error} message forwards exception text verbatim: private locations are removed from
     * it, as decoded JSON, except those the caller passed in this call. The answer's other members and a successful
     * answer are the tool's data and are left alone.
     */
    static String withoutPrivateLocations(String result, JsonRpcRequest request)
    {
        return withoutPrivateLocations(result,
            message -> LocationScrubber.scrubCurrent(message, keptValues(request)));
    }

    /** {@link #withoutPrivateLocations(String, JsonRpcRequest)} with its scrub given. */
    static String withoutPrivateLocations(String result, java.util.function.UnaryOperator<String> scrub)
    {
        if (!PiiRedactor.isJsonErrorPayload(result))
        {
            return result;
        }
        JsonObject answer = JsonParser.parseString(result).getAsJsonObject();
        JsonElement error = answer.get(ToolResult.KEY_ERROR);
        if (error == null || !error.isJsonPrimitive() || !error.getAsJsonPrimitive().isString())
        {
            return result;
        }
        String message = error.getAsString();
        String scrubbed = scrub.apply(message);
        if (scrubbed.equals(message))
        {
            return result;
        }
        answer.addProperty(ToolResult.KEY_ERROR, scrubbed);
        return GsonProvider.toJsonSerializeNulls(answer);
    }

    /** The request's own values and those the executing call added on this thread. */
    private static List<String> keptValues(JsonRpcRequest request)
    {
        List<String> values = new java.util.ArrayList<>(callerValues(request));
        values.addAll(LocationScrubber.callerValues());
        return values;
    }

    private static List<String> callerValues(JsonRpcRequest request)
    {
        return LocationScrubber.stringsOf(request != null ? request.getArguments() : null);
    }

    /**
     * The call's {@code projectName} as the client sent it, for the in-flight listing - only when it
     * is a JSON string. A tool that does not declare the parameter accepts any value under that key,
     * and the flattened params would carry an object or array re-serialized as text.
     */
    private static String projectNameArgument(JsonRpcRequest request)
    {
        Map<String, Object> arguments = request != null ? request.getArguments() : null;
        Object value = arguments != null ? arguments.get(McpKeys.PROJECT_NAME) : null;
        return value instanceof String text ? text : null;
    }

    /**
     * Executes {@code tool} while timing the call, clearing the status-bar tool name in a
     * {@code finally}, and emitting exactly one completion log line (plus, on failure, the
     * extracted error message at WARNING). Extracted verbatim from {@link #handleToolCall} so
     * the tool-result hot path stays a thin orchestrator. A thrown exception escaping
     * {@code execute} is propagated to the caller unchanged AFTER the {@code finally} has run
     * — same behaviour as the original inline try/finally.
     *
     * @param tool the resolved tool to run
     * @param params the extracted tool params
     * @param server the MCP server (may be {@code null} during a shutdown race)
     * @param call the transport invocation bound to this thread, or {@code null}
     * @param projectName the call's string {@code projectName} argument for the in-flight listing, or
     *            {@code null}
     * @param execution the transport-owned lease, or {@code null} to admit here
     * @return the raw tool result payload (may be {@code null} only if {@code execute} returned
     *         {@code null})
     */
    private String executeToolTimed(IMcpTool tool, Map<String, String> params, ServerRuntime server,
        com.ditrix.edt.mcp.server.execution.ActiveToolCall call, String projectName, HeadlessLifetime.Lease execution)
    {
        String result = null;
        long startNanos = System.nanoTime();
        boolean threw = true;
        boolean connectsToInfobase = beginInfobaseActivity(tool);
        // IPC already admitted this particular request before the worker was started. Other
        // callers still need top-level admission here, even while an IPC call holds a lease.
        HeadlessLifetime lifetime = execution == null ? HeadlessLifetime.current() : null;
        // Listed by get_server_status while the tool runs (#993). Registered only once the headless
        // lease is granted - a call refused here never ran - and removed first in the finally, so
        // every exit after it - a result, a throw, an interruption - removes it; begin() cannot
        // throw, so it can never disturb the call.
        InFlightToolCalls.Handle inFlight = null;
        try (var lease = lifetime == null ? null : lifetime.tool())
        {
            if (lifetime != null && lease == null) { throw new NotAdmittedException(); }
            inFlight = InFlightToolCalls.begin(tool.getName(), projectName, call);
            result = tool.execute(params);
            threw = false;
            return result;
        }
        finally
        {
            if (inFlight != null)
            {
                inFlight.close();
            }
            if (connectsToInfobase)
            {
                InfobaseAuthDialogSuppressor.markActivityEnd();
            }
            // Clear current tool name after execution
            if (server != null)
            {
                server.clearActiveToolCall(call);
            }

            ToolCallLog.finished(tool, startNanos, threw, result, params);
        }
    }

    /** What a tool call is told when the headless host is draining and admits no new operation. */
    private static final String SHUTTING_DOWN =
        McpConstants.HOST_SHUTTING_DOWN + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE; //$NON-NLS-1$

    /** Ends {@link #executeToolTimed} for a call the draining host did not admit: its tool never ran. */
    private static final class NotAdmittedException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        NotAdmittedException()
        {
            super(SHUTTING_DOWN, null, false, false);
        }
    }

    /**
     * The answer to a {@code tools/call} a draining headless host does not admit: nothing ran, so it is the one
     * form of a call ended without its tool's result ({@link JsonRpcResponse#toolRefusal}). A transport that
     * refuses the call at its own admission answers with this, and so does a call refused inside the dispatch.
     *
     * @param requestId the request id to echo
     * @return the JSON-RPC response
     */
    public static String shuttingDownResponse(Object requestId)
    {
        return JsonRpcResponse.toolRefusal(requestId, SHUTTING_DOWN);
    }

    /**
     * Reads the Cursor-compatibility plain-text preference.
     * <p>
     * {@code PluginState.current()} can be null during a shutdown race; in that case this falls
     * back to the safe default (structured content, not plain text).
     * </p>
     *
     * @return {@code true} when plain-text mode is enabled
     */
    private static boolean isPlainTextMode()
    {
        return PluginState.current() != null
            && PluginState.current().getPreferenceStore().getBoolean(PreferenceConstants.PREF_PLAIN_TEXT_MODE);
    }

    /**
     * Extracts tool parameters from request.
     */
    private Map<String, String> extractToolParams(JsonRpcRequest request)
    {
        return ToolCallArguments.toParams(request != null ? request.getArguments() : null);
    }

    private static boolean beginInfobaseActivity(IMcpTool tool)
    {
        // Ensure EDT's blocking "Configure Infobase access Settings" credentials dialog is
        // auto-cancelled (#194). Installed once (lazily, when the workbench display is ready) and
        // kept for the server's lifetime, so it also catches the dialog raised by EDT's BACKGROUND
        // update-state jobs (get_applications / create_infobase read-back), not just a synchronous
        // connect — a per-call arm would miss those. Idempotent + cheap after first install; no-op
        // headless. set_infobase_credentials provides the credentials so the dialog never needs to
        // appear on a correctly configured base.
        if (HostKind.current() == HostKind.WINDOWED)
        { InfobaseAuthDialogSuppressor.ensureInstalled(); }
        // Scope the auth-dialog suppression to tools that can actually reach an infobase
        // connection (issue #270): only a tool flagged connectsToInfobase() marks this
        // dispatch in-flight, so the suppressor auto-cancels an auth dialog raised during
        // (and briefly after, via the trailing grace window that bridges async read-back
        // Jobs) the call, while a human who opens the same dialog in the GUI is not fought
        // by continuous MCP polling from read-only tools that never touch a connection.
        // markActivityEnd() runs in the finally below, guarded by the SAME flag, so the
        // start/end pair always stays balanced (end called iff start was called).
        boolean connectsToInfobase = tool.connectsToInfobase()
            && HostKind.current() == HostKind.WINDOWED;
        if (connectsToInfobase)
        {
            InfobaseAuthDialogSuppressor.markActivityStart();
        }
        return connectsToInfobase;
    }
}
