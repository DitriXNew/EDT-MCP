/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import com.ditrix.edt.mcp.server.HeadlessLifetime;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.tools.HostToolCapabilities;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.UserSignal;
import com.ditrix.edt.mcp.server.history.McpCallHistory;
import com.ditrix.edt.mcp.server.preferences.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolCallResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolsListResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.ditrix.edt.mcp.server.utils.GuideRenderer;
import com.ditrix.edt.mcp.server.utils.InfobaseAuthDialogSuppressor;
import com.ditrix.edt.mcp.server.utils.EdtDialogs;
import com.ditrix.edt.mcp.server.utils.Log;
import com.ditrix.edt.mcp.server.utils.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.privacy.PiiRedactor;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

/**
 * Handles MCP JSON-RPC protocol messages.
 * Implements the MCP 2025-11-25 specification (latest of
 * {@link McpConstants#SUPPORTED_VERSIONS}) over Streamable HTTP transport, and
 * negotiates the protocol version with the client during {@code initialize}.
 * Uses GsonProvider for JSON serialization/deserialization.
 */
public class McpProtocolHandler
{
    /**
     * A tools/call slower than this (wall-clock, ms) is logged at WARNING so an
     * operator can spot it in the EDT log without enabling debug. Failed calls are
     * also logged at WARNING regardless of duration.
     */
    static final long SLOW_TOOL_CALL_MS = 5000L;

    /** MIME type for Markdown resource bodies. */
    private static final String MIME_TEXT_MARKDOWN = "text/markdown"; //$NON-NLS-1$

    /** JSON key flagging a structured success/failure outcome. */

    /** Maximum user-authored signal text retained in a tool result, including the ellipsis. */
    public static final int MAX_USER_SIGNAL_MESSAGE_CHARS = 512;

    /**
     * Maximum serialized growth when {@code userSignal} is added to a non-empty JSON object.
     * The fixed member {@code ,"userSignal":{"type":"BACKGROUND","message":""}} is 48
     * characters (BACKGROUND is the longest enum token), and any one of the 512 retained UTF-16
     * characters may require a six-character JSON Unicode escape: {@code 48 + 512 * 6 = 3120}.
     * XML paging reserves exactly this amount before the protocol can append the member.
     */
    public static final int MAX_USER_SIGNAL_JSON_AUGMENTATION_CHARS =
        48 + MAX_USER_SIGNAL_MESSAGE_CHARS * 6;

    /**
     * Maximum Markdown growth after tool execution: the fixed
     * {@code \n\n---\n**USER SIGNAL:** } banner is 23 characters and the retained message is at
     * most 512, so {@code 23 + 512 = 535}. DCS Markdown paging reserves this exact headroom.
     */
    public static final int MAX_MARKDOWN_USER_SIGNAL_AUGMENTATION_CHARS =
        23 + MAX_USER_SIGNAL_MESSAGE_CHARS;

    private static final String USER_SIGNAL_ELLIPSIS = "\u2026"; //$NON-NLS-1$

    /**
     * Largest serialized {@code capabilities} object the server will keep for a client. Every
     * session retains the one its client declared, so without a ceiling a caller could pin a
     * request-body-sized tree per session; a genuine MCP capabilities object is a few hundred
     * characters. A bigger one is treated exactly like a malformed one: the permissive default.
     */
    static final int MAX_RETAINED_CAPABILITIES_CHARS = 4096;

    private final McpToolRegistry toolRegistry;

    private final GuidedWorkflows guidedWorkflows;

    /**
     * Capabilities the last {@code initialize} declared, kept for callers that have no session
     * of their own — the in-process bridge, and any caller of the session-less
     * {@link #processRequest(String)} overloads.
     * <p>
     * The HTTP transport does NOT read this: it hands down the capabilities stored on the
     * SESSION the request arrived on. This slot used to be the only answer, and being
     * server-scoped it meant the last client to initialize decided how every other client's
     * {@code tools/call} was formatted (issue #564).
     * <p>
     * {@code AtomicReference} because initialize and tools/call can be processed on different
     * transport threads. Defaults to {@link ClientCapabilities#ABSENT} so the behaviour before
     * any initialize (and for a client that sends no capabilities) is the permissive default —
     * in particular structuredContent stays emitted.
     */
    private final AtomicReference<ClientCapabilities> clientCapabilities =
        new AtomicReference<>(ClientCapabilities.ABSENT);

    /**
     * Creates a new protocol handler.
     */
    public McpProtocolHandler()
    {
        this("true".equalsIgnoreCase(System.getenv("EDT_MCP_GUIDED_WORKFLOWS")) //$NON-NLS-1$ //$NON-NLS-2$
            ? new GuidedWorkflows(McpToolRegistry.getInstance()) : null);
    }

    McpProtocolHandler(GuidedWorkflows guidedWorkflows)
    {
        this.toolRegistry = McpToolRegistry.getInstance();
        this.guidedWorkflows = guidedWorkflows;
    }

    /**
     * The capabilities declared by the connected client in its last
     * {@code initialize}, never {@code null} (defaults to
     * {@link ClientCapabilities#ABSENT}). Exposed so current and future protocol
     * features can gate on what the client said it supports.
     *
     * @return the stored client capabilities
     */
    public ClientCapabilities getClientCapabilities()
    {
        return clientCapabilities.get();
    }
    
    /**
     * Processes an MCP JSON-RPC request. This is the single choke point through
     * which EVERY MCP message (initialize / tools/list / tools/call / notifications
     * / ping / resources) flows, so the request/response HISTORY recorder (#254) is
     * hooked here — once per message, in a {@code finally}, and strictly guarded so
     * it can never alter the returned response nor propagate a failure onto the wire
     * path. Dispatch bytes are preserved unless an open-dialog notice is attached.
     * <p>
     * The request is parsed ONCE here and the parsed form is reused for both dispatch
     * and the recorder, so a large tool-call payload is never parsed twice on this hot
     * path — {@link #dispatch} takes the already-parsed request and the
     * {@code finally} reads method/toolName from it instead of re-parsing.
     *
     * @param requestBody the JSON request body
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody)
    {
        // The clock starts BEFORE the parse, because deserializing a multi-megabyte
        // tool-call payload is part of the exchange the history reports.
        long startNanos = System.nanoTime();
        // Parse once at the choke point; parse() swallows a JSON syntax error and
        // returns null, and dispatch() treats a null request as an invalid request —
        // exactly as before, when the parse happened inside dispatch.
        return processRequest(requestBody, parse(requestBody), startNanos);
    }

    /**
     * Same, for a caller that has already parsed the body — the HTTP transport parses it to
     * decide which path the request takes, and hands the result down instead of parsing twice.
     * The raw body is still needed: it is what the history recorder stores.
     * <p>
     * The caller also hands down WHEN it started, taken before its own parse: the recorded
     * duration is the whole exchange, and a transport that parses first must not be able to
     * hide its parse time from the history.
     *
     * @param requestBody the JSON request body
     * @param request the body parsed by the caller, or {@code null} on a JSON syntax error
     *            (dispatched as an invalid request, exactly like a parse failure here)
     * @param startNanos {@link System#nanoTime()} as read by the caller before it parsed
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos)
    {
        return processRequest(requestBody, request, startNanos, null);
    }

    /**
     * Same, for the HTTP transport, which knows WHICH client this request belongs to and hands
     * down the capabilities that client declared at its own {@code initialize}.
     * <p>
     * A {@code null} here means "no session behind this call" - the in-process bridge, and every
     * caller that predates sessions - and falls back to the server-scoped slot, which is what
     * those callers have always been formatted by.
     *
     * @param requestBody the JSON request body
     * @param request the body parsed by the caller, or {@code null} on a JSON syntax error
     * @param startNanos {@link System#nanoTime()} as read by the caller before it parsed
     * @param sessionCapabilities the capabilities of the session this request arrived on, or
     *            {@code null} to use the server-scoped ones
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities)
    {
        return processRequest(requestBody, request, startNanos, sessionCapabilities, null);
    }

    /** Uses a per-call completion sink when transport owns selection of the client response. */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, java.util.function.Consumer<String> completion)
    {
        return processRequest(requestBody, request, startNanos, sessionCapabilities, completion, null);
    }

    /** Dispatches with an already acquired execution lease, held by the caller until this returns. */
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, java.util.function.Consumer<String> completion,
        HeadlessLifetime.Lease execution)
    {
        String response = null;
        try
        {
            boolean reportDialogs = shouldReportDialogNotice(request);
            if (reportDialogs)
            {
                EdtDialogs.getInstance().ensureInstalled();
            }
            response = dispatch(requestBody, request,
                sessionCapabilities != null ? sessionCapabilities : clientCapabilities.get(), execution);
            if (reportDialogs)
            {
                response = appendDialogNotice(response, dialogNotice());
            }
        }
        finally
        {
            // Record this exchange into the in-memory history at the choke point.
            // Best-effort and strictly non-intrusive: a recorder failure, a
            // null/unparseable request, a notification's null response, or a missing
            // plugin context (Activator.getDefault()==null during a shutdown race or
            // in a headless unit test) are ALL swallowed here so the selected response is unchanged.
            try
            {
                long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
                String method = request != null ? request.getMethod() : null;
                String toolName = (request != null && McpConstants.METHOD_TOOLS_CALL.equals(method))
                    ? request.getToolName() : null;
                if (completion != null)
                {
                    completion.accept(response);
                }
                else
                {
                    recordToHistory(method, toolName, requestBody, response, durationMs);
                }
            }
            catch (Exception recordingFailure) // NOSONAR: history recording must never break a call
            {
                // Intentionally swallowed — the wire path must be unaffected by the
                // recorder (see the contract above).
            }

            // Counted in its OWN guard, not the recorder's: the recorder is allowed to
            // fail (a supported, tested path), and sharing one catch let a recorder
            // failure silently stop the status bar from counting.
            try
            {
                countRequest();
            }
            catch (Exception countingFailure) // NOSONAR: the counter must never break a call
            {
                // Same contract as the recorder above.
            }
        }
        return response;
    }

    /**
     * Counts one processed request for the status bar, at the same choke point as the
     * history.
     * <p>
     * It deliberately does NOT live in the HTTP handler: requests also arrive through
     * the in-process bridge, and counting them at the transport made the status bar
     * stand still while Workmate was driving tool after tool. Package-private and
     * overridable so the guard around it is unit-testable; a missing plugin context
     * (shutdown race, headless test) is tolerated exactly like the recorder above.
     */
    void countRequest()
    {
        Activator activator = Activator.getDefault();
        if (activator != null)
        {
            McpServer server = activator.getMcpServer();
            if (server != null)
            {
                server.incrementRequestCount();
            }
        }
    }

    /**
     * Appends one recorded exchange to the shared in-memory {@link McpCallHistory}
     * at the choke point. Delegates to the history singleton, tolerating a
     * {@code null} singleton (e.g. the plugin is not active). Package-private and
     * overridable so the guard around it in {@link #processRequest} is unit-testable
     * without a live history buffer. The argument order mirrors
     * {@link com.ditrix.edt.mcp.server.history.McpCallRecord} (minus its
     * recorder-stamped timestamp).
     *
     * @param method the JSON-RPC method (may be {@code null} for an unparseable request)
     * @param toolName the tool name for a {@code tools/call}, else {@code null}
     * @param requestJson the raw request body (may be {@code null})
     * @param responseJson the response body, or {@code null} for a notification
     * @param durationMs the wall-clock exchange duration in milliseconds
     */
    void recordToHistory(String method, String toolName, String requestJson, String responseJson,
        long durationMs)
    {
        McpCallHistory history = McpCallHistory.getInstance();
        if (history != null)
        {
            history.record(method, toolName, requestJson, responseJson, durationMs);
        }
    }

    /**
     * Dispatches a parsed MCP JSON-RPC request to the matching handler and returns
     * the serialized response. Split out of {@link #processRequest} so it can be
     * wrapped with the history recorder without altering any dispatch behaviour; it
     * takes the already-parsed request ({@code null} for an unparseable body) so the
     * body is parsed only once at the choke point. Never throws: every error is turned
     * into a JSON-RPC error response here.
     *
     * @param requestBody the request as received, from which a message that cannot be dispatched is answered
     * @param request the parsed JSON-RPC request, or {@code null} for an unparseable
     *        body (handled as an invalid request)
     * @param capabilities the capabilities of the client this request belongs to (its session's,
     *        or the server-scoped ones for a caller with no session)
     * @return JSON response with correct id from request ({@code null} for a
     *         notification answered with 202 Accepted)
     */
    private String dispatch(String requestBody, JsonRpcRequest request, ClientCapabilities capabilities,
        HeadlessLifetime.Lease execution)
    {
        // Per JSON-RPC 2.0: when the id cannot be determined (parse error /
        // invalid request) the error response id MUST be null. A real id from
        // the parsed request overwrites this below.
        Object requestId = null;

        try
        {
            if (request != null)
            {
                requestId = request.getId();
            }

            if (request == null || !request.isValid())
            {
                // The answer every transport gives a message it cannot dispatch.
                return JsonRpcRequest.refusal(requestBody);
            }
            String refused = request.answerBeforeDispatch();
            if (refused != null)
            {
                return refused;
            }

            String method = request.getMethod();
            
            // Check for initialize method
            if (McpConstants.METHOD_INITIALIZE.equals(method))
            {
                // Per spec: echo back the client's requested protocol version if it is a
                // known/supported version; otherwise, fall back to our latest version.
                String clientVersion = request.getStringParam("protocolVersion"); //$NON-NLS-1$
                // Mirror the version handling for the client's declared capabilities:
                // read the optional "capabilities" object from the same params and
                // store it server-scoped so later tools/call (and future protocol
                // features) can gate on it. Absent / malformed capabilities resolve
                // to ClientCapabilities.ABSENT, which keeps every default permissive.
                clientCapabilities.set(parseClientCapabilities(request));
                return buildInitializeResponse(requestId, clientVersion);
            }
            
            // Check for initialized notification (no response needed, but return 202)
            if (McpConstants.METHOD_INITIALIZED.equals(method))
            {
                return null; // Signal for 202 Accepted with no body
            }
            
            // Check for tools/list method
            if (McpConstants.METHOD_TOOLS_LIST.equals(method))
            {
                return buildToolsListResponse(requestId, capabilities);
            }
            
            // Check for tools/call method
            if (McpConstants.METHOD_TOOLS_CALL.equals(method))
            {
                return handleToolCall(request, requestId, capabilities, execution);
            }

            if ("resources/templates/list".equals(method) && guidedWorkflows == null) //$NON-NLS-1$
            {
                JsonObject result = new JsonObject();
                result.add("resourceTemplates", new JsonArray()); //$NON-NLS-1$
                return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
            }

            if (guidedWorkflows != null && guidedWorkflows.handles(request))
            {
                try
                {
                    return GsonProvider.toJson(JsonRpcResponse.success(requestId, guidedWorkflows.handle(request)));
                }
                catch (GuidedWorkflows.RequestError e)
                {
                    return JsonRpcResponse.errorEnvelope(requestId, e.code(), e.getMessage());
                }
            }

            // Check for resources/list method (serves the per-tool guide:// docs)
            if (McpConstants.METHOD_RESOURCES_LIST.equals(method))
            {
                return buildResourcesListResponse(requestId);
            }

            // Check for resources/read method (returns one guide:// Markdown body)
            if (McpConstants.METHOD_RESOURCES_READ.equals(method))
            {
                return handleResourcesRead(request, requestId);
            }

            // Ping utility (MCP basic utilities): a connection-health check that takes no
            // params and MUST respond promptly with an empty result object.
            if (McpConstants.METHOD_PING.equals(method))
            {
                return GsonProvider.toJson(JsonRpcResponse.success(requestId, new JsonObject()));
            }

            // A notification is never answered, not even with an error (JSON-RPC 2.0, section 4.1). Any other message
            // without an id was refused above, so what is left without one is a notifications/* method.
            if (request.isNotification())
            {
                return null;
            }

            return JsonRpcResponse.methodNotFound(requestId);
        }
        catch (Exception e)
        {
            Activator.logError("Error processing MCP request", e); //$NON-NLS-1$
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INTERNAL, e.getMessage());
        }
    }
    
    /**
     * Parses a JSON-RPC request, keeping its id as written. Shared by both the protocol
     * dispatch path ({@link #processRequest}) and the transport's interruptible
     * tool executor, so JSON id/name extraction lives in one place.
     *
     * @param requestBody the raw request body
     * @return the parsed request, or {@code null} on a JSON syntax error
     */
    public JsonRpcRequest parse(String requestBody)
    {
        try
        {
            return JsonRpcRequest.fromJson(requestBody);
        }
        catch (JsonSyntaxException e)
        {
            // The client's mistake, answered with a refusal: not a server error. The body is client data and is not
            // logged.
            Activator.logInfo("Refused a message that is not a readable JSON-RPC request"); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Handles a tools/call request.
     */
    private String handleToolCall(JsonRpcRequest request, Object requestId, ClientCapabilities capabilities,
        HeadlessLifetime.Lease execution)
    {
        String toolName = request != null ? request.getToolName() : null;
        if (toolName == null || toolName.isBlank())
        {
            return JsonRpcResponse.noToolName(requestId);
        }
        
        // Find tool by name
        IMcpTool tool = toolRegistry.getTool(toolName);
        if (tool == null)
        {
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
        if (HostKind.current() != HostKind.HEADLESS && !toolRegistry.isToolEnabled(toolName))
        {
            String msg = "Tool '" + toolName + "' is disabled by the user. " //$NON-NLS-1$ //$NON-NLS-2$
                + AgentTexts.askUserThenRetry("enable it if this functionality is " //$NON-NLS-1$
                    + "needed: EDT Preferences \u2192 MCP Server \u2192 Tools tab \u2192 check '" + toolName + "'") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN; //$NON-NLS-1$
            return JsonRpcResponse.toolRefusal(requestId, msg);
        }
        
        // A value a tool's reader would silently drop or replace is refused before anything runs.
        String invalid = ToolArgumentValidator.validate(tool.getName(), tool.getInputSchema(),
            request.getArguments());
        if (invalid != null)
        {
            Activator.logInfo("Refused tools/call " + tool.getName() + ": invalid arguments"); //$NON-NLS-1$ //$NON-NLS-2$
            return buildToolCallResponse(tool, ToolResult.error(invalid).toJson(), null,
                capabilities.plainTextModeOr(isPlainTextMode()), requestId, extractToolParams(request), capabilities);
        }

        // A top-level argument the schema does not declare is a typo the tool's reader would never see: a tool that
        // can change anything is refused before it runs, a read-only one runs and says what it ignored.
        List<String> unknown = UnknownArguments.find(tool.getName(), tool.getInputSchema(), request.getArguments());
        if (!unknown.isEmpty() && !UnknownArguments.isReadOnly(tool))
        {
            Activator.logInfo("Refused tools/call " + tool.getName() + ": unknown arguments"); //$NON-NLS-1$ //$NON-NLS-2$
            return buildToolCallResponse(tool,
                ToolResult.error(UnknownArguments.refusal(tool.getName(), tool.getInputSchema(), unknown)).toJson(),
                null, capabilities.plainTextModeOr(isPlainTextMode()), requestId, extractToolParams(request),
                capabilities);
        }

        Activator.logInfo("Processing tools/call: " + tool.getName()); //$NON-NLS-1$

        // Extract parameters from request arguments
        Map<String, String> params = extractToolParams(request);
        
        McpServer server = Activator.getDefault() != null ? Activator.getDefault().getMcpServer() : null;
        com.ditrix.edt.mcp.server.ActiveToolCall call = server != null ? server.getExecutingToolCall() : null;

        // Execute the tool (timed + logged + status-bar cleared in one place).
        String result;
        try
        {
            result = executeToolTimed(tool, params, server, call, projectNameArgument(request), execution);

            // PII redaction (#242): the single wire-serialization choke point.
            // A no-op unless redaction is enabled AND the tool is flagged returnsInfobaseData -
            // returns the same reference otherwise, so output stays byte-identical.
            result = PiiRedactor.redactIfEnabled(tool, params, result);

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
            return buildToolCallResponse(tool, result, signal, plainTextMode, requestId, params, capabilities);
        }
        catch (NotAdmittedException e)
        {
            // The same refusal a transport gives at its own admission, through the same delivery.
            return shuttingDownResponse(requestId);
        }
        catch (RuntimeException e)
        {
            // The operation may have begun: answered and logged as every failure after dispatch is, never as a plain error.
            Log.quietly("Tool execution failed: " + tool.getName(), e); //$NON-NLS-1$
            return JsonRpcResponse.executionFailed(requestId, e);
        }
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
    private String executeToolTimed(IMcpTool tool, Map<String, String> params, McpServer server,
        com.ditrix.edt.mcp.server.ActiveToolCall call, String projectName, HeadlessLifetime.Lease execution)
    {
        String result = null;
        long startNanos = System.nanoTime();
        boolean threw = true;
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

            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            // A thrown exception (escaping execute, contract violation) counts as an
            // error outcome; otherwise reuse the same JSON-error detection the
            // response path uses so the logged outcome matches the wire isError.
            boolean isError = threw || isJsonErrorPayload(result);
            // On a tool-level failure the error payload is diverted into an isError
            // response and would otherwise leave no server-side trace of WHY it
            // failed. Log the extracted message once (WARNING) alongside the
            // outcome=error completion line so an operator can see the cause.
            if (isError)
            {
                Log.warning(formatErrorLogLine(tool.getName(), extractErrorMessage(result)));
            }
            logToolCallCompletion(tool.getName(), elapsedMs, isError, params);
        }
    }

    /**
     * Builds the tools/call response from the raw tool {@code result}, dispatching on
     * the tool's declared {@link IMcpTool.ResponseType}. Holds the per-type delivery
     * logic extracted verbatim from {@link #handleToolCall}: signal augmentation, the
     * plain-text fallback, the structuredContent capability gate (JSON), and the
     * error-diversion to a structured JSON error (non-JSON types). Returns the same
     * response in the same case as the original inline switch.
     *
     * @param tool the resolved tool
     * @param result the raw tool result payload (may be augmented per type)
     * @param signal a user signal raised during execution, or {@code null}
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param requestId the JSON-RPC request id to echo
     * @param params the tool params (used only for the result file name)
     * @param capabilities the calling client's declared capabilities, consulted by the JSON path
     * @return the serialized JSON-RPC response
     */
    private String buildToolCallResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params, ClientCapabilities capabilities)
    {
        // Per-call response type: a tool whose caller can choose the output format (e.g.
        // list_projects' format=md|json) decides from the arguments; every other tool falls back to
        // its fixed getResponseType().
        switch (tool.getResponseType(params))
        {
            case JSON:
                return buildJsonToolResponse(tool, result, signal, plainTextMode, requestId, capabilities);
            case MARKDOWN:
                return buildMarkdownToolResponse(tool, result, signal, plainTextMode, requestId,
                    params);
            case YAML:
                return buildYamlToolResponse(tool, result, signal, plainTextMode, requestId, params);
            case IMAGE:
                return buildImageToolResponse(tool, result, requestId, params);
            case TEXT:
            default:
                return buildTextToolResponse(tool, result, signal, requestId);
        }
    }

    /**
     * Delivers a {@code ResponseType.MARKDOWN} tools/call result, holding the MARKDOWN-case
     * logic extracted verbatim from {@link #buildToolCallResponse}: a {@code ToolResult.error}
     * JSON payload is diverted to a structured JSON error (machine-detectable regardless of
     * the declared response type); otherwise a user signal is appended as markdown, plain-text
     * mode delivers the body as text, and the default is an embedded {@code text/markdown}
     * resource. Returns the same response in the same case as the original inline branch.
     */
    private String buildMarkdownToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params)
    {
        // A ToolResult.error JSON payload is delivered as a structured JSON
        // error (isError:true) instead of a markdown resource, so failures
        // are machine-detectable regardless of the declared response type.
        if (isJsonErrorPayload(result))
        {
            return buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        // Append user signal as markdown
        if (signal != null)
        {
            result = addUserSignalToMarkdown(result, signal);
        }
        // In plain text mode, return markdown as plain text instead of embedded resource
        if (plainTextMode)
        {
            return buildToolCallTextResponse(result, requestId);
        }
        String fileName = tool.getResultFileName(params);
        return buildToolCallResourceResponse(result, MIME_TEXT_MARKDOWN, fileName, requestId);
    }

    /**
     * Delivers a {@code ResponseType.YAML} tools/call result, holding the YAML-case logic
     * extracted verbatim from {@link #buildToolCallResponse}: same delivery as
     * {@link #buildMarkdownToolResponse} (error diversion, signal append, plain-text
     * fallback) but the signal banner uses the YAML comment form and the embedded resource
     * advertises a {@code text/yaml} mimeType so it agrees with the {@code .yaml} resource
     * URI and body. Returns the same response in the same case as the original inline branch.
     */
    private String buildYamlToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, Map<String, String> params)
    {
        // Same delivery as MARKDOWN (error diversion, signal append, plain
        // text fallback) but the embedded resource advertises a YAML
        // mimeType so it agrees with the .yaml resource URI and the body.
        if (isJsonErrorPayload(result))
        {
            return buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        if (signal != null)
        {
            result = result + "\n\n---\n# USER SIGNAL: " + signal.getMessage();
        }
        if (plainTextMode)
        {
            return buildToolCallTextResponse(result, requestId);
        }
        String yamlFileName = tool.getResultFileName(params);
        return buildToolCallResourceResponse(result, "text/yaml", yamlFileName, requestId); //$NON-NLS-1$
    }

    /**
     * Delivers a {@code ResponseType.IMAGE} tools/call result, holding the IMAGE-case logic
     * extracted verbatim from {@link #buildToolCallResponse}: an error payload is diverted to
     * a structured JSON error; otherwise the (base64) image is returned as an embedded
     * {@code image/png} resource blob — plain-text mode and user signals are ignored for
     * images. Returns the same response in the same case as the original inline branch.
     */
    private String buildImageToolResponse(IMcpTool tool, String result, Object requestId,
        Map<String, String> params)
    {
        // Images always returned as embedded resource (ignore plain text mode)
        // For images, user signals are ignored
        if (isJsonErrorPayload(result))
        {
            return buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        String imageFileName = tool.getResultFileName(params);
        return buildToolCallResourceBlobResponse(result, "image/png", imageFileName, requestId); //$NON-NLS-1$
    }

    /**
     * Delivers a {@code ResponseType.TEXT} (and default) tools/call result, holding the
     * TEXT-case logic extracted verbatim from {@link #buildToolCallResponse}: an error payload
     * is diverted to a structured JSON error; otherwise a user signal is appended as plain
     * text and the body is delivered as a text result. Returns the same response in the same
     * case as the original inline branch.
     */
    private String buildTextToolResponse(IMcpTool tool, String result, UserSignal signal,
        Object requestId)
    {
        // See MARKDOWN: a ToolResult.error JSON payload is delivered as a
        // structured JSON error regardless of the declared response type.
        if (isJsonErrorPayload(result))
        {
            return buildToolCallJsonResponse(result, requestId, tool.getName());
        }
        // Append user signal as text
        if (signal != null)
        {
            result = result + "\n\n---\nUSER SIGNAL: " + signal.getMessage();
        }
        return buildToolCallTextResponse(result, requestId);
    }

    /**
     * Builds the {@code ResponseType.JSON} tools/call response, holding the JSON-case
     * logic extracted verbatim from {@link #handleToolCall}: a user signal is merged in
     * as a {@code userSignal} field; plain-text mode delivers the payload as text; the
     * structuredContent capability gate suppresses structured content only when the
     * client explicitly opted out (default keeps it). Returns the same response in the
     * same case as the original inline {@code JSON} branch.
     *
     * @param tool the resolved tool (its name is used for the JSON response)
     * @param result the raw JSON tool result payload
     * @param signal a user signal raised during execution, or {@code null}
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param requestId the JSON-RPC request id to echo
     * @param capabilities the calling client's declared capabilities; only an explicit opt-out
     *        here suppresses the structured payload
     * @return the serialized JSON-RPC response
     */
    private String buildJsonToolResponse(IMcpTool tool, String result, UserSignal signal,
        boolean plainTextMode, Object requestId, ClientCapabilities capabilities)
    {
        // For JSON, add signal as a separate field if present
        if (signal != null)
        {
            // Parse JSON and add userSignal field
            result = addUserSignalToJson(result, signal);
        }
        return deliverJson(result, tool.getName(), plainTextMode, requestId, capabilities);
    }

    /**
     * Puts a JSON payload into the channels this client reads. The only case that drops
     * structuredContent is the client's own opt-out, which tools/list reads too - see
     * {@link #jsonDeliveryFor}.
     */
    private String deliverJson(String result, String toolName, boolean plainTextMode, Object requestId,
        ClientCapabilities capabilities)
    {
        switch (jsonDeliveryFor(plainTextMode, capabilities))
        {
            case TEXT_ONLY:
                return buildTextOnlyJsonResponse(result, requestId);
            case TEXT_PAYLOAD_AND_STRUCTURED:
                return buildPlainTextJsonResponse(result, requestId);
            case STRUCTURED:
            default:
                return buildToolCallJsonResponse(result, requestId, toolName);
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
     * Delivers a JSON tool payload as TEXT (no {@code structuredContent}) for the two suppression
     * cases on the JSON path - plain-text mode and a client that opted out of structuredContent -
     * while PRESERVING the tool-level outcome: a {@code ToolResult.error} payload keeps
     * {@code isError:true} with the real message in the text channel, so a suppressed structured
     * payload can never make a failure look like a success. A success is delivered exactly as before.
     *
     * @param result the tool's JSON payload
     * @param requestId the JSON-RPC request id to echo
     * @return the serialized JSON-RPC response
     */
    private String buildTextOnlyJsonResponse(String result, Object requestId)
    {
        if (!isJsonErrorPayload(result))
        {
            return buildToolCallTextResponse(result, requestId);
        }
        ToolCallResult errorResult = ToolCallResult.errorText(JsonParser.parseString(result));
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, errorResult));
    }

    /**
     * Delivers a JSON tool payload in BOTH channels: the whole payload as text, for a client that
     * reads only {@code content[0].text}, and the same payload as {@code structuredContent}, for a
     * client that enforces the declared {@code outputSchema}. A {@code ToolResult.error} payload
     * keeps {@code isError:true}, so the text-reading client still sees a failure as one.
     *
     * @param result the tool's JSON payload
     * @param requestId the JSON-RPC request id to echo
     * @return the serialized JSON-RPC response
     */
    private String buildPlainTextJsonResponse(String result, Object requestId)
    {
        ToolCallResult payload =
            ToolCallResult.textWithStructured(JsonParser.parseString(result), isJsonErrorPayload(result));
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, payload));
    }
    
    /** Which channels a JSON tool's payload is delivered in. See {@link #jsonDeliveryFor}. */
    enum JsonDelivery
    {
        /** structuredContent carries the payload; the text channel gets a bounded digest. */
        STRUCTURED,
        /** Both channels carry the whole payload (plain-text mode). */
        TEXT_PAYLOAD_AND_STRUCTURED,
        /** Only the text channel; the client refused structuredContent. */
        TEXT_ONLY
    }

    /**
     * How a JSON tool's payload is delivered for this call.
     * <p>
     * Two responses have to agree: {@code tools/call} fills {@code structuredContent}, and
     * {@code tools/list} advertises an {@code outputSchema} declaring its shape. MCP binds them -
     * a tool that declares an output schema must return structured content - and a client that
     * enforces the binding throws the whole call away, which is what Cursor's
     * {@code -32600 "has an output schema but did not return structured content"} is (#574).
     * </p>
     * <p>
     * So exactly ONE input may withhold structuredContent, and it is the client's own explicit
     * {@code experimental.structuredContent:false}: it is declared at initialize and cannot change
     * for the life of that session, so a schema advertised to that client is never contradicted by
     * a later call. {@link #advertisesOutputSchema} reads the same input, and nothing else.
     * </p>
     * <p>
     * Plain-text mode is deliberately NOT such an input, though it used to be. It exists because
     * some clients read only {@code content[0].text} (#39), so it moves the payload INTO the text
     * channel - it has no reason to take it out of the structured one, and doing so tied the
     * advertised schema to a preference the user can flip mid-session, which no notification can
     * make safe for a client that has already been given the list.
     * </p>
     *
     * @param plainTextMode whether Cursor-compatible plain-text mode is enabled
     * @param capabilities the capabilities the client declared, never {@code null}
     * @return the delivery for this call
     */
    static JsonDelivery jsonDeliveryFor(boolean plainTextMode, ClientCapabilities capabilities)
    {
        if (!capabilities.allowsStructuredContent())
        {
            return JsonDelivery.TEXT_ONLY;
        }
        return plainTextMode ? JsonDelivery.TEXT_PAYLOAD_AND_STRUCTURED : JsonDelivery.STRUCTURED;
    }

    /**
     * Whether {@code tools/list} may advertise a JSON tool's {@code outputSchema} to this client.
     * <p>
     * True exactly when {@link #jsonDeliveryFor} will produce structuredContent, for every value of
     * the other input - which is what makes the promise keepable. A test pins that equivalence.
     * </p>
     *
     * @param capabilities the capabilities the client declared, never {@code null}
     * @return {@code true} when the schema may be advertised
     */
    static boolean advertisesOutputSchema(ClientCapabilities capabilities)
    {
        return capabilities.allowsStructuredContent();
    }

    /**
     * Reads the Cursor-compatibility plain-text preference.
     * <p>
     * {@code Activator.getDefault()} can be null during a shutdown race; in that case this falls
     * back to the safe default (structured content, not plain text).
     * </p>
     *
     * @return {@code true} when plain-text mode is enabled
     */
    private static boolean isPlainTextMode()
    {
        return Activator.getDefault() != null
            && Activator.getDefault().getPreferenceStore().getBoolean(PreferenceConstants.PREF_PLAIN_TEXT_MODE);
    }

    /**
     * Emits the single per-call completion log line. Routed to WARNING when the
     * outcome is an error or the call was slow (so an operator sees it without
     * enabling debug), INFO otherwise. The line content is produced by the pure
     * {@link #formatCompletionLine(String, long, boolean)} so it can be unit-tested.
     *
     * @param toolName the tool name
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @param params the caller-supplied tool arguments
     */
    private void logToolCallCompletion(String toolName, long elapsedMs, boolean isError, Map<String, String> params)
    {
        String line = formatCompletionLine(toolName, elapsedMs, isError);
        if (isWarnWorthy(elapsedMs, isError, params))
        {
            Log.warning(line);
        }
        else
        {
            Log.info(line);
        }
    }

    /**
     * Pure classifier: a completion is logged at WARNING when it failed or when it
     * exceeded {@link #SLOW_TOOL_CALL_MS}. Exposed (package-private) for testing.
     *
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @return {@code true} if the completion should be logged at WARNING
     */
    static boolean isWarnWorthy(long elapsedMs, boolean isError)
    {
        return isWarnWorthy(elapsedMs, isError, Map.of());
    }

    static boolean isWarnWorthy(long elapsedMs, boolean isError, Map<String, String> params)
    {
        if (isError)
        {
            return true;
        }
        int waitSeconds = 0;
        try
        {
            waitSeconds = JsonUtils.extractStrictInt(params, "waitSeconds", 0, 0, Integer.MAX_VALUE); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            // Invalid arguments do not excuse a slow call.
        }
        return elapsedMs - waitSeconds * 1000L >= SLOW_TOOL_CALL_MS;
    }

    /**
     * Pure formatter for the per-call completion log line. Kept side-effect-free so
     * the content (tool name, duration, outcome) is unit-testable without a live log.
     *
     * @param toolName the tool name (may be {@code null})
     * @param elapsedMs wall-clock duration in milliseconds
     * @param isError whether the call ended in an error outcome
     * @return the formatted completion line
     */
    static String formatCompletionLine(String toolName, long elapsedMs, boolean isError)
    {
        return "Completed tools/call: " + toolName //$NON-NLS-1$
            + " in " + elapsedMs + "ms" //$NON-NLS-1$ //$NON-NLS-2$
            + ", outcome=" + (isError ? "error" : "ok"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Pure formatter for the per-call error log line emitted (once, at WARNING) when
     * a tools/call ends in an error outcome. Carries the tool name plus the error
     * message extracted from the diverted payload so an operator can see WHY a call
     * failed (the completion line only records {@code outcome=error}). Kept
     * side-effect-free so its content is unit-testable without a live log.
     *
     * @param toolName the tool name (may be {@code null})
     * @param errorMessage the extracted error message (may be {@code null} or empty)
     * @return the formatted error line
     */
    static String formatErrorLogLine(String toolName, String errorMessage)
    {
        String detail = (errorMessage == null || errorMessage.isEmpty())
            ? "(no message)" //$NON-NLS-1$
            : errorMessage;
        return "Failed tools/call: " + toolName + " - " + detail; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Pure extractor of a human-readable error message from a tool result payload.
     * Reads the {@code error} field of a {@code ToolResult.error} JSON payload
     * (string error, or an object/array error rendered back to its JSON text);
     * returns {@code null} when the payload is not a JSON object, has no usable
     * {@code error} field, or cannot be parsed (e.g. a thrown exception left no
     * payload). Never throws. Does not handle secrets: tool error messages must not
     * embed the auth token, which is enforced at the source, not here.
     *
     * @param result the tool result string (may be {@code null})
     * @return the extracted error message, or {@code null} if none is available
     */
    static String extractErrorMessage(String result)
    {
        if (result == null || result.isEmpty())
        {
            return null;
        }

        try
        {
            JsonElement element = JsonParser.parseString(result);
            if (!element.isJsonObject())
            {
                return null;
            }

            com.google.gson.JsonObject obj = element.getAsJsonObject();
            if (!obj.has(McpKeys.ERROR))
            {
                return null;
            }

            JsonElement error = obj.get(McpKeys.ERROR);
            if (error.isJsonNull())
            {
                return null;
            }
            if (error.isJsonPrimitive())
            {
                return error.getAsString();
            }
            // An object/array error: keep the structured detail as its JSON text.
            return error.toString();
        }
        catch (Exception e)
        {
            return null;
        }
    }

    /**
     * Adds user signal to a JSON result string using Gson for proper JSON handling.
     */
    String addUserSignalToJson(String jsonResult, UserSignal signal)
    {
        try
        {
            // Parse the original JSON
            JsonElement element = JsonParser.parseString(jsonResult);
            if (element.isJsonObject())
            {
                com.google.gson.JsonObject jsonObject = element.getAsJsonObject();
                
                // Create userSignal object
                com.google.gson.JsonObject signalObject = new com.google.gson.JsonObject();
                signalObject.addProperty("type", signal.getType().name());
                signalObject.addProperty("message", boundedUserSignalMessage(signal.getMessage()));
                
                // Add to result
                jsonObject.add("userSignal", signalObject);
                
                return GsonProvider.toJson(jsonObject);
            }
        }
        catch (Exception e)
        {
            Activator.logError("Failed to add user signal to JSON", e);
        }
        return jsonResult;
    }

    static String addUserSignalToMarkdown(String markdown, UserSignal signal)
    {
        return markdown + "\n\n---\n**USER SIGNAL:** " //$NON-NLS-1$
            + boundedUserSignalMessage(signal.getMessage());
    }

    private static String boundedUserSignalMessage(String message)
    {
        if (message == null || message.length() <= MAX_USER_SIGNAL_MESSAGE_CHARS)
        {
            return message;
        }
        int end = DcsXmlCodec.safeEndAtOrBefore(message, 0,
            MAX_USER_SIGNAL_MESSAGE_CHARS - USER_SIGNAL_ELLIPSIS.length());
        return message.substring(0, end)
            + USER_SIGNAL_ELLIPSIS;
    }
    
    /**
     * Extracts tool parameters from request.
     */
    private Map<String, String> extractToolParams(JsonRpcRequest request)
    {
        Map<String, String> params = new HashMap<>();
        
        Map<String, Object> arguments = request != null ? request.getArguments() : null;
        if (arguments == null)
        {
            return params;
        }
        
        // Convert all arguments to strings
        for (Map.Entry<String, Object> entry : arguments.entrySet())
        {
            Object value = entry.getValue();
            if (value != null)
            {
                if (value instanceof List || value instanceof Map)
                {
                    // Serialize complex types back to JSON
                    params.put(entry.getKey(), GsonProvider.toJson(value));
                }
                else
                {
                    params.put(entry.getKey(), value.toString());
                }
            }
        }
        
        return params;
    }
    
    /**
     * Builds initialize response.
     * Echoes back the client's requested protocol version (per spec) only when it
     * is one this server supports ({@link McpConstants#SUPPORTED_VERSIONS}); for an
     * unsupported (e.g. future) or missing version, responds with our latest
     * supported version ({@link McpConstants#PROTOCOL_VERSION}) so the client can
     * decide whether it can proceed.
     */
    private String buildInitializeResponse(Object requestId, String clientVersion)
    {
        // Echo the client's version only if we actually support it; otherwise
        // negotiate down to our latest supported version.
        String version = McpConstants.isSupportedVersion(clientVersion)
            ? clientVersion : McpConstants.PROTOCOL_VERSION;
        InitializeResult result = new InitializeResult(
            version,
            McpConstants.SERVER_NAME,
            McpConstants.PLUGIN_VERSION,
            McpConstants.AUTHOR
        );
        if (guidedWorkflows != null)
        {
            result.getCapabilities().enableGuidedWorkflows(version);
        }
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
    }

    /**
     * Reads the optional {@code capabilities} object from an initialize request's
     * params and wraps it in a {@link ClientCapabilities} holder. Gson deserializes
     * the nested object into a {@code Map}, so it is converted back to a Gson tree
     * for a uniform inspection API. Never throws: a missing, {@code null}, or
     * malformed (non-object) capabilities value yields {@link ClientCapabilities#ABSENT}
     * so the permissive default behaviour is preserved.
     *
     * <p>Public and static because the HTTP transport parses the same initialize request to
     * store the capabilities on the SESSION it is about to issue: reading them back off this
     * handler afterwards would race a second client's initialize for the one slot, which is
     * the very confusion per-session capabilities exist to end.</p>
     *
     * @param request the parsed initialize request (may be {@code null})
     * @return the parsed capabilities, never {@code null}
     */
    public static ClientCapabilities parseClientCapabilities(JsonRpcRequest request)
    {
        Map<String, Object> params = request != null ? request.getParams() : null;
        if (params == null)
        {
            return ClientCapabilities.ABSENT;
        }
        Object capabilities = params.get("capabilities"); //$NON-NLS-1$
        if (capabilities == null)
        {
            return ClientCapabilities.ABSENT;
        }
        try
        {
            JsonElement tree = GsonProvider.get().toJsonTree(capabilities);
            // A parsed capabilities object is RETAINED - by the server-scoped slot and, since
            // sessions exist, by every open session - so its size is a per-session memory cost
            // paid on a client's word. A real capabilities object is a few hundred bytes; this
            // ceiling is orders of magnitude above anything a client legitimately declares and
            // far below what a caller could otherwise pin (the whole request-body allowance,
            // times the session cap). Over it, only the flags this server consults are kept.
            int declaredSize = tree.toString().length();
            if (declaredSize > MAX_RETAINED_CAPABILITIES_CHARS)
            {
                Activator.logInfo("Client declared a " + declaredSize //$NON-NLS-1$
                    + "-character capabilities object, over the " + MAX_RETAINED_CAPABILITIES_CHARS //$NON-NLS-1$
                    + "-character limit the server retains; keeping only the flags it consults."); //$NON-NLS-1$
                // NOT the permissive default: the ceiling bounds what is RETAINED, and dropping
                // the object outright would also discard an explicit opt-out the client sent
                // inside it - handing that client the very structuredContent it refused.
                return ClientCapabilities.distill(tree);
            }
            return ClientCapabilities.from(tree);
        }
        catch (RuntimeException e)
        {
            // A malformed capabilities value must not fail initialize; fall back to
            // the permissive default and record why for an operator.
            Activator.logError("Failed to parse client capabilities; using defaults", e); //$NON-NLS-1$
            return ClientCapabilities.ABSENT;
        }
    }

    /**
     * Builds tools/list response dynamically from registry.
     *
     * @param requestId the JSON-RPC request id to echo
     * @param capabilities the calling client's declared capabilities, consulted for the
     *        outputSchema/structuredContent agreement
     * @return the serialized JSON-RPC response
     */
    private String buildToolsListResponse(Object requestId, ClientCapabilities capabilities)
    {
        return GsonProvider.toJson(JsonRpcResponse.success(requestId,
            toolCatalog(toolRegistry.getVisibleTools(), capabilities)));
    }

    /** Shared schema rendering for the live dispatcher and the build-time offline catalog. */
    public static ToolsListResult toolCatalog(java.util.Collection<IMcpTool> tools, ClientCapabilities capabilities)
    {
        ToolsListResult result = new ToolsListResult();
        // Whether this client's tools/call will actually carry structuredContent. It depends only
        // on what the client declared at initialize, which cannot change under it - see
        // jsonDeliveryFor for why nothing mutable is allowed to reach this decision.
        boolean structured = advertisesOutputSchema(capabilities);

        for (IMcpTool tool : tools)
        {
            // Parse inputSchema from JSON string to JsonElement. The SHAPE a call is
            // built from goes over the wire; the prose around it stops here, except the
            // few parameters allowlisted in InputSchemaCompactor — see it for why this
            // reverses what OutputSchemaCompactor's javadoc used to say.
            JsonElement schema =
                InputSchemaCompactor.compact(tool.getName(), JsonParser.parseString(tool.getInputSchema()));
            // A tool may supply explicit annotations; otherwise the central
            // classifier derives the MCP behavioral hints from the tool name.
            Object annotations = tool.getAnnotations() != null
                ? tool.getAnnotations()
                : ToolAnnotationClassifier.classify(tool.getName());
            // JSON tools declare the shape of their structuredContent; other tools
            // return content (not structured data) and leave outputSchema null, in
            // which case the shared Gson omits the field entirely. The shape goes over
            // the wire but its prose does not — see OutputSchemaCompactor for why.
            // ... and it is advertised only to a client whose calls will honour it: one that
            // refused structuredContent gets the payload as text, and a schema promising
            // otherwise makes an enforcing client discard the whole result (#574).
            String outputSchemaJson = structured ? tool.getOutputSchema() : null;
            JsonElement outputSchema = outputSchemaJson != null
                ? OutputSchemaCompactor.compact(JsonParser.parseString(outputSchemaJson))
                : null;
            result.addTool(tool.getName(), tool.getDescription(), schema, annotations, outputSchema);
        }
        
        return result;
    }

    /**
     * Builds the {@code resources/list} response: one MCP resource per enabled tool,
     * each addressing that tool's how-to as {@code guide://<toolName>} with a
     * {@code text/markdown} mimeType. The list mirrors the lean {@code tools/list}
     * surface so a client can pull the full per-tool depth on demand without it
     * being always-loaded. The resource bodies are served by
     * {@link #handleResourcesRead}.
     *
     * @param requestId the JSON-RPC request id to echo
     * @return the serialized JSON-RPC response
     */
    private String buildResourcesListResponse(Object requestId)
    {
        JsonArray resources = new JsonArray();
        for (IMcpTool tool : toolRegistry.getVisibleTools())
        {
            String name = tool.getName();
            JsonObject resource = new JsonObject();
            resource.addProperty("uri", McpConstants.GUIDE_URI_SCHEME + name); //$NON-NLS-1$
            resource.addProperty("name", name + " guide"); //$NON-NLS-1$ //$NON-NLS-2$
            resource.addProperty("description", "Full how-to for " + name); //$NON-NLS-1$ //$NON-NLS-2$
            resource.addProperty("mimeType", MIME_TEXT_MARKDOWN); //$NON-NLS-1$
            resources.add(resource);
        }

        JsonObject result = new JsonObject();
        result.add("resources", resources); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
    }

    /**
     * Handles a {@code resources/read} request for a {@code guide://<toolName>} URI:
     * resolves the tool from the registry and returns its rendered Markdown how-to
     * as a single {@code text/markdown} resource content entry. A URI that is not a
     * {@code guide://} scheme, that names no tool, or that names an unknown tool is
     * answered with a JSON-RPC error (mirroring how an unknown method/tool is
     * reported), not a partial result.
     *
     * @param request the parsed request (its {@code params.uri} is read)
     * @param requestId the JSON-RPC request id to echo
     * @return the serialized JSON-RPC response (result or error)
     */
    private String handleResourcesRead(JsonRpcRequest request, Object requestId)
    {
        String uri = request != null ? request.getStringParam("uri") : null; //$NON-NLS-1$
        if (uri == null || !uri.startsWith(McpConstants.GUIDE_URI_SCHEME))
        {
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
                "Unsupported resource uri: " + uri //$NON-NLS-1$
                    + ". Expected a guide://<toolName> uri (see resources/list)."); //$NON-NLS-1$
        }

        String toolName = uri.substring(McpConstants.GUIDE_URI_SCHEME.length());
        IMcpTool tool = toolRegistry.getTool(toolName);
        if (tool == null)
        {
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
                "Unknown guide resource: " + uri //$NON-NLS-1$
                    + ". Call resources/list (or tools/list) for valid names."); //$NON-NLS-1$
        }

        JsonObject content = new JsonObject();
        content.addProperty("uri", uri); //$NON-NLS-1$
        content.addProperty("mimeType", MIME_TEXT_MARKDOWN); //$NON-NLS-1$
        content.addProperty("text", GuideRenderer.render(tool)); //$NON-NLS-1$

        JsonArray contents = new JsonArray();
        contents.add(content);

        JsonObject result = new JsonObject();
        result.add("contents", contents); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
    }

    /**
     * Builds tool call response for text result.
     * <p>
     * This and {@link #buildToolCallResourceResponse} are the single central point
     * where a tool's human-readable CONTENT TEXT is finalized into a tools/call
     * result, so the absolute output-size guard is always applied here. A tool
     * may bound its own output to preserve rows or supply tool-specific advice.
     * The guard is a pure no-op below its budget, so sub-cap output is byte-for-byte
     * identical to before. It is deliberately NOT applied on the JSON
     * structuredContent path ({@link #buildToolCallJsonResponse}), where the textual
     * content is only a bounded digest and the full data must round-trip intact in
     * structuredContent; nor to the JSON-RPC envelope itself (capping that would
     * corrupt the wire frame).
     */
    private String buildToolCallTextResponse(String result, Object requestId)
    {
        ToolCallResult toolResult = ToolCallResult.text(OutputSizeGuard.cap(result));
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, toolResult));
    }
    
    /**
     * Builds tool call response for JSON result.
     * Uses structuredContent per MCP 2025-11-25. A {@code ToolResult.error} JSON
     * payload (success:false / error field) is flagged with {@code isError:true}
     * so MCP clients can detect a tool-level failure instead of treating every
     * tools/call as successful.
     * <p>
     * On a tool-level failure the human-readable error TEXT channel
     * ({@code content[0].text}) is augmented with a one-line pointer to
     * {@code get_tool_guide("<toolName>")} so a caller that hit a bad/missing
     * parameter is told exactly where to find the full parameter list and examples.
     * This touches ONLY the text shown to the user — {@code structuredContent} and
     * the {@code isError} flag (the machine-readable error semantics) are unchanged.
     *
     * @param jsonResult the tool's JSON payload
     * @param requestId the JSON-RPC request id to echo
     * @param toolName the name of the tool that produced this result (for the hint)
     * @return the serialized JSON-RPC response
     */
    private String buildToolCallJsonResponse(String jsonResult, Object requestId, String toolName)
    {
        // Parse the JSON string to JsonElement for proper nesting
        JsonElement structured = JsonParser.parseString(jsonResult);
        boolean isError = isJsonErrorPayload(jsonResult);
        ToolCallResult toolResult = ToolCallResult.json(structured, isError);
        JsonRpcResponse response = JsonRpcResponse.success(requestId, toolResult);
        if (isError)
        {
            String hinted = appendGuideHintToErrorText(response, toolName);
            if (hinted != null)
            {
                return hinted;
            }
        }
        return GsonProvider.toJson(response);
    }

    /**
     * Appends the guide hint to the error TEXT channel of an already-built
     * tools/call response. Serializes the response, then (only when the failing tool
     * is NOT {@code get_tool_guide}, to avoid suggesting itself) appends
     * {@code  For full parameters and examples, call get_tool_guide("<toolName>").}
     * to {@code result.content[0].text}. The {@code structuredContent} and
     * {@code isError} fields are left untouched: only the human-readable text is
     * changed. Returns {@code null} when no hint applies or the text channel cannot
     * be located, so the caller serializes the unmodified response instead.
     *
     * @param response the built JSON-RPC success envelope carrying the tool result
     * @param toolName the failing tool's name (may be {@code null})
     * @return the re-serialized response with the hint appended, or {@code null}
     *         when no change was made
     */
    private String appendGuideHintToErrorText(JsonRpcResponse response, String toolName)
    {
        // Never suggest get_tool_guide for a get_tool_guide failure (circular).
        if (toolName == null || McpConstants.TOOL_GET_TOOL_GUIDE.equals(toolName))
        {
            return null;
        }
        try
        {
            JsonElement tree = GsonProvider.get().toJsonTree(response);
            if (!tree.isJsonObject())
            {
                return null;
            }
            JsonElement resultEl = tree.getAsJsonObject().get("result"); //$NON-NLS-1$
            if (resultEl == null || !resultEl.isJsonObject())
            {
                return null;
            }
            JsonElement contentEl = resultEl.getAsJsonObject().get("content"); //$NON-NLS-1$
            if (contentEl == null || !contentEl.isJsonArray() || contentEl.getAsJsonArray().size() == 0)
            {
                return null;
            }
            JsonElement first = contentEl.getAsJsonArray().get(0);
            if (!first.isJsonObject())
            {
                return null;
            }
            JsonObject firstObj = first.getAsJsonObject();
            String text = firstObj.has("text") && firstObj.get("text").isJsonPrimitive() //$NON-NLS-1$ //$NON-NLS-2$
                ? firstObj.get("text").getAsString() : ""; //$NON-NLS-1$ //$NON-NLS-2$
            firstObj.addProperty("text", text + guideHint(toolName)); //$NON-NLS-1$
            return GsonProvider.toJson(tree);
        }
        catch (RuntimeException e)
        {
            // A hint is best-effort: never let it break the error response.
            return null;
        }
    }

    /**
     * The one-line pointer appended to a failing tool's error text, directing the
     * caller to the full parameter list and examples via {@code get_tool_guide}.
     *
     * @param toolName the failing tool's name
     * @return the hint text (leading space so it reads as a continuation)
     */
    static String guideHint(String toolName)
    {
        return " For full parameters and examples, call get_tool_guide(\"" //$NON-NLS-1$
            + toolName + "\")."; //$NON-NLS-1$
    }
    
    /**
     * Builds tool call response for resource with MIME type (e.g., Markdown).
     * <p>
     * The embedded resource body is the human-readable content text for a
     * MARKDOWN/YAML tool, so the absolute output-size guard is applied here too
     * (see {@link #buildToolCallTextResponse} for the contract). A no-op below the
     * budget keeps the resource body byte-for-byte identical.
     */
    private String buildToolCallResourceResponse(String content, String mimeType, String fileName, Object requestId)
    {
        ToolCallResult toolResult =
            ToolCallResult.resource("embedded://" + fileName, mimeType, OutputSizeGuard.cap(content)); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, toolResult));
    }
    
    /**
     * Builds tool call response for resource with blob data (e.g., images).
     */
    private String buildToolCallResourceBlobResponse(String base64Blob, String mimeType, String fileName, Object requestId)
    {
        ToolCallResult toolResult = ToolCallResult.resourceBlob("embedded://" + fileName, mimeType, base64Blob); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, toolResult));
    }

    /**
     * Reads the cached dialog notice without dispatching to the UI thread.
     */
    String dialogNotice()
    {
        return EdtDialogs.getInstance().notice();
    }

    /**
     * Only a call that is dispatched gets the notice: a refusal keeps its exact bytes, which the notice would
     * rebuild without its {@code "id":null}.
     */
    private static boolean shouldReportDialogNotice(JsonRpcRequest request)
    {
        return com.ditrix.edt.mcp.server.HostKind.current() == com.ditrix.edt.mcp.server.HostKind.WINDOWED
            && request != null && request.isValid() && request.answerBeforeDispatch() == null
            && McpConstants.METHOD_TOOLS_CALL.equals(request.getMethod())
            && !McpConstants.TOOL_GET_SERVER_STATUS.equals(request.getToolName())
            && !McpConstants.TOOL_EDT_DIALOG.equals(request.getToolName());
    }

    static String appendDialogNotice(String response, String notice)
    {
        if (notice == null || response == null)
        {
            return response;
        }
        try
        {
            JsonObject envelope = JsonParser.parseString(response).getAsJsonObject();
            JsonObject text = new JsonObject();
            text.addProperty("type", "text");
            text.addProperty("text", notice);
            if (envelope.has(McpKeys.RESULT))
            {
                envelope.getAsJsonObject(McpKeys.RESULT).getAsJsonArray("content").add(text);
            }
            else if (envelope.has(McpKeys.ERROR))
            {
                JsonObject error = envelope.getAsJsonObject(McpKeys.ERROR);
                String message = error.has(McpKeys.MESSAGE) && !error.get(McpKeys.MESSAGE).isJsonNull()
                    ? error.get(McpKeys.MESSAGE).getAsString() : McpConstants.UNKNOWN_ERROR;
                error.addProperty(McpKeys.MESSAGE, message + "\n" + notice);
            }
            else
            {
                throw new IllegalArgumentException("Missing tool response result or error");
            }
            return GsonProvider.toJson(envelope);
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not append EDT dialog notice; preserving the original response: "
                + e.getClass().getSimpleName());
            return response;
        }
    }

    private boolean isJsonErrorPayload(String result)
    {
        return ToolResult.isErrorPayload(result);
    }
}
