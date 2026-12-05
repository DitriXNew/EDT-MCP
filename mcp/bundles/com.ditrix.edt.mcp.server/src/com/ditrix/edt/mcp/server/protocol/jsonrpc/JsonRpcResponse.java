/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * JSON-RPC 2.0 response object.
 */
public class JsonRpcResponse
{
    private final String jsonrpc = McpConstants.JSONRPC_VERSION; // NOSONAR must stay an instance field (Gson serializes it into the JSON-RPC envelope; static would drop it)
    private Object id;
    private Object result;

    private JsonRpcResponse()
    {
    }

    /**
     * Creates a success response with result.
     */
    public static JsonRpcResponse success(Object id, Object result)
    {
        JsonRpcResponse response = new JsonRpcResponse();
        response.id = id;
        response.result = result;
        return response;
    }

    /**
     * A response with a result, as the text that goes on the wire. Unlike the DTO form above, which the shared
     * Gson writes without its nulls, this keeps the message exactly: a null inside {@code result} stays a null,
     * and the id is the token that is passed in. The form for whoever relays or assembles JSON itself.
     *
     * @param id the request id: a {@link JsonElement}, a {@link String}, a {@link Number}, or {@code null}
     * @param result the result
     * @return the JSON-RPC message
     */
    public static String resultEnvelope(Object id, JsonElement result)
    {
        JsonObject envelope = envelope(id);
        envelope.add(McpKeys.RESULT, result);
        return envelope.toString();
    }

    /**
     * The answer to a {@code tools/call} that ends without its tool's result - it did not start, its outcome is
     * unknown, its tool is switched off - as the text that goes on the wire: {@code message} as the only text, the
     * result flagged {@code isError}, and no {@code structuredContent}. The one form of it on every transport: HTTP
     * and IPC, the stdio bridge, and the proxy, which mirrors it (the shared {@code WireVectors.TOOL_REFUSALS}) - also
     * when a transport has no room for the call, and when the stdio bridge's answer does not fit its frame: then the
     * text says so ({@link com.ditrix.edt.mcp.server.ipc.StdioBootstrap#answerTooLarge}), and only an id that leaves
     * no room for even that gets a JSON-RPC error, under {@code "id":null}, which no result can carry. A request the
     * protocol itself refuses - not JSON-RPC, a missing or
     * unknown tool name, an id that repeats one still outstanding on the stdio bridge - is answered with an
     * {@link #errorEnvelope} instead, as a request of any other method is.
     * <p>
     * This form because it holds for every tool and every client. It is the MCP tool execution error as the
     * specification shows it. An error result is exempt from the {@code outputSchema} obligation, so a client that
     * enforces it accepts the result without {@code structuredContent}; one that is present is checked against the
     * tool's schema even on an error (the TypeScript SDK's {@code Client.callTool} does so), and a payload of the
     * transport's own was not written for any tool's schema, so a schema that requires fields of its own would turn
     * the answer into an error of the client. It needs nothing of the session either - neither the client's
     * {@code structuredContent} opt-out nor the tool's delivery mode. And the agent reads the message itself, not
     * JSON that carries it.
     *
     * @param id the request id, as {@link #resultEnvelope} takes it
     * @param message what the agent reads
     * @return the JSON-RPC message
     */
    public static String toolRefusal(Object id, String message)
    {
        return resultEnvelope(id, GsonProvider.get().toJsonTree(ToolCallResult.refusal(message)));
    }

    /**
     * An error response, as the text that goes on the wire. A request whose id could not be determined - it
     * could not be read, or it is not a request - is answered with an explicit {@code "id":null}, as JSON-RPC
     * requires; pass {@code null} for it.
     *
     * @param id the request id: a {@link JsonElement}, a {@link String}, a {@link Number}, or {@code null}
     * @param code the JSON-RPC error code
     * @param message the error message; JSON-RPC requires one, so {@code null} is written as
     *     {@link McpConstants#UNKNOWN_ERROR}
     * @return the JSON-RPC message
     */
    public static String errorEnvelope(Object id, int code, String message)
    {
        JsonObject failure = new JsonObject();
        failure.addProperty(McpKeys.CODE, code);
        failure.addProperty(McpKeys.MESSAGE, message != null ? message : McpConstants.UNKNOWN_ERROR);
        JsonObject envelope = envelope(id);
        envelope.add(McpKeys.ERROR, failure);
        return envelope.toString();
    }

    /**
     * The answer to a {@code tools/call} whose operation failed after it began - the tool threw, or its answer could
     * not be built - as the text that goes on the wire: {@link McpConstants#EXECUTION_FAILED}, then the failure's own
     * message when it has one that can be read, under {@link McpConstants#ERROR_INTERNAL}. The one answer to such a
     * failure, whatever it is and wherever it is caught.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @param failure what was thrown
     * @return the JSON-RPC message
     */
    public static String executionFailed(Object id, Throwable failure)
    {
        String cause = messageOf(failure);
        return errorEnvelope(id, McpConstants.ERROR_INTERNAL, cause == null || cause.isBlank()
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
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String methodNotFound(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_METHOD_NOT_FOUND, McpConstants.REFUSAL_METHOD_NOT_FOUND);
    }

    /**
     * The answer to a message that is no JSON-RPC 2.0 request or notification, or that cannot be sent on as one, as
     * the text that goes on the wire.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it: {@code null} when it could not be read
     * @return the JSON-RPC message
     */
    public static String invalidRequest(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_INVALID_REQUEST);
    }

    /**
     * The answer to a {@code tools/call} that names no tool, as the text that goes on the wire.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String noToolName(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_INVALID_PARAMS, McpConstants.REFUSAL_NO_TOOL_NAME);
    }

    /**
     * The answer the stdio bridge gives a request other than a {@code tools/call} that no attached EDT took, as the
     * text that goes on the wire.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String notAttached(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_NOT_ATTACHED, McpConstants.REFUSAL_NOT_ATTACHED);
    }

    /**
     * The answer to a request that repeats the id of another of the client's requests still under way, whatever its
     * method, as the text that goes on the wire: a request JSON-RPC does not allow. A tool result under that id would
     * tell the call that holds it, which may be running, that nothing ran.
     *
     * @param id the request id, as {@link #errorEnvelope} takes it
     * @return the JSON-RPC message
     */
    public static String duplicateId(Object id)
    {
        return errorEnvelope(id, McpConstants.ERROR_INVALID_REQUEST, McpConstants.REFUSAL_DUPLICATE_ID);
    }

    /**
     * A notification, as the text that goes on the wire.
     *
     * @param method the method
     * @param params its parameters, or {@code null} for none
     * @return the JSON-RPC message
     */
    public static String notification(String method, JsonElement params)
    {
        JsonObject message = new JsonObject();
        message.addProperty(McpKeys.JSONRPC, McpConstants.JSONRPC_VERSION);
        return call(message, method, params);
    }

    /**
     * A request, as the text that goes on the wire: what the plugin sends where it is the client - the in-process
     * bridge's tool call, the shutdown client's {@code initialize}. A {@link #notification} is the same message
     * without an id.
     *
     * @param id the request id, as {@link #resultEnvelope} takes it
     * @param method the method
     * @param params its parameters, or {@code null} for none
     * @return the JSON-RPC message
     */
    public static String request(Object id, String method, JsonElement params)
    {
        return call(envelope(id), method, params);
    }

    /** A message's method and parameters after its head: the version, and the id of a request. */
    private static String call(JsonObject head, String method, JsonElement params)
    {
        head.addProperty(McpKeys.METHOD, method);
        if (params != null)
        {
            head.add(McpKeys.PARAMS, params);
        }
        return head.toString();
    }

    /** The envelope's version and id; an id that is not a string or a number is never echoed: it is null. */
    private static JsonObject envelope(Object id)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpKeys.JSONRPC, McpConstants.JSONRPC_VERSION);
        JsonElement token;
        if (id instanceof JsonElement element)
        {
            token = element;
        }
        else if (id instanceof String text)
        {
            token = new JsonPrimitive(text);
        }
        else if (id instanceof Number number)
        {
            token = new JsonPrimitive(number);
        }
        else
        {
            token = JsonNull.INSTANCE;
        }
        envelope.add(McpKeys.ID, token);
        return envelope;
    }

    public String getJsonrpc()
    {
        return jsonrpc;
    }
    
    public Object getId()
    {
        return id;
    }
    
    public Object getResult()
    {
        return result;
    }
}
