/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Pattern;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Thin, null-safe JSON helpers around one shared {@link Gson} instance.
 *
 * <p>The proxy only ever <b>parses</b> request JSON to pick a route and <b>builds</b> its own
 * small responses; a forwarded body is rewritten only to drop the proxy's own {@code workspace} argument.
 * All helpers return {@code null} instead of throwing on malformed or missing data, so the callers can degrade
 * gracefully.
 */
public final class Json
{
    /**
     * The single shared Gson instance (thread-safe). It writes an explicit {@code null} member: an answer whose id
     * cannot be told carries {@code "id":null}, and a client's message the proxy re-serialises keeps every member
     * it had - a {@code null} argument of a write is an argument too. Nothing is escaped that JSON does not require,
     * as in the plugin's Gson: an id is echoed exactly as written, and nothing the proxy writes is read as HTML.
     */
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    /**
     * How deep a value the proxy takes may nest. Copying and writing a tree recurse once a level and run out of stack
     * at about ten thousand; no message of MCP or of the plugin comes near this bound.
     */
    static final int MAX_DEPTH = 512;

    /** What ends a line or steers a terminal: control characters and the Unicode line and paragraph separators. */
    private static final Pattern LINE_CONTROLS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]+"); //$NON-NLS-1$

    private Json()
    {
        // utility class
    }

    /**
     * Parses a text into a JSON tree that is safe to copy and to write.
     *
     * @param s the raw JSON text, may be {@code null}
     * @return the value; {@code null} for a null, blank or malformed text and for one nested deeper than
     *         {@link #MAX_DEPTH}
     */
    static JsonElement parse(String s)
    {
        if (s == null || s.isBlank())
        {
            return null;
        }
        try
        {
            JsonElement element = JsonParser.parseString(s);
            return deeperThan(element, MAX_DEPTH) ? null : element;
        }
        catch (RuntimeException | StackOverflowError e)
        {
            return null;
        }
    }

    /** Whether a text is JSON that {@link #parse} refuses for its depth alone. */
    static boolean isTooDeep(String s)
    {
        try
        {
            return s != null && deeperThan(JsonParser.parseString(s), MAX_DEPTH);
        }
        catch (RuntimeException | StackOverflowError e)
        {
            return false;
        }
    }

    /** Whether containers nest deeper than {@code limit}; walks level by level, so no depth overflows the stack. */
    private static boolean deeperThan(JsonElement root, int limit)
    {
        Deque<JsonElement> level = new ArrayDeque<>();
        if (root.isJsonArray() || root.isJsonObject())
        {
            level.add(root);
        }
        for (int depth = 1; !level.isEmpty(); depth++)
        {
            if (depth > limit)
            {
                return true;
            }
            Deque<JsonElement> next = new ArrayDeque<>();
            for (JsonElement element : level)
            {
                Iterable<JsonElement> children = element.isJsonArray() ? element.getAsJsonArray()
                    : element.getAsJsonObject().asMap().values();
                for (JsonElement child : children)
                {
                    if (child.isJsonArray() || child.isJsonObject())
                    {
                        next.add(child);
                    }
                }
            }
            level = next;
        }
        return false;
    }

    /**
     * A text another process sent, for a log line or a terminal.
     *
     * @param s the text, not {@code null}
     * @return it on one line, each run of control characters replaced by a space
     */
    static String singleLine(String s)
    {
        return LINE_CONTROLS.matcher(s).replaceAll(" "); //$NON-NLS-1$
    }

    /**
     * Parses a string into a JSON object.
     *
     * @param s the raw JSON text, may be {@code null}
     * @return the parsed object, or {@code null} on any failure (null/blank input, malformed or too deep JSON,
     *         or a root element that is not a JSON object)
     */
    public static JsonObject parseObject(String s)
    {
        JsonElement element = parse(s);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    /**
     * A member that is a JSON string, as that string; anything else - absent, {@code null}, a number, a boolean, an
     * object, an array - as {@code null}. The strict reading, for a member the protocol defines as a string; see
     * {@link #str} for the lenient one.
     *
     * @param member the member, may be {@code null}
     * @return the string, or {@code null}
     */
    public static String string(JsonElement member)
    {
        return member != null && member.isJsonPrimitive() && member.getAsJsonPrimitive().isString()
            ? member.getAsString() : null;
    }

    /**
     * Reads a primitive member of a JSON object as a string, null-safely - leniently: a number or a boolean is read
     * as its text too. {@link #string} is the strict reading.
     *
     * @param o the object to read from, may be {@code null}
     * @param key the member name, may be {@code null}
     * @return the member's string form when it is a JSON primitive (strings verbatim, numbers and
     *         booleans converted), otherwise {@code null}
     */
    public static String str(JsonObject o, String key)
    {
        if (o == null || key == null)
        {
            return null;
        }
        JsonElement element = o.get(key);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    /**
     * Reads a nested JSON object member, null-safely.
     *
     * @param o the object to read from, may be {@code null}
     * @param key the member name, may be {@code null}
     * @return the nested object, or {@code null} when absent or not a JSON object
     */
    public static JsonObject obj(JsonObject o, String key)
    {
        if (o == null || key == null)
        {
            return null;
        }
        JsonElement element = o.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    /**
     * Serializes a JSON element to its compact (single-line, no extra whitespace) form, member for member: an
     * explicit {@code null} member is written as {@code null}, never dropped.
     *
     * @param e the element to serialize; {@code null} is treated as JSON {@code null}
     * @return the compact JSON text, never {@code null}
     */
    public static String compact(JsonElement e)
    {
        return GSON.toJson(e == null ? JsonNull.INSTANCE : e);
    }

    /**
     * Whether a body is a JSON-RPC response carrying an {@code error} member.
     * <p>
     * JSON-RPC reports failure INSIDE a {@code 200}, so an HTTP status alone cannot tell a
     * completed call from a refused one. An unparseable or non-object body is not an error
     * response - it is not a JSON-RPC response at all - and answers {@code false}.
     *
     * @param body the raw response body (may be {@code null})
     * @return {@code true} when the body is an object with an {@code error} member
     */
    public static boolean isJsonRpcError(String body)
    {
        JsonObject parsed = parseObject(body);
        return parsed != null && parsed.has(McpWire.KEY_ERROR);
    }

    /**
     * The human-readable {@code error.message} of a JSON-RPC error response, for putting a
     * backend's own words into the failure the caller sees instead of a generic one.
     *
     * @param envelope the response (may be {@code null})
     * @return the error message on one line, or {@value McpWire#UNKNOWN_ERROR} - the one placeholder for an error
     *         that gives none
     */
    public static String jsonRpcErrorMessage(JsonObject envelope)
    {
        String message = str(obj(envelope, McpWire.KEY_ERROR), McpWire.KEY_MESSAGE);
        return message == null || message.isBlank() ? McpWire.UNKNOWN_ERROR : singleLine(message);
    }
}
