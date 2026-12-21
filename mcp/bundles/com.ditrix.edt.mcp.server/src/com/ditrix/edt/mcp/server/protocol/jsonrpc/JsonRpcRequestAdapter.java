/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

/**
 * Reads a {@link JsonRpcRequest} with the two members that name a request - {@code id}, and the
 * {@code params.requestId} of a cancellation - kept exactly as the client wrote them.
 *
 * <p>Gson reads a number into an untyped field as a {@code double}, which cannot tell
 * {@code 9007199254740992} from {@code 9007199254740993}: two calls would be one to the call registry, and an
 * answer would carry an id its client never sent. A numeric id read here is a {@link Number} that prints its
 * own literal, so the key built from it and the id echoed back are both exact. Everything else is read as Gson
 * reads it by default.
 */
final class JsonRpcRequestAdapter extends TypeAdapter<JsonRpcRequest>
{
    /** Reads and writes what this adapter does not treat specially, with Gson's defaults. */
    private static final Gson DEFAULTS = new Gson();

    private static final TypeAdapter<JsonRpcRequest> FIELDS = DEFAULTS.getAdapter(JsonRpcRequest.class);

    private static final TypeAdapter<Object> VALUE = DEFAULTS.getAdapter(Object.class);

    private static final Gson READER =
        new GsonBuilder().registerTypeAdapter(JsonRpcRequest.class, new JsonRpcRequestAdapter()).create();

    /**
     * Reads one request.
     *
     * @param json the JSON-RPC message
     * @return the request, or {@code null} for an empty message or the literal {@code null}
     * @throws JsonSyntaxException when the message is not a JSON-RPC request object
     */
    static JsonRpcRequest read(String json)
    {
        return READER.fromJson(json, JsonRpcRequest.class);
    }

    @Override
    public void write(JsonWriter out, JsonRpcRequest request) throws IOException
    {
        FIELDS.write(out, request);
    }

    @Override
    public JsonRpcRequest read(JsonReader in) throws IOException
    {
        if (in.peek() == JsonToken.NULL)
        {
            in.nextNull();
            return null;
        }
        JsonRpcRequest request = new JsonRpcRequest();
        in.beginObject();
        while (in.hasNext())
        {
            switch (in.nextName())
            {
                case McpKeys.JSONRPC:
                    request.setJsonrpc(string(in));
                    break;
                case McpKeys.ID:
                    JsonElement token = JsonParser.parseReader(in);
                    request.setIdToken(token);
                    request.setId(exact(token));
                    break;
                case McpKeys.METHOD:
                    request.setMethod(string(in));
                    break;
                case McpKeys.PARAMS:
                    request.setParams(params(in, request));
                    break;
                default:
                    in.skipValue();
                    break;
            }
        }
        in.endObject();
        return request;
    }

    private static Map<String, Object> params(JsonReader in, JsonRpcRequest request) throws IOException
    {
        if (in.peek() == JsonToken.NULL)
        {
            in.nextNull();
            return null; // NOSONAR null is the absent params object, as the default reading gives it
        }
        Map<String, Object> params = new LinkedHashMap<>();
        in.beginObject();
        while (in.hasNext())
        {
            String name = in.nextName();
            // A member seen before is a duplicate whatever its first value was, a null included.
            if (params.containsKey(name))
            {
                throw new JsonSyntaxException("duplicate key: " + name); //$NON-NLS-1$
            }
            if ("arguments".equals(name))
            {
                JsonElement token = JsonParser.parseReader(in);
                request.setArgumentToken(token);
                params.put(name, VALUE.fromJsonTree(token));
                continue;
            }
            Object value = JsonRpcRequest.PARAM_REQUEST_ID.equals(name) ? exact(JsonParser.parseReader(in))
                : VALUE.read(in);
            params.put(name, value);
        }
        in.endObject();
        return params;
    }

    /**
     * The version and the method are JSON strings. Anything else leaves the member unset - also over an earlier
     * string: the last member decides, as in any JSON object - and the message is then not a valid one.
     */
    private static String string(JsonReader in) throws IOException
    {
        if (in.peek() == JsonToken.STRING)
        {
            return in.nextString();
        }
        in.skipValue();
        return null; // NOSONAR null is the unset member
    }

    /** A number as the {@link Number} that prints its literal; any other value as Gson reads it by default. */
    private static Object exact(JsonElement value)
    {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber())
        {
            return value.getAsNumber();
        }
        return VALUE.fromJsonTree(value);
    }

    private static final String[] HEADER = { McpKeys.JSONRPC, McpKeys.ID, McpKeys.METHOD };

    /**
     * Reads what decides how a message is treated - its version, its method, its id - from a message that is
     * already parsed, by the same rules as {@link JsonRpcRequest#fromJson}; the parameters are left out, so a message whose
     * parameters cannot be read still yields the id its {@link JsonRpcRequest#refusal} is answered under.
     *
     * @param message the parsed message
     * @return its header
     */
    static JsonRpcRequest header(JsonObject message)
    {
        JsonObject head = new JsonObject();
        for (String member : HEADER)
        {
            if (message.has(member))
            {
                head.add(member, message.get(member));
            }
        }
        return READER.fromJson(head, JsonRpcRequest.class);
    }
}
