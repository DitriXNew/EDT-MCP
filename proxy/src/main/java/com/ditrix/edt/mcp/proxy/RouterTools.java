/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The proxy's own MCP tool surface: the {@code router_status} and {@code router_refresh}
 * tool descriptors, their injection into a backend's {@code tools/list} response, and the
 * status/refresh tool responses themselves.
 *
 * <p>Responses use the plugin's tools/call wire shapes 1:1: a success is a JSON-RPC success
 * envelope whose {@code result} carries {@code content[0].text} (a short digest) plus
 * {@code structuredContent} - unless the calling session opted OUT of it, in which case the
 * payload moves into the text channel and the field is omitted. A router tool that fails answers in the one form
 * of a {@code tools/call} that ends without its result ({@link JsonRpc#toolError}): the message as the only text,
 * {@code isError:true}, and no {@code structuredContent}.</p>
 */
public final class RouterTools
{

    /**
     * The proxy configuration used for the {@code proxyPort} / {@code scanRange} status
     * fields. Set once by {@link McpProxyHandler}'s constructor; {@code volatile} because the
     * handler runs on transport threads. When unset (defensive), the status falls back to
     * {@code 0} / an empty scan range instead of failing.
     */
    private static volatile ProxyConfig config;

    private RouterTools()
    {
        // utility class
    }

    /**
     * Installs the proxy configuration used by {@link #routerStatus} for the
     * {@code proxyPort} and {@code scanRange} fields. Called by {@code McpProxyHandler}'s
     * constructor (and by tests).
     *
     * @param cfg the proxy configuration
     */
    static void configure(ProxyConfig cfg)
    {
        config = cfg;
    }

    /**
     * Appends the two router tool descriptors to {@code result.tools} of a backend's
     * {@code tools/list} JSON-RPC response. Defensive: an unparseable response, a response
     * without a {@code result} object, or a response that already contains the router tools
     * is returned unchanged.
     *
     * @param backendToolsListResponse the backend's raw tools/list JSON-RPC response
     * @return the response with the router tools appended, or the input unchanged
     */
    public static String injectIntoToolsList(String backendToolsListResponse)
    {
        JsonObject envelope = Json.parseObject(backendToolsListResponse);
        if (envelope == null)
        {
            return backendToolsListResponse;
        }
        JsonObject result = Json.obj(envelope, McpWire.KEY_RESULT);
        if (result == null)
        {
            return backendToolsListResponse;
        }

        JsonElement toolsElement = result.get(McpWire.KEY_TOOLS);
        JsonArray tools;
        if (toolsElement != null && toolsElement.isJsonArray())
        {
            tools = toolsElement.getAsJsonArray();
        }
        else
        {
            tools = new JsonArray();
            result.add(McpWire.KEY_TOOLS, tools);
        }

        for (JsonElement item : tools)
        {
            if (item.isJsonObject())
            {
                JsonObject tool = item.getAsJsonObject();
                String name = Json.str(tool, McpWire.KEY_NAME);
                if (!ProjectRouter.TOOL_ROUTER_STATUS.equals(name) && !ProjectRouter.TOOL_ROUTER_REFRESH.equals(name))
                {
                    WorkspaceRouting.decorateTool(tool);
                }
            }
        }
        if (containsTool(tools, ProjectRouter.TOOL_ROUTER_STATUS))
        {
            // Already injected (e.g. a double-inject on a cached response) - keep it as is.
            return Json.compact(envelope);
        }

        for (JsonElement descriptor : descriptorsArray())
        {
            tools.add(descriptor);
        }
        return Json.compact(envelope);
    }

    /**
     * Builds the {@code router_status} tools/call response: the live backends with the projects each serves, the
     * duplicate projects, why the projects of a backend are unknown, the last registry refresh time, the proxy
     * port, and the scanned port range. For a client that declared it cannot accept {@code structuredContent} the
     * payload is delivered as TEXT, exactly like a backend answers such a client.
     *
     * @param registry the backend registry to describe
     * @param requestId the id to write into the envelope
     * @param allowStructuredContent whether the calling session accepts {@code structuredContent}
     * @return the JSON-RPC response
     */
    public static String routerStatus(BackendRegistry registry, Object requestId,
        boolean allowStructuredContent)
    {
        return routerStatus(registry, requestId, allowStructuredContent, false);
    }

    /**
     * As {@link #routerStatus(BackendRegistry, Object, boolean)}, for a session of either endpoint: on
     * {@code /mcp/plaintext} the payload is also the text, as the plugin delivers a JSON tool there.
     *
     * @param plainText whether the calling session is open on {@code /mcp/plaintext}
     */
    static String routerStatus(BackendRegistry registry, Object requestId, boolean allowStructuredContent,
        boolean plainText)
    {
        JsonArray backends = new JsonArray();
        // One read of the registry: the backends, the duplicates among them and why a backend cannot be routed
        // all describe the same snapshot.
        List<BackendRegistry.BackendView> views = registry.backendViews();
        Map<String, List<Integer>> duplicates = BackendRegistry.duplicateProjects(views);
        for (BackendRegistry.BackendView view : views)
        {
            JsonObject backend = new JsonObject();
            backend.addProperty("port", view.backend().getPort()); //$NON-NLS-1$
            String authenticationError = view.backend().authenticationError();
            if (authenticationError != null)
            {
                backend.addProperty("authenticationError", authenticationError);
            }
            if (view.workspacePath() != null)
            {
                backend.addProperty(WorkspaceRouting.WORKSPACE_PATH, view.workspacePath());
            }
            JsonArray projects = new JsonArray();
            for (String project : view.projects())
            {
                projects.add(project);
            }
            backend.add(McpWire.KEY_PROJECTS, projects);
            backends.add(backend);
        }

        JsonObject duplicatesJson = new JsonObject();
        for (Map.Entry<String, List<Integer>> entry : duplicates.entrySet())
        {
            JsonArray ports = new JsonArray();
            for (Integer port : entry.getValue())
            {
                ports.add(port);
            }
            duplicatesJson.add(entry.getKey(), ports);
        }

        ProxyConfig cfg = config;
        JsonObject structured = new JsonObject();
        structured.addProperty(McpWire.KEY_SUCCESS, true);
        structured.addProperty("proxyPort", cfg != null ? cfg.port : 0); //$NON-NLS-1$
        structured.add("backends", backends); //$NON-NLS-1$
        // Live backends whose plugin does not support list_projects(format=json): their projects are
        // not routable, so an operator must see them here and not just in the log.
        structured.add("unsupportedBackends", portsJson(views, BackendRegistry.Listing.UNSUPPORTED)); //$NON-NLS-1$
        // Reported apart from unsupportedBackends: the plugin there is CURRENT, its answer was cut by
        // the output size cap, and the fix is a smaller project list rather than an upgrade.
        structured.add("truncatedBackends", portsJson(views, BackendRegistry.Listing.TRUNCATED)); //$NON-NLS-1$
        // A third cause, and a passing one: the EDT did not answer the project listing, so the proxy does not
        // know its projects and refuses to route a call that names only a project.
        structured.add("unansweredBackends", portsJson(views, BackendRegistry.Listing.UNANSWERED)); //$NON-NLS-1$
        // Why each of them cannot be routed by project, by port: what the EDT said, or that it said nothing.
        JsonObject reasons = new JsonObject();
        for (BackendRegistry.BackendView view : views)
        {
            if (view.unknown() != null)
            {
                reasons.addProperty(Integer.toString(view.backend().getPort()), view.unknown().text());
            }
        }
        structured.add("projectsUnknownReasons", reasons); //$NON-NLS-1$
        structured.add("duplicates", duplicatesJson); //$NON-NLS-1$
        structured.addProperty("lastRefreshMs", registry.lastRefreshMillis()); //$NON-NLS-1$
        structured.addProperty("scanRange", //$NON-NLS-1$
            cfg != null ? cfg.scanFrom + "-" + cfg.scanTo : ""); //$NON-NLS-1$ //$NON-NLS-2$

        return JsonRpc.toolResult(structured, "OK - backends: " + backends.size(), requestId, //$NON-NLS-1$
            allowStructuredContent, plainText);
    }

    /** The ports, among the backends of one read, whose project listing ended one way. */
    private static JsonArray portsJson(List<BackendRegistry.BackendView> views, BackendRegistry.Listing listing)
    {
        JsonArray ports = new JsonArray();
        BackendRegistry.portsWith(views, listing).forEach(ports::add);
        return ports;
    }

    /**
     * Handles {@code router_refresh}: rescans the port range (rebuilding the routing table) and returns the fresh
     * {@link #routerStatus} payload. A scan the proxy's stop cuts short publishes nothing: the status is then the one
     * of the scan before, with its time.
     *
     * @param registry the backend registry to refresh
     * @param requestId the id to write into the envelope
     * @param allowStructuredContent whether the calling session accepts {@code structuredContent}
     * @return the JSON-RPC response
     */
    public static String routerRefresh(BackendRegistry registry, Object requestId,
        boolean allowStructuredContent)
    {
        return routerRefresh(registry, requestId, allowStructuredContent, false);
    }

    /**
     * As {@link #routerRefresh(BackendRegistry, Object, boolean)}, in the shape of the calling session's endpoint
     * ({@link #routerStatus(BackendRegistry, Object, boolean, boolean)}).
     *
     * @param plainText whether the calling session is open on {@code /mcp/plaintext}
     */
    static String routerRefresh(BackendRegistry registry, Object requestId, boolean allowStructuredContent,
        boolean plainText)
    {
        registry.refresh();
        return routerStatus(registry, requestId, allowStructuredContent, plainText);
    }

    /**
     * The two router tool descriptors as a fresh Gson array. Package-private so the handler
     * can build the zero-backend minimal tools/list without round-tripping through a string.
     *
     * @return a new array holding the two descriptors
     */
    static JsonArray descriptorsArray()
    {
        JsonArray tools = new JsonArray();
        tools.add(descriptor(ProjectRouter.TOOL_ROUTER_STATUS,
            "Shows the proxy router status: live EDT-MCP backends, the projects each serves, " //$NON-NLS-1$
                + "duplicate projects, the last refresh time, and the scanned port range.")); //$NON-NLS-1$
        tools.add(descriptor(ProjectRouter.TOOL_ROUTER_REFRESH,
            "Rescans the configured port range for running EDT-MCP backends, rebuilds the " //$NON-NLS-1$
                + "project routing table, and returns the router status.")); //$NON-NLS-1$
        return tools;
    }

    private static JsonObject descriptor(String name, String description)
    {
        JsonObject tool = new JsonObject();
        tool.addProperty(McpWire.KEY_NAME, name);
        tool.addProperty("description", description); //$NON-NLS-1$
        JsonObject schema = new JsonObject();
        schema.addProperty(McpWire.KEY_TYPE, "object"); //$NON-NLS-1$
        schema.add("properties", new JsonObject()); //$NON-NLS-1$
        tool.add("inputSchema", schema); //$NON-NLS-1$
        return tool;
    }

    private static boolean containsTool(JsonArray tools, String name)
    {
        for (JsonElement tool : tools)
        {
            if (tool.isJsonObject() && name.equals(Json.str(tool.getAsJsonObject(), McpWire.KEY_NAME)))
            {
                return true;
            }
        }
        return false;
    }
}
