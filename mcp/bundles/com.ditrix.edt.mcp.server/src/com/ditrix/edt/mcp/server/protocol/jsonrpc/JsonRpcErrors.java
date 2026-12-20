/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonObject;

/** Standard JSON-RPC failures shared by dispatch and the transports. */
public final class JsonRpcErrors
{
    public static String unknownResource(Object requestId, String uri, String message)
    {
        JsonObject data = new JsonObject();
        data.addProperty("uri", uri);
        return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS, message,
            uri == null ? null : data);
    }

    public static String unknownResource(Object requestId, String uri)
    {
        return unknownResource(requestId, uri,
            "Unknown resource. Use a uri from resources/list.");
    }

    public static String unknownTool(Object requestId)
    {
        return JsonRpcResponse.errorEnvelope(requestId, McpConstants.ERROR_INVALID_PARAMS,
            "Unknown tool. Select a name from tools/list.");
    }

    public static String unknownSkill(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_PARAMS,
            "Unknown skill. Use a uri from skills/list.");
    }

    private JsonRpcErrors()
    {
    }

    /**
     * The answer to a {@code tools/call} whose operation failed after it began - the tool threw, or its answer could
     * not be built - as the text that goes on the wire: {@link McpConstants#EXECUTION_FAILED}, then the failure's own
     * message when it has one that can be read, under {@link McpConstants#ERROR_INTERNAL}. The one answer to such a
     * failure, whatever it is and wherever it is caught.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it
     * @param failure what was thrown
     * @return the JSON-RPC message
     */
    public static String executionFailed(Object id, Throwable failure)
    {
        return executionFailed(id, failure, java.util.function.UnaryOperator.identity());
    }

    /**
     * {@link #executionFailed(Object, Throwable)} with the failure's message passed through {@code scrub} first.
     *
     * @param id the request id
     * @param failure what was thrown
     * @param scrub removes what the message must not show, such as a private location
     * @return the JSON-RPC message
     */
    public static String executionFailed(Object id, Throwable failure, java.util.function.UnaryOperator<String> scrub)
    {
        String raw = messageOf(failure);
        String cause = raw == null ? null : scrub.apply(raw);
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INTERNAL, cause == null || cause.isBlank()
            ? McpConstants.EXECUTION_FAILED : McpConstants.EXECUTION_FAILED + " Cause: " + cause); //$NON-NLS-1$
    }

    /**
     * Reads a failure's message without throwing.
     *
     * @param failure the failure
     * @return its message, or {@code null} when it has none or reading it throws
     */
    private static String messageOf(Throwable failure)
    {
        try
        {
            return failure.getMessage();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * The answer to a request for a method this server does not have, as the text that goes on the wire.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String methodNotFound(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_METHOD_NOT_FOUND, McpConstants.REFUSAL_METHOD_NOT_FOUND);
    }

    /**
     * The answer to a message that is no JSON-RPC 2.0 request or notification, or that cannot be sent on as one, as
     * the text that goes on the wire.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it: {@code null} when it could not be read
     * @return the JSON-RPC message
     */
    public static String invalidRequest(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST);
    }

    /**
     * The answer to a {@code tools/call} that names no tool, as the text that goes on the wire.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String noToolName(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_PARAMS, McpConstants.REFUSAL_NO_TOOL_NAME);
    }

    /**
     * The answer the stdio bridge gives a request other than a {@code tools/call} that no attached EDT took, as the
     * text that goes on the wire.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String notAttached(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_NOT_ATTACHED, McpConstants.REFUSAL_NOT_ATTACHED);
    }

    /**
     * The answer to a request that repeats the id of another of the client's requests still under way, whatever its
     * method, as the text that goes on the wire: a request JSON-RPC does not allow. A tool result under that id would
     * tell the call that holds it, which may be running, that nothing ran.
     *
     * @param id the request id, as {@link JsonRpcResponse#errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String duplicateId(Object id)
    {
        return JsonRpcResponse.errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_DUPLICATE_ID);
    }
}
