/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/**
 * JSON-RPC in the proxy, in one place: how a client's message is read - once, for every answer the proxy gives
 * and every request it forwards - and every envelope the proxy writes: a request, a notification, a result, an
 * error, a tool result, the id an answer carries.
 *
 * <p>A message is read by the rules of the EDT plugin's {@code JsonRpcRequest}, so the proxy answers a message
 * it cannot dispatch exactly as an EDT would.
 */
final class JsonRpc
{
    private JsonRpc()
    {
        // Static helpers only
    }

    /**
     * A client's message, read once.
     *
     * @param json the message, or {@code null} when it is not a valid JSON-RPC 2.0 message
     * @param method its method when that is a JSON string, else {@code null}
     * @param id the id an answer to it carries ({@link #answerableId}), or {@code null}
     * @param notification whether it is a JSON-RPC 2.0 notification: valid, and without an id - an id that is
     *            {@code null} counts as none
     * @param refusal the answer to a message that cannot be dispatched, or {@code null} when it can be
     */
    record Message(JsonObject json, String method, Object id, boolean notification, String refusal)
    {
        /**
         * @return whether the message is a valid JSON-RPC 2.0 message. One that is not - text that is not JSON,
         *         JSON that is not an object, parameters that cannot be read, a version, method or id of the wrong
         *         kind - is refused before anything else is asked of it, its session included, as the plugin does.
         *         A valid message may still be refused ({@link #refusal}), once its session is known.
         */
        boolean valid()
        {
            return json != null;
        }
    }

    /**
     * Reads a client's message. The answer to one that cannot be dispatched is the plugin's: text that is not JSON
     * is a parse error; any other is an invalid request, answered under its id when that is a string or a number -
     * a message that is not a JSON object, a {@code jsonrpc} other than the string {@code "2.0"}, a method that is
     * not a string, an id of another type, parameters that are not an object or name a member twice. A
     * {@code notifications/*} method that carries an id is a request for a method nobody has. A request method
     * without an id is never served nor forwarded: the proxy cannot tell a method no EDT has from one it would
     * forward, so each is an invalid request.
     *
     * @param raw the message as it arrived
     * @return the message; never {@code null}
     */
    static Message read(String raw)
    {
        JsonElement value;
        try
        {
            // The lenient parser reads an empty or blank text as nothing at all.
            value = raw.isBlank() ? null : JsonParser.parseString(raw);
        }
        catch (RuntimeException e)
        {
            value = null;
        }
        if (value == null)
        {
            return new Message(null, null, null, false,
                error(McpWire.ERROR_PARSE, McpWire.MESSAGE_INVALID_JSON, null));
        }
        if (!value.isJsonObject())
        {
            return new Message(null, null, null, false, invalidRequest(null));
        }
        JsonObject json = value.getAsJsonObject();
        JsonElement idMember = json.get(McpWire.KEY_ID);
        Object id = answerableId(idMember);
        if (!paramsCanBeRead(raw))
        {
            return new Message(null, null, id, false, invalidRequest(id));
        }
        String method = string(json.get(McpWire.KEY_METHOD));
        boolean noId = idMember == null || idMember.isJsonNull();
        boolean valid = McpWire.JSONRPC_VERSION.equals(string(json.get(McpWire.KEY_JSONRPC))) && method != null
            && (noId || id != null);
        if (!valid)
        {
            return new Message(null, method, id, false, invalidRequest(id));
        }
        if (method.startsWith(McpWire.NOTIFICATION_PREFIX))
        {
            return noId ? new Message(json, method, null, true, null)
                : new Message(json, method, id,
                    false, error(McpWire.ERROR_METHOD_NOT_FOUND, McpWire.MESSAGE_METHOD_NOT_FOUND, id));
        }
        return new Message(json, method, id, false, noId ? invalidRequest(null) : null);
    }

    private static String invalidRequest(Object id)
    {
        return error(McpWire.ERROR_INVALID_REQUEST, McpWire.MESSAGE_INVALID_REQUEST, id);
    }

    /** A member that is a JSON string, as that string; anything else as {@code null}. */
    private static String string(JsonElement member)
    {
        return member != null && member.isJsonPrimitive() && member.getAsJsonPrimitive().isString()
            ? member.getAsString() : null;
    }

    /**
     * Whether every {@code params} member of a message object is absent, {@code null} or an object that names
     * each of its members once - what the plugin can read. Read from the text: the parsed object keeps only the
     * last of two members of one name.
     */
    private static boolean paramsCanBeRead(String raw)
    {
        try (JsonReader in = new JsonReader(new StringReader(raw)))
        {
            in.setLenient(true);
            in.beginObject();
            while (in.hasNext())
            {
                if (!McpWire.KEY_PARAMS.equals(in.nextName()) || in.peek() == JsonToken.NULL)
                {
                    in.skipValue();
                    continue;
                }
                if (in.peek() != JsonToken.BEGIN_OBJECT)
                {
                    return false;
                }
                Set<String> names = new HashSet<>();
                in.beginObject();
                while (in.hasNext())
                {
                    if (!names.add(in.nextName()))
                    {
                        return false;
                    }
                    in.skipValue();
                }
                in.endObject();
            }
            return true;
        }
        catch (IOException | RuntimeException e)
        {
            return false;
        }
    }

    /**
     * The id an answer may carry: a string or a number - as the client wrote it - and nothing else. The one
     * definition of it in the proxy, the same as {@link WireIds#key}'s.
     *
     * @param id the {@code id} member, may be {@code null}
     * @return a {@link String}, a {@link Number} that prints the client's literal, or {@code null}
     */
    static Object answerableId(JsonElement id)
    {
        if (WireIds.key(id) == null)
        {
            return null;
        }
        JsonPrimitive primitive = id.getAsJsonPrimitive();
        return primitive.isNumber() ? primitive.getAsNumber() : primitive.getAsString();
    }

    /**
     * Writes the {@code id} member of an envelope: {@code null} as an explicit {@code "id":null}, which JSON-RPC
     * requires for an id that cannot be told, a number as that number, anything else as a string.
     *
     * @param envelope the envelope
     * @param id the id (String, Number, or {@code null})
     */
    static void writeId(JsonObject envelope, Object id)
    {
        if (id == null)
        {
            envelope.add(McpWire.KEY_ID, JsonNull.INSTANCE);
        }
        else if (id instanceof Number number)
        {
            envelope.addProperty(McpWire.KEY_ID, number);
        }
        else
        {
            envelope.addProperty(McpWire.KEY_ID, String.valueOf(id));
        }
    }

    /**
     * A JSON-RPC 2.0 request.
     *
     * @param id its id (String or Number)
     * @param method its method
     * @param params its params
     * @return the request
     */
    static JsonObject request(Object id, String method, JsonObject params)
    {
        JsonObject request = new JsonObject();
        request.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        writeId(request, id);
        request.addProperty(McpWire.KEY_METHOD, method);
        request.add(McpWire.KEY_PARAMS, params);
        return request;
    }

    /**
     * A JSON-RPC 2.0 notification.
     *
     * @param method its method
     * @param params its params
     * @return the notification
     */
    static JsonObject notification(String method, JsonObject params)
    {
        JsonObject notification = new JsonObject();
        notification.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        notification.addProperty(McpWire.KEY_METHOD, method);
        notification.add(McpWire.KEY_PARAMS, params);
        return notification;
    }

    /**
     * A JSON-RPC success response.
     *
     * @param result its result
     * @param id the id to echo (String, Number, or {@code null})
     * @return the serialized response
     */
    static String result(JsonObject result, Object id)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        writeId(envelope, id);
        envelope.add(McpWire.KEY_RESULT, result);
        return Json.compact(envelope);
    }

    /**
     * A JSON-RPC error response: {@code {"jsonrpc":"2.0","error":{"code":N,"message":"..."},"id":...}}.
     *
     * @param code the error code
     * @param message the message ({@code null} becomes {@value #UNKNOWN_ERROR})
     * @param id the id to echo (String, Number, or {@code null})
     * @return the serialized response
     */
    static String error(int code, String message, Object id)
    {
        JsonObject envelope = new JsonObject();
        envelope.addProperty(McpWire.KEY_JSONRPC, McpWire.JSONRPC_VERSION);
        JsonObject error = new JsonObject();
        error.addProperty(McpWire.KEY_CODE, code);
        error.addProperty(McpWire.KEY_MESSAGE, message != null ? message : UNKNOWN_ERROR);
        envelope.add(McpWire.KEY_ERROR, error);
        writeId(envelope, id);
        return Json.compact(envelope);
    }

    /** What an error without a message says. */
    static final String UNKNOWN_ERROR = "Unknown error"; //$NON-NLS-1$

    /**
     * A tool result: its payload in {@code structuredContent} with a one-line digest as text - or, for a client
     * that opted out of {@code structuredContent}, the payload itself as text, capped like every text channel.
     *
     * @param structured the payload
     * @param digest the text for a client that reads the payload from {@code structuredContent}
     * @param id the id to echo
     * @param allowStructuredContent whether the calling session accepts {@code structuredContent}
     * @return the serialized response
     */
    static String toolResult(JsonObject structured, String digest, Object id, boolean allowStructuredContent)
    {
        return result(toolResultBody(structured, digest, allowStructuredContent), id);
    }

    /**
     * A tool-level error in the plugin's {@code ToolResult.error} shape: the message as text, the payload
     * {@code {"success":false,"error":"..."}} in {@code structuredContent} unless the client opted out of it, and
     * {@code isError:true}.
     *
     * @param message the actionable message ({@code null} becomes {@value #UNKNOWN_ERROR})
     * @param id the id to echo
     * @param allowStructuredContent whether the calling session accepts {@code structuredContent}
     * @return the serialized response
     */
    static String toolError(String message, Object id, boolean allowStructuredContent)
    {
        String text = message != null ? message : UNKNOWN_ERROR;
        JsonObject structured = new JsonObject();
        structured.addProperty(McpWire.KEY_SUCCESS, false);
        structured.addProperty(McpWire.KEY_ERROR, text);
        JsonObject result = allowStructuredContent ? toolResultBody(structured, text, true) : new JsonObject();
        if (!allowStructuredContent)
        {
            // The message stays in the text channel, the only one such a client reads.
            result.add(McpWire.KEY_CONTENT, textContent(text));
        }
        result.addProperty(McpWire.KEY_IS_ERROR, true);
        return result(result, id);
    }

    private static JsonObject toolResultBody(JsonObject structured, String digest, boolean allowStructuredContent)
    {
        JsonObject result = new JsonObject();
        if (allowStructuredContent)
        {
            result.add(McpWire.KEY_CONTENT, textContent(digest));
            result.add(McpWire.KEY_STRUCTURED_CONTENT, structured);
        }
        else
        {
            // A client that opted out still needs the DATA: it goes into the text channel, which is what a backend
            // gives such a client, instead of the one-line digest.
            result.add(McpWire.KEY_CONTENT, payloadAsText(structured));
        }
        return result;
    }

    /**
     * A payload as the text channel of a client that cannot take {@code structuredContent}: its JSON, capped like
     * every text the proxy writes ({@link FanOut#capText}).
     *
     * @param structured the payload
     * @return a one-item {@code content} array
     */
    static JsonArray payloadAsText(JsonElement structured)
    {
        return textContent(FanOut.capText(Json.compact(structured)));
    }

    /**
     * @param text the text
     * @return a one-item {@code content} array carrying it as a plain {@code text} block
     */
    static JsonArray textContent(String text)
    {
        JsonObject item = new JsonObject();
        item.addProperty(McpWire.KEY_TYPE, McpWire.TYPE_TEXT);
        item.addProperty(McpWire.KEY_TEXT, text);
        JsonArray content = new JsonArray();
        content.add(item);
        return content;
    }
}
