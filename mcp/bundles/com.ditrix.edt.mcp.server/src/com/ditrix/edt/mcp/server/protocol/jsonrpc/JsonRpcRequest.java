/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.WireIds;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;

/**
 * JSON-RPC 2.0 request object.
 *
 * <p>A message is read with {@link #fromJson}, once, and what the transports need to know about it is asked
 * here: {@link #isValid()}, {@link #isNotification()}, {@link #idToken()}. A numeric {@link #getId() id}, and the
 * {@link #getCancelledRequestId() request id} a cancellation names, are then a {@link Number} that prints
 * the literal the client wrote. A plain Gson would hand both over as a {@code Double}, which has already
 * lost that literal.
 */
public class JsonRpcRequest
{
    /** The {@code params} member of {@code notifications/cancelled} that names the request to cancel. */
    public static final String PARAM_REQUEST_ID = "requestId"; //$NON-NLS-1$

    /** The {@code params} member of {@code notifications/cancelled} that says why, when it says. */
    public static final String PARAM_REASON = "reason"; //$NON-NLS-1$

    // The standalone stdio runtime reads this DTO without the HTTP revision classes.
    private transient boolean stateless;

    public void admitStateless()
    {
        stateless = true;
    }

    public boolean stateless()
    {
        return stateless;
    }

    public boolean isSessionHandshake()
    {
        return !stateless && McpConstants.METHOD_INITIALIZE.equals(method);
    }

    private String jsonrpc;
    private Object id;
    private String method;
    private Map<String, Object> params;
    private transient JsonElement argumentToken;

    void setArgumentToken(JsonElement token)
    {
        argumentToken = token;
    }

    /** Preserve nested numbers and nulls when forwarding a foreign argument object. */
    public String argumentJson()
    {
        return argumentToken == null ? "{}" : argumentToken.toString();
    }

    /** The id member as the message carries it; not a member of the message itself. */
    private transient JsonElement idToken = JsonNull.INSTANCE; // NOSONAR transient is how Gson leaves a field out; never Java-serialized

    private transient boolean idMember; // NOSONAR as above: kept out of the Gson payload

    /**
     * Whether this is a JSON-RPC 2.0 message that names a method: the version is the JSON string
     * {@code "2.0"}, the method is a JSON string, and the id, when there is one, is {@code null} or names a
     * request ({@link WireIds#key}). The one test of it for every transport.
     *
     * @return true for a message that can be dispatched
     */
    public boolean isValid()
    {
        return McpConstants.JSONRPC_VERSION.equals(jsonrpc) && method != null && hasAnswerableId();
    }

    /**
     * Whether the id, when there is one, is {@code null} or names a request: the only ids an answer can carry. A
     * string, a number - but not a numeric literal too long for the reader to tell from a string.
     */
    private boolean hasAnswerableId()
    {
        return idToken.isJsonNull() || WireIds.key(idToken) != null;
    }

    /**
     * Reads a message that can be dispatched.
     *
     * @param message the message as it was received
     * @return the request, or {@code null} when {@link #fromJson} cannot read it or it is not {@link #isValid
     *         valid}; {@link #refusal} is then its answer
     */
    public static JsonRpcRequest readValid(String message)
    {
        try
        {
            JsonRpcRequest request = fromJson(message);
            return request != null && request.isValid() ? request : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * The answer to a message that cannot be dispatched, the same on every transport; there is always one. Text
     * that is not JSON - no text, an empty or a blank one among it - is a parse error. Any other message is an invalid
     * request, answered under its id when that id is a string or a number, and under a null id otherwise: JSON
     * that is not an object, an id of another type, a message without an id whose parameters cannot be read.
     *
     * @param message a message {@link #readValid} refused
     * @return the JSON-RPC error response
     */
    public static String refusal(String message)
    {
        JsonElement value;
        try
        {
            // The lenient parser reads an empty or blank text as JSON null.
            value = message == null || message.isBlank() ? null : JsonParser.parseString(message);
        }
        catch (RuntimeException e)
        {
            value = null;
        }
        if (value == null)
        {
            return JsonRpcResponse.errorEnvelope(null, McpConstants.ERROR_PARSE, McpConstants.REFUSAL_INVALID_JSON);
        }
        JsonElement id = JsonNull.INSTANCE;
        if (value.isJsonObject())
        {
            JsonRpcRequest header = JsonRpcRequestAdapter.header(value.getAsJsonObject());
            if (header.hasAnswerableId())
            {
                id = header.idToken();
            }
        }
        return JsonRpcErrors.invalidRequest(id);
    }

    /**
     * The answer a valid message gets before it is dispatched, the same on every transport; the one test of it.
     * MCP notifications are exactly the {@code notifications/*} methods. One of them that carries an id is a request
     * for a method this server does not have: it cancels nothing, completes no handshake, and is answered as every
     * such request is. Any other method without an id is refused for that alone, before its method is looked up -
     * whether this server has it or not, so that a transport that does not know the method list gives the same
     * answer: nothing runs and nothing is relayed for it.
     *
     * @return that answer, or {@code null} when the message is dispatched: a request with an id, a notification,
     *         or a message that is not {@link #isValid valid} ({@link #refusal} answers that one)
     */
    public String answerBeforeDispatch()
    {
        if (!isValid())
        {
            return null;
        }
        if (method.startsWith(McpConstants.NOTIFICATION_PREFIX))
        {
            return id != null ? JsonRpcErrors.methodNotFound(idToken) : null;
        }
        return id == null
            ? JsonRpcErrors.invalidRequest(null)
            : null;
    }

    /**
     * Whether this is a notification: a valid message without an id. An explicit {@code "id": null} counts as no
     * id on purpose, for compatibility: the server accepted such a notification before, and a client library that
     * writes {@code "id":null} into its notifications would otherwise fail its handshake. Only a
     * {@code notifications/*} method is one once {@link #answerBeforeDispatch} has refused the others.
     *
     * @return true for a notification
     */
    public boolean isNotification()
    {
        return isValid() && id == null;
    }

    /** @return the id as the message carries it - the exact token - or JSON null when it has none */
    public JsonElement idToken()
    {
        return idToken;
    }

    /** @return whether the message has an {@code id} member at all, also one that is null */
    public boolean hasIdMember()
    {
        return idMember;
    }

    void setIdToken(JsonElement token)
    {
        this.idToken = token;
        this.idMember = true;
    }

    /**
     * Reads a request from a JSON-RPC message.
     *
     * @param json the message
     * @return the request, or {@code null} for an empty message or the literal {@code null}
     * @throws com.google.gson.JsonSyntaxException when the message is not a JSON-RPC request object
     */
    public static JsonRpcRequest fromJson(String json)
    {
        return JsonRpcRequestAdapter.read(json);
    }

    public String getJsonrpc()
    {
        return jsonrpc;
    }
    
    public void setJsonrpc(String jsonrpc)
    {
        this.jsonrpc = jsonrpc;
    }
    
    public Object getId()
    {
        return id;
    }
    
    public void setId(Object id)
    {
        this.id = id;
    }
    
    public String getMethod()
    {
        return method;
    }
    
    public void setMethod(String method)
    {
        this.method = method;
    }
    
    public Map<String, Object> getParams()
    {
        return params;
    }
    
    public void setParams(Map<String, Object> params)
    {
        this.params = params;
    }
    
    /**
     * Gets the id of the request a {@code notifications/cancelled} names.
     *
     * @return {@code params.requestId} as the client wrote it, or {@code null} when the member is absent
     */
    public Object getCancelledRequestId()
    {
        return params != null ? params.get(PARAM_REQUEST_ID) : null;
    }

    /**
     * Gets a string parameter value.
     */
    public String getStringParam(String name)
    {
        if (params == null)
        {
            return null;
        }
        Object value = params.get(name);
        return value != null ? value.toString() : null;
    }
    
    /**
     * Gets the nested "arguments" map from params (for tools/call).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getArguments()
    {
        if (params == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        Object args = params.get("arguments"); //$NON-NLS-1$
        if (args instanceof Map)
        {
            return (Map<String, Object>) args;
        }
        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }
    
    /**
     * Gets the tool name from params.name (for tools/call).
     */
    public String getToolName()
    {
        return getStringParam("name"); //$NON-NLS-1$
    }
}
