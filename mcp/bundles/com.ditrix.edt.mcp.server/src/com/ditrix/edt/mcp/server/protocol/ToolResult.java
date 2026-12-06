/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.HashMap;
import java.util.List;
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
        if (result == null)
        {
            return false;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(result);
            if (!parsed.isJsonObject())
            {
                return false;
            }
            JsonElement success = parsed.getAsJsonObject().get(KEY_SUCCESS);
            return success != null && success.isJsonPrimitive()
                && success.getAsJsonPrimitive().isBoolean() && !success.getAsBoolean();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /**
     * Adds the post-mutation marker to an already-built error result.
     *
     * <p>This is the return-path counterpart of {@link #errorAfterMutation(String)}. A writer may
     * build or catch an ordinary error deep below the line that knows whether its transaction has
     * committed. Rebuilding the message there is both lossy and easy to forget; the request's write
     * scope instead calls this once, at the result choke point. Only an explicit
     * {@code success:false} JSON object is changed. Successes, Markdown payloads and malformed
     * strings pass through byte-for-byte.</p>
     *
     * @param result the tool result about to be returned
     * @return {@code result}, or the same error object carrying {@code mutationCommitted:true}
     */
    public static String markErrorAfterMutation(String result)
    {
        return markError(result, KEY_MUTATION_COMMITTED);
    }

    /** Adds {@code mutationOutcomeUnknown:true} to an already-built explicit error result. */
    public static String markErrorWithUnknownMutationOutcome(String result)
    {
        return markError(result, KEY_MUTATION_OUTCOME_UNKNOWN);
    }

    /**
     * An error answered after the operation was admitted to change something: marked
     * {@code mutationOutcomeUnknown:true} and told so in its text ({@link McpConstants#OUTCOME_UNKNOWN}), unless it
     * carries a recorded commit, which outranks uncertainty. Existing unknown markers receive the canonical text
     * too, without duplicating it. Success and non-JSON pass unchanged.
     */
    public static String markErrorAfterAdmittedMutation(String result)
    {
        return markErrorAfterAdmittedMutation(result, true);
    }

    /**
     * Normalizes existing mutation evidence, adding unknown only when {@code admitted} is true. A previously
     * recorded unknown is evidence in its own right, even if this phase admitted no mutation.
     */
    public static String markErrorAfterAdmittedMutation(String result, boolean admitted)
    {
        if (!isErrorPayload(result))
        {
            return result;
        }
        try
        {
            JsonObject object = JsonParser.parseString(result).getAsJsonObject();
            if (isTrue(object.get(KEY_MUTATION_COMMITTED)))
            {
                object.remove(KEY_MUTATION_OUTCOME_UNKNOWN);
                return GsonProvider.toJson(object);
            }
            if (!admitted && !isTrue(object.get(KEY_MUTATION_OUTCOME_UNKNOWN))) return result;
            JsonElement error = object.get(KEY_ERROR);
            String message = error != null && error.isJsonPrimitive() ? error.getAsString()
                : McpConstants.UNKNOWN_ERROR;
            if (!message.contains(McpConstants.OUTCOME_UNKNOWN))
            {
                object.addProperty(KEY_ERROR, message + " " + McpConstants.OUTCOME_UNKNOWN); //$NON-NLS-1$
            }
            object.addProperty(KEY_MUTATION_OUTCOME_UNKNOWN, true);
            return GsonProvider.toJson(object);
        }
        catch (RuntimeException e)
        {
            return result;
        }
    }

    private static boolean isTrue(JsonElement element)
    {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
            && element.getAsBoolean();
    }

    private static String markError(String result, String marker)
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
                return result;
            }
            JsonObject object = parsed.getAsJsonObject();
            JsonElement success = object.get(KEY_SUCCESS);
            if (success == null || !success.isJsonPrimitive()
                || !success.getAsJsonPrimitive().isBoolean() || success.getAsBoolean())
            {
                return result;
            }
            // The markers are a strongest-known-state classification, not independent flags.
            // A known commit outranks uncertainty (for example: project 1 cleaned, project 2 then
            // failed opaquely), and a later uncertainty stamp must never weaken an existing fact.
            if (KEY_MUTATION_COMMITTED.equals(marker))
            {
                object.remove(KEY_MUTATION_OUTCOME_UNKNOWN);
            }
            else
            {
                JsonElement committed = object.get(KEY_MUTATION_COMMITTED);
                if (committed != null && committed.isJsonPrimitive()
                    && committed.getAsJsonPrimitive().isBoolean() && committed.getAsBoolean())
                {
                    return GsonProvider.toJson(object);
                }
            }
            object.addProperty(marker, true);
            return GsonProvider.toJson(object);
        }
        catch (RuntimeException e)
        {
            return result;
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
     * Adds a string field.
     */
    public ToolResult put(String key, String value)
    {
        data.put(key, value);
        return this;
    }
    
    /**
     * Adds an integer field.
     */
    public ToolResult put(String key, int value)
    {
        data.put(key, value);
        return this;
    }
    
    /**
     * Adds a long field.
     */
    public ToolResult put(String key, long value)
    {
        data.put(key, value);
        return this;
    }
    
    /**
     * Adds a boolean field.
     */
    public ToolResult put(String key, boolean value)
    {
        data.put(key, value);
        return this;
    }
    
    /**
     * Adds a list field.
     */
    public ToolResult put(String key, List<?> value)
    {
        data.put(key, value);
        return this;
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
    
    /**
     * Static helper to serialize any object to JSON.
     */
    public static String toJsonStatic(Object obj)
    {
        return GsonProvider.toJson(obj);
    }
}
