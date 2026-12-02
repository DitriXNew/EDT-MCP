/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.proxy;

import com.google.gson.JsonObject;

/** Proxy-only workspace selector shared by discovery, routing and schema decoration. */
final class WorkspaceRouting
{
    static final String WORKSPACE_PATH = "workspacePath"; //$NON-NLS-1$

    /** Where an agent takes a workspacePath from, said once for every text that asks it for one. */
    static final String WHERE_TO_COPY = "copied exactly from " + ProjectRouter.TOOL_LIST_PROJECTS + " or " //$NON-NLS-1$ //$NON-NLS-2$
        + ProjectRouter.TOOL_ROUTER_STATUS;

    private WorkspaceRouting()
    {
    }

    static String workspacePath(JsonObject object)
    {
        String value = Json.string(object == null ? null : object.get(WORKSPACE_PATH));
        return value != null && !value.isBlank() ? value : null;
    }

    static JsonObject arguments(JsonObject request)
    {
        return Json.obj(Json.obj(request, McpWire.KEY_PARAMS), McpWire.KEY_ARGUMENTS);
    }

    static String argumentError(JsonObject request)
    {
        JsonObject arguments = arguments(request);
        return arguments != null && arguments.has(WORKSPACE_PATH) && workspacePath(arguments) == null
            ? "Invalid workspacePath " + arguments.get(WORKSPACE_PATH) //$NON-NLS-1$
                + ": pass a non-blank string " + WHERE_TO_COPY + "." //$NON-NLS-1$ //$NON-NLS-2$
            : null;
    }

    static String backendRequest(String raw, JsonObject request)
    {
        JsonObject arguments = arguments(request);
        if (arguments == null || !arguments.has(WORKSPACE_PATH))
        {
            return raw;
        }
        JsonObject copy = request.deepCopy();
        arguments(copy).remove(WORKSPACE_PATH);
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
            "The workspacePath, " + WHERE_TO_COPY + ". Required to select a workspace when project names repeat."); //$NON-NLS-1$ //$NON-NLS-2$
        properties.add(WORKSPACE_PATH, selector);
    }
}
