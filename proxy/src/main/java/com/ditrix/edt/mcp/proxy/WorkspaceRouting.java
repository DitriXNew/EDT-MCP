/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.proxy;

import com.google.gson.JsonObject;

/** Proxy-only workspace selector shared by discovery, routing and schema decoration. */
final class WorkspaceRouting
{
    static final String WORKSPACE = "workspace"; //$NON-NLS-1$
    /** Where an older plugin reports its workspace folder; read to derive the id, never shown. */
    static final String LEGACY_WORKSPACE_PATH = "workspacePath"; //$NON-NLS-1$

    /** Where an agent takes a workspace id from, said once for every text that asks it for one. */
    static final String WHERE_TO_COPY = "copied exactly from " + ProjectRouter.TOOL_LIST_PROJECTS + " or " //$NON-NLS-1$ //$NON-NLS-2$
        + ProjectRouter.TOOL_ROUTER_STATUS;

    private WorkspaceRouting()
    {
    }

    /** @return the workspace id a call's arguments or a merged row name, or {@code null} */
    static String workspace(JsonObject object)
    {
        return nonBlank(object, WORKSPACE);
    }

    /**
     * @return the workspace id a backend's listing reports: its own, or the one derived from the folder an older
     *     plugin reports instead; {@code null} when it reports neither
     */
    static String reported(JsonObject payload)
    {
        String id = nonBlank(payload, WORKSPACE);
        return id != null ? id : WorkspaceId.of(nonBlank(payload, LEGACY_WORKSPACE_PATH));
    }

    private static String nonBlank(JsonObject object, String key)
    {
        String value = Json.string(object == null ? null : object.get(key));
        return value != null && !value.isBlank() ? value : null;
    }

    static JsonObject arguments(JsonObject request)
    {
        return Json.obj(Json.obj(request, McpWire.KEY_PARAMS), McpWire.KEY_ARGUMENTS);
    }

    static String argumentError(JsonObject request)
    {
        JsonObject arguments = arguments(request);
        return arguments != null && arguments.has(WORKSPACE) && workspace(arguments) == null
            ? "Invalid workspace " + arguments.get(WORKSPACE) //$NON-NLS-1$
                + ": pass a non-blank string " + WHERE_TO_COPY + "." //$NON-NLS-1$ //$NON-NLS-2$
            : null;
    }

    static String backendRequest(String raw, JsonObject request)
    {
        JsonObject arguments = arguments(request);
        if (arguments == null || !arguments.has(WORKSPACE))
        {
            return raw;
        }
        JsonObject copy = request.deepCopy();
        arguments(copy).remove(WORKSPACE);
        return Json.compact(copy);
    }

    static void decorateTool(JsonObject tool)
    {
        JsonObject schema = Json.obj(tool, "inputSchema"); //$NON-NLS-1$
        if (schema == null)
        {
            return;
        }
        JsonObject properties = Json.obj(schema, "properties"); //$NON-NLS-1$
        if (properties == null)
        {
            properties = new JsonObject();
            schema.add("properties", properties); //$NON-NLS-1$
        }
        JsonObject selector = new JsonObject();
        selector.addProperty(McpWire.KEY_TYPE, "string"); //$NON-NLS-1$
        selector.addProperty("description", //$NON-NLS-1$
            "The workspace id, " + WHERE_TO_COPY + ". Required to select a workspace when project names repeat."); //$NON-NLS-1$ //$NON-NLS-2$
        properties.add(WORKSPACE, selector);
    }
}
