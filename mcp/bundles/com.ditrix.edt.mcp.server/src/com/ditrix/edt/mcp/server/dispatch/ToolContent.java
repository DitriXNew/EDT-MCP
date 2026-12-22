/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolCallResult;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.skills.SkillCatalogue;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Serializes tool results as text, structured content or embedded resources. */
final class ToolContent
{
    private ToolContent()
    {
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
    static String buildTextOnlyJsonResponse(String result, Object requestId)
    {
        if (!ToolResult.isErrorPayload(result))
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
    static String buildPlainTextJsonResponse(String result, Object requestId)
    {
        ToolCallResult payload =
            ToolCallResult.textWithStructured(JsonParser.parseString(result), ToolResult.isErrorPayload(result));
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, payload));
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
    static String buildToolCallTextResponse(String result, Object requestId)
    {
        return forwardedText(OutputSizeGuard.cap(result), requestId);
    }

    static String forwardedText(String result, Object requestId)
    {
        ToolCallResult toolResult = ToolCallResult.text(result);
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
    static String buildToolCallJsonResponse(String jsonResult, Object requestId, String toolName)
    {
        // Parse the JSON string to JsonElement for proper nesting
        JsonElement structured = JsonParser.parseString(jsonResult);
        boolean isError = ToolResult.isErrorPayload(jsonResult);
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
    static String appendGuideHintToErrorText(JsonRpcResponse response, String toolName)
    {
        // Never suggest get_tool_guide for a get_tool_guide failure (circular).
        if (toolName == null || McpConstants.TOOL_GET_TOOL_GUIDE.equals(toolName))
        {
            return null;
        }
        try
        {
            JsonElement tree = GsonProvider.get().toJsonTree(response);
            JsonObject firstObj = firstContent(tree);
            if (firstObj == null)
            {
                return null;
            }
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

    private static JsonObject firstContent(JsonElement tree)
    {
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
        return first.getAsJsonObject();
    }

    /**
     * The one-line pointer appended to a failing tool's error text, directing the
     * caller to the full parameter list and examples via {@code get_tool_guide}, then
     * to the skills that cover the tool ({@link SkillCatalogue#errorPointer}).
     *
     * @param toolName the failing tool's name
     * @return the hint text (leading space so it reads as a continuation)
     */
    static String guideHint(String toolName)
    {
        return " For full parameters and examples, call get_tool_guide(\"" //$NON-NLS-1$
            + toolName + "\")." + SkillCatalogue.bundled().errorPointer(toolName); //$NON-NLS-1$
    }

    /**
     * Builds tool call response for resource with MIME type (e.g., Markdown).
     * <p>
     * The embedded resource body is the human-readable content text for a
     * MARKDOWN/YAML tool, so the absolute output-size guard is applied here too
     * (see {@link #buildToolCallTextResponse} for the contract). A no-op below the
     * budget keeps the resource body byte-for-byte identical.
     */
    static String buildToolCallResourceResponse(String content, String mimeType, String fileName, Object requestId)
    {
        ToolCallResult toolResult =
            ToolCallResult.resource("embedded://" + fileName, mimeType, OutputSizeGuard.cap(content)); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, toolResult));
    }

    /**
     * Builds tool call response for resource with blob data (e.g., images).
     */
    static String buildToolCallResourceBlobResponse(String base64Blob, String mimeType, String fileName, Object requestId)
    {
        ToolCallResult toolResult = ToolCallResult.resourceBlob("embedded://" + fileName, mimeType, base64Blob); //$NON-NLS-1$
        return GsonProvider.toJson(JsonRpcResponse.success(requestId, toolResult));
    }
}
