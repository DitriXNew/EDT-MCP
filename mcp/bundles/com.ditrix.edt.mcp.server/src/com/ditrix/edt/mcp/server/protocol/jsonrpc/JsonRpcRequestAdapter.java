/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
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

    private static final TypeAdapter<String> TEXT = DEFAULTS.getAdapter(String.class);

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
                case "jsonrpc": //$NON-NLS-1$
                    // The version is the JSON string "2.0"; a number that prints the same is not it.
                    if (in.peek() == JsonToken.STRING)
                    {
                        request.setJsonrpc(in.nextString());
                    }
                    else
                    {
                        // Also over an earlier string: the last member decides, as in any JSON object.
                        in.skipValue();
                        request.setJsonrpc(null);
                    }
                    break;
                case "id": //$NON-NLS-1$
                    request.setId(id(in));
                    break;
                case "method": //$NON-NLS-1$
                    request.setMethod(TEXT.read(in));
                    break;
                case "params": //$NON-NLS-1$
                    request.setParams(params(in));
                    break;
                default:
                    in.skipValue();
                    break;
            }
        }
        in.endObject();
        return request;
    }

    private static Map<String, Object> params(JsonReader in) throws IOException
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
            Object value = JsonRpcRequest.PARAM_REQUEST_ID.equals(name) ? id(in) : VALUE.read(in);
            if (params.put(name, value) != null)
            {
                throw new JsonSyntaxException("duplicate key: " + name); //$NON-NLS-1$
            }
        }
        in.endObject();
        return params;
    }

    /** A number as the {@link Number} that prints its literal; any other value as Gson reads it by default. */
    private static Object id(JsonReader in)
    {
        JsonElement value = JsonParser.parseReader(in);
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber())
        {
            return value.getAsNumber();
        }
        return VALUE.fromJsonTree(value);
    }
}
