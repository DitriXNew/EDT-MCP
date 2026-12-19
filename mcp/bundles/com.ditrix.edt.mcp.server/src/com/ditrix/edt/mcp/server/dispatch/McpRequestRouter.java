/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.InitializeResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Routes validated requests and negotiates session capabilities. */
public final class McpRequestRouter
{
    /**
     * Largest serialized {@code capabilities} object the server will keep for a client. Every
     * session retains the one its client declared, so without a ceiling a caller could pin a
     * request-body-sized tree per session; a genuine MCP capabilities object is a few hundred
     * characters. A bigger one is treated exactly like a malformed one: the permissive default.
     */
    static final int MAX_RETAINED_CAPABILITIES_CHARS = 4096;

    private final GuidedWorkflows guidedWorkflows;
    private final AtomicReference<ClientCapabilities> clientCapabilities;
    private final ToolInvocation invocation;
    private final McpCatalog catalog;

    McpRequestRouter(GuidedWorkflows workflows, AtomicReference<ClientCapabilities> capabilities)
    {
        guidedWorkflows = workflows;
        clientCapabilities = capabilities;
        McpToolRegistry registry = McpToolRegistry.getInstance();
        invocation = new ToolInvocation(registry);
        catalog = new McpCatalog(registry);
    }

    /**
     * Dispatches a parsed MCP JSON-RPC request to the matching handler and returns
     * the serialized response. Split out of {@link McpProtocolHandler#processRequest} so it can be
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
    String dispatch(String requestBody, JsonRpcRequest request, ClientCapabilities capabilities,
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

            return route(request, requestId, capabilities, execution);
        }
        catch (Exception e)
        {
            Log.error("Error processing MCP request", e); //$NON-NLS-1$
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INTERNAL, e.getMessage());
        }
    }

    private String route(JsonRpcRequest request, Object requestId, ClientCapabilities capabilities,
        HeadlessLifetime.Lease execution)
    {
        String method = request.getMethod();

        // Check for initialize method
        if (request.stateless() && McpRevision.DISCOVER.equals(method))
        {
            return buildInitializeResponse(requestId, request.stateless(), McpRevision.VERSION);
        }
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
            return buildInitializeResponse(requestId, request.stateless(), McpConstants.isSupportedVersion(clientVersion)
                ? clientVersion : McpConstants.PROTOCOL_VERSION);
        }

        // Check for initialized notification (no response needed, but return 202)
        if (McpConstants.METHOD_INITIALIZED.equals(method))
        {
            return null; // Signal for 202 Accepted with no body
        }

        // Check for tools/list method
        if (McpConstants.METHOD_TOOLS_LIST.equals(method))
        {
            return catalog.buildToolsListResponse(requestId, capabilities);
        }

        // Check for tools/call method
        if (McpConstants.METHOD_TOOLS_CALL.equals(method))
        {
            return invocation.handleToolCall(request, requestId, capabilities, execution);
        }

        return resourcesOrPing(request, requestId, method);
    }

    private String resourcesOrPing(JsonRpcRequest request, Object requestId, String method)
    {
        if ("resources/templates/list".equals(method) && guidedWorkflows == null) //$NON-NLS-1$
        {
            JsonObject result = new JsonObject();
            result.add("resourceTemplates", new JsonArray()); //$NON-NLS-1$
            return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
        }

        if (guidedWorkflows != null && guidedWorkflows.handles(request))
        {
            return workflowResponse(request, requestId);
        }

        // Check for resources/list method (serves the per-tool guide:// docs)
        if (request.stateless() && ("skills/list".equals(method) || "skills/get".equals(method)))
        {
            return catalog.skillsResponse(request);
        }
        if (McpConstants.METHOD_RESOURCES_LIST.equals(method))
        {
            return catalog.buildResourcesListResponse(requestId);
        }

        // Check for resources/read method (returns one guide:// Markdown body)
        if (McpConstants.METHOD_RESOURCES_READ.equals(method))
        {
            return catalog.handleResourcesRead(request, requestId);
        }

        // Ping utility (MCP basic utilities): a connection-health check that takes no
        // params and MUST respond promptly with an empty result object.
        if (!request.stateless() && McpConstants.METHOD_PING.equals(method))
        {
            return GsonProvider.toJson(JsonRpcResponse.success(requestId, new JsonObject()));
        }

        // A notification is never answered, not even with an error (JSON-RPC 2.0, section 4.1). Any other message
        // without an id was refused above, so what is left without one is a notifications/* method.
        if (request.isNotification())
        {
            return null;
        }

        return JsonRpcErrors.methodNotFound(requestId);
    }

    /**
     * Builds initialize response.
     * Echoes back the client's requested protocol version (per spec) only when it
     * is one this server supports ({@link McpConstants#SUPPORTED_VERSIONS}); for an
     * unsupported (e.g. future) or missing version, responds with our latest
     * supported version ({@link McpConstants#PROTOCOL_VERSION}) so the client can
     * decide whether it can proceed.
     */
    private String buildInitializeResponse(Object requestId, boolean discoveryRequest, String version)
    {
        InitializeResult result = new InitializeResult(version, McpRevision.identity());
        if (guidedWorkflows != null)
        {
            result.getCapabilities().enableGuidedWorkflows(version);
        }
        if (discoveryRequest)
        {
            var discovery = new JsonObject();
            discovery.add("supportedVersions", GsonProvider.get().toJsonTree(McpRevision.supported()));
            var capabilities = GsonProvider.get().toJsonTree(result.getCapabilities()).getAsJsonObject();
            var extensions = new JsonObject();
            extensions.add(McpRevision.NS + "skills", new JsonObject());
            capabilities.add("extensions", extensions);
            discovery.add("capabilities", capabilities);
            discovery.addProperty("instructions", result.getInstructions());
            return JsonRpcResponse.resultEnvelope(requestId, discovery);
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
        Object capabilities = request.stateless()
            ? ((Map<?, ?>) params.get(McpRevision.META)).get(McpRevision.CAPABILITIES)
            : params.get("capabilities"); //$NON-NLS-1$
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
                Log.info("Client declared a " + declaredSize //$NON-NLS-1$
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
            Log.error("Failed to parse client capabilities; using defaults", e); //$NON-NLS-1$
            return ClientCapabilities.ABSENT;
        }
    }

    private String workflowResponse(JsonRpcRequest request, Object requestId)
    {
        try
        {
            return GsonProvider.toJson(JsonRpcResponse.success(requestId, guidedWorkflows.handle(request)));
        }
        catch (GuidedWorkflows.RequestError e)
        {
            if (request.stateless() && e.code() == GuidedWorkflows.RESOURCE_NOT_FOUND)
            {
                return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
                    "Unknown resource. Check resources/templates/list and the project name.");
            }
            return JsonRpcResponse.errorEnvelope(requestId, e.code(), e.getMessage());
        }
    }
}
