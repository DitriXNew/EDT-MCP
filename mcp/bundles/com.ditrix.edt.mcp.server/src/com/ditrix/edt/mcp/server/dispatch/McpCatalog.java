/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.OutputSchemaCompactor;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcErrors;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolsListResult;
import com.ditrix.edt.mcp.server.skills.SkillCatalogue;
import com.ditrix.edt.mcp.server.tools.GuideRenderer;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.WorkmateTools.Forwarded;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Renders the negotiated tool catalogue and the readable guide and skill resources. */
public final class McpCatalog
{
    /** MIME type for Markdown resource bodies. */
    private static final String MIME_TEXT_MARKDOWN = "text/markdown"; //$NON-NLS-1$

    private final McpToolRegistry toolRegistry;
    private final SkillCatalogue skills;

    McpCatalog(McpToolRegistry registry)
    {
        this(registry, SkillCatalogue.bundled());
    }

    McpCatalog(McpToolRegistry registry, SkillCatalogue skills)
    {
        toolRegistry = registry;
        this.skills = skills;
    }

    /**
     * Builds tools/list response dynamically from registry.
     *
     * @param requestId the JSON-RPC request id to echo
     * @param capabilities the calling client's declared capabilities, consulted for the
     *        outputSchema/structuredContent agreement
     * @return the serialized JSON-RPC response
     */
    String buildToolsListResponse(Object requestId, ClientCapabilities capabilities)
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
        boolean structured = ToolResponses.advertisesOutputSchema(capabilities);

        for (IMcpTool tool : tools)
        {
            // Parse inputSchema from JSON string to JsonElement. The SHAPE a call is
            // built from goes over the wire; the prose around it stops here, except the
            // few parameters allowlisted in InputSchemaCompactor — see it for why this
            // reverses what OutputSchemaCompactor's javadoc used to say.
            JsonElement schema = JsonParser.parseString(tool.getInputSchema());
            if (!(tool instanceof Forwarded))
            {
                schema = InputSchemaCompactor.compact(tool.getName(), schema);
            }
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
     * being always-loaded. The bundled {@code skill://} files ({@link SkillCatalogue}) follow the guides.
     * The resource bodies are served by {@link #handleResourcesRead}.
     *
     * @param requestId the JSON-RPC request id to echo
     * @return the serialized JSON-RPC response
     */
    String buildResourcesListResponse(Object requestId)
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
        resources.addAll(skills.resourceEntries());

        JsonObject result = new JsonObject();
        result.add("resources", resources); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, result));
    }

    /** Freeze exactly the public skill results for the standalone runtime. */
    public static JsonObject bootstrapSkills(java.util.function.Function<String, byte[]> files)
    {
        SkillCatalogue bundled = new SkillCatalogue(files);
        if (bundled.skills().size() != SkillCatalogue.NAMES.size())
        {
            throw new IllegalStateException("Bootstrap requires all bundled skills");
        }
        JsonObject snapshot = new JsonObject();
        snapshot.add("skills/list", bundled.listResult());
        JsonObject resources = new JsonObject();
        resources.add("resources", bundled.resourceEntries());
        snapshot.add("resources/list", resources);
        JsonObject reads = new JsonObject();
        JsonObject gets = new JsonObject();
        for (var skill : bundled.skills())
        {
            reads.add(skill.uri(), bundled.read(skill.uri()));
            gets.add(skill.uri(), bundled.getResult(skill.uri()));
        }
        snapshot.add("resources/read", reads);
        snapshot.add("skills/get", gets);
        return snapshot;
    }

    String skillsResponse(JsonRpcRequest request)
    {
        JsonObject result = "skills/list".equals(request.getMethod())
            ? skills.listResult() : skills.getResult(request.getStringParam("uri"));
        return result == null ? JsonRpcErrors.unknownSkill(request.idToken())
            : JsonRpcResponse.resultEnvelope(request.idToken(), result);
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
    String handleResourcesRead(JsonRpcRequest request, Object requestId)
    {
        String uri = request != null ? request.getStringParam("uri") : null; //$NON-NLS-1$
        boolean stateless = request != null && request.stateless();
        if (SkillCatalogue.isSkillUri(uri))
        {
            JsonObject skill = skills.read(uri);
            if (skill == null && stateless)
            {
                return JsonRpcErrors.unknownResource(requestId, uri);
            }
            return skill != null ? GsonProvider.toJson(JsonRpcResponse.success(requestId, skill))
                : JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
                    "Unknown skill resource: " + uri //$NON-NLS-1$
                        + ". Call resources/list for the skill:// uris."); //$NON-NLS-1$
        }
        if (uri == null || !uri.startsWith(McpConstants.GUIDE_URI_SCHEME))
        {
            if (stateless)
            {
                return JsonRpcErrors.unknownResource(requestId, uri);
            }
            return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
                "Unsupported resource uri: " + uri //$NON-NLS-1$
                    + ". Expected a guide://<toolName> uri (see resources/list)."); //$NON-NLS-1$
        }

        String toolName = uri.substring(McpConstants.GUIDE_URI_SCHEME.length());
        IMcpTool tool = toolRegistry.getTool(toolName);
        if (tool == null)
        {
            if (stateless)
            {
                return JsonRpcErrors.unknownResource(requestId, uri);
            }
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
}
