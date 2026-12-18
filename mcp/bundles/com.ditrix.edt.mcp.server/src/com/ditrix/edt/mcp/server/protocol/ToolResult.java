/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.HashMap;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Builder for MCP tool results.
 * Uses GsonProvider for JSON serialization to avoid manual string building.
 */
public class ToolResult
{
    /** The member every tool payload carries: {@code true}, or {@code false} for an error. Read by the proxy too. */
    public static final String KEY_SUCCESS = "success"; //$NON-NLS-1$

    /** What went wrong, in an error payload. */
    public static final String KEY_ERROR = "error"; //$NON-NLS-1$

    /** An error returned after the tool committed a model mutation. */
    public static final String KEY_MUTATION_COMMITTED = "mutationCommitted"; //$NON-NLS-1$

    /** An error from a mutating API that does not report whether it rolled back. */
    public static final String KEY_MUTATION_OUTCOME_UNKNOWN = "mutationOutcomeUnknown"; //$NON-NLS-1$

    /** A notice on a successful payload, added by {@link #appendNote}. */
    public static final String KEY_NOTE = "note"; //$NON-NLS-1$

    private final Map<String, Object> data;
    private boolean preserveNulls;
    
    private ToolResult()
    {
        this(new HashMap<>());
    }

    private ToolResult(Map<String, Object> data)
    {
        this.data = data;
    }
    
    /**
     * Creates a new success result.
     */
    public static ToolResult success()
    {
        ToolResult result = new ToolResult();
        result.data.put(KEY_SUCCESS, true);
        return result;
    }
    
    /**
     * Creates a new error result.
     * 
     * @param message error message
     */
    public static ToolResult error(String message)
    {
        ToolResult result = new ToolResult();
        result.data.put(KEY_SUCCESS, false);
        // Always carry a non-null error message: the default Gson omits null fields,
        // so error(null) would otherwise drop the "error" key entirely (e.g. an
        // exception whose getMessage() is null, like a raw NPE). Tools pass
        // e.getMessage() directly, so coalesce here once for the whole contract.
        result.data.put(KEY_ERROR, message != null ? message : McpConstants.UNKNOWN_ERROR);
        return result;
    }

    /**
     * Creates an error returned after the tool has already committed a model mutation.
     *
     * <p>The boolean is a machine contract, independent of the human error wording. Test harnesses
     * and clients can therefore require a reset after any such result without maintaining a list of
     * phrases used by individual tools.</p>
     *
     * @param message error message
     * @return a failed result carrying {@code mutationCommitted:true}
     */
    public static ToolResult errorAfterMutation(String message)
    {
        return error(message).put(KEY_MUTATION_COMMITTED, true);
    }

    /**
     * Creates an error from an opaque mutating API whose failure does not report whether it rolled
     * back. This is intentionally distinct from {@code mutationCommitted}: callers must reset, but
     * the tool must not claim a commit it could not observe.
     *
     * @param message error message
     * @return a failed result carrying {@code mutationOutcomeUnknown:true}
     */
    public static ToolResult errorWithUnknownMutationOutcome(String message)
    {
        return error(message).put(KEY_MUTATION_OUTCOME_UNKNOWN, true);
    }

    /** True only for an explicit boolean success:false; Markdown and malformed JSON are not errors. */
    public static boolean isErrorPayload(String result)
    {
        return explicitError(result) != null;
    }

    /** Shares one parse between the success check and any mutation marker updates. */
    static JsonObject explicitError(String result)
    {
        if (result == null)
        {
            return null;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(result);
            if (!parsed.isJsonObject())
            {
                return null;
            }
            JsonObject object = parsed.getAsJsonObject();
            JsonElement success = object.get(KEY_SUCCESS);
            return success != null && success.isJsonPrimitive()
                && success.getAsJsonPrimitive().isBoolean() && !success.getAsBoolean() ? object : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /** Appends a diagnostic to an error while retaining its other fields. */
    public ToolResult withNote(String note)
    {
        if (Boolean.FALSE.equals(data.get(KEY_SUCCESS)) && note != null && !note.isEmpty())
        {
            Object error = data.get(KEY_ERROR);
            String message = error instanceof JsonElement element ? element.getAsString() : String.valueOf(error);
            data.put(KEY_ERROR, message.isEmpty() ? note : message + " " + note);
        }
        return this;
    }

    /** Parses an existing object once for further result assembly. */
    public static ToolResult parse(String json)
    {
        JsonObject object = JsonParser.parseString(json).getAsJsonObject();
        ToolResult result = new ToolResult(new java.util.LinkedHashMap<>());
        result.preserveNulls = true;
        object.entrySet().forEach(entry -> result.data.put(entry.getKey(), entry.getValue()));
        JsonElement success = object.get(KEY_SUCCESS);
        if (success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean())
        {
            result.data.put(KEY_SUCCESS, success.getAsBoolean());
        }
        return result;
    }

    /** Appends to an explicit error; other payloads pass through byte for byte. */
    public static String appendErrorNote(String json, String note)
    {
        if (note == null || note.isEmpty()) { return json; }
        try
        {
            ToolResult result = parse(json);
            Object error = result.data.get(KEY_ERROR);
            if (!Boolean.FALSE.equals(result.data.get(KEY_SUCCESS)) || error == null
                || error instanceof JsonElement element && !element.isJsonPrimitive()) { return json; }
            return result.withNote(note).toJson();
        }
        catch (RuntimeException e) { return json; }
    }

    /**
     * Adds a notice to a JSON object payload: to an error's message, or as {@link #KEY_NOTE} of any
     * other object, after a note it already carries.
     *
     * @return the payload with the notice, or {@code null} when it is not a JSON object (Markdown)
     */
    public static String appendNote(String json, String note)
    {
        ToolResult result;
        try { result = parse(json); }
        catch (RuntimeException e) { return null; }
        if (note == null || note.isEmpty()) { return json; }
        if (isErrorPayload(json)) { return appendErrorNote(json, note); }
        Object previous = result.data.get(KEY_NOTE);
        String notes = note;
        if (previous instanceof JsonElement element && !element.isJsonNull())
        {
            if (!element.isJsonPrimitive()) { return json; }
            notes = element.getAsString() + " " + note; //$NON-NLS-1$
        }
        return result.put(KEY_NOTE, notes).toJson();
    }

    /**
     * Adds any object field (will be serialized by Gson).
     */
    public ToolResult put(String key, Object value)
    {
        data.put(key, value);
        return this;
    }
    
    /**
     * Converts to JSON string.
     */
    public String toJson()
    {
        return preserveNulls ? GsonProvider.toJsonSerializeNulls(data) : GsonProvider.toJson(data);
    }
}
