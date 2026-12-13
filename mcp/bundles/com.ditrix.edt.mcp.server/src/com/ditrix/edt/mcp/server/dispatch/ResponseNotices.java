/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.execution.UserSignal;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Adds user signals and dialog notices without losing the original response on a formatting failure. */
final class ResponseNotices
{
    private ResponseNotices()
    {
    }

    private static final String USER_SIGNAL_ELLIPSIS = "\u2026"; //$NON-NLS-1$

    /**
     * Adds user signal to a JSON result string using Gson for proper JSON handling.
     */
    static String addUserSignalToJson(String jsonResult, UserSignal signal)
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
            Log.error("Failed to add user signal to JSON", e);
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
        if (message == null || message.length() <= McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS)
        {
            return message;
        }
        int end = DcsXmlCodec.safeEndAtOrBefore(message, 0,
            McpConstants.MAX_USER_SIGNAL_MESSAGE_CHARS - USER_SIGNAL_ELLIPSIS.length());
        return message.substring(0, end)
            + USER_SIGNAL_ELLIPSIS;
    }

    /**
     * Only a call that is dispatched gets the notice: a refusal keeps its exact bytes, which the notice would
     * rebuild without its {@code "id":null}.
     */
    static boolean shouldReportDialogNotice(JsonRpcRequest request)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.WINDOWED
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
            Log.warning("Could not append EDT dialog notice; preserving the original response: "
                + e.getClass().getSimpleName());
            return response;
        }
    }
}
